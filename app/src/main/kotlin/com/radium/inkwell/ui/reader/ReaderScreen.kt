package com.radium.inkwell.ui.reader

import android.app.Activity
import android.content.ClipData
import android.view.WindowManager
import com.radium.inkwell.ui.theme.AppTheme
import com.radium.inkwell.util.UsageLog
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.areStatusBarsVisible
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import com.radium.inkwell.core.model.LinkTarget
import com.radium.inkwell.reader.render.DialogueHighlight
import com.radium.inkwell.reader.render.PageAnnotationHit
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.SelectionEnd
import com.radium.inkwell.reader.render.moveSelectionEnd
import com.radium.inkwell.reader.render.stepSelectionEnd
import com.radium.inkwell.reader.render.selectionHandlePosition
import com.radium.inkwell.reader.render.imageAt
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.render.extendSelection
import com.radium.inkwell.reader.render.selectWordAt
import com.radium.inkwell.reader.render.readableSelectionText
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.ui.text.style.TextAlign
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.ErrorState
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.FloatingGlassBar
import top.yukonga.miuix.kmp.basic.Icon
import com.radium.inkwell.ui.components.LocalBarBackdrop
import com.radium.inkwell.ui.components.LocalPageSettled
import com.radium.inkwell.ui.components.LocalOverlayBackdrop
import com.radium.inkwell.ui.components.LocalOverlayBackdropRegistry
import com.radium.inkwell.ui.components.LocalOverlayPageColor
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.forReader
import com.radium.inkwell.ui.components.recordGlassBackdrop
import com.radium.inkwell.ui.components.rememberGlassBackdrop
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppLoadingIndicator
import androidx.compose.runtime.snapshotFlow
import com.radium.inkwell.ui.components.BookCover
import com.radium.inkwell.ui.components.Motion
import com.radium.inkwell.ui.components.animationsEnabled
import com.radium.inkwell.ui.components.bottomBarEnter
import com.radium.inkwell.ui.components.bottomBarExit
import com.radium.inkwell.ui.components.scrimEnter
import com.radium.inkwell.ui.components.scrimExit
import com.radium.inkwell.ui.components.sheetBottomInset
import com.radium.inkwell.reader.api.FlipAnimation
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.theme.AppShapes
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.reader.api.FlipDirection
import com.radium.inkwell.reader.api.PageInfoItem
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.flip.FlipController
import com.radium.inkwell.reader.flip.PageFlipContainer
import com.radium.inkwell.reader.flip.ScrollPageReader
import com.radium.inkwell.reader.flip.ScrollPageState
import com.radium.inkwell.reader.flip.scrollContentBottom
import com.radium.inkwell.reader.flip.scrollContentTop
import com.radium.inkwell.reader.measure.ComposeTextMeasureFacade
import com.radium.inkwell.data.repo.ReaderFontStore
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.paginate.RaisedHeaderSpan
import com.radium.inkwell.reader.paginate.RaisedReaderHeader
import com.radium.inkwell.reader.paginate.SpreadSide
import com.radium.inkwell.ui.components.AppWindowLayout
import com.radium.inkwell.ui.components.WindowTier
import com.radium.inkwell.ui.components.rememberAppWindowLayout
import com.radium.inkwell.util.KeyEventBus
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.graphics.luminance

/** 页脚操作提示的基础停留时长。 */
private const val READER_ACTION_HINT_MS = 8_000L

/** 纸面上一次性提示的停留时长 */
private const val READER_TOAST_MS = 1_800L

/**
 * 毛玻璃收起后，翻页区再录这么久才停：菜单 / 工具条的退场动画还在播，停早了栏会在半路变成全透明。
 * 退场走 fast* 档的 spring，几百毫秒内就落定，这里留足余量。
 */
private const val PAGE_GLASS_LINGER_MS = 600L

private data class ScrollSelectionTarget(val page: PageSpec, val offsetY: Float)
private data class SelectionTranslation(val selection: TextSelection, val page: RenderablePage?, val text: String)

internal enum class ReaderFooterHint { SOURCE, REFRESH, SEARCH, JUMP, BOOK_END }

/** 同一时间只给一条提示占用页脚。朗读时仅允许末页提示，抬到迷你播放器上方。 */
internal fun readerFooterHint(
    available: Boolean,
    speechActive: Boolean,
    autoChanged: Boolean,
    refresh: Boolean,
    searchResult: Boolean,
    jumpBack: Boolean,
    atBookEnd: Boolean,
): ReaderFooterHint? = when {
    !available -> null
    !speechActive && autoChanged -> ReaderFooterHint.SOURCE
    !speechActive && refresh -> ReaderFooterHint.REFRESH
    !speechActive && searchResult -> ReaderFooterHint.SEARCH
    !speechActive && jumpBack -> ReaderFooterHint.JUMP
    atBookEnd && !autoChanged -> ReaderFooterHint.BOOK_END
    else -> null
}

@Composable
internal fun ReaderScreen(
    bookId: String,
    orientation: ReaderOrientationSetting,
    onExit: () -> Unit,
    onOpenTranslationModels: () -> Unit,
    viewModel: ReaderViewModel,
) {
    val session by viewModel.session.collectAsStateWithLifecycle()
    // 退出阅读时还原应用的系统栏，不能从纸色主题反推应用明暗。
    val app = MiuixTheme.colorScheme
    val lightApp = app.surface.luminance() > 0.5f
    val bookmarkAccent = paperAccent(Color(session.settings.theme.background), app.primary)
    ReaderOverlayHost(session.settings) {
        ReaderScreenContent(bookId, orientation, onExit, onOpenTranslationModels, viewModel, session, lightApp, bookmarkAccent)
    }
}

/** 阅读页独立的同窗口弹层宿主。轻量显示只影响当前阅读会话，所有子弹层继承同一有效风格。 */
@Composable
internal fun ReaderOverlayHost(settings: ReaderSettings, content: @Composable () -> Unit) {
    val style = LocalPopupStyle.current.forReader(settings.lightweightEffects)
    val paper = Color(settings.theme.background)
    CompositionLocalProvider(LocalPopupStyle provides style) {
        val backdrop = rememberGlassBackdrop(paper)
        CompositionLocalProvider(
            LocalOverlayBackdrop provides backdrop,
            LocalOverlayPageColor provides paper,
            LocalOverlayBackdropRegistry provides null,
        ) {
            // Miuix 的内置标题由 Scaffold 的弹层宿主绘制，宿主和声明面板的正文必须处于同一纸色主题。
            ReaderThemeScope(settings.theme) {
                Scaffold(Modifier.fillMaxSize(), containerColor = Color.Transparent) {
                    content()
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReaderScreenContent(
    bookId: String,
    orientation: ReaderOrientationSetting,
    onExit: () -> Unit,
    onOpenTranslationModels: () -> Unit,
    viewModel: ReaderViewModel,
    session: ReaderSessionUi,
    lightApp: Boolean,
    bookmarkAccent: Color,
) {
    val pageUi by viewModel.page.collectAsStateWithLifecycle()
    val overlayState = viewModel.overlay.collectAsStateWithLifecycle()
    val overlay by overlayState
    val refreshChapter by viewModel.globalRuleRefreshChapter.collectAsStateWithLifecycle()
    val speech = viewModel.speech
    val playback = speech.state.collectAsStateWithLifecycle()
    val speechState by playback
    val speechPosition by speech.position.collectAsStateWithLifecycle()
    val readerContext = LocalContext.current
    var showSpeechSheet by rememberSaveable { mutableStateOf(false) }
    var showTextSearch by rememberSaveable { mutableStateOf(false) }
    var selection by remember { mutableStateOf<TextSelection?>(null) }
    var selectionTranslation by remember { mutableStateOf<SelectionTranslation?>(null) }
    val translationSelection = selectionTranslation?.takeIf {
        it.selection == selection && it.page?.spec == pageUi.page?.spec && it.page?.measured == pageUi.page?.measured
    }?.text
    var translationExpanded by remember(selectionTranslation) { mutableStateOf(false) }
    var showSelectionTranslationSettings by remember { mutableStateOf(false) }
    var showTranslationSettings by rememberSaveable { mutableStateOf(false) }
    var translationLayout by rememberSaveable(bookId) { mutableStateOf(ReaderTranslationLayout.ORIGINAL) }
    val bilingual = translationLayout != ReaderTranslationLayout.ORIGINAL
    val translationModal = showTranslationSettings || (showSelectionTranslationSettings && translationSelection != null)
    val splitSentences = translationLayout == ReaderTranslationLayout.INTERLEAVED
    val bilingualParts = remember(translationLayout, pageUi.page?.spec, pageUi.page?.measured) {
        if (bilingual) pageUi.page.bilingualParts(splitSentences) else emptyList()
    }
    val visibleTranslations = remember(bilingualParts, translationLayout) {
        bilingualParts.translationBlocks(translationLayout)
    }
    val visibleTexts = remember(visibleTranslations, translationSelection) {
        translationSelection?.let(::listOf) ?: visibleTranslations.map { it.text }
    }
    val nextTexts = remember(translationLayout, pageUi.nextPage?.spec, pageUi.nextPage?.measured) {
        if (bilingual) pageUi.nextPage.bilingualParts(splitSentences).translationBlocks(translationLayout).map { it.text } else emptyList()
    }
    val readerTranslation = rememberReaderTranslation(bilingual || translationModal || translationSelection != null, visibleTexts, nextTexts)
    var menuSheetOpen by remember { mutableStateOf(false) }
    val latestTranslationModal by rememberUpdatedState(translationModal)
    LaunchedEffect(viewModel) {
        snapshotFlow { menuSheetOpen || showTextSearch || latestTranslationModal }
            .collect(viewModel::setReaderSheetOpen)
    }
    val showOverlayBars = overlay.menuVisible || showSpeechSheet || showTextSearch || translationModal
    val showRaisedHeader = !WindowInsets.areStatusBarsVisible
    val motion = AppTheme.motionScheme
    val menuProgress = animateFloatAsState(
        targetValue = if (overlay.menuVisible) 1f else 0f,
        animationSpec = if (overlay.menuVisible) motion.defaultEffectsSpec() else motion.fastEffectsSpec(),
        label = "readerMenuChapterTitle",
    )
    val scrollTransitionLoading = pageUi.loading && pageUi.scrollTransitionLoading &&
        session.settings.flipAnimation == FlipAnimation.SCROLL
    var miniPlayerHeight by remember { mutableStateOf(0.dp) }
    val speechInset = if (speechState.active && miniPlayerHeight > 0.dp) miniPlayerHeight + Dimens.gapS else 0.dp
    LaunchedEffect(speechState.active) {
        if (!speechState.active) showSpeechSheet = false
    }
    val speechChapter = speechState.chapter?.index
    val speechParagraph = speechState.paragraph
    LaunchedEffect(speechPosition, speechState.status) {
        speechPosition?.takeIf { speechState.status != SpeechStatus.LOADING }?.let {
            viewModel.followSpeech(it.chapterIndex, it.charOffset)
        }
    }
    val leftSpec = pageUi.page?.spec
    val rightSpec = pageUi.rightPage?.spec
    val speechSelection = speechParagraph?.takeIf {
        speechState.status != SpeechStatus.LOADING &&
            (speechChapter == pageUi.chapterIndex || (rightSpec != null && speechChapter == rightSpec.chapterIndex))
    }?.let { paragraph ->
        val start = speechState.chunkStart.coerceIn(0, paragraph.text.length)
        val end = speechState.chunkEnd.coerceIn(start, paragraph.text.length)
        val sel = if (end > start) TextSelection(paragraph.elementIndex, start, end, paragraph.text.substring(start, end))
        else TextSelection(paragraph.elementIndex, 0, paragraph.text.length, paragraph.text)
        (speechChapter ?: pageUi.chapterIndex) to sel
    }
    val textMatch by viewModel.textMatch.collectAsStateWithLifecycle()
    val searchDestination by viewModel.textSearchDestination.collectAsStateWithLifecycle()
    val onSearchResultPage = searchDestination?.isOnPage(leftSpec) == true ||
        searchDestination?.isOnPage(rightSpec) == true
    val scrollState = remember(bookId, session.settings.flipAnimation, bilingual) { ScrollPageState() }
    val bookmarks = rememberReaderBookmarks(viewModel, pageUi, overlay, scrollState)
    val bookmarkLanding by viewModel.bookmarkLanding.collectAsStateWithLifecycle()
    val landing = bookmarkHighlight(
        viewModel, leftSpec, scrollState,
        bookmarkAccent,
        rightPage = rightSpec,
    )
    val resolvedHighlight = when {
        landing != null -> {
            val side = when (bookmarkLanding?.page) {
                rightSpec -> if (rightSpec != null) SpreadSide.RIGHT else null
                leftSpec -> if (rightSpec != null) SpreadSide.LEFT else null
                else -> null
            }
            landing to side
        }
        textMatch != null -> textMatch?.let { match ->
            resolveSpreadHighlight(leftSpec, rightSpec, match.position.chapterIndex, match.selection)
        }
        speechSelection != null -> resolveSpreadHighlight(
            leftSpec, rightSpec, speechSelection.first, speechSelection.second,
        )
        else -> null
    }
    val readingHighlight = resolvedHighlight?.first
    val readingHighlightSide = resolvedHighlight?.second
    val dialogue = if (session.settings.dialogueHighlight) {
        val theme = session.settings.theme
        val custom = session.settings.dialogueHighlightColor
        val style = session.settings.dialogueHighlightStyle
        remember(theme, custom, style) { DialogueHighlight(style, dialogueInk(theme, custom)) }
    } else null
    val scope = rememberCoroutineScope()
    val jumpBackHint by viewModel.jumpBackHint.collectAsStateWithLifecycle()
    var requestedFootnote by remember(pageUi.chapterIndex, pageUi.pageInChapter) {
        mutableStateOf<PageAnnotationHit.Footnote?>(null)
    }
    var activeFootnote by remember(pageUi.chapterIndex, pageUi.pageInChapter) {
        mutableStateOf<ActiveFootnote?>(null)
    }
    val openExternalLink = com.radium.inkwell.ui.components.rememberExternalLinkOpener(
        onNoBrowser = { viewModel.showMessage(com.radium.inkwell.ui.components.NO_BROWSER_MESSAGE) },
    )
    LaunchedEffect(requestedFootnote) {
        val hit = requestedFootnote ?: return@LaunchedEffect
        activeFootnote = hit.openFootnote(
            resolve = viewModel::resolveFootnote,
            onJump = { viewModel.jumpToInternalLink(it, pageUi.chapterTitle) },
            onFailure = { viewModel.showMessage("无法读取该条注释内容") },
        )
        requestedFootnote = null
    }
    val onAnnotationTap: (PageAnnotationHit) -> Boolean = { hit ->
        when (hit) {
            is PageAnnotationHit.Footnote -> {
                requestedFootnote = hit
                true
            }
            is PageAnnotationHit.Link -> {
                requestedFootnote = null
                activeFootnote = null
                when (val target = hit.link.target) {
                    is LinkTarget.Internal -> viewModel.jumpToInternalLink(target, pageUi.chapterTitle)
                    is LinkTarget.External -> openExternalLink.open(target.url)
                }
                true
            }
        }
    }

    val density = LocalDensity.current
    val fontFamilyResolver = LocalFontFamilyResolver.current
    val keyBus = koinInject<KeyEventBus>()
    val flipController = remember { FlipController() }
    val requestReaderFlip = rememberUpdatedState<(FlipDirection) -> Unit> {
        if (bilingual) viewModel.flip(it) else flipController.requestFlip(it)
    }

    // 阅读纸张跟 App 的日夜走：算出此刻生效的是日间还是夜间，喂给 ViewModel 切日/夜槽。
    val appPrefs = koinInject<com.radium.inkwell.data.prefs.AppPrefs>()
    // 读预热好的那份：冷流配 initialValue 的话，进书第一帧按默认日夜算，夜间用户会先切一次日间纸
    val themeConfig = appPrefs.themeState.collectAsStateWithLifecycle().value
        ?: com.radium.inkwell.ui.theme.ThemeConfig()
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val effectiveDark = when (themeConfig.mode) {
        com.radium.inkwell.ui.theme.ThemeMode.LIGHT -> false
        com.radium.inkwell.ui.theme.ThemeMode.DARK -> true
        com.radium.inkwell.ui.theme.ThemeMode.SYSTEM -> systemDark
    }
    LaunchedEffect(effectiveDark) { viewModel.setDarkActive(effectiveDark) }

    /**
     * 挖孔尺寸。**首帧就得是对的** —— 这是"进书抖一下"的根。
     *
     * Compose 的 `WindowInsets.displayCutout` 在一棵新子树里首帧还没派发（值是 0），
     * 第二帧才到位。从前正文的视口是「Box 扣掉 windowInsetsPadding 之后的实测尺寸」，
     * 于是：
     *   帧 1 —— inset 还是 0 → 视口 = 全屏 → 按全屏排了一遍 → 正文铺出来
     *   帧 2 —— inset 到位 → Box 变小 → 视口变 → 重排 → 文字整体挪一下
     * 那一下就是抖动。（也是"返回再进来退回上一页"的同一个根因：这次重排会把
     * 已保存的字符偏移吸附掉。）
     *
     * 但挖孔在哪，**窗口本来就知道** —— 我们是从书架页导航进来的，insets 老早派发过；
     * 晚一帧的只是 Compose 在这棵新子树里的那次分发。所以首帧直接问 window 要
     * （同步），之后以 Compose 的响应式值为准 —— 旋转、折叠、
     * 分屏时它会自己更新，不必去猜什么时候该让缓存失效。
     *
     * 两者一致时（绝大多数情况）视口从头到尾没变过，压根不会有第二次排版。
     */
    val view = LocalView.current
    val windowSize = LocalWindowInfo.current.containerSize
    val rootInsets = remember(view, windowSize) { ViewCompat.getRootWindowInsets(view) }
    val seed = rootInsets?.getInsets(WindowInsetsCompat.Type.displayCutout())

    val live = WindowInsets.displayCutout
    val layoutDirection = LocalLayoutDirection.current
    // 逐个字段读，让 inset 变化能触发重组；全 0 就说明这一帧还没派发，用同步种子顶上。
    // （真没有挖孔的设备上，种子本身也是 0，取谁都一样。）
    val l = live.getLeft(density, layoutDirection)
    val t = live.getTop(density)
    val r = live.getRight(density, layoutDirection)
    val b = live.getBottom(density)
    val cutout = if (l == 0 && t == 0 && r == 0 && b == 0 && seed != null) {
        IntInsets(seed.left, seed.top, seed.right, seed.bottom)
    } else {
        IntInsets(l, t, r, b)
    }
    // 菜单临时显示系统栏时，正文仍按用户设置排版。这里读可见时的高度，避免来回重排。
    val statusBarTop = WindowInsets.statusBarsIgnoringVisibility.getTop(density).takeIf { it > 0 }
        ?: rootInsets?.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.statusBars())?.top ?: 0
    val statusArea = remember(view, windowSize, cutout, statusBarTop) {
        val displayCutout = ViewCompat.getRootWindowInsets(view)?.displayCutout
        ReaderStatusArea(
            statusBarTop,
            displayCutout?.boundingRects.orEmpty().map { IntRect(it.left, it.top, it.right, it.bottom) },
            displayCutout?.waterfallInsets?.top ?: 0,
        )
    }

    // 视口 = **整个窗口**（边到边）。挖孔不再从视口里扣掉，而是折进正文边距（见下）——
    // 这样正文页与卷页都铺满全屏，顶部不再留一条状态栏/挖孔高度的空带（卷页时会露出来）。
    val viewport = IntSize(windowSize.width, windowSize.height)
    val windowLayout = rememberAppWindowLayout()

    // 页眉页脚小字的行高：分页给那两条带的预留按它兜底（见 pageInfoTextStyle）
    val infoLineHeight = pageInfoTextStyle().lineHeight
    val spec = remember(
        viewport, session.settings, density, cutout, infoLineHeight, speechInset, statusArea, layoutDirection,
        windowLayout, bilingual,
    ) {
        if (viewport.width <= 0 || viewport.height <= 0) null
        else buildLayoutSpec(
            viewport, session.settings, density, cutout, infoLineHeight, with(density) { speechInset.toPx() },
            statusArea, layoutDirection, windowLayout = windowLayout, bilingual = bilingual,
        )
    }
    // 快速调字号时让旧页面按旧尺寸显示，等重排完成再一起换正文和排版参数。
    val layout = pageUi.layout ?: spec

    // 导入的字体与预设走同一个注册表；应用级单例，FontFamily 缓存跨章、跨书都有效
    val fontRegistry = koinInject<ReaderFontStore>().registry
    // 改页眉、页脚、上下留白和段距只需重新装页。文件字体在重新排版时仍要校验是否已更换。
    val measurement = remember(fontFamilyResolver, density, fontRegistry, spec?.fontId,
        spec?.takeIf { ReaderSettings.isFileFont(it.fontId) }) {
        ComposeTextMeasureFacade(fontFamilyResolver, density, fontRegistry)
    }
    LaunchedEffect(spec, measurement) {
        val settled = spec ?: return@LaunchedEffect
        viewModel.onLayoutReady(measurement, settled)
    }

    LaunchedEffect(Unit) {
        keyBus.flipEvents.collect {
            UsageLog.event("reader.input.volume", "direction" to it.name)
            requestReaderFlip.value(it)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            keyBus.volumeFlipEnabled = false
            keyBus.keyboardFlipEnabled = false
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) viewModel.onReaderStarted()
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.flushProgress()
                viewModel.onReaderStopped()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.flushProgress(disposed = true)
            viewModel.onReaderStopped(disposed = true)
        }
    }

    var anchor by remember { mutableStateOf<TextSelection?>(null) }
    var selectionSide by remember { mutableStateOf<SpreadSide?>(null) }
    var scrollSelectionTarget by remember { mutableStateOf<ScrollSelectionTarget?>(null) }
    fun updateSelection(updated: TextSelection?) {
        if (updated != selection) {
            selectionTranslation = null
            showSelectionTranslationSettings = false
        }
        selection = updated
    }
    fun clearSelection() {
        updateSelection(null)
        anchor = null
        selectionSide = null
        scrollSelectionTarget = null
    }
    LaunchedEffect(
        pageUi.page?.spec, pageUi.rightPage?.spec, spec, session.settings.flipAnimation, session.settings.simplifyChinese,
        session.textSelectionEnabled, overlay.menuVisible,
    ) {
        clearSelection()
    }
    val scrollTarget = scrollSelectionTarget
    val scrollPageSpec = scrollTarget?.page
    val currentPage = pageUi.page
    val currentRightPage = pageUi.rightPage
    val previousPage = pageUi.prevPage
    val nextPage = pageUi.nextPage
    val selectionPage = if (scrollPageSpec == null) {
        if (selectionSide == SpreadSide.RIGHT) currentRightPage else currentPage
    } else when (scrollPageSpec) {
        currentPage?.spec -> currentPage
        previousPage?.spec -> previousPage
        nextPage?.spec -> nextPage
        pageUi.afterNextPage?.spec -> pageUi.afterNextPage
        else -> null
    }
    val selectionLayout = if (scrollPageSpec == null && layout?.spread != null && selectionSide != null) {
        layout.columnLayout(selectionSide!!)
    } else {
        layout
    }
    LaunchedEffect(scrollPageSpec, selectionPage?.spec) {
        if (scrollPageSpec != null && selectionPage == null) clearSelection()
    }
    val selectionHandles = remember(selectionPage, selectionLayout, selection, scrollTarget?.offsetY) {
        val selected = selection
        val activeLayout = selectionLayout
        if (selectionPage == null || activeLayout == null || selected == null) emptyMap()
        else SelectionEnd.entries.mapNotNull { edge ->
            val position = selectionPage.selectionHandlePosition(selected, edge, activeLayout) ?: return@mapNotNull null
            if (scrollTarget == null) return@mapNotNull edge to position
            val shifted = position.anchor + Offset(0f, scrollTarget.offsetY)
            val lineCenterY = position.lineCenterY + scrollTarget.offsetY
            val lineTop = lineCenterY - (shifted.y - lineCenterY)
            val contentBottom = scrollContentBottom(activeLayout)
            if (shifted.y <= scrollContentTop(activeLayout) || lineTop >= contentBottom) return@mapNotNull null
            edge to position.copy(anchor = Offset(shifted.x, minOf(shifted.y, contentBottom)), lineCenterY = lineCenterY)
        }.toMap()
    }
    val selectionHandlesLatest = rememberUpdatedState(selectionHandles)
    /** 长按看大图：正在看的那张图（resourceId）；null = 没在看 */
    var viewingImage by remember { mutableStateOf<String?>(null) }
    /** 正在双指调字号 / 右边缘调亮度时的读数（见 QuickAdjustOverlay）；null = 没在调 */
    var quickAdjust by remember { mutableStateOf<QuickAdjust?>(null) }
    val haptic = LocalHapticFeedback.current
    val clipboard = LocalClipboard.current
    var addShelfPrompt by remember { mutableStateOf(false) }
    var settlingShelf by remember { mutableStateOf(false) }

    // 音量键翻页（与点击共用动画路径）。只在**真能翻**的时候吃掉音量键，其余时候放行给系统调音量：
    // - 滚动模式下没有"页"，音量键翻页无从谈起 —— 按下去只会把游标推到别处、把人转晕。
    //   这个条件必须真的写进来：漏了的话滚动模式下 MainActivity 照样把音量键吃掉，事件发到
    //   没人订阅的 flipController 上凭空消失 —— 既翻不了页，系统音量也调不了。
    // - 报错页、加载/进书 splash、自动换源进度页上根本没有翻页容器，同理会被凭空吃掉。
    // - 选字中不翻：选区和工具条还亮着，底下那页翻走了，复制/净化拿到的是上一页的字。
    // - 菜单、目录/设置面板、换源面板、加入书架确认开着时，与翻页手势同一套开关。
    val keyboardFlip = !speechState.active &&
        session.settings.flipAnimation != FlipAnimation.SCROLL &&
        !overlay.menuVisible &&
        !overlay.readerSheetOpen &&
        !menuSheetOpen &&
        !showTextSearch &&
        !showSpeechSheet &&
        activeFootnote == null &&
        !translationModal &&
        overlay.sourceCandidates == null &&
        !overlay.autoChanging &&
        pageUi.failure == null &&
        !pageUi.loading &&
        spec != null &&
        selection == null &&
        viewingImage == null &&
        !addShelfPrompt
    val volumeFlip = session.settings.volumeKeyFlip && keyboardFlip
    LaunchedEffect(volumeFlip) { keyBus.volumeFlipEnabled = volumeFlip }
    LaunchedEffect(keyboardFlip) { keyBus.keyboardFlipEnabled = keyboardFlip }

    // 预览直读还没上架：退出先问要不要加入，而不是默默留在书架上。
    val requestExit: () -> Unit = {
        viewModel.stopAutoChangeSource()
        if (session.inShelf) onExit() else addShelfPrompt = true
    }

    // 系统返回：先收起暂态浮层（选字/面板/菜单），都关着才真正退出阅读页。
    // 否则菜单开着按返回会直接跳出阅读，用户以为只是想关掉菜单。
    // 试读未上架时再拦一层，弹出加入书架的确认。
    BackHandler(
        enabled = !overlay.readerSheetOpen && !showTextSearch && !translationModal && (
            activeFootnote != null || overlay.menuVisible || selection != null || overlay.sourceCandidates != null ||
                ((!session.inShelf || pageUi.failure != null) && !addShelfPrompt)
            ),
    ) {
        when {
            activeFootnote != null -> activeFootnote = null
            translationExpanded -> translationExpanded = false
            translationSelection != null -> selectionTranslation = null
            selection != null -> clearSelection()
            overlay.sourceCandidates != null -> viewModel.dismissSourcePanel()
            overlay.menuVisible -> viewModel.toggleMenu()
            else -> requestExit()
        }
    }

    val activity = LocalActivity.current
    val navigationLog = viewModel.navigationLog
    LaunchedEffect(activity, view, navigationLog) {
        val window = activity?.window ?: return@LaunchedEffect
        if (!view.isHardwareAccelerated) return@LaunchedEffect
        val refresh = view.display?.refreshRate?.takeIf { it > 0f } ?: 60f
        val budget = (1_000_000_000L / refresh).toLong()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val listener = android.view.Window.OnFrameMetricsAvailableListener { _, metrics, dropped ->
            navigationLog.frame(metrics, dropped, budget)
        }
        var attached = false
        try {
            navigationLog.monitoring.collect { enabled ->
                if (enabled && !attached) window.addOnFrameMetricsAvailableListener(listener, handler)
                if (!enabled && attached) window.removeOnFrameMetricsAvailableListener(listener)
                attached = enabled
            }
        } finally {
            if (attached) window.removeOnFrameMetricsAvailableListener(listener)
        }
    }
    if (pageUi.failure == null && !pageUi.loading && layout != null) {
        pageUi.page?.spec?.let { spec ->
            SideEffect { navigationLog.composed(view, spec) }
        }
    }
    LaunchedEffect(overlay.menuVisible) {
        if (!overlay.menuVisible) navigationLog.endSeek()
    }
    BrightnessEffect((activity as? ReaderBrightnessHost)?.readerBrightness, session.settings.brightnessOverride)
    KeepScreenOnEffect(activity, session.settings.keepScreenOn)
    ReaderSystemBarsEffect(
        activity,
        showNavigationBar = showOverlayBars,
        showStatusBar = session.settings.showStatusBar || (showOverlayBars && !session.settings.usesRaisedHeader),
        lightPaper = !session.settings.theme.isDark,
        lightApp = lightApp,
    )

    val paper = LocalOverlayPageColor.current
    val pageBackdrop = LocalOverlayBackdrop.current
    // 滚动时能选到同屏的相邻章。提示跟随所选章节，点击时由 ViewModel 校验原书源与章节。
    val refreshTargetInView = when (refreshChapter) {
        null -> false
        pageUi.chapterIndex -> true
        pageUi.prevPage?.spec?.chapterIndex, pageUi.nextPage?.spec?.chapterIndex,
        pageUi.afterNextPage?.spec?.chapterIndex -> session.settings.flipAnimation == FlipAnimation.SCROLL
        else -> false
    }
    var toastVisible by remember { mutableStateOf(false) }
    val modalVisible = showOverlayBars || menuSheetOpen || overlay.readerSheetOpen || overlay.sourceCandidates != null ||
        addShelfPrompt || openExternalLink.confirmationVisible
    val paperAccessible = !modalVisible && selection == null && activeFootnote == null && viewingImage == null
    val footerHint = readerFooterHint(
        available = paperAccessible && bookmarks.notice == null && !overlay.changingSource && !overlay.autoChanging,
        speechActive = speechState.active,
        autoChanged = overlay.autoChangedTo != null,
        refresh = refreshTargetInView && !pageUi.loading && pageUi.page != null && pageUi.failure == null && !overlay.refreshingChapter,
        searchResult = onSearchResultPage && !pageUi.loading,
        jumpBack = jumpBackHint != null && !onSearchResultPage,
        atBookEnd = pageUi.atBookEnd,
    )
    // 录制仅覆盖纸面与正文。亮起时同步开启，退场结束再关，避免首尾帧变透明。
    val recordPage = if (pageBackdrop == null) false else {
        val visible = modalVisible || speechState.active || selection != null || activeFootnote != null ||
            footerHint != null || bookmarks.notice != null || quickAdjust != null || toastVisible
        var lingering by remember { mutableStateOf(false) }
        LaunchedEffect(visible) {
            if (visible) {
                lingering = true
            } else if (lingering) {
                delay(PAGE_GLASS_LINGER_MS)
                lingering = false
            }
        }
        visible || lingering
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(paper)
            // 不在这里扣挖孔 —— 页要铺满全屏（卷页才不会在顶上露出空带）。避开摄像头改由
            // 正文边距承担（buildLayoutSpec 把 cutout 折进 margin）。阅读菜单顶栏单独让开顶部安全区。
    ) {
        /*
         * 进书 splash：正文还没就位时，在纸面上居中显示这本书的封面。
         *
         * 时机是这套东西的全部难点，三条约束缺一不可：
         *   1) 热开书不能变慢 —— 所以先等 READER_SPLASH_DELAY_MS，这段时间内就绪就**永不出场**。
         *      绝大多数进书走的是这条，用户根本见不到它，一毫秒都没多花。
         *   2) 出场了就不能一闪而过 —— 露面即保底停留 READER_SPLASH_MIN_MS，否则正文在第 210ms
         *      就绪时封面只闪 10ms，比不显示更难看。
         *   3) **只属于「这本书正在打开」这一刻** —— 章节切换/换源时 loading 同样会为 true，
         *      那时候再蹦出封面就是打断阅读。firstContentShown 一旦为 true 永不复位，闸住这种情况。
         *
         * 整段生命周期用一个协程串起来，而不是几个 effect 互相触发 —— 后者在「内容早于保底时间
         * 就绪」时会互相打架，要么提前隐藏要么再也不隐藏。
         */
        var firstContentShown by remember { mutableStateOf(false) }
        var splashVisible by remember { mutableStateOf(false) }
        val pageSettled = rememberUpdatedState(LocalPageSettled.current)
        LaunchedEffect(pageUi.loading, layout) {
            if (!pageUi.loading && layout != null) firstContentShown = true
        }
        LaunchedEffect(Unit) {
            delay(Motion.READER_SPLASH_DELAY_MS)
            // 共享封面尚在展开时不要在它下面再显示一张加载封面。
            snapshotFlow { pageSettled.value || firstContentShown }.first { it }
            if (firstContentShown) return@LaunchedEffect // 热开书：这段窗口内已就绪，不出场
            splashVisible = true
            delay(Motion.READER_SPLASH_MIN_MS)           // 露了面就待满，杜绝一闪
            snapshotFlow { firstContentShown }.first { it }
            splashVisible = false
        }

        // 不开菜单直接调：双指缩放调字号、右边缘竖滑调亮度（见 QuickAdjust.kt）。只在正文就位、
        // 没有任何浮层（菜单、面板、换源、选字）时挂 —— 浮层开着时这些手势要么被盖住、要么会和面板里的滑块抢
        val context = LocalContext.current
        val quickHandler = rememberUpdatedState(
            QuickAdjustHandler(
                fontSize = { session.settings.fontSizeSp },
                brightness = {
                    session.settings.brightnessOverride ?: systemBrightnessLevel(context) ?: HALF_BRIGHTNESS
                },
                onFontSize = { sp ->
                    // 每过一档轻震一下：手指在张，眼睛在看正文，靠手感数档
                    haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                    viewModel.previewSettings(session.settings.copy(fontSizeSp = sp))
                },
                onBrightness = { level -> viewModel.previewSettings(session.settings.copy(brightnessOverride = level)) },
                onFinish = { viewModel.commitSettings() },
                onHud = { quickAdjust = it },
            ),
        )
        val quickAdjustEnabled = paperAccessible &&
            !overlay.autoChanging &&
            pageUi.failure == null &&
            !pageUi.loading &&
            layout != null

        // 点在图上：没取到的那条提示是「点按重试」，点了就重取、不翻页；点在真图上照旧翻页 / 开菜单
        val onImageTap: (PageItem.ImageBox) -> Boolean = { box ->
            if (box.failed) {
                viewModel.retryImage(box)
                true
            } else {
                false
            }
        }

        // 翻页区（含页眉页脚）录进 pageBackdrop：阅读菜单与选字工具条对它取样做毛玻璃（readerGlass），只在 recordPage 时录。
        // 页面全是 Compose 自己画的（PageCanvas、仿真页的位图也画在 Compose 画布上），图层录得下来；
        // 菜单和各种浮层都在这一层**外面**，不会自己糊自己。录下来的那份不带纸色（纸色是外层 Box 画的），
        // 透明处先垫一层纸，否则模糊时边缘会渗进黑色。
        Box(
            Modifier
                .fillMaxSize()
                .recordGlassBackdrop(pageBackdrop.takeIf { recordPage })
                // 挂在翻页容器、长按选字的父节点上：它在 Initial 阶段先看到事件，认出是自己的手势才接走
                .quickAdjustGestures(
                    enabled = quickAdjustEnabled,
                    pinch = session.settings.pinchFontSize,
                    // 滚动模式下上下滑就是翻页，边缘竖滑不接
                    edge = session.settings.edgeBrightness && session.settings.flipAnimation != FlipAnimation.SCROLL,
                    handler = quickHandler,
                ),
        ) {
            when {
                pageUi.failure != null && session.isNetBook -> ChapterRecoveryScreen(
                    title = session.bookTitle,
                    failure = checkNotNull(pageUi.failure),
                    overlay = overlay,
                    onStop = viewModel::stopAutoChangeSource,
                    onRetry = viewModel::recoverChapter,
                    onChoose = { viewModel.searchOtherSources() },
                    onExit = requestExit,
                )
                pageUi.failure != null -> ErrorState(
                    modifier = Modifier.align(Alignment.Center).verticalScroll(rememberScrollState()),
                    title = "章节加载失败",
                    message = checkNotNull(pageUi.failure).reason,
                    onRetry = viewModel::retry,
                    tertiaryLabel = "退出阅读",
                    onTertiary = requestExit,
                )
                // 头 READER_SPLASH_DELAY_MS 内纸面保持干净（连转圈都不出），让展开动画那段不被打扰；
                // 之后仍没就位才亮出封面 + 转圈。
                (pageUi.loading && !scrollTransitionLoading) || layout == null -> {
                    // 首屏之后的再加载（跳章、失败重试、换源重载）：splash 的一次性协程早已收场、
                    // splashVisible 恒为 false，这里必须回到无条件转圈 —— 否则慢源下是长达
                    // CONTENT_TIMEOUT_MS 的纯白纸，用户只会当它卡死。splash 只属于「这本书正在打开」。
                    if (firstContentShown) {
                        DelayedChapterSpinner(Color(session.settings.theme.textColor), Modifier.align(Alignment.Center))
                    } else AnimatedVisibility(
                        visible = splashVisible,
                        modifier = Modifier.align(Alignment.Center),
                        enter = scrimEnter(),
                        exit = scrimExit(),
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            // 自然尺寸居中，**不铺满** —— 书封是 3:4 缩略图，撑到全屏必糊
                            // （0.1.6-beta.3~6 那条失败路线就栽在这）。
                            BookCover(
                                title = session.bookTitle,
                                coverModel = session.coverPath,
                                modifier = Modifier.size(
                                    Dimens.readerSplashCoverWidth,
                                    Dimens.readerSplashCoverHeight,
                                ),
                                placeholderChars = 14,
                            )
                            Spacer(Modifier.height(Dimens.gapXL))
                            // 封面只交代"在开哪本书"，还得有个东西说明"仍在工作中"，
                            // 否则慢网络下一张静止的封面像卡死了
                            AppLoadingIndicator(color = Color(session.settings.theme.textColor))
                        }
                    }
                }
                bilingual && pageUi.page != null && readerTranslation != null -> {
                    val acceptsBodyGestures = !pageUi.loading && !menuSheetOpen && !showTextSearch && !translationModal &&
                        !overlay.readerSheetOpen && overlay.sourceCandidates == null
                    ReaderBilingualPage(
                        page = checkNotNull(pageUi.page),
                        parts = bilingualParts,
                        translations = visibleTranslations,
                        layout = translationLayout,
                        spec = layout,
                        settings = session.settings,
                        fonts = fontRegistry,
                        translation = readerTranslation,
                        gesturesEnabled = acceptsBodyGestures && !overlay.menuVisible,
                        hasPrev = pageUi.hasPrev,
                        hasNext = pageUi.hasNext,
                        onFlip = viewModel::flip,
                        onMenu = viewModel::toggleMenu,
                        onDismissMenu = if (acceptsBodyGestures && overlay.menuVisible &&
                            session.settings.flipAnimation == FlipAnimation.SCROLL
                        ) viewModel::dismissMenu else null,
                        onOpenTranslationSettings = { showTranslationSettings = true },
                        onImage = { viewModel.retryImage(it) },
                    )
                    PageInfoBar(pageUi, session, layout, showRaisedHeader, menuProgress)
                }
                // 滚动：与仿真同一套分页。越过页高就 flip，标题跟当前页走。
                session.settings.flipAnimation == FlipAnimation.SCROLL -> {
                    val layoutLatest = rememberUpdatedState(layout)
                    val selectionPageLatest = rememberUpdatedState(selectionPage)
                    Box(
                        Modifier.fillMaxSize().dragSelectionHandles(selectionHandlesLatest) { edge, position ->
                            val selected = selection ?: return@dragSelectionHandles
                            val target = scrollSelectionTarget ?: return@dragSelectionHandles
                            val page = selectionPageLatest.value ?: return@dragSelectionHandles
                            val activeLayout = layoutLatest.value
                            val y = position.y.coerceIn(scrollContentTop(activeLayout), scrollContentBottom(activeLayout))
                            updateSelection(page.moveSelectionEnd(selected, edge, position.x, y - target.offsetY, activeLayout))
                        },
                    ) {
                        ScrollPageReader(
                            scrollState = scrollState,
                            onTrace = viewModel::traceInteraction,
                            highlight = readingHighlight,
                            dialogue = dialogue,
                            showBookTextColor = session.settings.showBookTextColor,
                            selectedPage = scrollPageSpec,
                            textSelection = selection,
                            onTextSelection = if (!session.textSelectionEnabled || overlay.menuVisible) null else { page, offsetY, selected ->
                                if (selection == null) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    scrollSelectionTarget = ScrollSelectionTarget(page, offsetY)
                                }
                                updateSelection(selected)
                            },
                            onClearSelection = ::clearSelection,
                            current = pageUi.page,
                            prev = pageUi.prevPage,
                            next = pageUi.nextPage,
                            afterNext = pageUi.afterNextPage,
                            layout = layout,
                            theme = session.settings.theme,
                            hasPrev = pageUi.hasPrev,
                            hasNext = pageUi.hasNext,
                            gesturesEnabled = !menuSheetOpen && !showTextSearch && !translationModal &&
                                !overlay.readerSheetOpen &&
                                overlay.sourceCandidates == null,
                            waitingForPage = scrollTransitionLoading,
                            clickToFlip = session.settings.scrollClickToFlip && !overlay.menuVisible,
                            tapZones = session.settings.tapZones,
                            onFlip = { viewModel.flip(it) },
                            onCenterTap = { viewModel.toggleMenu() },
                            onScroll = {
                                if (overlay.menuVisible) viewModel.dismissMenu()
                                if (refreshChapter != null && refreshChapter != pageUi.chapterIndex) {
                                    viewModel.dismissGlobalRuleRefresh()
                                }
                            },
                            onImageTap = onImageTap.takeUnless { overlay.menuVisible },
                            onAnnotationTap = onAnnotationTap.takeUnless { overlay.menuVisible || activeFootnote != null },
                            onImageLongPress = if (!session.settings.showImages || overlay.menuVisible) null else { box ->
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                viewingImage = box.resourceId
                            },
                        )
                        PageInfoBar(pageUi, session, layout, showRaisedHeader, menuProgress)
                        SelectionHandles(selectionHandles, Color(session.settings.theme.textColor), Modifier.matchParentSize())
                    }
                }

                else -> {
                    val page = pageUi.page
                    val rightPage = pageUi.rightPage
                    val pageLatest = rememberUpdatedState(page)
                    val rightPageLatest = rememberUpdatedState(rightPage)
                    val layoutLatest = rememberUpdatedState(layout)
                    val selectionSideLatest = rememberUpdatedState(selectionSide)
                    fun targetForSide(activeLayout: LayoutSpec, side: SpreadSide?): Pair<RenderablePage?, LayoutSpec> =
                        if (activeLayout.spread != null && side != null) {
                            (if (side == SpreadSide.RIGHT) rightPageLatest.value else pageLatest.value) to
                                activeLayout.columnLayout(side)
                        } else {
                            pageLatest.value to activeLayout
                        }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .dragSelectionHandles(selectionHandlesLatest) { edge, position ->
                                val selected = selection ?: return@dragSelectionHandles
                                val (targetPage, targetLayout) = targetForSide(layoutLatest.value, selectionSideLatest.value)
                                val currentPage = targetPage ?: return@dragSelectionHandles
                                updateSelection(currentPage.moveSelectionEnd(
                                    selected, edge, position.x, position.y, targetLayout,
                                ))
                            }
                            // 长按选字。放在**父节点**上而不是覆盖一层同级的 Box：
                            // 同级的覆盖层会把所有手势从翻页容器手里抢走（Compose 命中测试
                            // 只把事件给最上面那个兄弟节点）。父节点则是在子节点之后收到事件，
                            // 子节点没消费的才轮到它 —— 静止长按恰好没人消费。
                            // 长按一张图是看大图（图上没有字，和选字不冲突）；选字关着时长按图照样能看
                            .pointerInput(session.textSelectionEnabled, session.settings.showImages) {
                                val selectText = session.textSelectionEnabled
                                val viewImages = session.settings.showImages
                                if (!selectText && !viewImages) return@pointerInput
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { pos ->
                                        anchor = null
                                        val activeLayout = layoutLatest.value
                                        val side = activeLayout.spread?.hitSide(pos.x)
                                        val (p, colLayout) = targetForSide(activeLayout, side)
                                        if (p == null) return@detectDragGesturesAfterLongPress
                                        if (viewImages) {
                                            val image = p.imageAt(pos.x, pos.y, colLayout)
                                            if (image != null && !image.failed) {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                viewingImage = image.resourceId
                                                return@detectDragGesturesAfterLongPress
                                            }
                                        }
                                        if (!selectText) return@detectDragGesturesAfterLongPress
                                        val sel = p.selectWordAt(pos.x, pos.y, colLayout)
                                        if (sel != null && !sel.isEmpty) {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            anchor = sel
                                            selectionSide = side
                                            updateSelection(sel)
                                        }
                                    },
                                    onDragEnd = { anchor = null },
                                    onDragCancel = { anchor = null },
                                    onDrag = { change, _ ->
                                        val a = anchor ?: return@detectDragGesturesAfterLongPress
                                        val (p, colLayout) = targetForSide(layoutLatest.value, selectionSideLatest.value)
                                        if (p == null) return@detectDragGesturesAfterLongPress
                                        change.consume()
                                        updateSelection(p.extendSelection(
                                            a, change.position.x, change.position.y, colLayout,
                                        ))
                                    },
                                )
                            }
                            // 选中状态下点空白处取消。翻页手势此时已关掉，不会有人抢这个 tap
                            .pointerInput(selection != null) {
                                if (selection == null) return@pointerInput
                                detectTapGestures { clearSelection() }
                            }
                    ) {
                        PageFlipContainer(
                            onTrace = viewModel::traceInteraction,
                            current = pageUi.page,
                            currentRight = pageUi.rightPage,
                            prev = pageUi.prevPage,
                            prevRight = pageUi.prevRightPage,
                            next = pageUi.nextPage,
                            nextRight = pageUi.nextRightPage,
                            layout = layout,
                            theme = session.settings.theme,
                            animation = session.settings.renderedFlipAnimation,
                            animationsEnabled = animationsEnabled(),
                            hapticOnFlip = session.settings.flipHaptic,
                            // 选中期间不翻页：手指还压在选区上，一动就翻页会让人抓狂
                            // 菜单、目录/设置 sheet、换源面板任一个开着都停手势。
                            // sheet 关掉后 pointerInput 因 key 变化重建，避免 ModalBottomSheet
                            // 把 down 留下、此后拖拽翻页全没反应。
                            gesturesEnabled = !overlay.menuVisible &&
                                !overlay.readerSheetOpen &&
                                !translationModal &&
                                overlay.sourceCandidates == null &&
                                selection == null,
                            canFlip = { dir ->
                                if (dir == FlipDirection.FORWARD) pageUi.hasNext else pageUi.hasPrev
                            },
                            onCommit = { viewModel.flip(it) },
                            onCenterTap = { viewModel.toggleMenu() },
                            controller = flipController,
                            tapZones = session.settings.tapZones,
                            selection = selection,
                            selectionSide = selectionSide,
                            // 朗读到的那一段只画不拦：传进 selection 会被当成在选字，菜单上滑动翻页没反应
                            highlight = readingHighlight,
                            highlightSide = readingHighlightSide,
                            dialogue = dialogue,
                            showBookTextColor = session.settings.showBookTextColor,
                            onImageTap = onImageTap,
                            onAnnotationTap = onAnnotationTap.takeUnless { overlay.menuVisible || activeFootnote != null },
                        )
                        PageInfoBar(pageUi, session, layout, showRaisedHeader, menuProgress)
                        SelectionHandles(selectionHandles, Color(session.settings.theme.textColor), Modifier.matchParentSize())
                    }
                }
            }
            if (scrollTransitionLoading && layout != null && pageUi.failure == null && !overlay.autoChanging) {
                DelayedChapterSpinner(Color(session.settings.theme.textColor), Modifier.align(Alignment.Center))
            }
        }

        // 两个带操作的提示共用页脚位置。保留最后显示的内容，直到退场动画播完。
        var lastHintSource by remember { mutableStateOf<String?>(null) }
        overlay.autoChangedTo?.let { sourceName ->
            lastHintSource = sourceName
            LaunchedEffect(sourceName) {
                delay(READER_ACTION_HINT_MS)
                viewModel.dismissAutoChanged()
            }
        }
        if (footerHint == ReaderFooterHint.REFRESH) {
            lastHintSource = null
            val accessibility = LocalAccessibilityManager.current
            LaunchedEffect(refreshChapter, accessibility, lifecycleOwner) {
                val timeout = accessibility?.calculateRecommendedTimeoutMillis(
                    READER_ACTION_HINT_MS, containsIcons = true, containsText = true, containsControls = true,
                ) ?: READER_ACTION_HINT_MS
                lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    delay(timeout)
                    viewModel.dismissGlobalRuleRefresh()
                }
            }
        }
        // 落在页脚那行（页码 · 进度 · 时间）正上方：页脚照样露着，盖住的只是本页末尾一两行，糊在玻璃底下。
        // 排版还没出来（layout 为 null）时先按一个触控高度垫着
        val hintBottom = maxOf(
            layout?.let { with(density) { (it.marginBottomPx + it.footerHeightPx).toDp() } } ?: Dimens.touchTarget,
            sheetBottomInset(),
        )
        AnimatedVisibility(
            visible = footerHint == ReaderFooterHint.SOURCE || footerHint == ReaderFooterHint.REFRESH,
            // 和别的底部悬浮胶囊同一套：从底下升起、降下去（均尊重系统"移除动画"）
            enter = bottomBarEnter(),
            exit = bottomBarExit(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = hintBottom + Dimens.gapS)
                .padding(horizontal = Dimens.screenPadding),
        ) {
            val sourceName = lastHintSource
            if (sourceName != null) {
                AutoChangedSourceHint(sourceName, viewModel::undoAutoChange, pageBackdrop)
            } else {
                GlobalRuleSavedHint(viewModel::refreshAfterGlobalRule, pageBackdrop)
            }
        }

        // 长按看大图：盖在整个阅读页最上面。留住最后一张的 id，退场淡出时还有东西可画
        val lastViewed = remember { mutableStateOf("") }
        viewingImage?.let { lastViewed.value = it }
        AnimatedVisibility(
            visible = viewingImage != null,
            enter = scrimEnter(),
            exit = scrimExit(),
            modifier = Modifier.fillMaxSize(),
        ) {
            ReaderImageViewer(
                resourceId = lastViewed.value,
                load = { w, h -> viewModel.loadViewerImage(lastViewed.value, w, h) },
                onDismiss = { viewingImage = null },
            )
        }

        if (pageUi.atBookEnd) {
            LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(1500)
                viewModel.clearBookEnd()
            }
        }

        QuickAdjustOverlay(quickAdjust, pageBackdrop)

        AnimatedVisibility(
            visible = footerHint == ReaderFooterHint.BOOK_END,
            enter = bottomBarEnter(),
            exit = bottomBarExit(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = Dimens.screenPadding)
                .padding(bottom = maxOf(hintBottom, speechInset) + Dimens.gapS),
        ) {
            ReaderFloatingSurface(
                pageBackdrop = pageBackdrop,
                cornerRadius = AppShapes.radiusExtraLarge,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                Text(
                    "已经是最后一页了",
                    style = MiuixTheme.textStyles.body2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = Dimens.gapL, vertical = Dimens.gapM),
                )
            }
        }
        val lastSearchPosition = remember { mutableStateOf("") }
        searchDestination?.let {
            lastSearchPosition.value = "第 ${it.matchNumber} / ${it.totalMatches} 处"
        }
        val lastJumpLabel = remember { mutableStateOf("") }
        jumpBackHint?.let { lastJumpLabel.value = it.fromLabel }
        Box(
            Modifier.align(Alignment.BottomCenter).padding(bottom = hintBottom),
            contentAlignment = Alignment.BottomCenter,
        ) {
            CompositionLocalProvider(LocalBarBackdrop provides pageBackdrop) {
                ReaderNavigationHint(
                    visible = footerHint == ReaderFooterHint.SEARCH,
                    message = lastSearchPosition.value,
                    action = "返回结果",
                    onAction = { showTextSearch = true },
                )
                ReaderNavigationHint(
                    visible = footerHint == ReaderFooterHint.JUMP,
                    message = "已从「${lastJumpLabel.value}」跳转",
                    action = "返回原处",
                    onAction = viewModel::returnFromJump,
                    onClose = viewModel::dismissJumpBack,
                )
            }
        }
        activeFootnote?.let { note ->
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(note) { detectTapGestures { activeFootnote = null } },
            ) {
                ReaderFootnoteCard(
                    footnote = note,
                    pageBackdrop = pageBackdrop,
                    onCopy = { copied ->
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("footnote", copied)))
                            viewModel.showMessage("已复制注释")
                            activeFootnote = null
                        }
                    },
                    onJump = note.fallbackTarget?.let { target ->
                        {
                            activeFootnote = null
                            viewModel.jumpToInternalLink(target, pageUi.chapterTitle)
                        }
                    },
                    onDismiss = { activeFootnote = null },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        ReaderTextSearchSheet(
            visible = showTextSearch,
            isNetBook = session.isNetBook,
            viewModel = viewModel,
            onDismiss = { showTextSearch = false },
            onOpenMatch = {
                showTextSearch = false
                viewModel.dismissMenu()
                viewModel.openTextMatch(it)
            },
        )

        if (showSpeechSheet && speechState.active) {
            ReaderSpeechSheet(
                speech = speech,
                playback = playback,
                onDismiss = { showSpeechSheet = false },
                onStop = viewModel::endSpeech,
                onRetry = {
                    val service = speech.service
                    if (service == null) {
                        speech.stop()
                        viewModel.startSpeech(readerContext)
                    } else if (speechState.status == SpeechStatus.NO_VOICE) {
                        service.retryVoice()
                    } else {
                        service.play()
                    }
                },
            )
        }
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = Dimens.gapS)) {
            CompositionLocalProvider(LocalBarBackdrop provides pageBackdrop) {
                MiniSpeechPlayer(
                    speech = speech,
                    state = speechState,
                    visible = speechState.active && paperAccessible,
                    onOpen = { showSpeechSheet = true },
                    onHeightChange = { miniPlayerHeight = it },
                )
            }
        }

        if (overlay.sourceCandidates != null) {
            ChangeSourceSheet(
                overlayState = overlayState,
                currentSourceName = session.currentSourceName,
                bookTitle = session.originalBookTitle,
                bookAuthor = session.bookAuthor,
                onApplySource = { viewModel.applyChangeSource(it) },
                onToggleCheckAuthor = { viewModel.setCheckAuthor(it) },
                onRefresh = { viewModel.searchOtherSources(force = true) },
                onDismiss = { viewModel.dismissSourcePanel() },
            )
        }

        if (paperAccessible) {
            CompositionLocalProvider(LocalBarBackdrop provides pageBackdrop) {
                ReaderBookmarkSnackbar(
                    bookmarks,
                    Modifier.align(Alignment.BottomCenter).padding(bottom = maxOf(hintBottom, speechInset)),
                )
            }
        }

        selection?.takeIf { translationSelection == null }?.let { sel ->
            val chapterIndex = selectionPage?.spec?.chapterIndex ?: pageUi.chapterIndex
            SelectionToolbar(
                onBookmark = {
                    selectionPage?.let { viewModel.addBookmark(it, sel) }
                    clearSelection()
                },
                selectedText = sel.text,
                canPurify = sel.isSingleParagraph,
                onStepBoundary = step@{ edge, forward ->
                    val active = selection ?: return@step false
                    val updated = selectionPage?.stepSelectionEnd(active, edge, forward) ?: return@step false
                    if (updated == active) return@step false
                    updateSelection(updated)
                    true
                },
                onCopy = {
                    scope.launch {
                        val text = selectionPage?.readableSelectionText(sel) ?: sel.text
                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("selection", text)))
                        clearSelection()
                    }
                },
                onTranslate = {
                    selectionTranslation = SelectionTranslation(sel, pageUi.page, selectionPage?.readableSelectionText(sel) ?: sel.text)
                },
                onPurify = {
                    viewModel.purifySelection(sel.text)
                    clearSelection()
                },
                onReplace = { find, to, allBooks ->
                    viewModel.purifySelection(find, to, allBooks = allBooks, chapterIndex = chapterIndex)
                    clearSelection()
                },
                // 原文每改一个字算一遍：本章各段从分页缓存现取（一串引用），数一遍是毫秒级。
                // 锚点是选区所在，预览优先给用户选的那一处
                replacePreview = { find ->
                    replacePreview(viewModel.chapterParagraphs(chapterIndex), find, anchor = sel.elementIndex to sel.start)
                },
                modifier = Modifier.align(
                    remember(selectionHandles, hintBottom, density) {
                        selectionToolbarAlignment(selectionHandles.values, hintBottom + Dimens.gapS, density)
                    },
                ),
                pageBackdrop = pageBackdrop,
            )
        }

        translationSelection?.let { text ->
            if (layout != null && readerTranslation != null) {
                ReaderSelectionTranslationCard(
                    source = text,
                    handles = selectionHandles,
                    contentTop = scrollContentTop(layout),
                    contentBottom = scrollContentBottom(layout),
                    expanded = translationExpanded,
                    session = readerTranslation,
                    onExpand = { translationExpanded = it },
                    onOpenSettings = { showSelectionTranslationSettings = true },
                    onOpenModels = {
                        clearSelection()
                        onOpenTranslationModels()
                    },
                    onCopy = { result ->
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("translation", result)))
                        }
                    },
                    onDismiss = { selectionTranslation = null },
                    modifier = Modifier.matchParentSize(),
                    pageBackdrop = pageBackdrop,
                )
            }
        }
        if (translationModal && readerTranslation != null) {
            ReaderTranslationSettingsSheet(
                session = readerTranslation,
                layout = translationLayout.takeUnless { showSelectionTranslationSettings },
                onLayoutChange = { translationLayout = it },
                onOpenModels = onOpenTranslationModels,
                onDismiss = {
                    showTranslationSettings = false
                    showSelectionTranslationSettings = false
                },
            )
        }

        // 一次性提示（建了净化规则、换源失败、本章未净化……）。
        // 从 SharedFlow 收，不是从 StateFlow 字段读：后者对相同值去重，连着两次同样的提示第二次直接没了。
        // collectLatest：新提示来了直接替换正在显示的那条，重新计时，不排队（同 CollectMessages）。
        // 外层常驻、挂 liveRegion：读屏用户看不见这行字，内容一变 TalkBack 就念出来；
        // key(序号) 让同一句话再来一次时也是个新节点，照样会念。
        var toastText by remember { mutableStateOf("") }
        var toastSeq by remember { mutableIntStateOf(0) }
        LaunchedEffect(viewModel) {
            viewModel.messages.collectLatest { msg ->
                toastText = msg
                toastSeq++
                toastVisible = true
                delay(READER_TOAST_MS)
                toastVisible = false
            }
        }
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .then(if (overlay.menuVisible) Modifier.windowInsetsPadding(readerMenuTopInsets()) else Modifier)
                .padding(horizontal = Dimens.screenPadding)
                .padding(top = if (overlay.menuVisible) Dimens.toolbarHeight + Dimens.gapS else Dimens.touchTarget)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            AnimatedVisibility(
                visible = toastVisible && quickAdjust !is QuickAdjust.FontSize,
                enter = scrimEnter(),
                exit = scrimExit(),
            ) {
                key(toastSeq) {
                    ReaderFloatingSurface(pageBackdrop, AppShapes.radiusExtraLarge) {
                        Text(
                            toastText,
                            style = MiuixTheme.textStyles.body1,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = Dimens.gapL, vertical = Dimens.gapS),
                        )
                    }
                }
            }
        }

        // 常驻组合，可见性交给 AnimatedVisibility，保留退场动画。
        ReaderMenu(
            bookmarks = bookmarks,
            visible = overlay.menuVisible,
            chapterHandoff = menuProgress.takeIf { layout?.raisedHeader != null },
            session = session,
            overlay = overlay,
            pageUi = pageUi,
            toc = viewModel.toc,
            tocRule = viewModel.tocRule,
            onApplyTocRule = viewModel::applyTocRule,
            onExit = requestExit,
            onGotoChapter = viewModel::jumpFromReaderMenu,
            onGotoTocEntry = viewModel::jumpFromToc,
            onShowTextSearch = {
                showTextSearch = true
            },
            onSeekPercent = { viewModel.seekToPercent(it) },
            onSeekFinished = navigationLog::endSeek,
            onUpdateSettings = { viewModel.updateSettings(it) },
            onPreviewSettings = { viewModel.previewSettings(it) },
            onCommitSettings = { viewModel.commitSettings() },
            onSelectPaper = viewModel::selectPaper,
            onPaperColorChange = viewModel::updatePaperColor,
            onSetTextSelection = { viewModel.setTextSelectionEnabled(it) },
            onSetSimplifiedChinese = viewModel::setBookSimplifiedChinese,
            orientation = orientation,
            typography = rememberTypographyActions(viewModel),
            onSearchSources = { viewModel.searchOtherSources() },
            onRefreshChapter = { viewModel.refreshCurrentChapter() },
            onTranslateBook = {
                if (speechState.active) viewModel.endSpeech()
                viewModel.dismissMenu()
                showTranslationSettings = true
            },
            onReadAloud = {
                if (speechState.active) viewModel.dismissMenu() else viewModel.startSpeech(readerContext)
                showSpeechSheet = speech.state.value.active
            },
            speechActive = speechState.active,
            onDismiss = { viewModel.toggleMenu() },
            onSwipePage = { dir ->
                UsageLog.event("reader.input.menu_swipe", "direction" to dir.name)
                // 先关菜单再翻：菜单开着时 gesturesEnabled=false，会把正在播的 settle 掐掉。
                viewModel.dismissMenu()
                requestReaderFlip.value(dir)
            },
            onReaderSheetOpen = { menuSheetOpen = it },
            pageBackdrop = pageBackdrop,
        )
    }

    if (addShelfPrompt) {
        AppAlertDialog(
            onDismissRequest = { if (!settlingShelf) addShelfPrompt = false },
            title = "加入书架",
            text = "要把《${session.bookTitle}》加入书架吗？",
            confirmText = "加入",
            dismissText = "不加入",
            confirmEnabled = !settlingShelf,
            dismissEnabled = !settlingShelf,
            onConfirm = {
                settlingShelf = true
                scope.launch {
                    viewModel.commitToShelf()
                    addShelfPrompt = false
                    onExit()
                }
            },
            onDismiss = {
                settlingShelf = true
                scope.launch {
                    viewModel.discardUnshelved()
                    addShelfPrompt = false
                    onExit()
                }
            },
        )
    }
}

/** 挖孔的四边留白，单位 px。只是个不带 Android 类型的小载体，方便比较相等。 */
internal data class IntInsets(val left: Int, val top: Int, val right: Int, val bottom: Int)

internal data class ReaderStatusArea(
    val heightPx: Int,
    val cutoutBounds: List<IntRect> = emptyList(),
    val waterfallTopPx: Int = 0,
)

internal fun buildLayoutSpec(
    viewport: IntSize,
    settings: ReaderSettings,
    density: Density,
    cutout: IntInsets,
    infoLineHeight: TextUnit,
    speechInsetPx: Float,
    statusArea: ReaderStatusArea = ReaderStatusArea(0),
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    windowLayout: AppWindowLayout? = null,
    bilingual: Boolean = false,
): LayoutSpec = with(density) {
    val fontSizePx = settings.fontSizeSp.sp.toPx()
    val infoLinePx = if (infoLineHeight.isSp) infoLineHeight.toPx() else 18.dp.toPx()
    val baseLeftMargin = settings.marginHorizontalDp.dp.toPx() + cutout.left
    val baseRightMargin = settings.marginHorizontalDp.dp.toPx() + cutout.right
    val viewportWidthDp = viewport.width / density.density
    val viewportHeightDp = viewport.height / density.density
    val tier = windowLayout?.tier ?: when {
        viewportWidthDp >= 840f -> WindowTier.EXPANDED
        viewportWidthDp >= 600f -> WindowTier.MEDIUM
        else -> WindowTier.COMPACT
    }
    val autoDualEligible = windowLayout?.autoDualPage ?: (viewportWidthDp >= 840f && viewportWidthDp >= viewportHeightDp)
    val wantDual = resolveDualPage(
        mode = settings.widePageMode,
        tier = tier,
        flipAnimation = settings.flipAnimation,
        bilingual = bilingual,
        viewportWidthDp = viewportWidthDp,
        autoDualEligible = autoDualEligible,
    )
    val spread = if (wantDual) {
        computeDualPageLayout(
            viewportWidthPx = viewport.width,
            outerLeftPx = baseLeftMargin,
            outerRightPx = baseRightMargin,
            minGutterPx = maxOf(Dimens.readerDualGutter.toPx(), settings.marginHorizontalDp.dp.toPx() * 1.5f),
            minColumnWidthPx = DUAL_PAGE_MIN_COLUMN_WIDTH_DP.dp.toPx(),
            hinge = windowLayout?.verticalHinge,
            hingeClearancePx = Dimens.gapM.toPx(),
            maxColumnWidthPx = Dimens.readerSingleMaxContentWidth.toPx(),
        )
    } else null
    val (leftMargin, rightMargin) = if (spread != null) {
        spread.leftColumnX to (viewport.width - spread.rightColumnX - spread.columnWidthPx).coerceAtLeast(0f)
    } else {
        computeSingleCenteredMargins(
            viewportWidthPx = viewport.width,
            baseLeftPx = baseLeftMargin,
            baseRightPx = baseRightMargin,
            maxContentWidthPx = Dimens.readerSingleMaxContentWidth.toPx(),
        )
    }
    val raisedHeader = if (settings.usesRaisedHeader) {
        raisedReaderHeader(
            viewportWidthPx = viewport.width,
            leftMarginPx = leftMargin,
            rightMarginPx = rightMargin,
            cutoutTopPx = cutout.top,
            statusArea = statusArea,
            layoutDirection = layoutDirection,
            lineHeightPx = infoLinePx,
            hasLeftSlot = settings.headerLeft != PageInfoItem.NONE,
            hasRightSlot = settings.headerRight != PageInfoItem.NONE,
        )
    } else null
    val preferredTop = (settings.effectiveHeaderTopSpacingDp.dp.toPx() + cutout.top).coerceAtLeast(0f)
    val marginTop = when {
        raisedHeader != null -> maxOf(preferredTop, cutout.top.toFloat(), raisedHeader.topPx + infoLinePx + Dimens.gapS.toPx())
        settings.showStatusBar || settings.hasVisibleHeader -> maxOf(preferredTop, cutout.top.toFloat(), statusArea.heightPx.toFloat())
        else -> preferredTop
    }
    // 挖孔折进边距：视口铺满全屏，靠加大这一侧的留白把页眉/正文推开摄像头，而不是把整页缩进去。
    LayoutSpec(
        viewportWidthPx = viewport.width,
        viewportHeightPx = viewport.height,
        marginLeftPx = leftMargin,
        marginRightPx = rightMargin,
        marginTopPx = marginTop,
        marginBottomPx = settings.marginVerticalDp.coerceAtLeast(0f).dp.toPx() + cutout.bottom + speechInsetPx,
        // 页眉上移后已经由 marginTop 让开，正文无需再留一条页眉带。
        headerHeightPx = if (settings.hasVisibleHeader && raisedHeader == null) maxOf(26.dp.toPx(), infoLinePx + Dimens.gapS.toPx()) else 0f,
        footerHeightPx = if (settings.hasVisibleFooter) maxOf(18.dp.toPx(), infoLinePx) else 0f,
        fontSizePx = fontSizePx,
        lineHeightPx = fontSizePx * settings.lineSpacingMult,
        paragraphSpacingPx = fontSizePx * settings.paragraphSpacingEm,
        titleFontScale = settings.titleScale,
        titleTopSpacingPx = settings.effectiveTitleTopSpacingDp.dp.toPx(),
        firstLineIndentEm = settings.firstLineIndentEm,
        fontId = settings.fontId,
        justify = settings.justify,
        letterSpacingEm = settings.letterSpacingEm,
        bodyFontWeight = settings.bodyFontWeight,
        showImages = settings.showImages,
        density = density.density,
        raisedHeader = raisedHeader,
        spread = spread,
    )
}

@Composable
private fun ReaderNavigationHint(
    visible: Boolean,
    message: String,
    action: String,
    onAction: () -> Unit,
    onClose: (() -> Unit)? = null,
) {
    FloatingGlassBar(visible = visible, paper = true) { contrast ->
        val scheme = MiuixTheme.colorScheme
        val ink = contrast.readable(scheme.onSurface)
        val styles = MiuixTheme.textStyles
        // 优先保证返回动作和关闭按钮可点。剩余空间不足以显示定位信息时，说明单独占一行。
        val actionWidth = with(LocalDensity.current) {
            styles.body2.fontSize.toDp() * action.length + Dimens.gapM * 2
        } + if (onClose != null) Dimens.touchTarget else 0.dp
        val stacked = maxWidth < actionWidth + with(LocalDensity.current) { styles.footnote1.fontSize.toDp() * 8 } + Dimens.gapXL
        val controls: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppTextButton(
                    action,
                    onClick = onAction,
                    modifier = Modifier.weight(1f, fill = false),
                    enabled = visible,
                    contentColor = contrast.readable(scheme.primary),
                )
                if (onClose != null) {
                    AppIconButton(onClick = onClose, enabled = visible, contentColor = ink) {
                        Icon(AppIcons.Close, contentDescription = "关闭跳转提示")
                    }
                }
            }
        }
        val label: @Composable (Modifier) -> Unit = { modifier ->
            Text(
                message,
                color = ink,
                style = styles.footnote1,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = modifier,
            )
        }
        if (stacked) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                label(Modifier.padding(horizontal = Dimens.gapXL).padding(top = Dimens.gapS))
                controls()
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                label(Modifier.weight(1f, fill = false).padding(start = Dimens.gapL, end = Dimens.gapXS))
                controls()
            }
        }
    }
}

@Composable
private fun DelayedChapterSpinner(color: Color, modifier: Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(Motion.READER_SPLASH_DELAY_MS)
        visible = true
    }
    if (visible) AppLoadingIndicator(modifier = modifier, color = color)
}

private fun Density.raisedReaderHeader(
    viewportWidthPx: Int,
    leftMarginPx: Float,
    rightMarginPx: Float,
    cutoutTopPx: Int,
    statusArea: ReaderStatusArea,
    layoutDirection: LayoutDirection,
    lineHeightPx: Float,
    hasLeftSlot: Boolean = true,
    hasRightSlot: Boolean = false,
): RaisedReaderHeader? {
    if (statusArea.heightPx <= 0 || (!hasLeftSlot && !hasRightSlot)) return null
    val availableHeight = maxOf(statusArea.heightPx, cutoutTopPx) - statusArea.waterfallTopPx
    if (availableHeight < lineHeightPx) return null
    // 已知顶部有挖孔却拿不到它的横向位置时，退回安全区下方。
    if (cutoutTopPx > statusArea.waterfallTopPx && statusArea.cutoutBounds.none { it.top < cutoutTopPx && it.bottom > 0 }) {
        return null
    }
    val top = statusArea.waterfallTopPx + (availableHeight - lineHeightPx) / 2f
    val right = viewportWidthPx - rightMarginPx
    val clearancePx = Dimens.gapS.toPx()
    val obstacles = statusArea.cutoutBounds.filter {
        it.top < top + lineHeightPx && it.bottom > top &&
            it.left - clearancePx < right && it.right + clearancePx > leftMarginPx
    }
    val minWidth = maxOf((Dimens.touchTarget * 2).toPx(), lineHeightPx * 4)
    if (obstacles.isEmpty()) {
        if (right - leftMarginPx < minWidth) return null
        return RaisedReaderHeader(top, leftMarginPx, rightMarginPx)
    }

    val physicalLeftStart = leftMarginPx
    val physicalLeftEnd = obstacles.minOf { it.left - clearancePx }
    val physicalRightStart = obstacles.maxOf { it.right + clearancePx }
    val physicalRightEnd = right

    val startSpan = if (layoutDirection == LayoutDirection.Rtl) {
        physicalRightStart to physicalRightEnd
    } else {
        physicalLeftStart to physicalLeftEnd
    }
    val endSpan = if (layoutDirection == LayoutDirection.Rtl) {
        physicalLeftStart to physicalLeftEnd
    } else {
        physicalRightStart to physicalRightEnd
    }

    if (hasLeftSlot && startSpan.second - startSpan.first < minWidth) return null
    if (hasRightSlot && endSpan.second - endSpan.first < minWidth) return null

    val trailing = if (hasRightSlot) {
        RaisedHeaderSpan(
            leftInsetPx = endSpan.first,
            rightInsetPx = viewportWidthPx - endSpan.second,
        )
    } else null
    val primary = if (hasLeftSlot) startSpan else endSpan
    return RaisedReaderHeader(
        topPx = top,
        leftInsetPx = primary.first,
        rightInsetPx = viewportWidthPx - primary.second,
        trailingSpan = if (hasLeftSlot) trailing else null,
    )
}

@Composable
private fun BrightnessEffect(windowBrightness: ReaderWindowBrightness?, brightness: Float?) {
    if (windowBrightness == null) return
    val reader = remember(windowBrightness) { Any() }
    DisposableEffect(windowBrightness, reader) {
        windowBrightness.attach(reader)
        onDispose { windowBrightness.detach(reader) }
    }
    SideEffect { windowBrightness.update(reader, brightness) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun readerMenuTopInsets(): WindowInsets =
    WindowInsets.statusBarsIgnoringVisibility.union(WindowInsets.displayCutout).only(WindowInsetsSides.Top)

@Composable
private fun ReaderSystemBarsEffect(
    activity: Activity?,
    showNavigationBar: Boolean,
    showStatusBar: Boolean,
    lightPaper: Boolean,
    lightApp: Boolean,
) {
    val window = activity?.window ?: return
    val controller = remember(window) { WindowInsetsControllerCompat(window, window.decorView) }
    val latestLightApp by rememberUpdatedState(lightApp)
    val systemBars = WindowInsetsCompat.Type.systemBars()
    val statusBar = WindowInsetsCompat.Type.statusBars()
    val navigationBar = WindowInsetsCompat.Type.navigationBars()
    // 开合面板只切换可见性。退出阅读时才归还系统栏和 App 主题的图标颜色。
    DisposableEffect(controller) {
        val previousBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller.systemBarsBehavior = previousBehavior
            controller.isAppearanceLightStatusBars = latestLightApp
            controller.isAppearanceLightNavigationBars = latestLightApp
            controller.show(systemBars)
        }
    }
    SideEffect {
        if (controller.isAppearanceLightStatusBars != lightPaper) controller.isAppearanceLightStatusBars = lightPaper
        if (controller.isAppearanceLightNavigationBars != lightPaper) controller.isAppearanceLightNavigationBars = lightPaper
    }
    LaunchedEffect(controller, showStatusBar) {
        if (showStatusBar) controller.show(statusBar) else controller.hide(statusBar)
    }
    LaunchedEffect(controller, showNavigationBar) {
        if (showNavigationBar) controller.show(navigationBar) else controller.hide(navigationBar)
    }
}

@Composable
private fun KeepScreenOnEffect(activity: Activity?, keepOn: Boolean) {
    DisposableEffect(activity, keepOn) {
        val window = activity?.window
        if (keepOn) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}
