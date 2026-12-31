package com.radium.inkwell.ui.preview

import com.radium.inkwell.ui.reader.chapterFailureCategory
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.util.DiagnosticTrace
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.core.source.RemoteBookDetail
import com.radium.inkwell.core.source.RemoteChapter
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.core.source.bookNameAndAuthor
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.repo.AutoSourceSwitcher
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.BookSourceRepository
import com.radium.inkwell.data.repo.NetBookRepository
import com.radium.inkwell.data.repo.ReadStage
import com.radium.inkwell.data.repo.bookKey
import com.radium.inkwell.data.repo.netBookId
import com.radium.inkwell.ui.bookshelf.ShelfIndex
import com.radium.inkwell.ui.bookshelf.searchableShelf
import com.radium.inkwell.ui.components.MessageBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

data class BookPreviewUiState(
    val loading: Boolean = true,
    /** 详情/目录抓取失败；允许重试或切换预览来源 */
    val error: String? = null,
    val sourceName: String = "",
    val title: String = "",
    val author: String = "",
    val coverUrl: String? = null,
    val intro: String? = null,
    val chapters: List<RemoteChapter> = emptyList(),
    val inShelf: Boolean = false,
    val switchOnRead: Boolean = false,
    /** 入库/跳转进行中，按钮置灰防重复点击 */
    val busy: Boolean = false,
    /**
     * 这次入库是为了「开始阅读」（试读入库）而不是「加入书架」。转圈落在用户点的那颗按钮上：
     * 从前只看 [busy]，点「开始阅读」转的却是「加入书架」，像是点错了、又像是被偷偷加进了书架。
     */
    val busyForReading: Boolean = false,
    /** 与 [currentSource] 共用排好序的结果，保留来源名、网址和最新章，筛选时不改变原下标。 */
    val sources: List<SearchResult> = emptyList(),
    val currentSource: Int = 0,
    /** 加载中的说明；试第二个源时换成「正在尝试其他书源」 */
    val loadingLabel: String = "正在获取详情与目录…",
)

/**
 * 换源候选的进程内暂存（大 payload 不进路由参数，CLAUDE.md「导航」一节）。
 *
 * 一本热门书能在几十甚至上百个书源里搜到，整份 `List<SearchResult>` 里最占地方的是每条各自的
 * `intro`（一整段简介）。这份数据从前是塞在导航参数里的，而路由参数会随返回栈进
 * `onSaveInstanceState` —— 那条路走 Binder，撑爆就是 TransactionTooLargeException 崩溃，
 * 而且崩在「切后台再回来」这种用户完全无法自证的时刻。
 *
 * 进程被杀后这里取不到，预览页退化成「只有当前这个源」：页面照常打开、加书架照常，
 * 只是换源列表少了别的候选。比崩溃好得多。
 */
object BookPreviewCandidates {
    /** 返回栈里可能同时躺着好几个预览页，留一小窗；超出按最久未用淘汰，别让它无限涨 */
    private const val MAX_ENTRIES = 16

    private val map = object : LinkedHashMap<String, List<SearchResult>>(0, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, List<SearchResult>>) =
            size > MAX_ENTRIES
    }

    /** 「同一本书」的键，与书架/搜索合并用的是同一套（书名+作者） */
    private fun keyOf(title: String, author: String?) = "${title.trim()}|${author?.trim().orEmpty()}"

    fun keyOf(r: SearchResult): String = keyOf(r.title, r.author)

    /** 仅用于自动换源排序。正文仍用当前启用的规则重新搜索、核对书名作者并试读目标章节。 */
    internal fun sourceIds(title: String, author: String?): Set<String> =
        get(keyOf(title, author)).orEmpty().mapTo(HashSet()) { it.sourceId }

    @Synchronized
    fun put(results: List<SearchResult>) {
        results.firstOrNull()?.let { map[keyOf(it)] = results }
    }

    @Synchronized
    fun get(key: String): List<SearchResult>? = map[key]
}

/**
 * 网络书籍预览页：先看简介与目录，再决定加书架或直接读。
 * 「直接读」只落库供翻页，不上书架；退出阅读时再问要不要留下。
 *
 * [result] 是搜索/发现给出的那条结果。不少 JSON API 书源的「详情页」其实只是目录接口，
 * 解析不出书名/作者/封面 —— 这些字段一律回落到它。
 */
class BookPreviewViewModel(
    /** 同一本书在各个书源下的搜索结果；首个是代表书源 */
    private val candidates: List<SearchResult>,
    private val sourceRepo: BookSourceRepository,
    private val netBookRepo: NetBookRepository,
    private val bookRepo: BookRepository,
) : ViewModel(), KoinComponent {

    /**
     * 只为读「隐藏区上没上锁」这一个开关，从 Koin 现取，
     * 不为它再加一个构造参数。
     */
    private val appPrefs: AppPrefs by inject()

    /** 当前用的是第几个书源；[ordered] 已按健康度排过，0 就是优先试的那个 */
    private var current = 0
    private var ordered: List<SearchResult> = candidates
    private var didRank = false
    /** 只有首次加载才自动试后面的源；用户手动换源就尊重他的选择 */
    private var autoTryOthers = true
    /** 返回预览时不要把正文里刚换好的来源再换回去。 */
    private var manualChoicePending = false
    private var sourceRevisions = emptyMap<String, Long>()

    private val result: SearchResult get() = ordered[current]

    private suspend fun selectedRule(sourceId: String) =
        sourceRevisions[sourceId]?.let { sourceRepo.candidateRule(sourceId, it) }

    /** 换到另一个书源重新加载 —— 一个源挂了不该让人卡死在报错页 */
    fun switchSource(index: Int) {
        if (index !in ordered.indices || _state.value.busy) return
        autoTryOthers = false
        manualChoicePending = true
        if (index == current && detail != null) {
            _state.value = _state.value.withShelf()
            return
        }
        current = index
        detail = null
        load()
    }

    private val _state = MutableStateFlow(BookPreviewUiState())
    val state: StateFlow<BookPreviewUiState> = _state.asStateFlow()

    val messages = MessageBus()

    /** 发出 bookId，由页面导航到阅读器 */
    private val _openReader = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val openReader: SharedFlow<String> = _openReader

    private var detail: RemoteBookDetail? = null
    private var loadJob: kotlinx.coroutines.Job? = null
    private var previewId = 0
    /** 书架此刻的索引；详情抓回来时拿它判「已在书架」，不必再查一遍库 */
    private var shelf = ShelfIndex()

    init {
        load()
        // 书架变动时实时刷新"已在书架"（本页刚加、别处加删、跨书源加了同名书都算）。
        // 隐藏区上了锁时隐藏的书不算 —— 见 searchableShelf
        viewModelScope.launch {
            searchableShelf(bookRepo, appPrefs).collect { index ->
                shelf = index
                _state.value = _state.value.withShelf()
            }
        }
    }

    private fun BookPreviewUiState.withShelf(): BookPreviewUiState {
        val onShelf = shelf.contains(title, author, result.sourceId, result.bookUrl)
        return copy(
            inShelf = onShelf,
            switchOnRead = manualChoicePending && onShelf && !shelf.containsSource(result.sourceId, result.bookUrl),
        )
    }

    fun load() {
        if (_state.value.busy) return
        // 快速换源时掐掉上一个源的慢请求：否则它后到会把旧源详情盖在新源标签下
        loadJob?.cancel()
        val traceId = DiagnosticTrace.nextId()
        previewId = traceId
        loadJob = viewModelScope.launch {
            if (!didRank) {
                val enabled = sourceRepo.getEnabledForSwitch(candidates.mapTo(HashSet()) { it.sourceId })
                sourceRevisions = enabled.associate { it.rule.id to it.revision }
                ordered = AutoSourceSwitcher.rankSearchResults(candidates, enabled)
                didRank = true
                current = 0
            }
            val tryIndices = if (autoTryOthers) {
                ordered.indices.drop(current).take(MAX_SOURCE_TRIES)
            } else {
                listOf(current)
            }
            var lastError: String? = null
            for (index in tryIndices) {
                current = index
                val r = ordered[index]
                // 详情还没到手时先用搜索结果占位，页面不至于空着
                _state.value = BookPreviewUiState(
                    loading = true,
                    sourceName = r.sourceName,
                    title = r.title,
                    author = r.author.orEmpty(),
                    coverUrl = r.coverUrl,
                    intro = r.intro,
                    sources = ordered,
                    currentSource = current,
                    loadingLabel = if (index != tryIndices.first()) {
                        "正在尝试其他来源…"
                    } else {
                        "正在获取详情与目录…"
                    },
                )
                val trace = DiagnosticTrace("preview.candidate", "source", traceId)
                trace["source"] = UsageLog.reference(r.sourceId)
                trace["index"] = index
                trace["manual"] = manualChoicePending
                try {
                    val rule = if (manualChoicePending) selectedRule(r.sourceId) else sourceRepo.getRule(r.sourceId)
                    if (rule == null) {
                        trace.fail(if (manualChoicePending) "source_changed" else "source_missing")
                        lastError = if (manualChoicePending) "来源已变更，请重新搜索" else "来源不存在或已被删除"
                        continue
                    }
                    // 超时必须跟 fetch 脱钩：withTimeoutOrNull { fetch() } 会等被取消的 fetch
                    // 真正停下来。书源 JS / 灾难性正则不理会取消，这一等就是「一直加载」。
                    // 丢到旁边的 async 里，超时只取消 await，页面立刻试下一个；
                    // TimeoutCancellationException 是 CancellationException 的子类，
                    // 当成整页取消往外抛会让 loading 停在 true（WebView 渲染超时就会这样）。
                    trace.stage = "detail"
                    val started = System.nanoTime()
                    var pendingStage = ReadStage.DETAIL
                    val deferred = async {
                        try {
                            Result.success(netBookRepo.fetchDetailAndToc(rule, r.bookUrl, r.variables) {
                                pendingStage = ReadStage.TOC
                                trace.stage = "toc"
                                trace["detail_ms"] = (System.nanoTime() - started) / 1_000_000
                            })
                        } catch (e: TimeoutCancellationException) {
                            Result.failure(e)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Result.failure(e)
                        }
                    }
                    val outcome = withTimeoutOrNull(DETAIL_TIMEOUT_MS) { deferred.await() }
                    if (outcome == null) {
                        trace.fail("timeout")
                        deferred.cancel()
                        netBookRepo.recordReadTimeout(rule, pendingStage)
                        lastError = "来源响应超时"
                        continue
                    }
                    val fetched = outcome.getOrElse { e ->
                        trace.fail(chapterFailureCategory(e))
                        lastError = e.message?.take(120) ?: "加载失败"
                        null
                    } ?: continue
                    try {
                        val (d, toc) = fetched
                        trace["chapters"] = toc.size
                        if (toc.isEmpty()) {
                            trace.fail("empty_toc")
                            lastError = "目录解析为空"
                            continue
                        }
                        trace.stage = "publish"
                        detail = d
                        // 和入库同一套取法：页上写的、判在架用的，就是加进书架后的那一对
                        val (title, author) = bookNameAndAuthor(d, r)
                        _state.value = _state.value.copy(
                            loading = false,
                            error = null,
                            sourceName = rule.name,
                            title = title,
                            author = author,
                            coverUrl = d.coverUrl ?: r.coverUrl,
                            intro = d.intro ?: r.intro,
                            chapters = toc,
                        ).withShelf()
                        return@launch
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        trace.fail(e)
                        lastError = e.message?.take(120) ?: "加载失败"
                    }
                } catch (e: CancellationException) {
                    trace.outcome = "cancelled"
                    throw e
                } catch (e: Exception) {
                    trace.fail(e)
                    throw e
                } finally {
                    trace.finish()
                }
            }
            // 自动试源全失败：回到质量最好的那个，重试从它再走一遍
            if (autoTryOthers) current = 0
            val r = ordered.getOrNull(current)
            _state.value = BookPreviewUiState(
                loading = false,
                error = lastError ?: "加载失败",
                sourceName = r?.sourceName.orEmpty(),
                title = r?.title.orEmpty(),
                author = r?.author.orEmpty(),
                coverUrl = r?.coverUrl,
                intro = r?.intro,
                sources = ordered,
                currentSource = current,
            )
        }
    }

    fun addToShelf() = openOrAdd(inShelf = true)

    /** chapterIndex < 0 表示接着上次读（新书即第一章） */
    fun read(chapterIndex: Int = -1) = openOrAdd(inShelf = false, chapterIndex = chapterIndex)

    private fun openOrAdd(inShelf: Boolean, chapterIndex: Int = -1) {
        val s = _state.value
        if (s.busy || s.loading || s.error != null) return
        val d = detail ?: return
        val r = result
        val manual = manualChoicePending
        // 在第一次查库前锁住预览，确保按钮、目录和即将写入的来源始终是同一份。
        _state.value = s.copy(busy = true, busyForReading = !inShelf)
        val trace = DiagnosticTrace("preview.open", "lookup", previewId)
        trace["source"] = UsageLog.reference(r.sourceId)
        trace["action"] = if (inShelf) "add" else "read"
        trace["manual"] = manual
        viewModelScope.launch {
            try {
                val existing = if (manual) selectedShelfBook(s, r) else null
                val existingId = if (manual) existing?.id else shelfBookId(s.title, s.author)
                if (inShelf && existingId != null) {
                    trace.outcome = "already_added"
                    _state.value = _state.value.copy(inShelf = true)
                    messages.emit("已在书架")
                    return@launch
                }
                if (manual) {
                    trace.stage = "source"
                    val rule = selectedRule(r.sourceId) ?: error("来源已变更，请重新搜索")
                    if (existing != null && (existing.sourceId != r.sourceId || existing.bookUrl != r.bookUrl)) {
                        check(s.switchOnRead) { "书架已更新，请重新确认来源" }
                        trace.stage = "switch"
                        netBookRepo.changeSource(
                            existing, r, rule, preview = d to s.chapters,
                            candidateRevision = sourceRevisions.getValue(r.sourceId),
                        ).getOrThrow()
                    }
                }
                trace.stage = "add"
                val bookId = existingId ?: netBookRepo.addToShelf(
                    r.sourceId, r.bookUrl, d, s.chapters, fallback = r, inShelf = inShelf,
                ).getOrThrow()
                trace["book"] = UsageLog.reference(bookId)
                if (chapterIndex >= 0) {
                    trace.stage = "position"
                    val title = s.chapters.firstOrNull { it.index == chapterIndex }?.title.orEmpty()
                    netBookRepo.setReadPosition(bookId, chapterIndex, title)
                }
                if (manual) {
                    trace.stage = "verify"
                    val saved = bookRepo.getBook(bookId)
                    check(saved != null && saved.sourceId == r.sourceId && saved.bookUrl == r.bookUrl) {
                        "书架已更新，请重新确认来源"
                    }
                    appPrefs.rememberManualSource(saved)
                    // 先加书架、再点目录时，仍要记录真正打开的那一章。
                    if (!inShelf) manualChoicePending = false
                    _state.value = _state.value.copy(switchOnRead = false)
                }
                if (inShelf) {
                    _state.value = _state.value.copy(inShelf = true)
                    messages.emit("已加入书架")
                } else {
                    trace.stage = "open"
                    _openReader.emit(bookId)
                }
            } catch (e: CancellationException) {
                trace.outcome = "cancelled"
                throw e
            } catch (e: Exception) {
                trace.fail(chapterFailureCategory(e))
                val action = if (inShelf) "加入书架失败" else "无法开始阅读"
                messages.emit("$action：${e.message?.take(80) ?: "请重试"}")
            } finally {
                trace.finish()
                _state.value = _state.value.copy(busy = false, busyForReading = false)
            }
        }
    }

    /** 只有用户明确选源时才可能改写在架书。优先认精确地址，重名、本地书和受保护的隐藏书不能擅自改写。 */
    private suspend fun selectedShelfBook(s: BookPreviewUiState, r: SearchResult): BookEntity? {
        val locked = appPrefs.hiddenRequireAuth.first()
        val books = bookRepo.books.first()
        val visible = if (locked) books.filterNot { it.hidden } else books
        visible.firstOrNull { it.sourceId == r.sourceId && it.bookUrl == r.bookUrl }?.let { return it }
        val key = bookKey(s.title, s.author)
        val matches = visible.filter { bookKey(it.title, it.author) == key }
        if (matches.isEmpty()) {
            check(!s.inShelf) { "书架已更新，请重新确认来源" }
            // 新书试读按源和地址生成 id，不能覆盖锁定的同 id 书行。
            val id = netBookId(r.sourceId, r.bookUrl)
            check(books.none { it.id == id }) { "无法使用该来源，请换个来源重试" }
            return null
        }
        check(matches.size == 1) { "书架上有多本同名书，请从书架打开目标书后换源" }
        return matches.single().also {
            check(it.type == BookType.NET) { "书架上的同名书是本地书，无法更换网络来源" }
        }
    }

    /**
     * 书架上同名同作者那本的 id。隐藏区上了锁就**不认隐藏的书**（见 [BookRepository.shelfBookIdByKey]）：
     * 否则「开始阅读」不经验证就把它打开了，「已在书架」也等于替旁人确认它藏在这儿。
     *
     * 认不出来就照常试读入库、开一本新的。只有一种情况会落回那本隐藏书：它恰好就是这个书源的
     * 这个地址（书行 id 由源 + 地址决定）。那一行保持隐藏、也不会被降成试读，书架上不会因此冒出来。
     */
    private suspend fun shelfBookId(title: String, author: String?): String? =
        bookRepo.shelfBookIdByKey(
            title,
            author,
            includeHidden = !appPrefs.hiddenRequireAuth.first(),
        )

    companion object {
        /**
         * 详情+目录两个请求。对齐正文 15s：再宽三个源串起来会超过一分钟。
         * 超时后立刻试下一个，不等挂死的 JS/正则自己结束。
         */
        private const val DETAIL_TIMEOUT_MS = 15_000L
        private const val MAX_SOURCE_TRIES = 3
    }
}
