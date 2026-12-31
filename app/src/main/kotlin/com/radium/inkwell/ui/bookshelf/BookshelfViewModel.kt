package com.radium.inkwell.ui.bookshelf

import android.net.Uri
import com.radium.inkwell.data.repo.FolderImportSummary
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.util.DiagnosticTrace
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.core.model.BookTagFilter
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookTagEntity
import com.radium.inkwell.data.db.entity.TagEntity
import com.radium.inkwell.data.db.entity.TagGroupEntity
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.FolderBook
import com.radium.inkwell.data.repo.FolderBooks
import com.radium.inkwell.data.repo.LocalFolderScanner
import com.radium.inkwell.data.repo.TagRepository
import com.radium.inkwell.ui.components.MessageBus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import com.radium.inkwell.data.db.entity.BookType
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** 各本的结果在 viewModelScope 主线程汇合。仅汇总展示给用户的这轮，不采集后台静默追更明细。 */
private class ShelfRefreshLog {
    val id = DiagnosticTrace.nextId()
    private val start = System.nanoTime()
    var total = 0
    var updated = 0
    var unchanged = 0
    var missing = 0
    var timeouts = 0
    var failed = 0
    private var finished = false

    fun failure(error: Throwable) {
        if (DiagnosticTrace.category(error) == "timeout") timeouts++ else failed++
    }

    fun finish(interrupted: String? = null) {
        if (finished) return
        finished = true
        val errors = missing + timeouts + failed
        val done = updated + unchanged + errors
        val outcome = interrupted ?: when {
            total == 0 -> "empty"
            errors == total -> "failed"
            errors > 0 -> "partial"
            else -> "ok"
        }
        UsageLog.event("bookshelf.refresh.end", "trace_id" to id, "outcome" to outcome,
            "total" to total, "done" to done, "updated" to updated, "unchanged" to unchanged,
            "missing" to missing, "timeouts" to timeouts, "failed" to failed,
            "duration_ms" to (System.nanoTime() - start) / 1_000_000)
    }
}

/** 书架追更进度：PullToRefresh 转圈早收起后，靠这个告诉用户还在刷 */
data class BookshelfRefreshProgress(
    val done: Int = 0,
    val total: Int = 0,
    val running: Boolean = false,
)

class BookshelfViewModel(
    private val bookRepo: BookRepository,
    private val appPrefs: com.radium.inkwell.data.prefs.AppPrefs,
    private val netBookRepo: com.radium.inkwell.data.repo.NetBookRepository,
    private val sourceRepo: com.radium.inkwell.data.repo.BookSourceRepository,
    private val chapterDao: com.radium.inkwell.data.db.dao.ChapterDao,
    private val folderScanner: LocalFolderScanner,
    private val folderLibrary: com.radium.inkwell.data.repo.LocalFolderLibrary,
    private val shelfImporter: com.radium.inkwell.data.repo.LegadoShelfImporter,
    private val tagRepo: TagRepository,
) : ViewModel() {

    // ---------- 追更 ----------

    /** 仅驱动 PullToRefresh 指示器；很快复位，真正进度看 [refreshProgress] */
    private val _refreshing = MutableStateFlow(false)
    val refreshing: StateFlow<Boolean> = _refreshing.asStateFlow()

    private val _refreshProgress = MutableStateFlow(BookshelfRefreshProgress())
    val refreshProgress: StateFlow<BookshelfRefreshProgress> = _refreshProgress.asStateFlow()

    private var refreshJob: Job? = null

    /**
     * 下拉刷新：把书架上所有**网络书**的目录并发刷一遍。
     *
     * 在此之前，追更只能一本一本进详情页点刷新 —— 而你根本不知道哪本书更新了，
     * 于是只能挨个点开碰运气。那不叫追更。
     *
     * 限流 4 而不是全部并发：几十本书同时打同一个站点，会被限流甚至封 IP，
     * 结果是一本都刷不出来。
     *
     * 按「最近阅读」降序（与书架同一口径：[BookEntity.readAt] / [BookEntity.openedAt] 取较晚者）：
     * 最近读过的先刷，有更新时更快看见红点。
     * PullToRefresh 转圈只挂一小会儿 —— 整轮 await 绑死指示器时，架上书一多就像卡死。
     * 后台继续跑，顶栏用 [refreshProgress] 显示「更新中 x/y」。
     *
     * 隐藏区收着时，隐藏的书**照刷、但不计数**：放在看得见的书全部刷完、提示发出、进度条收起之后，
     * 悄悄再刷一轮。不刷的话藏起来的书永远追不上更新（下次进隐藏区红点全是旧的）；计进去的话，
     * 「更新中 3/5」「2 本书更新了」里多出来的那几本，就是在替旁人数「这儿还藏着几本」。
     * 隐藏区开着时它们本来就在眼前，和别的书一样计数。
     */
    fun refreshAll() {
        val log = ShelfRefreshLog()
        UsageLog.event("ui.click", "action" to "bookshelf.refresh", "trace_id" to log.id)
        refreshJob?.cancel()
        _refreshing.value = true
        _refreshProgress.value = BookshelfRefreshProgress()
        // 先登记、再启动。viewModelScope 跑在 Main.immediate 上，普通 launch 会**当场**执行到第一个
        // 挂起点：「书架上没有网络书」这条路一路不挂起就走完了，finally 里的 refreshJob 还是上一轮的
        // （或 null），`refreshJob === myJob` 不成立 —— 转圈永远停不下来。
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val myJob = coroutineContext.job
            try {
                val showingHidden = _showHidden.value
                val (books, silent) = shelf.value.orEmpty()
                    .filter { it.type == BookType.NET && !it.sourceId.isNullOrBlank() }
                    .sortedByDescending { maxOf(it.readAt, it.openedAt) }
                    .partition { showingHidden || !it.hidden }
                log.total = books.size
                if (books.isEmpty()) {
                    log.finish()
                    messages.emit("书架上没有网络书")
                } else {
                    val total = books.size
                    _refreshProgress.value = BookshelfRefreshProgress(
                        done = 0,
                        total = total,
                        running = true,
                    )
                    // 转圈早收起：下拉只是「触发追更」，不是「等到刷完」
                    launch {
                        delay(REFRESH_INDICATOR_MS)
                        if (refreshJob === myJob) _refreshing.value = false
                    }
                    val added = refreshTocs(books, log) { d ->
                        if (refreshJob === myJob) {
                            _refreshProgress.update {
                                it.copy(done = d, total = total, running = true)
                            }
                        }
                    }
                    log.finish()
                    val updatedBooks = added.count { it > 0 }
                    val totalChapters = added.sum()
                    messages.emit(
                        if (updatedBooks == 0) "没有新章节"
                        else "$updatedBooks 本书更新了，共 $totalChapters 章"
                    )
                }
                if (silent.isNotEmpty()) {
                    // 看得见的已经刷完：转圈与「更新中」先收起，隐藏的那几本不再出现在任何计数里
                    if (refreshJob === myJob) {
                        _refreshing.value = false
                        _refreshProgress.value = BookshelfRefreshProgress()
                    }
                    refreshTocs(silent)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit("刷新失败: ${e.message?.take(80)}")
            } finally {
                // 被新一轮 cancel 时别清掉新任务刚写上的进度/转圈
                if (refreshJob === myJob) {
                    _refreshing.value = false
                    _refreshProgress.value = BookshelfRefreshProgress()
                }
            }
        }
        job.invokeOnCompletion { cause ->
            log.finish(if (cause is CancellationException) "cancelled" else "failed")
        }
        refreshJob = job
        job.start()
    }

    /**
     * 并发刷一批书的目录，返回每本新增的章数（失败/超时记 0）。[onDone] 带上已完成的本数，给进度条用。
     * 限流与超时的理由见 [refreshAll]。
     */
    private suspend fun refreshTocs(
        books: List<BookEntity>,
        log: ShelfRefreshLog? = null,
        onDone: (Int) -> Unit = {},
    ): List<Int> = coroutineScope {
        val limiter = Semaphore(REFRESH_CONCURRENCY)
        val done = AtomicInteger(0)
        books.map { book ->
            async {
                try {
                    limiter.withPermit {
                        val rule = book.sourceId?.let { sourceRepo.getRule(it) }
                        if (rule == null) {
                            if (log != null) log.missing++
                            return@withPermit 0
                        }
                        // 单本失败/超时不能拖垮整轮 —— 几十本书里总有一两个源在抽风
                        val result = withTimeoutOrNull(TOC_REFRESH_TIMEOUT_MS) {
                            netBookRepo.refreshToc(book, rule)
                        }
                        if (result == null) {
                            if (log != null) log.timeouts++
                            return@withPermit 0
                        }
                        result.fold(
                            onSuccess = { count ->
                                if (log != null) {
                                    if (count > 0) log.updated++ else log.unchanged++
                                }
                                count
                            },
                            onFailure = {
                                log?.failure(it)
                                0
                            },
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log?.failure(e)
                    0
                } finally {
                    onDone(done.incrementAndGet())
                }
            }
        }.awaitAll()
    }

    companion object {
        /** 「未分组」这一档的哨兵值 —— 它和「全部」(null) 不是一回事 */
        const val UNGROUPED = "\u0000ungrouped"

        /** 单本追更超时；与换源单源搜索同量级，避免一个吊源拖死整轮下拉 */
        private const val TOC_REFRESH_TIMEOUT_MS = 30_000L

        /** PullToRefresh 指示器展示时长；之后靠顶栏进度条告知仍在刷 */
        private const val REFRESH_INDICATOR_MS = 500L

        private const val REFRESH_CONCURRENCY = 4
    }

    /** 和首批书一起就绪后再排内容，避免先出现一次默认网格。 */
    val layout = appPrefs.bookshelfLayoutState
    val columns = appPrefs.bookshelfColumnsState
    val listShowCover = appPrefs.bookshelfListShowCoverState
    val sort = appPrefs.bookshelfSortState
    val sortAscending = appPrefs.bookshelfSortAscendingState
    val showSortEntry = appPrefs.bookshelfShowSortEntryState

    /** 书架上捏合换了一档 */
    fun setColumns(columns: Int) {
        viewModelScope.launch { appPrefs.setBookshelfColumns(columns) }
    }

    /** 切换书架排序：点当前排序则反转升降序，点其他排序切至该维度的默认方向。 */
    fun selectSort(picked: BookshelfSort) {
        val currentSort = sort.value ?: BookshelfSort.RECENT_READ
        val currentAsc = sortAscending.value ?: currentSort.defaultAscending
        val nextAsc = if (picked == currentSort) !currentAsc else picked.defaultAscending
        viewModelScope.launch { appPrefs.setBookshelfSort(picked, nextAsc) }
    }

    /** Room 送来的书架，null 表示首批数据正在读取。 */
    private val shelf: StateFlow<List<BookEntity>?> = bookRepo.books
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val messages = MessageBus()
    internal val localUpdates = LocalUpdateController(viewModelScope, bookRepo, messages)

    // ---- 首次启动 ----

    /** null = 还没读到；见 AppPrefs.onboardedState */
    val onboarded: StateFlow<Boolean?> = appPrefs.onboardedState

    fun finishOnboarding() {
        viewModelScope.launch { appPrefs.setOnboarded() }
    }

    init {
        // 书架上一出现书（导入了、WebDAV 恢复下来了、老用户升级上来本来就有）就算走过欢迎页，以后不再出现
        viewModelScope.launch {
            if (appPrefs.onboardedState.filterNotNull().first()) return@launch
            shelf.filterNotNull().first { it.isNotEmpty() }
            appPrefs.setOnboarded()
        }
    }

    // ---- 分组 ----

    /** null = 全部；"" 也是一个真实分组（未分组的书） */
    private val _group = MutableStateFlow<String?>(null)
    fun setGroup(g: String?) { _group.value = g }

    // ---- 多维标签筛选（与书架分组正交） ----

    private val _tagFilter = MutableStateFlow(BookTagFilter.EMPTY)
    val tagFilter: StateFlow<BookTagFilter> = _tagFilter.asStateFlow()

    fun setTagFilter(filter: BookTagFilter) { _tagFilter.value = filter }
    fun clearTagFilter() { _tagFilter.value = BookTagFilter.EMPTY }
    fun removeIncludedTag(tagId: String) { _tagFilter.update { it.removeIncludedTag(tagId) } }
    fun removeExcludedTag(tagId: String) { _tagFilter.update { it.removeExcludedTag(tagId) } }
    fun removeExcludedGroup(groupId: String) { _tagFilter.update { it.removeExcludedGroup(groupId) } }
    fun clearUntaggedOnly() { _tagFilter.update { it.copy(untaggedOnly = false) } }

    // ---- 隐藏 ----

    /**
     * 是否处于隐藏区（显示隐藏的书 + 底部那颗隐藏区胶囊）。
     *
     * **进程内状态，不落库** —— 退出 App 就复位。落库的话「隐藏」就形同虚设：
     * 用户看完一次，开关一直开着，那些书就再也没被隐藏过。
     *
     * 打开隐藏区 = 就是要看隐藏的书，不再另设「显不显」开关。收起就整区退出。
     */
    private val _showHidden = MutableStateFlow(false)
    val showHidden: StateFlow<Boolean> = _showHidden.asStateFlow()

    /**
     * 「退出 App 就复位」得真的发生。书架是根页面，它的 ViewModel 跟着 Activity 活：
     * Android 12 起在根页按返回只是把任务挪到后台，按 Home、切最近任务更是如此 —— 进程不死，
     * 隐藏区就一直开着，下一个拿起手机的人不用验证就看得到。
     *
     * 跟的是**整个 App** 退到后台（ProcessLifecycleOwner），不是书架页自己的生命周期：
     * 从隐藏区点开一本书进阅读页，书架页也会 stop，那时收起只会逼用户读完回来再验证一次。
     */
    private val collapseHiddenOnBackground = object : DefaultLifecycleObserver {
        override fun onStop(owner: LifecycleOwner) = collapseHiddenAll()
        override fun onStart(owner: LifecycleOwner) { scanWatchedFolders() }
    }


    override fun onCleared() {
        ProcessLifecycleOwner.get().lifecycle.removeObserver(collapseHiddenOnBackground)
    }

    /** 首次读到偏好前保持未知，不能把未就绪当成用户关闭了验证。 */
    val hiddenRequireAuth: StateFlow<Boolean?> = appPrefs.hiddenRequireAuth
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * 验证过了才允许进来。
     *
     * 返回这一下有没有书要并回**当前**列表（当前分组下确有被藏的书）—— 界面据此决定要不要回到顶部。
     * 没有的话列表一本不变，回顶反而把人从原处拽走：第一次想藏书，正是先进隐藏区、再去长按那本书。
     */
    fun openHiddenPanel(): Boolean {
        _showHidden.value = true
        val g = _group.value
        return shelf.value.orEmpty().any { it.hidden && it.inBookshelfGroup(g) }
    }

    /** 「展开需验证」只在隐藏区胶囊上露面，所以设置这件事归书架管，而不是设置页 */
    fun setHiddenRequireAuth(on: Boolean) {
        viewModelScope.launch { appPrefs.setHiddenRequireAuth(on) }
    }

    /** 退出隐藏区：胶囊收起，隐藏的书也藏回去 */
    fun collapseHiddenAll() {
        _showHidden.value = false
        _dedupIncludeHidden.value = true
    }

    // ---- 重复的书 ----

    /**
     * 整理面板里「包含隐藏的书」。只在隐藏区展开时才有这个开关、才起作用（见 [duplicateGroups]）；
     * 默认开：进得了隐藏区，就是要连隐藏的一起整理 —— 最常见的重复正是「藏着一本、上锁时又加了一本」。
     * 隐藏区一收起就复位，下回进来还是开着的。
     */
    private val _dedupIncludeHidden = MutableStateFlow(true)
    val dedupIncludeHidden: StateFlow<Boolean> = _dedupIncludeHidden.asStateFlow()

    fun setDedupIncludeHidden(on: Boolean) {
        _dedupIncludeHidden.value = on
    }

    /**
     * 书架上的重复（见 [findDuplicates]）。隐藏区收着时隐藏的书**一本都不进来**：一本看得见的和一本藏着的重复，
     * 提示「有 1 组重复」就等于替旁人说「这儿还藏着一本」（[shelfDuplicates]）。
     * 整个书架两两比，挪到 Default 上算，别占主线程。
     */
    val duplicateGroups: StateFlow<List<DuplicateGroup>> =
        combine(shelf, _showHidden, _dedupIncludeHidden) { list, showHidden, include ->
            shelfDuplicates(list.orEmpty(), includeHidden = showHidden && include)
        }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 「都保留」过的书，见 [setDuplicatesKept] */
    val duplicateKeptIds: StateFlow<Set<String>> = appPrefs.duplicateKeptIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /**
     * 「继续阅读」下面那张提示卡要提的组；空 = 不出卡。
     *
     * 「都保留」过的组不提（那是用户认过的）；其余的组里，只要有一本书不在 ✕ 过的那批里就出卡 ——
     * ✕ 掉的是「这一批」，以后再多出一份才又冒出来（[hasFreshDuplicates]）。设置里关了提示就一直空着。
     */
    val duplicateHint: StateFlow<List<DuplicateGroup>> =
        combine(duplicateGroups, duplicateKeptIds, appPrefs.duplicateDismissedIds, appPrefs.duplicateHintEnabled) {
                groups, kept, dismissed, enabled ->
            if (!enabled) return@combine emptyList()
            val open = groups.filter { g -> !g.books.all { it.id in kept } }
            if (hasFreshDuplicates(open, dismissed)) open else emptyList()
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 书源 id → 名称：整理面板里网络书的主行 */
    val sourceNames: StateFlow<Map<String, String>> = sourceRepo.sources
        .map { list -> list.associate { it.id to it.name } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /** 提示卡上的 ✕：这一批不再提示 */
    fun dismissDuplicateHint() {
        val ids = duplicateHint.value.flatMap { g -> g.books.map { it.id } }
        if (ids.isEmpty()) return
        viewModelScope.launch { appPrefs.addDuplicateDismissed(ids, shelfIds()) }
    }

    /** 整理面板里的「都保留」/「整理这组」 */
    fun setDuplicatesKept(group: DuplicateGroup, kept: Boolean) {
        val ids = group.books.map { it.id }
        viewModelScope.launch {
            if (kept) appPrefs.addDuplicateKept(ids, shelfIds()) else appPrefs.removeDuplicateKept(ids)
        }
    }

    /** 整理面板里的「删除 N 本」 */
    fun mergeDuplicates(merges: List<DuplicateMerge>) {
        if (merges.isEmpty()) return
        viewModelScope.launch {
            val n = bookRepo.mergeDuplicates(merges)
            messages.emit(if (n > 0) "已删除 $n 本重复的书" else "这些书已经不在书架上了")
        }
    }

    private fun shelfIds(): Set<String> = shelf.value.orEmpty().mapTo(HashSet()) { it.id }

    /**
     * 开书那一刻的书架视觉快照，冻结期间 [content] 照它摆。
     *
     * 书架按「最近读 / 打开」排序，而开书当场就会 markOpened。只冻结 ID 顺序仍会让顶部继续阅读卡片
     * 和书籍实体在返回动画下方先更新，随后再触发一次网格重排。这里把可见实体、顺序和顶部卡片身份
     * 一起冻结，等最后一轮返回动画完成后再一次性释放。
     */
    private val frozenShelf = MutableStateFlow<ShelfVisualSnapshot?>(null)

    fun freezeShelfOrder(visibleBooks: List<BookEntity>, continuingBookId: String? = null) {
        // 快速连续进出时沿用第一轮快照，避免每次点书都重新改变返回中的视觉状态。
        if (frozenShelf.value == null) {
            frozenShelf.value = ShelfVisualSnapshot(
                books = visibleBooks.toList(),
                continuingBookId = continuingBookId
                    ?: visibleBooks.asSequence()
                        .filter { it.lastActiveAt() > 0L }
                        .maxWithOrNull(compareBy<BookEntity> { it.lastActiveAt() }.thenBy { it.addedAt })
                        ?.id,
            )
        }
    }

    fun releaseShelfOrder() {
        frozenShelf.value = null
    }

    private data class TagDbState(
        val groups: List<TagGroupEntity> = emptyList(),
        val tags: List<TagEntity> = emptyList(),
        val bookTags: List<BookTagEntity> = emptyList(),
    )

    private val tagDbState = combine(tagRepo.groups, tagRepo.tags, tagRepo.bookTags) { g, t, bt ->
        TagDbState(g, t, bt)
    }

    private data class ShelfFilterInputs(
        val group: String?,
        val showHidden: Boolean,
        val frozen: ShelfVisualSnapshot?,
        val tagFilter: BookTagFilter,
        val sort: BookshelfSort,
        val sortAscending: Boolean,
    )

    private val sortConfig = combine(sort, sortAscending) { s, asc ->
        val resolvedSort = s ?: BookshelfSort.RECENT_READ
        resolvedSort to (asc ?: resolvedSort.defaultAscending)
    }

    internal val content: StateFlow<BookshelfContent?> =
        combine(
            shelf,
            tagDbState,
            combine(_group, _showHidden, frozenShelf, _tagFilter, sortConfig) { g, hidden, frozen, tf, (s, asc) ->
                ShelfFilterInputs(g, hidden, frozen, tf, s, asc)
            },
        ) { list, tagDb, inputs ->
            list?.let {
                bookshelfContent(
                    allBooks = it,
                    group = inputs.group,
                    showHidden = inputs.showHidden,
                    frozen = inputs.frozen,
                    tagGroups = tagDb.groups,
                    tags = tagDb.tags,
                    bookTags = tagDb.bookTags,
                    tagFilter = inputs.tagFilter,
                    sort = inputs.sort,
                    sortAscending = inputs.sortAscending,
                )
            }
        }
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    internal suspend fun chapterTitle(bookId: String, index: Int): String? = chapterDao.get(bookId, index)?.title

    // ---- 多选 ----

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _creatingSeries = MutableStateFlow(false)
    val creatingSeries = _creatingSeries.asStateFlow()

    fun createSeries(title: String, ids: List<String>, onCreated: () -> Unit) {
        if (_creatingSeries.value) return
        _creatingSeries.value = true
        viewModelScope.launch {
            try {
                bookRepo.saveLocalSeries(title, ids)
                clearSelection()
                onCreated()
                messages.emit("已创建合订本")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "无法创建合订本")
            } finally {
                _creatingSeries.value = false
            }
        }
    }

    init {
        // 多选只对**看得见的**书生效。选了几本再切分组、或收起隐藏区，看不见的书还留在选中集合里，
        // 「删除 N 本」就会把它们一起删掉 —— 用户根本不知道自己选过。可见列表一变就把选中收窄。
        viewModelScope.launch {
            content.filterNotNull().collect { snapshot ->
                val currentGroup = _group.value
                if (currentGroup != null && currentGroup != UNGROUPED && currentGroup !in snapshot.groups) {
                    _group.compareAndSet(currentGroup, null)
                }
                val currentFilter = _tagFilter.value
                if (currentFilter != snapshot.tagFilter) {
                    _tagFilter.compareAndSet(currentFilter, snapshot.tagFilter)
                }
                if (_selected.value.isEmpty()) return@collect
                val ids = snapshot.books.mapTo(HashSet()) { it.id }
                _selected.update { sel -> if (ids.containsAll(sel)) sel else sel.filterTo(LinkedHashSet()) { it in ids } }
            }
        }
    }

    fun toggleSelect(id: String) {
        _selected.value = _selected.value.let { if (id in it) it - id else it + id }
    }

    /** 从长按菜单点「多选」：带着这本书进多选态 */
    fun startSelection(id: String) {
        _selected.value = setOf(id)
    }

    fun selectAll() {
        // 只全选**当前可见**的（分组筛选 + 隐藏区过滤之后）——
        // 否则「未分组」下点全选再删除，会把别的分组里的书一并删掉
        // 隐藏区收起后，新快照可能还没到，不能把旧快照里的隐藏书重新勾上。
        val includeHidden = showHidden.value
        _selected.value = content.value?.books.orEmpty().mapNotNullTo(LinkedHashSet()) {
            if (includeHidden || !it.hidden) it.id else null
        }
    }

    fun clearSelection() {
        _selected.value = emptySet()
    }

    fun deleteSelected() {
        val ids = _selected.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            bookRepo.deleteBooks(ids)
            clearSelection()
            messages.emit("已删除 ${ids.size} 本")
        }
    }

    fun editGroups(bookId: String?, changes: Map<String, Boolean>) {
        val ids = if (bookId == null) _selected.value else setOf(bookId)
        if (ids.isEmpty()) return
        viewModelScope.launch {
            bookRepo.editGroups(ids, changes)
            if (bookId == null) clearSelection()
            messages.emit("已更新 ${ids.size} 本书的分组")
        }
    }

    fun editTags(bookId: String?, changes: Map<String, Boolean>) {
        val ids = if (bookId == null) _selected.value else setOf(bookId)
        if (ids.isEmpty() || changes.isEmpty()) return
        viewModelScope.launch {
            try {
                tagRepo.editBookTags(ids, changes)
                if (bookId == null) clearSelection()
                messages.emit("已更新 ${ids.size} 本书的标签")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "更新标签失败")
            }
        }
    }

    fun quickAddTagForBooks(
        name: String,
        groupId: String,
        bookIds: List<String>,
        onCreated: (String) -> Unit = {},
    ) {
        viewModelScope.launch {
            try {
                val created = tagRepo.createTagAndAssign(name, groupId, bookIds)
                onCreated(created.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "添加标签失败")
            }
        }
    }

    fun setHiddenSelected(hidden: Boolean) {
        val ids = _selected.value
        if (ids.isEmpty()) return
        viewModelScope.launch {
            bookRepo.setHiddenAll(ids, hidden)
            clearSelection()
            messages.emit(
                if (hidden) "已隐藏 ${ids.size} 本。长按顶栏「书架」标题可以找回"
                else "已取消隐藏 ${ids.size} 本"
            )
        }
    }

    // ---- 单本操作（长按菜单） ----

    fun removeBooks(ids: List<String>, clearFiles: Boolean, deleteCompletely: Boolean = false) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            try {
                if (deleteCompletely) {
                    bookRepo.deleteBooks(ids)
                    clearSelection()
                    messages.emit("已彻底删除${if (ids.size > 1) " ${ids.size} 本" else ""}")
                } else {
                    bookRepo.removeFromShelf(ids, clearFiles)
                    clearSelection()
                    messages.emit("已移出书架${if (ids.size > 1) " ${ids.size} 本" else ""}，阅读记录已保留")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit("${if (deleteCompletely) "彻底删除" else "移出书架或清理文件"}失败：${e.message ?: "请重试"}")
            }
        }
    }

    fun deleteBook(id: String) {
        viewModelScope.launch { bookRepo.deleteBook(id) }
    }

    fun setHidden(bookId: String, hidden: Boolean) {
        viewModelScope.launch {
            bookRepo.setHidden(bookId, hidden)
            messages.emit(
                // 找回的路必须在这里说清楚 —— 入口是个不可见的手势，
                // 不当场告诉他，他就再也想不起来了
                if (hidden) "已隐藏。长按顶栏「书架」标题可以找回"
                else "已取消隐藏"
            )
        }
    }

    private val _importing = MutableStateFlow(false)
    val importing: StateFlow<Boolean> = _importing.asStateFlow()
    internal val migration = ShelfMigration(viewModelScope, shelfImporter, _importing)

    internal val importReview = ImportReviewController(viewModelScope, folderLibrary, messages, localUpdates, _importing)

    private fun beginImport(method: String, count: Int, previewId: Int? = null): DiagnosticTrace? {
        val trace = DiagnosticTrace("bookshelf.import.end", method)
        UsageLog.event("bookshelf.import.request", "count" to count, "method" to method,
            "trace_id" to trace.id, "preview_id" to previewId)
        // 空目录选择仍可保存自动扫描设置。
        trace.outcome = when {
            method == "file" && count == 0 -> "empty"
            !_importing.compareAndSet(false, true) -> "busy"
            else -> return trace
        }
        trace.finish()
        return null
    }

    private fun DiagnosticTrace.summarize(result: FolderImportSummary) {
        this["added"] = result.added
        this["skipped"] = result.skipped
        this["failed"] = result.failed
        this["review"] = result.reviews
        val processed = result.added + result.skipped + result.failed + result.reviews
        this["processed"] = processed
        outcome = when {
            processed == 0 -> "empty"
            result.failed == processed -> "failed"
            result.failed > 0 -> "partial"
            result.reviews > 0 -> "review"
            else -> "ok"
        }
    }

    fun importBooks(uris: List<Uri>) {
        val trace = beginImport("file", uris.size) ?: return
        viewModelScope.launch {
            try {
                val result = trace.record { folderLibrary.importFiles(uris, trace.id).also { trace.summarize(it) } }
                val message = when {
                    result.failed > 0 || result.reviews > 0 -> result.counts
                    result.skipped == 0 -> "已导入 ${result.added} 本"
                    result.added == 0 -> if (result.skipped == 1) "这本书已在书架" else "这些书已在书架"
                    else -> "${result.counts}（已在书架）"
                }
                importReview.present(result, message)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message?.take(80) ?: "导入失败，请稍后重试")
            } finally {
                _importing.value = false
            }
        }
    }

    val watchedFolders = folderLibrary.folders
    private var watchedScanJob: Job? = null
    private val _scanningFolders = MutableStateFlow(false)
    val scanningFolders = _scanningFolders.asStateFlow()
    fun scanWatchedFolders(manual: Boolean = false) {
        val trace = DiagnosticTrace("bookshelf.folder_scan.end", if (manual) "manual" else "auto")
        UsageLog.event("bookshelf.folder_scan", "trace_id" to trace.id, "manual" to manual,
            "enabled" to watchedFolders.value.count { it.enabled })
        if (watchedScanJob?.isActive == true) {
            trace.outcome = "busy"
            return trace.finish()
        }
        watchedScanJob = viewModelScope.launch {
            _scanningFolders.value = true
            try {
                val results = trace.record { folderLibrary.scan(manual, trace) }
                results.sortedBy { it.report != null }.forEach(importReview::notify)
                if (manual && results.isEmpty()) messages.emit("扫描完成，没有新书")
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { messages.emit("扫描目录失败：${e.message?.take(80)}")
            } finally { _scanningFolders.value = false }
        }
    }
    init {
        ProcessLifecycleOwner.get().lifecycle.addObserver(collapseHiddenOnBackground)
    }

    fun setWatchedFolderEnabled(uri: String, on: Boolean) {
        viewModelScope.launch {
            runCatching { folderLibrary.setEnabled(uri, on) }
                .onSuccess { if (on) scanWatchedFolders() }
                .onFailure { if (it is CancellationException) throw it; messages.emit("保存目录设置失败") }
        }
    }
    fun removeWatchedFolder(uri: String) {
        viewModelScope.launch {
            runCatching { folderLibrary.remove(uri) }
                .onFailure { if (it is CancellationException) throw it; messages.emit("移除目录失败") }
        }
    }
    fun importFolder(state: FolderImportState.Ready, grouped: Boolean, watch: Boolean) {
        val selected = state.books.filter { it.uri in state.selected }
        val trace = beginImport("folder", selected.size, state.previewId) ?: return
        trace["watch"] = watch
        viewModelScope.launch {
            try {
                val result = trace.record {
                    folderLibrary.importSelection(
                        state.treeUri, state.folderName, selected, state.books, grouped, watch, state.truncated, trace.id,
                    ).also { trace.summarize(it) }
                }
                val summary = result.message + if (watch) "；已开启目录自动扫描" else ""
                importReview.present(result, summary)
                if (watch) scanWatchedFolders()
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { messages.emit("导入目录失败：${e.message?.take(80)}")
            } finally { _importing.value = false }
        }
    }

    // ---------- 选文件夹导入 ----------

    private val _folderImport = MutableStateFlow<FolderImportState?>(null)
    /** 文件夹导入面板；null = 没开 */
    val folderImport: StateFlow<FolderImportState?> = _folderImport.asStateFlow()
    private var folderScanJob: Job? = null

    /**
     * 选好文件夹：先开面板转圈（「正在查找… 已找到 N 本」），找完列出来让人勾。
     *
     * 预览不靠文件名判断重复：确认后由仓库按书名与作者判断，避免误跳过尚未导入的 EPUB。
     */
    fun scanFolder(treeUri: Uri) {
        folderScanJob?.cancel()
        _folderImport.value = FolderImportState.Scanning(found = 0)
        folderScanJob = viewModelScope.launch {
            try {
                val trace = DiagnosticTrace("bookshelf.folder_preview", "scan")
                val scan = trace.record {
                    folderScanner.scan(treeUri) { found ->
                        trace["found"] = found
                        // 在 IO 线程上回调；面板已经关了（值不再是 Scanning）就别再把它开回来
                        _folderImport.update { if (it is FolderImportState.Scanning) FolderImportState.Scanning(found) else it }
                    }.also {
                        trace["found"] = it.books.size
                        trace["truncated"] = it.truncated
                        if (it.truncated) trace.outcome = "truncated"
                    }
                }
                // EPUB 文件名未必等于元数据书名，单靠文件名也无法确认作者。
                // 不在预览里把疑似同名书默认排除，实际导入时由仓库按书名与作者去重。
                val onShelf = emptySet<Uri>()
                _folderImport.value = FolderImportState.Ready(
                    treeUri = treeUri,
                    autoScan = watchedFolders.value.any { it.uri == treeUri.toString() && it.enabled },
                    groupByFolder = watchedFolders.value.firstOrNull { it.uri == treeUri.toString() }?.groupByFolder ?: true,
                    folderName = scan.folderName,
                    books = scan.books,
                    onShelf = onShelf,
                    selected = scan.books.mapTo(HashSet()) { it.uri } - onShelf,
                    truncated = scan.truncated,
                    previewId = trace.id,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _folderImport.value = null
                messages.emit("读取文件夹失败: ${e.message?.take(80) ?: "未知错误"}")
            }
        }
    }

    fun toggleFolderBook(uri: Uri) {
        val s = _folderImport.value as? FolderImportState.Ready ?: return
        _folderImport.value = s.copy(selected = if (uri in s.selected) s.selected - uri else s.selected + uri)
    }

    /** 全选 / 全不选：管的是没在书架上的那些；已在书架的要导得一本本勾 */
    fun setAllFolderBooks(selected: Boolean) {
        val s = _folderImport.value as? FolderImportState.Ready ?: return
        val notOnShelf = s.books.mapTo(HashSet()) { it.uri } - s.onShelf
        _folderImport.value = s.copy(
            selected = if (selected) s.selected + notOnShelf else s.selected - notOnShelf,
        )
    }

    /** 面板收起（退场动画播完）：还在找就别找了 */
    fun dismissFolderImport() {
        folderScanJob?.cancel()
        _folderImport.value = null
    }
}

/** 文件夹导入面板的两种样子 */
sealed interface FolderImportState {
    /** 还在找；[found] 是已经找到几本 */
    data class Scanning(val found: Int) : FolderImportState

    /**
     * @param onShelf 预览阶段已确认在架的文件；无法确认时留空，导入时按元数据去重
     * @param truncated 扫描触及书籍数量或目录深度上限
     */
    data class Ready(
        val treeUri: Uri,
        val autoScan: Boolean = false,
        val groupByFolder: Boolean = true,
        val folderName: String,
        val books: List<FolderBook>,
        val onShelf: Set<Uri>,
        val selected: Set<Uri>,
        val truncated: Boolean,
        val previewId: Int? = null,
    ) : FolderImportState
}
