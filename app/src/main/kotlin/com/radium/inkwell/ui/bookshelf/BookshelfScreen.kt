package com.radium.inkwell.ui.bookshelf

import android.os.SystemClock
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.data.repo.MAX_LOCAL_SERIES_VOLUMES
import com.radium.inkwell.data.repo.isLocalOriginal
import androidx.compose.ui.semantics.stateDescription
import org.koin.compose.koinInject
import com.radium.inkwell.update.UpdateNotifier
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.polls.ReaderPollHost
import com.radium.inkwell.ui.polls.ReaderPollViewModel
import org.koin.compose.viewmodel.koinViewModel
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.onSizeChanged
import com.radium.inkwell.data.db.entity.formatBookRating
import com.radium.inkwell.ui.polls.ReaderPollToolbarButton
import com.radium.inkwell.ui.components.BadgeDot
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.groupPosition
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.onFloatingToolbarHeightChanged
import com.radium.inkwell.ui.components.pageScroll
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import com.radium.inkwell.core.model.BookTagFilter
import com.radium.inkwell.core.model.TagFilterState
import com.radium.inkwell.ui.components.AppFilterChip
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.InteractivePill
import com.radium.inkwell.ui.components.FloatingGlassBar
import com.radium.inkwell.ui.components.isDarkTheme
import com.radium.inkwell.ui.tags.VisibleTagItem
import com.radium.inkwell.ui.tags.VisibleTagSnapshot
import com.radium.inkwell.ui.tags.rememberTagChipPalette
import top.yukonga.miuix.kmp.basic.VerticalDivider
import top.yukonga.miuix.kmp.squircle.squircleClip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.state.ToggleableState
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.AppToolbar
import com.radium.inkwell.ui.components.SelectionToolbar
import com.radium.inkwell.ui.components.rememberSelectionMode
import com.radium.inkwell.ui.components.ToolbarTitle
import com.radium.inkwell.ui.components.settingGroupItemCorners
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.radium.inkwell.ui.components.ChipRow
import com.radium.inkwell.data.db.entity.ShelfGroups
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.animationsEnabled
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.ReadableWidthBox
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.WindowTier
import com.radium.inkwell.ui.components.rememberAppWindowLayout
import com.radium.inkwell.ui.components.settingsPageColor
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import com.radium.inkwell.ui.nav.BookLaunchSource
import com.radium.inkwell.ui.nav.CoverAnchor
import com.radium.inkwell.ui.nav.CoverSlot
import com.radium.inkwell.ui.nav.rememberCoverAnchor
import com.radium.inkwell.ui.nav.SharedViewReaderBridge
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.radium.inkwell.util.BiometricAuth
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import com.radium.inkwell.data.repo.ImportDiagnostic
import top.yukonga.miuix.kmp.basic.SnackbarDuration
import top.yukonga.miuix.kmp.basic.SnackbarResult
import com.radium.inkwell.ui.components.Motion
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.repo.localBookMimeTypes
import com.radium.inkwell.ui.components.BatchAction
import com.radium.inkwell.ui.components.BatchActionBar
import com.radium.inkwell.ui.components.BookCover
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.reader.ReaderSpeechService
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import top.yukonga.miuix.kmp.basic.Badge
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.radium.inkwell.ui.components.sinkOnPress
/**
 * 把封面在窗口里的位置换算成整屏的比例坐标，作为进书放大动画的原点 ——
 * 点哪本书，阅读页就从哪本书那儿长出来。位置未知（书还没测量 / 窗口尺寸为 0）就退回中心。
 */
/**
 * 封面在布局里的位置句柄；点开书时才换算成窗口坐标（进书从这本书所在的位置展开）。
 *
 * 从前用 onGloballyPositioned 每次都算 boundsInWindow() 再写进 State：书架一滑，每个可见封面每帧都算一遍坐标、
 * 写一次快照 —— 而这个值只在点击那一下才用得到。LayoutCoordinates 是活的，点击时算出来就是当下的位置；
 * 这里存的是普通引用不是 State，滑动时写它不触发任何重组。
 */
/** 「继续阅读」卡片在 Lazy 列表里的 key。书的 key 是 UUID，撞不上 */
private const val CONTINUE_READING_KEY = "continue-reading"
private const val DUPLICATE_HINT_KEY = "duplicate-hint"

private data class ShelfMenuTarget(val book: BookEntity, val source: BookLaunchSource)

@Composable
fun BookshelfScreen(
    onOpenBook: (String, BookLaunchSource) -> Unit,
    onOpenDetail: (String, BookLaunchSource) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTagManage: () -> Unit,
    /** 欢迎页的「从 WebDAV 恢复」与「用户协议」 */
    onOpenWebDav: () -> Unit,
    onOpenDisclaimer: () -> Unit,
    onImportFeedback: (ImportDiagnostic?) -> Unit,
    /**
     * 隐藏区收起了（✕、长按收摊、切后台自动收起都算），带上此刻隐藏的书 id。
     * 宽屏右栏若正开着其中一本的详情，由导航层关掉 —— 书架这一栏管不到旁边那一栏。
     */
    onHiddenCollapsed: (hiddenIds: Set<String>) -> Unit,
    viewModel: BookshelfViewModel,
    /** 返回栈里还有没有单 Activity 阅读页。从这里开的书，读完退回来、退出动画播完，书架才放开冻住的顺序 */
    readerOpen: Boolean = false,
    /** 是否正有 SharedView Kit 独立阅读窗口打开或播放返回动画；其返回回调已精准对齐动画结束。 */
    sharedViewReaderOpen: Boolean = false,
    /** 从详情再去阅读时，保留书架上的封面位置，直至详情退场。 */
    detailOpen: Boolean = false,
    /** 这次书架是侧滑返回时新建的预览页。 */
    openedForPreview: Boolean = false,
) {
    val openedAt = remember { SystemClock.elapsedRealtime() }
    val snapshot by viewModel.content.collectAsStateWithLifecycle()
    val allBooks = snapshot?.allBooks.orEmpty()
    val booksInGroup = snapshot?.booksInGroup.orEmpty()
    val books = snapshot?.books.orEmpty()
    val groups = snapshot?.groups.orEmpty()
    val group = snapshot?.group
    val tagFilter = snapshot?.tagFilter ?: BookTagFilter.EMPTY
    val tagSnapshot = snapshot?.tagSnapshot ?: VisibleTagSnapshot.EMPTY
    val onboarded by viewModel.onboarded.collectAsStateWithLifecycle()
    val savedLayout by viewModel.layout.collectAsStateWithLifecycle()
    val savedColumns by viewModel.columns.collectAsStateWithLifecycle()
    val savedListShowCover by viewModel.listShowCover.collectAsStateWithLifecycle()
    val savedSort by viewModel.sort.collectAsStateWithLifecycle()
    val savedSortAscending by viewModel.sortAscending.collectAsStateWithLifecycle()
    val savedShowSortEntry by viewModel.showSortEntry.collectAsStateWithLifecycle()
    val layout = savedLayout ?: BookshelfLayout.GRID
    val columns = savedColumns ?: ShelfColumns.DEFAULT
    val listShowCover = savedListShowCover ?: true
    val shelfSort = savedSort ?: BookshelfSort.RECENT_READ
    val shelfSortAscending = savedSortAscending ?: shelfSort.defaultAscending
    val showSortEntry = savedShowSortEntry ?: true
    var showSortMenu by remember { mutableStateOf(false) }
    LaunchedEffect(showSortEntry) {
        if (!showSortEntry) showSortMenu = false
    }
    val shelfReady = snapshot?.let {
        when {
            it.allBooks.isEmpty() -> onboarded != null
            it.allHidden -> true
            else -> savedLayout != null && (layout == BookshelfLayout.LIST || savedColumns != null)
        }
    } == true
    // 首批书、筛选和布局已就绪，等 Compose 画到这一帧再报充分绘制。
    ReportDrawnWhen { shelfReady }
    if (shelfReady) LaunchedEffect(Unit) {
        UsageLog.event(
            "bookshelf.ready", "layout" to layout.name,
            "duration_ms" to SystemClock.elapsedRealtime() - openedAt,
        )
    }
    // 阅读页退干净了再放开视觉快照（见 BookshelfViewModel.frozenShelf）：退出动画是缩回这本书原来的位置，
    // 放早了它已经跑到第一格。
    // - 单 Activity 路径：返回栈在转场开始时就去掉了阅读页，需等过 READER_EXIT_MS + PREDICTIVE_BACK_MS；
    // - SharedView Kit 路径：sharedViewReaderOpen 已等到 onAnimationEnd(ANIM_MODE_BACK) 且代理 View 完成交接
    //   才变 false，可直接放开顺序，不再叠加多余停顿。
    val windowLayout = rememberAppWindowLayout()
    // 双栏下书架仍可筛选和排序，不能因右侧详情一直开着就把左侧列表冻结。
    val keepShelfOrder = readerOpen || sharedViewReaderOpen || (detailOpen && !windowLayout.prefersDualPane)
    var lastOpenedViaSharedView by remember { mutableStateOf(false) }
    LaunchedEffect(readerOpen, sharedViewReaderOpen) {
        if (sharedViewReaderOpen) lastOpenedViaSharedView = true
        else if (readerOpen) lastOpenedViaSharedView = false
    }
    LaunchedEffect(keepShelfOrder) {
        if (!keepShelfOrder) {
            if (!lastOpenedViaSharedView) {
                delay((Motion.READER_EXIT_MS + Motion.PREDICTIVE_BACK_MS).toLong())
            }
            viewModel.releaseShelfOrder()
        }
    }
    val hiddenAnchor by SharedViewReaderBridge.hiddenAnchor.collectAsStateWithLifecycle()
    // 换算进书展开原点与 SharedView Kit 圆角（px）用
    val windowSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val coverCornerPx = with(density) { AppShapes.radiusSmall.toPx() }
    val speechCoverCornerPx = with(density) { (Dimens.barButton / 2).toPx() }
    val titleLines = with(density) {
        if (fontScale > 1f || columns > ShelfColumns.DEFAULT || windowSize.width.toDp() < 360.dp) 2 else 1
    }
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val showHidden by viewModel.showHidden.collectAsState()
    val selectedBooks = remember(books, selected, showHidden) {
        snapshot?.selectedBooks(selected, showHidden).orEmpty()
    }
    // 隐藏区刚收起时，旧快照里的隐藏书不参与全选计数。
    val selectableCount = if (!showHidden && snapshot?.containsHiddenBooks == true) books.count { !it.hidden } else books.size
    val selection = rememberSelectionMode(
        hasSelection = selectedBooks.isNotEmpty(),
        hasItems = selectableCount > 0,
        clearSelection = viewModel::clearSelection,
    )
    val selectionMode = selection.active
    val canCreateSeries = selectedBooks.size == selected.size &&
        selectedBooks.size in 2..MAX_LOCAL_SERIES_VOLUMES &&
        selectedBooks.all { it.isLocalOriginal() && it.localPath != null }
    // 选择失效后丢弃旧弹窗，不能让下一次多选接着上一次的合订草稿或移出确认。
    var showSeriesEditor by remember(showHidden, selected) { mutableStateOf(false) }
    val creatingSeries by viewModel.creatingSeries.collectAsStateWithLifecycle()
    if (showSeriesEditor && canCreateSeries) {
        SeriesEditorDialog(
            initialTitle = "",
            initialVolumes = selectedBooks.sortedBy { it.displayTitle }.map { SeriesEditorVolume(it.id, it.displayTitle) },
            creating = true,
            saving = creatingSeries,
            onDismiss = { showSeriesEditor = false },
            onSave = { title, ids -> viewModel.createSeries(title, ids) { showSeriesEditor = false } },
        )
    }
    var floatingToolbarHeight by remember { mutableStateOf(0.dp) }
    var actionTarget by remember { mutableStateOf<ShelfMenuTarget?>(null) }
    var deleteTarget by remember { mutableStateOf<BookEntity?>(null) }
    // 切后台也接收隐藏区的收起。即使只编辑公开书，草稿也可能勾过私密组，
    // 两种分组面板都要在收起的同一帧退出组合，连同草稿一起丢弃。
    var groupTarget by remember(showHidden) { mutableStateOf<BookEntity?>(null) }
    var showGroupAssign by remember(showHidden) { mutableStateOf(false) }
    var tagTarget by remember(showHidden) { mutableStateOf<BookEntity?>(null) }
    var showTagAssign by remember(showHidden) { mutableStateOf(false) }
    var showTagFilter by remember(showHidden) { mutableStateOf(false) }
    var confirmBatchDelete by remember(showHidden, selected) { mutableStateOf(false) }
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    val folderImport by viewModel.folderImport.collectAsStateWithLifecycle()
    val watchedFolders by viewModel.watchedFolders.collectAsStateWithLifecycle()
    val scanningFolders by viewModel.scanningFolders.collectAsStateWithLifecycle()
    var showWatchedFolders by remember { mutableStateOf(false) }
    var showUpdateSources by remember { mutableStateOf(false) }
    val snackbar = rememberAppSnackbarHostState()
    CollectMessages(viewModel.messages, snackbar)
    val review = viewModel.importReview
    val lastFailure by review.latest.collectAsStateWithLifecycle()
    val importDetails by review.review.collectAsStateWithLifecycle()
    LaunchedEffect(review, snackbar) {
        review.notices.collectLatest { notice ->
            val report = notice.report ?: return@collectLatest
            if (snackbar.showSnackbar(notice.message, "查看明细", duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                review.open(report)
            }
        }
    }
    val requireAuth by viewModel.hiddenRequireAuth.collectAsStateWithLifecycle()
    val refreshing by viewModel.refreshing.collectAsStateWithLifecycle()
    val duplicateHint by viewModel.duplicateHint.collectAsStateWithLifecycle()
    /** 整理重复的书的面板开着 */
    var showDedup by remember { mutableStateOf(false) }
    // 有没看过的新版本：设置齿轮上亮红点（见 UpdateNotifier）
    val updateBadge by koinInject<UpdateNotifier>().badge.collectAsStateWithLifecycle()
    val refreshProgress by viewModel.refreshProgress.collectAsStateWithLifecycle()
    val activity = LocalActivity.current as? androidx.fragment.app.FragmentActivity
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    // 捏合手势的 pointerInput 不以本数为 key（换一档不该把正在捏的这一手拆掉），每次起手读最新的
    val currentColumns = rememberUpdatedState(columns)

    // 滚动状态提到这里，展开隐藏区时要能把它拨回顶部（见下面的 LaunchedEffect）
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()

    /**
     * 展开隐藏区后，等「并进了隐藏书」的那份列表到了再回到顶部。
     *
     * 隐藏的书按「最近阅读」插回原位，常常就插在第一本前面。Lazy 列表按 key 锚定首个可见项：
     * 它让原来那本书原地不动，新冒出来的几本全落在视口上方 —— 看起来像什么都没发生，
     * 得手动往上滑才看得见。不能在展开那一刻就回顶：那时列表还是旧的，等新书插进来又被锚定挤到上面去。
     * 用 requestScrollToItem：它在下一次测量生效，正好与这次数据变化同一帧。
     */
    var scrollTopOnReveal by remember { mutableStateOf(false) }
    LaunchedEffect(scrollTopOnReveal, books) {
        if (scrollTopOnReveal && books.any { it.hidden }) {
            if (layout == BookshelfLayout.GRID) gridState.requestScrollToItem(0)
            else listState.requestScrollToItem(0)
            scrollTopOnReveal = false
        }
    }
    // 新列表还没到就又收起了：别把这次回顶留到下一回
    LaunchedEffect(showHidden) { if (!showHidden) scrollTopOnReveal = false }

    /**
     * 换了分组就回到顶上。从前停在「全部」的第 20 排切到只有 10 本的分组，人会被夹在列表末尾，
     * 或停在锚定的那本书附近。
     *
     * 等新分组的列表到了再滚（最多等一会儿）：先滚的话列表随后按旧的锚点 key 又跳到别处。
     * 「旧列表」得在**点下 chip 的那一刻**记（[groupSwitchFrom]）：到了 effect 里再取，新分组和新列表
     * 往往已经同一帧到了，就会傻等一个永远不来的「下一份」，每次切分组都白等满超时。
     * 只由点击触发：从别的页面返回、分组被删后自动退回「全部」，都不该把人拽回顶部。
     */
    var groupSwitchFrom by remember { mutableStateOf<List<BookEntity>?>(null) }
    LaunchedEffect(groupSwitchFrom) {
        val from = groupSwitchFrom ?: return@LaunchedEffect
        withTimeoutOrNull(GROUP_SWITCH_WAIT_MS) { snapshotFlow { snapshot?.books.orEmpty() }.first { it !== from } }
        if (layout == BookshelfLayout.GRID) gridState.requestScrollToItem(0)
        else listState.requestScrollToItem(0)
        groupSwitchFrom = null
    }

    fun openHidden() {
        if (viewModel.openHiddenPanel()) scrollTopOnReveal = true
    }

    /**
     * 展开隐藏书籍。开了验证就先过一遍系统的指纹/面容/设备密码。
     * 收起不需要验证 —— 关灯不用钥匙。
     *
     * 设备上已经没有任何锁屏（用户在系统设置里删了密码）时**不验证、直接放行**并说明原因：
     * 那种状态下 authenticate 每次都失败，而关掉「展开需验证」的开关就长在隐藏区里 ——
     * 进不去就关不掉，书被永久锁在外面。这把锁本就没有找回途径（见 AppPrefs.hiddenRequireAuth），
     * 宁可放行，也不能把人关在自己的书外面。
     */
    fun revealHidden() {
        // 未读到偏好时忽略本次长按，不在偏好到达后补开隐藏区或弹验证。
        val locked = requireAuth ?: return
        if (!locked) {
            openHidden()
            return
        }
        if (activity == null) return
        if (!BiometricAuth.isAvailable(context)) {
            openHidden()
            viewModel.messages.emit("这台设备没有设置锁屏，已跳过验证。不需要这把锁的话，可以在下方关掉它")
            return
        }
        scope.launch {
            when (val r = BiometricAuth.authenticate(activity, "查看隐藏的书")) {
                BiometricAuth.Result.Success -> openHidden()
                // 用户自己按了取消，别再弹个错误教育他
                BiometricAuth.Result.Cancelled -> Unit
                is BiometricAuth.Result.Failed -> viewModel.messages.emit("验证失败: ${r.message}")
            }
        }
    }

    // 隐藏区收起时（✕、长按收摊、切后台自动收起），还开着的长按菜单 / 删除弹窗若指着一本
    // 隐藏书，一并关掉 —— 否则切回来书架已经收好，菜单 / 弹窗上却还摊着那本隐藏书的书名。
    // 宽屏右栏的详情交给导航层（onHiddenCollapsed）。只认「开 → 收」这一下：进页时本来就是收着的，
    // 那时去动导航栈，正赶上侧滑返回的话会把栈多弹一层。
    val currentOnHiddenCollapsed by rememberUpdatedState(onHiddenCollapsed)
    var wasShowingHidden by remember { mutableStateOf(showHidden) }
    LaunchedEffect(showHidden) {
        if (wasShowingHidden && !showHidden) {
            if (actionTarget?.book?.hidden == true) actionTarget = null
            if (deleteTarget?.hidden == true) deleteTarget = null
            // 整理面板开着时可能正摊着隐藏的书（「包含隐藏的书」）：同菜单、弹窗一起收
            showDedup = false
            currentOnHiddenCollapsed(allBooks.filter { it.hidden }.mapTo(HashSet()) { it.id })
        }
        wasShowingHidden = showHidden
    }

    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris -> viewModel.importBooks(uris) }
    val reselect = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), review::reselected)
    val folderLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri -> uri?.let(viewModel::scanFolder) }
    val updates = viewModel.localUpdates
    val updateFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) updates.checkFiles(uris)
    }
    val updateFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(updates::checkFolder)
    }

    val migration = viewModel.migration
    val migrationState by migration.state.collectAsStateWithLifecycle()
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(migration::open)
    }
    val originalBooks = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let(migration::folder)
    }

    fun launchImport() {
        importLauncher.launch(localBookMimeTypes())
    }

    // 「导入本地书」弹出的「选文件 / 选文件夹」挂在哪个按钮上：顶栏「＋」、空书架的按钮、欢迎页那一行。
    // 记一个位置而不是一个开关 —— 空书架时顶栏的「＋」也在，一个开关会让两处同时弹出来
    var importMenuAt by remember { mutableStateOf<ImportMenuAnchor?>(null) }

    @Composable
    fun importMenu(anchor: ImportMenuAnchor) = ImportBooksMenu(
        expanded = importMenuAt == anchor,
        onDismiss = { importMenuAt = null },
        onPickFiles = ::launchImport,
        lastFailure = lastFailure,
        onFailures = review::open,
        onManageFolders = { showWatchedFolders = true },
        onCheckUpdates = { showUpdateSources = true },
        onPickFolder = { folderLauncher.launch(null) },
        onPickBackup = { backupLauncher.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) },
    )

    // 指着隐藏书的菜单/弹窗，在隐藏区收起的那一帧就别画了（状态由上面的 LaunchedEffect 清，它晚一帧）
    fun BookEntity.stillVisible() = showHidden || !hidden

    // 「全部隐藏」要按**整个书架**判，不能拿分组筛选后的 books 判：选中一个恰好没有可见书的
    // 分组时 books 也是空的，若在这里整页换成空态，筛选条跟着一起消失，用户就没法切回「全部」了 ——
    // 分组为空另有列表里的提示。
    //
    // 书全被隐藏了也走这同一个空态。这里**不能**写「N 本书已隐藏」—— 那等于把秘密写在最显眼的地方。
    // 必须和真正的空书架一模一样（连「导入本地书」按钮也在）：别人看不出区别，而你知道长按标题能回来。
    // 从前是两段各写一份，全隐藏那份漏了导入按钮，一眼就和真空架对不上 —— 所以合成一个分支。
    val allHidden = snapshot?.allHidden == true
    // 欢迎页只给真正空、且从没用过的书架（全藏起来的不算，见 WelcomeState）。
    // 标记还没读到（null）时两样都先不画：别先闪一下普通空态再换成欢迎页
    val showWelcome = allBooks.isEmpty() && onboarded != true
    // 有书可摆：Room 第一帧到了、不是欢迎页也不是空态。隐藏区胶囊与分组筛选条只在这时出现
    val showShelf = shelfReady && !showWelcome && allBooks.isNotEmpty() && !allHidden
    val activeSpeech by ReaderSpeechService.activeSession.collectAsStateWithLifecycle()
    val speech = activeSpeech
    val speechBook = remember(allBooks, speech, showHidden) {
        // 依照整个书架判断，切分组也能控制朗读。隐藏区收起时立即移除封面和标题。
        speech?.let { session -> allBooks.firstOrNull { it.id == session.bookId && (showHidden || !it.hidden) } }
    }
    val showSpeechPlayer = showShelf && speechBook != null && !selectionMode
    val polls: ReaderPollViewModel = koinViewModel()
    val invite by polls.invitation.collectAsStateWithLifecycle()
    val pollSurface = shelfReady && !showWelcome && !selectionMode && !readerOpen
    ReaderPollHost(polls, pollSurface, snackbar)
    var toolbarWidth by remember { mutableIntStateOf(0) }
    val expandedShelf = windowLayout.usesTabletShelfPillar
    val inlineFilterBar = windowLayout.usesInlineShelfFilters
    val wideShelfPadding = windowLayout.tier == WindowTier.EXPANDED && windowLayout.isLandscape
    val gridSidePad = if (wideShelfPadding) Dimens.gapXL else Dimens.gapM
    val gridGap = if (wideShelfPadding) Dimens.gapL else Dimens.gapM
    val headerHorizontalPad = if (wideShelfPadding) Dimens.gapXL else Dimens.listHorizontal

    val showTagTrigger = tagSnapshot.allTags.isNotEmpty() || tagFilter.isActive
    val hasShelfFilterRow = showShelf && (groups.isNotEmpty() || showTagTrigger)
    val renderShelfFilterRow: @Composable (PaddingValues) -> Unit = { filterPadding ->
        val tagChipLabel = if (tagFilter.isActive) {
            "标签 (${tagFilter.activeConditionCount})"
        } else {
            "标签"
        }
        // 书架分组与多维标签筛选共用同一条横滚筛选栏；无分组也无标签时不占空行。
        if (groups.isNotEmpty()) {
            val chipOptions = listOf("全部") + groups + listOf("未分组")
            val selectedChip = when (group) {
                null -> 0
                BookshelfViewModel.UNGROUPED -> chipOptions.lastIndex
                else -> (groups.indexOf(group) + 1).coerceAtLeast(0)
            }
            ChipRow(
                options = chipOptions,
                selectedIndex = selectedChip,
                onSelect = { i ->
                    groupSwitchFrom = books
                    viewModel.setGroup(
                        when (i) {
                            0 -> null
                            chipOptions.lastIndex -> BookshelfViewModel.UNGROUPED
                            // chipOptions[0] 是「全部」，所以分组下标 = i-1
                            else -> groups[i - 1]
                        }
                    )
                },
                trailing = if (showTagTrigger) {
                    {
                        AppFilterChip(
                            selected = tagFilter.isActive,
                            onClick = { showTagFilter = true },
                            label = tagChipLabel,
                        )
                    }
                } else {
                    null
                },
                contentPadding = filterPadding,
            )
        } else if (showTagTrigger) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(filterPadding),
                horizontalArrangement = Arrangement.spacedBy(Dimens.chipSpacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppFilterChip(
                    selected = tagFilter.isActive,
                    onClick = { showTagFilter = true },
                    label = tagChipLabel,
                )
            }
        }
    }
    // 横屏宽屏（含平板横屏、阔折叠横持、手机横屏）把分组胶囊并入顶栏同行，省出一整行纵向视口；竖持保持双层顶栏。
    val inlineShelfFilters: (@Composable () -> Unit)? = if (inlineFilterBar && hasShelfFilterRow) {
        { renderShelfFilterRow(PaddingValues(0.dp)) }
    } else {
        null
    }

    /**
     * 钉在顶栏下面、不随书滚走的分组筛选条。放进顶栏的 bottomContent（多选栏也放，挑书时照样能切分组），
     * 书就能从它下面滚过去、一起被毛玻璃盖住 —— 放在内容区顶上的话，那一截永远挡着书架，玻璃顶栏下面也就没东西可透。
     * 横屏宽屏上分组胶囊已并入顶栏同行，这里仅在激活标签条件时展示已选条件条。
     * 隐藏区的状态不在这里，在底部的玻璃胶囊里（见 [HiddenCapsule]）。
     */
    val shelfHeader: @Composable () -> Unit = {
        if (showShelf && (hasShelfFilterRow || tagFilter.isActive)) {
            Column {
                if (!inlineFilterBar && hasShelfFilterRow) {
                    renderShelfFilterRow(
                        PaddingValues(horizontal = headerHorizontalPad, vertical = Dimens.gapXS),
                    )
                }
                if (tagFilter.isActive) {
                    ActiveTagFilterStrip(
                        filter = tagFilter,
                        snapshot = tagSnapshot,
                        horizontalPadding = headerHorizontalPad,
                        onRemoveIncluded = viewModel::removeIncludedTag,
                        onRemoveExcluded = viewModel::removeExcludedTag,
                        onRemoveExcludedGroup = viewModel::removeExcludedGroup,
                        onClearUntagged = viewModel::clearUntaggedOnly,
                        onClearAll = viewModel::clearTagFilter,
                    )
                }
            }
        }
    }

    /**
     * 长按一本书的操作菜单：从这本书上弹出来（HyperOS 的长按菜单），不再从屏幕底升起一整块面板 ——
     * 人的视线本来就落在长按的那本书上。和书放进同一个 Box，菜单按这个 Box 定位。
     *
     * 按 id 而不是整个实体对比：菜单开着时追更 / 进度回写会换来一份新的 BookEntity，按相等比就当场收起了。
     * 收起时只清自己那份：快速长按另一本书时，上一本的菜单收起不该把新目标也清掉。
     */
    val bookMenu: @Composable (BookEntity) -> Unit = { book ->
        var pendingDetail by remember(book.id) { mutableStateOf<BookLaunchSource?>(null) }
        val target = actionTarget?.takeIf { it.book.id == book.id }
        val expanded = target != null && book.stillVisible()
        val platformContext = coil3.compose.LocalPlatformContext.current
        // 长按展开菜单时顺手预热封面取色，点进「书籍详情」首帧即可直接命中缓存、零取色动画重绘。
        LaunchedEffect(expanded, book.displayCoverPath) {
            if (expanded && book.displayCoverPath != null) {
                com.radium.inkwell.ui.detail.prefetchCoverSeed(platformContext, book.displayCoverPath)
            }
        }
        AppDropdownMenu(
            expanded = expanded,
            onDismissRequest = { if (actionTarget?.book?.id == book.id) actionTarget = null },
            onDismissFinished = {
                pendingDetail?.let { source ->
                    pendingDetail = null
                    if (actionTarget == null && book.stillVisible()) {
                        // 等弹出层销毁落定后再延 1 帧进详情页，避开与 BookDetail 首帧冷组合同帧碰撞。
                        scope.launch {
                            androidx.compose.runtime.withFrameNanos { }
                            // 收起期间切后台会锁住隐藏区，进详情前再核对一次。
                            val current = viewModel.content.value ?: return@launch
                            val item = current.books.firstOrNull { it.id == book.id } ?: return@launch
                            if (actionTarget != null || (item.hidden && !viewModel.showHidden.value)) return@launch
                            if (!windowLayout.prefersDualPane && source.anchor != null) {
                                viewModel.freezeShelfOrder(current.books, current.continuingBook?.id)
                            }
                            onOpenDetail(book.id, source)
                        }
                    }
                }
            },
            items = buildList {
                add(AppMenuItem("书籍详情", onClick = { pendingDetail = target?.source }))
                add(
                    AppMenuItem(
                        "设置分组",
                        summary = ShelfGroups.names(book.groupName).joinToString("、").ifBlank { "未分组" },
                        onClick = { groupTarget = book },
                    ),
                )
                add(
                    AppMenuItem(
                        "设置标签",
                        summary = tagSnapshot.bookVisibleTags[book.id].orEmpty()
                            .joinToString("、") { it.name }
                            .ifBlank { "无标签" },
                        onClick = { tagTarget = book },
                    ),
                )
                // 「多选」不带说明：说明里若写「批量删除、分组或隐藏」，平时这一项就把藏书功能写在了脸上
                add(AppMenuItem("多选", onClick = { viewModel.startSelection(book.id) }))
                // 「从书架隐藏」只在隐藏区打开时出现 —— 平时长按看不到，别人想不到能藏书。
                if (showHidden) {
                    add(
                        AppMenuItem(
                            if (book.hidden) "取消隐藏" else "从书架隐藏",
                            summary = if (book.hidden) "重新显示在书架上" else "书、进度、缓存都还在，只是列表里不显示",
                            onClick = { viewModel.setHidden(book.id, !book.hidden) },
                        ),
                    )
                }
                add(
                    AppMenuItem(
                        "移出书架",
                        summary = "可选清理文件或彻底删除",
                        onClick = { deleteTarget = book },
                    ),
                )
            },
        )
    }

    // 与设置页同一套画布：页面底 surface（见 settingsPageColor），进出设置不再闪色。
    // 顶栏与画布同色（在 AppScaffold 里是同色的毛玻璃），否则滚动时顶出一道色缝
    val pageColor = settingsPageColor()
    // 顶部第一排自带顶栏留白，先让书架排好再建立取样层。滚过的列表和底部玻璃浮条
    // 已经有内容透在下面，必须从首帧就取样。只看恢复时的位置，后续滚动不重启录制。
    val deferBarBlur = remember {
        openedForPreview && shelfReady && !showWelcome && !selectionMode && !showHidden &&
            !showSpeechPlayer && !refreshing && when (layout) {
                BookshelfLayout.GRID -> gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset == 0
                BookshelfLayout.LIST -> listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
            }
    }
    AppScaffold(
        // 这两条顶栏刻意留窄栏（AppToolbar），不换 AppTopBar 的折叠大标题：一是进出多选会在两种
        // 栏之间切，高度不同就会跳；二是标题位是长按入口、副标题还要播追更进度，大标题那一行
        // 放不下这两样。下面还压着隐藏区与下拉刷新，再叠一层折叠手势也容易互相抢。
        containerColor = pageColor,
        deferBarBlur = deferBarBlur,
        maxContentWidth = androidx.compose.ui.unit.Dp.Unspecified,
        topBar = {
            if (selectionMode) {
                SelectionToolbar(
                    title = "已选 ${selectedBooks.size} 本",
                    containerColor = pageColor,
                    selection = selection,
                    allSelected = selectedBooks.size == selectableCount,
                    onSelectAll = viewModel::selectAll,
                    bottomContent = shelfHeader,
                    inlineContent = inlineShelfFilters,
                )
            } else {
                AppToolbar(
                    modifier = Modifier.onSizeChanged { toolbarWidth = it.width },
                    containerColor = pageColor,
                    title = {
                        // 长按标题 = 隐藏书籍的入口。它本身不可见、不可猜 ——
                        // 一个写在菜单里的「显示隐藏的书」，等于告诉所有人这里藏了东西。
                        // 追更时副标题显示进度：PullToRefresh 转圈早收起后靠这里知道还在刷。
                        val titleBlock: @Composable () -> Unit = {
                            Column(
                                Modifier.combinedClickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                    // 隐藏区开着时再长按 = 一键收摊 —— 有人走过来时你需要这一下
                                    onLongClick = { if (showHidden) viewModel.collapseHiddenAll() else revealHidden() },
                                ),
                            ) {
                                ToolbarTitle("书架")
                                if (refreshProgress.running) {
                                    Text(
                                        "更新中 ${refreshProgress.done}/${refreshProgress.total}",
                                        style = MiuixTheme.textStyles.footnote2,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                        if (inlineShelfFilters == null) {
                            titleBlock()
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                titleBlock()
                                Box(
                                    Modifier
                                        .weight(1f)
                                        .padding(start = Dimens.gapL),
                                ) {
                                    inlineShelfFilters()
                                }
                            }
                        }
                    },
                    actions = {
                        if (pollSurface && invite.poll != null) {
                            ReaderPollToolbarButton(
                                polls, invite, toolbarWidth,
                                progressText = if (refreshProgress.running) "更新中 ${refreshProgress.done}/${refreshProgress.total}" else null,
                            )
                        }
                        AppIconButton(onClick = onOpenSearch) {
                            Icon(AppIcons.Search, contentDescription = "搜索")
                        }
                        if (showShelf && showSortEntry) {
                            val sortActive = shelfSort != BookshelfSort.RECENT_READ ||
                                shelfSortAscending != BookshelfSort.RECENT_READ.defaultAscending
                            Box {
                                AppIconButton(onClick = { showSortMenu = true }) {
                                    Icon(
                                        AppIcons.Sort,
                                        contentDescription = if (sortActive) {
                                            "排序，当前按${shelfSort.label}${if (shelfSortAscending) "升序" else "降序"}"
                                        } else {
                                            "排序"
                                        },
                                        tint = if (sortActive) {
                                            MiuixTheme.colorScheme.primary
                                        } else {
                                            LocalContentColor.current
                                        },
                                    )
                                }
                                AppDropdownMenu(
                                    expanded = showSortMenu,
                                    onDismissRequest = { showSortMenu = false },
                                    items = BookshelfSort.entries.map { option ->
                                        val isCurrent = option == shelfSort
                                        AppMenuItem(
                                            text = option.label,
                                            summary = if (isCurrent) {
                                                "${option.directionHint(shelfSortAscending)} · 再点切${if (shelfSortAscending) "降序" else "升序"}"
                                            } else {
                                                null
                                            },
                                            selected = isCurrent,
                                            onClick = {
                                                groupSwitchFrom = books
                                                viewModel.selectSort(option)
                                            },
                                        )
                                    },
                                )
                            }
                        }
                        // 导入从右下角的 FAB 挪上来：书架是个网格，FAB 会盖住右下角那本书。
                        // 点了先弹「选文件 / 选文件夹」（同来源管理的「＋」），菜单和按钮放在同一个 Box 里、从按钮上弹出来
                        Box {
                            AppIconButton(
                                onClick = { importMenuAt = ImportMenuAnchor.TOOLBAR },
                                enabled = !importing,
                            ) {
                                if (importing) {
                                    AppLoadingIndicator(
                                        color = LocalContentColor.current,
                                        size = Dimens.buttonSpinner,
                                    )
                                } else {
                                    Icon(AppIcons.Add, contentDescription = "导入本地书")
                                }
                            }
                            importMenu(ImportMenuAnchor.TOOLBAR)
                        }
                        // 这里**没有**「显示隐藏的书」。
                        //
                        // 从前它就明晃晃写着「显示隐藏的书（1）」—— 等于把「我藏了 1 本书」
                        // 贴在脸上，隐藏功能等于没做。隐藏的入口本身也必须是隐藏的：
                        // 改为长按顶栏的「书架」标题。
                        //
                        // 这里也**不放**「收起隐藏的书」：收起的出口是底部隐藏区胶囊上的 ✕，
                        // 而胶囊恰恰在 showHidden 时才出现 —— 与这个按钮的出现时机完全重合，
                        // 两个按钮干同一件事。曾经短暂加过一个，随即因重复删掉。
                        //
                        // 从前这里是个三点菜单，里头只有「书源管理」和「设置」两条 ——
                        // 而书源管理在设置里本来就有一份，等于让用户多点一下去到同一个地方。
                        // 删掉重复的那条之后，菜单只剩一条，那就不该还是菜单：直接给齿轮。
                        AppIconButton(onClick = onOpenSettings) {
                            // 红点贴在齿轮图标的右上角、不贴胶囊边：几个按钮合成一条胶囊，点挂在边上分不清是哪一格的。
                            // 描一圈卡片色，把点和齿轮的齿隔开。读屏念「设置，有新版本」：名字保持「设置」不变
                            // （Baseline Profile 生成器、启动基准都按 desc「设置」找这个按钮），「有新版本」走状态描述
                            Box {
                                Icon(AppIcons.Settings, contentDescription = "设置")
                                if (updateBadge.dot) {
                                    BadgeDot(
                                        Modifier
                                            .align(Alignment.TopEnd)
                                            .semantics { stateDescription = "有新版本" },
                                        ring = MiuixTheme.colorScheme.surfaceContainer,
                                    )
                                }
                            }
                        }
                    },
                    bottomContent = shelfHeader,
                )
            }
        },
        snackbarHost = { AppSnackbarHost(snackbar) },
        floatingToolbar = {
            Column(
                modifier = Modifier.onFloatingToolbarHeightChanged { floatingToolbarHeight = it },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (speech != null && speechBook != null) {
                    key(speech) {
                        ShelfSpeechPlayer(
                            book = speechBook,
                            speech = speech,
                            visible = showSpeechPlayer,
                            hiddenAnchor = hiddenAnchor,
                            onOpen = { anchor ->
                                viewModel.freezeShelfOrder(books)
                                onOpenBook(
                                    speechBook.id,
                                    BookLaunchSource.fromAnchor(
                                        anchor = anchor,
                                        windowSize = windowSize,
                                        title = speechBook.displayTitle,
                                        cornerRadiusPx = speechCoverCornerPx,
                                        placeholderChars = 1,
                                        isRtl = isRtl,
                                    ),
                                )
                            },
                        )
                    }
                }
                // 隐藏区胶囊和多选操作条共用底部位置，切换时从这里进出。
                Box(contentAlignment = Alignment.BottomCenter) {
                    HiddenCapsule(
                        visible = showHidden && showShelf && !selectionMode,
                        requireAuth = requireAuth == true,
                        onToggleAuth = { viewModel.setHiddenRequireAuth(it) },
                        // ✕ = 退出整个隐藏区（胶囊收起 + 书藏回去），与长按标题一键收摊等价
                        onCollapse = { viewModel.collapseHiddenAll() },
                    )
                    BatchActionBar(
                        visible = selection.hasSelection,
                        actions = buildList {
                            if (canCreateSeries) {
                                add(BatchAction(AppIcons.Notes, "合订", onClick = { showSeriesEditor = true }))
                            }
                            add(BatchAction(AppIcons.Folder, "分组", onClick = { showGroupAssign = true }))
                            add(BatchAction(AppIcons.Bookmark, "标签", onClick = { showTagAssign = true }))
                            // 隐藏相关只在隐藏区露面 —— 平时这里出现「隐藏」等于把功能写在脸上
                            if (showHidden) {
                                add(BatchAction(AppIcons.Hide, "隐藏", onClick = { viewModel.setHiddenSelected(true) }))
                                add(BatchAction(AppIcons.Show, "取消隐藏", shortLabel = "显示", onClick = {
                                    viewModel.setHiddenSelected(false)
                                }))
                            }
                            add(BatchAction(AppIcons.Delete, "移出书架", shortLabel = "移出", onClick = {
                                confirmBatchDelete = true
                            }))
                        },
                    )
                }
            }
        },
    ) { padding ->
        // 等首批书和视图设置就绪后再排架，避免先闪空态或默认网格。
        if (!shelfReady) return@AppScaffold
        if (showWelcome) {
            if (onboarded == false) {
                WelcomeState(
                    onImport = { importMenuAt = ImportMenuAnchor.WELCOME },
                    importMenu = { importMenu(ImportMenuAnchor.WELCOME) },
                    onRestore = onOpenWebDav,
                    onSkip = viewModel::finishOnboarding,
                    onOpenDisclaimer = onOpenDisclaimer,
                    modifier = Modifier.padding(padding.horizontalOnly()),
                    topInset = padding.calculateTopPadding(),
                    bottomInset = padding.calculateBottomPadding(),
                )
            }
        } else if (!showShelf) {
            EmptyState(
                icon = AppIcons.Notes,
                title = "书架空空如也",
                hint = "导入本地 txt / EPUB / MOBI，或用来源搜索书籍",
                actionLabel = "导入本地书",
                onAction = { importMenuAt = ImportMenuAnchor.EMPTY },
                modifier = Modifier.padding(padding),
                actionMenu = { importMenu(ImportMenuAnchor.EMPTY) },
            )
        } else {
            // 书铺满整屏、滚到玻璃顶栏下面：外层只让开两侧；顶栏（连同钉在它下面的筛选条）的高度
            // 垫在列表开头，导航栏的高度垫在末尾 —— 书封既能滚到顶栏下面透出来，也能滚到手势条下面，
            // 而第一排、最后一排仍能完整露出来（见 AppScaffold / horizontalOnly）
            val topInset = padding.calculateTopPadding()
            // 最后一排要能滚到书架底部的所有悬浮条上方。
            val bottomInset = padding.calculateBottomPadding() + floatingToolbarHeight
            // Miuix 的下拉刷新（HyperOS 那种把内容往下拽、顶上冒出圆圈与一行状态字）。
            // 状态字默认是英文，这里换成中文 —— 书架下拉干的是「追更」，字也照这个说
            PullToRefresh(
                isRefreshing = refreshing,
                onRefresh = { viewModel.refreshAll() },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding.horizontalOnly()),
                pullToRefreshState = rememberPullToRefreshState(),
                // 它只用 top：刷新圈从顶栏下沿冒出来，而不是藏在玻璃顶栏后面
                contentPadding = PaddingValues(top = topInset),
                refreshTexts = REFRESH_TEXTS,
            ) {
                val motionOn = animationsEnabled()
                // 动效走主题令牌（全局唯一来源）：位移用 spatial、淡入淡出用 effects。
                // 进出隐藏区时整批书凭空出现/消失，从前是硬闪 —— 看不出
                // 是多了几本书，还是整个书架换了内容。淡入淡出 + 其余书平滑挪位，
                // 才看得出「这几本是插进来的」。
                // 关了系统动画就传 null（这个 API 的「不动画」写法），而不是 tween(0) ——
                // 后者仍会走一遍动画机器，只是时长为零。
                val motion = AppTheme.motionScheme
                // 多选时收起卡片：那时人在挑书，顶上一张大卡片只是挡路，也说不清它算不算被选上。
                // 卡片在的时候，这本书就不再在下面的网格里重复一格 —— 它们本来就紧挨着，同一张封面摆两遍；
                // 卡片收起（多选）时它回到网格里，照样能选
                val hero = snapshot?.continuingBook?.takeIf { !selectionMode && it.stillVisible() }
                // 「发现 N 组重复的书」：同「继续阅读」，只在「全部」里出现、多选时收起 —— 提示说的是整个书架，
                // 筛到某个分组时人在找书；多选时人在挑书，提示只是挡路
                val dupHint = duplicateHint.takeIf { it.isNotEmpty() && !selectionMode && group == null && !tagFilter.isActive }
                val dupCard: @Composable () -> Unit = {
                    DuplicateHintCard(
                        groups = duplicateHint,
                        onOpen = { showDedup = true },
                        onDismiss = viewModel::dismissDuplicateHint,
                    )
                }
                val rows = if (hero == null) books else snapshot?.booksBelowContinueCard.orEmpty()
                // 从详情或阅读页返回时，后台筛选的新快照可能尚未到达。已锁的书不能重新注册为动画落点。
                val shelfItems = if (!showHidden && snapshot?.containsHiddenBooks == true) rows.filterNot { it.hidden } else rows
                // 平板方案 B：当既有「在读主角」且其余书架非空时，把主角立为左侧焦点柱、其余书铺满右侧全高画廊；
                // 只有 1 本书或多选态收起主角时回退为整宽布局，避免右侧大面积留白。
                val useHeroPillar = expandedShelf && hero != null && shelfItems.isNotEmpty()
                val topCoverPx = with(density) { topInset.toPx() }
                val bottomCoverPx = with(density) { bottomInset.toPx() }
                fun source(book: BookEntity, anchor: CoverAnchor?, placeholderChars: Int): BookLaunchSource {
                    if (anchor == null) return BookLaunchSource.Center
                    return BookLaunchSource.fromAnchor(
                        anchor = anchor,
                        windowSize = windowSize,
                        title = book.displayTitle,
                        cornerRadiusPx = coverCornerPx,
                        placeholderChars = placeholderChars,
                        isRtl = isRtl,
                        topCoverPx = topCoverPx,
                        bottomCoverPx = bottomCoverPx,
                    )
                }
                // 平时长按 = 单本操作菜单；已在多选里则长按继续勾选切换。
                // 触觉只挂在长按上 —— 点选切换不震，避免选十几本震十几下。
                fun longPress(book: BookEntity, anchor: CoverAnchor?, placeholderChars: Int = 14) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (selectionMode) viewModel.toggleSelect(book.id)
                    else actionTarget = ShelfMenuTarget(book, source(book, anchor, placeholderChars))
                }
                fun click(book: BookEntity, anchor: CoverAnchor?, placeholderChars: Int = 14) {
                    if (selectionMode) viewModel.toggleSelect(book.id)
                    else {
                        // 先冻住书架顺序再进书：开书会把它顶到第一位，退出动画却要缩回这里
                        viewModel.freezeShelfOrder(books, continuingBookId = hero?.id)
                        onOpenBook(book.id, source(book, anchor, placeholderChars))
                    }
                }
                val heroPillarSlot: @Composable () -> Unit = {
                    val continuing = hero
                    if (continuing != null) {
                        Box(
                            modifier = Modifier
                                .width(Dimens.shelfHeroPillarWidth)
                                .fillMaxHeight()
                                .padding(top = topInset + gridGap, bottom = bottomInset + gridGap),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            ContinueReadingPillar(
                                book = continuing,
                                loadChapterTitle = viewModel::chapterTitle,
                                onClick = { anchor -> click(continuing, anchor, placeholderChars = 14) },
                                onLongClick = { longPress(continuing, it) },
                                hiddenAnchor = hiddenAnchor,
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .heightIn(max = Dimens.shelfHeroPillarMaxHeight),
                            )
                            bookMenu(continuing)
                        }
                    }
                }
                when {
                    // 当前分组下没有可见的书（未分组也算一个分组）。筛选条留在上面，空态只占内容区。
                    // 隐藏区未展开时被藏起来的书也不算「有」，提示文案里同样一个字不提隐藏。
                    books.isEmpty() -> if (tagFilter.isActive) {
                        EmptyState(
                            icon = AppIcons.Bookmark,
                            title = "没有符合筛选条件的书",
                            hint = "可点按上方条件胶囊移除条件，或重新调整标签筛选",
                            actionLabel = "清除标签筛选",
                            onAction = viewModel::clearTagFilter,
                            modifier = Modifier.padding(top = topInset, bottom = bottomInset),
                        )
                    } else {
                        EmptyState(
                            icon = AppIcons.Notes,
                            title = "这个分组还没有书",
                            hint = "长按书封「设置分组」可以把书移进来，或在上方切换分组",
                            modifier = Modifier.padding(top = topInset, bottom = bottomInset),
                        )
                    }
                    layout == BookshelfLayout.GRID -> {
                        val renderGrid: @Composable (Modifier, PaddingValues, Boolean) -> Unit =
                            { gridModifier, gridPadding, includeHeroInGrid ->
                                LazyVerticalGrid(
                                    // 手机上每行 columns 本，阔折叠与平板按对应档位的最小格宽舒展排布（见 ShelfGridCells）
                                    columns = ShelfGridCells(columns, windowLayout.tier),
                                    // HyperOS 的回弹 + 甩到头轻震（见 pageScroll）；自带的那份回弹关掉，免得叠两层。
                                    // 双指捏合换每行本数（见 shelfPinch），每换一档轻震一下，同字号滑轨每过一档
                                    modifier = gridModifier
                                        .shelfPinch(currentColumns) { next ->
                                            haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                            viewModel.setColumns(next)
                                        }
                                        .pageScroll(),
                                    state = gridState,
                                    // 顶上垫顶栏高度、底部垫导航栏高度：书封滚到两头的玻璃下面，
                                    // 而第一排、最后一排仍能滚清、不被挡住
                                    contentPadding = gridPadding,
                                    horizontalArrangement = Arrangement.spacedBy(gridGap),
                                    verticalArrangement = Arrangement.spacedBy(gridGap),
                                    overscrollEffect = null,
                                ) {
                                    if (includeHeroInGrid && expandedShelf && hero != null && dupHint != null) {
                                        item(
                                            key = CONTINUE_READING_KEY,
                                            span = { GridItemSpan(maxLineSpan) },
                                            contentType = CONTINUE_READING_KEY,
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .animateItem(
                                                        fadeInSpec = if (motionOn) motion.defaultEffectsSpec() else null,
                                                        placementSpec = if (motionOn) motion.defaultSpatialSpec() else null,
                                                        fadeOutSpec = if (motionOn) motion.fastEffectsSpec() else null,
                                                    ),
                                                horizontalArrangement = Arrangement.spacedBy(gridGap),
                                            ) {
                                                Box(Modifier.weight(1.6f)) {
                                                    ContinueReadingCard(
                                                        book = hero,
                                                        loadChapterTitle = viewModel::chapterTitle,
                                                        onClick = { anchor -> click(hero, anchor, placeholderChars = 14) },
                                                        onLongClick = { longPress(hero, it) },
                                                        hiddenAnchor = hiddenAnchor,
                                                    )
                                                    bookMenu(hero)
                                                }
                                                Box(Modifier.weight(1f)) { dupCard() }
                                            }
                                        }
                                    } else {
                                        if (includeHeroInGrid && hero != null) {
                                            item(
                                                key = CONTINUE_READING_KEY,
                                                span = { GridItemSpan(maxLineSpan) },
                                                contentType = CONTINUE_READING_KEY,
                                            ) {
                                                Box(
                                                    Modifier.animateItem(
                                                        fadeInSpec = if (motionOn) motion.defaultEffectsSpec() else null,
                                                        placementSpec = if (motionOn) motion.defaultSpatialSpec() else null,
                                                        fadeOutSpec = if (motionOn) motion.fastEffectsSpec() else null,
                                                    ),
                                                ) {
                                                    ContinueReadingCard(
                                                        book = hero,
                                                        loadChapterTitle = viewModel::chapterTitle,
                                                        onClick = { anchor -> click(hero, anchor, placeholderChars = 14) },
                                                        onLongClick = { longPress(hero, it) },
                                                        hiddenAnchor = hiddenAnchor,
                                                    )
                                                    bookMenu(hero)
                                                }
                                            }
                                        }
                                        if (dupHint != null) {
                                            item(
                                                key = DUPLICATE_HINT_KEY,
                                                span = { GridItemSpan(maxLineSpan) },
                                                contentType = DUPLICATE_HINT_KEY,
                                            ) {
                                                Box(
                                                    Modifier.animateItem(
                                                        fadeInSpec = if (motionOn) motion.defaultEffectsSpec() else null,
                                                        placementSpec = if (motionOn) motion.defaultSpatialSpec() else null,
                                                        fadeOutSpec = if (motionOn) motion.fastEffectsSpec() else null,
                                                    ),
                                                ) { dupCard() }
                                            }
                                        }
                                    }
                                    items(shelfItems, key = { it.id }) { book ->
                                        Box(
                                            Modifier.animateItem(
                                                fadeInSpec = if (motionOn) motion.defaultEffectsSpec() else null,
                                                placementSpec = if (motionOn) motion.defaultSpatialSpec() else null,
                                                fadeOutSpec = if (motionOn) motion.fastEffectsSpec() else null,
                                            ),
                                        ) {
                                            BookCard(
                                                book = book,
                                                selected = book.id in selected,
                                                selectionMode = selectionMode,
                                                showLatestChapter = ShelfColumns.showsLatestChapter(columns),
                                                titleLines = titleLines,
                                                onClick = { anchor -> click(book, anchor, placeholderChars = 14) },
                                                onLongClick = { longPress(book, it) },
                                                hiddenAnchor = hiddenAnchor,
                                            )
                                            bookMenu(book)
                                        }
                                    }
                                }
                            }
                        if (useHeroPillar) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = gridSidePad),
                                horizontalArrangement = Arrangement.spacedBy(Dimens.gapXL),
                            ) {
                                heroPillarSlot()
                                renderGrid(
                                    Modifier.weight(1f).fillMaxHeight(),
                                    PaddingValues(
                                        top = topInset + gridGap,
                                        bottom = gridGap + bottomInset,
                                    ),
                                    false,
                                )
                            }
                        } else {
                            renderGrid(
                                Modifier.fillMaxSize(),
                                PaddingValues(
                                    start = gridSidePad,
                                    end = gridSidePad,
                                    top = topInset + gridGap,
                                    bottom = gridGap + bottomInset,
                                ),
                                true,
                            )
                        }
                    }
                    else -> {
                        val renderList: @Composable (Modifier, Boolean) -> Unit = { listModifier, includeHeroInList ->
                            ReadableWidthBox(listModifier) {
                                LazyColumn(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .pageScroll(),
                                    state = listState,
                                    // 书一行一行拼成一张圆角卡（groupedCardItem 自己让开左右、画卡片底）：
                                    // HyperOS 的列表是灰底上的白卡，不是通栏的行。行间不留缝，留了卡就断成一截一截
                                    contentPadding = PaddingValues(
                                        top = topInset + if (useHeroPillar) gridGap else Dimens.gapS,
                                        bottom = Dimens.gapS + bottomInset,
                                    ),
                                    overscrollEffect = null,
                                ) {
                                    if (includeHeroInList && hero != null) {
                                        item(key = CONTINUE_READING_KEY, contentType = CONTINUE_READING_KEY) {
                                            // 卡片与书的卡同宽（左右同一档外边距）；下面再空一档，别跟书的卡粘在一起
                                            Box(
                                                Modifier
                                                    .animateItem(
                                                        fadeInSpec = if (motionOn) motion.defaultEffectsSpec() else null,
                                                        placementSpec = if (motionOn) motion.defaultSpatialSpec() else null,
                                                        fadeOutSpec = if (motionOn) motion.fastEffectsSpec() else null,
                                                    )
                                                    .padding(horizontal = Dimens.listHorizontal)
                                                    .padding(bottom = Dimens.gapM),
                                            ) {
                                                ContinueReadingCard(
                                                    book = hero,
                                                    loadChapterTitle = viewModel::chapterTitle,
                                                    onClick = { anchor -> click(hero, anchor, placeholderChars = 14) },
                                                    onLongClick = { longPress(hero, it) },
                                                    hiddenAnchor = hiddenAnchor,
                                                )
                                                bookMenu(hero)
                                            }
                                        }
                                    }
                                    if (dupHint != null) {
                                        item(key = DUPLICATE_HINT_KEY, contentType = DUPLICATE_HINT_KEY) {
                                            // 与「继续阅读」同宽、下面同样空一档
                                            Box(
                                                Modifier
                                                    .animateItem(
                                                        fadeInSpec = if (motionOn) motion.defaultEffectsSpec() else null,
                                                        placementSpec = if (motionOn) motion.defaultSpatialSpec() else null,
                                                        fadeOutSpec = if (motionOn) motion.fastEffectsSpec() else null,
                                                    )
                                                    .padding(horizontal = Dimens.listHorizontal)
                                                    .padding(bottom = Dimens.gapM),
                                            ) { dupCard() }
                                        }
                                    }
                                    itemsIndexed(shelfItems, key = { _, book -> book.id }) { index, book ->
                                        Box(
                                            Modifier
                                                .animateItem(
                                                    fadeInSpec = if (motionOn) motion.defaultEffectsSpec() else null,
                                                    placementSpec = if (motionOn) motion.defaultSpatialSpec() else null,
                                                    fadeOutSpec = if (motionOn) motion.fastEffectsSpec() else null,
                                                )
                                                .groupedCardItem(index, shelfItems.size),
                                        ) {
                                            BookShelfListRow(
                                                book = book,
                                                selected = book.id in selected,
                                                selectionMode = selectionMode,
                                                showCover = listShowCover,
                                                position = groupPosition(index, shelfItems.size),
                                                tags = tagSnapshot.bookVisibleTags[book.id].orEmpty(),
                                                matchedTagIds = tagFilter.includedTagIds,
                                                onClick = { anchor -> click(book, anchor, placeholderChars = 2) },
                                                onLongClick = { longPress(book, it, placeholderChars = 2) },
                                                hiddenAnchor = hiddenAnchor,
                                            )
                                            bookMenu(book)
                                        }
                                    }
                                }
                            }
                        }
                        if (useHeroPillar) {
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = gridSidePad),
                                horizontalArrangement = Arrangement.spacedBy(Dimens.gapXL),
                            ) {
                                heroPillarSlot()
                                renderList(Modifier.weight(1f).fillMaxHeight(), false)
                            }
                        } else {
                            renderList(Modifier.fillMaxSize(), true)
                        }
                    }
                }
            }
        }
    }

    migrationState?.let { state ->
        ShelfMigrationSheet(state, migration, pickFolder = { originalBooks.launch(null) })
    }

    if (showUpdateSources) {
        LocalUpdateSourcesSheet(
            folders = watchedFolders,
            onPickFiles = { updateFiles.launch(localBookMimeTypes()) },
            onPickFolder = { updateFolder.launch(null) },
            onCheckFolder = updates::checkFolder,
            onDismiss = { showUpdateSources = false },
        )
    }
    LocalUpdateSheet(updates)

    if (showWatchedFolders) {
        WatchedFoldersSheet(watchedFolders, viewModel::setWatchedFolderEnabled, viewModel::removeWatchedFolder,
            onFailures = review::open,
            onScan = { viewModel.scanWatchedFolders(manual = true) }, scanning = scanningFolders,
            onDismiss = { showWatchedFolders = false })
    }

    importDetails?.let { state ->
        ImportFailureSheet(
            state, importing, onDismiss = review::dismiss, onRetry = { review.retry(it) },
            onReselect = { key ->
                review.selecting(key)
                reselect.launch(localBookMimeTypes())
            },
            onFeedback = onImportFeedback,
        )
    }

    folderImport?.let { state ->
        FolderImportSheet(
            state = state,
            onToggle = viewModel::toggleFolderBook,
            onSelectAll = viewModel::setAllFolderBooks,
            onConfirm = viewModel::importFolder,
            onDismiss = viewModel::dismissFolderImport,
        )
    }

    if (showDedup) {
        val groups by viewModel.duplicateGroups.collectAsStateWithLifecycle()
        val keptIds by viewModel.duplicateKeptIds.collectAsStateWithLifecycle()
        val sourceNames by viewModel.sourceNames.collectAsStateWithLifecycle()
        val includeHidden by viewModel.dedupIncludeHidden.collectAsStateWithLifecycle()
        DuplicateBooksSheet(
            groups = groups,
            keptIds = keptIds,
            sourceNames = sourceNames,
            // 「包含隐藏的书」只在隐藏区展开时出现：平时这里一个字不提隐藏
            includeHidden = if (showHidden) includeHidden else null,
            onIncludeHiddenChange = viewModel::setDedupIncludeHidden,
            onKeepBoth = viewModel::setDuplicatesKept,
            onApply = viewModel::mergeDuplicates,
            onDismiss = { showDedup = false },
        )
    }

    val editing = groupTarget?.takeIf { it.stillVisible() }
    if (editing != null || (showGroupAssign && selection.hasSelection)) {
        ShelfGroupsSheet(
            books = if (editing != null) listOf(editing) else selectedBooks,
            groups = groups,
            onDismiss = { groupTarget = null; showGroupAssign = false },
            onSave = { changes -> viewModel.editGroups(editing?.id, changes) },
        )
    }

    val editingTagBook = tagTarget?.takeIf { it.stillVisible() }
    if (editingTagBook != null || (showTagAssign && selection.hasSelection)) {
        val targetBooks = if (editingTagBook != null) listOf(editingTagBook) else selectedBooks
        ShelfTagsSheet(
            books = targetBooks,
            snapshot = tagSnapshot,
            onDismiss = { tagTarget = null; showTagAssign = false },
            onSave = { changes -> viewModel.editTags(editingTagBook?.id, changes) },
            onQuickAddTag = { name, groupId, onCreated ->
                viewModel.quickAddTagForBooks(
                    name = name,
                    groupId = groupId,
                    bookIds = targetBooks.map { it.id },
                    onCreated = onCreated,
                )
            },
            onOpenTagManage = onOpenTagManage,
        )
    }

    if (showTagFilter) {
        val activeGroupLabel = when (group) {
            null -> null
            BookshelfViewModel.UNGROUPED -> "未分组"
            else -> group
        }
        ShelfTagFilterSheet(
            currentFilter = tagFilter,
            snapshot = tagSnapshot,
            booksInGroup = booksInGroup,
            activeGroupLabel = activeGroupLabel,
            onDismiss = { showTagFilter = false },
            onApply = { next ->
                groupSwitchFrom = books
                viewModel.setTagFilter(next)
            },
            onOpenTagManage = onOpenTagManage,
        )
    }

    deleteTarget?.takeIf { it.stillVisible() }?.let { book ->
        RemoveFromShelfDialog(
            books = listOf(book),
            onDismiss = { deleteTarget = null },
            onRemove = { clearFiles, deleteCompletely ->
                viewModel.removeBooks(listOf(book.id), clearFiles, deleteCompletely)
                deleteTarget = null
            },
        )
    }


    if (confirmBatchDelete) {
        RemoveFromShelfDialog(
            books = selectedBooks,
            onDismiss = { confirmBatchDelete = false },
            onRemove = { clearFiles, deleteCompletely ->
                viewModel.removeBooks(selectedBooks.map { it.id }, clearFiles, deleteCompletely)
                confirmBatchDelete = false
            },
        )
    }

}

/**
 * 列表行：小封面 + 书名/作者/最新章，方便扫更新。
 * 走共享 [ContentListItem]；交互（点开、长按、多选、进书原点）与 [BookCard] 对齐。
 * 行本身透明，底色与圆角由外面的 [groupedCardItem] 画（一行一行拼成一张卡）；
 * [position] 只决定按压反馈切哪几个角，与卡的四角对齐。
 */
@Composable
private fun ActiveTagFilterStrip(
    filter: BookTagFilter,
    snapshot: VisibleTagSnapshot,
    horizontalPadding: androidx.compose.ui.unit.Dp = Dimens.listHorizontal,
    onRemoveIncluded: (String) -> Unit,
    onRemoveExcluded: (String) -> Unit,
    onRemoveExcludedGroup: (String) -> Unit,
    onClearUntagged: () -> Unit,
    onClearAll: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val dark = isDarkTheme(scheme)
    val includePalette = rememberTagChipPalette(TagFilterState.INCLUDE, dark = dark, usePopupGlass = false)
    val excludePalette = rememberTagChipPalette(TagFilterState.EXCLUDE, dark = dark, usePopupGlass = false)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = horizontalPadding, vertical = Dimens.gapXS),
        horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (filter.untaggedOnly) {
            ActiveConditionPill(
                text = "仅看无标签",
                container = includePalette.container,
                border = includePalette.border,
                content = includePalette.content,
                strikethrough = false,
                onClick = onClearUntagged,
            )
        }
        val includedCountsByGroup = remember(filter.includedTagIds, snapshot) {
            val counts = HashMap<String, Int>()
            for (tagId in filter.includedTagIds) {
                val g = snapshot.tagToGroup[tagId] ?: continue
                counts[g] = (counts[g] ?: 0) + 1
            }
            counts
        }
        for (tagId in filter.includedTagIds) {
            val tag = snapshot.tagById[tagId] ?: continue
            val groupAnd = tag.groupId in filter.andGroupIds && (includedCountsByGroup[tag.groupId] ?: 0) >= 2
            ActiveConditionPill(
                text = if (groupAnd) "+ ${tag.name} (且)" else "+ ${tag.name}",
                container = includePalette.container,
                border = includePalette.border,
                content = includePalette.content,
                strikethrough = false,
                onClick = { onRemoveIncluded(tagId) },
            )
        }
        for (tagId in filter.excludedTagIds) {
            val tag = snapshot.tagById[tagId] ?: continue
            ActiveConditionPill(
                text = "− ${tag.name}",
                container = excludePalette.container,
                border = excludePalette.border,
                content = excludePalette.content,
                strikethrough = true,
                onClick = { onRemoveExcluded(tagId) },
            )
        }
        for (groupId in filter.excludedGroupIds) {
            val groupName = snapshot.groupNameById[groupId] ?: continue
            ActiveConditionPill(
                text = "− 组:$groupName",
                container = excludePalette.container,
                border = excludePalette.border,
                content = excludePalette.content,
                strikethrough = true,
                onClick = { onRemoveExcludedGroup(groupId) },
            )
        }
        AppTextButton("清除", onClick = onClearAll)
    }
}

@Composable
private fun ActiveConditionPill(
    text: String,
    container: androidx.compose.ui.graphics.Color,
    border: androidx.compose.ui.graphics.Color,
    content: androidx.compose.ui.graphics.Color,
    strikethrough: Boolean,
    onClick: () -> Unit,
) {
    InteractivePill(
        onClick = onClick,
        containerColor = container,
        borderColor = border,
        cornerRadius = Dimens.chipHeight / 2,
        minPillHeight = Dimens.compactChoiceHeight,
    ) {
        Text(
            text = text,
            style = MiuixTheme.textStyles.footnote1,
            color = content,
            fontWeight = FontWeight.Medium,
            textDecoration = if (strikethrough) TextDecoration.LineThrough else TextDecoration.None,
            maxLines = 1,
        )
        Icon(
            AppIcons.Close,
            contentDescription = "移除条件 $text",
            tint = content.copy(alpha = 0.8f),
            modifier = Modifier.size(12.dp),
        )
    }
}

@Composable
private fun BookShelfListRow(
    book: BookEntity,
    selected: Boolean,
    selectionMode: Boolean,
    showCover: Boolean,
    position: SettingGroupPosition,
    tags: List<VisibleTagItem>,
    matchedTagIds: Set<String>,
    onClick: (CoverAnchor?) -> Unit,
    onLongClick: (CoverAnchor?) -> Unit,
    modifier: Modifier = Modifier,
    hiddenAnchor: CoverAnchor? = null,
) {
    val cover = if (showCover) rememberCoverAnchor(book.id, book.displayCoverPath, CoverSlot.Shelf) else null
    val leadingContent: (@Composable () -> Unit)? = if (cover != null) {
        {
            BookShelfListLeading(
                book = book,
                selectionMode = selectionMode,
                anchor = cover,
                hidden = hiddenAnchor === cover,
            )
        }
    } else {
        null
    }
    val trailingContent: (@Composable () -> Unit)? = when {
        selectionMode -> {
            {
                // Miuix 的圆形勾选框（HyperOS 多选的样子）。纯展示：选中语义由整行的 Checkbox 角色给，
                // 它自己再报一个「复选框」读屏就成了两个焦点
                Checkbox(
                    state = ToggleableState(selected),
                    onClick = null,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
        }
        !showCover && book.newChapterCount > 0 -> {
            {
                Badge(
                    modifier = Modifier.clearAndSetSemantics {
                        contentDescription = "${book.newChapterCount} 章更新"
                    },
                    containerColor = MiuixTheme.colorScheme.error,
                    contentColor = MiuixTheme.colorScheme.onError,
                ) {
                    Text(if (book.newChapterCount > 99) "99+" else "${book.newChapterCount}")
                }
            }
        }
        else -> null
    }
    val latest = book.latestChapterTitle?.takeIf { book.newChapterCount > 0 && it.isNotBlank() }
    val progressLabel = if (!showCover) book.readingProgress()?.let(::formatProgressPercent) else null
    val ratingLabel = formatBookRating(book.rating).takeIf { it.isNotEmpty() }?.let { "★ $it" }
    val metaLine = remember(book.displayAuthor, progressLabel, ratingLabel) {
        listOfNotNull(
            book.displayAuthor.takeIf { it.isNotBlank() },
            progressLabel,
            ratingLabel,
        ).joinToString(" · ")
    }
    val supportingContent: (@Composable () -> Unit)? = if (metaLine.isNotEmpty() || latest != null || tags.isNotEmpty()) {
        {
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
                if (metaLine.isNotEmpty()) {
                    Text(metaLine, style = ContentListDefaults.supportingStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (latest != null) {
                    Text("最新 · $latest", style = MiuixTheme.textStyles.footnote2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (tags.isNotEmpty()) {
                    AdaptiveBookTags(tags = tags, matchedTagIds = matchedTagIds)
                }
            }
        }
    } else {
        null
    }
    val headline: @Composable () -> Unit = {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS),
        ) {
            if (!showCover && book.hidden) {
                Icon(
                    AppIcons.Hide,
                    contentDescription = "已隐藏",
                    modifier = Modifier.size(Dimens.iconSm),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Text(
                book.displayTitle,
                style = ContentListDefaults.titleStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }

    val colors = ContentListDefaults.plainColors()
    val corners = settingGroupItemCorners(position)
    val rowPadding = if (showCover) ContentListDefaults.MediaPadding else ContentListDefaults.DefaultPadding
    if (selectionMode) {
        ContentListItem(
            checked = selected,
            onCheckedChange = { onClick(cover) },
            onLongClick = { onLongClick(cover) },
            modifier = modifier,
            leadingContent = leadingContent,
            trailingContent = trailingContent,
            supportingContent = supportingContent,
            contentPadding = rowPadding,
            colors = colors,
            corners = corners,
            content = headline,
        )
    } else {
        ContentListItem(
            onClick = { onClick(cover) },
            onLongClick = { onLongClick(cover) },
            modifier = modifier,
            leadingContent = leadingContent,
            trailingContent = trailingContent,
            supportingContent = supportingContent,
            contentPadding = rowPadding,
            colors = colors,
            corners = corners,
            content = headline,
        )
    }
}

/**
 * 书架列表行内的自适应双行标签布局：
 * - 命中当前筛选条件的标签排在前面；
 * - 最多排 2 行，测量期按真实宽度逐个排布，放不下时在行尾完整放下 `+$overflow`，绝不把最后一个标签截半截。
 */
@Composable
private fun AdaptiveBookTags(
    tags: List<VisibleTagItem>,
    matchedTagIds: Set<String>,
    maxLines: Int = 2,
) {
    val ordered = remember(tags, matchedTagIds) {
        if (matchedTagIds.isEmpty()) tags
        else tags.sortedBy { if (it.id in matchedTagIds) 0 else 1 }
    }
    val scheme = MiuixTheme.colorScheme
    val hGap = Dimens.gapXS
    val vGap = Dimens.gapXS

    SubcomposeLayout(modifier = Modifier.fillMaxWidth()) { constraints ->
        val maxWidth = constraints.maxWidth
        val hGapPx = hGap.roundToPx()
        val vGapPx = vGap.roundToPx()
        val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)

        val tagPlaceables = ordered.mapIndexed { index, tag ->
            subcompose("tag_$index") {
                val matched = tag.id in matchedTagIds
                Box(
                    modifier = Modifier
                        // 4dp 小标签按规范走普通圆角，不给书架列表每枚标签单开 squircle 离屏层
                        .background(
                            if (matched) scheme.tertiaryContainer else scheme.secondaryVariant,
                            AppShapes.extraSmall,
                        )
                        .padding(horizontal = Dimens.gapS, vertical = Dimens.strokeThin),
                ) {
                    Text(
                        text = tag.name,
                        style = MiuixTheme.textStyles.footnote2,
                        color = if (matched) scheme.onTertiaryContainer else scheme.onSurfaceVariantSummary,
                        fontWeight = if (matched) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }.first().measure(childConstraints)
        }

        // 先试排，看能否全部在 maxLines 行内放下
        data class Placed(val placeable: androidx.compose.ui.layout.Placeable, val x: Int, val y: Int)

        fun tryLayout(count: Int, overflowBadge: androidx.compose.ui.layout.Placeable?): Pair<List<Placed>, Int>? {
            val placed = ArrayList<Placed>(count + 1)
            var line = 0
            var x = 0
            var y = 0
            var lineHeight = 0

            fun placeOne(p: androidx.compose.ui.layout.Placeable): Boolean {
                val gap = if (x == 0) 0 else hGapPx
                if (x > 0 && x + gap + p.width > maxWidth) {
                    line++
                    if (line >= maxLines) return false
                    y += lineHeight + vGapPx
                    x = 0
                    lineHeight = 0
                }
                val startX = if (x == 0) 0 else x + hGapPx
                placed += Placed(p, startX, y)
                x = startX + p.width
                lineHeight = maxOf(lineHeight, p.height)
                return true
            }

            for (i in 0 until count) {
                if (!placeOne(tagPlaceables[i])) return null
            }
            if (overflowBadge != null && !placeOne(overflowBadge)) return null
            return placed to (y + lineHeight)
        }

        val full = tryLayout(tagPlaceables.size, null)
        val (finalPlaced, totalHeight) = if (full != null) {
            full
        } else {
            var resolved: Pair<List<Placed>, Int>? = null
            for (shown in (tagPlaceables.size - 1) downTo 0) {
                val remaining = tagPlaceables.size - shown
                val badge = subcompose("overflow_$remaining") {
                    Text(
                        text = "+$remaining",
                        style = MiuixTheme.textStyles.footnote2,
                        color = scheme.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }.first().measure(childConstraints)
                val attempt = tryLayout(shown, badge)
                if (attempt != null) {
                    resolved = attempt
                    break
                }
            }
            resolved ?: (emptyList<Placed>() to 0)
        }

        layout(maxWidth, totalHeight) {
            for (item in finalPlaced) {
                item.placeable.placeRelative(item.x, item.y)
            }
        }
    }
}

@Composable
private fun BookShelfListLeading(
    book: BookEntity,
    selectionMode: Boolean,
    anchor: CoverAnchor,
    hidden: Boolean = false,
) {
    val coverShape = AppShapes.small
    Box(
        Modifier
            .width(Dimens.coverThumbWidth)
            .height(Dimens.coverThumbHeight)
            .graphicsLayer { alpha = if (hidden || anchor.inFlight) 0f else 1f },
    ) {
        BookCover(
            title = book.displayTitle,
            coverModel = book.displayCoverPath,
            // 多选时勾没勾只看行尾的勾选框（HyperOS 编辑模式），书封不再另描一圈强调色
            modifier = Modifier
                .fillMaxSize()
                .onPlaced { anchor.coordinates = it },
            placeholderChars = 2,
            shelfThumbnail = true,
            fixedSize = DpSize(Dimens.coverThumbWidth, Dimens.coverThumbHeight),
            onCoverResult = { state ->
                anchor.coverImage = (state as? AsyncImagePainter.State.Success)?.result?.image
            },
            // 书名是这一行的标题，封面不再进读屏
            contentDescription = null,
        )
        CoverProgressOverlay(book.readingProgress(), coverShape)
        if (book.hidden) {
            Icon(
                AppIcons.Hide,
                contentDescription = "已隐藏",
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(Dimens.gapXS)
                    .size(Dimens.iconSm),
                tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        if (book.newChapterCount > 0 && !selectionMode) {
            Badge(
                modifier = Modifier.align(Alignment.TopEnd)
                // 角标合并进卡片的语义后，读屏只念一个光秃秃的「3」：给它一句完整的话
                .clearAndSetSemantics { contentDescription = "${book.newChapterCount} 章更新" },
                containerColor = MiuixTheme.colorScheme.error,
                contentColor = MiuixTheme.colorScheme.onError,
            ) {
                Text(if (book.newChapterCount > 99) "99+" else "${book.newChapterCount}")
            }
        }
    }
}

/**
 * @param onClick 带上这张封面在窗口里的位置 —— 进书要从「这本书所在的位置」放大展开，
 *   得知道展开的原点在哪。书还没测量出位置时给 null，调用方退回中心展开。
 *   多选模式下调用方会忽略 bounds，只用来切换勾选。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BookCard(
    book: BookEntity,
    selected: Boolean,
    selectionMode: Boolean,
    /** 每行 5 本时格子太窄，最新章不印（见 [ShelfColumns.showsLatestChapter]） */
    showLatestChapter: Boolean,
    titleLines: Int,
    onClick: (CoverAnchor) -> Unit,
    onLongClick: (CoverAnchor) -> Unit,
    modifier: Modifier = Modifier,
    hiddenAnchor: CoverAnchor? = null,
) {
    // 用封面（而不是整张卡片）的位置：展开动画应该从书封长出来，标题那一行不算
    val cover = rememberCoverAnchor(book.id, book.displayCoverPath, CoverSlot.Shelf)
    // 与 BookCover 的 shape 对齐 —— 选中描边若用 medium，封面却是 small，就会看出「框套框」
    val coverShape = AppShapes.small
    // 按下整本书（封面连书名）微微沉下去，HyperOS 桌面图标那种手感；见 sinkOnPress
    val press = remember { MutableInteractionSource() }
    Column(
        // 圆角由 BookCover 裁剪，整列裁剪会切到贴近底边的书名。
        modifier
            .sinkOnPress(press)
            .semantics(mergeDescendants = true) {
                // 多选时整张卡就是一个 Checkbox：读屏报「已选中/未选中」，
                // 而不是「封面装饰图标 + 可点击区」两个焦点。
                if (selectionMode) {
                    role = Role.Checkbox
                    this.selected = selected
                }
            }
            .combinedClickable(
                interactionSource = press,
                indication = null,
                // 平时整张卡就是一个按钮（点开读、长按出菜单）；多选时角色由上面的 Checkbox 给
                role = if (selectionMode) null else Role.Button,
                onClick = { onClick(cover) },
                onLongClick = { onLongClick(cover) },
            )
    ) {
        // 多选时书封原样大小：勾没勾看右上角的勾选框，已选的再压一层淡淡的强调色（HyperOS 相册多选的样子）。
        // 从前进多选整架书先缩一圈（给描边让位），已选的再描一道 4dp 的强调色粗边 —— 缩、描、压三层信号叠在一起，
        // 书架一进多选就像换了一页；粗边配小圆角的封面，也比 HyperOS 的样子重得多
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .graphicsLayer { alpha = if (hiddenAnchor === cover || cover.inFlight) 0f else 1f },
        ) {
            BookCover(
                title = book.displayTitle,
                coverModel = book.displayCoverPath,
                modifier = Modifier
                    .fillMaxSize()
                    .onPlaced { cover.coordinates = it },
                // 默认封面有三行可用，别把书名截半截：「女总裁的全能兵王」take(6) = 「女总裁的全能」
                placeholderChars = 14,
                shelfThumbnail = true,
                onCoverResult = { state ->
                    cover.coverImage = (state as? AsyncImagePainter.State.Success)?.result?.image
                },
                // 卡片下面就印着书名，封面不再进读屏
                contentDescription = null,
            )
            // 多选时让位给勾选：选中态才是那时要看的
            if (!selectionMode) CoverProgressOverlay(book.readingProgress(), coverShape)
            // 已选盖一层 primary 半透明：只看右上角那个小勾，书一多就得挨本找
            if (selectionMode && selected) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .clip(coverShape)
                        .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.20f)),
                )
            }
            // 「显示隐藏的书」开着时，得看得出哪些是隐藏的 —— 否则分不清，会重复隐藏
            if (book.hidden) {
                Icon(
                    AppIcons.Hide,
                    contentDescription = "已隐藏",
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(Dimens.gapXS)
                        .size(Dimens.iconSm),
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            // 追更红点：自从你上次打开之后，新增了几章。
            // 画在封面右上角而不是占一行 —— 网格里每多一行文字，一屏就少一排书
            if (book.newChapterCount > 0 && !selectionMode) {
                Badge(
                    modifier = Modifier.align(Alignment.TopEnd).padding(Dimens.gapXS)
                    // 角标合并进卡片的语义后，读屏只念一个光秃秃的「3」：给它一句完整的话
                    .clearAndSetSemantics { contentDescription = "${book.newChapterCount} 章更新" },
                    containerColor = MiuixTheme.colorScheme.error,
                    contentColor = MiuixTheme.colorScheme.onError,
                ) {
                    Text(if (book.newChapterCount > 99) "99+" else "${book.newChapterCount}")
                }
            }
            // 角标用 Miuix 的圆形勾选框，与 HyperOS 相册多选一致；未选是一枚灰色实心圆，
            // 花封面上也看得见。纯展示：整张卡已经是一个 Checkbox 语义（见上面的 semantics），
            // 它自己再报一个复选框，读屏就成了两个焦点
            if (selectionMode) {
                Checkbox(
                    state = ToggleableState(selected),
                    onClick = null,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(Dimens.gapXS)
                        .clearAndSetSemantics {},
                )
            }
        }
        Text(
            book.displayTitle,
            style = MiuixTheme.textStyles.footnote1,
            maxLines = titleLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = Dimens.gapXS),
        )
        // 最新章节。数据一直存在 BookEntity 里，却从来没画出来过 ——
        // 于是"这本书更到哪了"只能靠点进去看
        if (showLatestChapter && !book.latestChapterTitle.isNullOrBlank()) {
            Text(
                book.latestChapterTitle,
                // 正文性小字不低于 footnote1（13sp）；footnote2 只有 11sp
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 隐藏区展开后的状态胶囊，悬浮在屏幕底部（[FloatingGlassBar]，和多选操作条同一种玻璃）：🔓 隐藏区 ｜ 展开需验证 [开关] ✕。
 *
 * 打开隐藏区 = 就是在看隐藏书，这颗胶囊一直摆在那儿提醒着。**只在已经展开时出现** —— 它的存在本身就是线索，
 * 所以它只能长在你已经进来之后的地方，设置页里一个字都不提隐藏书籍。「展开需验证」因此也挂在这里
 * （进了隐藏区才能改，外人翻设置看不到）；✕ 退出整个隐藏区。
 *
 * 从前是钉在顶栏下面的一张实心白卡：顶栏是渐进模糊的玻璃，书往上滚时在卡的上方、两边是糊的，一钻到卡底下又立刻清楚 ——
 * 一条栏里「糊 / 实心 / 清楚」三层，书像是被卡切开了（被指出「滑动书架有点割裂」），还常驻占掉 72dp。
 * 挪到底部的玻璃胶囊里：书从顶栏和胶囊下面滑过，上下都是玻璃；开关和 ✕ 也到了拇指够得着的地方。
 *
 * 开关那一段整段可点（Switch 只展示，读屏一个焦点，同 [SwitchRow]）；✕ 单独一个按钮。
 * 设备上没有锁屏时开不了锁（无从验证），但**已经开着的锁必须关得掉**：用户删了锁屏密码之后，
 * 偏好里还记着「需验证」，这时把开关置灰，等他哪天重新设上锁屏，锁又悄悄生效了，而他以为早关了。
 */
@Composable
private fun HiddenCapsule(
    visible: Boolean,
    requireAuth: Boolean,
    onToggleAuth: (Boolean) -> Unit,
    onCollapse: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    FloatingGlassBar(visible = visible) { contrast ->
        // 只在胶囊显示时查询锁屏状态，避免侧滑露出普通书架时同步访问系统。
        // 从系统设置回来时刷新。展开前的验证仍由 revealHidden 现查。
        val context = LocalContext.current
        var biometricAvailable by remember(context) { mutableStateOf(BiometricAuth.isAvailable(context)) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            biometricAvailable = BiometricAuth.isAvailable(context)
        }
        val toggleEnabled = visible && (biometricAvailable || requireAuth)
        val description = when {
            biometricAvailable -> "展开需验证"
            requireAuth -> "未设锁屏，验证暂不生效"
            else -> "无法上锁"
        }
        // 保留开关和关闭键，窄屏或大字号时将标题与说明放到同一个可点区域的上下两行。
        val em = with(LocalDensity.current) { MiuixTheme.textStyles.body2.fontSize.toDp() }
        val compact = maxWidth < em * (3 + description.length) + Dimens.touchTarget * 2 + Dimens.iconSm + Dimens.gapXL * 3
        val text = contrast.readable(scheme.onSurface)
        val summary = contrast.readable(scheme.onSurfaceVariantSummary)
        Row(
            Modifier.padding(start = if (compact) Dimens.gapS else Dimens.gapL, end = Dimens.gapXS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!compact) {
                Icon(AppIcons.Unlock, contentDescription = null, tint = text, modifier = Modifier.size(Dimens.iconSm))
                Text(
                    "隐藏区",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = text,
                    modifier = Modifier.padding(start = Dimens.gapXS),
                )
                VerticalDivider(Modifier.padding(horizontal = Dimens.gapM).height(Dimens.iconSm))
            }
            Row(
                Modifier
                    .weight(1f, fill = false)
                    .heightIn(min = Dimens.touchTarget)
                    .squircleClip(AppShapes.radiusMedium)
                    .toggleable(
                        value = requireAuth,
                        enabled = toggleEnabled,
                        role = Role.Switch,
                        onValueChange = onToggleAuth,
                    )
                    .padding(horizontal = Dimens.gapS),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
            ) {
                Column(
                    Modifier.weight(1f, fill = false).padding(vertical = Dimens.gapXS),
                ) {
                    if (compact) {
                        Text("隐藏区", style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.Medium, color = text)
                    }
                    Text(
                        description,
                        style = if (compact) MiuixTheme.textStyles.footnote1 else MiuixTheme.textStyles.body2,
                        color = if (biometricAvailable) text else summary,
                        maxLines = if (compact) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(
                    checked = requireAuth,
                    enabled = toggleEnabled,
                    onCheckedChange = null,
                )
            }
            AppIconButton(onClick = onCollapse, enabled = visible, contentColor = text) {
                Icon(AppIcons.Close, contentDescription = "收起隐藏区")
            }
        }
    }
}

/** 换分组后等新列表最多多久再回顶（见 BookshelfScreen 里的 groupSwitchFrom） */
private const val GROUP_SWITCH_WAIT_MS = 500L

/** 下拉刷新的四段状态字：下拉中 / 过了阈值 / 刷新中 / 完成（顺序是 Miuix PullToRefresh 规定的） */
private val REFRESH_TEXTS = listOf("下拉检查更新", "松开检查更新", "正在检查更新…", "检查完成")

/** 「导入本地书」菜单挂在哪个按钮上（见 BookshelfScreen 里的 importMenuAt） */
private enum class ImportMenuAnchor { TOOLBAR, EMPTY, WELCOME }
