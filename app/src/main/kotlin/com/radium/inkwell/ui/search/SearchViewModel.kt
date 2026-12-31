package com.radium.inkwell.ui.search

import android.util.Log
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.SearchPage
import com.radium.inkwell.core.source.SearchPageTiming
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.normalizeSearchKeyword
import com.radium.inkwell.data.repo.AutoSourceSwitcher
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.BookSourceRepository
import com.radium.inkwell.data.repo.BookSourceRepository.EnabledSource
import com.radium.inkwell.data.repo.NetBookRepository
import com.radium.inkwell.data.repo.TitleMatch
import com.radium.inkwell.ui.bookshelf.revealsHiddenBook
import com.radium.inkwell.ui.bookshelf.ShelfIndex
import com.radium.inkwell.ui.bookshelf.searchableShelf
import com.radium.inkwell.ui.bookshelf.visibleSearchHistory
import com.radium.inkwell.ui.components.MessageBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.text.Collator
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * 「同一本书」的键：同名同作者。跨书源合并按它，搜索列表的 item key 也按它 —— 两处**必须**是同一个。
 *
 * 从前列表拿代表条目的 `sourceId|bookUrl` 当 key，合并却按书名+作者：一个书源把同一地址列成两条
 * （书名或作者写法不同，比如站点把「书名（完本）」和「书名」各列一条），就是两本书、同一个 key ——
 * LazyColumn 当场「Key was already used」崩溃。发现页踩过同一个坑（见 exploreKey）。
 */
internal val SearchResult.searchKey: Pair<String, String>
    get() = title.trim() to author?.trim().orEmpty()

/**
 * 一本书；同名同作者的结果跨书源合并成一条。
 * 保留每个书源各自的结果（bookUrl 各不相同）—— 预览页要靠它换源：
 * 代表书源挂了还有别的可用，否则用户就卡死在报错页。
 */
data class SearchHit(val results: List<SearchResult>, internal val relevance: Int? = null) {
    // key / result / origins 算一次就记住：排序比较器每比一次都要读它们，每次发布、每次重组又各读一遍，
    // 从前是 getter，几百条结果排一次序就是成千上万次现算（origins 每次还新建一个 Set）。
    // results 不可变，懒算安全；委托属性不进 data class 的 equals。

    /** 合并键，也是列表 key；同一个 hit 里的结果键都相同（见 [searchKey]） */
    val key: Pair<String, String> by lazy(LazyThreadSafetyMode.PUBLICATION) { results.first().searchKey }
    /** 代表条目：优先带字数/分类的那条，列表副标题才有东西可看 */
    val result: SearchResult by lazy(LazyThreadSafetyMode.PUBLICATION) {
        results.firstOrNull { !it.wordCount.isNullOrBlank() || !it.kind.isNullOrBlank() }
            ?: results.first()
    }
    /**
     * 打开详情 / 加入书架时优先用的源。[results] 按书源健康度排过之后即第一条；
     * 和 [result] 分开，是因为副标题要字数，打开却要快的活源。
     */
    // 一个 SearchHit 的来源列表不可变；合并新增来源时会创建新实例，排序值自然重新计算。
    // 比较器只读缓存的数字，不再每次比较都编译正则、扫描简介和创建 Calendar。
    internal val wordCount: Long by lazy { results.maxOf { parseWordCount(it.wordCount) } }
    internal val updateEpoch: Long by lazy { searchUpdateEpoch(results) }

    val preferred: SearchResult get() = results.first()
    val origins: Set<String> by lazy(LazyThreadSafetyMode.PUBLICATION) { results.mapTo(LinkedHashSet()) { it.sourceId } }
}

/** 搜索结果排序。默认相关度 —— 换别的会打乱「最像关键词」的优先顺序，所以选项里写清楚。 */
enum class SearchSort(val label: String) {
    RELEVANCE("相关度"),
    WORD_COUNT("字数"),
    TITLE_PINYIN("书名"),
    AUTHOR_PINYIN("作者"),
    UPDATE_TIME("更新日期"),
}

data class SearchUiState(
    val query: String = "",
    /** 本轮提交给来源的关键词。编辑 [query] 时，翻页、继续和排序仍按这个词。 */
    val submittedKeyword: String = "",
    val searching: Boolean = false,
    val results: List<SearchHit> = emptyList(),
    val sourceCount: Int = 0,
    val doneCount: Int = 0,
    /** 正在加入书架的那几行（按代表条目的 bookUrl）。可以同时加好几本，互不打断 */
    val addingUrls: Set<String> = emptySet(),
    /** 已取到第几页 */
    val page: Int = 1,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    /** 每次新搜索 +1；界面靠它把列表滚回顶部 */
    val searchId: Int = 0,
    /** 换排序也 +1，同样滚回顶部 —— 否则人还停在旧位置，不知道列表已经重排了 */
    val sortId: Int = 0,
    val sort: SearchSort = SearchSort.RELEVANCE,
    /**
     * 进了详情页后后台搜索被掐掉。不自动接着搜 —— 返回列表后由用户点「继续搜索」。
     * 自动恢复会跟详情页抢网，刚打开的书又开始转圈。
     */
    val searchPaused: Boolean = false,
    /** 暂停时还没搜的书源数 */
    val pausedRemaining: Int = 0,
    /**
     * 这次暂停是「提前结束」：书名完全一致的结果已经来自够多个书源（见 [SearchScheduling.EARLY_STOP_SOURCES]），
     * 剩下的先不搜。与进详情页的暂停同一套机制，只是提示语不同 —— 别让用户以为搜索坏了、卡住了。
     */
    val earlyStopped: Boolean = false,
    /** 书架上有哪些书；列表据此把已在架的书显示为"已加入"（隐藏区上锁时不含隐藏的书），见 [ShelfIndex] */
    val shelf: ShelfIndex = ShelfIndex(),
    /** 搜索历史，新的在前。设置里关掉记录时恒为空 */
    val history: List<String> = emptyList(),
    /**
     * [history] 读到了没有。没读到之前，进页那块「按已启用的规则搜索」空态先别画 ——
     * 历史要合并偏好与书架（一次 Room 查询）才出得来，拿 emptyList 当已知的话，
     * 页面滑入时先闪一下空态大图标、紧接着换成历史列表。
     */
    val historyLoaded: Boolean = false,
    /**
     * 这一轮一本没搜到，而且**每个**书源都是超时或报错 —— 多半是断网或网络被拦。
     * 这时不能说「没找到相关的书」：用户会以为书源里没有这本，换个词再搜也是一样。给错误态和重试。
     */
    val allFailed: Boolean = false,
)

class SearchViewModel(
    private val sourceRepo: BookSourceRepository,
    private val netBookRepo: NetBookRepository,
    private val engine: BookSourceEngine,
    private val bookRepo: BookRepository,
) : ViewModel(), KoinComponent {

    /** 读「隐藏区上没上锁」与搜索历史，同 BookPreviewViewModel 从 Koin 现取 */
    private val appPrefs: AppPrefs by inject()

    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private val shelfBooks = bookRepo.books.shareIn(viewModelScope, SharingStarted.Lazily, replay = 1)
    internal val shelfResults = combine(
        shelfBooks.map(::ShelfSearchIndex),
        state.map { it.query }.distinctUntilChanged().map(::normalizeSearchMatch).distinctUntilChanged(),
    ) { index, keyword ->
        ShelfSearchResults(keyword, index.search(keyword))
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), null)

    val messages = MessageBus()

    private var searchJob: Job? = null
    private var pagingJob: Job? = null
    private var sortJob: Job? = null
    /** 首次命中直接发布，其余结果和进度合并刷新。 */
    private var publishJob: Job? = null
    private var unpublishedHits = false
    private val hitsMutex = Mutex()

    /**
     * 本轮搜索时的书源健康度，按书源 id 建好表。合并时给每本书排源（[merge]）、打开详情 / 加入时挑源都查它；
     * 用 [BookSourceRepository.getEnabledForSwitch] 一次拿齐，避免列表点一下再查一遍库。
     * 建一次表就够：从前存的是列表，每排一本书都现建一遍（见 [AutoSourceSwitcher.rankSearchResults]）
     */
    private var sourceMetaById: Map<String, BookSourceRepository.EnabledSource> = emptyMap()

    private val pendingIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val moreAcc = java.util.Collections.synchronizedList(mutableListOf<BookSourceRule>())
    private var roundRules: List<BookSourceRule> = emptyList()
    private var inFlightPage: Int = 1
    private val doneCounter = AtomicInteger(0)
    /** 每一轮搜索 +1。被 cancel 的旧协程 finally 里不许再动下一轮的 pending / moreAcc */
    private var roundGen: Int = 0

    /**
     * 各书源此刻的搜索测速：进页后第一次搜索从库里读来，之后每个源回来就按结局更新（[SearchScheduling.next]）。
     * 定超时、排先后都读它而不是库里那份 —— 同一页里连搜几次、翻页那一轮，就能用上刚测到的速度。
     */
    private val liveSpeed = java.util.concurrent.ConcurrentHashMap<String, EnabledSource>()
    /** 已经落库的那份；[flushSearchStats] 拿它比，变化够大才写（[SearchScheduling.worthPersisting]） */
    private val persistedSpeed = java.util.concurrent.ConcurrentHashMap<String, EnabledSource>()

    /** 只在非全量搜索的第一页、来源够多时允许提前暂停；触发过一次或点了「继续搜索」就关掉 */
    private var earlyStopArmed = false
    private var exactMatches: ExactBookMatches? = null
    private val pageHistory = SearchPageHistory()

    private var searchStartedAt = 0L
    private var prepareMs = 0L
    private var firstMatchReadyAt: Long? = null
    private var sourceTimingSamples = 0
    private var pausedAt = 0L
    private var pausedMs = 0L
    private var firstResultPlaced = false
    private val searchCounts = IntArray(SearchStatus.entries.size)

    fun noteFirstResultPlaced(searchId: Int) {
        val state = _state.value
        if (searchId != state.searchId || state.results.isEmpty() || firstResultPlaced) return
        firstResultPlaced = true
        val placedAt = nowMs()
        UsageLog.event("search.first_visible", "search_id" to searchId,
            "duration_ms" to placedAt - searchStartedAt, "prepare_ms" to prepareMs,
            "publish_ms" to firstMatchReadyAt?.let { placedAt - it })
    }

    /** 暂停时拍下还没跑完的源；返回列表后 [resumeSearch] 接着跑，不重开一轮、不清已有结果 */
    private var paused: PausedSearch? = null

    private data class PausedSearch(
        val remaining: List<BookSourceRule>,
        val alreadyMore: List<BookSourceRule>,
        val fetchPage: Int,
        val keyword: String,
        val searchId: Int,
    )

    /**
     * 列表滚动位置放 ViewModel 里 —— 离开搜索 entry 会拆掉 Composable，
     * remember / rememberSaveable 都不可靠；更糟的是返回时 LaunchedEffect(searchId)
     * 会再跑一遍并 scrollToItem(0)，把刚恢复的位置冲掉。
     */
    var listIndex: Int = 0
        private set
    var listOffset: Int = 0
        private set
    var userScrolled: Boolean = false
        private set
    private var pinnedScrollKey: Pair<Int, Int>? = null

    fun noteScroll(index: Int, offset: Int) {
        listIndex = index
        listOffset = offset
    }

    fun noteUserScrolled() {
        userScrolled = true
    }

    /**
     * 仅当 searchId/sortId **相对上次钉顶**变了才需要滚回顶部。
     * 返回本页时 key 不变 → false，保留 [listIndex]/[listOffset]。
     */
    fun consumeScrollToTopIfNeeded(searchId: Int, sortId: Int): Boolean {
        val key = searchId to sortId
        if (pinnedScrollKey == key) return false
        pinnedScrollKey = key
        userScrolled = false
        listIndex = 0
        listOffset = 0
        return true
    }

    init {
        viewModelScope.launch {
            try {
                sourceRepo.singleEnabledForSearchWarmup()?.let { engine.warmSearchConnection(it) }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
            }
        }
        // DataStore 每次写入都会推送锁状态，搜一个词写历史不需要重建整架索引。
        val booksAndLock = combine(shelfBooks, appPrefs.hiddenRequireAuth.distinctUntilChanged()) { books, locked ->
            books to locked
        }
        viewModelScope.launch {
            booksAndLock.collectLatest { (books, locked) ->
                // 锁定时先撤掉旧标记。书架或锁变化会取消旧计算，不能用上次的结果覆盖新状态。
                if (locked) _state.update { it.copy(shelf = ShelfIndex()) }
                val shelf = withContext(Dispatchers.Default) { searchableShelf(books, locked) }
                _state.update { it.copy(shelf = shelf) }
            }
        }
        viewModelScope.launch {
            // 关开关时历史已经一并清掉了（见 setSearchHistoryEnabled），这里按开关再滤一道只是兜底：
            // 「关着却显示历史」比「多判一次」代价大得多。
            // 指向上锁隐藏书的词也滤掉：记录时已经拦了，但上锁之前记下的、或后来才藏起来的书，
            // 词早就在历史里了 —— 锁一上，它们就该跟着看不见
            var checkedShelf: Pair<List<BookEntity>, Boolean>? = null
            combine(
                appPrefs.searchHistoryEnabled,
                appPrefs.searchHistory,
                booksAndLock,
            ) { on, list, shelf ->
                (if (on) list else emptyList()) to shelf
            }.collectLatest { (list, shelf) ->
                val (books, locked) = shelf
                val visible = if (locked && list.isNotEmpty()) {
                    // 仅书架或锁状态变化时撤掉旧历史。单独删词时留住列表及滚动位置。
                    if (checkedShelf !== shelf) _state.update { it.copy(history = emptyList(), historyLoaded = false) }
                    withContext(Dispatchers.Default) { visibleSearchHistory(list, books) }
                } else list
                checkedShelf = shelf
                _state.update { it.copy(history = visible, historyLoaded = true) }
            }
        }
    }

    /** 点历史里的一条：填进输入框并直接搜，不用再按一次搜索 */
    fun searchFromHistory(keyword: String) {
        setQuery(keyword)
        search()
    }

    /** 「全部书源都没搜通」的重试：按上一次真正提交的关键词重试。 */
    fun retrySearch() {
        val keyword = _state.value.submittedKeyword
        if (keyword.isNotEmpty()) searchFromHistory(keyword)
    }

    fun removeHistory(keyword: String) {
        viewModelScope.launch { appPrefs.removeSearchHistory(keyword) }
    }

    fun clearHistory() {
        viewModelScope.launch { appPrefs.clearSearchHistory() }
    }

    /**
     * 输入框的实时内容，**Compose 状态、同步写**。
     *
     * 从前输入框的值读的是 StateFlow（[SearchUiState.query]）：打一个字 → 写 StateFlow → 下一帧
     * collectAsState 才把新值交回输入框。输入法的组字（拼音候选）跟这一帧的延迟赛跑，打快了会被
     * 旧值顶回去：候选被重置、丢字、光标跳。Compose 要求输入框的值在 onValueChange 里**同步**更新。
     * [SearchUiState.query] 仍跟着写一份，VM 里别处照旧读它。
     */
    private val queryState = mutableStateOf("")
    val query: String get() = queryState.value

    fun setQuery(q: String) {
        queryState.value = q
        _state.value = _state.value.copy(query = q)
    }

    fun setSort(sort: SearchSort) {
        if (sort == _state.value.sort) return
        sortJob?.cancel()
        val keyword = _state.value.submittedKeyword
        val snapshot = _state.value.results
        val sortId = _state.value.sortId + 1
        // 先拍快照再丢到 Default：Collator 拼音排几百上千条会卡住主线程，
        // 底部面板关动画也会跟着一顿。标签先切过去，列表排完再换。
        // 这份快照可能比随后的发布旧：发布/收尾/暂停写结果前都会先掐掉它（见 [cancelStaleSort]）。
        _state.value = _state.value.copy(sort = sort, sortId = sortId)
        sortJob = viewModelScope.launch {
            val sorted = withContext(Dispatchers.Default) {
                orderSearchHits(snapshot, keyword, sort)
            }
            if (_state.value.sortId != sortId) return@launch
            _state.value = _state.value.copy(results = sorted)
        }
    }

    fun search() {
        // 与历史同一个规范形（见 normalizeSearchKeyword），点历史重搜才是同一个词
        val keyword = normalizeSearchKeyword(_state.value.query)
        if (keyword.isEmpty()) return
        if (normalizeSearchMatch(keyword).isEmpty()) return
        val submittedAt = nowMs()
        val searchId = searchSequence.incrementAndGet()
        UsageLog.event("ui.click", "action" to "search.submit", "search_id" to searchId)
        // 单独起协程、不挂在 searchJob 上：紧接着再搜一次会 cancel 掉 searchJob，这条历史不该跟着丢。
        // 没有可用书源也照记 —— 用户导好书源回来，正好点历史重搜。
        // 指向上锁隐藏书的词不记（见 revealsHiddenBook）：搜索页不经验证就能打开
        viewModelScope.launch(Dispatchers.Default) {
            val locked = appPrefs.hiddenRequireAuth.first()
            if (!locked || !revealsHiddenBook(keyword, bookRepo.books.first(), locked)) {
                appPrefs.addSearchHistory(keyword)
            }
        }
        paused = null
        logSummary("replaced")
        searchJob?.cancel()
        sortJob?.cancel()
        publishJob?.cancel()
        // 上一轮的「加载更多」还在飞时开新搜索：不掐掉它，它回来会把旧关键词的结果 merge 进
        // 刚清空的 hits，串进新搜索列表
        pagingJob?.cancel()
        roundGen++
        roundRules = emptyList()
        pendingIds.clear()
        searchStartedAt = submittedAt
        prepareMs = 0L
        firstMatchReadyAt = null
        unpublishedHits = false
        sourceTimingSamples = 0
        pausedAt = 0L
        pausedMs = 0L
        firstResultPlaced = false
        searchCounts.fill(0)
        doneCounter.set(0)
        _state.update {
            it.copy(
                submittedKeyword = keyword,
                searching = true,
                searchPaused = false,
                earlyStopped = false,
                allFailed = false,
                pausedRemaining = 0,
                results = emptyList(),
                sourceCount = 0, doneCount = 0,
                page = 1, hasMore = false, loadingMore = false,
                searchId = searchId,
            )
        }
        searchJob = launchFirstPage {
            hitsMutex.withLock { hits.clear() }
            moreAcc.clear()
            pagingRules = emptyList()
            pageHistory.clear()
            inFlightPage = 1
            // 上一轮被新搜索打断时没走到收尾，它测到的速度在这里落库
            flushSearchStats()
            val enabled = try {
                sourceRepo.getEnabledForSwitch()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                _state.update { it.copy(searching = false) }
                logSummary("source_load_failed")
                messages.emit("读取来源失败，请重试")
                return@launchFirstPage
            }
            sourceMetaById = enabled.associateBy { it.rule.id }
            // 快的、活的先发，坏源排到最后（见 SearchScheduling）。从前按书源管理里的手动顺序发，
            // 一个吊死的源排在前面就占着一个并发名额等满超时，健康的源在后面干等
            val searchable = SearchScheduling.order(withLiveSpeed(enabled.filter { it.rule.search != null }))
            val rules = searchable.map { it.rule }
            if (rules.isEmpty()) {
                _state.update { it.copy(searching = false) }
                UsageLog.event("search.no_sources", "search_id" to searchId, "enabled" to enabled.size,
                    "duration_ms" to nowMs() - submittedAt)
                logSummary("no_sources")
                // 区分"没有书源"和"启用的都是仅发现页的源"，后者曾误导用户以为启用没生效。
                // 「新建书源」没设置搜索的源连发现页也没有：别叫人去发现页里找它
                messages.emit(
                    when {
                        enabled.isEmpty() -> "没有启用的来源，请先导入并启用来源"
                        enabled.any { it.rule.explore.isNotEmpty() } ->
                            "已启用的 ${enabled.size} 个来源都不支持搜索（仅发现页可用），" +
                                "请到发现页浏览，或导入支持搜索的来源"
                        else -> "已启用的 ${enabled.size} 个来源都不支持搜索，请导入支持搜索的来源"
                    },
                )
                return@launchFirstPage
            }
            val normalizedKeyword = TitleMatch.normalize(keyword)
            // 新搜索只读一次。全量搜索仅跳过精确命中后的自动暂停，进入详情时仍要让出网络。
            earlyStopArmed = rules.size >= SearchScheduling.EARLY_STOP_MIN_SOURCES &&
                normalizedKeyword.isNotEmpty() && !appPrefs.fullSearchEnabled.first()
            exactMatches = if (earlyStopArmed) ExactBookMatches(normalizedKeyword) else null
            prepareMs = nowMs() - submittedAt
            _state.update { it.copy(sourceCount = rules.size) }
            searchRound(rules, keyword, page = 1, searchId, countProgress = true)
            finishRound(searchId, keyword, fetchPage = 1)
        }
    }

    /**
     * 进详情页时掐掉还在飞的搜索。先拍下没跑完的源再 cancel ——
     * 协程的 finally 会把 pending 清掉，cancel 后再读就只剩空的，返回来没法继续。
     * 不自动 resume：详情页还在加载，后台接着搜会跟它抢网。
     */
    fun pauseSearch() = pauseSearch("paused")

    private fun pauseSearch(reason: String) {
        val s = _state.value
        if (!s.searching && !s.loadingMore) return
        UsageLog.event("search.pause", "search_id" to s.searchId, "page" to inFlightPage, "how" to reason)
        if (s.searching) logSummary(reason)
        val remaining = roundRules.filter { it.id in pendingIds }
        val nextPageRules = moreAcc.toList()
        paused = PausedSearch(
            remaining = remaining,
            alreadyMore = nextPageRules,
            fetchPage = inFlightPage,
            keyword = s.submittedKeyword,
            searchId = s.searchId,
        ).takeIf { remaining.isNotEmpty() }
        if (s.searching && paused != null) pausedAt = nowMs()
        // 让还在飞的旧协程别再往 moreAcc / pending 里写；searchId 没变，已完成的 merge 仍可进 hits
        roundGen++
        searchJob?.cancel()
        pagingJob?.cancel()
        publishJob?.cancel()
        if (remaining.isEmpty()) pagingRules = nextPageRules
        _state.update {
            it.copy(
                searching = false,
                loadingMore = false,
                searchPaused = remaining.isNotEmpty(),
                pausedRemaining = remaining.size,
                // 仅在这一页还有待搜来源时禁止翻页；如果所有源已完成，就保留下一页队列。
                hasMore = remaining.isEmpty() && nextPageRules.isNotEmpty(),
                page = if (remaining.isEmpty()) inFlightPage else it.page,
                doneCount = doneCounter.get(),
            )
        }
        // 被掐掉的这一轮走不到 finishRound，已经测到的速度在这里落库
        flushSearchStats()
        val searchId = s.searchId
        val keyword = s.submittedKeyword
        val generation = roundGen
        viewModelScope.launch {
            val snapshot = hitsMutex.withLock { hits.values.toList() }
            val sorted = orderedNow(snapshot, keyword)
            if (_state.value.searchId != searchId || roundGen != generation) return@launch
            cancelStaleSort()
            _state.update { it.copy(results = sorted) }
        }
    }

    fun resumeSearch() {
        val p = paused ?: return
        UsageLog.event("search.resume", "search_id" to p.searchId, "page" to p.fetchPage)
        paused = null
        // 点了「继续搜索」就是要全量结果：别搜两下又提前结束一次
        earlyStopArmed = false
        _state.update { it.copy(earlyStopped = false) }
        if (p.fetchPage == 1) {
            pausedMs += nowMs() - pausedAt
            searchJob?.cancel()
            searchJob = launchFirstPage { resumeRound(p) }
        } else {
            pagingJob?.cancel()
            pagingJob = viewModelScope.launch { resumeRound(p) }
        }
    }

    private suspend fun resumeRound(p: PausedSearch) {
        moreAcc.clear()
        moreAcc.addAll(p.alreadyMore)
        inFlightPage = p.fetchPage
        _state.update {
            it.copy(
                searching = p.fetchPage == 1,
                loadingMore = p.fetchPage > 1,
                searchPaused = false,
            )
        }
        searchRound(p.remaining, p.keyword, p.fetchPage, p.searchId, countProgress = p.fetchPage == 1)
        finishRound(p.searchId, p.keyword, p.fetchPage)
    }

    /** 打开详情前把多源结果按健康度排好，预览页用第一条当代表源 */
    fun rankedResults(results: List<SearchResult>): List<SearchResult> =
        AutoSourceSwitcher.rankSearchResults(results, sourceMetaById)

    private suspend fun searchRound(
        rules: List<BookSourceRule>,
        keyword: String,
        page: Int,
        searchId: Int,
        countProgress: Boolean,
    ) = coroutineScope {
        val gen = ++roundGen
        // 翻页和恢复使用这一轮自己的计数，旧协程退出时不读取下一轮的共享状态。
        val pageCounts = if (countProgress) null else IntArray(SearchStatus.entries.size)
        if (pageCounts != null) {
            val started = nowMs()
            val total = rules.size
            coroutineContext[Job]?.invokeOnCompletion { cause ->
                UsageLog.event("search.page.end", "search_id" to searchId, "page" to page,
                    "sources" to total, "duration_ms" to nowMs() - started,
                    "how" to when (cause) {
                        null -> "completed"
                        is CancellationException -> "cancelled"
                        else -> "failed"
                    },
                    *SearchStatus.entries.map { it.name.lowercase() to pageCounts[it.ordinal] }.toTypedArray())
            }
        }
        roundRules = rules.toList()
        pendingIds.clear()
        pendingIds.addAll(roundRules.map { it.id })
        val normalizedKeyword = normalizeSearchMatch(keyword)
        // 都在 Main 上领任务，网络和解析由 engine 切到 IO。大合集也只创建并发数个协程。
        val pending = roundRules.iterator()
        repeat(minOf(SearchScheduling.CONCURRENCY, roundRules.size)) {
            launch {
                while (pending.hasNext()) {
                    ensureActive()
                    val rule = pending.next()
                    try {
                        val pageResult = searchPage(rule, keyword, page, searchId, pageCounts)
                        if (_state.value.searchId != searchId || gen != roundGen) return@launch
                        val readyAt = nowMs()
                        val items = pageResult?.matchingResults(normalizedKeyword).orEmpty()
                        if (pageCounts != null && pageResult != null) {
                            pageCounts[(if (items.isEmpty()) SearchStatus.EMPTY else SearchStatus.MATCHES).ordinal]++
                        }
                        val firstHit = items.isNotEmpty() && firstMatchReadyAt == null
                        hitsMutex.withLock {
                            if (gen != roundGen) return@withLock
                            if (firstHit) firstMatchReadyAt = readyAt
                            if (merge(items)) unpublishedHits = true
                        }
                        if (gen != roundGen) return@launch
                        if (pageHistory.canContinue(rule.id, pageResult)) moreAcc += rule
                        if (countProgress) {
                            if (pageResult != null) {
                                recordStatus(if (items.isEmpty()) SearchStatus.EMPTY else SearchStatus.MATCHES)
                            }
                            doneCounter.incrementAndGet()
                            // 最后一个源直接交给 finishRound，否则单源搜索会把相同结果排两次。
                            if (pendingIds.size > 1) schedulePublish(keyword, searchId, firstHit)
                            if (earlyStopArmed && exactMatches?.record(rule, items.keys) == true) {
                                // 最后一个源不暂停，照常收尾并保留加载更多。
                                pendingIds.remove(rule.id)
                                if (pendingIds.isNotEmpty()) stopEarly()
                            }
                        }
                    } finally {
                        if (gen == roundGen) pendingIds.remove(rule.id)
                    }
                }
            }
        }
    }

    private suspend fun finishRound(
        searchId: Int,
        keyword: String,
        fetchPage: Int,
    ) {
        publishJob?.cancel()
        val snapshot = hitsMutex.withLock { hits.values.toList() }
        val sorted = orderedNow(snapshot, keyword)
        val more = moreAcc.toList()
        pagingRules = more
        flushSearchStats()
        if (_state.value.searchId != searchId) return
        cancelStaleSort()
        if (fetchPage == 1) logSummary("completed")
        val done = doneCounter.get()
        _state.value = _state.value.copy(
            results = sorted,
            allFailed = fetchPage == 1 && sorted.isEmpty() && done > 0 &&
                count(SearchStatus.MATCHES) + count(SearchStatus.EMPTY) == 0,
            searching = false,
            loadingMore = false,
            searchPaused = false,
            hasMore = more.isNotEmpty(),
            page = fetchPage,
            doneCount = doneCounter.get(),
        )
    }

    /** 空响应可能已经启动了进度计时器。首次命中越过它，后续命中也不必等最慢的来源。 */
    private fun schedulePublish(keyword: String, searchId: Int, firstHit: Boolean) {
        if (firstHit) publishJob?.cancel() else if (publishJob?.isActive == true) return
        publishJob = viewModelScope.launch {
            var immediate = firstHit
            var done: Int
            do {
                if (!immediate) delay(PUBLISH_THROTTLE_MS)
                immediate = false
                if (_state.value.searchId != searchId) return@launch
                done = doneCounter.get()
                val results = if (unpublishedHits) {
                    unpublishedHits = false
                    val snapshot = hitsMutex.withLock { hits.values.toList() }
                    orderedNow(snapshot, keyword)
                } else null
                if (_state.value.searchId != searchId) return@launch
                if (results != null) cancelStaleSort()
                _state.update { it.copy(results = results ?: it.results, doneCount = done) }
            } while (done != doneCounter.get())
        }
    }

    /**
     * 发布、收尾、暂停写入新快照时，取消对旧列表的排序。
     *
     * 换排序那一刻拍的快照可能比它们的旧：搜索途中切「字数」，Default 上还在排几百条，这一轮恰好收尾、
     * 把完整列表刷了上去 —— 排序那边后到，sortId 又没变，于是拿半截快照把最终结果盖掉，
     * 「共 N 本」停在一个偏小的数，直到再动一下排序才对。被掐掉不丢东西：要写的那份本来就是新排序排的。
     */
    private fun cancelStaleSort() {
        sortJob?.cancel()
        sortJob = null
    }

    /**
     * 按**此刻**选中的排序给快照排序。
     *
     * 排序条在搜索途中一直可点。从前开轮时就把 sort 记下、一路传给发布和收尾：用户切到「字数」，
     * 下一个书源回来、或这一轮收尾时，列表又被按相关度重刷一遍 —— 排序条亮着「字数」，列表却不是。
     * 排序期间（在 Default 上）又被改了，就按新的再排一次；回到主线程后的比较与写回之间没有挂起点，
     * 不会再被 setSort 插进来。
     */
    private suspend fun orderedNow(snapshot: List<SearchHit>, keyword: String): List<SearchHit> {
        while (true) {
            val sort = _state.value.sort
            val sorted = withContext(Dispatchers.Default) { orderSearchHits(snapshot, keyword, sort) }
            if (_state.value.sort == sort) return sorted
        }
    }

    // ---- 合并与排序 ----

    /** 同名同作者视为同一本书；键的顺序即首次出现的顺序，用于同档同源数时保持稳定 */
    private val hits = LinkedHashMap<Pair<String, String>, SearchHit>()

    /**
     * 并进来的同时把多源的书按健康度排好（[SearchHit.preferred] 就是第一条）。
     *
     * 从前存的是没排的，每次发布（每 250ms）再给每本多源的书重排一遍、各 new 一个 [SearchHit]：
     * 懒算好的 key / result / origins 每次作废，列表每一行也因为换了实例跟着重组。
     * 一本书只在多了一个源的那一刻才可能换顺序，在这里排一次就够了 —— 排的只是这一本的几条，主线程上也不费事。
     */
    private fun merge(items: Map<SearchResult, SearchMatch>) =
        mergeSearchResults(hits, items.keys, relevance = { items.getValue(it).ordinal }) {
            AutoSourceSwitcher.rankSearchResults(it, sourceMetaById)
        }

    /**
     * 单个书源搜一页：网络/规则错误按「这个源没结果」降级，但**取消必须往外抛**。
     *
     * 从前这里是 `runCatching { … }.getOrNull()`，它连 CancellationException 一起吞。
     * 后果是被取代的那一轮不会就地停下，而是带着 null 继续往下跑 merge 和写状态 ——
     * 旧关键词的结果会串进刚 clear 过的 hits，翻页那一轮还会把过期的 page/hasMore 盖回去
     * （新搜索刚设成 page=1，僵尸协程一句 `page = next` 就把它推到 2）。
     */
    private suspend fun searchPage(
        rule: BookSourceRule, keyword: String, page: Int, searchId: Int, pageCounts: IntArray?,
    ): SearchPage? {
        fun recordPageFailure(status: SearchStatus) {
            if (pageCounts == null) recordStatus(status) else pageCounts[status.ordinal]++
        }
        // 每个源按自己的历史定超时（见 SearchScheduling.timeoutMs），慢源别占着并发名额拖整轮搜索。
        // 从前统一等 30 秒，几十个死源就能把一轮搜索拖到几分钟
        val source = liveSpeed[rule.id]
        val now = System.currentTimeMillis()
        if (source != null && SearchScheduling.coolingDown(source, now)) {
            recordPageFailure(SearchStatus.RATE_LIMITED)
            return null
        }
        val limit = SearchScheduling.timeoutMs(source, now)
        val startedAt = nowMs()
        val timing = SearchPageTiming()
        var status: SearchStatus? = null
        var resultCount: Int? = null
        return try {
            val result = withTimeoutOrNull(limit) {
                engine.search(rule, keyword, page = page, timing = timing,
                    rememberOrigin = page == 1 && sourceMetaById.size == 1)
            }
            currentCoroutineContext().ensureActive()
            resultCount = result?.items?.size
            status = when {
                result == null -> SearchStatus.TIMEOUT
                result.items.isEmpty() -> SearchStatus.EMPTY
                else -> SearchStatus.MATCHES
            }
            record(rule.id, if (result == null) SearchOutcome.TimedOut(limit) else SearchOutcome.Ok(nowMs() - startedAt))
            if (result == null) recordPageFailure(SearchStatus.TIMEOUT)
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // 反馈只需知道失败类别，日志不要写用户输入、来源名或网络地址。
            val failure = searchFailure(e)
            status = failure
            Log.w(TAG, "来源搜索失败，第 $page 页：${failure.name}")
            val outcome = when (failure) {
                SearchStatus.RATE_LIMITED -> SearchOutcome.RateLimited(httpSearchFailure(e)?.retryAfter)
                SearchStatus.TIMEOUT -> SearchOutcome.TimedOut(nowMs() - startedAt)
                else -> SearchOutcome.Failed
            }
            record(rule.id, outcome)
            recordPageFailure(failure)
            null
        } finally {
            val state = _state.value
            val duration = nowMs() - startedAt
            if (status != null && state.searchId == searchId && sourceTimingSamples < SOURCE_TIMING_LIMIT &&
                (state.sourceCount <= SearchScheduling.CONCURRENCY || duration >= SLOW_SOURCE_TIMING_MS)
            ) {
                sourceTimingSamples++
                UsageLog.event(
                    "search.source.timing", "search_id" to searchId, "page" to page,
                    "source_ref" to UsageLog.reference(rule.id), "status" to status.name.lowercase(Locale.ROOT),
                    "duration_ms" to duration, "request_setup_ms" to timing.requestSetupMs,
                    "fetch_ms" to timing.fetchMs, "parse_ms" to timing.parseMs, "results" to resultCount,
                )
            }
        }
    }

    // ---- 测速与提前结束 ----

    /**
     * 库里读来的书源配上本页已经测到的速度：同一页里连着搜，第二次就按第一次测到的排、定超时，
     * 不必等上一轮异步落库。规则本身（及校验结论）以库里新读的为准。
     */
    private fun withLiveSpeed(fresh: List<EnabledSource>): List<EnabledSource> = fresh.map { s ->
        val live = liveSpeed[s.rule.id]
        val merged = if (live == null || live.rule != s.rule || live.searchAt < s.searchAt) s else s.copy(
            searchMs = live.searchMs, searchFails = live.searchFails,
            searchAt = live.searchAt,
            searchRetryAt = if (live.searchAt == s.searchAt) maxOf(live.searchRetryAt, s.searchRetryAt) else live.searchRetryAt,
        )
        liveSpeed[s.rule.id] = merged
        persistedSpeed.compute(s.rule.id) { _, previous ->
            if (previous == null || previous.revision != s.revision || previous.searchAt <= s.searchAt) s else previous
        }
        merged
    }

    private fun record(sourceId: String, outcome: SearchOutcome) {
        liveSpeed.computeIfPresent(sourceId) { _, s -> SearchScheduling.next(s, outcome) }
    }

    private fun recordStatus(status: SearchStatus) {
        searchCounts[status.ordinal]++
    }

    private fun count(status: SearchStatus): Int = searchCounts[status.ordinal]

    /**
     * 把变化够大的测速写回库里，下次进页搜索就能用上。
     * 不绑 viewModelScope：收尾、暂停、离开页面都会调，离开页面时 viewModelScope 已经取消了。
     */
    private fun flushSearchStats() {
        val changed = liveSpeed.values.filter { live ->
            val before = persistedSpeed[live.rule.id] ?: return@filter false
            SearchScheduling.worthPersisting(before, live)
        }
        if (changed.isEmpty()) return
        CoroutineScope(Dispatchers.IO + NonCancellable).launch {
            try {
                sourceRepo.saveSearchStats(changed)
                changed.forEach { saved ->
                    persistedSpeed.computeIfPresent(saved.rule.id) { _, before ->
                        if (before.revision == saved.revision && before.searchAt <= saved.searchAt) saved else before
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "搜索测速写库失败 ${DiagnosticTrace.category(e)}")
            }
        }
    }

    /**
     * 提前结束：书名完全一致的结果已经来自够多个书源，剩下的先不搜。走与「进详情页暂停」同一条路 ——
     * 剩余的源拍下来，列表上方给「继续搜索」；要全量结果的人点一下就接着搜，已有结果一条不丢。
     */
    private fun stopEarly() {
        earlyStopArmed = false
        pauseSearch("early_stop")
        if (paused != null) _state.update { it.copy(earlyStopped = true) }
    }

    // 暂停后恢复沿用 search_id。每次首页启动只允许结束一次，旧协程不能结算新一轮。
    private var activeRound: Any? = null

    private fun launchFirstPage(action: suspend CoroutineScope.() -> Unit): Job {
        val token = Any()
        activeRound = token
        return viewModelScope.launch {
            try {
                action()
            } finally {
                if (activeRound === token) logSummary(when {
                    !viewModelScope.isActive -> "closed"
                    !isActive -> "cancelled"
                    else -> "failed"
                })
            }
        }
    }

    private fun logSummary(how: String) {
        if (activeRound == null) return
        activeRound = null
        val state = _state.value
        val elapsed = nowMs() - searchStartedAt - pausedMs
        UsageLog.event(
            "search.round.end",
            "search_id" to state.searchId, "sources" to state.sourceCount, "done" to doneCounter.get(),
            "duration_ms" to elapsed, "prepare_ms" to if (state.sourceCount == 0) elapsed else prepareMs, "how" to how,
            "empty" to count(SearchStatus.EMPTY), "timeouts" to count(SearchStatus.TIMEOUT),
            "rate_limited" to count(SearchStatus.RATE_LIMITED), "network_failures" to count(SearchStatus.NETWORK),
            "http_failures" to count(SearchStatus.HTTP), "rule_failures" to count(SearchStatus.RULE),
        )
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000

    override fun onCleared() {
        logSummary("closed")
        flushSearchStats()
    }

    /** 还能继续翻页的书源（上一页 hasMore 为真的那些） */
    private var pagingRules: List<BookSourceRule> = emptyList()

    fun loadMore() {
        val s = _state.value
        val keyword = s.submittedKeyword
        if (s.searching || s.loadingMore || s.searchPaused || !s.hasMore || pagingRules.isEmpty() ||
            keyword.isEmpty()
        ) return
        val next = s.page + 1
        val rules = pagingRules.toList()
        pagingJob?.cancel()
        publishJob?.cancel()
        val searchId = s.searchId
        pagingJob = viewModelScope.launch {
            moreAcc.clear()
            inFlightPage = next
            _state.value = _state.value.copy(loadingMore = true)
            searchRound(rules, keyword, next, searchId, countProgress = false)
            finishRound(searchId, keyword, next)
        }
    }

    /**
     * 每一行各自一个任务。从前共用一个 addJob、新的先 cancel 旧的：A 还在拉详情时点 B，
     * A 被悄悄取消 —— 转圈没了、按钮还是「加入」、书也不在架上，没有任何提示。
     */
    fun addToShelf(hit: SearchHit) {
        val rowUrl = hit.result.bookUrl
        if (rowUrl in _state.value.addingUrls) return // 同一行连点
        _state.update { it.copy(addingUrls = it.addingUrls + rowUrl) }
        viewModelScope.launch {
            val ranked = rankedResults(hit.results)
            try {
                var lastMsg: String? = null
                for (r in ranked.take(MAX_ADD_TRIES)) {
                    val rule = sourceRepo.getRule(r.sourceId)
                    if (rule == null) {
                        lastMsg = "来源不存在"
                        continue
                    }
                    val outcome = try {
                        withTimeoutOrNull(ADD_TIMEOUT_MS) { netBookRepo.addToShelf(r, rule) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    val cancelled = outcome?.exceptionOrNull() as? CancellationException
                    if (cancelled != null) throw cancelled
                    when {
                        outcome == null -> lastMsg = "来源响应超时"
                        outcome.isSuccess -> {
                            messages.emit("已加入书架")
                            return@launch
                        }
                        else -> lastMsg = outcome.exceptionOrNull()?.message
                    }
                }
                messages.emit("加入失败: ${lastMsg?.take(80) ?: "没有能用的来源"}")
            } finally {
                _state.update { it.copy(addingUrls = it.addingUrls - rowUrl) }
            }
        }
    }

    companion object {
        private val searchSequence = AtomicInteger()
        private const val TAG = "Search"
        private const val PUBLISH_THROTTLE_MS = 250L
        private const val SOURCE_TIMING_LIMIT = 12
        private const val SLOW_SOURCE_TIMING_MS = 1_000L
        /** 详情+目录两个请求；三个源串起来不超过一分钟 */
        private const val ADD_TIMEOUT_MS = 20_000L
        private const val MAX_ADD_TRIES = 3
    }
}

/**
 * 把一页结果并进 [hits]：按 [searchKey] 跨书源合并成一本，同一书源只留首条。
 * 抽成顶层函数是为了能直接测 —— 合并键与列表 key 一旦对不上就是崩溃。
 *
 * @param rank 一本书多了一个源时，给它的几条排先后（搜索页按书源健康度排，见 SearchViewModel.merge）
 */
internal fun mergeSearchResults(
    hits: MutableMap<Pair<String, String>, SearchHit>,
    items: Collection<SearchResult>,
    relevance: (SearchResult) -> Int? = { null },
    rank: (List<SearchResult>) -> List<SearchResult> = { it },
): Boolean {
    var changed = false
    for (r in items) {
        val key = r.searchKey
        val old = hits[key]
        val incoming = relevance(r)
        val previous = old?.relevance
        val best = if (incoming != null && previous != null) minOf(incoming, previous) else incoming ?: previous
        if (old?.results?.any { it.sourceId == r.sourceId } == true) {
            if (best == old.relevance) continue
            hits[key] = old.copy(relevance = best)
            changed = true
            continue
        }
        hits[key] = when {
            old == null -> SearchHit(listOf(r), best)
            else -> SearchHit(rank(old.results + r), best)
        }
        changed = true
    }
    return changed
}

/** 对快照排序。Collator 不跨线程共享，排序数值随不可变 SearchHit 缓存。 */
internal fun orderSearchHits(
    items: List<SearchHit>,
    keyword: String,
    sort: SearchSort,
): List<SearchHit> {
    val collator by lazy { Collator.getInstance(Locale.CHINA).apply { strength = Collator.PRIMARY } }
    return when (sort) {
        SearchSort.RELEVANCE -> {
            val normalized = normalizeSearchMatch(keyword)
            val matches = items.map { hit -> hit to (hit.relevance ?: hit.result.matchSearch(normalized).ordinal) }
            matches.sortedWith(compareBy<Pair<SearchHit, Int>> { it.second }
                .thenByDescending { it.first.origins.size }).map { it.first }
        }
        SearchSort.WORD_COUNT -> items.sortedWith(
            compareByDescending<SearchHit> { it.wordCount }
                .thenBy(collator) { hit: SearchHit -> hit.result.title },
        )
        SearchSort.TITLE_PINYIN -> items.sortedWith(
            compareBy(collator) { hit: SearchHit -> hit.result.title.trim() }
                .thenByDescending { it.origins.size },
        )
        SearchSort.AUTHOR_PINYIN -> items.sortedWith(
            compareBy(collator) { hit: SearchHit ->
                hit.result.author?.trim().orEmpty().ifEmpty { "\uFFFF" }
            }.thenBy(collator) { hit: SearchHit -> hit.result.title },
        )
        SearchSort.UPDATE_TIME -> items.sortedWith(
            compareByDescending<SearchHit> { it.updateEpoch }
                .thenBy(collator) { hit: SearchHit -> hit.result.title },
        )
    }
}

/** 「12万字」「1.5万」「12345字」→ 字数；解不出返回 -1 */
internal fun parseWordCount(raw: String?): Long {
    if (raw.isNullOrBlank()) return -1L
    val t = raw.trim().replace(",", "").replace("，", "").replace(" ", "")
    WORD_YI.find(t)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
        return (it * 100_000_000L).toLong()
    }
    WORD_WAN.find(t)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let {
        return (it * 10_000L).toLong()
    }
    WORD_PLAIN.find(t)?.groupValues?.getOrNull(1)?.toLongOrNull()?.let { return it }
    return -1L
}

// 所有搜索结果共用编译好的模式；只缓存模式，不缓存用户输入或解析结果。
private val WORD_YI = Regex("""([\d.]+)\s*亿""")
private val WORD_WAN = Regex("""([\d.]+)\s*万""")
private val WORD_PLAIN = Regex("""(\d+)""")
