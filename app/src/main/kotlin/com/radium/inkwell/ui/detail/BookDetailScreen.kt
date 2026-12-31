package com.radium.inkwell.ui.detail

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.AppTextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImagePainter
import com.radium.inkwell.ui.nav.BookLaunchSource
import com.radium.inkwell.ui.nav.CoverAnchor
import com.radium.inkwell.ui.nav.CoverSlot
import com.radium.inkwell.ui.nav.rememberCoverAnchor
import com.radium.inkwell.ui.nav.SharedViewReaderBridge
import com.radium.inkwell.ui.reader.EpubTocTarget
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.formatBookRating
import com.radium.inkwell.ui.components.AppSlider
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.AppToolbar
import com.radium.inkwell.ui.components.BackButton
import com.radium.inkwell.ui.components.atBarStart
import com.radium.inkwell.ui.components.headerBarColor
import com.radium.inkwell.ui.components.rememberBarBlurDeferral
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.TocOrderButton
import com.radium.inkwell.ui.components.ToolbarTitle
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.rememberToolbarTitleReveal
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.BookCover
import com.radium.inkwell.ui.components.BookIntro
import com.radium.inkwell.core.util.htmlToPlainText
import com.radium.inkwell.ui.components.ChapterListItem
import com.radium.inkwell.ui.components.CoverHeaderBackground
import com.radium.inkwell.ui.components.rememberCoverHeaderPalette
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.LoadingState
import com.radium.inkwell.ui.components.InteractivePill
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SecondaryButton
import com.radium.inkwell.ui.components.DeterminateProgressBar
import com.radium.inkwell.data.repo.OfflineDownload
import com.radium.inkwell.data.repo.OfflineRange
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.bookshelf.SeriesEditorDialog
import com.radium.inkwell.ui.bookshelf.LocalUpdateSheet
import com.radium.inkwell.data.repo.localBookMimeTypes
import com.radium.inkwell.ui.bookshelf.SeriesEditorVolume
import com.radium.inkwell.ui.bookshelf.ShelfTagsSheet
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppFormField
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.tags.VisibleTagItem
import top.yukonga.miuix.kmp.squircle.squircleSurface
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import com.radium.inkwell.ui.components.animationsEnabled
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun bookDetailBarColor(listState: LazyListState): Color =
    headerBarColor(MiuixTheme.colorScheme.surface) { listState.atBarStart }

@Composable
fun BookDetailScreen(
    onRead: (BookLaunchSource, EpubTocTarget?) -> Unit,
    onBack: () -> Unit,
    onOpenTagManage: () -> Unit = {},
    /** 宽屏 list-detail 并排时隐藏返回；窄屏仍显示 */
    showBack: Boolean = true,
    /** 外部文件导入或继续播放时，封面布局完成后自动进入阅读器。 */
    autoRead: Boolean = false,
    viewModel: BookDetailViewModel,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val tagSnapshot by viewModel.tagSnapshot.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()
    val recovering by viewModel.recovering.collectAsStateWithLifecycle()
    val seriesVolumes by viewModel.seriesVolumes.collectAsStateWithLifecycle()
    val savingSeries by viewModel.savingSeries.collectAsStateWithLifecycle()
    val coverEditor by viewModel.coverEditor.collectAsStateWithLifecycle()
    var showSeriesMenu by remember { mutableStateOf(false) }
    var showLocalMenu by remember { mutableStateOf(false) }
    var confirmSplit by remember { mutableStateOf(false) }
    var showTagEditor by remember { mutableStateOf(false) }
    var showRatingDialog by remember { mutableStateOf(false) }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::recoverLocalFile)
    }
    val replacementPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(viewModel::checkReplacement)
    }
    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri?.let(viewModel::selectLocalCover)
    }
    val snackbar = rememberAppSnackbarHostState()
    CollectMessages(viewModel.messages, snackbar)
    val book = state.book
    val coverAnchor = rememberCoverAnchor(book?.id, book?.displayCoverPath, CoverSlot.Detail)
    val hiddenAnchor by SharedViewReaderBridge.hiddenAnchor.collectAsStateWithLifecycle()
    val windowSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val coverCornerPx = with(density) { AppShapes.radiusSmall.toPx() }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val barCoverPx = remember { floatArrayOf(0f, 0f) }
    var autoReadConsumed by rememberSaveable(autoRead, book?.id) { mutableStateOf(false) }
    val launchRead: (EpubTocTarget?) -> Unit = { target ->
        if (autoRead) autoReadConsumed = true
        val current = state.book
        val source = if (current != null) {
            BookLaunchSource.fromAnchor(
                anchor = coverAnchor,
                windowSize = windowSize,
                title = current.displayTitle,
                cornerRadiusPx = coverCornerPx,
                placeholderChars = 8,
                isRtl = isRtl,
                topCoverPx = barCoverPx[0],
                bottomCoverPx = barCoverPx[1],
            )
        } else {
            BookLaunchSource.Center
        }
        onRead(source, target)
    }
    val latestLaunchRead by rememberUpdatedState(launchRead)
    // 普通章节先写进度再打开。EPUB 直接交给阅读器按原始目录项解析锚点。
    LaunchedEffect(Unit) {
        viewModel.openReader.collect { latestLaunchRead(null) }
    }
    // 外部文件和继续播放没有现成的书架封面锚点。先让详情页完成一次真实布局，
    // 再从详情封面启动 SharedView，避免用屏幕中心的假起点破坏一镜到底。
    LaunchedEffect(autoRead, book?.id) {
        if (!autoRead || autoReadConsumed || book == null) return@LaunchedEffect
        repeat(12) {
            if (coverAnchor.boundsInWindow() != null && !autoReadConsumed) {
                autoReadConsumed = true
                latestLaunchRead(null)
                return@LaunchedEffect
            }
            withFrameNanos { }
        }
        // ROM 不支持或封面迟迟没有布局时仍走现有降级路径，保证导入 / 继续播放可用。
        if (!autoReadConsumed) {
            autoReadConsumed = true
            latestLaunchRead(null)
        }
    }
    var renaming by rememberSaveable(book?.id) { mutableStateOf(false) }
    if (book?.type == BookType.LOCAL_SERIES) {
        seriesVolumes?.let { volumes ->
            SeriesEditorDialog(
                initialTitle = book.title,
                initialVolumes = volumes.map { SeriesEditorVolume(it.bookId, it.title) },
                creating = false,
                saving = savingSeries,
                onDismiss = viewModel::closeSeriesEditor,
                onSave = viewModel::updateSeries,
            )
        }
        if (confirmSplit) {
            AppAlertDialog(
                title = "拆分合订本？",
                text = "会移除这条合订本及其进度，各卷原书和各自的进度仍可在书架查看。",
                onDismissRequest = { confirmSplit = false },
                confirmText = "拆分",
                closeOnConfirm = true,
                onConfirm = { viewModel.splitSeries(onBack) },
            )
        }
    }
    val chapters = state.chapters
    val epubToc = state.epubToc
    val chapterCount = epubToc?.size ?: chapters.size
    val (tocReversed, setTocReversed) = rememberSaveable { mutableStateOf(false) }
    fun reverseIfNeeded(index: Int) = if (tocReversed) chapterCount - 1 - index else index
    val refreshing = state.refreshing
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val motionOn = animationsEnabled()

    // 窄栏，不用大标题栏：这一页的标题就是书名。从前停在顶部时是 32sp 的「书籍详情」压在 20sp 的书名上面 ——
    // 两行标题，大的那行没有信息量。栏里的书名等头部的书名滚到栏底下才淡出来（见 ToolbarTitleReveal）
    val reveal = rememberToolbarTitleReveal(listState)
    // 整页换上封面的强调色（只换 primary 一族，底色不动），见 CoverTintedTheme
    CoverTintedTheme(book?.id, rememberCoverSeed(book?.displayCoverPath)) {
        if (renaming && book != null) {
            EditBookInfoDialog(
                book = book,
                suggestAuthors = viewModel::suggestAuthors,
                onRemoveRecent = viewModel::removeRecentAuthor,
                onDismiss = { renaming = false },
                onSave = { title, author ->
                    viewModel.updateBookInfo(title, author)
                    renaming = false
                },
            )
        }
        if (showRatingDialog && book != null) {
            BookRatingDialog(
                initialRating = book.rating,
                onDismiss = { showRatingDialog = false },
                onSave = { rating ->
                    viewModel.setRating(rating)
                    showRatingDialog = false
                },
            )
        }
        coverEditor?.let { editor ->
            BookCoverEditorSheet(
                state = editor,
                onQuery = viewModel::setCoverQuery,
                onSearch = viewModel::searchCovers,
                onStop = viewModel::stopCoverSearch,
                onSelect = viewModel::selectCover,
                onPickLocal = { coverPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onSave = viewModel::saveCover,
                onDismiss = viewModel::closeCoverEditor,
            )
        }
        LocalUpdateSheet(viewModel.localUpdates)
        AppScaffold(
            deferBarBlur = rememberBarBlurDeferral(listState),
            maxContentWidth = androidx.compose.ui.unit.Dp.Unspecified,
            topBar = {
                // 双栏布局里详情页是右侧面板，没有返回键。
                // 顶栏是页面底色的玻璃：停在顶部时它糊的就是头部最上面那截封面，从上往下渐渐变清、化进头部（见 barBlur）
                AppToolbar(
                    modifier = reveal.bar,
                    containerColor = bookDetailBarColor(listState),
                    navigationIcon = if (showBack) {
                        { BackButton(onClick = onBack) }
                    } else {
                        null
                    },
                    actions = {
                        if (book != null && book.inShelf && !book.deleted && !book.hidden &&
                            book.type in BookType.LOCAL_TXT..BookType.LOCAL_MOBI && !state.missingLocalFile) {
                            Box {
                                AppIconButton(onClick = { showLocalMenu = true }) {
                                    Icon(AppIcons.More, contentDescription = "本地书籍操作")
                                }
                                AppDropdownMenu(
                                    expanded = showLocalMenu,
                                    onDismissRequest = { showLocalMenu = false },
                                    items = listOf(AppMenuItem("替换本地文件", onClick = { replacementPicker.launch(localBookMimeTypes()) })),
                                )
                            }
                        }
                        if (book?.type == BookType.LOCAL_SERIES) {
                            Box {
                                AppIconButton(onClick = { showSeriesMenu = true }, enabled = !savingSeries) {
                                    Icon(AppIcons.More, contentDescription = "分卷管理")
                                }
                                AppDropdownMenu(
                                    expanded = showSeriesMenu,
                                    onDismissRequest = { showSeriesMenu = false },
                                    items = listOf(
                                        AppMenuItem("管理分卷", onClick = viewModel::loadSeriesEditor),
                                        AppMenuItem("拆分合订本", onClick = { confirmSplit = true }),
                                    ),
                                )
                            }
                        }
                        if (book?.type == BookType.NET) {
                            AppIconButton(
                                onClick = { viewModel.refresh() },
                                enabled = !refreshing,
                                // 刷新中图标换成转圈，名字跟着它走：转圈本身没有名字
                                modifier = if (refreshing) Modifier.semantics { contentDescription = "正在刷新目录" } else Modifier,
                            ) {
                                if (refreshing) {
                                    AppLoadingIndicator(size = Dimens.buttonSpinner)
                                } else {
                                    Icon(AppIcons.Refresh, contentDescription = "刷新目录")
                                }
                            }
                        }
                    },
                ) {
                    ToolbarTitle(book?.displayTitle.orEmpty(), Modifier.graphicsLayer { alpha = reveal.titleAlpha })
                }
            },
            snackbarHost = { AppSnackbarHost(snackbar) },
        ) { padding ->
            val b = book
            if (b == null) {
                if (state.loaded) {
                    EmptyState(
                        icon = AppIcons.Report,
                        title = "书籍不存在",
                        hint = "它可能已被删除",
                        actionLabel = "返回",
                        onAction = onBack,
                        modifier = Modifier.padding(padding),
                    )
                } else {
                    LoadingState(Modifier.padding(padding))
                }
                return@AppScaffold
            }

            // 当前章在目录里的位置由 ViewModel 在后台算好正序下标，倒序时 O(1) 映射，避免主线程 O(N) 扫描。
            val currentPos = if (state.currentChapterPos < 0) -1 else reverseIfNeeded(state.currentChapterPos)
            val cachedCount = state.cachedCount
            // 只让开两侧：内容滚到玻璃顶栏与手势条下面（见 AppScaffold）。顶栏高度不进 contentPadding，
            // 而是垫在头部的**封面底里面**（Header 的 topInset）—— 封面一直铺到顶栏底下，顶栏糊的就是它，
            // 停在顶部时栏和头部之间不是一道页面底色的空白
            barCoverPx[0] = with(density) { padding.calculateTopPadding().toPx() }
            barCoverPx[1] = with(density) { padding.calculateBottomPadding().toPx() }
            LazyColumn(
                Modifier.fillMaxSize().padding(padding.horizontalOnly()).pageScroll(),
                state = listState,
                contentPadding = PaddingValues(bottom = padding.calculateBottomPadding()),
                overscrollEffect = null,
            ) {
                item {
                    Header(
                        book = b,
                        plainIntro = state.plainIntro,
                        bookTags = tagSnapshot.bookVisibleTags[b.id].orEmpty(),
                        coverAnchor = coverAnchor,
                        hideCover = hiddenAnchor === coverAnchor,
                        titleModifier = reveal.title,
                        topInset = padding.calculateTopPadding(),
                        chapterCount = chapterCount.takeIf { it > 0 } ?: b.totalChapters,
                        currentTitle = epubToc?.getOrNull(state.currentChapterPos)?.title
                            ?: chapters.getOrNull(state.currentChapterPos)?.title,
                        cachedCount = cachedCount,
                        download = download,
                        onRead = {
                            if (state.missingLocalFile) filePicker.launch(arrayOf("*/*")) else launchRead(null)
                        },
                        missingLocalFile = state.missingLocalFile,
                        recovering = recovering,
                        onStartDownload = viewModel::startDownload,
                        onResumeDownload = viewModel::resumeDownload,
                        onCancelDownload = viewModel::cancelDownload,
                        onEditCover = viewModel::openCoverEditor,
                        onRename = { renaming = true },
                        onEditRating = { showRatingDialog = true },
                        onEditTags = { showTagEditor = true },
                    )
                }
                item {
                    val topInset = with(LocalDensity.current) { padding.calculateTopPadding().roundToPx() }
                    val currentVisible by remember(listState, currentPos, topInset) {
                        derivedStateOf {
                            if (currentPos < 0) return@derivedStateOf false
                            val layout = listState.layoutInfo
                            layout.visibleItemsInfo.any { row ->
                                row.index == TOC_FIRST_ITEM + currentPos &&
                                    row.offset >= topInset &&
                                    row.offset + row.size <= layout.viewportEndOffset - layout.afterContentPadding
                            }
                        }
                    }
                    // 分组小标题，和设置页、书源页的一样（从前是 16sp 的一行字 + 分隔线）
                    SectionHeader(
                        // 章节表还没读到时先用书行上记的章数，别闪一下「共 0 章」
                        "目录 · 共 ${if (state.chaptersLoaded) chapterCount else b.totalChapters} 章",
                        // 读到第 1500 章时当前章虽然高亮，从前得手动滑很远才看得到。不在进页时自动滚过去：
                        // 那会把封面、简介和「继续阅读」推出屏幕。上面留两行，看得出前后是哪几章
                        trailing = if (chapterCount > 1 || currentPos >= 0) {
                            {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (currentPos >= 0 && !currentVisible) {
                                        AppTextButton("定位当前章", onClick = {
                                            val target = TOC_FIRST_ITEM + (currentPos - 2).coerceAtLeast(0)
                                            scope.launch {
                                                if (motionOn) listState.animateScrollToItem(target) else listState.scrollToItem(target)
                                            }
                                        })
                                    }
                                    if (chapterCount > 1) {
                                        TocOrderButton(reversed = tocReversed, onToggle = { setTocReversed(!tocReversed) })
                                    }
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
                when {
                    // 还在读章节表：留白，别先画「没有章节」再换成目录
                    !state.chaptersLoaded -> Unit
                    refreshing && chapterCount == 0 -> {
                        item {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(Dimens.gapXXL),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                AppLoadingIndicator(size = Dimens.iconMd)
                                Spacer(Modifier.height(Dimens.gapM))
                                Text(
                                    "正在获取目录…",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                    chapterCount == 0 -> {
                        item {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(Dimens.gapXXL),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    if (b.type == BookType.NET) "目录还没加载" else "这本书没有章节",
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                if (b.type == BookType.NET) {
                                    AppTextButton(
                                        text = "重新获取",
                                        onClick = { viewModel.refresh() },
                                        enabled = !refreshing,
                                    )
                                }
                            }
                        }
                    }
                    else -> {
                        // 整个目录装进一张卡（灰底白卡，同书架列表、搜索结果），从前是一章一张小卡、卡间留缝
                        // 同一份正文可有多个锚点。列表 key 和点击目标都用正序目录下标。
                        items(chapterCount, key = { i ->
                            val index = reverseIfNeeded(i)
                            if (epubToc != null) index else chapters[index].index
                        }) { i ->
                            val index = reverseIfNeeded(i)
                            val entry = epubToc?.get(index)
                            ChapterListItem(
                                title = entry?.title ?: chapters[index].title,
                                titleIndent = Dimens.gapM * (entry?.level ?: 0).coerceIn(0, 4),
                                selected = i == currentPos,
                                enabled = !state.missingLocalFile,
                                // 读过的变灰：一眼看出读到哪、后面还剩多少（同阅读页的目录面板）
                                read = if (entry != null) index < state.currentChapterPos
                                    else b.readAt > 0 && chapters[index].index < b.readChapterIndex,
                                onClick = {
                                    // 用渲染这一项时的书行。点击回调执行时，最新状态可能已经换了文件。
                                    if (entry != null) launchRead(EpubTocTarget(index, b.localPath?.substringAfterLast('/')))
                                    else viewModel.openChapter(chapters[index].index, b.localPath)
                                },
                                modifier = Modifier.groupedCardItem(i, chapterCount),
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(Dimens.gapXL)) }
            }
            if (showTagEditor) {
                ShelfTagsSheet(
                    books = listOf(b),
                    snapshot = tagSnapshot,
                    onDismiss = { showTagEditor = false },
                    onSave = viewModel::editTags,
                    onQuickAddTag = { name, groupId, onCreated ->
                        viewModel.quickAddTag(name, groupId, onCreated)
                    },
                    onOpenTagManage = onOpenTagManage,
                )
            }
        }
    }
}

@Composable
private fun EditBookInfoDialog(
    book: BookEntity,
    suggestAuthors: (Flow<String>) -> Flow<AuthorSuggestions>,
    onRemoveRecent: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: (customTitle: String?, customAuthor: String?) -> Unit,
) {
    var titleDraft by rememberSaveable(book.id) { mutableStateOf(book.displayTitle) }
    var authorDraft by rememberSaveable(book.id) { mutableStateOf(book.displayAuthor) }
    AppAlertDialog(
        title = "编辑书籍信息",
        bodyMaxHeight = Dimens.sheetEditorMaxHeight,
        confirmText = "保存",
        confirmEnabled = titleDraft.isNotBlank(),
        closeOnConfirm = true,
        onDismissRequest = onDismiss,
        onConfirm = {
            val resolvedTitle = titleDraft.trim().takeUnless { it == book.title }
            // 原作者也可能是刚选中的候选。保留选择给最近记录，写库时由 BookDao 去掉与原值相同的覆盖。
            onSave(resolvedTitle, authorDraft.trim())
        },
    ) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            focus.requestFocus()
        }
        Column {
            AppFormField(
                modifier = Modifier.focusRequester(focus),
                value = titleDraft,
                onValueChange = { titleDraft = it },
                label = "显示书名",
                placeholder = "输入书名",
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                trailingIcon = {
                    if (titleDraft.isNotEmpty()) AppIconButton(onClick = { titleDraft = "" }) {
                        Icon(AppIcons.Clear, contentDescription = "清空书名")
                    }
                },
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "原书名　${book.title}",
                    modifier = Modifier.weight(1f).padding(start = Dimens.gapM),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AppTextButton("恢复原名", onClick = { titleDraft = book.title }, enabled = titleDraft != book.title)
            }
            BookAuthorField(
                book = book,
                value = authorDraft,
                onValueChange = { authorDraft = it },
                suggestAuthors = suggestAuthors,
                onRemoveRecent = onRemoveRecent,
            )
        }
    }
}

@Composable
private fun BookRatingDialog(
    initialRating: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit,
) {
    var draft by rememberSaveable(initialRating) {
        mutableStateOf(if (initialRating in 1..10) initialRating else 8)
    }
    val scheme = MiuixTheme.colorScheme
    val ratingText = formatBookRating(draft)
    val ratingHint = when (draft) {
        0 -> "未评分"
        in 1..2 -> "较差 · 不太推荐"
        in 3..4 -> "一般 · 勉强可读"
        in 5..6 -> "还行 · 值得一试"
        in 7..8 -> "推荐 · 整体很不错"
        else -> "力荐 · 值得收藏重读"
    }
    AppAlertDialog(
        title = "为这本书评分",
        confirmText = "保存",
        dismissText = if (initialRating > 0) "清除评分" else "取消",
        closeOnConfirm = true,
        onDismissRequest = onDismiss,
        onDismiss = if (initialRating > 0) ({ onSave(0) }) else onDismiss,
        onConfirm = { onSave(draft) },
    ) {
        val popupGlass = LocalPopupGlass.current
        val inactiveBg = popupGlass?.pillButtonColor ?: scheme.secondaryVariant
        val inactiveBorder = popupGlass?.pillButtonBorder ?: Color.Transparent
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimens.gapM),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = if (draft > 0) "$ratingText / 5.0" else "未评分",
                    style = MiuixTheme.textStyles.title2,
                    color = scheme.primary,
                )
                Text(
                    text = ratingHint,
                    style = MiuixTheme.textStyles.footnote1,
                    color = scheme.onSurfaceVariantSummary,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (star in 1..5) {
                    val fullValue = star * 2
                    val halfValue = fullValue - 1
                    val fill = when {
                        draft >= fullValue -> 1f
                        draft == halfValue -> 0.5f
                        else -> 0f
                    }
                    val lit = fill > 0f
                    InteractivePill(
                        onClick = {
                            // 同一颗星再点一次在整星与半星间切换，单手即可点出任意 0.5 分档
                            draft = if (draft == fullValue) halfValue else fullValue
                        },
                        containerColor = if (lit) scheme.tertiaryContainer else inactiveBg,
                        borderColor = if (lit) Color.Transparent else inactiveBorder,
                        cornerRadius = AppShapes.radiusMedium,
                        minPillHeight = Dimens.buttonMinHeight,
                        contentPadding = PaddingValues(horizontal = Dimens.gapM, vertical = Dimens.gapXS),
                        modifier = Modifier.semantics {
                            contentDescription = "$star 星"
                        },
                    ) {
                        RatingStarGlyph(
                            fill = fill,
                            filledColor = scheme.onTertiaryContainer,
                            emptyColor = scheme.onSurfaceVariantSummary.copy(alpha = 0.35f),
                            modifier = Modifier.size(Dimens.iconMd),
                        )
                    }
                }
            }
            AppSlider(
                value = draft.toFloat(),
                onValueChange = { draft = it.toInt().coerceIn(1, 10) },
                valueRange = 1f..10f,
                steps = 8,
                label = "评分滑动条，当前 $ratingText 分",
                height = Dimens.sliderCompact,
            )
        }
    }
}

/** 自绘五角星（支持 0 / 0.5 / 1 填充），不依赖系统字库里的半星字符，避免部分 Android 字体缺字显示方框。 */
@Composable
private fun RatingStarGlyph(
    fill: Float,
    filledColor: Color,
    emptyColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val outerR = size.minDimension * 0.48f
        val innerR = outerR * 0.42f
        val path = Path().apply {
            for (i in 0 until 10) {
                val r = if (i % 2 == 0) outerR else innerR
                val angle = -PI / 2.0 + i * PI / 5.0
                val x = cx + (r * cos(angle)).toFloat()
                val y = cy + (r * sin(angle)).toFloat()
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
            close()
        }
        drawPath(path, color = emptyColor)
        if (fill >= 1f) {
            drawPath(path, color = filledColor)
        } else if (fill > 0f) {
            clipRect(right = size.width * fill) {
                drawPath(path, color = filledColor)
            }
        }
    }
}

private fun offlineRangeHint(range: OfflineRange): String = when (range) {
    OfflineRange.NEXT_50 -> "从读到的这一章起，往后 50 章"
    OfflineRange.TO_END -> "从读到的这一章起，一直到最后一章"
    OfflineRange.WHOLE_BOOK -> "从第一章到最后一章。章多的书要好一会儿"
}

/**
 * 头部：封面、书名、阅读与缓存按钮、简介。玻璃态将封面模糊后渐隐至页面底色，实色态只保留前景封面。
 *
 * [topInset]（顶栏高度）垫在封面底**里面**：封面一直铺到玻璃顶栏底下，顶栏糊的就是它。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(
    book: BookEntity,
    plainIntro: String,
    bookTags: List<VisibleTagItem>,
    coverAnchor: CoverAnchor,
    hideCover: Boolean,
    /** 挂在书名上：它滚到栏底下以后，栏里才淡出书名（ToolbarTitleReveal） */
    titleModifier: Modifier,
    topInset: Dp,
    chapterCount: Int,
    currentTitle: String?,
    cachedCount: Int,
    download: OfflineDownload?,
    onRead: () -> Unit,
    missingLocalFile: Boolean,
    recovering: Boolean,
    onStartDownload: (OfflineRange) -> Unit,
    onResumeDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onEditCover: () -> Unit,
    onRename: () -> Unit,
    onEditRating: () -> Unit,
    onEditTags: () -> Unit,
) {
    var artwork by remember(book.id, book.displayCoverPath) { mutableStateOf<Painter?>(null) }
    val palette = rememberCoverHeaderPalette()
    Box {
        // 底的终点是页面底 surface（Miuix 的分层），与 Scaffold 画布同色，化进去不留边
        CoverHeaderBackground(book.displayTitle, artwork, Modifier.matchParentSize(), palette)
        // 左右与下面目录卡的边对齐（listHorizontal）：封面、按钮、简介和目录卡是一条竖线。
        // 从前是 screenPadding（20dp），比目录卡（16dp）往里缩一截，两个按钮比下面的卡窄
        Column(
            Modifier
                .padding(top = topInset)
                .padding(horizontal = Dimens.listHorizontal, vertical = Dimens.screenPadding),
            verticalArrangement = Arrangement.spacedBy(Dimens.gapL),
        ) {
            Row {
                BookCover(
                    title = book.displayTitle,
                    coverModel = book.displayCoverPath,
                    modifier = Modifier
                        .size(
                            width = Dimens.coverDetailWidth,
                            height = Dimens.coverDetailHeight,
                        )
                        .graphicsLayer { alpha = if (hideCover || coverAnchor.inFlight) 0f else 1f }
                        .onPlaced { coverAnchor.coordinates = it },
                    placeholderChars = 8,
                    fixedSize = DpSize(Dimens.coverDetailWidth, Dimens.coverDetailHeight),
                    // 磁盘命中直接显示，不在 120Hz 进场滑入途中跑逐帧淡入动画、反复触发页面重绘。
                    shelfThumbnail = true,
                    onCoverResult = { result ->
                        val success = result as? AsyncImagePainter.State.Success
                        artwork = success?.painter
                        coverAnchor.coverImage = success?.result?.image
                    },
                    // 书名就在右边，封面不再进读屏
                    contentDescription = null,
                )
                Column(Modifier.padding(start = Dimens.gapL).align(Alignment.CenterVertically)) {
                    Text(
                        book.displayTitle,
                        modifier = titleModifier,
                        style = MiuixTheme.textStyles.title3,
                        color = palette.title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (book.displayAuthor.isNotBlank()) {
                        Text(
                            book.displayAuthor,
                            style = MiuixTheme.textStyles.body2,
                            color = palette.summary,
                        )
                    }
                    Text(
                        if (currentTitle.isNullOrBlank()) "共 $chapterCount 章" else "读到 · $currentTitle",
                        style = MiuixTheme.textStyles.footnote1,
                        color = palette.summary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row {
                        AppTextButton("换封面", onClick = onEditCover, contentColor = palette.action)
                        AppTextButton(onClick = onRename, contentColor = palette.action) {
                            Icon(AppIcons.Edit, contentDescription = null, modifier = Modifier.size(Dimens.iconSm))
                            Text("编辑信息", modifier = Modifier.padding(start = Dimens.gapXS), style = MiuixTheme.textStyles.body2)
                        }
                    }
                }
            }
            val readLabel = when {
                recovering -> "正在校验原文件…"
                missingLocalFile -> "选择原文件"
                book.readAt > 0 -> "继续阅读"
                else -> "开始阅读"
            }
            if (book.type == BookType.NET) {
                val running = download?.running == true
                var offlineMenuOpen by remember { mutableStateOf(false) }
                Row(horizontalArrangement = Arrangement.spacedBy(Dimens.gapM)) {
                    PrimaryButton(text = readLabel, onClick = onRead, modifier = Modifier.weight(1f))
                    // 缓存范围从按钮上弹出来选（每项下面一行说明从哪缓存到哪）
                    Box(Modifier.weight(1f)) {
                        SecondaryButton(
                            text = if (running) "缓存中…" else "离线缓存",
                            onClick = { offlineMenuOpen = true },
                            enabled = !running,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        AppDropdownMenu(
                            expanded = offlineMenuOpen,
                            onDismissRequest = { offlineMenuOpen = false },
                            items = OfflineRange.entries.map { range ->
                                AppMenuItem(
                                    text = range.label,
                                    summary = offlineRangeHint(range),
                                    onClick = { onStartDownload(range) },
                                )
                            },
                        )
                    }
                }
                OfflineStatus(download, cachedCount, chapterCount, onCancelDownload, onResumeDownload, palette.action, palette.summary)
            } else {
                PrimaryButton(text = readLabel, onClick = onRead, enabled = !recovering, modifier = Modifier.fillMaxWidth())
            }
            if (book.inShelf && !book.deleted) {
                val scheme = MiuixTheme.colorScheme
                val ratingText = formatBookRating(book.rating)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    InteractivePill(
                        onClick = onEditRating,
                        containerColor = if (ratingText.isNotEmpty()) scheme.tertiaryContainer else scheme.secondaryVariant,
                        cornerRadius = AppShapes.radiusMedium,
                        minPillHeight = Dimens.compactChoiceHeight,
                    ) {
                        Text(
                            text = if (ratingText.isNotEmpty()) "★ $ratingText 分" else "☆ 评分",
                            style = MiuixTheme.textStyles.footnote1,
                            color = if (ratingText.isNotEmpty()) scheme.onTertiaryContainer else palette.action,
                            maxLines = 1,
                        )
                    }
                    for (tag in bookTags) {
                        InteractivePill(
                            onClick = onEditTags,
                            containerColor = scheme.tertiaryContainer,
                            cornerRadius = AppShapes.radiusMedium,
                            minPillHeight = Dimens.compactChoiceHeight,
                        ) {
                            Text(
                                text = tag.name,
                                style = MiuixTheme.textStyles.footnote1,
                                color = scheme.onTertiaryContainer,
                                maxLines = 1,
                            )
                        }
                    }
                    InteractivePill(
                        onClick = onEditTags,
                        containerColor = scheme.secondaryVariant,
                        cornerRadius = AppShapes.radiusMedium,
                        minPillHeight = Dimens.compactChoiceHeight,
                        horizontalArrangement = Arrangement.spacedBy(Dimens.strokeThick),
                    ) {
                        Icon(
                            AppIcons.Add,
                            contentDescription = null,
                            tint = palette.action,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = if (bookTags.isEmpty()) "添加标签" else "管理标签",
                            style = MiuixTheme.textStyles.footnote1,
                            color = palette.action,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (plainIntro.isNotBlank()) {
                BookIntro(plainIntro, actionColor = palette.action, titleColor = palette.title, bodyColor = palette.body)
            }
        }
    }
}

/**
 * 缓存状态一行：在缓存时是进度条 + 停止；停下来以后说一句结果；平时只报「已缓存多少章」，
 * 一章都没缓存就什么都不说（大多数书从没缓存过，没必要每本都挂一行「已缓存 0 章」）。
 */
@Composable
private fun OfflineStatus(
    download: OfflineDownload?,
    cachedCount: Int,
    chapterCount: Int,
    onCancel: () -> Unit,
    onResume: () -> Unit,
    actionColor: Color,
    muted: Color,
) {
    when {
        download?.running == true -> Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "正在缓存 ${download.done} / ${download.total} 章" +
                        if (download.failed > 0) "，${download.failed} 章未缓存完整" else "",
                    style = MiuixTheme.textStyles.footnote1,
                    color = muted,
                    modifier = Modifier.weight(1f),
                )
                AppTextButton("停止", onClick = onCancel, contentColor = actionColor)
            }
            DeterminateProgressBar(
                progress = if (download.total == 0) 0f else (download.done + download.failed).toFloat() / download.total,
            )
            // 从前写在选范围的面板顶上；范围改成按钮上弹出的列表后放不下长说明，挪到正在缓存时 ——
            // 这时候用户才会想「能不能先走开」「重复的会不会再下一遍」
            Text(
                if (download.textOnly) "离开这一页也会接着缓存正文。中断后可以继续原范围"
                else "离开这一页也会接着缓存正文和插图。中断后可以继续原范围",
                style = MiuixTheme.textStyles.footnote1,
                color = muted,
            )
        }
        download != null -> Row(verticalAlignment = Alignment.CenterVertically) {
            val summary = when {
                download.stoppedBecause != null -> download.stoppedBecause
                download.failed > 0 && download.textOnly -> "${download.failed} 章正文未缓存"
                download.failed > 0 -> "${download.failed} 章未缓存完整，其中 ${download.imageFailures} 章只缺插图"
                download.canResume -> "可继续缓存原范围（${download.total} 章）"
                download.textOnly -> "本次正文已缓存"
                else -> "本次正文和插图已缓存"
            }
            Text(summary, Modifier.weight(1f), style = MiuixTheme.textStyles.footnote1, color = muted)
            if (download.canResume) AppTextButton("继续缓存", onClick = onResume, contentColor = actionColor)
        }
        cachedCount > 0 -> Text(
            "已缓存 $cachedCount / $chapterCount 章",
            style = MiuixTheme.textStyles.footnote1,
            color = muted,
        )
    }
}

/** 目录列表里第一章所在的位置：前面是头部与「目录」标题两项 */
private const val TOC_FIRST_ITEM = 2
