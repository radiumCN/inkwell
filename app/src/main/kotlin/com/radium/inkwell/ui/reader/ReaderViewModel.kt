package com.radium.inkwell.ui.reader

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.util.DiagnosticTrace
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.core.model.FootnoteBody
import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.LinkTarget
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.ChapterPurifiedException
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.core.source.SourceVariables
import com.radium.inkwell.core.webdav.nativeTextHash
import com.radium.inkwell.core.util.VolumeChapterTitle
import com.radium.inkwell.data.db.dao.BookSourceHitDao
import com.radium.inkwell.data.db.dao.BookmarkDao
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.data.db.dao.ChapterDao
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ChapterEntity
import com.radium.inkwell.data.db.entity.ReplaceRuleEntity
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.BookTocRule
import com.radium.inkwell.data.prefs.ReaderPrefs
import com.radium.inkwell.data.prefs.LayoutScheme
import com.radium.inkwell.data.repo.ReaderFontStore
import com.radium.inkwell.data.repo.FontImportStage
import com.radium.inkwell.data.repo.ReadingClock
import com.radium.inkwell.data.repo.ReadingStatsRepository
import com.radium.inkwell.data.repo.UserFont
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.ProgressWriteOrder
import com.radium.inkwell.data.repo.BookRepository.ProgressTrigger
import com.radium.inkwell.data.repo.BookSourceRepository
import com.radium.inkwell.data.repo.ChapterContentCache
import com.radium.inkwell.data.repo.TEXT_ONLY_UPGRADE_INTERVAL_MS
import com.radium.inkwell.data.repo.LocalReaderBookSource
import com.radium.inkwell.data.repo.LocalRevisionSessions
import com.radium.inkwell.data.repo.NetBookRepository
import com.radium.inkwell.data.repo.NetReaderBookSource
import com.radium.inkwell.data.repo.OfflineDownloader
import com.radium.inkwell.data.repo.SourceCandidateSearch
import com.radium.inkwell.data.repo.SourceReadHealth
import com.radium.inkwell.data.repo.AutoSourceSwitcher
import com.radium.inkwell.data.repo.TitleMatch
import com.radium.inkwell.data.source.IcuChineseConverter
import com.radium.inkwell.reader.api.FlipAnimation
import com.radium.inkwell.reader.api.FlipDirection
import com.radium.inkwell.reader.api.ReadPosition
import com.radium.inkwell.reader.api.ReaderBookSource
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.flip.scrollPageHeight
import com.radium.inkwell.reader.measure.TextMeasureFacade
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.ImageInfo
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.TextSelection
import androidx.compose.ui.graphics.ImageBitmap
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.preview.BookPreviewCandidates
import kotlinx.coroutines.Dispatchers
import com.radium.inkwell.core.model.ChapterContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** [cached] 正文已在文件缓存里（网络书才有意义：本地书正文一直都在，UI 侧不展示这个状态） */
data class TocItem(
    val index: Int,
    val title: String,
    val cached: Boolean = false,
    val anchor: String? = null,
    val depth: Int = 0,
    val key: Int = index,
    val chapterUrl: String? = null,
    val chapterVariable: String = "",
)

data class TocReadingPosition(
    val elementIndex: Int,
    val anchorElements: Map<String, Int>,
    val jumpedAnchor: String?,
)

internal fun Paginator.Result.tocReadingPosition(page: PageSpec, originalOffset: Int, tocAnchor: String?): TocReadingPosition? {
    if (chapter.anchorElements.isEmpty()) return null
    val displayOffset = textOffsets.toDisplay(originalOffset).coerceAtLeast(page.startCharOffset)
    val element = page.items.asSequence().map {
        when (it) {
            is PageItem.TextSlice -> it.elementIndex
            is PageItem.ImageBox -> it.elementIndex
        }
    }.takeWhile { elementOffsets[it] <= displayOffset }.maxByOrNull { elementOffsets[it] }
    // 分页在正文前插入虚拟章标题，EPUB 锚点用的是原正文下标。
    return TocReadingPosition((element ?: 0) - 1, chapter.anchorElements, tocAnchor)
}

/** 同一 EPUB 章节可对应多项目录。一次定位原下标，供高亮、倒序滚动和分卷预览共用。 */
internal fun currentTocIndex(toc: List<TocItem>, chapterIndex: Int, position: TocReadingPosition?): Int {
    if (position == null) return toc.indexOfFirst { it.index == chapterIndex }
    var first = -1
    var nearest = -1
    var nearestElement = Int.MIN_VALUE
    for ((index, item) in toc.withIndex()) {
        if (item.index != chapterIndex) continue
        if (first < 0) first = index
        val anchor = item.anchor ?: continue
        if (anchor == position.jumpedAnchor) return index
        val element = position.anchorElements[anchor] ?: continue
        if (element <= position.elementIndex && (nearest < 0 || element > nearestElement)) {
            nearest = index
            nearestElement = element
        }
    }
    return if (nearest >= 0) nearest else first
}

enum class ChapterAction { RETRY, SHOW_IMAGES, SHOW_ORIGINAL }

/** 错误来自正在打开的目标章，不能拿上一页的标题代替。搜索进度和结束原因也不覆盖首错。 */
data class ChapterFailure(
    val reason: String,
    val title: String = "",
    val action: ChapterAction = ChapterAction.RETRY,
    val status: String? = null,
    val loadId: Int? = null,
)

data class ReaderUiState(
    val bookTitle: String = "",
    val originalBookTitle: String = "",
    /** 书行上的作者。换源面板拿它认「作者对不上」的候选 */
    val bookAuthor: String = "",
    /** 进书 splash 用：正文还没就位时，在纸面上显示这本书的封面（见 ReaderScreen 加载分支的 splash） */
    val coverPath: String? = null,
    val chapterTitle: String = "",
    val chapterIndex: Int = 0,
    val chapterCount: Int = 0,
    val pageInChapter: Int = 0,
    val pageCount: Int = 0,
    /** 仅排出一部分时，进度按文字偏移计算，页码等完整分页再显示。 */
    val pendingChapterProgress: Float? = null,
    val page: RenderablePage? = null,
    /** 双栏对开时的右页（章末奇数页时可顺接下一章首页）；单栏或全书末页时为 null。 */
    val rightPage: RenderablePage? = null,
    /** 右栏所属章节标题与总页数（跨章对开时与左栏不同）。 */
    val rightChapterTitle: String = "",
    val rightPageCount: Int = 0,
    /** 相邻页（翻页动画图层用）；双栏下 prevPage/prevRightPage 为上一对开，nextPage/nextRightPage 为下一对开。 */
    val prevPage: RenderablePage? = null,
    val prevRightPage: RenderablePage? = null,
    val nextPage: RenderablePage? = null,
    val nextRightPage: RenderablePage? = null,
    val afterNextPage: RenderablePage? = null,
    val hasPrev: Boolean = false,
    val hasNext: Boolean = false,
    val loading: Boolean = true,
    /** 滚动等邻章时，保留眼前页和它的页内位移。 */
    val scrollTransitionLoading: Boolean = false,
    val failure: ChapterFailure? = null,
    val toc: List<TocItem> = emptyList(),
    val settings: ReaderSettings = ReaderSettings(),
    val menuVisible: Boolean = false,
    val atBookEnd: Boolean = false,
    val isNetBook: Boolean = false,
    /** 当前书源名（换源面板顶部显示「当前」用）；本地书为空 */
    val currentSourceName: String = "",
    /** 长按选字是否开启 */
    val textSelectionEnabled: Boolean = true,
    /** 换源：null=未打开面板；空列表=搜索中/无结果 */
    val sourceCandidates: List<SearchResult>? = null,
    val searchingSources: Boolean = false,
    val changingSource: Boolean = false,
    /** 换源搜索进度：已回来的书源数 / 总数 */
    val sourcesDone: Int = 0,
    val sourcesTotal: Int = 0,
    /** 换源是否用作者卡人（同 Legado 的 changeSourceCheckAuthor） */
    val checkAuthor: Boolean = true,
    /**
     * 开着「只看同作者」时被筛掉的候选数（找到了同名书、作者对不上）。
     * 面板据此说「另有 N 个书源……作者对不上 · 显示」，而不是让它们悄悄消失
     */
    val authorMismatched: Int = 0,
    /** 手动换源正在换到的书源（[SearchResult.sourceId]）：面板上那一行就地转圈。null = 没在手动换源 */
    val changingTo: String? = null,
    /** 换源面板「当前」卡上写的最新章：开面板时取本机目录的最后一章，目录还没有就取书行记的 */
    val currentLatestChapter: String? = null,
    /** 探测截止时间，和协程超时同用单调时钟。重建界面不重新计时。 */
    val autoChangeDeadline: Long? = null,
    val autoChangeDone: Int = 0,
    val autoChangeTotal: Int = 0,
    /**
     * 刚自动换过源 → 底部提示胶囊 + 撤销（AutoChangedSourceHint）。非空 = 新源的名字。
     *
     * 必须告诉用户：自动换源可能换到删减版/盗版，正文和原来不是一回事。
     * 静默换掉的话，用户只会觉得"这书怎么突然变了"，根本想不到是 App 干的。
     */
    val autoChangedTo: String? = null,
    /**
     * 阅读菜单上的目录 / 设置 sheet 是否正开着。
     * 翻页手势得跟着关：sheet 一出来就把 pointerInput 停掉，关掉后再开，
     * 否则 ModalBottomSheet 容易把 down 留下、此后拖拽翻页全没反应。
     */
    val readerSheetOpen: Boolean = false,
    /**
     * 是否已在书架。默认 true：进书前还没读到书行时不要误弹「加入书架」。
     * 预览直读落库为试读后这里会变成 false，退出时再问。
     */
    val inShelf: Boolean = true,
    val refreshingChapter: Boolean = false,
    val chapterRefreshFailed: Boolean = false,
    val pageLayout: LayoutSpec? = null,
    val tocPosition: TocReadingPosition? = null,
    // 目录和菜单跟随目标，页眉和页脚分别跟随左右页。双栏跳转时目标可能落在右页。
    val epubSection: EpubSection? = null,
    val leftEpubSection: EpubSection? = null,
    val rightEpubSection: EpubSection? = null,
)

/**
 * 阅读 UI 拆成三份 StateFlow：翻页只动 [ReaderPageUi]，菜单开关只动 [ReaderOverlayUi]。
 * 一份大 data class 每次 copy 都会让整棵阅读树重组 —— 目录 LazyColumn、换源面板都跟着刷。
 */
data class ReaderPageUi(
    val chapterTitle: String = "",
    val chapterIndex: Int = 0,
    val pageInChapter: Int = 0,
    val pageCount: Int = 0,
    val page: RenderablePage? = null,
    val rightPage: RenderablePage? = null,
    val rightChapterTitle: String = "",
    val rightPageCount: Int = 0,
    val prevPage: RenderablePage? = null,
    val prevRightPage: RenderablePage? = null,
    val nextPage: RenderablePage? = null,
    val nextRightPage: RenderablePage? = null,
    val hasPrev: Boolean = false,
    val hasNext: Boolean = false,
    val loading: Boolean = true,
    val scrollTransitionLoading: Boolean = false,
    val failure: ChapterFailure? = null,
    val atBookEnd: Boolean = false,
    val layout: LayoutSpec? = null,
    val tocPosition: TocReadingPosition? = null,
    val afterNextPage: RenderablePage? = null,
    val epubSection: EpubSection? = null,
    val leftEpubSection: EpubSection? = null,
    val rightEpubSection: EpubSection? = null,
    val pendingChapterProgress: Float? = null,
) {
    val error: String? get() = failure?.let { listOfNotNull(it.reason, it.status).joinToString("\n") }
}

data class ReaderSessionUi(
    val bookTitle: String = "",
    val coverPath: String? = null,
    val chapterCount: Int = 0,
    val settings: ReaderSettings = ReaderSettings(),
    val isNetBook: Boolean = false,
    val currentSourceName: String = "",
    val textSelectionEnabled: Boolean = true,
    /** 未上架的试读：退出阅读时提示是否加入书架 */
    val inShelf: Boolean = true,
    val bookAuthor: String = "",
    val originalBookTitle: String = "",
)

data class ReaderOverlayUi(
    val menuVisible: Boolean = false,
    val sourceCandidates: List<SearchResult>? = null,
    val searchingSources: Boolean = false,
    val changingSource: Boolean = false,
    val sourcesDone: Int = 0,
    val sourcesTotal: Int = 0,
    val checkAuthor: Boolean = true,
    val autoChangeDeadline: Long? = null,
    val autoChangeDone: Int = 0,
    val autoChangeTotal: Int = 0,
    val autoChangedTo: String? = null,
    val readerSheetOpen: Boolean = false,
    val authorMismatched: Int = 0,
    val changingTo: String? = null,
    val currentLatestChapter: String? = null,
    val refreshingChapter: Boolean = false,
    val chapterRefreshFailed: Boolean = false,
) {
    val autoChanging: Boolean get() = autoChangeDeadline != null
}

private fun ReaderUiState.toPage() = ReaderPageUi(
    chapterTitle, chapterIndex, pageInChapter, pageCount,
    page, rightPage, rightChapterTitle, rightPageCount, prevPage, prevRightPage, nextPage, nextRightPage,
    hasPrev, hasNext, loading, scrollTransitionLoading, failure, atBookEnd, pageLayout, tocPosition,
    afterNextPage, epubSection, leftEpubSection, rightEpubSection, pendingChapterProgress,
)

private fun ReaderUiState.toSession() = ReaderSessionUi(
    bookTitle, coverPath, chapterCount, settings, isNetBook, currentSourceName, textSelectionEnabled, inShelf,
    bookAuthor, originalBookTitle,
)

private fun ReaderUiState.toOverlay() = ReaderOverlayUi(
    menuVisible, sourceCandidates, searchingSources, changingSource,
    sourcesDone, sourcesTotal, checkAuthor, autoChangeDeadline, autoChangeDone, autoChangeTotal,
    autoChangedTo, readerSheetOpen, authorMismatched, changingTo, currentLatestChapter,
    refreshingChapter, chapterRefreshFailed,
)

/**
 * 正文加载超时。
 *
 * 从前代码里根本没有"超时"这个概念 —— 只能干等 OkHttp 的 10s 读超时抛出来，
 * 而带 JS 渲染回退或多页正文的章节能拖到分钟级都不报错，用户就一直看着转圈。
 * 「书源网络很差」这个场景需要一个明确的放弃点。
 */
internal class ContentTimeoutException : Exception("正文加载超时")

private inline fun <T> measureChapterStage(record: (Long) -> Unit, block: () -> T): T {
    val started = TimeSource.Monotonic.markNow()
    try {
        return block()
    } finally {
        record(started.elapsedNow().inWholeMilliseconds)
    }
}

/** 已取得纯图片正文，但设置隐藏了图片。由读者选择是否开启图片，保留当前来源。 */
internal class ImageOnlyChapterException :
    Exception("本章只有图片。在阅读设置「更多」里打开「正文显示图片」就能看到")

/**
 * 阅读会话：持有数据源、3 章分页窗口、页游标。
 * 进度真身 = (chapterIndex, charOffset)，页码只是当前排版下的投影。
 */
internal data class JumpBackHint(
    val fromLabel: String,
    val position: ReadPosition,
)

class ReaderViewModel(
    private val bookId: String,
    private val bookRepo: BookRepository,
    private val chapterDao: ChapterDao,
    private val hitDao: BookSourceHitDao,
    private val readerPrefs: ReaderPrefs,
    private val sourceRepo: BookSourceRepository,
    private val netBookRepo: NetBookRepository,
    private val engine: BookSourceEngine,
    private val contentCache: ChapterContentCache,
    private val appPrefs: AppPrefs,
    private val replaceRules: com.radium.inkwell.data.repo.ReplaceRuleRepository,
    private val autoSwitcher: com.radium.inkwell.data.repo.AutoSourceSwitcher,
    private val fontStore: ReaderFontStore,
    private val readingStats: ReadingStatsRepository,
    private val readHealth: SourceReadHealth,
    private val offlineDownloader: OfflineDownloader,
    private val webDavRepo: com.radium.inkwell.data.repo.WebDavRepository,
    private val chineseConverter: IcuChineseConverter,
    bookmarkDao: BookmarkDao,
    private var startToc: EpubTocTarget? = null,
) : ViewModel() {

    // 用已预热的真实设置播种首帧，避免进书先闪一帧浅色默认主题再切深色
    private val _state = MutableStateFlow(ReaderUiState(settings = readerPrefs.settings.value))
    val page: StateFlow<ReaderPageUi> = _state
        .map { it.toPage() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, _state.value.toPage())
    val session: StateFlow<ReaderSessionUi> = _state
        .map { it.toSession() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, _state.value.toSession())
    val overlay: StateFlow<ReaderOverlayUi> = _state
        .map { it.toOverlay() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, _state.value.toOverlay())
    /**
     * 目录单独一条流：预取落盘会反复改 isCached，不能跟 session 绑在阅读页根上，
     * 否则整棵翻页树跟着重组。只给菜单的目录面板收集。
     */
    val toc: StateFlow<List<TocItem>> = _state
        .map { it.toc }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, _state.value.toc)

    private val _tocRule = MutableStateFlow(BookTocRule.ORIGINAL)
    internal val tocRule = _tocRule.asStateFlow()

    internal val bookmarks = ReaderBookmarks(bookId, bookmarkDao, viewModelScope, toc, session)
    private val _bookmarkLanding = MutableStateFlow<BookmarkLanding?>(null)
    internal val bookmarkLanding = _bookmarkLanding.asStateFlow()

    // 滚动阅读的选区可能在邻章。提示里的「本章」指选字的那章，不随当前页游标漂移。
    private val _globalRuleRefreshChapter = MutableStateFlow<Int?>(null)
    internal val globalRuleRefreshChapter = _globalRuleRefreshChapter.asStateFlow()

    /**
     * 一次性提示（建了净化规则、换源失败、本章未净化……），由阅读页按纸张主题浮在页顶。
     *
     * 从前是 overlay 里的一个 `toast: String?` 字段 —— StateFlow 对相同值去重：连着删两次同一句话、
     * 连着两次「换源失败: 超时」，第二条直接没了，用户以为没点上。走 [MessageBus]（SharedFlow）每条都送达。
     */
    private val messageBus = MessageBus()
    val messages: Flow<String> = messageBus.messages

    private var book: BookEntity? = null
    private var readingSession: AutoCloseable? = null
    private var source: ReaderBookSource? = null
    private var position = ReadPosition(0, 0)
    private var speechPosition: ReadPosition? = null
    internal val speech = ReaderSpeechService.sessionFor(bookId) ?: ReaderSpeech(bookId)
    private val speechListener = ReaderSpeechListener(
        onPosition = { chapter, offset ->
            speechPosition = ReadPosition(chapter, offset)
            progressHeld = false
            saveProgressJob?.cancel()
        },
        onEnded = { preservePosition ->
            if (preservePosition) settleSpeechPosition(returnToText = true) else speechPosition = null
        },
    )
    /**
     * 用户要去、但还没显示出来的位置（进书/翻章/跳目录都经 [showPosition] 记下，[showPage] 成功即清）。
     *
     * [position] 只在 showPage **成功之后**才更新：从第 N 章翻向 N+1 失败时，它还停在 N。
     * 重试、自动换源、排到一半换了视口的重排，要的都是这一个 —— 拿 position 去，
     * 重试会悄悄重载一遍读得出来的第 N 章；自动换源会拿第 N 章去探测（必然"成功"），
     * 换完再按 N 对齐，把人送回刚读完那章的开头，还白白用掉本次会话唯一一次自动换源。
     */
    private var pendingTarget: ReadPosition? = null
    private var pendingTocAnchor: String? = null
    private var epubNavigation: EpubReaderNavigation? = null
    /**
     * [loadSession] 是否走完。为 false 时 [source] 可能是 null、是换源前已关闭的旧源、或是零章的源，
     * 都不能拿来重排 —— [retry] 据此决定从进书重来还是只重排当前章。
     */
    private var sessionReady = false

    // 排版环境（视口就绪后由 UI 注入）
    private var facade: TextMeasureFacade? = null
    private var spec: LayoutSpec? = null

    // 分页缓存：chapterIndex → 结果；spec 变化即整体作废
    private val paginated = java.util.concurrent.ConcurrentHashMap<Int, Paginator.Result>()
    private val _jumpBackHint = MutableStateFlow<JumpBackHint?>(null)
    internal val jumpBackHint: StateFlow<JumpBackHint?> = _jumpBackHint.asStateFlow()
    private val jumpHistory = ArrayDeque<JumpBackHint>()
    private data class RecentChapterCrossing(val from: Int, val to: Int, val at: TimeSource.Monotonic.ValueTimeMark)
    private var recentChapterCrossing: RecentChapterCrossing? = null
    private val engineMutex = Mutex()
    /** 测量层不能并发；与 [engineMutex] 拆开，邻章排版不再堵住用户正在等的那一章的 IO */
    private val measurements = ChapterMeasurements()
    private var textWarmup: Job? = null
    @Volatile private var lastPreviewInput: TimeSource.Monotonic.ValueTimeMark? = null

    /** 拖动和连续跳章时先让双栏正文绘制。挂起续排协程，换字号或跳远章仍可立刻取消。 */
    private suspend fun awaitPreviewIdle() {
        while (true) {
            val input = lastPreviewInput ?: return
            val remaining = PREVIEW_IDLE_MS - input.elapsedNow().inWholeMilliseconds
            if (remaining <= 0) return
            delay(remaining)
        }
    }

    /** 「用户在等的那一次定位」，见 [navigate]。同一时刻只留一个 */
    private var navJob: Job? = null
    /** [navJob] 要去的章节位置；只有目标固定的跳章（[gotoChapter]）才记，用来认出「同一个目标连点」 */
    private var navTarget: ReadPosition? = null

    /**
     * 会话目录换过几次（阅读中后台追更、序号整体错位时 +1，见 [syncSessionToc]）。
     *
     * 换目录之前就开始加载的章节，手里拿的是**旧序号**：排完写回 [paginated]，就成了新目录下另一章的缓存 ——
     * 翻到那一章看到的是别的章的正文。[ensurePaginated] 开工时记下它，排完对不上就丢掉结果。
     * 部分结果回调跑在 Default 上，所以是 volatile。
     */
    @Volatile
    private var tocGeneration = 0

    /**
     * 正在换源（手动 / 自动 / 撤销自动换源），计数而不是布尔：手动换源会掐掉还在跑的自动换源，
     * 后者的 finally 晚一拍才执行，布尔的话它会把前者的「进行中」一起清掉。全在主线程上读写。
     */
    private var sourceChangesInFlight = 0
    private val sourceChanging: Boolean get() = sourceChangesInFlight > 0

    /**
     * 书内净化超时、正文按未净化显示的章（章号）。提示只在这一章**显示出来**时弹：从前在加载处直接弹，
     * 邻章预载撞上超时，用户眼前这一章明明净化好了，却冒出一句「本章未净化」。
     * 预载与显示不在同一线程，用并发集合。
     */
    private val purifySkipped: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** 正文插图：排版前量尺寸、画的时候解码、看大图（见 [ReaderImages]） */
    private val diagnosticBook = UsageLog.reference(bookId)
    private val readerImages = ReaderImages(diagnosticBook)

    /** 等着解码的图（按要的先后：当前页先、前后页后），见 [imagesFor]。只在主线程上碰 */
    private val pendingDecodes = LinkedHashSet<ReaderImageKey>()
    private var decodeJob: Job? = null

    /** 正在重试的图：连点几下「点按重试」只算一次 */
    private val retryingImages = HashSet<String>()
    // 本地图先重新量尺寸，重排生成新框后才知道实际解码尺寸。只跟踪用户点过的图。
    private val measuredRetries = mutableMapOf<String, DiagnosticTrace>()
    private val decodeRetries = mutableMapOf<ReaderImageKey, DiagnosticTrace>()

    private fun clearPendingDecodes() {
        pendingDecodes.clear()
        decodeRetries.values.forEach { it.outcome = "cancelled"; it.finish() }
        decodeRetries.clear()
    }

    internal val navigationLog = ReaderNavigationDiagnostics(viewModelScope, diagnosticBook)
    private fun trace(event: String, vararg fields: Pair<String, Any?>) {
        UsageLog.event("reader.$event", "book" to diagnosticBook, *fields)
    }

    private val _textSearch = MutableStateFlow(ReaderTextSearchState())
    val textSearch = _textSearch.asStateFlow()
    private val _textMatch = MutableStateFlow<ReaderTextMatch?>(null)
    val textMatch = _textMatch.asStateFlow()
    private val _textSearchDestination = MutableStateFlow<ReaderTextSearchDestination?>(null)
    internal val textSearchDestination = _textSearchDestination.asStateFlow()
    internal val textSearchDownload = offlineDownloader.downloads.map { it[bookId] }.distinctUntilChanged()
    private var textSearchJob: Job? = null
    private var wholeBookSearchQuery: String? = null
    private var missingTextUrls = emptyList<String>()
    private var textSearchEpoch = 0L
    private var textSearchRevision = 0
    private var watchedTextDownload: Job? = null

    init {
        speech.attach(speechListener)
        viewModelScope.launch {
            _tocRule.value = try {
                readerPrefs.bookTocRule(bookId)
            } catch (_: java.io.IOException) {
                BookTocRule.ORIGINAL
            }
            loadSession()
            combine(
                readerPrefs.settings,
                readerPrefs.bookLayout(bookId),
                readerPrefs.bookSimplifiedChinese(bookId),
            ) { shared, layout, simplify ->
                settingsForBook(readerPrefs.applyBookLayout(shared, layout).copy(simplifyChinese = simplify))
            }.collect { s ->
                val previousSettings = _state.value.settings
                val previous = previousSettings.theme.id
                val conversionChanged = previousSettings.simplifyChinese != s.simplifyChinese
                if (conversionChanged && speech.book?.simplifyChinese != s.simplifyChinese) stopSpeech(returnToText = false)
                _state.value = _state.value.copy(settings = s)
                if (conversionChanged) {
                    invalidateTextSearch()
                    neighborJob?.cancel()
                    decodeJob?.cancel()
                    clearPendingDecodes()
                    navigate(invalidate = true) { pendingTarget ?: position }
                }
                if (s.flipAnimation != previousSettings.flipAnimation) refreshNeighbors()
                if (s.dualPageCrossChapter != previousSettings.dualPageCrossChapter && spec?.isDualPage == true) {
                    val cur = _state.value
                    showPage(cur.chapterIndex, cur.pageInChapter, keepOffset = position.charOffset)
                }
                if (previous != s.theme.id) {
                    trace("settings.paper_applied", "from_theme" to previous, "theme" to s.theme.id)
                }
            }
        }
        viewModelScope.launch {
            appPrefs.textSelectionEnabled.collect { on ->
                _state.value = _state.value.copy(textSelectionEnabled = on)
            }
        }
        observeBookRules()
        observeToc()
    }

    /**
     * 目录跟着库走，而不是进书时拍一张快照。
     *
     * isCached 由 NetReaderBookSource 在正文落盘后 markCached 写库，是边读边变的；
     * 只在 loadSession 里 map 一次的话，目录里的缓存指示永远停在进书那一刻。
     *
     * 目录本身也会变：阅读中后台追更会整本换掉目录行。面板读的是这里的新目录，阅读会话手里却还是
     * 进书时那一份 —— 两边序号一错开，点新章没反应、点第 i 章打开的是旧目录的第 i 章。
     * 所以每来一份新目录，也交给 [syncSessionToc] 把会话对齐过去。
     *
     * 怎么盯：只听「chapter 表被写过」那一声（[BookRepository.chapterTableChanges]），每 [TOC_REFRESH_MS]
     * 至多读一次轻量投影（[TocRow]）；目录结构和会话手里的一样（绝大多数时候，变的只是 isCached），
     * 就只换面板上的缓存标记，不读整行。
     *
     * 从前直接订阅 `SELECT *` 的目录流：Room 按整张表失效，预取每落一章、离线缓存每存一章（别的书也算），
     * 就把这本书几千行目录整读一遍、建几千个对象 —— 后面的防抖挡得住处理，挡不住查询本身。
     * 这些分配招来的 GC 停的是所有线程，翻页动画也在内（同 [prefetchAhead] 里量过的那回事）。
     */
    private fun observeToc() {
        viewModelScope.launch {
            bookRepo.chapterTableChanges()
                // 读的时候又写了几回：攒成一声，读完再隔一个间隔读最新的。不用 debounce：离线缓存一章接一章地写，
                // 防抖一直等不到安静，面板上的缓存标记会一直停着，直到整本缓存完
                .conflate()
                .transform { delay(TOC_REFRESH_MS); emit(it) }
                .map { chapterDao.getTocRows(bookId) }
                .distinctUntilChanged()
                .collect { rows ->
                    if (source is LocalReaderBookSource) return@collect
                    _state.value = _state.value.copy(toc = rows.map {
                        TocItem(it.index, it.title, it.isCached, chapterUrl = it.url, chapterVariable = it.variable)
                    })
                    // 目录结构变了（后台追更）才把整行读出来，交给会话去对齐。条件同 syncSessionToc 开头那几条，
                    // 先在这里挡掉，免得换源途中每一声都白读一遍整本目录
                    val src = source as? NetReaderBookSource
                    if (sessionReady && !sourceChanging && src != null && rows.isNotEmpty() &&
                        !sameReadingToc(src.chapters, rows)
                    ) {
                        syncSessionToc(chapterDao.getByBook(bookId))
                    }
                }
        }
    }

    /**
     * 库里的目录换了（后台追更），把阅读会话对齐过去：数据源换上新目录，所有按章号记的状态
     * （当前位置、待显示的目标、分页缓存、未净化标记）按章节 URL 换算到新序号。
     *
     * 不跟着改的后果：目录面板是新的、会话是旧的 —— 新章点了没反应（越界被挡掉），下一章/书末按旧章数判，
     * 前面插了章的话第 i 项打开旧目录的第 i 章，下一次存进度还会把追更刚对齐好的进度盖回旧序号。
     *
     * 换源进行中不动：那时库里已是**新源**的目录，而数据源还是旧源 —— 拿旧源的规则去抓新源的地址只会全失败；
     * 换完 loadSession 会按新目录整个重建会话。
     */
    private fun syncSessionToc(rows: List<ChapterEntity>) {
        if (!sessionReady || sourceChanging) return
        val src = source as? NetReaderBookSource ?: return
        // 删书时目录会被清空；追更本身不会写空目录（解析为空直接失败）。别把正在读的会话清空
        if (rows.isEmpty()) return
        val old = src.chapters
        if (sameReadingToc(old, rows)) return
        val remap = TocRemap(old, rows)
        val s = _state.value
        invalidateTextSearch()
        // 只在末尾追加了新章（连载追更的常态）：手里记着的序号一个都没动，补上章数、刷新「下一章/书末」即可
        val held = buildSet {
            add(position.chapterIndex)
            speechPosition?.let { add(it.chapterIndex) }
            add(s.chapterIndex)
            pendingTarget?.let { add(it.chapterIndex) }
            addAll(paginated.keys)
            addAll(purifySkipped)
        }
        if (held.all { remap.map(it) == it }) {
            src.updateChapters(rows)
            _state.value = s.copy(chapterCount = rows.size)
            if (navJob?.isActive != true && s.failure == null && paginated[s.chapterIndex] != null) {
                // 原地重出这一页：hasNext、邻页图层按新章数重算，到了章末还会去预载新出现的下一章
                showPage(s.chapterIndex, s.pageInChapter, keepOffset = position.charOffset)
            }
            return
        }
        stopSpeech(returnToText = false, savePosition = false)
        src.updateChapters(rows)
        // 序号整体错位了：此前开工、手里拿着旧序号的加载，结果一律作废（见 tocGeneration）
        tocGeneration++
        dismissGlobalRuleRefresh()
        recentChapterCrossing = null
        position = remap.map(position)
        pendingTarget = pendingTarget?.let { remap.map(it) }
        val rekeyed = paginated.mapNotNull { (index, result) ->
            remap.map(index)?.let { it to result.withChapterIndex(it) }
        }
        paginated.clear()
        paginated.putAll(rekeyed)
        val skipped = purifySkipped.mapNotNull { remap.map(it) }
        purifySkipped.clear()
        purifySkipped.addAll(skipped)
        // 眼前这一章在新目录里的序号；它从目录里没了（null）就只能跟着 position 的兜底走、重新加载
        val shownMapped = remap.map(s.chapterIndex)
        _state.value = s.copy(chapterCount = rows.size, chapterIndex = shownMapped ?: position.chapterIndex)
        when {
            // 报错页上不自动重试：只把序号换好，用户点「重试」时去的就是新目录里的那一章
            s.failure != null -> Unit
            // 眼前这一页还在缓存里（换算后）：原地按新序号重出，进度随之按新序号存下
            navJob?.isActive != true && pendingTarget == null &&
                shownMapped != null && paginated[shownMapped] != null ->
                showPage(shownMapped, s.pageInChapter, keepOffset = position.charOffset)
            // 还有一次跳章在路上：它手里是旧序号，结果会被丢掉 —— 按换算后的目标重新发起
            else -> navigate { pendingTarget ?: position }
        }
    }

    /** 同一份分页结果挂到新章号下（目录换过、序号整体平移时用）：页的内容不动，只改各处记着的章号 */
    private fun Paginator.Result.withChapterIndex(index: Int): Paginator.Result =
        if (chapter.chapterIndex == index) this
        else Paginator.Result(
            chapter = chapter.copy(
                chapterIndex = index,
                pages = chapter.pages.map { it.copy(chapterIndex = index) },
            ),
            measured = measured,
            complete = complete,
            elementOffsets = elementOffsets,
            textOffsets = textOffsets,
            footnotes = footnotes,
        )

    private suspend fun loadSession(verified: AutoSourceSwitcher.Probe? = null, manual: Boolean = false, switchId: Int? = null) {
        val op = navigationLog.begin("open")
        trace("session.load.start", "switch_id" to switchId, "op_id" to op)
        var targetTitle: String? = null
        var tocRefresh = "not_needed"
        var anchorCheck = "none"
        try {
            sessionReady = false
            originalChapter = null
            dismissGlobalRuleRefresh()
            invalidateTextSearch()
            stopLegacyImageUpgrade()
            upgradedChapterUrl = null
            decodeJob?.cancel()
            (source as? AutoCloseable)?.close()
            // 必须先登记再读书行，否则替换可能在拿到旧路径后、首次打开文件前完成。
            if (readingSession == null) {
                bookRepo.prepareTxtCatalog(bookId)
                readingSession = LocalRevisionSessions.reading(bookId)
            }
            var b = bookRepo.getBook(bookId) ?: error("书籍不存在")
            book = b
            // markOpened 会挂起。此时退出也必须按这一份书的原位置刷盘。
            position = ReadPosition(b.readChapterIndex, b.readCharOffset)
            val storedPosition = position
            var progressOrigin = "database"
            lastReadableChapter = null
            if (manual) appPrefs.rememberManualSource(b)
            if (speech.book?.updateBook(b) == false) {
                speech.stop(savePosition = false)
                speechPosition = null
            }
            // 打开即已知晓：书架上那个"有 N 章新的"红点该灭了；打开时间也记下来，书架按它排「最近阅读」
            bookRepo.markOpened(bookId)
            recentChapterCrossing = null
            // 新会话以库里的进度为准。上一会话（换源前）没落地的目标是旧目录的序号，留着会被
            // 随后的重排（onLayoutReady 取 pendingTarget ?: position）拿去，在新目录里打开一个不相干的章
            pendingTarget = null
            pendingTocAnchor = null
            epubNavigation = null
            // splash 的书名/封面第一时间交出去：下面 WebDAV 无目录的冷路径要先抓一次目录
            // （网络往返），而那正是 splash 必然出场的场景 —— 拖到目录回来才随全量 state 写入，
            // 出场的就是一块无名素色块，起不到「交代在开哪本书」的作用。
            _state.value = _state.value.copy(
                settings = initialSettingsForBook(),
                bookTitle = b.displayTitle,
                originalBookTitle = b.title,
                bookAuthor = b.author,
                coverPath = b.displayCoverPath,
                // 来源缺失或取目录失败时，报错页也要能显示「换源」。
                isNetBook = b.type == BookType.NET,
                currentSourceName = "",
                inShelf = b.inShelf && !b.deleted,
            )
            var chapters = chapterDao.getByBook(bookId)
            // 规则已被删除时也能从本机目录标出要读的章节。
            targetTitle = chapters.getOrNull(b.readChapterIndex)?.title
            val syncedOffset = b.readCharOffset
            val syncedAnchor = webDavRepo.nativeAnchor(b) { error ->
                anchorCheck = "base_failed_${DiagnosticTrace.category(error)}"
            }
            var currentSourceName = ""
            val src = if (b.type == BookType.NET) {
                val rule = b.sourceId?.let { sourceRepo.getRule(it) }
                    ?: throw MissingReadingSourceException()
                currentSourceName = rule.name
                // WebDAV 同步下来的网络书只有书行、没有目录行（目录不进备份）。此时不补抓的话
                // 章节数为 0，ensurePaginated 静默返回 null，页面永远转圈。先拉一次目录落库。
                // 进度章号超出本地目录也补抓：另一台设备追更后读到了新章，同步来的是新进度，
                // 本机目录却还是旧的。这一支抓不到不致命（下面会夹取到末章），所以不 throw。
                val anchorUrl = syncedAnchor?.chapterUrl.orEmpty()
                val progressChapterMissing = if (anchorUrl.isEmpty()) b.readChapterIndex >= chapters.size
                    else chapters.none { it.url == anchorUrl }
                if (chapters.isEmpty() || progressChapterMissing ||
                    rule.nativeRevision != null && b.tocUrl == null) {
                    val refreshed = netBookRepo.refreshToc(b, rule, syncedAnchor)
                    tocRefresh = refreshed.exceptionOrNull()?.let(::chapterFailureCategory) ?: "ok"
                    if (chapters.isEmpty()) refreshed.getOrThrow()
                    if (refreshed.isSuccess) {
                        chapters = chapterDao.getByBook(bookId)
                        // 追更按新目录对齐了进度、累加了红点：以库里最新行为准
                        b = bookRepo.getBook(bookId) ?: b
                        book = b
                        position = ReadPosition(b.readChapterIndex, b.readCharOffset)
                        progressOrigin = "toc_refresh"
                        if (b.newChapterCount > 0) bookRepo.markOpened(bookId)
                    }
                }
                val playing = speech.book?.networkSource
                val reusable = playing?.takeIf { sameReadingToc(it.chapters, chapters.take(it.chapterCount)) }
                if (playing != null && reusable == null) {
                    // 目录重排后旧朗读会话的章号已经失效。
                    speech.stop(savePosition = false)
                    speechPosition = null
                }
                reusable?.also { it.updateChapters(chapters) } ?: NetReaderBookSource(
                    bookId, chapters, rule, engine, contentCache, chapterDao, readHealth,
                    bookVariables = SourceVariables.decode(b.variable),
                    bookUrl = b.bookUrl.orEmpty(),
                    bookTitle = b.title,
                )
            } else {
                withContext(Dispatchers.IO) { LocalReaderBookSource(bookRepo.openLocal(b)) }
            }
            source = src
            // 自动探测已经取到这一章。等新目录提交后再交给新来源缓存，绝不能写到旧来源。
            if (verified != null && src is NetReaderBookSource && b.sourceId == verified.rule.id &&
                b.bookUrl == verified.result.bookUrl && chapters.getOrNull(position.chapterIndex)?.url == verified.chapterUrl
            ) {
                try {
                    src.cacheFreshChapter(verified.chapterUrl, verified.content, src.cacheEpoch())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 缓存不可写时仍可走正常章节加载。
                }
            }
            // 上个会话（换源前）没取到的图不再记着：新会话里它们该有机会重新取；排着队等解码的是旧源的图，作废
            readerImages.forgetFailures()
            clearPendingDecodes()
            // 零章节的书进了阅读器就是个死局：chapterCount == 0 时 ensurePaginated 的越界守卫
            // 静默返回 null，showPosition 直接 return —— 页面永远转圈，连报错出口都不给。
            // 网络书在上面 chapters 为空时会补抓一次目录，本地书走的是 else 分支，从前没有
            // 任何检查：某个 txt/epub 解析出 0 章就直接卡死在转圈上。这里统一拦一道。
            if (src.chapterCount == 0) {
                error(
                    if (b.type == BookType.NET) "这本书没有任何章节，换个来源试试"
                    else "这本书解析不出任何章节，可能文件已损坏或格式不支持"
                )
            }
            // 补抓之后仍可能越界（离线抓不到目录、本地书文件换成了更短的版本）。越界时
            // ensurePaginated 静默返回 null，报「第 N 章读不出来」，重试还是同一个位置 —— 死路。
            progressHeld = false
            if (syncedAnchor != null && src is NetReaderBookSource) {
                progressOrigin = "sync_anchor"
                val index = chapters.indexOfFirst { it.url == syncedAnchor.chapterUrl }
                if (index >= 0) {
                    val sameText = when {
                        syncedAnchor.textHash == null -> {
                            anchorCheck = "no_hash"
                            false
                        }
                        syncedOffset == 0 -> {
                            anchorCheck = "chapter_start"
                            true
                        }
                        else -> try {
                            val body = loadPurified(src.loadChapter(index), index, reportTimeout = false)
                            val matched = nativeTextHash(chapters[index].title, body.elements) == syncedAnchor.textHash
                            anchorCheck = if (matched) "matched" else "changed"
                            matched
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            anchorCheck = "read_failed_${chapterFailureCategory(e)}"
                            false
                        }
                    }
                    position = ReadPosition(index, if (sameText) syncedOffset else 0)
                    progressHeld = !sameText && syncedOffset != 0
                } else {
                    anchorCheck = "chapter_missing"
                    position = ReadPosition(position.chapterIndex.coerceIn(0, src.chapterCount - 1), 0)
                    progressHeld = true
                }
                if (progressHeld) messageBus.emit("原生来源的正文或目录已变化，已保留同步位置")
            }
            if (position.chapterIndex !in 0 until src.chapterCount) {
                progressOrigin = "clamped"
                position = ReadPosition(position.chapterIndex.coerceIn(0, src.chapterCount - 1), 0)
                // 网络书走到这里，是同步来的进度比本机目录新、补抓又没成：夹出来的只是占位，别写回去。
                // 本地书是文件换成了更短的版本，目录就是权威，夹完照常保存
                progressHeld = b.type == BookType.NET
            }
            speechPosition?.takeIf { it.chapterIndex in 0 until src.chapterCount }?.let {
                progressOrigin = "speech"
                position = it
                progressHeld = false
            }
            val entries = (src as? LocalReaderBookSource)?.toc?.takeIf { it.isNotEmpty() }
                ?.mapIndexed { key, entry -> TocItem(entry.chapterIndex, entry.title, anchor = entry.anchor, depth = entry.level, key = key) }
                ?: chapters.map {
                    TocItem(it.index, it.title, it.isCached, chapterUrl = it.url, chapterVariable = it.variable)
                }
            if (b.type == BookType.LOCAL_EPUB) {
                epubNavigation = EpubReaderNavigation(entries).takeIf { it.hasSharedFiles }
                // 详情和阅读都使用原始目录序号。等分页完成拿到锚点偏移再落进度，退出或失败时保留原位置。
                val start = startToc?.takeIf { it.matches(b) }?.let { entries.getOrNull(it.index) }
                if (start != null && start.index in 0 until src.chapterCount) {
                    pendingTarget = ReadPosition(start.index, 0)
                    pendingTocAnchor = start.anchor
                    releaseSpeechPosition()
                    if (start.anchor == null && speech.state.value.active) speech.seek(start.index, 0)
                }
            }
            startToc = null
            trace("progress.restore", "origin" to progressOrigin, "held" to progressHeld, "switch_id" to switchId,
                "stored_chapter" to storedPosition.chapterIndex, "stored_offset" to storedPosition.charOffset,
                "chapter" to position.chapterIndex, "offset" to position.charOffset,
                "toc_target" to pendingTarget?.chapterIndex, "source" to b.sourceId?.let(UsageLog::reference),
                "toc_refresh" to tocRefresh, "anchor_check" to anchorCheck)
            _state.value = _state.value.copy(
                settings = initialSettingsForBook(),
                bookTitle = b.displayTitle,
                originalBookTitle = b.title,
                bookAuthor = b.author,
                coverPath = b.displayCoverPath,
                chapterCount = src.chapterCount,
                chapterIndex = position.chapterIndex,
                toc = entries,
                currentSourceName = currentSourceName,
                inShelf = b.inShelf && !b.deleted,
                failure = null,
            )
            trace("session.load.ready", "chapters" to src.chapterCount, "type" to b.type, "switch_id" to switchId)
            sessionReady = true
            // 先让开进书动画。目录查询、文件清理和缓存标记修复都在 IO 线程执行。
            if (b.type == BookType.NET) {
                val readIndex = position.chapterIndex
                viewModelScope.launch(Dispatchers.IO) {
                    delay(PREFETCH_LEAD_IN_MS)
                    try {
                        bookRepo.pruneContentCache(bookId, readIndex, appPrefs.cacheAutoPruneDays.first())
                    } catch (_: java.io.IOException) {
                        // 留下的标记由下一次维护处理，不中断阅读。
                    }
                }
            }
            // 排版环境已就绪（换源重载场景）→ 立即重新分页。分页缓存在这里清（navigate 同步清一次、
            // 拿到锁再清一次）—— 在换源处清会与在飞的预加载抢
            if (facade != null && spec != null) {
                navigate(invalidate = true) { pendingTarget ?: position }
            }
        } catch (e: CancellationException) {
            // 退出阅读/换源取消了这次进书，不是"打开失败"。吞掉会误触发自动换源、改掉用户的源。
            throw e
        } catch (e: Exception) {
            trace("session.load.failed", "error" to chapterFailureCategory(e), "switch_id" to switchId,
                "op_id" to op, "toc_refresh" to tocRefresh, "anchor_check" to anchorCheck)
            if (navigationLog.id == op) navigationLog.finish("session_failed")
            val failure = ChapterFailure(
                e.message ?: "打开书籍失败",
                targetTitle?.takeIf { it.isNotBlank() } ?: book?.pendingChapterTitle.orEmpty(),
            )
            _state.value = _state.value.copy(loading = false, failure = failure)
            // 书源被删了、目录拉不到 —— 这两种进书就废的情况，Legado 原生也自动换源
            maybeAutoChangeSource(failure, target = position)
        }
    }

    /** 视口/设置变化时由 UI 调用；重建排版环境并按 charOffset 恢复位置 */
    fun onLayoutReady(facade: TextMeasureFacade, spec: LayoutSpec) {
        if (this.spec == spec && this.facade === facade) return
        decodeJob?.cancel()
        clearPendingDecodes()
        this.facade = facade
        this.spec = spec
        // 「正文显示图片」也在排版指纹里：开关一拨走到这里，按同一个字符偏移重排。
        if (!spec.showImages) {
            stopLegacyImageUpgrade()
            readerImages.stopCaching()
        }
        // 失败页旋转、换主题也会收到布局通知，不能因此重新发请求或覆盖手动换源的结果。
        _state.value.failure?.let {
            if (it.action == ChapterAction.SHOW_IMAGES && spec.showImages) retry()
            return
        }
        // 加载途中旋转/改字号：用户点的那一章还没出来，重排要接着去那一章，别退回旧章
        navigate(invalidate = true) { pendingTarget ?: speechPosition ?: position }
    }

    /**
     * 「用户在等的那一次定位」（翻章、跳目录、重试、重排后回到原处、换源后重进）统一从这里发起，
     * **新的一次取代旧的**。
     *
     * 从前每次都是新起一个协程去排 engineMutex：慢源上点了下一章（N+1 要等满 15 秒超时）再点上一章，
     * N-1 只能排在 N+1 后面干等；N+1 一超时，先闪一下报错，紧接着自动换源按 N+1 去换 —— 把刚点了上一章的人
     * 又拽回 N+1。现在旧的那次直接取消：它抛的是 CancellationException，ensurePaginated / loadPurified 原样
     * 往上抛，既不会被当成「读不出来」去报错，也不会触发自动换源。
     *
     * [target] 拿到锁之后才求值：排在前面的那次可能刚把 position / pendingTarget 挪过。
     * [invalidate] 为 true 时**同步**清掉分页缓存（视口/净化规则/书源变了）：这一轮若还没拿到锁就被下一次
     * 跳转取代，锁里那句 clear 根本轮不到执行，新的那次就会捡到按旧排版/旧规则分好的页。
     */
    private fun navigate(
        invalidate: Boolean = false,
        tocAnchor: String? = null,
        bookmark: BookmarkEntity? = null,
        recovery: ChapterFailure? = null,
        target: suspend () -> ReadPosition,
    ) {
        navJob?.cancel()
        _bookmarkLanding.value = null
        navTarget = null
        if (invalidate) {
            textWarmup?.cancel()
            neighborKey = null
            paginated.clear()
        }
        navJob = viewModelScope.launch {
            engineMutex.withLock {
                // 等锁期间完成的邻章预载可能还是按旧环境排的，拿到锁再清一遍
                if (invalidate) paginated.clear()
                val destination = target()
                if (destination.chapterIndex != position.chapterIndex) stopLegacyImageUpgrade()
                // 旋转、切换字号或重试可能中断文件排版，重排同一目标时连同原锚点一起恢复。
                val anchor = if (invalidate && destination == pendingTarget) pendingTocAnchor else tocAnchor
                showPosition(destination, anchor, bookmark, recovery)
            }
        }
    }

    /**
     * 用户就地翻了页 / 拖了进度条：还在路上的跳章作废。
     * 不掐的话，它落地时会把人从眼前这一页拽到刚才点过、后来又放弃了的那一章。
     */
    private fun cancelNavigation() {
        navJob?.cancel()
        navJob = null
        navTarget = null
    }

    fun traceInteraction(event: com.radium.inkwell.reader.flip.ReaderTrace) {
        val diagnostics = buildList {
            event.flipId?.let { add("flip_id" to it) }
            event.render?.let { add("render" to it.name) }
            event.reason?.let { add("reason" to it) }
            event.settleMs?.let { add("settle_ms" to it) }
            event.swipe?.let {
                // 保留起落区域，避免在操作记录中保存精确触点。
                fun zone(x: Int, y: Int): Int {
                    val col = (x * 3 / it.viewport.width.coerceAtLeast(1)).coerceIn(0, 2)
                    val row = (y * 3 / it.viewport.height.coerceAtLeast(1)).coerceIn(0, 2)
                    return row * 3 + col + 1
                }
                add("swipe_start_zone" to zone(it.start.x, it.start.y))
                add("swipe_end_zone" to zone(it.end.x, it.end.y))
                add("viewport_px" to "${it.viewport.width}x${it.viewport.height}")
                add("swipe_duration_ms" to it.durationMs)
                add("swipe_velocity_x_px_s" to it.velocityX)
            }
            event.curlGrip?.let {
                add("curl_corner" to if (it.cornerBottom) "right_bottom" else "right_top")
                add("curl_pin_y" to it.pinTouchY)
            }
        }
        trace("input", "action" to event.action.name, "direction" to event.direction?.name,
            "chapter" to _state.value.chapterIndex, "page" to _state.value.pageInChapter,
            "animation" to _state.value.settings.flipAnimation.name, *diagnostics.toTypedArray())
    }

    /** 翻页、拖进度和点目录共用。操作已交付的页时保留本章续排，只打断尚未落地的跳转。 */
    private fun showReadyPage(
        result: Paginator.Result,
        chapterIndex: Int,
        page: Int,
        keepOffset: Int? = null,
        tocAnchor: String? = null,
    ) {
        val sameChapter = chapterIndex == result.chapter.chapterIndex
        val inPreview = !result.complete && sameChapter
        if (inPreview && result.sectionWindow != null && keepOffset != null) {
            lastPreviewInput = TimeSource.Monotonic.markNow()
        }
        val resume = inPreview && (pendingTarget != null || navJob?.isActive != true)
        if (!inPreview || resume) cancelNavigation()
        if (!sameChapter) stopLegacyImageUpgrade()
        showPage(chapterIndex, page, keepOffset, tocAnchor)
        // 被打断的跳转已经取消了本章续排，按刚选中的位置补回来。
        if (resume) navigate { position }
    }

    fun flip(direction: FlipDirection) {
        trace("flip.commit_requested", "direction" to direction.name, "chapter" to _state.value.chapterIndex, "page" to _state.value.pageInChapter)
        progressHeld = false
        releaseSpeechPosition()
        val s = _state.value
        val result = paginated[s.chapterIndex] ?: run {
            trace("flip.blocked", "reason" to "chapter_not_paginated")
            return
        }
        val chapter = result.chapter
        val dualPage = spec?.isDualPage == true
        fun turnTo(chapterIndex: Int, page: Int) = showReadyPage(result, chapterIndex, page)
        if (dualPage) {
            val spread = resolveDualSpread(
                left = PageSlot(s.chapterIndex, s.pageInChapter),
                chapterCount = s.chapterCount,
                chapterMeta = ::chapterPageMeta,
                crossChapter = s.settings.dualPageCrossChapter,
            )
            when (direction) {
                FlipDirection.FORWARD -> when {
                    spread.nextLeft != null -> turnTo(spread.nextLeft.chapterIndex, spread.nextLeft.pageIndex)
                    !spread.hasNext -> {
                        trace("flip.blocked", "reason" to "book_end")
                        _state.value = s.copy(atBookEnd = true)
                    }
                    spread.nextLoadChapter != null -> flipAcrossChapter(spread.nextLoadChapter, forward = true)
                    else -> {
                        // 当前或右栏章节还在往后排，下一页马上就来；跳章会把人甩到下一章开头
                        trace("flip.blocked", "reason" to "pagination_pending")
                        return
                    }
                }
                FlipDirection.BACKWARD -> when {
                    spread.prevLeft != null -> turnTo(spread.prevLeft.chapterIndex, spread.prevLeft.pageIndex)
                    spread.prevLoadChapter != null -> flipAcrossChapter(spread.prevLoadChapter, forward = false)
                }
            }
            return
        }
        when (direction) {
            FlipDirection.FORWARD -> {
                val target = (s.pageInChapter + 1).takeIf { it < chapter.pages.size }
                if (target != null) {
                    turnTo(s.chapterIndex, target)
                } else if (!result.complete) {
                    // 本章还在往后排，下一页马上就来；跳章会把人甩到下一章开头
                    trace("flip.blocked", "reason" to "pagination_pending")
                    return
                } else if (s.chapterIndex + 1 < s.chapterCount) {
                    flipAcrossChapter(s.chapterIndex + 1, forward = true)
                } else {
                    trace("flip.blocked", "reason" to "book_end")
                    _state.value = s.copy(atBookEnd = true)
                }
            }
            FlipDirection.BACKWARD -> {
                val target = (s.pageInChapter - 1).takeIf { it >= 0 }
                if (target != null) {
                    turnTo(s.chapterIndex, target)
                } else if (result.includesStart && s.chapterIndex > 0) {
                    flipAcrossChapter(s.chapterIndex - 1, forward = false)
                }
            }
        }
    }

    private fun flipAcrossChapter(index: Int, forward: Boolean) {
        val cached = paginated[index]?.takeIf { it.complete && it.chapter.pages.isNotEmpty() }
        if (cached != null) {
            navigationLog.chapter(index, if (forward) 0 else Int.MAX_VALUE, null)
            cancelNavigation()
            stopLegacyImageUpgrade()
            val dualPage = spec?.isDualPage == true
            val target = if (forward) 0 else lastSpreadStartIndex(
                cached.chapter.pages.size,
                dualPage,
                crossChapter = _state.value.settings.dualPageCrossChapter,
            )
            showPage(index, target)
        } else {
            gotoChapter(index, if (forward) 0 else Int.MAX_VALUE, retainScrollPage = true)
        }
    }

    internal fun startSpeech(context: Context) {
        val state = _state.value
        val page = state.page?.spec ?: return
        val book = book ?: return
        val source = source ?: return
        if (sourceChanging || state.loading || speech.state.value.active) return
        // 章首页也可能已经读到正文。保留当前页内的精确位置，双栏只接续同章右页。
        val right = state.rightPage?.spec?.takeIf { it.chapterIndex == state.chapterIndex }
        val offset = position.takeIf { it.chapterIndex == state.chapterIndex }
            ?.let { paginated[it.chapterIndex]?.textOffsets?.toDisplay(it.charOffset) }
            ?.takeIf { it in page.startCharOffset until (right?.endCharOffset ?: page.endCharOffset) }
            ?: page.startCharOffset
        dismissMenu()
        val speechBook = ReaderSpeechBook(
            book, source, state.settings.simplifyChinese, bookRepo, replaceRules, chineseConverter,
        )
        speech.start(context, speechBook, state.chapterIndex, offset)
    }

    internal fun endSpeech() {
        val hadPosition = speechPosition != null
        stopSpeech(returnToText = true)
        if (hadPosition) viewModelScope.launch { messageBus.emit("已回到朗读位置") }
    }

    private fun stopSpeech(returnToText: Boolean, savePosition: Boolean = true) {
        if (!speech.state.value.active) return
        speech.stop(savePosition = savePosition)
        settleSpeechPosition(returnToText)
    }

    private fun settleSpeechPosition(returnToText: Boolean) {
        val anchor = speechPosition
        speechPosition = null
        if (anchor != null) {
            if (returnToText) followSpeech(anchor)
            // 离开前刷盘仍要用朗读位置，即使锁屏期间 UI 没有重新分页。
            position = anchor
            saveProgress()
        }
    }

    /**
     * 朗读没在读（暂停、读完、出错）时用户自己翻了页：进度跟人走，不再记朗读停下的那一处。
     * 否则暂停后手动往后读，存盘的是朗读的旧位置；暂停超时收场、退出阅读页时还会把人拽回去
     */
    private fun releaseSpeechPosition() {
        val status = speech.state.value.status
        if (status != SpeechStatus.PLAYING && status != SpeechStatus.LOADING) {
            speechPosition = null
            speech.releasePosition()
        }
    }

    internal fun followSpeech(chapter: Int, offset: Int) {
        if (!sessionReady || speechPosition != ReadPosition(chapter, offset)) return
        followSpeech(ReadPosition(chapter, offset))
    }

    private fun followSpeech(anchor: ReadPosition) {
        if (pendingTocAnchor != null) return
        val state = _state.value
        val currentPage = state.page?.spec
        val displayedOffset = paginated[anchor.chapterIndex]?.textOffsets?.toDisplay(anchor.charOffset)
        if (state.chapterIndex == anchor.chapterIndex && currentPage != null &&
            displayedOffset != null && displayedOffset in currentPage.startCharOffset until currentPage.endCharOffset
        ) return
        if (navJob?.isActive == true && navTarget == anchor) return
        navigate { anchor }
        navTarget = anchor
    }

    internal fun jumpFromReaderMenu(index: Int) {
        val state = _state.value
        if (state.epubSection != null) {
            state.toc.getOrNull(index)?.let(::jumpFromToc)
                ?: navigationLog.chapter(state.chapterIndex, 0, index, "invalid_toc")
            return
        }
        jumpToChapterStart(index)
    }

    private fun jumpToChapterStart(index: Int) {
        if (speech.state.value.active && index in 0 until _state.value.chapterCount) {
            speechPosition = null
            speech.seek(index, 0)
        }
        gotoChapter(index)
    }

    internal fun jumpFromToc(item: TocItem) {
        val anchor = item.anchor ?: return jumpToChapterStart(item.index)
        progressHeld = false
        releaseSpeechPosition()
        val target = ReadPosition(item.index, 0)
        if (pendingTarget == target && pendingTocAnchor == anchor && navJob?.isActive == true) {
            return navigationLog.chapter(item.index, 0, item.key, "pending")
        }
        navigationLog.chapter(item.index, 0, item.key)
        if (showPreviewAnchor(item.index, anchor)) return
        pendingTarget = target
        pendingTocAnchor = anchor
        navigate(tocAnchor = anchor) { target }
    }

    private fun showPreviewAnchor(index: Int, anchor: String): Boolean {
        val s = _state.value
        if (index != s.chapterIndex) return false
        val result = paginated[index] ?: return false
        val window = result.sectionWindow ?: return false
        val chapter = result.chapter
        if (s.page?.spec !== chapter.pages.getOrNull(s.pageInChapter)) return false
        // 窗口外的偏移也能二分出页号（会被夹到首末页），先核对范围和实际的标题元素。
        val offset = chapter.anchorOffsets[anchor] ?: return false
        if (offset !in window.chars) return false
        val element = chapter.anchorElements[anchor]?.plus(1) ?: return false
        val page = chapter.pageIndexFor(offset)
        if (chapter.pages[page].items.none { it is PageItem.TextSlice && it.isTitle && it.elementIndex == element }) return false
        if (speech.state.value.active) speech.seek(index, offset)
        showReadyPage(result, index, page, result.textOffsets.toOriginal(offset), anchor)
        return true
    }

    /** 正文内目录页或交叉引用超链接跳转：记下跳转前位置供底部「返回原处」胶囊一键回跳。 */
    internal fun jumpToInternalLink(target: LinkTarget.Internal, fromLabel: String) {
        val state = _state.value
        if (sourceChanging || target.chapterIndex !in 0 until state.chapterCount) {
            navigationLog.chapter(target.chapterIndex, 0, null, if (sourceChanging) "source_changing" else "out_of_range")
            messageBus.emit("目标章节不存在")
            return
        }
        val currentPos = currentAnchorPosition()
        val hint = JumpBackHint(fromLabel = fromLabel.ifBlank { "原位置" }, position = currentPos)
        jumpHistory.addLast(hint)
        if (jumpHistory.size > 16) jumpHistory.removeFirst()
        _jumpBackHint.value = hint
        progressHeld = false
        releaseSpeechPosition()
        navigationLog.chapter(target.chapterIndex, 0, null)
        navigate(tocAnchor = target.anchor) { ReadPosition(target.chapterIndex, 0) }
    }

    internal fun returnFromJump() {
        val last = jumpHistory.removeLastOrNull() ?: _jumpBackHint.value ?: return
        _jumpBackHint.value = jumpHistory.lastOrNull()
        progressHeld = false
        releaseSpeechPosition()
        navigationLog.chapter(last.position.chapterIndex, last.position.charOffset, null)
        navigate { last.position }
    }

    internal fun dismissJumpBack() {
        _jumpBackHint.value = null
    }

    internal fun showMessage(text: String) {
        messageBus.emit(text)
    }

    /** 优先命中同章已抽取的弹注正文，跨文件尾注按点击懒加载解析。 */
    internal suspend fun resolveFootnote(chapterIndex: Int, ref: FootnoteRef): FootnoteBody? {
        paginated[chapterIndex]?.footnotes?.get(ref.noteId)?.let { return it }
        return (source as? LocalReaderBookSource)?.resolveFootnote(ref.noteId)
    }

    private fun currentAnchorPosition(): ReadPosition {
        val page = _state.value.page
        val idx = page?.spec?.chapterIndex ?: position.chapterIndex
        val result = paginated[idx]
        val displayOffset = page?.spec?.startCharOffset ?: position.charOffset
        val originalOffset = result?.textOffsets?.toOriginal(displayOffset) ?: displayOffset
        return ReadPosition(idx, originalOffset)
    }

    /** 滚动选字可能落在下一章。用选区所在的页查排版和地址，切勿套用当前章的偏移。 */
    internal fun addBookmark(page: RenderablePage, selection: TextSelection? = null, hiddenTopPx: Float = 0f) {
        val index = page.spec.chapterIndex
        val result = bookmarkLayout(page)
        val chapter = (source as? NetReaderBookSource)?.chapters?.getOrNull(index)
        val mark = result?.createBookmark(
            bookId, page, chapterUrl = chapter?.url.orEmpty(), selection = selection,
            displayOffset = if (hiddenTopPx > 0) result.firstVisibleDisplayOffset(page, hiddenTopPx) else null,
            chapterTitle = chapter?.title ?: result.chapter.title,
        )
        bookmarks.add(mark)
    }

    internal fun bookmarkLayout(page: RenderablePage): Paginator.Result? {
        if (sourceChanging || !sessionReady) return null
        return paginated[page.spec.chapterIndex]?.takeIf {
            it.complete && it.chapter.pages.getOrNull(page.spec.pageIndexInChapter) == page.spec
        }
    }

    internal fun openBookmark(mark: BookmarkEntity) {
        val state = _state.value
        val target = bookmarks.items.value.firstOrNull { it.id == mark.id }
        if (sourceChanging || target == null || target.chapterIndex !in 0 until state.chapterCount) {
            messageBus.emit("找不到书签对应的章节")
            return
        }
        progressHeld = false
        bookmarks.notice.value?.let(bookmarks::dismiss)
        _textMatch.value = null
        _textSearchDestination.value = null
        speechPosition = null
        _state.value = _state.value.copy(loading = paginated[target.chapterIndex] == null, scrollTransitionLoading = false)
        navigationLog.chapter(target.chapterIndex, target.charOffset, null)
        navigate(bookmark = target) { ReadPosition(target.chapterIndex, target.charOffset) }
    }

    internal fun clearBookmarkLanding(landing: BookmarkLanding) {
        _bookmarkLanding.compareAndSet(landing, null)
    }

    internal suspend fun applyTocRule(rule: BookTocRule) {
        readerPrefs.setBookTocRule(bookId, rule)
        val wasShortened = shortenChapterTitle(source)
        _tocRule.value = rule
        if (wasShortened != shortenChapterTitle(source)) {
            // 章首页的大标题需要重排，正文仍按原始标题占用的字符位置定位。
            decodeJob?.cancel()
            clearPendingDecodes()
            navigate(invalidate = true) { pendingTarget ?: speechPosition ?: position }
        }
    }

    private fun shortenChapterTitle(src: ReaderBookSource?): Boolean =
        _tocRule.value != BookTocRule.ORIGINAL && (src as? LocalReaderBookSource)?.hasNestedToc != true

    fun gotoChapter(index: Int, charOffset: Int = 0) = gotoChapter(index, charOffset, retainScrollPage = false)

    private fun gotoChapter(index: Int, charOffset: Int, retainScrollPage: Boolean) {
        val count = _state.value.chapterCount
        if (index !in 0 until count) return navigationLog.chapter(index, charOffset, null, "out_of_range")
        progressHeld = false
        releaseSpeechPosition()
        val target = ReadPosition(index, charOffset)
        // 同一个目标还在路上（慢源上连点「下一章」）：接着等它，别取消重来 —— 否则每点一下超时就从头算
        if (navJob?.isActive == true && navTarget == target) {
            return navigationLog.chapter(index, charOffset, null, "pending")
        }
        navigationLog.chapter(index, charOffset, null)
        val s = _state.value
        val retain = retainScrollPage && s.settings.flipAnimation == FlipAnimation.SCROLL && s.page != null
        _state.value = s.copy(loading = retain || paginated[index] == null, scrollTransitionLoading = retain)
        navigate { target }
        navTarget = target
    }

    fun setReaderSheetOpen(open: Boolean) {
        if (_state.value.readerSheetOpen != open) trace("sheet", "open" to open)
        if (_state.value.readerSheetOpen == open) return
        _state.value = _state.value.copy(readerSheetOpen = open)
    }

    fun seekToPercent(percent: Float) {
        val s = _state.value
        val result = paginated[s.chapterIndex] ?: return navigationLog.seek(percent, "not_paginated")
        val chapter = result.chapter
        // 重排中的旧页码不适用于新的分页结果。
        if (s.page?.spec !== chapter.pages.getOrNull(s.pageInChapter)) return navigationLog.seek(percent, "stale_page")
        val section = s.epubSection
        val fraction = percent.coerceIn(0f, 1f)
        if (!result.complete) {
            if (section == null && s.pendingChapterProgress != null) {
                val display = (fraction * chapter.totalChars).toInt().coerceIn(0, chapter.totalChars - 1)
                val original = result.textOffsets.toOriginal(display)
                navigationLog.seek(percent)
                progressHeld = false
                if (speech.state.value.active) {
                    speechPosition = null
                    speech.seek(s.chapterIndex, display)
                }
                val page = chapter.pageIndexFor(display)
                val spec = chapter.pages[page]
                if (display in spec.startCharOffset until spec.endCharOffset) {
                    showReadyPage(result, s.chapterIndex, page, keepOffset = original)
                } else {
                    // 滑块可在首屏显示时直接拖到远处。新位置替代旧续排，不能把它夹到预览最后一页。
                    lastPreviewInput = TimeSource.Monotonic.markNow()
                    navigate { ReadPosition(s.chapterIndex, original) }
                }
                return
            }
            val chars = result.sectionWindow?.chars ?: return navigationLog.seek(percent, "partial")
            // 只有整个逻辑章都排好了，滑块两端才是这个章节真正的首尾。
            if (section == null || section.startOffset !in chars || section.endOffset - 1 !in chars) {
                return navigationLog.seek(percent, "section_pending")
            }
        }
        navigationLog.seek(percent)
        progressHeld = false
        val offset: Int
        if (section != null) {
            // 同一页可同时有上一章的尾巴和本章标题，拖回第一格时仍落在本章标题。
            val page = section.firstPage + (fraction * (section.pageCount - 1) + 0.5f).toInt()
            offset = maxOf(chapter.pages[page].startCharOffset, section.startOffset)
            showReadyPage(result, s.chapterIndex, page, keepOffset = result.textOffsets.toOriginal(offset))
        } else {
            offset = (fraction * chapter.totalChars).toInt()
            showReadyPage(result, s.chapterIndex, chapter.pageIndexFor(offset))
        }
        if (speech.state.value.active) {
            speechPosition = null
            speech.seek(s.chapterIndex, offset)
        }
    }

    fun toggleMenu() {
        trace("menu.toggle", "was_open" to _state.value.menuVisible)
        _state.value = _state.value.copy(menuVisible = !_state.value.menuVisible)
    }

    /** 滑一下关菜单并翻页时用这个，别 [toggleMenu]：菜单已关会反过来打开。 */
    fun dismissMenu() {
        if (!_state.value.menuVisible) return
        _state.value = _state.value.copy(menuVisible = false)
    }

    /** UI 层按 App 主题模式 + 系统日夜算出后调这个，阅读纸张随之切日/夜槽 */
    fun setDarkActive(dark: Boolean) = readerPrefs.setDarkActive(dark)

    private fun settingsForBook(settings: ReaderSettings): ReaderSettings =
        if (book != null && book?.type != BookType.NET) settings.copy(showImages = settings.localShowImages) else settings

    private suspend fun initialSettingsForBook(): ReaderSettings = settingsForBook(
        readerPrefs.applyBookLayout(readerPrefs.settings.value, readerPrefs.bookLayout(bookId).first())
            .copy(simplifyChinese = readerPrefs.bookSimplifiedChinese(bookId).first()),
    )

    internal fun setBookSimplifiedChinese(enabled: Boolean) {
        viewModelScope.launch {
            try {
                readerPrefs.setBookSimplifiedChinese(bookId, enabled)
            } catch (_: java.io.IOException) {
                messageBus.emit("繁简设置保存失败，请重试")
            }
        }
    }

    private suspend fun persistSettings(settings: ReaderSettings) {
        readerPrefs.update(settings, localBook = book != null && book?.type != BookType.NET, bookId = bookId)
    }

    fun updateSettings(settings: ReaderSettings) {
        trace("settings.apply", "animation" to settings.flipAnimation.name, "font_size" to settings.fontSizeSp)
        viewModelScope.launch { persistSettings(settings) }
    }

    fun selectPaper(themeId: String) {
        trace("settings.paper_selected", "from_theme" to _state.value.settings.theme.id, "theme" to themeId)
        viewModelScope.launch { readerPrefs.selectPaper(themeId) }
    }

    fun updatePaperColor(theme: ReaderTheme) {
        if (_state.value.settings.theme.id != theme.id) return
        val preset = theme.basePaperPreset
        if (preset == null && theme.id != ReaderTheme.CUSTOM_ID) return
        _state.update { state ->
            val presets = state.settings.paperPresets
            state.copy(settings = state.settings.copy(
                theme = theme,
                paperPresets = when {
                    preset == null -> presets
                    theme == preset -> presets - theme.id
                    else -> presets + (theme.id to theme)
                },
            ))
        }
        viewModelScope.launch { readerPrefs.savePaperColor(theme) }
    }

    /**
     * 拖滑块（亮度、字号）时的实时预览：只改内存里的 settings，不落盘。
     * 松手由 [commitSettings] 写一次。
     *
     * 从前 onValueChange 直接走 [updateSettings]：每一帧整份 DataStore 重写一遍（一秒几十次），
     * 滑块的值还要绕「写盘 → prefs 流 → state」一圈才回来，拇指跟不上、来回抖。
     * prefs 流在两次写盘之间不发射，所以这份预览不会被它盖回去。
     */
    fun previewSettings(settings: ReaderSettings) {
        _state.update { it.copy(settings = settings) }
    }

    /** 把 [previewSettings] 预览着的那份落库。读此刻的 state 而不是滑块回调里捕获的旧值 */
    fun commitSettings() = updateSettings(_state.value.settings)

    // ---------- 字体与排版方案 ----------

    val userFonts: StateFlow<List<UserFont>> = fontStore.fonts
    val layoutSchemes: StateFlow<List<LayoutScheme>> = readerPrefs.layoutSchemes
    val bookLayoutEnabled = readerPrefs.bookLayout(bookId).map { it?.enabled == true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun setBookLayoutEnabled(enabled: Boolean) {
        viewModelScope.launch {
            try {
                readerPrefs.setBookLayoutEnabled(bookId, enabled)
            } catch (_: java.io.IOException) {
                messageBus.emit("排版范围保存失败")
            }
        }
    }

    fun adjustTypography(change: ReaderSettings.() -> ReaderSettings) {
        viewModelScope.launch {
            try {
                readerPrefs.adjustTypography(bookId, change)
            } catch (e: CancellationException) {
                throw e
            } catch (_: java.io.IOException) {
                messageBus.emit("排版设置保存失败")
            }
        }
    }
    private val _fontImportStage = MutableStateFlow<FontImportStage?>(null)
    val fontImportStage = _fontImportStage.asStateFlow()
    private val _fontImportError = MutableStateFlow<String?>(null)
    val fontImportError = _fontImportError.asStateFlow()

    fun dismissFontImportError() { _fontImportError.value = null }

    /** 导入成功就直接用上：人是为了换字体才去导入的，导完还得再点一下才生效像没导进来 */
    fun importFont(uri: Uri) {
        if (_fontImportStage.value != null) return
        dismissFontImportError()
        _fontImportStage.value = FontImportStage.READING
        viewModelScope.launch {
            try {
                val font = fontStore.import(uri) { _fontImportStage.value = it }.getOrThrow()
                readerPrefs.adjustTypography(bookId) { copy(fontId = font.id) }
                messageBus.emit("已导入字体「${font.label}」")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _fontImportError.value = e.message ?: "无法导入所选字体"
            } finally {
                _fontImportStage.value = null
            }
        }
    }

    fun deleteFont(font: UserFont) {
        viewModelScope.launch {
            try {
                fontStore.delete(font)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                messageBus.emit("删除字体「${font.label}」失败，请重试")
                return@launch
            }
            try {
                readerPrefs.adjustTypography {
                    if (fontId == font.id) copy(fontId = ReaderSettings.FONT_SYSTEM) else this
                }
                if (readerPrefs.uiFontId.value == font.id) {
                    readerPrefs.setUiFont(ReaderSettings.FONT_SYSTEM)
                }
            } catch (_: java.io.IOException) {
                messageBus.emit("字体「${font.label}」已删除，排版设置保存失败")
                return@launch
            }
            messageBus.emit("已删除字体「${font.label}」")
        }
    }

    fun applyLayoutScheme(scheme: LayoutScheme) = adjustTypography { scheme.applyTo(this) }

    fun saveLayoutScheme(name: String) {
        val trimmed = name.trim().take(LayoutScheme.MAX_NAME_LENGTH)
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            readerPrefs.saveLayoutScheme(LayoutScheme.capture(trimmed, _state.value.settings))
            messageBus.emit("已保存排版方案「$trimmed」")
        }
    }

    fun deleteLayoutScheme(name: String) {
        viewModelScope.launch {
            readerPrefs.deleteLayoutScheme(name)
            messageBus.emit("已删除排版方案「$name」")
        }
    }

    // 仅用户明确选择后展示，保留到这章重排完成。换源、跨章、更新规则时不能读到这份原文。
    private data class OriginalChapter(val url: String, val body: ChapterContent, val visible: Boolean = false)
    @Volatile private var originalChapter: OriginalChapter? = null

    /** 原文只允许在当前章查看。回翻或重新预排必须重新走净化，不能复用临时分页。 */
    private fun discardOriginalChapter() {
        val old = originalChapter ?: return
        originalChapter = null
        if (!old.visible) return
        val chapters = (source as? NetReaderBookSource)?.chapters ?: return
        for (index in paginated.keys) {
            if (chapters.getOrNull(index)?.url == old.url) paginated.remove(index)
        }
    }

    fun recoverChapter() {
        val state = _state.value
        if (state.autoChangeDeadline != null || sourceChanging || state.changingSource) return
        when (state.failure?.action ?: return) {
            ChapterAction.RETRY -> retry()
            ChapterAction.SHOW_ORIGINAL -> {
                originalChapter = originalChapter?.copy(visible = true)
                retry()
            }
            ChapterAction.SHOW_IMAGES -> {
                if (spec?.showImages == true) return retry()
                // 等新排版参数生效，避免仍然用隐藏图片的 spec 触发相同错误。
                viewModelScope.launch {
                    try {
                        readerPrefs.enableOnlineImages()
                    } catch (_: java.io.IOException) {
                        trace("retry", "action" to "show_images", "failed_load_id" to state.failure.loadId,
                            "outcome" to "setting_failed")
                        messageBus.emit("未能开启正文图片，请重试")
                    }
                }
            }
        }
    }

    /** 正文加载失败后重试：清掉分页缓存重来一遍（站点抽风、临时封 IP 都可能只是一次性的） */
    fun retry() {
        // 用户能在手动换源时收起面板，此时不能再为旧来源启动一次加载。
        val state = _state.value
        if (sourceChanging || state.changingSource || state.autoChangeDeadline != null) return
        val failure = state.failure ?: return
        val action = failure.action
        trace("retry", "action" to action.name.lowercase(), "failed_load_id" to failure.loadId,
            "chapter" to (pendingTarget ?: position).chapterIndex, "outcome" to "requested")
        // 重试只重读当前来源。包括按下重试时仍在读偏好、尚未显示进度的探测任务。
        autoChangeJob?.cancel()
        // 打开图片或查看原文属于本地恢复，后面遇到真正的网络错误仍可自动换源。
        if (action == ChapterAction.RETRY) autoChangeUsed = true
        _state.value = state.copy(failure = null, loading = true)
        // 进书那一步就失败了（书源被删、目录拉不到、本地文件丢失）：只重排当前章会在
        // ensurePaginated 的守卫上静默返回，兜底报错又要 source 非空 —— 永远转圈、没有出口。
        if (!sessionReady) {
            viewModelScope.launch { loadSession() }
            return
        }
        // 重试的是**刚才失败的那一章**，不是上一章
        navigate(invalidate = true, recovery = failure) { pendingTarget ?: position }
    }

    private var chapterRefreshJob: Job? = null
    private var legacyImageUpgradeJob: Job? = null
    private var legacyImageUpgradeKey: Pair<NetReaderBookSource, String>? = null
    private var legacyImageUpgradeRetryAt: TimeSource.Monotonic.ValueTimeMark? = null
    private var upgradedChapterUrl: String? = null

    private fun stopLegacyImageUpgrade() {
        legacyImageUpgradeJob?.cancel()
        legacyImageUpgradeJob = null
        legacyImageUpgradeKey = null
        legacyImageUpgradeRetryAt = null
    }

    /** 只在已出正文的当前章补全旧缓存，成功后也不重新排正在读的页。 */
    private fun scheduleLegacyImageUpgrade(chapterIndex: Int) {
        val src = source as? NetReaderBookSource ?: return
        if (spec?.showImages != true || sourceChanging || _state.value.refreshingChapter) return
        val url = src.chapters.getOrNull(chapterIndex)?.url ?: return
        val key = src to url
        if (key == legacyImageUpgradeKey) {
            if (legacyImageUpgradeRetryAt?.hasPassedNow() != true) return
        }
        stopLegacyImageUpgrade()
        legacyImageUpgradeKey = key
        legacyImageUpgradeJob = viewModelScope.launch {
            val started = TimeSource.Monotonic.markNow()
            var stage = "lead_in"
            var fetchMs: Long? = null
            var fetchStarted = started
            var writeStarted = started
            var outcome = "cancelled"
            var errorType: String? = null
            try {
                delay(PREFETCH_LEAD_IN_MS)
                if (source !== src || spec?.showImages != true ||
                    src.chapters.getOrNull(position.chapterIndex)?.url != url
                ) {
                    outcome = "superseded"
                    return@launch
                }
                stage = "check"
                outcome = withTimeoutOrNull(CONTENT_TIMEOUT_MS) {
                    src.upgradeTextOnlyChapter(position.chapterIndex) { nextStage ->
                        stage = nextStage
                        if (nextStage == "fetch") {
                            fetchStarted = TimeSource.Monotonic.markNow()
                        } else {
                            fetchMs = fetchStarted.elapsedNow().inWholeMilliseconds
                            writeStarted = TimeSource.Monotonic.markNow()
                        }
                    }
                } ?: "timeout"
                if (outcome == "ready" && source === src) upgradedChapterUrl = url
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                outcome = "failed"
                errorType = chapterFailureCategory(e)
                tracePurifyDeletion(e, diagnosticBook, chapterIndex, "cache_upgrade")
            } finally {
                if (legacyImageUpgradeKey === key && outcome != "ready" && outcome != "not_needed") {
                    val retryDelay = if (outcome == "deferred") {
                        UPGRADE_DEFERRED_RECHECK_MS
                    } else TEXT_ONLY_UPGRADE_INTERVAL_MS
                    legacyImageUpgradeRetryAt = TimeSource.Monotonic.markNow() + retryDelay.milliseconds
                }
                if (outcome != "not_needed") {
                    trace("chapter.cache_upgrade", "chapter" to chapterIndex, "outcome" to outcome, "stage" to stage,
                        "duration_ms" to started.elapsedNow().inWholeMilliseconds,
                        "fetch_ms" to (if (stage == "fetch") fetchStarted.elapsedNow().inWholeMilliseconds else fetchMs),
                        "cache_write_ms" to (if (stage == "write") writeStarted.elapsedNow().inWholeMilliseconds else null),
                        "error" to errorType)
                }
            }
        }
    }

    fun refreshCurrentChapter() = refreshChapter(_state.value.chapterIndex)

    internal fun refreshAfterGlobalRule() {
        _globalRuleRefreshChapter.value?.let(::refreshChapter)
    }

    internal fun dismissGlobalRuleRefresh() {
        _globalRuleRefreshChapter.value = null
    }

    /** 菜单与选字提示共用这条刷新路径，保留现有页面直到新正文抓取、净化和完整排版均成功。 */
    private fun refreshChapter(chapterIndex: Int) {
        val refresh = DiagnosticTrace("reader.chapter.refresh.end", "check")
        refresh["book"] = diagnosticBook
        refresh["chapter"] = chapterIndex
        refresh["trigger"] = if (_globalRuleRefreshChapter.value == chapterIndex) "rule" else "menu"
        trace("chapter.refresh", "chapter" to chapterIndex, "trace_id" to refresh.id)
        fun ignored(reason: String) {
            refresh.outcome = "ignored"
            refresh["reason"] = reason
            refresh.finish()
        }
        val src = source as? NetReaderBookSource ?: return ignored("no_network_source")
        val state = _state.value
        if (state.refreshingChapter) return ignored("busy")
        if (sourceChanging) return ignored("switching")
        if (state.loading || state.page == null) return ignored("not_ready")
        val url = src.chapters.getOrNull(chapterIndex)?.url ?: return ignored("chapter_missing")
        val refreshLoadId = chapterLoadSequence.incrementAndGet()
        refresh["load_id"] = refreshLoadId
        refresh["cache_updated"] = false
        val generation = tocGeneration
        val cacheEpoch = src.cacheEpoch()
        val fromGlobalRule = _globalRuleRefreshChapter.compareAndSet(chapterIndex, null)
        stopSpeech(returnToText = false)
        _state.update { it.copy(refreshingChapter = true, chapterRefreshFailed = false) }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                refresh.stage = "wait"
                val upgrade = legacyImageUpgradeJob
                stopLegacyImageUpgrade()
                upgrade?.join()
                stopPrefetch()
                refresh.stage = "fetch"
                val raw = withTimeoutOrNull(CONTENT_TIMEOUT_MS) { src.fetchFreshChapter(chapterIndex, refreshLoadId) }
                    ?: throw ContentTimeoutException()
                refresh.stage = "validate"
                engineMutex.withLock {
                    // 抓取期间可能换源或插章：不把旧请求的结果写到新会话里。
                    if (source !== src || tocGeneration != generation || sourceChanging) {
                        refresh.outcome = "discarded"
                        refresh["reason"] = "source_or_toc_changed"
                        messageBus.emit("来源或目录已变化，请重新获取本章")
                        return@withLock
                    }
                    stopPrefetch()
                    val previous = paginated[chapterIndex]
                    val offset = if (position.chapterIndex == chapterIndex) position.charOffset else 0
                    refresh.stage = "paginate"
                    val result = ensurePaginated(chapterIndex, notifyAfterChar = offset, replacement = raw,
                        replacementLoadId = refreshLoadId)
                        ?: error("新正文暂时无法排版，请重试")
                    refresh.stage = "write"
                    try {
                        src.cacheFreshChapter(url, raw, cacheEpoch)
                        refresh["cache_updated"] = true
                    } catch (e: Exception) {
                        if (source === src && tocGeneration == generation) {
                            if (previous != null) paginated[chapterIndex] = previous else paginated.remove(chapterIndex)
                        }
                        throw e
                    }
                    refresh.stage = "publish"
                    if (originalChapter?.url == url) originalChapter = null
                    invalidateTextSearch()
                    if (position.chapterIndex == chapterIndex && pendingTarget == null) {
                        val latestOffset = position.charOffset
                        showPage(
                            chapterIndex, result.chapter.pageIndexFor(result.textOffsets.toDisplay(latestOffset)),
                            keepOffset = latestOffset,
                        )
                        refresh["on_target"] = true
                    } else {
                        refresh["on_target"] = false
                        refreshNeighbors()
                    }
                    messageBus.emit("本章已更新，已尽量保留阅读位置")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                refresh.fail(if (refresh.stage == "paginate") "no_layout" else chapterFailureCategory(e))
                Log.w(TAG, "重新获取本章失败：${chapterFailureCategory(e)}")
                tracePurifyDeletion(e, diagnosticBook, chapterIndex, "refresh", refreshLoadId)
                if (source === src && tocGeneration == generation && !sourceChanging) {
                    val onTarget = _state.value.chapterIndex == chapterIndex
                    if (onTarget) _state.update { it.copy(chapterRefreshFailed = true) }
                    if (fromGlobalRule && (onTarget || _state.value.chapterIndex == state.chapterIndex)) {
                        _globalRuleRefreshChapter.compareAndSet(null, chapterIndex)
                        messageBus.emit("获取失败，已保留原内容，可重新获取本章")
                    } else if (onTarget) {
                        messageBus.emit("获取失败，已保留原内容。可在右上角菜单重试")
                    }
                }
            } finally {
                _state.update { it.copy(refreshingChapter = false) }
                preloadNeighbors(position.chapterIndex)
            }
        }
        job.invokeOnCompletion { cause ->
            if (cause is CancellationException) refresh.outcome = "cancelled"
            else if (cause != null) refresh.fail(cause)
            refresh.finish()
        }
        chapterRefreshJob = job
        job.start()
    }

    fun clearBookEnd() {
        _state.value = _state.value.copy(atBookEnd = false)
    }

    /** 仅重排阅读时应用的规则。网络书的通用规则在抓取时应用，保存后保留当前缓存页和滚动位置。 */
    private fun observeBookRules() {
        viewModelScope.launch {
            var previous: List<ReplaceRuleEntity>? = null
            replaceRules.observeForBook(bookId).collect { rules ->
                val before = previous
                previous = rules
                if (before == null) return@collect
                invalidateTextSearch()
                if (originalChapter == null && source is NetReaderBookSource &&
                    before.filter { it.bookId == bookId } == rules.filter { it.bookId == bookId }
                ) return@collect
                discardOriginalChapter()
                navigate(invalidate = true) { pendingTarget ?: position }
            }
        }
    }

    // ---------- 查找正文 ----------

    private class SearchStopped(val reason: String) : CancellationException()

    fun clearTextSearch() = resetTextSearch("cleared")

    private fun resetTextSearch(reason: String) {
        textSearchJob?.cancel(SearchStopped(reason))
        textSearchRevision++
        wholeBookSearchQuery = null
        missingTextUrls = emptyList()
        _textSearch.value = ReaderTextSearchState()
        _textMatch.value = null
        _textSearchDestination.value = null
    }

    private fun invalidateTextSearch() {
        if (_textSearch.value.total == 0) return
        resetTextSearch("invalidated")
        _textSearch.value = ReaderTextSearchState(invalidated = true)
    }

    fun findText(input: String, wholeBook: Boolean) {
        resetTextSearch("replaced")
        val query = input.trim()
        if (query.isEmpty() || query.length > MAX_READER_TEXT_QUERY) return
        searchText(query, wholeBook)
    }

    private fun searchText(query: String, wholeBook: Boolean) {
        if (!sessionReady || sourceChanging) return
        val src = source ?: return
        val epoch = contentCache.epoch(bookId)
        textSearchEpoch = epoch
        wholeBookSearchQuery = query.takeIf { wholeBook }
        missingTextUrls = emptyList()
        textSearchJob?.cancel(SearchStopped("replaced"))
        val indices = if (wholeBook) 0 until src.chapterCount else _state.value.chapterIndex.let { it..it }
        val net = src as? NetReaderBookSource
        val simplify = _state.value.settings.simplifyChinese
        textSearchJob = viewModelScope.launch {
            val matches = ArrayList<ReaderTextMatch>()
            val missing = ArrayList<String>()
            var scanned = 0
            var failed = 0
            var limited = false
            var lastPublished = TimeSource.Monotonic.markNow()
            fun snapshot(active: Boolean) = ReaderTextSearchState(
                total = indices.count(), scanned = scanned, missing = missing.size, failed = failed,
                matches = matches.toList(), active = active, limited = limited,
            )
            val scan = DiagnosticTrace("reader.text_search.end", if (wholeBook) "book" else "chapter")
            try {
                _textSearch.value = snapshot(active = true)
                val displayQuery = if (simplify) withContext(Dispatchers.Default) { chineseConverter.toSimplified(query) } else query
                for (index in indices) {
                    ensureActive()
                    val title = src.chapterTitle(index).orEmpty()
                    val url = net?.chapters?.getOrNull(index)?.url
                    val found = try {
                        val raw = if (net != null) {
                            url?.let { withContext(Dispatchers.IO) { contentCache.read(bookId, it) } }
                        } else {
                            src.loadChapter(index)
                        }
                        if (raw == null) {
                            if (url == null) failed++ else missing.add(url)
                            emptyList()
                        } else {
                            withContext(Dispatchers.Default) {
                                val content = prepareChapter(loadPurified(raw, index, reportTimeout = false), title)
                                readerTextMatches(
                                    content, index, title, query,
                                    limit = MAX_READER_TEXT_MATCHES + 1 - matches.size,
                                    simplifiedQuery = displayQuery,
                                    simplify = if (simplify) chineseConverter::toSimplified else null,
                                    checkActive = { ensureActive() },
                                )
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed++
                        emptyList()
                    }
                    ensureActive()
                    if (net != null && epoch != contentCache.epoch(bookId)) {
                        scan.outcome = "cache_changed"
                        invalidateTextSearch()
                        return@launch
                    }
                    scanned++
                    matches.addAll(found)
                    if (matches.size > MAX_READER_TEXT_MATCHES) {
                        matches.removeAt(matches.lastIndex)
                        limited = true
                        break
                    }
                    // 第一条命中立即显示，随后合并短时间内的进度和命中，减少整份结果列表拷贝。
                    if ((found.isNotEmpty() && matches.size == found.size) ||
                        lastPublished.elapsedNow().inWholeMilliseconds >= 80L
                    ) {
                        _textSearch.value = snapshot(active = true)
                        lastPublished = TimeSource.Monotonic.markNow()
                    }
                }
                missingTextUrls = missing.distinct()
                _textSearch.value = snapshot(active = false)
                _textSearchDestination.update { destination ->
                    destination?.let {
                        val index = matches.indexOf(it.match)
                        if (index < 0) null else it.copy(matchNumber = index + 1, totalMatches = matches.size)
                    }
                }
                scan.outcome = when {
                    limited -> "limited"
                    failed > 0 && failed == scanned -> "failed"
                    missing.isNotEmpty() || failed > 0 -> "partial"
                    else -> "ok"
                }
            } catch (e: CancellationException) {
                scan.outcome = (e as? SearchStopped)?.reason ?: "cancelled"
                throw e
            } catch (e: Exception) {
                scan.fail(e)
                throw e
            } finally {
                scan["book"] = diagnosticBook
                scan["total"] = indices.count()
                scan["scanned"] = scanned
                scan["missing"] = missing.size
                scan["failed"] = failed
                scan["hits"] = matches.size
                scan["limited"] = limited
                scan.finish()
            }
        }
    }

    internal suspend fun restoreTextSearchDownload() {
        offlineDownloader.restore(bookId, textOnly = true)
        val src = source as? NetReaderBookSource ?: return
        val task = offlineDownloader.activeJob(bookId) ?: return
        refreshSearchAfterDownload(task, src, contentCache.epoch(bookId))
    }

    internal fun stopTextSearchDownload() {
        if (offlineDownloader.downloads.value[bookId]?.textOnly == true) offlineDownloader.cancel(bookId)
    }

    internal fun cacheTextSearchChapters(resume: Boolean) {
        val src = source as? NetReaderBookSource ?: return
        val result = _textSearch.value
        if (sourceChanging || result.active || result.limited || missingTextUrls.isEmpty() ||
            wholeBookSearchQuery == null
        ) return
        val epoch = textSearchEpoch
        if (epoch != contentCache.epoch(bookId)) {
            invalidateTextSearch()
            return
        }
        val task = if (resume) offlineDownloader.resumeText(bookId, epoch)
            else offlineDownloader.startText(bookId, missingTextUrls, epoch)
        if (task == null) return
        refreshSearchAfterDownload(task, src, epoch)
    }

    private fun refreshSearchAfterDownload(task: Job, src: NetReaderBookSource, epoch: Long) {
        if (watchedTextDownload === task) return
        watchedTextDownload = task
        viewModelScope.launch {
            task.join()
            if (watchedTextDownload !== task) return@launch
            watchedTextDownload = null
            val query = wholeBookSearchQuery
            if (query != null && source === src && !sourceChanging && contentCache.epoch(bookId) == epoch &&
                offlineDownloader.downloads.value[bookId]?.let { it.done > 0 || it.imageFailures > 0 } == true
            ) {
                searchText(query, wholeBook = true)
            }
        }
    }

    fun openTextMatch(match: ReaderTextMatch) {
        val matches = _textSearch.value.matches
        val index = matches.indexOf(match)
        if (sourceChanging || index < 0) return
        val revision = textSearchRevision
        val epoch = textSearchEpoch
        stopSpeech(returnToText = false)
        progressHeld = false
        _textMatch.value = null
        _textSearchDestination.value = null
        navigate {
            if (revision != textSearchRevision || sourceChanging) return@navigate position
            fun verify(result: Paginator.Result): ReadPosition? {
                if (revision != textSearchRevision || sourceChanging ||
                    (source is NetReaderBookSource && epoch != contentCache.epoch(bookId))
                ) return null
                val selection = match.selection
                val currentText = result.measured[selection.elementIndex]?.text ?: return null
                val start = result.elementOffsets.getOrNull(selection.elementIndex) ?: return null
                if (!currentText.regionMatches(selection.start, selection.text, 0, selection.text.length)) return null
                val destination = match.position.copy(charOffset = start + selection.start)
                if (!result.complete && destination != match.position) return null
                val highlight = match.copy(position = destination)
                _textMatch.value = highlight
                _textSearchDestination.value = ReaderTextSearchDestination(
                    match, destination.charOffset, index + 1, matches.size,
                )
                viewModelScope.launch {
                    delay(5_000)
                    if (_textMatch.value === highlight) _textMatch.value = null
                }
                return destination.copy(charOffset = result.textOffsets.toOriginal(destination.charOffset))
            }
            var shown = false
            val result = ensurePaginated(
                match.position.chapterIndex, userFacing = true, searchOffset = match.position.charOffset,
                acceptPreview = { partial -> (verify(partial) != null).also { shown = it } },
            )
            // 在窗口上已经可以翻页。后续整章只能按当前的阅读位置接续。
            if (revision != textSearchRevision || sourceChanging || shown) return@navigate position
            result?.let(::verify) ?: run {
                invalidateTextSearch()
                messageBus.emit("正文已变化，请重新查找")
                position
            }
        }
    }

    // ---------- 长按选字 ----------

    fun setTextSelectionEnabled(on: Boolean) {
        viewModelScope.launch { appPrefs.setTextSelectionEnabled(on) }
    }

    /** 选字默认建本书规则；全局规则在网络书重新获取正文时应用，本地书在阅读时应用。 */
    fun purifySelection(
        selected: String,
        replacement: String = "",
        allBooks: Boolean = false,
        chapterIndex: Int = _state.value.chapterIndex,
    ) {
        val text = selected.trim()
        if (text.isEmpty()) return
        val state = _state.value
        val netSource = source as? NetReaderBookSource
        val chapterUrl = netSource?.chapters?.getOrNull(chapterIndex)?.url
        stopSpeech(returnToText = false)
        viewModelScope.launch {
            try {
                val save = DiagnosticTrace("purify.rule.save", "selection")
                save["scope"] = if (allBooks) "global" else "book"
                save.record {
                    replaceRules.createFromSelection(
                        bookId = if (allBooks) "" else bookId,
                        selected = text,
                        replacement = replacement,
                        matchSimplified = state.settings.simplifyChinese,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "保存选字替换规则失败 ${DiagnosticTrace.category(e)}")
                messageBus.emit("规则保存失败，请重试")
                return@launch
            }
            if (!allBooks) {
                messageBus.emit(if (replacement.isEmpty()) "已删除「${text.take(12)}」" else "已替换「${text.take(12)}」")
            } else if (chapterUrl != null && netSource === source && sessionReady && !sourceChanging &&
                netSource.chapters.getOrNull(chapterIndex)?.url == chapterUrl &&
                (_state.value.chapterIndex == state.chapterIndex || _state.value.chapterIndex == chapterIndex)
            ) {
                _globalRuleRefreshChapter.value = chapterIndex
            } else {
                messageBus.emit("已保存全局规则")
            }
        }
    }

    /**
     * 指定章各段的正文，下标同排版元素（= `TextSelection.elementIndex`）；章标题、图片、空段是空串。
     * 选字「替换」弹窗拿它数「本章 N 处」、截预览（[replacePreview]）。
     *
     * 读的是分页缓存里的测量结果 —— 就是屏幕上那一份字（已按现有规则净化过），不另读章节文件。
     * 章标题（第 0 个元素）不算：净化只跑正文里的段落和小标题，标题里命中了也换不到。还没排好时是空表。
     */
    fun chapterParagraphs(chapterIndex: Int): List<String> {
        val result = paginated[chapterIndex] ?: return emptyList()
        val measured = result.measured
        val last = measured.keys.maxOrNull() ?: return emptyList()
        // 没取到的图那一行提示（「图片没加载出来 · 点按重试」）也量在表里，它不是正文，别让净化拿它去匹配
        val imageRows = result.chapter.pages.flatMapTo(HashSet()) { page ->
            page.items.mapNotNull { (it as? PageItem.ImageBox)?.takeIf(PageItem.ImageBox::failed)?.elementIndex }
        }
        return List(last + 1) { i -> if (i == 0 || i in imageRows) "" else measured[i]?.text.orEmpty() }
    }

    // ---------- 正文插图 ----------

    /**
     * 点了「图片没加载出来 · 点按重试」：再取一次，取到了按同一个字符偏移重排（图从提示条变回图，后面的字跟着挪），
     * 还是没取到就说一声 —— 什么反应都没有的话，人会以为没点上。
     */
    fun retryImage(box: PageItem.ImageBox) {
        val src = source ?: return
        val resourceId = box.resourceId
        val key = box.imageKey()
        val retry = DiagnosticTrace("reader.image.retry.end", "request")
        retry["book"] = diagnosticBook
        retry["chapter"] = _state.value.chapterIndex
        retry["image"] = UsageLog.reference(resourceId)
        retry["origin"] = if (src is NetReaderBookSource) "network" else "local"
        trace("image.retry", "trace_id" to retry.id, "image" to UsageLog.reference(resourceId),
            "chapter" to _state.value.chapterIndex)
        if (src is NetReaderBookSource) {
            if (key in pendingDecodes) {
                retry.outcome = "duplicate"
                retry.finish()
                return
            }
            retry.stage = "decode"
            decodeRetries[key] = retry
            readerImages.allowRetry(key)
            updateImage(key, null, failed = false)
            pendingDecodes.add(key)
            startDecoding()
            return
        }
        if (!retryingImages.add(resourceId)) {
            retry.outcome = "duplicate"
            retry.finish()
            return
        }
        messageBus.emit("正在重新加载图片…")
        viewModelScope.launch {
            var awaitingLayout = false
            try {
                retry.stage = "measure"
                if (!readerImages.retry(src, resourceId, retry)) {
                    messageBus.emit("图片还是没加载出来")
                } else if (src !== source) {
                    retry.outcome = "source_changed"
                } else {
                    retry.stage = "layout"
                    measuredRetries[resourceId] = retry
                    awaitingLayout = true
                    navigate(invalidate = true) { pendingTarget ?: position }
                    val layout = navJob
                    layout?.join()
                    // imagesFor 可能已经把这次请求交给了真正的解码任务。
                    if (resourceId in measuredRetries) {
                        when {
                            layout?.isCancelled == true -> retry.outcome = "cancelled"
                            _state.value.failure != null -> retry.fail("layout")
                            else -> retry.outcome = "not_visible"
                        }
                    }
                }
            } catch (e: CancellationException) {
                retry.outcome = "cancelled"
                throw e
            } catch (e: Exception) {
                retry.fail(e)
                throw e
            } finally {
                retryingImages.remove(resourceId)
                if (!awaitingLayout || measuredRetries.remove(resourceId) != null) retry.finish()
            }
        }
    }

    /** 长按看大图：解一张不超过 [maxWidth]×[maxHeight] 的（调用方给屏幕的两倍，放大了也不糊） */
    suspend fun loadViewerImage(resourceId: String, maxWidth: Int, maxHeight: Int): ImageBitmap? {
        val src = source ?: return null
        return readerImages.decodeForViewer(src, resourceId, maxWidth, maxHeight)
    }

    /**
     * 复用活跃页仍在绘制的图，即使 LRU 已被系统清空。没解好的排进队列，完成时只更新对应的框。
     * 框的大小分页时就定了，图晚到不挪字，先画一块淡底占着（见 PageCanvas）。
     */
    private fun imagesFor(page: PageSpec, failed: MutableSet<Int>?): Map<Int, ImageBitmap> {
        val s = _state.value
        val retained = when {
            s.page?.spec === page -> s.page
            s.rightPage?.spec === page -> s.rightPage
            s.prevPage?.spec === page -> s.prevPage
            s.prevRightPage?.spec === page -> s.prevRightPage
            s.nextPage?.spec === page -> s.nextPage
            s.nextRightPage?.spec === page -> s.nextRightPage
            s.afterNextPage?.spec === page -> s.afterNextPage
            else -> null
        }
        var out: HashMap<Int, ImageBitmap>? = null
        for (item in page.items) {
            if (item !is PageItem.ImageBox || item.failed) continue
            val key = item.imageKey()
            val bmp = retained?.images?.get(item.bitmapKey) ?: readerImages.bitmap(key)
            measuredRetries.remove(item.resourceId)?.let { retry ->
                retry.stage = "decode"
                when {
                    bmp != null -> retry.outcome = "cached"
                    readerImages.isUndecodable(key) -> retry.fail("blocked")
                    key in decodeRetries -> retry.outcome = "duplicate"
                    else -> {
                        decodeRetries[key] = retry
                        return@let
                    }
                }
                retry.finish()
            }
            if (bmp != null) {
                (out ?: HashMap<Int, ImageBitmap>().also { out = it })[item.bitmapKey] = bmp
            } else if (readerImages.isUndecodable(key)) {
                failed?.add(item.bitmapKey)
            } else {
                pendingDecodes.add(key)
            }
        }
        startDecoding()
        return out ?: emptyMap()
    }

    private fun startDecoding() {
        if (!readerImages.visible || pendingDecodes.isEmpty() || decodeJob?.isActive == true) return
        decodeJob = viewModelScope.launch {
            // 先让当前调用把页面写入状态。即便读取同步失败，也能把重试标记交给新页。
            yield()
            while (true) {
                val src = source ?: break
                val key = pendingDecodes.firstOrNull() ?: break
                val retry = decodeRetries[key]
                val bitmap = readerImages.decode(src, key, fit = src is NetReaderBookSource, retry = retry)
                ensureActive()
                if (src !== source) break
                pendingDecodes.remove(key)
                decodeRetries.remove(key)?.finish()
                updateImage(key, bitmap, failed = bitmap == null && src is NetReaderBookSource)
            }
        }
    }

    /** 解码完成时不能重新扫描 LRU 并排队，否则单图超预算或系统回收会让几张图互相挤掉、反复解码。 */
    private fun updateImage(key: ReaderImageKey, bitmap: ImageBitmap?, failed: Boolean) {
        _state.update { s ->
            s.copy(
                page = s.page?.withImage(key, bitmap, failed),
                rightPage = s.rightPage?.withImage(key, bitmap, failed),
                prevPage = s.prevPage?.withImage(key, bitmap, failed),
                prevRightPage = s.prevRightPage?.withImage(key, bitmap, failed),
                nextPage = s.nextPage?.withImage(key, bitmap, failed),
                nextRightPage = s.nextRightPage?.withImage(key, bitmap, failed),
                afterNextPage = s.afterNextPage?.withImage(key, bitmap, failed),
            )
        }
    }

    // ---------- 换源 ----------

    /** 面板只观察搜索，关面板时取消观察，后台的结果不会把面板重新打开。 */
    private var candidateObserver: Job? = null
    private var candidateSession: SourceCandidateSearch.Session? = null
    private var rawCandidates = emptyList<SearchResult>()

    fun searchOtherSources(force: Boolean = false) {
        val observer = DiagnosticTrace("reader.source.search.end", "check")
        observer["book"] = diagnosticBook
        trace("source.search", "trace_id" to observer.id, "force" to force)
        var ended = false
        fun finish(outcome: String) {
            if (ended) return
            ended = true
            observer.outcome = outcome
            observer.finish()
        }
        val b = book ?: return finish("no_book")
        if (sourceChanging || _state.value.changingSource) return finish("busy")
        // 点开手动面板即接管。保留原错误和手动搜索会话，收起时仍可重试，不重启自动探测。
        stopAutoChangeSource()
        candidateObserver?.cancel(SearchStopped("replaced"))
        candidateSession = null
        rawCandidates = emptyList()
        _state.update {
            it.copy(
                autoChangeDeadline = null, autoChangeDone = 0, autoChangeTotal = 0,
                sourceCandidates = emptyList(), searchingSources = true, authorMismatched = 0,
                sourcesDone = 0, sourcesTotal = 0, currentLatestChapter = currentLatestChapter(b),
                checkAuthor = appPrefs.changeSourceCheckAuthorState.value ?: it.checkAuthor,
            )
        }
        observer.stage = "open"
        candidateObserver = viewModelScope.launch {
            try {
                val name = _state.value.currentSourceName.takeIf { sessionReady }
                val search = sourceRepo.candidateSearch.open(engine, b, name, force)
                ensureActive()
                observer["task_id"] = search.taskId
                observer.stage = "observe"
                candidateSession = search
                val checkAuthor = appPrefs.changeSourceCheckAuthor.first()
                ensureActive()
                _state.update { it.copy(checkAuthor = checkAuthor) }
                search.progress.collect { result ->
                    ensureActive()
                    // 原来源也随结果保留。换过去后重新打开，排除的是新来源。
                    rawCandidates = result.results.filter { it.sourceId != b.sourceId }
                    val current = result.results.size - rawCandidates.size
                    _state.update {
                        it.copy(
                            searchingSources = result.searching,
                            sourcesDone = result.done - current,
                            sourcesTotal = result.total - current,
                        ).withCandidates()
                    }
                    if (!ended) {
                        observer["done"] = result.done
                        observer["total"] = result.total
                        if (!result.searching) {
                            observer["candidates"] = _state.value.sourceCandidates?.size
                            observer["filtered"] = _state.value.authorMismatched
                            finish(when {
                                result.error -> "failed"
                                result.cancelled -> "task_cancelled"
                                else -> "complete"
                            })
                        }
                    }
                    if (result.error) messageBus.emit("读取来源失败，请重新搜索")
                }
            } catch (e: CancellationException) {
                finish((e as? SearchStopped)?.reason ?: "closed")
                throw e
            } catch (e: Exception) {
                observer.fail(e)
                finish("failed")
                ensureActive()
                _state.update { it.copy(searchingSources = false) }
                messageBus.emit("读取来源失败，请重新搜索")
            }
        }
    }

    /** 自动换源仍用历史命中排先后，不把缓存当作正文可用的证明。 */
    private suspend fun bookHits(book: BookEntity): Map<String, Boolean> {
        val hits = try {
            hitDao.getByBook(bookId).associateTo(HashMap()) { it.sourceId to it.hit }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            hashMapOf<String, Boolean>()
        }
        // 删除后重新试读没有历史命中记录。先试刚搜到这本书的来源，避免在数千条规则里从头找。
        for (id in BookPreviewCandidates.sourceIds(book.title, book.author)) hits[id] = true
        return hits
    }

    /** 拨动「匹配作者」：就地重筛已搜到的结果，不重新发请求 */
    fun setCheckAuthor(on: Boolean) {
        if (_state.value.sourceCandidates == null) return
        viewModelScope.launch { appPrefs.setChangeSourceCheckAuthor(on) }
        _state.update { it.copy(checkAuthor = on).withCandidates() }
    }

    private fun ReaderUiState.withCandidates(): ReaderUiState {
        if (!checkAuthor) return copy(sourceCandidates = rawCandidates, authorMismatched = 0)
        val author = book?.author.orEmpty()
        val kept = rawCandidates.filter { TitleMatch.authorMatches(it.author, author) }
        return copy(sourceCandidates = kept, authorMismatched = rawCandidates.size - kept.size)
    }

    /** 换源面板「当前」卡上的最新章：本机目录的最后一章；目录还没抓到（书打不开）退回书行上记的 */
    private fun currentLatestChapter(b: BookEntity): String? =
        _state.value.toc.lastOrNull()?.title ?: b.latestChapterTitle

    fun applyChangeSource(candidate: SearchResult) {
        val b = book ?: return
        // 正在换源就别再受理下一次点击，避免同一本书的 changeSource 交错执行
        if (_state.value.changingSource || candidate !in rawCandidates) return
        val revision = candidateSession?.revisions?.get(candidate.sourceId) ?: return
        viewModelScope.launch {
            val diagnostics = SourceSwitchDiagnostics(checkNotNull(coroutineContext[Job]), diagnosticBook,
                (pendingTarget ?: position).chapterIndex, _state.value.failure?.loadId, "manual", UsageLog.reference(candidate.sourceId))
            _state.value = _state.value.copy(
                changingSource = true,
                changingTo = candidate.sourceId,
                autoChangeDeadline = null,
            )
            // 用户亲自选了源：掐掉可能还在跑的自动换源，否则它探测成功后会把用户的选择覆盖掉
            autoChangeJob?.cancel()
            autoChangeUsed = true
            // 旧源的预取还在飞：必须等它停，否则清完缓存后它们回来会把旧正文写进新源的缓存目录。
            // beginSourceChange 放进 try：等预取停下时被取消，finally 也得把计数还回去
            try {
                beginSourceChange()
                val rule = sourceRepo.candidateRule(candidate.sourceId, revision)
                if (rule == null) {
                    diagnostics.end("stale")
                    // 提示而不是 error：error 会把整个阅读区换成报错页，可旧源明明还读得好好的 ——
                    // 换源没成，眼前这一页不该跟着没了
                    _state.value = _state.value.copy(changingSource = false, changingTo = null)
                    messageBus.emit("来源已变更，请重新搜索")
                    return@launch
                }
                // 失败时进度还停在上次显示的页面。手动接管和自动换源应对齐同一目标章。
                val failedTarget = pendingTarget?.takeIf { sessionReady && _state.value.failure != null }
                netBookRepo.changeSource(
                    b, candidate, rule,
                    alignFrom = failedTarget?.let { NetBookRepository.ReadAnchor(it.chapterIndex, 0) },
                    candidateRevision = revision,
                )
                    .onSuccess {
                        dismissAutoChanged()
                        dismissSourcePanel()
                        _state.value = _state.value.copy(
                            changingSource = false,
                            changingTo = null,
                            menuVisible = false,
                            loading = true,
                            // 换源多半就是为了绕开上一个源的报错；不清掉的话新源加载成功了
                            // 还挂着旧错误，用户以为换源没生效
                            failure = null,
                        )
                        // 分页缓存由 loadSession 清掉 —— 在这里清会与在飞的预加载抢
                        diagnostics.end("success")
                        loadSession(manual = true, switchId = diagnostics.id)
                    }
                    .onFailure {
                        diagnostics.end("failed", it)
                        // 同上：旧源还能读，失败只提示一句，面板留着让用户换一个试。
                        // 本来就停在报错页（读不出来才来换源）的，报错页原样留着，重试/换源的出口都还在
                        _state.value = _state.value.copy(changingSource = false, changingTo = null)
                        messageBus.emit("换源失败: ${it.message}")
                    }
            } finally {
                endSourceChange()
            }
        }
    }

    /**
     * 换源开始：停掉旧源的预取/邻章预载并等它们真停下，此后不再起新的；旧源抓到的正文也不再落盘。
     *
     * 从前只在开头 stopPrefetch 一次。换源要走一趟网络（详情 + 目录），这几秒里用户关掉面板接着翻，
     * showPage 又把预载、预取拉起来了 —— 它们走的还是旧源，在 changeSource 清完缓存之后才写回来：
     * 旧源的正文成了新目录里的「已缓存」。
     */
    private suspend fun beginSourceChange() {
        stopSpeech(returnToText = false)
        sourceChangesInFlight++
        (source as? NetReaderBookSource)?.cacheWritesHeld = true
        val upgrade = legacyImageUpgradeJob
        stopLegacyImageUpgrade()
        upgrade?.join()
        // 等手动刷新完全退出，避免旧源正文在换源清缓存之后才写回。
        chapterRefreshJob?.cancelAndJoin()
        chapterRefreshJob = null
        stopPrefetch()
    }

    /** 换源结束（成功、失败、被取消都走这里）。没换成的话旧源还在用，恢复它的缓存写入 */
    private fun endSourceChange() {
        sourceChangesInFlight--
        if (!sourceChanging) (source as? NetReaderBookSource)?.cacheWritesHeld = false
    }

    // ---------- 自动换源 ----------

    /** 换源前的现场：撤销要靠它原样退回去 */
    private data class UndoSnapshot(
        val sourceId: String,
        val bookUrl: String,
        val anchor: NetBookRepository.ReadAnchor,
    )

    private var undoSnapshot: UndoSnapshot? = null
    private var autoChangeJob: Job? = null
    private var autoDiagnostics: SourceSwitchDiagnostics? = null

    /**
     * 一次阅读会话最多自动换一次。
     *
     * 探测时已经把这一章的正文真抓下来过了 —— 换过去还失败，说明问题不在书源
     * （网断了、规则被净化规则吃空了……），再换一个只会把用户在几个源之间反复甩，
     * 而且每换一次就清一次正文缓存。到此为止，把选择权交回给用户。
     */
    private var autoChangeUsed = false
    private var lastReadableChapter: Int? = null

    /** 只中止探测，绝不打断换源提交。点击停止、退出或手动接管后，迟到的结果不得改写来源。 */
    fun stopAutoChangeSource() {
        val state = _state.value
        if (state.changingSource || autoChangeJob?.isActive != true) return
        autoChangeUsed = true
        autoDiagnostics?.end("stopped", done = state.autoChangeDone)
        autoChangeJob?.cancel()
        if (state.autoChangeDeadline == null) return
        _state.value = state.copy(
            autoChangeDeadline = null,
            failure = state.failure?.copy(status = "已停止自动换源"),
        )
    }

    /**
     * 正文/目录读不出来 → 去找一个真能读的源。
     *
     * 必须**异步启动**：调用点（ensurePaginated）是在 engineMutex 里跑的，
     * 而换完源要走 loadSession，它也要拿这把锁 —— 同步调用就是自锁。
     */
    private fun maybeAutoChangeSource(cause: ChapterFailure, target: ReadPosition) {
        val b = book ?: return
        if (b.type != BookType.NET) return // 本地书没有"源"可换
        if (autoChangeUsed || autoChangeJob?.isActive == true || _state.value.changingSource ||
            _state.value.sourceCandidates != null) return

        autoChangeJob = viewModelScope.launch {
            if (!appPrefs.autoChangeSource.first()) return@launch
            ensureActive()
            if (_state.value.failure !== cause || _state.value.sourceCandidates != null) return@launch
            // 进度仍停在上一章时，只挡住读不出的目标章。换书、换来源或翻到别章不受影响。
            if (!appPrefs.sourceRetries.reserve(b, target.chapterIndex)) {
                trace("source.auto.deferred", "chapter" to target.chapterIndex)
                return@launch
            }
            ensureActive()
            if (book !== b || _state.value.failure !== cause || _state.value.sourceCandidates != null) return@launch
            autoChangeUsed = true
            val diagnostics = SourceSwitchDiagnostics(checkNotNull(coroutineContext[Job]), diagnosticBook,
                target.chapterIndex, cause.loadId, "auto")
            autoDiagnostics = diagnostics

            val deadline = SystemClock.uptimeMillis() + AutoSourceSwitcher.PROBE_TIMEOUT_MS
            _state.value = _state.value.copy(
                autoChangeDeadline = deadline,
                autoChangeDone = 0,
                autoChangeTotal = 0,
            )
            fun failed(reason: String, outcome: String = "failed", error: Throwable? = null) {
                ensureActive()
                diagnostics.end(outcome, error, _state.value.autoChangeDone)
                _state.update {
                    if (it.failure !== cause) it.copy(autoChangeDeadline = null)
                    else it.copy(autoChangeDeadline = null, loading = false,
                        failure = cause.copy(status = "自动换源失败：$reason"))
                }
            }
            val workers = this
            val probe = try {
                withTimeout(AutoSourceSwitcher.PROBE_TIMEOUT_MS) {
                    // 探测失败的那一章，不能拿上一个已读章节代替。
                    val chapterTitle = chapterDao.get(bookId, target.chapterIndex)?.title
                        ?: b.pendingChapterTitle?.takeIf { it.isNotBlank() }
                    autoSwitcher.findWorkingSource(
                        workerScope = workers,
                        title = b.title,
                        author = b.author.orEmpty(),
                        exclude = b.sourceId,
                        target = AutoSourceSwitcher.Target(target.chapterIndex, chapterTitle),
                        checkAuthor = appPrefs.changeSourceCheckAuthor.first(),
                        bookHits = bookHits(b),
                        onRejected = diagnostics::reject,
                        onProgress = { done, total ->
                            ensureActive()
                            _state.update { it.copy(autoChangeDone = done, autoChangeTotal = total) }
                        },
                    )
                }
            } catch (e: TimeoutCancellationException) {
                return@launch failed("搜索超时，请手动选择来源", "timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@launch failed("读取来源失败，请手动选择来源", error = e)
            } ?: return@launch failed("未找到能读这一章的其他来源", "no_match")
            ensureActive()
            // 探测期间始终可转手动。只有正式切换的本地写入阶段锁住入口，防止两次换源交错提交。
            if (_state.value.failure !== cause || _state.value.sourceCandidates != null) {
                diagnostics.end("superseded", done = _state.value.autoChangeDone)
                _state.update { it.copy(autoChangeDeadline = null) }
                return@launch
            }
            _state.update { it.copy(changingSource = true, autoChangeDeadline = null) }
            // 旧源的预取还在天上飞。必须等它停，否则 changeSource 清完缓存之后它们才回来，
            // 会把**旧源的正文**写进新源的缓存目录，并给新目录的同序号章节打上"已缓存"。
            // 换源期间也不许再起新的（见 beginSourceChange）。
            try {
                beginSourceChange()

                // 停旧来源的预取可能挂起，提交前再次确认规则仍有效。
                if (sourceRepo.candidateRule(probe.rule.id, probe.revision) == null) {
                    return@launch failed("来源已变更，请重新搜索", "stale")
                }
                // 撤销退回的是「原来读到的那个字」—— 最后真正显示出来的 position，而不是没读出来的目标章
                val snapshot = b.sourceId?.let { sid ->
                    b.bookUrl?.let { url ->
                        UndoSnapshot(sid, url, NetBookRepository.ReadAnchor(position.chapterIndex, position.charOffset))
                    }
                }

                netBookRepo.changeSource(
                    b, probe.result, probe.rule,
                    // 库里存的进度还是上一章；按它对齐，换完源就落回刚读完那章 —— 要按目标章对齐
                    alignFrom = NetBookRepository.ReadAnchor(target.chapterIndex, 0),
                    verified = probe,
                )
                    .onSuccess {
                        undoSnapshot = snapshot
                        diagnostics.end("success", done = _state.value.autoChangeDone, selected = probe.rule.id)
                        _state.value = _state.value.copy(
                            loading = true,
                            failure = null,
                            autoChangedTo = probe.rule.name,
                        )
                        loadSession(verified = probe, switchId = diagnostics.id)
                    }
                    .onFailure { failed(it.message ?: "无法切换来源", error = it) }
            } finally {
                endSourceChange()
                _state.update { it.copy(changingSource = false) }
            }
        }
    }

    /**
     * 撤销自动换源，退回原来的源和原来读到的那个字。
     *
     * 自动换源可能换到删减版或另一个译本 —— 正文跟原来根本不是一回事。用户得有一键退回的路，
     * 否则"帮了倒忙"就成了不可逆的。
     */
    fun undoAutoChange() {
        trace("source.change.undo")
        val snap = undoSnapshot ?: return
        val b = book ?: return
        // 与 applyChangeSource 同一道闸：换源要走一整趟网络（详情+目录+清缓存+改库），
        // 连点两下就会有两趟 changeSource 交错写同一本书。这里的 undoSnapshot 还得等
        // onSuccess 才置空，光靠它拦不住第二次点击。
        if (sourceChanging || _state.value.changingSource) return
        viewModelScope.launch {
            val diagnostics = SourceSwitchDiagnostics(checkNotNull(coroutineContext[Job]), diagnosticBook,
                position.chapterIndex, _state.value.failure?.loadId, "undo", UsageLog.reference(snap.sourceId))
            _state.value = _state.value.copy(changingSource = true)
            var started = false
            try {
                val rule = sourceRepo.getRule(snap.sourceId)
                if (rule == null) {
                    diagnostics.end("missing")
                    undoSnapshot = null
                    _state.value = _state.value.copy(autoChangedTo = null)
                    messageBus.emit("原来源已不存在，无法退回")
                    return@launch
                }
                started = true
                beginSourceChange()

                val back = SearchResult(
                    title = b.title,
                    bookUrl = snap.bookUrl,
                    author = b.author,
                    sourceId = rule.id,
                    sourceName = rule.name,
                )
                netBookRepo.changeSource(b, back, rule, restore = snap.anchor)
                    .onSuccess {
                        undoSnapshot = null
                        // autoChangeUsed 保持 true：用户明确表示要待在这个源上。
                        // 放开的话，回来立刻又读不出正文，转头就被自动换走 —— 撤销等于没撤。
                        _state.value = _state.value.copy(
                            changingSource = false,
                            autoChangedTo = null,
                            loading = true,
                            failure = null,
                        )
                        diagnostics.end("success")
                        loadSession(manual = true, switchId = diagnostics.id)
                    }
                    .onFailure {
                        diagnostics.end("failed", it)
                        _state.value = _state.value.copy(changingSource = false)
                        messageBus.emit("退回失败: ${it.message}")
                    }
            } finally {
                if (started) endSourceChange()
                _state.update { it.copy(changingSource = false) }
            }
        }
    }

    /** 提示胶囊到点收起、用户没撤销：撤销窗口就此关上 */
    fun dismissAutoChanged() {
        undoSnapshot = null
        _state.value = _state.value.copy(autoChangedTo = null)
    }

    fun dismissSourcePanel() {
        candidateObserver?.cancel(SearchStopped("dismissed"))
        candidateObserver = null
        candidateSession = null
        rawCandidates = emptyList()
        _state.value = _state.value.copy(sourceCandidates = null, searchingSources = false)
    }

    // ---------- 内部 ----------

    /** 定位到指定位置：必要时加载+分页该章，并预取相邻章 */
    private suspend fun showPosition(
        target: ReadPosition,
        tocAnchor: String? = null,
        bookmark: BookmarkEntity? = null,
        recovery: ChapterFailure? = null,
    ) {
        // 这条永远是"用户在等的那一章"（进书、翻章、跳目录、重试都走这里），预取不走这里
        pendingTarget = target
        pendingTocAnchor = tocAnchor
        val src = source
        val startSpec = spec
        val startGen = tocGeneration
        val simplify = _state.value.settings.simplifyChinese
        val shortened = shortenChapterTitle(src)
        val result = ensurePaginated(
            target.chapterIndex,
            userFacing = true,
            notifyAfterChar = if (tocAnchor == null) target.charOffset else Int.MAX_VALUE,
            acceptPreview = bookmark?.let { mark -> { partial -> partial.acceptsBookmarkPosition(mark) } },
            notifyAnchor = tocAnchor?.takeUnless { speech.state.value.active },
            recovery = recovery,
        ) ?: run {
            // ensurePaginated 的前置守卫是静默返回 null 的。其中"排版环境还没就绪"
            // （source/facade/spec 为 null）属于正常启动时序 —— loadSession/onLayoutReady
            // 随后会再来一次，这里报错只会闪一下假错误。
            // 但环境已就绪却仍拿不到结果（如目录为空导致章号越界），就是真读不出来：
            // 必须让 loading 落地，否则又是一个"永远转圈且没有出口"。
            // 加载期间换了源也不报：ensurePaginated 是有意丢掉旧源结果，新会话随后会自己再定位一次。
            // 加载期间换了视口（旋转、改字号）同理：结果按旧 spec 排的被丢掉了，onLayoutReady
            // 排着队，拿到锁就会按 [pendingTarget] 重来 —— 这里报错只会闪一下假的「读不出来」。
            // 加载期间目录换过（后台追更）也一样：旧序号的结果被丢掉，syncSessionToc 已按新序号重新发起。
            if (src != null && source === src && facade != null && spec != null &&
                spec == startSpec && tocGeneration == startGen && shortened == shortenChapterTitle(src) &&
                simplify == _state.value.settings.simplifyChinese && _state.value.failure == null
            ) {
                Log.w(TAG, "第 ${target.chapterIndex} 章取不到分页结果，且排版环境已就绪")
                navigationLog.finish("no_pages")
                _state.value = _state.value.copy(
                    loading = false,
                    scrollTransitionLoading = false,
                    failure = ChapterFailure("第 ${target.chapterIndex + 1} 章读不出来"),
                )
            }
            return
        }
        // 提前出页后 showPage 已清掉 pendingTarget。窗口前的页现在也排好了，页码可能已经变化，
        // 要按读者刚翻到的字符位置接上，不能再定位到进书那一页。
        if (pendingTarget == null && position.chapterIndex == target.chapterIndex) {
            val current = result.textOffsets.toDisplay(position.charOffset)
            showPage(
                target.chapterIndex, result.chapter.pageIndexFor(current),
                keepOffset = position.charOffset, tocAnchor = _state.value.tocPosition?.jumpedAnchor,
            )
            if (bookmark != null && position == target) {
                _state.value.page?.let { page ->
                    _bookmarkLanding.value = BookmarkLanding(page.spec, result.bookmarkHighlight(page, bookmark))
                }
                if (speech.state.value.active) speech.seek(target.chapterIndex, current)
            }
            preloadNeighbors(target.chapterIndex)
            return
        }
        val anchorOffset = tocAnchor?.let(result.chapter.anchorOffsets::get)
        val resolved = bookmark?.let { result.relocateBookmark(it) }
        val offset = resolved?.charOffset ?: anchorOffset?.let(result.textOffsets::toOriginal) ?: target.charOffset
        val pageIdx = when {
            tocAnchor != null -> result.chapter.pageIndexForAnchor(tocAnchor) ?: 0
            offset == Int.MAX_VALUE -> lastSpreadStartIndex(
                result.chapter.pages.size,
                spec?.isDualPage == true,
                crossChapter = _state.value.settings.dualPageCrossChapter,
            )
            else -> result.chapter.pageIndexFor(result.textOffsets.toDisplay(offset))
        }
        if (tocAnchor != null) {
            if (anchorOffset == null) messageBus.emit("无法定位此目录条目，已跳到本章开头")
            if (speech.state.value.active) speech.seek(target.chapterIndex, result.textOffsets.toDisplay(offset))
        }
        showPage(target.chapterIndex, pageIdx, keepOffset = offset, tocAnchor = tocAnchor?.takeIf { anchorOffset != null })
        if (resolved != null) {
            val page = _state.value.page ?: return
            _bookmarkLanding.value = BookmarkLanding(page.spec, result.bookmarkHighlight(page, resolved))
            if (speech.state.value.active) speech.seek(target.chapterIndex, result.textOffsets.toDisplay(offset))
        }
        preloadNeighbors(target.chapterIndex)
    }

    /**
     * 取正文并应用书内净化（本地书连同通用规则）。
     *
     * 书内净化在这里做、而不是抓取时：用户在阅读页长按选中一句话建规则，指望的是眼前
     * 这一页立刻干净 —— 而这一页早就缓存好了，抓取时的净化再也不会跑到它头上。
     * 本地书没有「抓取时」，通用规则也只能在这里跑。
     */
    private suspend fun loadPurified(
        raw: ChapterContent,
        chapterIndex: Int,
        reportTimeout: Boolean = true,
        checkOnlineChapter: Boolean = false,
        loadId: Int? = null,
        operation: String = "load",
    ): ChapterContent {
        // 全书搜索不逐章追踪。仅在本地书真实加载时观察删空，不改变原来的空章处理。
        val localLoad = loadId != null && book?.let { it.type != BookType.NET } == true
        val (content, timedOut) = purifyReaderContent(raw, book, bookId, replaceRules, chineseConverter,
            checkOnlineChapter, onDeletion = if (localLoad) { deletion ->
                tracePurifyDeletion(deletion, diagnosticBook, chapterIndex, "local_load", loadId)
            } else null)
        // 邻章可能只是预载，净化超时等到该章实际显示时再提示。
        if (reportTimeout) {
            if (timedOut) trace("chapter.purify.timeout", "chapter" to chapterIndex, "load_id" to loadId,
                "stage" to "render", "purifier" to "user", "operation" to operation)
            if (timedOut) purifySkipped.add(chapterIndex) else purifySkipped.remove(chapterIndex)
        }
        return content
    }

    private fun prepareChapter(content: ChapterContent, title: String) =
        prepareReaderChapter(content, title, book?.title.orEmpty())

    private suspend fun chapterText(title: String, content: ChapterContent, simplify: Boolean) =
        readerChapterText(title, content, simplify, chineseConverter)

    /** 这一章是按未净化显示的（净化超时）：显示出来时提示一次 */
    private fun notifyIfUnpurified(chapterIndex: Int) {
        if (purifySkipped.remove(chapterIndex)) {
            messageBus.emit("净化规则太复杂已跳过，本章未净化")
        }
    }

    private fun renderable(result: Paginator.Result, pageIndex: Int): RenderablePage? {
        val page = result.chapter.pages.getOrNull(pageIndex) ?: return null
        val failedImages = if (source is NetReaderBookSource) mutableSetOf<Int>() else null
        return RenderablePage(
            spec = page,
            measured = result.measured,
            images = imagesFor(page, failedImages),
            header = result.chapter.title,
            footer = "${pageIndex + 1}/${result.chapter.pages.size}",
            failedImages = failedImages.orEmpty(),
        )
    }

    private fun chapterPageMeta(index: Int): ChapterPageMeta? =
        paginated[index]?.let { ChapterPageMeta(it.chapter.pages.size, it.complete, it.includesStart) }

    private fun renderableSlot(slot: PageSlot): RenderablePage? =
        paginated[slot.chapterIndex]?.let { renderable(it, slot.pageIndex) }

    private data class NeighborPages(
        val prev: RenderablePage? = null,
        val prevRight: RenderablePage? = null,
        val next: RenderablePage? = null,
        val nextRight: RenderablePage? = null,
        val afterNext: RenderablePage? = null,
    )

    private fun neighborPages(chapterIndex: Int, pageIndex: Int): NeighborPages {
        val result = paginated[chapterIndex] ?: return NeighborPages()
        val s = _state.value
        val prev = when {
            pageIndex > 0 -> renderable(result, pageIndex - 1)
            result.includesStart && chapterIndex > 0 -> paginated[chapterIndex - 1]?.takeIf { it.complete }
                ?.let { renderable(it, it.chapter.pages.lastIndex) }
            else -> null
        }
        fun after(chapter: Int, page: Int, pages: Paginator.Result): RenderablePage? = when {
            page + 1 < pages.chapter.pages.size -> renderable(pages, page + 1)
            pages.complete && chapter + 1 < s.chapterCount ->
                paginated[chapter + 1]?.takeIf { it.complete }?.let { renderable(it, 0) }
            else -> null
        }
        val next = after(chapterIndex, pageIndex, result)
        val afterNext = if (s.settings.flipAnimation == FlipAnimation.SCROLL && next != null &&
            scrollPageHeight(next) < (spec?.contentHeightPx ?: 0f)
        ) {
            val page = next.spec
            paginated[page.chapterIndex]?.let { after(page.chapterIndex, page.pageIndexInChapter, it) }
        } else null
        return NeighborPages(prev = prev, next = next, afterNext = afterNext)
    }

    private fun EpubSection?.displayTitle(fallback: String): String {
        if (this == null || entry.title.isBlank()) return fallback
        val title = if (_state.value.settings.simplifyChinese) chineseConverter.toSimplified(entry.title) else entry.title
        return if (shortenChapterTitle(source)) VolumeChapterTitle.parse(title)?.chapter ?: title else title
    }

    private fun pageSection(page: RenderablePage?, result: Paginator.Result?): EpubSection? {
        if (page == null || result == null) return null
        return epubNavigation?.section(result.chapter, page.spec.pageIndexInChapter, page.spec.startCharOffset)
    }

    /** 已缓存行坐标的段落可能已释放绘制对象。后台准备，避免第一次显示重排后的页面时在主线程补量。 */
    private fun Paginator.Result.prepareScreen(first: Int, count: Int, job: Job?) {
        for (i in first until first + count) {
            val page = chapter.pages.getOrNull(i) ?: continue
            for (item in page.items) {
                job?.ensureActive()
                if (item is PageItem.TextSlice) measured[item.elementIndex]?.renderHandle
            }
        }
    }

    /** 先准备当前屏，再向前后各准备两屏。只接触绘制句柄，不改已发布的页和阅读位置。 */
    private fun warmText(result: Paginator.Result, index: Int, dual: Boolean) {
        textWarmup?.cancel()
        val step = if (dual) 2 else 1
        textWarmup = viewModelScope.launch(Dispatchers.Default) {
            for (delta in intArrayOf(0, 1, -1, 2, -2)) {
                result.prepareScreen(index + step * delta, step, coroutineContext[Job])
            }
        }
    }

    /**
     * [keepOffset] 定位时保留的原始字符偏移。
     *
     * 不保留会丢进度：showPage 默认把 position 吸附到所在页的**起始**偏移，这在分页稳定时
     * 无损。可重进阅读页时视口要测两次（系统栏隐藏前 / 后），分页就跑了两遍 ——
     * 第一遍用较矮的视口，保存的偏移落进某一页后被吸附到那页开头（比原偏移更靠前），
     * 还顺手存回了库；第二遍视口变高、重新分页，再拿这个已经退化的偏移去定位，就退了一页。
     * 用户看到的正是「返回再进来，退回上一页」。
     */
    private fun showPage(chapterIndex: Int, pageIndex: Int, keepOffset: Int? = null, tocAnchor: String? = null) {
        val layout = spec ?: return
        val result = paginated[chapterIndex] ?: return
        val dualPage = layout.isDualPage
        val crossChapter = _state.value.settings.dualPageCrossChapter
        val displayIndex = if (dualPage && !crossChapter) pageIndex - (pageIndex % 2) else pageIndex
        if (displayIndex !in result.chapter.pages.indices) return
        val oldPage = _state.value
        val original = originalChapter
        if (original != null && original.url != (source as? NetReaderBookSource)?.chapters?.getOrNull(chapterIndex)?.url) {
            discardOriginalChapter()
        }
        if (oldPage.chapterIndex != chapterIndex) {
            if (_globalRuleRefreshChapter.value != chapterIndex) dismissGlobalRuleRefresh()
            recentChapterCrossing = if (oldPage.page != null && kotlin.math.abs(oldPage.chapterIndex - chapterIndex) == 1) {
                RecentChapterCrossing(oldPage.chapterIndex, chapterIndex, TimeSource.Monotonic.markNow())
            } else null
            val src = source as? NetReaderBookSource
            val upgradedUrl = upgradedChapterUrl
            if (upgradedUrl != null && src?.chapters?.getOrNull(oldPage.chapterIndex)?.url == upgradedUrl) {
                // 这一章已经离开，丢掉旧分页；下次预载或进入时从带图缓存重排。
                paginated.remove(oldPage.chapterIndex)
                upgradedChapterUrl = null
            }
        }
        if (oldPage.chapterIndex != chapterIndex || oldPage.pageInChapter != displayIndex) {
            decodeJob?.cancel()
            clearPendingDecodes()
        }
        val page = renderable(result, displayIndex) ?: return
        warmText(result, displayIndex, dualPage)
        val dualSpread = if (dualPage) {
            resolveDualSpread(
                PageSlot(chapterIndex, displayIndex),
                _state.value.chapterCount,
                ::chapterPageMeta,
                crossChapter = crossChapter,
            )
        } else null
        val right = dualSpread?.right?.let(::renderableSlot)
        val rightResult = dualSpread?.right?.let { paginated[it.chapterIndex] }
        val rightChapterTitle = rightResult?.chapter?.title.orEmpty()
        val rightPageCount = rightResult?.chapter?.pages?.size ?: 0
        if (_bookmarkLanding.value?.page != page.spec && _bookmarkLanding.value?.page != right?.spec) {
            _bookmarkLanding.value = null
        }
        // 同章双栏展开时保留落在右栏的字符偏移；跨章右栏属于下一章，不拿它的范围校验本章偏移。
        val sameChapterRight = right?.takeIf { it.spec.chapterIndex == chapterIndex }
        val offset = keepOffset
            ?.takeIf {
                val displayOffset = result.textOffsets.toDisplay(it)
                displayOffset in page.spec.startCharOffset until page.spec.endCharOffset ||
                    (sameChapterRight != null && displayOffset in sameChapterRight.spec.startCharOffset until sameChapterRight.spec.endCharOffset)
            }
            ?: result.textOffsets.toOriginal(page.spec.startCharOffset)
        val tocPage = if (sameChapterRight != null && result.textOffsets.toDisplay(offset) >= sameChapterRight.spec.startCharOffset) {
            sameChapterRight.spec
        } else {
            page.spec
        }
        val section = epubNavigation?.section(
            result.chapter, tocPage.pageIndexInChapter, result.textOffsets.toDisplay(offset), tocAnchor,
        )
        val leftSection = if (page.spec === tocPage) section else pageSection(page, result)
        val rightSection = if (right?.spec === tocPage) section else pageSection(right, rightResult)
        navigationLog.shown(
            page.spec, result.chapter.pages.size, offset,
            when {
                result.complete -> "complete"
                result.sectionWindow?.provisional == true -> if (result.includesStart) "partial" else "target"
                result.sectionWindow != null -> "window"
                else -> "partial"
            },
            section,
            changed = oldPage.chapterIndex != chapterIndex || oldPage.pageInChapter != displayIndex ||
                oldPage.pageCount != result.chapter.pages.size ||
                oldPage.page?.spec !== page.spec || oldPage.rightPage?.spec !== right?.spec,
        )
        position = ReadPosition(chapterIndex, offset)
        pendingTarget = null
        pendingTocAnchor = null
        val neighbors = if (dualSpread != null) {
            NeighborPages(
                prev = dualSpread.prevLeft?.let(::renderableSlot),
                prevRight = dualSpread.prevRight?.let(::renderableSlot),
                next = dualSpread.nextLeft?.let(::renderableSlot),
                nextRight = dualSpread.nextRight?.let(::renderableSlot),
                afterNext = null,
            )
        } else {
            neighborPages(chapterIndex, displayIndex)
        }
        // 自动探测时旋转或重新排版，原来源可能已恢复。不要让迟到的探测结果覆盖已显示的正文。
        if (_state.value.autoChangeDeadline != null) autoChangeJob?.cancel()
        if (source is NetReaderBookSource && lastReadableChapter != chapterIndex) {
            lastReadableChapter = chapterIndex
            book?.let { current ->
                viewModelScope.launch { appPrefs.sourceRetries.onReadable(current, chapterIndex) }
            }
        }
        _state.value = _state.value.copy(
            autoChangeDeadline = null,
            chapterIndex = chapterIndex,
            chapterTitle = leftSection.displayTitle(result.chapter.title),
            chapterRefreshFailed = _state.value.chapterRefreshFailed && _state.value.chapterIndex == chapterIndex,
            pageInChapter = displayIndex,
            pageCount = result.chapter.pages.size,
            pendingChapterProgress = if (!result.complete && section == null && result.chapter.totalChars > 0) {
                (result.textOffsets.toDisplay(offset).toFloat() / result.chapter.totalChars).coerceIn(0f, 1f)
            } else null,
            page = page,
            rightPage = right,
            rightChapterTitle = rightSection.displayTitle(rightChapterTitle),
            rightPageCount = rightPageCount,
            pageLayout = layout,
            tocPosition = result.tocReadingPosition(tocPage, offset, tocAnchor),
            epubSection = section,
            leftEpubSection = leftSection,
            rightEpubSection = rightSection,
            prevPage = neighbors.prev,
            prevRightPage = neighbors.prevRight,
            nextPage = neighbors.next,
            nextRightPage = neighbors.nextRight,
            afterNextPage = neighbors.afterNext,
            hasPrev = dualSpread?.hasPrev ?: (displayIndex > 0 || !result.includesStart || chapterIndex > 0),
            hasNext = dualSpread?.hasNext ?: (displayIndex + 1 < result.chapter.pages.size ||
                !result.complete ||
                chapterIndex + 1 < _state.value.chapterCount),
            loading = false,
            scrollTransitionLoading = false,
            failure = null,
            atBookEnd = false,
        )
        saveProgress()
        // 翻到一页 = 人在读。滚动越过页界也走这里
        readingClock.touch()
        if (readingClock.pendingMillis >= ReadingClock.FLUSH_EVERY_MS) flushReadingTime("interval")
        notifyIfUnpurified(chapterIndex)
        scheduleLegacyImageUpgrade(chapterIndex)
        // 滚动一次惯性就能甩过好几页，双栏步进为 2，临近章末提前预载邻章。
        val preloadEdge = if (dualPage) 2 else 1
        if (displayIndex <= preloadEdge || displayIndex >= result.chapter.pages.lastIndex - preloadEdge) {
            preloadNeighbors(chapterIndex)
        }
    }

    /**
     * 邻章分页完成后刷新相邻页图层，不动游标。
     *
     * 没变就别写：[RenderablePage] 不是 data class、每次现建，照写一份就是新实例 —— 邻章早就排好的话，
     * 这一下什么都没变，却让整棵阅读树重组一遍。
     */
    private fun refreshNeighbors() {
        val s = _state.value
        val result = paginated[s.chapterIndex] ?: return
        val dualPage = spec?.isDualPage == true
        val dualSpread = if (dualPage) {
            resolveDualSpread(
                PageSlot(s.chapterIndex, s.pageInChapter),
                s.chapterCount,
                ::chapterPageMeta,
                crossChapter = s.settings.dualPageCrossChapter,
            )
        } else null
        val right = dualSpread?.right?.let(::renderableSlot)
        val rightResult = dualSpread?.right?.let { paginated[it.chapterIndex] }
        val rightSection = if (right?.spec === s.rightPage?.spec) s.rightEpubSection else pageSection(right, rightResult)
        val rightChapterTitle = rightSection.displayTitle(rightResult?.chapter?.title.orEmpty())
        val rightPageCount = rightResult?.chapter?.pages?.size ?: 0
        val neighbors = if (dualSpread != null) {
            NeighborPages(
                prev = dualSpread.prevLeft?.let(::renderableSlot),
                prevRight = dualSpread.prevRight?.let(::renderableSlot),
                next = dualSpread.nextLeft?.let(::renderableSlot),
                nextRight = dualSpread.nextRight?.let(::renderableSlot),
                afterNext = null,
            )
        } else {
            neighborPages(s.chapterIndex, s.pageInChapter)
        }
        val hasPrev = dualSpread?.hasPrev ?: s.hasPrev
        val hasNext = dualSpread?.hasNext ?: s.hasNext
        if (samePage(right, s.rightPage) &&
            rightChapterTitle == s.rightChapterTitle &&
            rightPageCount == s.rightPageCount &&
            samePage(neighbors.prev, s.prevPage) && samePage(neighbors.prevRight, s.prevRightPage) &&
            samePage(neighbors.next, s.nextPage) && samePage(neighbors.nextRight, s.nextRightPage) &&
            samePage(neighbors.afterNext, s.afterNextPage) &&
            hasPrev == s.hasPrev && hasNext == s.hasNext
        ) return
        _state.value = s.copy(
            rightPage = right,
            rightChapterTitle = rightChapterTitle,
            rightPageCount = rightPageCount,
            rightEpubSection = rightSection,
            prevPage = neighbors.prev,
            prevRightPage = neighbors.prevRight,
            nextPage = neighbors.next,
            nextRightPage = neighbors.nextRight,
            afterNextPage = neighbors.afterNext,
            hasPrev = hasPrev,
            hasNext = hasNext,
        )
    }

    /**
     * 同一份分页结果里的同一页：[renderable] 每次现建外壳，里头的 PageSpec / 测量表是同一个实例。
     * 挂着的图也要一样：图晚到的那一页是同一个 PageSpec，不比图的话新到的图永远挂不上去
     */
    private fun samePage(a: RenderablePage?, b: RenderablePage?): Boolean =
        a === b || (a != null && b != null && a.spec === b.spec && a.measured === b.measured &&
            a.images == b.images && a.failedImages == b.failedImages)

    /**
     * [userFacing] 这一章是不是用户正在等的那一章 —— **由调用方声明，不要再靠 position 去猜**。
     *
     * 从前这里判的是 `chapterIndex == position.chapterIndex`，本意没错：邻章预取失败不该弹错误、
     * 更不该触发自动换源。但 position 只在 showPage **成功之后**才更新，用户从第 N 章翻向 N+1 时
     * 它还停在 N —— 于是"用户正翻向的这一章失败了"被误判成"后台预取失败"，一并吞掉：
     * loading 停在 true、error 是 null，页面永远转圈，连「重试/换源」的出口都不会出现
     * （ReaderScreen 的错误分支只在 error != null 时才渲染）。
     * 这也正是"上一秒还在看，翻到下一章就一直转圈"的成因。
     */
    private suspend fun ensurePaginated(
        chapterIndex: Int,
        userFacing: Boolean = false,
        notifyAfterChar: Int = 0,
        notifyAnchor: String? = null,
        replacement: ChapterContent? = null,
        recovery: ChapterFailure? = null,
        replacementLoadId: Int? = null,
        searchOffset: Int? = null,
        acceptPreview: ((Paginator.Result) -> Boolean)? = null,
    ): Paginator.Result? {
        if (replacement == null) paginated[chapterIndex]?.let { if (it.complete) return it }
        if (chapterIndex !in 0 until (_state.value.chapterCount)) return null
        val src = source ?: return null
        val facade = facade ?: return null
        val spec = spec ?: return null
        val gen = tocGeneration
        val shortenTitle = shortenChapterTitle(src)
        val simplify = _state.value.settings.simplifyChinese
        val sectionAnchors = epubNavigation?.sectionAnchors(chapterIndex).orEmpty()
        val alignSpreads = !_state.value.settings.dualPageCrossChapter
        // 发起这次加载的协程（跳章时就是 navJob）。部分结果的 showPage 是另投递到主线程的，
        // 不随它取消 —— 这一跳已经被下一次取代的话，别再把人拽回被放弃的那一章
        val caller = currentCoroutineContext()[Job]
        val loadId = replacementLoadId ?: chapterLoadSequence.incrementAndGet()
        val operation = if (replacementLoadId != null) "refresh" else "load"
        val loadStarted = TimeSource.Monotonic.markNow()
        var loadOutcome = "discarded"
        var acquireMs: Long? = null
        var purifyMs: Long? = null
        var imageMeasureMs: Long? = null
        var paginateWaitMs: Long? = null
        var paginateMs: Long? = null
        val original = originalChapter?.takeIf {
            it.visible && replacement == null && src is NetReaderBookSource && src.chapters.getOrNull(chapterIndex)?.url == it.url
        }
        var acquiring = original == null && replacement == null && src is NetReaderBookSource
        val netTiming = if (userFacing && acquiring) {
            NetReaderBookSource.LoadTiming()
        } else null
        trace("chapter.load.start", "chapter" to chapterIndex, "user_facing" to userFacing, "load_id" to loadId,
            "op_id" to (if (userFacing) navigationLog.id else null))
        if (recovery != null) trace("chapter.recovery", "chapter" to chapterIndex, "load_id" to loadId,
            "failed_load_id" to recovery.loadId, "action" to recovery.action.name.lowercase(), "original" to (original != null))
        return try {
            // 同一份 EPUB 跳到窗口之外时换一个优先排版的章节，沿用解析、净化和繁简转换结果。
            // 视口、来源或规则变更会清掉 paginated，正文与偏移表随对应的窗口一起失效。
            val preview = paginated[chapterIndex]?.takeIf { replacement == null && userFacing }
            val window = preview?.sectionWindow
            val text = if (window != null) {
                ReaderChineseText(window.title, window.content, preview.textOffsets)
            } else {
                val title = src.chapterTitle(chapterIndex) ?: ""
                // 正文开头和章节名重复的那一两行不排：排版自己会在章首排一个大标题（见 RepeatedTitle）。
                // 放在净化之后：开头的广告行先被删掉，下面那行标题才会露到第一行来。
                // 进度按章内字符偏移记，去掉一行标题旧进度往后挪十来个字，仍落在同一页，不另做迁移
                val raw = replacement ?: original?.body ?: measureChapterStage({ acquireMs = it }) {
                    // 只把本次超时当成加载失败，正常取消仍须向上传递。
                    withTimeoutOrNull(CONTENT_TIMEOUT_MS) {
                        if (src is NetReaderBookSource) src.loadChapter(chapterIndex, netTiming, loadId)
                        else src.loadChapter(chapterIndex)
                    } ?: throw ContentTimeoutException()
                }
                acquiring = false
                val purified = if (original != null) raw else measureChapterStage({ purifyMs = it }) {
                    loadPurified(raw, chapterIndex, checkOnlineChapter = src is NetReaderBookSource,
                        loadId = loadId, operation = operation)
                }
                // 关着图时，给纯图片章提供就地开启图片的入口。
                // 看的是去掉重复标题**之前**：那一行标题也是字，从前它在时这一章不算空
                if (!spec.showImages && book?.type == BookType.NET &&
                    purified.elements.isNotEmpty() && purified.elements.all { it is ContentElement.Image }
                ) {
                    throw ImageOnlyChapterException()
                }
                chapterText(title, prepareChapter(purified, title), simplify)
            }
            val content = text.content
            // 与目录一样解析当前展示文字。分页仍接收完整标题和偏移映射。
            val displayTitle = if (shortenTitle) VolumeChapterTitle.parse(text.title)?.chapter ?: text.title else text.title
            // 搜索位置已经是显示坐标，进度和书签保存的是原文坐标。
            val displayTarget = searchOffset ?: text.offsets.toDisplay(notifyAfterChar)
            // 本地插图排到时再分批读尺寸。网络插图先留框，交给可见页的解码队列。
            val imageSizes = if (spec.showImages && src !is NetReaderBookSource) {
                readerImages.chapterSizes(src, content, loadId)
            } else null
            val reservedImage = if (spec.showImages && src is NetReaderBookSource) {
                ImageInfo.Reserved(content.elements.all { it is ContentElement.Image })
            } else null
            val lease = measurements.begin(chapterIndex, userFacing) ?: return null
            // 视口、来源、目录或文字设置变化时，作废旧分页和中间结果。
            fun stale() = lease.superseded || facade !== this@ReaderViewModel.facade ||
                spec != this@ReaderViewModel.spec || src !== source || gen != tocGeneration ||
                (original != null && original !== originalChapter) ||
                shortenTitle != shortenChapterTitle(src) || simplify != _state.value.settings.simplifyChinese
            val waitStarted = TimeSource.Monotonic.markNow()
            val result = try {
                lease.withMeasurement {
                    paginateWaitMs = waitStarted.elapsedNow().inWholeMilliseconds
                    // 排队期间排版条件变化时，给新任务让出测量锁。
                    if (stale()) return null
                    if (replacement == null) paginated[chapterIndex]?.let {
                        if (it.complete) {
                            loadOutcome = "cached"
                            return it
                        }
                    }
                    measureChapterStage({ paginateMs = it }) {
                        withContext(Dispatchers.Default) {
                            val job = coroutineContext[Job]
                            Paginator(facade).paginateInteractive(
                                chapterIndex, text.title, content, spec,
                                displayTitle = displayTitle,
                                textOffsets = text.offsets,
                                sectionAnchors = sectionAnchors,
                                alignSpreads = alignSpreads,
                                awaitIdle = ::awaitPreviewIdle,
                                notifyAfterChar = if (userFacing) displayTarget else Int.MAX_VALUE,
                                previewDeepJump = userFacing && replacement == null,
                                notifyAnchor = notifyAnchor,
                                images = { image ->
                                    reservedImage ?: imageSizes?.let { sizes ->
                                        sizes.cached(image.resourceId) ?: lease.withoutMeasurement {
                                            sizes.load(image.resourceId)
                                        }
                                    }
                                },
                                // 半截结果不会进缓存：取消会在 withContext 收尾时抛出，stale 由下面的检查丢掉
                                isAbandoned = { job?.isActive == false || stale() },
                                onMorePages = { more ->
                                    // 只扩充可翻范围。读者可能已经翻过页，这里不能按最初的目标重新定位。
                                    viewModelScope.launch(Dispatchers.Main) {
                                        if (caller?.isActive == false || stale()) return@launch
                                        val state = _state.value
                                        val previous = paginated[chapterIndex] ?: return@launch
                                        if (state.chapterIndex != chapterIndex || previous.complete ||
                                            previous.elementOffsets !== more.elementOffsets ||
                                            previous.chapter.pages.size >= more.chapter.pages.size ||
                                            state.page?.spec !== more.chapter.pages.getOrNull(state.pageInChapter)
                                        ) return@launch
                                        paginated[chapterIndex] = more
                                        _state.value = state.copy(pageCount = more.chapter.pages.size)
                                        refreshNeighbors()
                                    }
                                },
                                onPartial = { partial ->
                                    val anchorOffset = notifyAnchor?.let(partial.chapter.anchorOffsets::get)
                                    val offset = (anchorOffset ?: searchOffset)?.let(partial.textOffsets::toOriginal)
                                        ?: notifyAfterChar
                                    val page = partial.chapter.pageIndexFor(anchorOffset ?: displayTarget)
                                    val first = if (spec.isDualPage && alignSpreads) page - page % 2 else page
                                    partial.prepareScreen(first, if (spec.isDualPage) 2 else 1, job)
                                    // 窗口和完整结果的页号不同，分页表和界面必须在主线程一起切换。
                                    viewModelScope.launch(Dispatchers.Main) {
                                        if (caller?.isActive == false || stale() ||
                                            (replacement == null && paginated[chapterIndex]?.complete == true) ||
                                            acceptPreview?.invoke(partial) == false
                                        ) return@launch
                                        paginated[chapterIndex] = partial
                                        showPage(chapterIndex, page, keepOffset = offset, tocAnchor = notifyAnchor)
                                    }
                                },
                            )
                        }
                    }
                }
            } finally {
                measurements.finish(chapterIndex, lease)
                imageMeasureMs = imageSizes?.elapsedMs
                val resumedWait = lease.resumeWaitMs
                paginateWaitMs = paginateWaitMs?.plus(resumedWait) ?: waitStarted.elapsedNow().inWholeMilliseconds
                paginateMs = paginateMs?.let { (it - (imageMeasureMs ?: 0L) - resumedWait).coerceAtLeast(0L) }
            }
            // 排版中途被 isAbandoned 叫停的半截结果：不能当缓存。
            // 连点 A+、A- 回到原字号时，作废的条件到这里又不成立了，半截结果会被当成整章写进去
            // （页脚「1/3」而不是「1/25」，按偏移定位也会落到错的页）
            if (!result.complete || stale()) return null
            paginated[chapterIndex] = result
            // 目录跳章时 position 还停在旧章：若只按旧章号裁窗口，刚分好页的目标章会被
            // 当场剔除，随后 showPage 取不到分页结果直接 return，页面永远停在转圈。
            trimWindow(position.chapterIndex, alsoKeep = chapterIndex)
            loadOutcome = "ready"
            result
        } catch (e: CancellationException) {
            loadOutcome = "cancelled"
            // 翻页/换视口取消了上一次加载，不是"章节读不出来"。吞掉当失败会误触发自动换源。
            throw e
        } catch (e: Exception) {
            loadOutcome = "failed"
            // 预取失败（userFacing=false）不打扰用户，但**必须留痕**：从前这里把 e 整个丢掉，
            // 结果"预加载为什么没成功"在应用内外都查不到任何线索，只能看着转圈干瞪眼。
            val category = chapterFailureCategory(e)
            trace("chapter.load.failed", "chapter" to chapterIndex, "user_facing" to userFacing,
                "load_id" to loadId, "error" to category)
            tracePurifyDeletion(e, diagnosticBook, chapterIndex, operation, loadId)
            Log.w(TAG, "第 $chapterIndex 章分页失败（userFacing=$userFacing）：$category")
            if (userFacing && src === source && spec == this@ReaderViewModel.spec && gen == tocGeneration) {
                navigationLog.finish("load_failed")
                lastReadableChapter = null
                val url = (src as? NetReaderBookSource)?.chapters?.getOrNull(chapterIndex)?.url
                discardOriginalChapter()
                originalChapter = if (e is ChapterPurifiedException && url != null) {
                    OriginalChapter(url, ChapterContent(e.original.elements))
                } else null
                val action = when {
                    originalChapter != null -> ChapterAction.SHOW_ORIGINAL
                    e is ImageOnlyChapterException -> ChapterAction.SHOW_IMAGES
                    else -> ChapterAction.RETRY
                }
                val name = _state.value.currentSourceName.ifBlank { "当前来源" }
                val reason = when (category) {
                    "chapter_timeout", "network_timeout" -> "正文加载超时，请重试或更换来源"
                    "empty_chapter" -> "${name}未返回本章正文"
                    "user_purified" -> "净化规则移除了本章全部文字"
                    "image_only" -> "本章只有图片，开启在线书图片会使用流量"
                    else -> e.message?.takeIf { it.isNotBlank() } ?: "无法读取本章，请重试"
                }
                val cause = ChapterFailure(reason, src.chapterTitle(chapterIndex).orEmpty(), action, loadId = loadId)
                _state.value = _state.value.copy(
                    loading = false,
                    scrollTransitionLoading = false,
                    failure = cause,
                )
                // 显示设置、净化或排版失败可以在本地恢复，换掉已选来源反而会清除有效缓存。
                if (action == ChapterAction.RETRY && acquiring) {
                    maybeAutoChangeSource(cause, target = ReadPosition(chapterIndex, notifyAfterChar))
                }
            }
            null
        } finally {
            trace("chapter.load.end", "chapter" to chapterIndex, "user_facing" to userFacing,
                "load_id" to loadId, "outcome" to loadOutcome, "duration_ms" to loadStarted.elapsedNow().inWholeMilliseconds,
                "acquire_ms" to acquireMs, "purify_ms" to purifyMs, "image_measure_ms" to imageMeasureMs,
                "paginate_wait_ms" to paginateWaitMs, "paginate_ms" to paginateMs)
            if (netTiming != null) {
                trace("chapter.load.network", "chapter" to chapterIndex, "load_id" to loadId,
                    "cache_state" to netTiming.cacheState, "cache_read_ms" to netTiming.cacheReadMs,
                    "fetch_wait_ms" to netTiming.fetchWaitMs, "fetch_ms" to netTiming.fetchMs,
                    "cache_write_ms" to netTiming.cacheWriteMs, "cache_written" to netTiming.cacheWritten,
                    "write_status" to netTiming.writeStatus)
            }
        }
    }

    /**
     * 邻章预载的父 Job（挂在 viewModelScope 下）。每次出页都会发一轮，不能「新一轮取消旧一轮」——
     * 网络书拉一章要一两秒，连翻时就永远排不完。只在换源时由 [stopPrefetch] 一并掐掉并等停。
     */
    private val neighborJobs = SupervisorJob(viewModelScope.coroutineContext[Job])
    private val neighborScope = CoroutineScope(viewModelScope.coroutineContext + neighborJobs)

    /**
     * 一轮预载 / 预取是照着什么发起的。一章里每到首尾两页都会再要一次（[showPage]），
     * 跳章还会由 [showPosition] 再补一次 —— 一章四五轮，照着同一份条件重来纯属白干。
     * 源、排版参数、目录、预取章数任一变了，就是另一轮。
     */
    private data class PreloadKey(
        val source: ReaderBookSource,
        val center: Int,
        val spec: LayoutSpec?,
        val tocGeneration: Int,
        val ahead: Int = 0,
    )

    private var neighborKey: PreloadKey? = null
    private var neighborJob: Job? = null

    private fun preloadNeighbors(center: Int) {
        // 换源进行中不起新的预载/预取：它们走的还是旧源，等 changeSource 清完缓存才写回来，
        // 旧源的正文就成了新目录里的「已缓存」（见 beginSourceChange）。换完 loadSession 会重新发起
        if (sourceChanging || _state.value.refreshingChapter) return
        val src = source ?: return
        val count = _state.value.chapterCount
        fun needs(i: Int) = i in 0 until count && paginated[i]?.complete != true
        val key = PreloadKey(src, center, spec, tocGeneration)
        // 两侧都排好了就不必再起：showPage 出页时已经按它们算过 prev/next。
        // 同一份条件的那轮还在跑，也别再叠一轮 —— 叠上去的那轮会在锁外把正文再读一遍、再净化一遍。
        val dualPage = spec?.isDualPage == true
        val needNextTwo = dualPage && (paginated[center + 1]?.chapter?.pages?.size ?: 0) <= 2 && needs(center + 2)
        if ((needs(center + 1) || needs(center - 1) || needNextTwo) &&
            !(key == neighborKey && neighborJob?.isActive == true)
        ) {
            neighborKey = key
            neighborJob = neighborScope.launch {
                // 邻章排版不占 engineMutex：用户翻章的 IO 不该排队等上一章量字。
                // 各章共用文字测量锁，等图时可以让给前台。
                ensurePaginated(center + 1)
                refreshNeighbors()
                if (dualPage && (paginated[center + 1]?.chapter?.pages?.size ?: 0) <= 2 && needs(center + 2)) {
                    ensurePaginated(center + 2)
                    refreshNeighbors()
                }
                ensurePaginated(center - 1)
                refreshNeighbors()
            }
        }
        prefetchAhead(center)
    }

    private var prefetchJob: Job? = null
    private var prefetchKey: PreloadKey? = null

    /**
     * 往后预取正文进缓存。
     *
     * 翻到章末才去抓下一章，网络书必然卡一下 —— 提前抓好就没有这个停顿。
     * 邻章（center±1）由 preloadNeighbors 顺带排好版了，这里管的是**更远**的那几章：
     * 只把正文拉进缓存，不排版（排版结果持有 TextLayoutResult，很重，攒几章就 OOM）。
     *
     * 四条纪律：
     * - **不碰 engineMutex**。预取一占锁，用户翻页就得排队等它 —— 本来是为了不卡顿，
     *   结果反而卡得更死。
     * - 顺序抓，不并发。几章同时打同一个站点只会触发限流，把好书源熬成"加载失败"。
     * - 换页就取消上一轮：用户跳到别处去了，再抓原来那几章纯属浪费流量。
     * - **先等 [PREFETCH_LEAD_IN_MS]，让开正在播的动画**，理由见下。
     *
     * 那条等待不是保守，是量出来的。进书时缓存若是热的，每章十几毫秒就读完，5 章全挤在
     * 进书后 ~100ms 内 —— 读文件、切行、建元素表，全是密集分配。GC 一来**停的是所有线程，
     * 主线程也在内**，而这一坨正好砸在 260ms 入场动画的正中间：实测掉帧全部落在进书后
     * 56~147ms，之后 250ms 一帧不掉；同一本书清掉缓存（预取被迫走网络、挪出这个窗口）
     * 则一帧不掉。
     *
     * 预取的定义就是"**以后**可能用得上"，而动画是"用户**此刻**正在看"。让前者给后者让路，
     * 代价是零：用户还在看当前这页，几百毫秒之后才可能翻到预取的那几章。
     */
    private fun prefetchAhead(center: Int) {
        if (sourceChanging || _state.value.refreshingChapter) return // 理由同 preloadNeighbors
        val ahead = _state.value.settings.preloadChapters
        if (ahead <= 0) return
        val src = source ?: return
        val total = _state.value.chapterCount
        // 同一份条件的那轮还在跑、或已经跑完：不重开。跑完的那轮把该抓的都抓了（失败的等换章再试）；
        // 从前每到章首章尾都 cancel 重来，几章的缓存命中检查一遍遍地过。被取消的那轮（换源）照常重开
        val key = PreloadKey(src, center, spec, tocGeneration, ahead)
        if (key == prefetchKey && prefetchJob?.isCancelled == false) return
        prefetchKey = key
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch(Dispatchers.IO) {
            delay(PREFETCH_LEAD_IN_MS)
            for (i in (center + 2)..(center + 1 + ahead)) {
                if (i >= total) break
                if (!isActive) return@launch
                // 已缓存的话 prefetchChapter 只看一眼文件头就返回；没缓存才抓。
                // 网络书这条路径禁止开 WebView（见 NetReaderBookSource.prefetchChapter）。
                try {
                    src.prefetchChapter(i)
                } catch (e: CancellationException) {
                    // 换源/退出取消了预取。runCatching 会吞掉，循环继续往下章写，和清缓存打架。
                    throw e
                } catch (e: Exception) {
                    // 预取失败不影响当前阅读，静默跳过
                    tracePurifyDeletion(e, diagnosticBook, i, "prefetch")
                }
            }
        }
    }

    /**
     * 换源前必须等预取协程真正停掉。
     * [Job.cancel] 只发信号：预取可能还卡在写缓存，随后 [ChapterContentCache.clear] 会被它写脏。
     */
    private suspend fun stopPrefetch() {
        prefetchJob?.cancelAndJoin()
        prefetchJob = null
        prefetchKey = null
        neighborKey = null
        // 邻章预载同理：它也走 loadChapter，换源后回来会给新目录的同序号章节打上「已缓存」
        neighborJobs.children.toList().forEach { it.cancelAndJoin() }
    }

    /** 跨章后短暂保留出发方向的外侧一章，快速折返时可直接复用分页。 */
    private fun trimWindow(center: Int, alsoKeep: Int = center) {
        val crossing = recentChapterCrossing
        val recentNeighbor = crossing?.takeIf {
            it.to == center && it.at.elapsedNow().inWholeMilliseconds < CHAPTER_CROSSING_GRACE_MS
        }?.let { it.from + (it.from - it.to) }
        paginated.retainChapterWindow(center, alsoKeep, recentNeighbor)
    }

    private var saveProgressJob: Job? = null
    /** 试读选择不加入后不要再把进度写回 —— 那一行马上要被清掉 */
    private var skipProgressFlush = false

    /**
     * 库里的进度超出本机目录、补抓目录又失败（离线、书源抽风）时，[loadSession] 把位置夹到了末章开头。
     * 那只是个**占位**，不是用户读到的地方：从前照样被 showPage / 退后台写回库里，还带着新的 readAt ——
     * 同步按 readAt 取进度，这个倒退就赢过另一台设备的真实进度、扩散到所有设备。
     * 用户真正翻页 / 跳章之后才恢复写入。
     */
    private var progressHeld = false

    /** 试读结束：正式上架。调用方等它完成再退页，避免和丢弃竞态。 */
    suspend fun commitToShelf() = withContext(NonCancellable) {
        val p = speechPosition ?: position
        val readAt = ProgressWriteOrder.next(bookId)
        bookRepo.saveProgress(bookId, p.chapterIndex, p.charOffset, readAt, expectedLocalPath = book?.localPath,
            trigger = ProgressTrigger.TRIAL)
        bookRepo.commitToShelf(bookId)
        book = book?.copy(inShelf = true, deleted = false, removedFromShelf = false)
        _state.value = _state.value.copy(inShelf = true)
    }

    /** 试读结束：不上架。墓碑试读只清目录；新试读真删，不留同步墓碑。 */
    suspend fun discardUnshelved() = withContext(NonCancellable) {
        skipProgressFlush = true
        stopSpeech(returnToText = false)
        bookRepo.discardUnshelved(bookId)
    }

    private fun saveProgress() {
        if (skipProgressFlush || progressHeld || speechPosition != null) return
        // Capture the action order before the debounce coroutine is launched.
        // A cancelled old job may already be inside NonCancellable IO.
        val readAt = ProgressWriteOrder.next(bookId)
        saveProgressJob?.cancel()
        saveProgressJob = viewModelScope.launch {
            delay(PROGRESS_DEBOUNCE_MS)
            persistProgress(readAt)
        }
    }

    private suspend fun persistProgress(readAt: Long) {
        if (skipProgressFlush || progressHeld || speechPosition != null) return
        val current = book ?: return
        val p = position
        withContext(Dispatchers.IO + NonCancellable) {
            bookRepo.saveProgress(bookId, p.chapterIndex, p.charOffset, readAt, expectedLocalPath = current.localPath,
                trigger = ProgressTrigger.DEBOUNCE)
        }
    }

    /** 离开阅读页 / 进后台时立刻刷盘，避免防抖窗口里进程被杀丢进度 */
    fun flushProgress(disposed: Boolean = false) {
        flushProgressJob(if (disposed) ProgressTrigger.DISPOSE else ProgressTrigger.FLUSH)
    }

    private fun flushProgressJob(trigger: ProgressTrigger = ProgressTrigger.FLUSH): Job? {
        val current = book
        if (skipProgressFlush || progressHeld || speechPosition != null || current == null) {
            val reason = when {
                skipProgressFlush -> "disabled"
                progressHeld -> "held"
                speechPosition != null -> "speech_active"
                else -> "no_book"
            }
            trace("progress.write", "chapter" to position.chapterIndex, "offset" to position.charOffset,
                "trigger" to trigger.name.lowercase(), "outcome" to reason)
            return null
        }
        val readAt = ProgressWriteOrder.next(bookId)
        saveProgressJob?.cancel()
        val p = position
        return CoroutineScope(Dispatchers.IO + NonCancellable).launch {
            bookRepo.saveProgress(bookId, p.chapterIndex, p.charOffset, readAt, expectedLocalPath = current.localPath,
                trigger = trigger)
        }
    }

    // ---------- 阅读时长 ----------

    private val readingClock = ReadingClock()

    /** 阅读页回到前台（含刚打开）。之前在后台的时间不算 */
    fun onReaderStarted() {
        trace("started")
        readerImages.visible = true
        startDecoding()
        readingClock.start()
    }

    /** 进后台 / 离开阅读页：收尾这一段并落库 */
    fun onReaderStopped(disposed: Boolean = false) = endReading(if (disposed) "dispose" else "stop")

    private fun endReading(trigger: String) {
        navigationLog.finish("stopped")
        trace("stopped", "chapter" to _state.value.chapterIndex, "page" to _state.value.pageInChapter)
        decodeJob?.cancel()
        readerImages.visible = false
        readingClock.stop()
        flushReadingTime(trigger)
    }

    /** 与 [flushProgress] 同一个理由用进程级作用域：页面销毁时 viewModelScope 已经取消，最后一段会写丢 */
    private fun flushReadingTime(trigger: String) {
        val millis = readingClock.drain()
        if (millis <= 0) return
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO + NonCancellable).launch {
            try {
                readingStats.record(bookId, millis)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                trace("time.write", "trigger" to trigger, "outcome" to "failed", "error" to DiagnosticTrace.category(e))
                throw e
            }
        }
    }

    override fun onCleared() {
        clearPendingDecodes()
        trace("closed")
        speech.detach(speechListener)
        endReading("close")
        val finalWrite = flushProgressJob(ProgressTrigger.CLOSE)
        // 退场的 onDispose 也会刷盘，不能在释放阅读登记后再排进一笔旧版本的位置。
        skipProgressFlush = true
        val session = readingSession
        try {
            (source as? AutoCloseable)?.close()
        } finally {
            if (finalWrite == null) session?.close()
            else finalWrite.invokeOnCompletion { session?.close() }
        }
    }

    private companion object {
        const val TAG = "ReaderViewModel"


        /**
         * 预取前先等多久，理由见 [prefetchAhead]。
         *
         * 比进书入场动画（Motion.READER_ENTER_MS = 200）多留一倍：动画结束那一帧往往还在收尾，
         * 紧贴着开工等于没让。翻页时这条等待同样有益（让开翻页动画），而且不会饿着预取——
         * 用户读完一页远不止 400ms。
         */
        const val PREFETCH_LEAD_IN_MS = 400L
        const val CHAPTER_CROSSING_GRACE_MS = 2_000L
        // 退避可能由上一阅读会话设置，定期复查；真正抓取仍受缓存的共享退避限制。
        const val UPGRADE_DEFERRED_RECHECK_MS = 30_000L

        /**
         * 目录多久至多重读一次（[observeToc]）：预取连写几章，不该每章读一遍目录、重组一次菜单。
         * 面板上的缓存标记晚一秒亮无妨；进书那一刻也正好让开入场动画 —— loadSession 自己已经读过一遍目录
         */
        const val TOC_REFRESH_MS = 1_000L

        /** 进度写入防抖；离开阅读页走 [flushProgress] 兜住 */
        const val PROGRESS_DEBOUNCE_MS = 400L
        const val PREVIEW_IDLE_MS = 120L


        /**
         * 单章正文加载上限。超过就判这个源"网络很差"，触发自动换源。
         * 正常源 1-3 秒；15 秒还没回来的基本没救，继续等只是让用户对着转圈发呆。
         */
        const val CONTENT_TIMEOUT_MS = 15_000L
    }
}

/** 页面的测量结果和同章脚注同进同出。跳转目标和快速折返的邻章也保留完整分页。 */
internal fun MutableMap<Int, Paginator.Result>.retainChapterWindow(center: Int, alsoKeep: Int, recentNeighbor: Int?) {
    keys.retainAll { it in (center - 1)..(center + 1) || it == alsoKeep || it == recentNeighbor }
}
