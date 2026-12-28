package com.radium.inkwell.ui.search

import androidx.compose.ui.unit.Dp
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.AppTextTabs
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.BackButton
import com.radium.inkwell.ui.components.DeterminateProgressBar
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.AppToolbar
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.animationsEnabled
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.data.prefs.normalizeSearchKeyword
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.BookListRow
import com.radium.inkwell.ui.components.ChipRow
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.ErrorState
import com.radium.inkwell.ui.components.SearchField
import com.radium.inkwell.ui.components.animationsEnabled
import com.radium.inkwell.ui.components.expandEnter
import com.radium.inkwell.ui.components.expandExit
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.explore.ExploreContent
import com.radium.inkwell.ui.explore.ExploreSourceCapsule
import com.radium.inkwell.ui.explore.ExploreSourceSheet
import com.radium.inkwell.ui.explore.ExploreViewModel
import com.radium.inkwell.ui.theme.AppTheme
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.nav.BookLaunchSource
import com.radium.inkwell.ui.nav.CoverSlot
import com.radium.inkwell.ui.nav.rememberCoverAnchor
import com.radium.inkwell.ui.nav.SharedViewReaderBridge
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenBook: (String, BookLaunchSource) -> Unit,
    onOpenPreview: (List<SearchResult>) -> Unit,
    onOpenSourceManage: () -> Unit,
    viewModel: SearchViewModel,
    exploreViewModel: ExploreViewModel,
    initiallyExplore: Boolean = false,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hiddenAnchor by SharedViewReaderBridge.hiddenAnchor.collectAsStateWithLifecycle()
    val shelfResults by viewModel.shelfResults.collectAsStateWithLifecycle()
    val exploreState by exploreViewModel.state.collectAsStateWithLifecycle()
    val snackbar = rememberAppSnackbarHostState()
    CollectMessages(viewModel.messages, snackbar)
    CollectMessages(exploreViewModel.messages, snackbar)
    var confirmClearHistory by rememberSaveable { mutableStateOf(false) }
    var exploreSelected by rememberSaveable { mutableStateOf(initiallyExplore) }
    val exploreAvailable = exploreState.sources.isNotEmpty()
    val showExplore = exploreSelected && exploreAvailable
    var sourceSheetOpen by remember(showExplore) { mutableStateOf(false) }
    var sourceBarHeight by remember { mutableStateOf(0.dp) }
    val tabState = rememberSaveableStateHolder()
    LaunchedEffect(exploreState.sourcesLoaded, exploreAvailable) {
        if (exploreState.sourcesLoaded && !exploreAvailable) exploreSelected = false
    }
    if (showExplore) {
        DisposableEffect(exploreViewModel) {
            exploreViewModel.setBrowsing(true)
            onDispose { exploreViewModel.setBrowsing(false) }
        }
    }

    // 输入框同步出字，筛选在后台完成。只展示与框内关键词一致的那一批书。
    val query = viewModel.query
    val shelfKeyword = remember(query) { normalizeSearchMatch(query) }
    val shelfMatches = shelfResults?.takeIf { it.keyword == shelfKeyword }
    val shelfBooks = shelfMatches?.books.orEmpty()
    val showHistory = shelfKeyword.isEmpty() && state.history.isNotEmpty()
    val isOnlineQuery = !showExplore && shelfKeyword.isNotEmpty() &&
        normalizeSearchKeyword(query) == state.submittedKeyword
    val showOnlineResults = isOnlineQuery && (state.searching || state.searchPaused ||
        state.results.isNotEmpty() || state.hasMore || state.loadingMore)
    val showOnlineEmpty = isOnlineQuery && !showOnlineResults && (state.allFailed || state.sourceCount > 0)
    val useOnlineScroll = isOnlineQuery && (showOnlineResults || shelfBooks.isNotEmpty())

    // 编辑关键词时从书架命中的第一本开始，不改上一次在线结果的位置。
    val shelfListState = key(shelfKeyword) { rememberLazyListState() }
    val scrollScope = rememberCoroutineScope()
    // 滚动位置活在 ViewModel：进详情再返回时 Composable 会重建，但 VM 还在返回栈上。
    // 初值从 VM 读；滑动过程持续写回。只有 searchId/sortId 相对上次钉顶变了才滚回顶 ——
    // 否则 LaunchedEffect 在「返回重建」时也会再跑一遍，把位置冲成 0。
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = viewModel.listIndex,
        initialFirstVisibleItemScrollOffset = viewModel.listOffset,
    )
    LaunchedEffect(listState, useOnlineScroll) {
        if (!useOnlineScroll) return@LaunchedEffect
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.isScrollInProgress,
            )
        }.collect { (index, offset, scrolling) ->
            if (scrolling) viewModel.noteUserScrolled()
            viewModel.noteScroll(index, offset)
        }
    }
    LaunchedEffect(state.searchId, state.sortId, useOnlineScroll) {
        if (useOnlineScroll && viewModel.consumeScrollToTopIfNeeded(state.searchId, state.sortId)) {
            listState.scrollToItem(0)
        }
    }
    // LazyColumn 会保留首个可见项。首轮补齐时，尚未滚动的用户应看到最新的第一条。
    LaunchedEffect(state.results.firstOrNull()?.key, useOnlineScroll) {
        if (useOnlineScroll && state.results.isNotEmpty() && state.page == 1 && !viewModel.userScrolled) {
            listState.scrollToItem(0)
            viewModel.noteScroll(0, 0)
        }
    }

    // 与书架/设置同一套画布：灰底白卡（Miuix 的页面底 surface 上放卡片色的结果行）
    val pageColor = settingsPageColor()
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val submitSearch = {
        exploreSelected = false
        keyboard?.hide()
        focusManager.clearFocus()
        viewModel.search()
    }
    // 进搜索页就是来打字的：还没搜过、框里也是空的就直接把光标放进去，不必再点一下输入框。
    // 从预览页返回（已经搜过）不抢焦点，别平白把键盘弹出来挡住结果
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (!exploreSelected && state.searchId == 0 && query.isEmpty()) searchFocus.requestFocus()
    }

    AppScaffold(
        avoidIme = true,
        containerColor = pageColor,
        // 从「发现」切回居中空态时，等来源胶囊退场再停止取样，避免它滑出前先变成实色。
        blurBars = showExplore || showHistory || shelfBooks.isNotEmpty() || showOnlineResults || sourceBarHeight > 0.dp,
        topBar = {
            // 留窄栏：标题位放的是输入框。换成 AppTopBar 的大标题，输入框没处放 ——
            // 大标题那一行只收文字，Miuix 的顶栏标题也只收字符串
            AppToolbar(
                navigationIcon = {
                    BackButton(onClick = onBack)
                },
                containerColor = pageColor,
                actions = {
                    AppIconButton(
                        onClick = submitSearch,
                        enabled = shelfKeyword.isNotEmpty(),
                    ) {
                        Icon(AppIcons.Search, contentDescription = "在线搜索")
                    }
                },
                // 进度条、暂停条、数量/排序条都钉在顶栏里：结果列表从它们下面滚过去、一起被毛玻璃盖住，
                // 而不是在列表顶上永远挡着一截
                bottomContent = {
                    if (exploreAvailable) {
                        AppTextTabs(
                            labels = listOf("搜索", "发现"),
                            selectedIndex = if (showExplore) 1 else 0,
                            onSelect = { index ->
                                if (index == 1) {
                                    keyboard?.hide()
                                    focusManager.clearFocus()
                                }
                                exploreSelected = index == 1
                            },
                            modifier = Modifier.padding(horizontal = Dimens.listHorizontal),
                        )
                    }
                    if (showExplore && exploreState.categories.size > 1) {
                        ChipRow(
                            options = exploreState.categories,
                            selectedIndex = exploreState.categoryIndex,
                            onSelect = exploreViewModel::selectCategory,
                            contentPadding = PaddingValues(horizontal = Dimens.listHorizontal),
                        )
                    }
                    if (isOnlineQuery) {
                        AnimatedVisibility(
                            visible = state.searching || state.searchPaused,
                            enter = expandEnter(),
                            exit = expandExit(),
                        ) {
                            Column {
                                DeterminateProgressBar(
                                    progress = if (state.sourceCount == 0) 0f else state.doneCount.toFloat() / state.sourceCount,
                                )
                                if (state.searchPaused) {
                                    SearchPauseBar(
                                        // 提前结束要说清楚是「找到了」而不是「卡住了」，还剩多少源没搜
                                        label = if (state.earlyStopped) "已找到这本书，还有 ${state.pausedRemaining} 个来源没搜"
                                        else "搜索已暂停",
                                        onResume = viewModel::resumeSearch,
                                    )
                                }
                            }
                        }
                        if (showOnlineResults) {
                            // 列表上方一条：左侧数量、右侧当前排序。不塞进标题行 ——
                            // 那一行已经是搜索框 + 搜索按钮，再加排序图标会挤成一团。
                            SearchSortBar(
                                count = state.results.size,
                                sort = state.sort,
                                searching = state.searching,
                                onSelectSort = viewModel::setSort,
                            )
                        }
                    }
                },
            ) {
                SearchField(
                    // 读 VM 里同步更新的那份，不读 StateFlow（理由见 SearchViewModel.query）
                    value = query,
                    onValueChange = viewModel::setQuery,
                    placeholder = "书名 / 作者",
                    onSearch = submitSearch,
                    modifier = Modifier
                        .padding(end = Dimens.gapS)
                        .focusRequester(searchFocus)
                        .onFocusChanged { if (it.isFocused) exploreSelected = false },
                )
            }
        },
        snackbarHost = { AppSnackbarHost(snackbar) },
        floatingToolbar = {
            ExploreSourceCapsule(
                visible = showExplore,
                sourceName = exploreState.currentSource?.name.orEmpty(),
                onClick = { sourceSheetOpen = true },
                onHeightChange = { sourceBarHeight = it },
            )
        },
    ) { padding ->
        if (showExplore) {
            tabState.SaveableStateProvider("explore") {
                ExploreContent(exploreState, state.shelf, padding, sourceBarHeight, onOpenPreview, exploreViewModel)
            }
            return@AppScaffold
        }
        Box(Modifier.fillMaxSize()) {
            // 列表只让开两侧：顶栏（连同钉在里面的进度/排序条）的高度垫在列表开头，内容滚到玻璃顶栏下面；
            // 导航栏高度垫在末尾，滚到手势条下面（见 AppScaffold）
            val listModifier = Modifier.padding(padding.horizontalOnly()).pageScroll()
            if (showHistory) {
                SearchHistoryList(
                    modifier = listModifier,
                    topInset = padding.calculateTopPadding(),
                    bottomInset = padding.calculateBottomPadding(),
                    history = state.history,
                    onSearch = viewModel::searchFromHistory,
                    onRemove = viewModel::removeHistory,
                    onClear = { confirmClearHistory = true },
                )
            } else if (shelfBooks.isNotEmpty() || showOnlineResults) {
                val onlineResults = if (showOnlineResults) state.results else emptyList()
                val resultSearchId = state.searchId
                LazyColumn(
                    state = if (useOnlineScroll) listState else shelfListState,
                    modifier = listModifier,
                    contentPadding = PaddingValues(
                        top = padding.calculateTopPadding() + Dimens.gapS,
                        bottom = padding.calculateBottomPadding(),
                    ),
                    overscrollEffect = null,
                ) {
                    if (shelfBooks.isNotEmpty()) {
                        item(key = "shelf-header") {
                            val animateScroll = animationsEnabled()
                            val jumpToOnline: (@Composable () -> Unit)? = if (onlineResults.isNotEmpty()) {
                                {
                                    AppTextButton("查看在线结果", onClick = {
                                        scrollScope.launch {
                                            if (animateScroll) listState.animateScrollToItem(shelfBooks.size + 1)
                                            else listState.scrollToItem(shelfBooks.size + 1)
                                        }
                                    })
                                }
                            } else null
                            SectionHeader("书架", trailing = jumpToOnline)
                        }
                        itemsIndexed(shelfBooks, key = { _, book -> "shelf:${book.id}" }, contentType = { _, _ -> "shelf" }) { index, book ->
                            val coverAnchor = rememberCoverAnchor(book.id, book.displayCoverPath, CoverSlot.Search)
                            val windowSize = LocalWindowInfo.current.containerSize
                            val density = LocalDensity.current
                            val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                            BookListRow(
                                title = book.displayTitle,
                                subtitle = book.displayAuthor,
                                caption = listOfNotNull(
                                    book.author.takeIf { it.isNotBlank() && it != book.displayAuthor }?.let { "原作者 $it" },
                                    book.title.takeIf { it != book.displayTitle }?.let { "原名 $it" },
                                ).joinToString(" · "),
                                coverModel = book.displayCoverPath,
                                onClick = {
                                    if (state.searching || state.loadingMore) viewModel.pauseSearch()
                                    keyboard?.hide()
                                    focusManager.clearFocus()
                                    onOpenBook(
                                        book.id,
                                        BookLaunchSource.fromAnchor(
                                            anchor = coverAnchor,
                                            windowSize = windowSize,
                                            title = book.displayTitle,
                                            cornerRadiusPx = with(density) { AppShapes.radiusSmall.toPx() },
                                            placeholderChars = 2,
                                            isRtl = isRtl,
                                            topCoverPx = with(density) { padding.calculateTopPadding().toPx() },
                                            bottomCoverPx = with(density) { padding.calculateBottomPadding().toPx() },
                                        ),
                                    )
                                },
                                modifier = Modifier.groupedCardItem(index, shelfBooks.size),
                                coverAnchor = coverAnchor,
                                hiddenAnchor = hiddenAnchor,
                            )
                        }
                        if (showOnlineResults) {
                            item(key = "online-header") { SectionHeader("在线结果") }
                        }
                        if (showOnlineEmpty) {
                            item(key = "online-empty") {
                                OnlineSearchEmptyState(state.allFailed, viewModel::retrySearch)
                            }
                        }
                    }
                    // key 必须与合并键是同一个（SearchHit.key）：拿代表条目的 sourceId|bookUrl 当 key 的话，
                    // 一个书源把同一地址列成两本书就撞 key 崩溃，见 searchKey
                    itemsIndexed(onlineResults, key = { _, hit -> hit.key }, contentType = { _, _ -> "online" }) { index, hit ->
                        val result = hit.result
                        // 合并进这一行的任何一个源已经在架，这一行就是「已加入」（见 ShelfIndex）
                        val inShelf = hit.results.any { it in state.shelf }
                        BookListRow(
                            title = result.title,
                            subtitle = listOfNotNull(
                                result.author,
                                result.wordCount,
                                result.latestChapter,
                            ).joinToString(" · "),
                            // 同名同作者的书跨书源合并成一行；书源越多越可能就是要找的那本
                            caption = buildString {
                                if (hit.origins.size > 1) append("${hit.origins.size} 个来源 · ")
                                else append("来源: ")
                                append(hit.preferred.sourceId)
                                result.kind?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it) }
                            },
                            coverModel = hit.preferred.coverUrl ?: result.coverUrl,
                            // 已在书架就显示"已加入"且不可点，不再让人重复加
                            trailingLabel = if (inShelf) "已加入" else "加入",
                            trailingLoading = result.bookUrl in state.addingUrls,
                            trailingEnabled = !inShelf,
                            onTrailing = { viewModel.addToShelf(hit) },
                            onClick = {
                                // 进详情就停搜：后台还在打上百个源的话，详情页会一直转圈。
                                // 返回后不自动接着搜，由用户点「继续搜索」。
                                viewModel.pauseSearch()
                                onOpenPreview(viewModel.rankedResults(hit.results))
                            },
                            modifier = Modifier
                                .onPlaced { viewModel.noteFirstResultPlaced(resultSearchId) }
                                .groupedCardItem(index, onlineResults.size),
                            colors = ContentListDefaults.plainColors(),
                        )
                    }
                    if (showOnlineResults && (state.loadingMore || (state.hasMore && !state.searchPaused && !state.searching))) {
                        item(key = "search-pagination") {
                            Box(Modifier.fillMaxWidth().padding(Dimens.gapL), contentAlignment = Alignment.Center) {
                                if (state.loadingMore) {
                                    AppLoadingIndicator(size = Dimens.iconMd)
                                } else {
                                    AppTextButton(
                                        text = if (state.results.isEmpty()) "继续查找" else "加载更多结果",
                                        onClick = viewModel::loadMore,
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (showOnlineEmpty) {
                OnlineSearchEmptyState(state.allFailed, viewModel::retrySearch, Modifier.padding(padding))
            } else if (shelfKeyword.isNotEmpty() && shelfMatches != null) {
                EmptyState(
                    icon = AppIcons.Search,
                    title = "书架上没有匹配的书",
                    hint = if (isOnlineQuery) "试试更短的书名或作者名" else "点右上角搜索查找在线书籍",
                    modifier = Modifier.padding(padding),
                )
            } else if (shelfKeyword.isEmpty() && state.historyLoaded) {
                EmptyState(
                    icon = AppIcons.Search,
                    title = "输入即搜书架",
                    hint = "点右上角搜索或按键盘搜索键联网查找",
                    modifier = Modifier.padding(padding),
                )
            }
        }
    }

    if (showExplore && sourceSheetOpen) {
        ExploreSourceSheet(
            sources = exploreState.sources,
            recentIds = exploreState.recentSourceIds,
            currentId = exploreState.currentSource?.id,
            onPick = exploreViewModel::selectSource,
            onOpenManage = onOpenSourceManage,
            onDismiss = { sourceSheetOpen = false },
        )
    }

    if (confirmClearHistory) {
        AppAlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = "清空搜索历史？",
            confirmText = "清空",
            closeOnConfirm = true,
            onConfirm = {
                confirmClearHistory = false
                viewModel.clearHistory()
            },
        )
    }
}

@Composable
private fun OnlineSearchEmptyState(allFailed: Boolean, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    if (allFailed) {
        ErrorState(
            title = "来源都没有响应",
            message = "搜索的来源全部超时或出错，请检查网络后重试",
            onRetry = onRetry,
            modifier = modifier,
        )
    } else {
        EmptyState(
            icon = AppIcons.Search,
            title = "没有找到在线书籍",
            hint = "试试更短的书名或作者名",
            modifier = modifier,
        )
    }
}

/**
 * 进页还没搜时的搜索历史：点一条直接搜，行尾 ✕ 删单条，标题行右侧清空全部。
 *
 * 用列表行而不是一堆 chip：书名常常很长（「我在末世有套房」后面再带个作者），chip 换行后
 * 参差不齐，单条删除的 ✕ 也没处放；一行一条，删哪条一目了然。
 * 各条拼成一张卡（与结果列表同一种灰底白卡）。
 */
@Composable
private fun SearchHistoryList(
    modifier: Modifier,
    /** 垫在列表开头的顶栏高度：列表从玻璃顶栏下面滚过去，见 AppScaffold */
    topInset: Dp,
    /** 垫在列表末尾的导航栏高度，见 AppScaffold */
    bottomInset: Dp,
    history: List<String>,
    onSearch: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    val motion = AppTheme.motionScheme
    val animate = animationsEnabled()
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(top = topInset, bottom = Dimens.gapL + bottomInset),
        overscrollEffect = null,
    ) {
        item(key = "header") {
            SectionHeader("搜索历史", trailing = { AppTextButton("清空", onClick = onClear) })
        }
        // key 加前缀：裸用关键词的话，搜过「header」这个词就跟标题行的 key 撞上，LazyColumn 当场崩溃，
        // 而且历史还在、每次进页都崩
        itemsIndexed(history, key = { _, it -> "h:$it" }) { index, keyword ->
            ContentListItem(
                onClick = { onSearch(keyword) },
                // 删一条时它淡出、下面的挪上来补位；否则那一行是硬消失，看不出删的是哪条
                modifier = Modifier
                    .animateItem(
                        fadeInSpec = if (animate) motion.defaultEffectsSpec() else null,
                        placementSpec = if (animate) motion.defaultSpatialSpec() else null,
                        fadeOutSpec = if (animate) motion.fastEffectsSpec() else null,
                    )
                    .groupedCardItem(index, history.size),
                // 行尾 48dp 的 × 比一行字高：它撑开行高，上下只留 8dp（照默认的 16dp 会胖成 80dp）
                contentPadding = ContentListDefaults.MediaPadding,
                leadingContent = {
                    Icon(AppIcons.Recent, contentDescription = null, Modifier.size(Dimens.iconSm))
                },
                trailingContent = {
                    AppIconButton(onClick = { onRemove(keyword) }) {
                        Icon(
                            AppIcons.Close,
                            contentDescription = "删除「$keyword」",
                            Modifier.size(Dimens.iconSm),
                        )
                    }
                },
            ) {
                Text(keyword, style = ContentListDefaults.titleStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * 搜索结果工具条：左数量、右排序入口。整行高度贴 [Dimens.touchTarget]，
 * 点排序一侧就在它下面弹出排序列表（当前方式打勾，每项下面一行说明怎么排）。
 *
 * 可点的是排序那一小块，它自己就得够 48dp 高：从前靠上下各 [Dimens.gapS] 撑，
 * 18dp 图标 / 一行 14sp 的字撑出来只有 36dp 左右，手指按偏一点就落空。
 * 外层不再另加上下留白 —— 加了就是 56dp，比两侧内容都高出一截。
 */
@Composable
private fun SearchSortBar(
    count: Int,
    sort: SearchSort,
    searching: Boolean,
    onSelectSort: (SearchSort) -> Unit,
) {
    var sortMenuOpen by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.listHorizontal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (count == 0 && searching) "在线搜索中…" else "在线结果 $count 本",
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        Spacer(Modifier.weight(1f))
        Box {
            AppTextButton(
                onClick = { sortMenuOpen = true },
                contentPadding = PaddingValues(horizontal = Dimens.gapXS),
                contentColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            ) {
                Icon(
                    AppIcons.Sort,
                    contentDescription = null,
                    Modifier.size(Dimens.iconSm),
                )
                Text(
                    sort.label,
                    Modifier.padding(start = Dimens.gapXS),
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            AppDropdownMenu(
                expanded = sortMenuOpen,
                onDismissRequest = { sortMenuOpen = false },
                items = SearchSort.entries.map {
                    AppMenuItem(
                        text = it.label,
                        summary = when (it) {
                            SearchSort.RELEVANCE -> "与关键词最相关的排前面"
                            SearchSort.WORD_COUNT -> "字数多的排前面；无字数的沉底"
                            SearchSort.TITLE_PINYIN -> "按书名拼音 A→Z"
                            SearchSort.AUTHOR_PINYIN -> "按作者拼音 A→Z"
                            SearchSort.UPDATE_TIME -> "能解析出日期的按新到旧；多数源写在分类里"
                        },
                        selected = it == sort,
                        onClick = { onSelectSort(it) },
                    )
                },
            )
        }
    }
}

/**
 * 进详情后搜索被掐掉：进度条冻在当时的位置，给一个手动「继续」而不是返回就自动接着打。
 * 「继续搜索」走 [AppTextButton]：文字按钮没有底色，进度条底下不会冒出一块实心按钮；
 * 行高由它自带的 48dp 触控下限撑住，与 [SearchSortBar] 一致。
 */
@Composable
private fun SearchPauseBar(label: String, onResume: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.listHorizontal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        AppTextButton("继续搜索", onClick = onResume)
    }
}
