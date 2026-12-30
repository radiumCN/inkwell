package com.radium.inkwell.ui.nav

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.material3.adaptive.layout.calculatePaneScaffoldDirective
import androidx.compose.material3.adaptive.navigation.BackNavigationBehavior
import androidx.compose.material3.adaptive.navigation3.ListDetailSceneStrategy
import androidx.compose.material3.adaptive.navigation3.rememberListDetailSceneStrategy
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import org.koin.compose.koinInject
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.FeedbackReceipt
import com.radium.inkwell.data.repo.FeedbackRepository
import com.radium.inkwell.ui.components.AppAlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import com.radium.inkwell.util.UsageLog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.radium.inkwell.ui.bookshelf.BookshelfScreen
import com.radium.inkwell.ui.bookshelf.BookshelfViewModel
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.Motion
import com.radium.inkwell.ui.components.ScreenOverlayHost
import com.radium.inkwell.ui.components.animationsEnabled
import com.radium.inkwell.ui.components.rememberAppWindowLayout
import com.radium.inkwell.ui.detail.BookDetailScreen
import com.radium.inkwell.ui.detail.BookDetailViewModel
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.radium.inkwell.ui.explore.ExploreViewModel
import com.radium.inkwell.ui.feedback.FeedbackScreen
import com.radium.inkwell.ui.feedback.FeedbackDiscussionScreen
import com.radium.inkwell.ui.feedback.FeedbackHistoryScreen
import com.radium.inkwell.ui.feedback.FeedbackViewModel
import com.radium.inkwell.ui.preview.BookPreviewScreen
import com.radium.inkwell.ui.preview.BookPreviewViewModel
import com.radium.inkwell.ui.reader.EpubTocTarget
import com.radium.inkwell.ui.reader.ReaderScreen
import com.radium.inkwell.ui.reader.ReaderSpeechService
import com.radium.inkwell.ui.reader.ReaderViewModel
import com.radium.inkwell.ui.reader.rememberReaderOrientation
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.ui.replace.ReplaceRuleScreen
import com.radium.inkwell.ui.replace.ReplaceRuleViewModel
import com.radium.inkwell.ui.search.SearchScreen
import com.radium.inkwell.ui.search.SearchViewModel
import com.radium.inkwell.ui.settings.AboutSettingsScreen
import com.radium.inkwell.ui.settings.AppearanceSettingsScreen
import com.radium.inkwell.ui.settings.ReadingSettingsScreen
import com.radium.inkwell.ui.settings.TranslationModelsScreen
import com.radium.inkwell.ui.settings.SettingsScreen
import com.radium.inkwell.ui.settings.ThemeSettingsScreen
import com.radium.inkwell.ui.sourcedetail.SourceDetailScreen
import com.radium.inkwell.ui.sourcedetail.SourceDetailViewModel
import com.radium.inkwell.ui.sourcemanage.SourceManageScreen
import com.radium.inkwell.ui.sourcemanage.SourceManageViewModel
import com.radium.inkwell.ui.webdav.WebDavSettingsScreen
import com.radium.inkwell.ui.webdav.WebDavViewModel
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 详情点选只用于首次开书。进程重建时按最新阅读进度恢复，不能再次跳回最初点的目录项。 */
@Composable
internal fun ReaderRoute.readerViewModel(): ReaderViewModel {
    var consumed by rememberSaveable { mutableStateOf(false) }
    val target = startTocIndex?.takeUnless { consumed }?.let { EpubTocTarget(it, startTocFile) }
    val vm = koinViewModel<ReaderViewModel> { parametersOf(bookId, target) }
    if (target != null) SideEffect { consumed = true }
    return vm
}

/**
 * Navigation 3 + Material 3 Adaptive 入口。
 *
 * - 返回栈自持（[rememberNavBackStack]），前进/返回见 [InkwellNavigator]
 * - ViewModel 只在 `entry` 内用 [koinViewModel]（`org.koin.compose.viewmodel`）创建，绑到
 *   [rememberViewModelStoreNavEntryDecorator] 提供的 NavEntry 作用域；退栈即清
 * - 宽屏：书架|详情、设置|二级 用 [ListDetailSceneStrategy]；阅读器全屏
 * - 转场：常规页共享轴 X，位移由 [rememberPageSlideDecorator] 自己做（不回弹的 spring，被打断也不变形）；
 *   侧滑返回同几何、线性（按手势进度 seek，spring 不跟手）；
 *   进阅读 shared-axis Z（从书封原点缩放；缩放期间整页裁成屏幕圆角，见 [ReaderOpenCorners]）
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun InkwellNavDisplay(
    externalFile: Intent? = null,
    onExternalFileHandled: (Intent) -> Unit = {},
    externalSourceUrl: String? = null,
    onExternalSourceHandled: (String) -> Unit = {},
    openPlayingBook: Boolean = false,
    onPlayingBookOpened: () -> Unit = {},
) = key("nav-stack-v2") {
    // Nav3 在应用拿到栈之前就会按保存的类名恢复页面。移除路由时一并隔离旧栈、
    // 分栏场景和各页的保存状态，避免反射加载已不存在的类；同版本重建仍按原栈恢复。
    val backStack = rememberNavBackStack(BookshelfRoute)
    val nav = remember(backStack) { InkwellNavigator(backStack) }
    val covers = remember(nav) { CoverMotion() }
    val readerOrientation = rememberReaderOrientation(reading = backStack.lastOrNull() is ReaderRoute)
    // 来源文件沿用分享链接的等待逻辑。管理页接手前，原始请求仍在 Activity 队列里。
    var sourceFile by remember(externalFile) { mutableStateOf<Uri?>(null) }
    val sharedSource = if (externalFile != null) sourceFile else externalSourceUrl?.toUri()
    val onSharedSourceHandled: () -> Unit = {
        if (externalFile != null) onExternalFileHandled(externalFile)
        else if (externalSourceUrl != null) onExternalSourceHandled(externalSourceUrl)
    }
    if (sharedSource != null) key(sharedSource) {
        var waitingForEditor by remember { mutableStateOf(false) }
        var acknowledged by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(backStack.lastOrNull()) {
            waitingForEditor = !nav.openSharedSourceWhenReady()
        }
        if (waitingForEditor && !acknowledged) {
            AppAlertDialog(
                title = if (externalFile != null) "收到来源文件" else "收到来源链接",
                text = "退出当前页面后，将继续预览这份来源。",
                confirmText = "稍后导入",
                dismissText = if (externalFile != null) "忽略文件" else "忽略链接",
                closeOnConfirm = true,
                onConfirm = { acknowledged = true },
                onDismissRequest = onSharedSourceHandled,
            )
        }
    }
    val bookRepo = koinInject<BookRepository>()
    LaunchedEffect(openPlayingBook) {
        if (openPlayingBook) {
            val bookId = ReaderSpeechService.playingBookId()
            val book = bookId?.let { bookRepo.getBook(it) }
            if (book != null && book.inShelf && !book.deleted && !book.hidden &&
                ReaderSpeechService.playingBookId() == book.id && (backStack.lastOrNull() as? ReaderRoute)?.bookId != book.id
            ) {
                covers.detail = null
                nav.go(BookDetailRoute(book.id, autoRead = true))
            }
            onPlayingBookOpened()
        }
    }
    TrackVisibleScreen(backStack, "main")

    val confirmExit = koinInject<AppPrefs>().confirmExitState.collectAsStateWithLifecycle().value ?: false
    val activity = LocalActivity.current
    var showExit by remember { mutableStateOf(false) }
    BackHandler(confirmExit && backStack.size == 1 && backStack.lastOrNull() == BookshelfRoute) { showExit = true }

    if (externalFile != null && sourceFile == null) key(externalFile) {
        ExternalFileImport(
            request = externalFile,
            onSource = { sourceFile = it },
            onDismiss = { onExternalFileHandled(externalFile) },
            onOpen = { id ->
                covers.detail = null
                nav.go(BookDetailRoute(id, autoRead = true))
                onExternalFileHandled(externalFile)
            },
        )
    }

    val containerSize = LocalWindowInfo.current.containerSize
    LaunchedEffect(containerSize) { nav.openOrigin.value = TransformOrigin.Center }

    // 页面 / 阅读器 tween 由 MotionDurationScale 乘倍率；这里只区分「关动画 → 瞬间」。
    val animate = animationsEnabled()
    val hostView = LocalView.current
    val surfaceArgb = MiuixTheme.colorScheme.surface.toArgb()
    val sharedViewReaderOpen by SharedViewReaderBridge.readerOpen.collectAsStateWithLifecycle()
    fun openBookWithTransition(bookId: String, source: BookLaunchSource, startToc: EpubTocTarget? = null) {
        if (backStack.lastOrNull() is ReaderRoute || covers.active != null) return
        val launched = activity != null && SharedViewReaderBridge.tryLaunchReader(
            activity = activity,
            hostView = hostView,
            bookId = bookId,
            source = source,
            surfaceArgb = surfaceArgb,
            animate = animate,
            startToc = startToc,
        )
        if (!launched) {
            covers.reader = if (animate) covers.capture(bookId, source, containerSize, toReader = true) else null
            nav.openBook(bookId, source.origin, startToc)
        }
    }
    val windowAdaptiveInfo = currentWindowAdaptiveInfoV2()
    val windowLayout = rememberAppWindowLayout()
    val dualPane = windowLayout.prefersDualPane
    val directive = remember(windowAdaptiveInfo, dualPane) {
        calculatePaneScaffoldDirective(windowAdaptiveInfo).copy(
            maxHorizontalPartitions = if (dualPane) 2 else 1,
            horizontalPartitionSpacerSize = 0.dp,
        )
    }
    val listDetailStrategy = rememberListDetailSceneStrategy<NavKey>(
        directive = directive,
        // PopLatest：一次只退一格。默认的 PopUntilScaffoldValueChange 在「两级都是 detail、
        // 布局不变」时会跨层；三级改成 extraPane 后布局会变，但四级叠在三级上（两个 extra）
        // 时布局又不变，所以仍然必须 PopLatest，不能靠布局变化来决定退几格。
        backNavigationBehavior = BackNavigationBehavior.PopLatest,
    )
    // 书架未点开详情时铺满全宽多列展示，不把半块平板留给空占位；点开详情或进入设置树时再启用双栏。
    val useListDetail = dualPane && (
        backStack.any { it is BookDetailRoute } ||
            backStack.any { it == SettingsRoute || it.settingsDetailDepth() != null }
        )
    // 进设置树时垫不垫设置列表与默认详情看它：窄屏不垫，返回直接回到来的那页
    LaunchedEffect(nav, dualPane) { nav.dualPane = dualPane }

    // 宽屏设置页右侧默认直接展示「外观」，消除空占位且不向返回栈塞合成路由；按 nav 复用引用保持场景稳定。
    val settingsListMeta = remember(nav) {
        ListDetailSceneStrategy.listPane(
            sceneKey = "settings",
            detailPlaceholder = {
                AppearanceSettingsScreen(
                    onBack = { nav.back() },
                    onOpenTheme = {
                        nav.go(AppearanceSettingsRoute)
                        nav.go(ThemeSettingsRoute)
                    },
                )
            },
        )
    }

    // 整页横滑：NavDisplay 只拿到「没有内置效果」的转场，位移在页面装饰器里做（见 PageSlide.kt）。
    // 各个 transitionSpec 只负责记下这次是哪种转场。
    val pageSlide = remember { PageSlideState() }
    // 侧滑手势是否正在进行。只读 dispatcher 的状态流，不注册处理者，不改变手势归谁。
    val gestures = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher?.transitionState

    val readerMeta = remember(animate, nav, containerSize) {
        val shrinkBack = { predictive: Boolean ->
            pageSlide.mode = PageSlideMode.None
            val flight = covers.reader?.takeIf { it.window == containerSize }
            if (!animate) {
                ContentTransform(
                    fadeIn(Motion.instantSpec()),
                    fadeOut(Motion.instantSpec()),
                )
            } else if (flight != null) {
                pageSlide.shareCover(flight, predictive)
            } else {
                EnterTransition.None togetherWith scaleOut(
                    Motion.readerExitSpec(),
                    targetScale = Motion.READER_OPEN_SCALE,
                    transformOrigin = nav.openOrigin.value,
                )
            }
        }
        NavDisplay.transitionSpec {
            pageSlide.mode = PageSlideMode.None
            val flight = covers.reader?.takeIf { it.window == containerSize }
            if (!animate) {
                ContentTransform(
                    fadeIn(Motion.instantSpec()),
                    fadeOut(Motion.instantSpec()),
                )
            } else if (flight != null) {
                pageSlide.shareCover(flight)
            } else {
                scaleIn(
                    Motion.readerEnterSpec(),
                    initialScale = Motion.READER_OPEN_SCALE,
                    transformOrigin = nav.openOrigin.value,
                ) togetherWith ExitTransition.None
            }
        } +
            NavDisplay.popTransitionSpec { shrinkBack(false) } +
            // 预测性返回也得缩回书位：不显式给，NavDisplay 会退回全局的横向滑动 spec，
            // 于是同一个「关书」动作在按返回键和拖手势下长得不一样。
            NavDisplay.predictivePopTransitionSpec { shrinkBack(true) }
    }

    // 双栏下两端同时可见，书架还会随分栏重排，保持原有列表详情布局。
    val detailMeta = remember(animate, dualPane, containerSize) {
        val panes = NavPaneGroup.BOOKSHELF.detail
        if (!animate || dualPane) return@remember panes
        fun transition(mode: PageSlideMode): ContentTransform {
            val flight = covers.detail?.takeIf {
                it.window == containerSize && (mode == PageSlideMode.Push || it.canReturnFromDetail(covers))
            }
            if (flight != null) return pageSlide.shareCover(flight, mode == PageSlideMode.Predictive)
            pageSlide.mode = mode
            return PageSlideTransform
        }
        panes + NavDisplay.transitionSpec { transition(PageSlideMode.Push) } +
            NavDisplay.popTransitionSpec { transition(PageSlideMode.Pop) } +
            NavDisplay.predictivePopTransitionSpec { transition(PageSlideMode.Predictive) }
    }

    @Composable
    fun FeedbackEntry(route: androidx.navigation3.runtime.NavKey) {
        FeedbackScreen(
            onBack = { nav.back() },
            onOpenHistory = { nav.go(FeedbackHistoryRoute) },
            onOpenDiscussion = { receipt ->
                if (backStack.lastOrNull() == route) {
                    nav.go(FeedbackHistoryRoute)
                    nav.go(FeedbackDiscussionRoute(receipt.issue, receipt.url, receipt.title))
                }
            },
            viewModel = koinViewModel<FeedbackViewModel>(),
            diagnostic = (route as? ImportFeedbackRoute)?.diagnostic,
        )
    }

    NavDisplay(
        backStack = backStack,
        onBack = { nav.back() },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
            rememberPageSlideDecorator(pageSlide, gestures?.collectAsState()),
            remember(covers) {
                NavEntryDecorator<NavKey> { entry ->
                    CompositionLocalProvider(LocalCoverMotion provides covers) {
                        ScreenOverlayHost { entry.Content() }
                    }
                }
            },
        ),
        // 窄屏和书架未开详情时回退单页，既省去分栏计算，也让宽屏书架完整铺满多列封面。
        sceneStrategies = if (useListDetail) listOf(listDetailStrategy) else emptyList(),
        // 前进未收尾就侧滑时，旧页仍在退场。NavDisplay 可能先取侧滑转场再取前进转场，
        // 后一次也要沿用手势方向，否则页面会反向滑动并停在半途。
        transitionSpec = {
            pageSlide.mode =
                if (gestures?.value.backProgress() != null) PageSlideMode.Predictive else PageSlideMode.Push
            PageSlideTransform
        },
        popTransitionSpec = {
            pageSlide.mode = PageSlideMode.Pop
            PageSlideTransform
        },
        // 侧滑时按手势进度 seek，必须是线性的转场才跟手，见 Motion.PREDICTIVE_BACK_MS
        predictivePopTransitionSpec = { _ ->
            pageSlide.mode = PageSlideMode.Predictive
            PageSlideTransform
        },
        entryProvider = entryProvider {
            entry<BookshelfRoute>(metadata = NavPaneGroup.BOOKSHELF.list) {
                val vm = koinViewModel<BookshelfViewModel>()
                // 已在组合里的书架即使被快速进退打断，也不要切换正在取样的图层。
                val openedForPreview = remember {
                    animate && !dualPane && pageSlide.mode == PageSlideMode.Predictive
                }
                BookshelfScreen(
                    onOpenBook = { id, source -> openBookWithTransition(id, source) },
                    onOpenDetail = { id, source ->
                        if (covers.active == null) {
                            covers.detail = if (animate && !dualPane) {
                                covers.capture(id, source, containerSize, toReader = false)
                            } else null
                            nav.go(BookDetailRoute(id))
                        }
                    },
                    onOpenSearch = { nav.go(SearchRoute()) },
                    onOpenSettings = { nav.go(SettingsRoute) },
                    onOpenTagManage = { nav.go(TagManageRoute) },
                    onOpenWebDav = { nav.go(WebDavSettingsRoute) },
                    onOpenDisclaimer = { nav.go(DisclaimerRoute) },
                    onImportFeedback = { diagnostic ->
                        nav.go(diagnostic?.let(::ImportFeedbackRoute) ?: FeedbackRoute)
                    },
                    // 只管宽屏：右栏就在收好的书架旁边，还摊着隐藏书的详情一眼就露了。
                    // 窄屏的详情是整页盖在书架上的，和从隐藏区点开的阅读页一样，读完自己回来
                    onHiddenCollapsed = { ids -> if (dualPane) nav.closeBookDetail(ids) },
                    viewModel = vm,
                    readerOpen = backStack.any { it is ReaderRoute } || covers.active?.toReader == true,
                    detailOpen = backStack.any { it is BookDetailRoute } || covers.active?.toReader == false,
                    sharedViewReaderOpen = sharedViewReaderOpen,
                    openedForPreview = openedForPreview,
                )
                // 由导航层决定何时拦截返回，确认框须在书架的 ScreenOverlayHost 内取样。
                if (showExit) {
                    AppAlertDialog(
                        title = "返回桌面？",
                        text = "返回桌面后，可随时继续阅读。",
                        confirmText = "返回桌面",
                        dismissText = "继续使用",
                        onDismissRequest = { showExit = false },
                        closeOnConfirm = true,
                        onConfirm = { showExit = false; activity?.moveTaskToBack(true) },
                    )
                }
            }
            entry<BookDetailRoute>(metadata = detailMeta) { route ->
                val vm = koinViewModel<BookDetailViewModel> { parametersOf(route.bookId) }
                val flight = covers.detail?.takeIf { it.bookId == route.bookId && !dualPane }
                DisposableEffect(route) {
                    onDispose {
                        if (route !in backStack && covers.detail === flight) {
                            covers.detail = null
                            pageSlide.releaseCover(flight)
                        }
                    }
                }
                CoverTransition(covers, pageSlide, flight) {
                    BookDetailScreen(
                        showBack = !dualPane,
                        autoRead = route.autoRead,
                        onRead = { source, target -> openBookWithTransition(route.bookId, source, target) },
                        onBack = { nav.back() },
                        onOpenTagManage = { nav.go(TagManageRoute) },
                        viewModel = vm,
                    )
                }
            }
            entry<ReaderRoute>(metadata = readerMeta) { route ->
                val vm = route.readerViewModel()
                val flight = covers.reader?.takeIf { it.bookId == route.bookId }
                DisposableEffect(route) {
                    onDispose {
                        if (route !in backStack && covers.reader === flight) {
                            covers.reader = null
                            pageSlide.releaseCover(flight)
                        }
                    }
                }
                CoverTransition(covers, pageSlide, flight, paper = { Color(vm.session.value.settings.theme.background) }) {
                    ReaderOpenCorners(shared = flight != null && pageSlide.cover === flight && flight.window == containerSize) {
                        ReaderScreen(
                            bookId = route.bookId,
                            orientation = readerOrientation,
                            onExit = { nav.back() },
                            onOpenTranslationModels = { nav.go(ReaderTranslationModelsRoute) },
                            viewModel = vm,
                        )
                    }
                }
            }
            entry<ReaderTranslationModelsRoute> {
                TranslationModelsScreen(onBack = { nav.back() })
            }
            entry<SearchRoute> { route ->
                SearchScreen(
                    onBack = { nav.back() },
                    onOpenBook = { bookId, source -> openBookWithTransition(bookId, source) },
                    onOpenPreview = { nav.go(BookPreviewRoute.of(it)) },
                    onOpenSourceManage = { nav.go(SourceManageRoute) },
                    viewModel = koinViewModel<SearchViewModel>(),
                    exploreViewModel = koinViewModel<ExploreViewModel>(),
                    initiallyExplore = route.initiallyExplore,
                )
            }
            entry<BookPreviewRoute> { route ->
                val vm = koinViewModel<BookPreviewViewModel> { parametersOf(route.results) }
                BookPreviewScreen(
                    results = route.results,
                    onRead = { bookId, source -> openBookWithTransition(bookId, source) },
                    onBack = { nav.back() },
                    viewModel = vm,
                )
            }
            // 三级及以上一律 extraPane：二级 detail 被盖住时仍保持组合，返回不用冷启动。
            // 两级都标 detail 的话 scaffold 只渲染最后一个 Detail，被盖住的那层直接卸掉。
            entry<SourceManageRoute>(metadata = NavPaneGroup.SETTINGS.extra) {
                val vm = koinViewModel<SourceManageViewModel>()
                SourceManageScreen(
                    onBack = { nav.back() },
                    onOpen = { nav.go(SourceDetailRoute(it)) },
                    onCreate = { nav.go(SourceWizardRoute) },
                    viewModel = vm,
                    sharedSource = sharedSource.takeIf { backStack.lastOrNull() == SourceManageRoute },
                    onSharedSourceHandled = onSharedSourceHandled,
                )
            }
            entry<SourceWizardRoute>(metadata = NavPaneGroup.SETTINGS.extra) {
                val vm = koinViewModel<com.radium.inkwell.ui.sourcewizard.SourceWizardViewModel>()
                com.radium.inkwell.ui.sourcewizard.SourceWizardScreen(
                    onBack = { nav.back() },
                    // 向导页换成预览页：书源已经存好了，从预览返回该落在书源管理（新书源就在列表里），
                    // 而不是回到一个已经存过的向导 —— 再点一次「保存」就是第二份重复书源
                    onOpenBook = { result ->
                        nav.back()
                        nav.go(BookPreviewRoute.of(listOf(result)))
                    },
                    viewModel = vm,
                )
            }
            entry<SourceDetailRoute>(metadata = NavPaneGroup.SETTINGS.extra) { route ->
                val vm = koinViewModel<SourceDetailViewModel> { parametersOf(route.sourceId) }
                SourceDetailScreen(
                    sourceId = route.sourceId,
                    onBack = { nav.back() },
                    viewModel = vm,
                )
            }
            entry<SettingsRoute>(metadata = settingsListMeta) {
                SettingsScreen(
                    onBack = { nav.back() },
                    onOpenReadingStats = { nav.go(ReadingStatsRoute) },
                    onOpenTagManage = { nav.go(TagManageRoute) },
                    onOpenAppearance = { nav.go(AppearanceSettingsRoute) },
                    onOpenReading = { nav.go(ReadingSettingsRoute) },
                    onOpenTranslationModels = { nav.go(TranslationModelsRoute) },
                    onOpenWebDav = { nav.go(WebDavSettingsRoute) },
                    onOpenAbout = { nav.go(AboutSettingsRoute) },
                )
            }
            entry<TagManageRoute>(metadata = NavPaneGroup.SETTINGS.detail) {
                val vm = koinViewModel<com.radium.inkwell.ui.tags.TagManageViewModel>()
                com.radium.inkwell.ui.tags.TagManageScreen(onBack = { nav.back() }, viewModel = vm)
            }
            entry<ReadingStatsRoute>(metadata = NavPaneGroup.SETTINGS.detail) {
                val vm = koinViewModel<com.radium.inkwell.ui.stats.ReadingStatsViewModel>()
                com.radium.inkwell.ui.stats.ReadingStatsScreen(onBack = { nav.back() }, viewModel = vm)
            }
            entry<AppearanceSettingsRoute>(metadata = NavPaneGroup.SETTINGS.detail) {
                AppearanceSettingsScreen(
                    onBack = { nav.back() },
                    onOpenTheme = { nav.go(ThemeSettingsRoute) },
                )
            }
            entry<ReadingSettingsRoute>(metadata = NavPaneGroup.SETTINGS.detail) {
                ReadingSettingsScreen(
                    onBack = { nav.back() },
                    onOpenSources = { nav.go(SourceManageRoute) },
                    onOpenReplaceRules = { nav.go(ReplaceRuleRoute) },
                )
            }
            entry<TranslationModelsRoute>(metadata = NavPaneGroup.SETTINGS.detail) {
                TranslationModelsScreen(onBack = { nav.back() })
            }
            entry<AboutSettingsRoute>(metadata = NavPaneGroup.SETTINGS.detail) {
                AboutSettingsScreen(
                    onBack = { nav.back() },
                    onOpenFeedback = { nav.go(FeedbackRoute) },
                    onOpenDisclaimer = { nav.go(DisclaimerRoute) },
                    onOpenDeveloper = { nav.go(DeveloperSettingsRoute) },
                )
            }
            entry<ReplaceRuleRoute>(metadata = NavPaneGroup.SETTINGS.extra) {
                val vm = koinViewModel<ReplaceRuleViewModel>()
                ReplaceRuleScreen(onBack = { nav.back() }, viewModel = vm)
            }
            entry<ThemeSettingsRoute>(metadata = NavPaneGroup.SETTINGS.extra) {
                ThemeSettingsScreen(onBack = { nav.back() })
            }
            entry<WebDavSettingsRoute>(metadata = NavPaneGroup.SETTINGS.detail) {
                val vm = koinViewModel<WebDavViewModel>()
                WebDavSettingsScreen(onBack = { nav.back() }, viewModel = vm)
            }
            entry<FeedbackRoute>(metadata = NavPaneGroup.SETTINGS.extra) { FeedbackEntry(it) }
            entry<ImportFeedbackRoute> { FeedbackEntry(it) }
            entry<FeedbackHistoryRoute> {
                val prefs = koinInject<AppPrefs>()
                val receipts by prefs.feedbackReceipts.collectAsStateWithLifecycle(initialValue = emptyList())
                FeedbackHistoryScreen(
                    receipts = receipts,
                    onSelect = { nav.go(FeedbackDiscussionRoute(it.issue, it.url, it.title)) },
                    onBack = { nav.back() },
                )
            }
            entry<FeedbackDiscussionRoute> { route ->
                val prefs = koinInject<AppPrefs>()
                val receiptFlow = remember(prefs, route) { prefs.feedbackReceipt(route.issue, route.url) }
                val savedReceipt by receiptFlow.collectAsStateWithLifecycle(initialValue = null)
                val receipt = savedReceipt ?: FeedbackReceipt(route.issue, route.url, route.title)
                FeedbackDiscussionScreen(
                    receipt = receipt,
                    repo = koinInject<FeedbackRepository>(),
                    recorder = koinInject(),
                    onBack = { nav.back() },
                )
            }
            entry<DisclaimerRoute>(metadata = NavPaneGroup.SETTINGS.extra) {
                com.radium.inkwell.ui.legal.DisclaimerScreen(onBack = { nav.back() })
            }
            entry<DeveloperSettingsRoute>(metadata = NavPaneGroup.SETTINGS.extra) {
                val vm = koinViewModel<com.radium.inkwell.ui.settings.DeveloperViewModel>()
                com.radium.inkwell.ui.settings.DeveloperSettingsScreen(onBack = { nav.back() }, viewModel = vm)
            }
        },
    )
}

/**
 * 分栏元数据按组和角色复用。ListDetailSceneStrategy 的元数据按引用比较，NavEntry 判等又包含它。
 * 若在 entryProvider 里每次新建，侧滑松手出栈后，预览中的书架和重新构建的书架就成了两个场景，
 * 正在滑出的设置页会被提前移除，只剩书架单独回位。
 */
@OptIn(ExperimentalMaterial3AdaptiveApi::class)
internal enum class NavPaneGroup(sceneKey: String, placeholder: String) {
    BOOKSHELF("bookshelf", "选择一本书查看详情"),
    SETTINGS("settings", "选择一项设置");

    val list = ListDetailSceneStrategy.listPane(
        sceneKey = sceneKey,
        detailPlaceholder = { PanePlaceholder(placeholder) },
    )
    val detail = ListDetailSceneStrategy.detailPane(sceneKey = sceneKey)
    val extra = ListDetailSceneStrategy.extraPane(sceneKey = sceneKey)
}

@Composable
private fun PanePlaceholder(text: String) {
    Box(
        Modifier.fillMaxSize().padding(Dimens.screenPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MiuixTheme.textStyles.body1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            textAlign = TextAlign.Center,
        )
    }
}

/** 独立阅读页与主栈共用进程。只让已恢复的页面上报，返回时重新读取当前栈顶。 */
@Composable
internal fun TrackVisibleScreen(backStack: List<NavKey>, host: String) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, backStack, host) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow { backStack.lastOrNull() to backStack.size }.collect { (route, depth) ->
                if (route != null) UsageLog.screenVisible(route.diagnosticName(), depth, host)
            }
        }
    }
}
