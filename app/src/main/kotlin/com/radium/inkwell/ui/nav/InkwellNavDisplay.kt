package com.radium.inkwell.ui.nav

import android.content.Intent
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
import androidx.navigationevent.NavigationEventTransitionState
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
    externalBook: Intent? = null,
    onExternalBookHandled: (Intent) -> Unit = {},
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
    if (externalSourceUrl != null) key(externalSourceUrl) {
        var waitingForEditor by remember { mutableStateOf(false) }
        var acknowledged by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(backStack.lastOrNull()) {
            waitingForEditor = !nav.openSharedSourceWhenReady()
        }
        if (waitingForEditor && !acknowledged) {
            AppAlertDialog(
                title = "收到来源链接",
                text = "退出当前页面后，将继续预览这份来源。",
                confirmText = "稍后导入",
                dismissText = "忽略链接",
                closeOnConfirm = true,
                onConfirm = { acknowledged = true },
                onDismissRequest = { onExternalSourceHandled(externalSourceUrl) },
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

    if (externalBook != null) key(externalBook) {
        ExternalBookImportDialog(
            request = externalBook,
            onDismiss = { onExternalBookHandled(externalBook) },
            onOpen = { id ->
                nav.openOrigin.value = TransformOrigin.Center
                if (backStack.lastOrNull() is ReaderRoute) nav.go(ReaderRoute(id))
                else nav.openBook(id, TransformOrigin.Center)
                onExternalBookHandled(externalBook)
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
    val gestures = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    fun gestureInProgress() =
        gestures?.transitionState?.value is NavigationEventTransitionState.InProgress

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
            rememberPageSlideDecorator(pageSlide),
        ),
        sceneStrategies = listOf(listDetailStrategy),
        // 侧滑手势进行中时，无论 NavDisplay 走到哪个分支都给侧滑转场。
        //
        // 前进转场还没收尾（spatial spring 带回弹，尾巴拖几百毫秒）时就开始侧滑，被退回的那页
        // 还以「退场中」留在 AnimatedContent 里：NavDisplay 先按侧滑取一次转场，紧接着又按「前进」
        // 再取一次 —— 实测是后者生效，于是旧页往左让、底层页把刚才的退场倒着播回来，方向全反，
        // 画面卡在半截直到松手。离上次前进不到半秒的侧滑必中（日志里 9～290ms 全部出错，
        // 790ms 以上全部正常），手快的人进设置就划回来，恰好撞上
        transitionSpec = {
            pageSlide.mode =
                if (gestureInProgress()) PageSlideMode.Predictive else PageSlideMode.Push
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
            entry<BookshelfRoute>(
                metadata = ListDetailSceneStrategy.listPane(
                    sceneKey = NavPaneGroup.BOOKSHELF,
                    detailPlaceholder = { PanePlaceholder("选择一本书查看详情") },
                ),
            ) {
                val vm = koinViewModel<BookshelfViewModel>()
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
                )
            }
            entry<BookDetailRoute>(
                metadata = ListDetailSceneStrategy.detailPane(sceneKey = NavPaneGroup.BOOKSHELF),
            ) { route ->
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
            entry<SourceManageRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                val vm = koinViewModel<SourceManageViewModel>()
                SourceManageScreen(
                    onBack = { nav.back() },
                    onOpen = { nav.go(SourceDetailRoute(it)) },
                    onCreate = { nav.go(SourceWizardRoute) },
                    viewModel = vm,
                    sharedSourceUrl = externalSourceUrl.takeIf { backStack.lastOrNull() == SourceManageRoute },
                    onSharedSourceHandled = onExternalSourceHandled,
                )
            }
            entry<SourceWizardRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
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
            entry<SourceDetailRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.SETTINGS),
            ) { route ->
                val vm = koinViewModel<SourceDetailViewModel> { parametersOf(route.sourceId) }
                SourceDetailScreen(
                    sourceId = route.sourceId,
                    onBack = { nav.back() },
                    viewModel = vm,
                )
            }
            entry<SettingsRoute>(
                metadata = ListDetailSceneStrategy.listPane(
                    sceneKey = NavPaneGroup.SETTINGS,
                    detailPlaceholder = { PanePlaceholder("选择一项设置") },
                ),
            ) {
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
            entry<ReadingStatsRoute>(
                metadata = ListDetailSceneStrategy.detailPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                val vm = koinViewModel<com.radium.inkwell.ui.stats.ReadingStatsViewModel>()
                com.radium.inkwell.ui.stats.ReadingStatsScreen(onBack = { nav.back() }, viewModel = vm)
            }
            entry<AppearanceSettingsRoute>(
                metadata = ListDetailSceneStrategy.detailPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                AppearanceSettingsScreen(
                    onBack = { nav.back() },
                    onOpenTheme = { nav.go(ThemeSettingsRoute) },
                )
            }
            entry<ReadingSettingsRoute>(
                metadata = ListDetailSceneStrategy.detailPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                ReadingSettingsScreen(
                    onBack = { nav.back() },
                    onOpenSources = { nav.go(SourceManageRoute) },
                    onOpenReplaceRules = { nav.go(ReplaceRuleRoute) },
                )
            }
            entry<TranslationModelsRoute>(
                metadata = ListDetailSceneStrategy.detailPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                TranslationModelsScreen(onBack = { nav.back() })
            }
            entry<AboutSettingsRoute>(
                metadata = ListDetailSceneStrategy.detailPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                AboutSettingsScreen(
                    onBack = { nav.back() },
                    onOpenFeedback = { nav.go(FeedbackRoute) },
                    onOpenDisclaimer = { nav.go(DisclaimerRoute) },
                    onOpenDeveloper = { nav.go(DeveloperSettingsRoute) },
                )
            }
            entry<RssSourceRoute>(
                metadata = ListDetailSceneStrategy.detailPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                val vm = koinViewModel<RssSourceViewModel>()
                RssSourceScreen(
                    onBack = { nav.back() },
                    // 点一个源 = 只看它的订阅页（同一个页，chip 停在这个源上）
                    onOpenSource = { nav.go(RssTimelineRoute(it)) },
                    onOpenWebSource = { nav.go(RssWebRoute(it)) },
                    viewModel = vm,
                )
            }
            entry<RssWebRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.SETTINGS),
            ) { route ->
                // 后两个参数是文章的原网页才有的地址、标题，单网页源给空（见 AppModules）
                val vm = koinViewModel<com.radium.inkwell.ui.rss.RssWebViewModel> { parametersOf(route.sourceId, "", "") }
                com.radium.inkwell.ui.rss.RssWebScreen(onBack = { nav.back() }, viewModel = vm)
            }
            // 订阅自己一组（NavPaneGroup.RSS）：宽屏下订阅页在左、文章在右，原网页再叠一栏。
            // 不挂在设置树里 —— 书架顶栏直接进，手机上返回回书架，不经过设置页
            entry<RssTimelineRoute>(
                metadata = ListDetailSceneStrategy.listPane(
                    sceneKey = NavPaneGroup.RSS,
                    detailPlaceholder = { PanePlaceholder("选一篇文章") },
                ),
            ) { route ->
                val vm = koinViewModel<RssTimelineViewModel> { parametersOf(route.sourceId) }
                RssTimelineScreen(
                    onBack = { nav.back() },
                    // 从订阅源页点进来的，再点「订阅源」是回去，不是再叠一层
                    onOpenSources = { nav.goOrPop(RssSourceRoute) },
                    onOpenArticle = { nav.go(RssArticleRoute.of(it)) },
                    viewModel = vm,
                )
            }
            entry<RssArticleRoute>(
                metadata = ListDetailSceneStrategy.detailPane(sceneKey = NavPaneGroup.RSS),
            ) { route ->
                val vm = koinViewModel<RssArticleViewModel> { parametersOf(route.args) }
                val args = route.args
                RssArticleScreen(
                    args = args,
                    onBack = { nav.back() },
                    onOpenWebPage = { url, title -> nav.go(RssArticleWebRoute(args.sourceId, url, title)) },
                    viewModel = vm,
                )
            }
            entry<RssArticleWebRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.RSS),
            ) { route ->
                val vm = koinViewModel<com.radium.inkwell.ui.rss.RssWebViewModel> {
                    parametersOf(route.sourceId, route.url, route.title)
                }
                com.radium.inkwell.ui.rss.RssWebScreen(onBack = { nav.back() }, viewModel = vm)
            }
            entry<ReplaceRuleRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                val vm = koinViewModel<ReplaceRuleViewModel>()
                ReplaceRuleScreen(onBack = { nav.back() }, viewModel = vm)
            }
            entry<ThemeSettingsRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                ThemeSettingsScreen(onBack = { nav.back() })
            }
            entry<WebDavSettingsRoute>(
                metadata = ListDetailSceneStrategy.detailPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                val vm = koinViewModel<WebDavViewModel>()
                WebDavSettingsScreen(onBack = { nav.back() }, viewModel = vm)
            }
            entry<FeedbackRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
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
            entry<DisclaimerRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                com.radium.inkwell.ui.legal.DisclaimerScreen(onBack = { nav.back() })
            }
            entry<DeveloperSettingsRoute>(
                metadata = ListDetailSceneStrategy.extraPane(sceneKey = NavPaneGroup.SETTINGS),
            ) {
                val vm = koinViewModel<com.radium.inkwell.ui.settings.DeveloperViewModel>()
                com.radium.inkwell.ui.settings.DeveloperSettingsScreen(onBack = { nav.back() }, viewModel = vm)
            }
        },
    )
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
