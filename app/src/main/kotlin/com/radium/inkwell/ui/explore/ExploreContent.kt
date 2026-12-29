package com.radium.inkwell.ui.explore

import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.ui.bookshelf.ShelfIndex
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.BookListRow
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.ErrorState
import com.radium.inkwell.ui.components.FloatingGlassBar
import com.radium.inkwell.ui.components.LoadingState
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.verticalPlus
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.VerticalDivider
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ExploreContent(
    state: ExploreUiState,
    shelf: ShelfIndex,
    padding: PaddingValues,
    sourceBarHeight: Dp,
    onOpenPreview: (List<SearchResult>) -> Unit,
    viewModel: ExploreViewModel,
) {
    val listState = rememberLazyListState()
    // 滚到底部自动加载下一页
    val nearEnd by remember {
        derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 3
        }
    }
    // 同搜索页：只认 nearEnd 的跳变，一页只多两三行、或首页一屏放得下时就再也翻不动了
    LaunchedEffect(nearEnd, state.hasMore, state.loading, state.loadingMore, state.books.size) {
        if (nearEnd) viewModel.loadMore()
    }
    // 换源/换分类回到顶部。listState 是跨分类共用的：上一个分类滑到第 40 条，新分类就被夹到
    // 它的最后一屏打开，往往还顺手触发了第 2 页。切换时列表多半还在转圈、没挂上去，
    // 用 requestScrollToItem —— 它在下一次测量时生效，不要求列表此刻已经布局。
    // 但只在书源/分类「真的变了」时才回顶：点开书再返回，本页会重新进入组合，
    // LaunchedEffect 跟着重跑一遍，会把 saveable 刚恢复的滚动位置又拽回顶部。
    // 上次生效的键也得 rememberSaveable，普通 remember 在离开组合时就丢了
    var scrolledFor by rememberSaveable { mutableStateOf<List<String>?>(null) }
    val categoryKey = listOf(state.currentSource?.id.orEmpty(), state.categoryIndex.toString())
    LaunchedEffect(categoryKey) {
        if (scrolledFor != null && scrolledFor != categoryKey) listState.requestScrollToItem(0)
        scrolledFor = categoryKey
    }

    val statusArea = Modifier.fillMaxSize().padding(padding).padding(bottom = sourceBarHeight)
    when {
        state.loading -> LoadingState(statusArea)
        state.error != null || state.books.isEmpty() -> Box(statusArea, contentAlignment = Alignment.Center) {
            // 横屏或大字号时，长错误信息下的重试按钮也能滚到切源浮条上方。
            val scroll = Modifier.verticalScroll(rememberScrollState())
            if (state.error != null) {
                ErrorState(message = state.error.orEmpty(), onRetry = { viewModel.retry() }, modifier = scroll)
            } else {
                EmptyState(
                    icon = AppIcons.SearchDevice,
                    title = "这个分类没有内容",
                    actionLabel = "重试",
                    onAction = { viewModel.retry() },
                    modifier = scroll,
                )
            }
        }
        // 只让开两侧：顶栏（连同分类 chips）的高度垫在列表开头、导航栏垫在末尾，
        // 列表滚到玻璃顶栏与手势条下面（见 AppScaffold）。书行拼成一张卡，行间不留缝
        else -> LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().padding(padding.horizontalOnly()).pageScroll(),
            contentPadding = padding.verticalPlus(top = Dimens.gapS, bottom = sourceBarHeight + Dimens.gapS),
            overscrollEffect = null,
        ) {
            val bookCount = state.books.size
            itemsIndexed(state.books, key = { _, it -> it.exploreKey }) { index, book ->
                val inShelf = book in shelf
                BookListRow(
                    title = book.title,
                    subtitle = listOfNotNull(book.author, book.latestChapter)
                        .joinToString(" · "),
                    caption = book.intro,
                    coverModel = book.coverUrl,
                    trailingLabel = if (inShelf) "已加入" else "加入",
                    trailingLoading = book.bookUrl in state.addingUrls,
                    trailingEnabled = !inShelf,
                    onTrailing = { viewModel.addToShelf(book) },
                    onClick = { onOpenPreview(listOf(book)) },
                    modifier = Modifier.groupedCardItem(index, bookCount),
                    colors = ContentListDefaults.plainColors(),
                )
            }
            if (state.loadingMore) {
                item {
                    Box(
                        Modifier.fillMaxWidth().padding(Dimens.gapL),
                        contentAlignment = Alignment.Center,
                    ) { AppLoadingIndicator(size = Dimens.iconMd) }
                }
            }
            // 加载更多失败后不再「滑到底自动重来」（会无限重试），出口放在这里
            if (state.loadMoreFailed) {
                item {
                    Box(
                        Modifier.fillMaxWidth().padding(Dimens.gapS),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppTextButton("加载失败，点此重试", onClick = { viewModel.retryMore() })
                    }
                }
            }
        }
    }
}

/**
 * 底部「书源胶囊」，悬浮在屏幕底部（[FloatingGlassBar]，和书架隐藏区胶囊、多选操作条同一种玻璃）：
 * 换源图标 + 当前书源名 ｜ 切换书源 ⇅。整条可点，点开是 [ExploreSourceSheet]。
 *
 * 书源切换从前挂在顶栏标题上（下拉菜单）：书源一多列表就没法搜、只能一路滑，而且入口在屏幕左上角，
 * 换一次源要抬手到够不着的地方。沉到底部后开面板与点选项都在拇指区 —— 与书架隐藏区把开关和 ✕
 * 收进底部胶囊是同一个理由（见 HiddenCapsule 的注释）。
 *
 * 胶囊占掉的高度经 [onHeightChange]
 * 报出去，调用方垫到列表末尾。
 */
@Composable
internal fun ExploreSourceCapsule(
    visible: Boolean,
    sourceName: String,
    onClick: () -> Unit,
    onHeightChange: (Dp) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    FloatingGlassBar(visible = visible, onHeightChange = onHeightChange) { contrast ->
        // 滑出和淡出不改变测量高度。等 AnimatedVisibility 真正移除胶囊再清零，反向切回时继续取样。
        val reportHeight by rememberUpdatedState(onHeightChange)
        DisposableEffect(Unit) { onDispose { reportHeight(0.dp) } }
        val text = contrast.readable(scheme.onSurface)
        val em = with(LocalDensity.current) { MiuixTheme.textStyles.body2.fontSize.toDp() }
        val compact = maxWidth < em * 9 + Dimens.iconSm * 2 + Dimens.gapXXL * 2
        Row(
            Modifier
                // 整条一个动作（开选择器）：一个可点区，读屏一个焦点
                .clickable(enabled = visible, role = Role.Button, onClick = onClick)
                .heightIn(min = Dimens.touchTarget)
                .padding(horizontal = if (compact) Dimens.gapM else Dimens.gapL),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!compact) {
                Icon(AppIcons.Replace, contentDescription = null, tint = text, modifier = Modifier.size(Dimens.iconSm))
            }
            Text(
                sourceName.ifBlank { "选择来源" },
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.Medium,
                color = text,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(start = Dimens.gapXS),
            )
            VerticalDivider(Modifier.padding(horizontal = if (compact) Dimens.gapS else Dimens.gapM).height(Dimens.iconSm))
            Text(
                "切换来源",
                style = MiuixTheme.textStyles.body2,
                color = text,
                maxLines = 1,
                modifier = Modifier.padding(end = Dimens.gapXS),
            )
            if (!compact) {
                Icon(AppIcons.ArrowUpDown, contentDescription = null, tint = text, modifier = Modifier.size(Dimens.iconSm))
            }
        }
    }
}
