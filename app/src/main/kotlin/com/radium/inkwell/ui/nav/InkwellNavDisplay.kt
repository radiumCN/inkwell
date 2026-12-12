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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.koin.compose.koinInject
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.FeedbackReceipt
import com.radium.inkwell.data.repo.FeedbackRepository
import com.radium.inkwell.ui.components.AppAlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import com.radium.inkwell.util.UsageLog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import com.radium.inkwell.ui.bookshelf.BookshelfScreen
import com.radium.inkwell.ui.bookshelf.BookshelfViewModel
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.Motion
import com.radium.inkwell.ui.components.animationsEnabled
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
import com.radium.inkwell.ui.reader.ReaderScreen
import com.radium.inkwell.ui.reader.ReaderSpeechService
import com.radium.inkwell.ui.reader.ReaderViewModel
import com.radium.inkwell.ui.reader.rememberReaderOrientation
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.ui.replace.ReplaceRuleScreen
import com.radium.inkwell.ui.replace.ReplaceRuleViewModel
import com.radium.inkwell.ui.rss.RssArticleScreen
import com.radium.inkwell.ui.rss.RssArticleViewModel
import com.radium.inkwell.ui.rss.RssTimelineScreen
import com.radium.inkwell.ui.rss.RssTimelineViewModel
import com.radium.inkwell.ui.rss.RssSourceScreen
import com.radium.inkwell.ui.rss.RssSourceViewModel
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
) {
    val backStack = rememberNavBackStack(BookshelfRoute)
    val readerOrientation = rememberReaderOrientation(reading = backStack.lastOrNull() is ReaderRoute)
    val nav = remember(backStack) {
        backStack.migrateExploreRoute()
        InkwellNavigator(backStack)
    }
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
                ReaderSpeechService.playingBookId() == book.id && backStack.lastOrNull() != ReaderRoute(book.id)
            ) {
                nav.openOrigin.value = TransformOrigin.Center
                nav.go(ReaderRoute(book.id))
            }
            onPlayingBookOpened()
        }
    }
    LaunchedEffect(backStack) {
        snapshotFlow { backStack.lastOrNull() }.collect { route ->
            UsageLog.screenVisible(route.diagnosticName(), backStack.size)
        }
    }

    val confirmExit = koinInject<AppPrefs>().confirmExitState.collectAsStateWithLifecycle().value ?: false
    val activity = LocalActivity.current
    var showExit by remember { mutableStateOf(false) }
    BackHandler(confirmExit && backStack.size == 1 && backStack.lastOrNull() == BookshelfRoute) { showExit = true }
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

    if (externalFile != null && sourceFile == null) key(externalFile) {
        ExternalFileImport(
            request = externalFile,
            onSource = { sourceFile = it },
            onDismiss = { onExternalFileHandled(externalFile) },
            onOpen = { id ->
                nav.openOrigin.value = TransformOrigin.Center
                if (backStack.lastOrNull() is ReaderRoute) nav.go(ReaderRoute(id))
                else nav.openBook(id, TransformOrigin.Center)
                onExternalFileHandled(externalFile)
            },
        )
    }

    val containerSize = LocalWindowInfo.current.containerSize
    LaunchedEffect(containerSize) { nav.openOrigin.value = TransformOrigin.Center }

    // 页面 / 阅读器 tween 由 MotionDurationScale 乘倍率；这里只区分「关动画 → 瞬间」。
    val animate = animationsEnabled()
    val windowAdaptiveInfo = currentWindowAdaptiveInfoV2()
    val directive = remember(windowAdaptiveInfo) {
        calculatePaneScaffoldDirective(windowAdaptiveInfo)
            .copy(horizontalPartitionSpacerSize = 0.dp)
    }
    val listDetailStrategy = rememberListDetailSceneStrategy<NavKey>(
        directive = directive,
        // PopLatest：一次只退一格。默认的 PopUntilScaffoldValueChange 在「两级都是 detail、
        // 布局不变」时会跨层；三级改成 extraPane 后布局会变，但四级叠在三级上（两个 extra）
        // 时布局又不变，所以仍然必须 PopLatest，不能靠布局变化来决定退几格。
        backNavigationBehavior = BackNavigationBehavior.PopLatest,
    )
    val dualPane = directive.maxHorizontalPartitions > 1
    // 进设置树时垫不垫设置列表看它（见 ensureSettingsList）：窄屏不垫，返回直接回到来的那页
    LaunchedEffect(nav, dualPane) { nav.dualPane = dualPane }

    // 整页横滑：NavDisplay 只拿到「没有内置效果」的转场，位移在页面装饰器里做（见 PageSlide.kt）。
    // 各个 transitionSpec 只负责记下这次是哪种转场。
    val pageSlide = remember { PageSlideState() }
    // 侧滑手势是否正在进行。只读 dispatcher 的状态流，不注册处理者，不改变手势归谁。
    val gestures = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher?.transitionState

    val readerMeta = remember(animate, nav) {
        val shrinkBack = {
            pageSlide.mode = PageSlideMode.None
            if (!animate) {
                ContentTransform(
                    fadeIn(Motion.instantSpec()),
                    fadeOut(Motion.instantSpec()),
                )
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
            if (!animate) {
                ContentTransform(
                    fadeIn(Motion.instantSpec()),
                    fadeOut(Motion.instantSpec()),
                )
            } else {
                scaleIn(
                    Motion.readerEnterSpec(),
                    initialScale = Motion.READER_OPEN_SCALE,
                    transformOrigin = nav.openOrigin.value,
                ) togetherWith ExitTransition.None
            }
        } +
            NavDisplay.popTransitionSpec { shrinkBack() } +
            // 预测性返回也得缩回书位：不显式给，NavDisplay 会退回全局的横向滑动 spec，
            // 于是同一个「关书」动作在按返回键和拖手势下长得不一样。
            NavDisplay.predictivePopTransitionSpec { shrinkBack() }
    }

    NavDisplay(
        backStack = backStack,
        onBack = { nav.back() },
        entryDecorators = listOf(
            rememberSaveableStateHolderNavEntryDecorator(),
            rememberViewModelStoreNavEntryDecorator(),
            rememberPageSlideDecorator(pageSlide, gestures?.collectAsState()),
        ),
        // 窄屏的分栏策略最终也会回退到单页，直接用默认单页，省去构造预览时的分栏计算。
        sceneStrategies = if (dualPane) listOf(listDetailStrategy) else emptyList(),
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
                    onOpenBook = { id, origin -> nav.openBook(id, origin) },
                    onOpenDetail = { nav.go(BookDetailRoute(it)) },
                    onOpenSearch = { nav.go(SearchRoute()) },
                    onOpenRss = { nav.go(RssTimelineRoute()) },
                    onOpenSettings = { nav.go(SettingsRoute) },
                    onOpenWebDav = { nav.go(WebDavSettingsRoute) },
                    onOpenDisclaimer = { nav.go(DisclaimerRoute) },
                    // 只管宽屏：右栏就在收好的书架旁边，还摊着隐藏书的详情一眼就露了。
                    // 窄屏的详情是整页盖在书架上的，和从隐藏区点开的阅读页一样，读完自己回来
                    onHiddenCollapsed = { ids -> if (dualPane) nav.closeBookDetail(ids) },
                    viewModel = vm,
                    readerOpen = backStack.any { it is ReaderRoute },
                    openedForPreview = openedForPreview,
                )
            }
            entry<BookDetailRoute>(metadata = NavPaneGroup.BOOKSHELF.detail) { route ->
                val vm = koinViewModel<BookDetailViewModel> { parametersOf(route.bookId) }
                BookDetailScreen(
                    showBack = !dualPane,
                    onRead = { nav.openBook(route.bookId, TransformOrigin.Center) },
                    onBack = { nav.back() },
                    viewModel = vm,
                )
            }
            entry<ReaderRoute>(metadata = readerMeta) { route ->
                val vm = koinViewModel<ReaderViewModel> { parametersOf(route.bookId) }
                // 开合缩放时整页裁成屏幕的圆角，不然缩着的那一下是个直角矩形
                ReaderOpenCorners {
                    ReaderScreen(
                        bookId = route.bookId,
                        orientation = readerOrientation,
                        onExit = { nav.back() },
                        onOpenTranslationModels = { nav.go(ReaderTranslationModelsRoute) },
                        viewModel = vm,
                    )
                }
            }
            entry<ReaderTranslationModelsRoute> {
                TranslationModelsScreen(onBack = { nav.back() })
            }
            entry<SearchRoute> { route ->
                SearchScreen(
                    onBack = { nav.back() },
                    onOpenBook = { nav.openBook(it, TransformOrigin.Center) },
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
                    onRead = { nav.openBook(it, TransformOrigin.Center) },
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
            entry<SettingsRoute>(metadata = NavPaneGroup.SETTINGS.list) {
                SettingsScreen(
                    onBack = { nav.back() },
                    onOpenReadingStats = { nav.go(ReadingStatsRoute) },
                    onOpenAppearance = { nav.go(AppearanceSettingsRoute) },
                    onOpenReading = { nav.go(ReadingSettingsRoute) },
                    onOpenTranslationModels = { nav.go(TranslationModelsRoute) },
                    onOpenRss = { nav.go(RssSourceRoute) },
                    onOpenWebDav = { nav.go(WebDavSettingsRoute) },
                    onOpenAbout = { nav.go(AboutSettingsRoute) },
                )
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
            entry<RssSourceRoute>(metadata = NavPaneGroup.SETTINGS.detail) {
                val vm = koinViewModel<RssSourceViewModel>()
                RssSourceScreen(
                    onBack = { nav.back() },
                    // 点一个源 = 只看它的订阅页（同一个页，chip 停在这个源上）
                    onOpenSource = { nav.go(RssTimelineRoute(it)) },
                    onOpenWebSource = { nav.go(RssWebRoute(it)) },
                    viewModel = vm,
                )
            }
            entry<RssWebRoute>(metadata = NavPaneGroup.SETTINGS.extra) { route ->
                // 后两个参数是文章的原网页才有的地址、标题，单网页源给空（见 AppModules）
                val vm = koinViewModel<com.radium.inkwell.ui.rss.RssWebViewModel> { parametersOf(route.sourceId, "", "") }
                com.radium.inkwell.ui.rss.RssWebScreen(onBack = { nav.back() }, viewModel = vm)
            }
            // 订阅自己一组（NavPaneGroup.RSS）：宽屏下订阅页在左、文章在右，原网页再叠一栏。
            // 不挂在设置树里 —— 书架顶栏直接进，手机上返回回书架，不经过设置页
            entry<RssTimelineRoute>(metadata = NavPaneGroup.RSS.list) { route ->
                val vm = koinViewModel<RssTimelineViewModel> { parametersOf(route.sourceId) }
                RssTimelineScreen(
                    onBack = { nav.back() },
                    // 从订阅源页点进来的，再点「订阅源」是回去，不是再叠一层
                    onOpenSources = { nav.goOrPop(RssSourceRoute) },
                    onOpenArticle = { nav.go(RssArticleRoute.of(it)) },
                    viewModel = vm,
                )
            }
            entry<RssArticleRoute>(metadata = NavPaneGroup.RSS.detail) { route ->
                val vm = koinViewModel<RssArticleViewModel> { parametersOf(route.args) }
                val args = route.args
                RssArticleScreen(
                    args = args,
                    onBack = { nav.back() },
                    onOpenWebPage = { url, title -> nav.go(RssArticleWebRoute(args.sourceId, url, title)) },
                    viewModel = vm,
                )
            }
            entry<RssArticleWebRoute>(metadata = NavPaneGroup.RSS.extra) { route ->
                val vm = koinViewModel<com.radium.inkwell.ui.rss.RssWebViewModel> {
                    parametersOf(route.sourceId, route.url, route.title)
                }
                com.radium.inkwell.ui.rss.RssWebScreen(onBack = { nav.back() }, viewModel = vm)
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
            entry<FeedbackRoute>(metadata = NavPaneGroup.SETTINGS.extra) {
                val vm = koinViewModel<FeedbackViewModel>()
                FeedbackScreen(
                    onBack = { nav.back() },
                    onOpenHistory = { nav.go(FeedbackHistoryRoute) },
                    onOpenDiscussion = { receipt ->
                        if (backStack.lastOrNull() == FeedbackRoute) {
                            nav.go(FeedbackHistoryRoute)
                            nav.go(FeedbackDiscussionRoute(receipt.issue, receipt.url, receipt.title))
                        }
                    },
                    viewModel = vm,
                )
            }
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
    SETTINGS("settings", "选择一项设置"),
    RSS("rss", "选一篇文章");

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
