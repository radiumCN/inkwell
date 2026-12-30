package com.radium.inkwell.ui.reader

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.data.repo.TitleMatch
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppFilterChip
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.CurrentSourceCard
import com.radium.inkwell.ui.components.DeterminateProgressBar
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.compactWhitespace
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.SourceCandidateRow
import com.radium.inkwell.ui.components.SourcePicker
import com.radium.inkwell.ui.components.matchesSource
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.theme.AppTheme
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 换源面板。
 *
 * 独立于阅读菜单存在 —— 从前它画在 ReaderMenu 里，而正文加载失败时整个翻页容器都不渲染，
 * 菜单根本呼不出来，于是「章节加载失败」这个最需要换源的场景反而换不了源，只能退出去。
 *
 * 来源名称搜索只筛选已返回的候选。右上角「重新搜索」独立控制网络请求，不清空关键词。
 * 被指出「需要调整」时的样子：每行最大的字是同一个书名（三行「校花的贴身高手」），真正要比的书源名是最小那行灰字；
 * 最新章被截成「04-18…」；「匹配作者」一整张开关卡；面板随结果往上长；当前源只在标题下一行小字，没法拿来比。
 */
@Composable
fun ChangeSourceSheet(
    overlayState: State<ReaderOverlayUi>,
    currentSourceName: String,
    bookTitle: String,
    bookAuthor: String,
    onApplySource: (SearchResult) -> Unit,
    onToggleCheckAuthor: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val listState = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    var refreshCount by remember { mutableIntStateOf(0) }
    val refresh: () -> Unit = {
        if (!overlayState.value.changingSource) {
            refreshCount++
            listState.requestScrollToItem(0)
            onRefresh()
        }
    }
    // 面板底取浮层色（ReaderThemeScope 里的 background，AppBottomSheet 默认就读它），卡片是卡片色 ——
    // 两者差一档，卡片才浮得起来（AppBottomSheet 经 CardLayer 给到下面的 groupedCardItem）。
    // 候选列表会滚到手势条下面：导航栏高度垫在列表末尾、也加进列表定高，不让面板在外面垫
    AppBottomSheet(
        onDismissRequest = onDismiss,
        title = "换源",
        padNavigationBar = false,
        endAction = {
            // 慢来源还在请求时也能重搜。即使很快搜完且列表相同，点击仍有反馈。
            val rotation by animateFloatAsState(
                targetValue = refreshCount * 360f,
                animationSpec = AppTheme.motionScheme.slowEffectsSpec(),
                label = "sourceRefresh",
            )
            AppIconButton(
                onClick = refresh,
                modifier = Modifier.padding(end = Dimens.gapM),
                enabled = !overlayState.value.changingSource,
                backgroundColor = Color.Transparent,
            ) {
                Icon(
                    AppIcons.Refresh,
                    contentDescription = "重新搜索",
                    modifier = Modifier.graphicsLayer { rotationZ = rotation },
                )
            }
        },
    ) {
        val overlay = overlayState.value
        val all = overlay.sourceCandidates.orEmpty()
        val keyword = query.trim()
        val candidates = remember(all, keyword) {
            if (keyword.isEmpty()) all else all.filter { it.matchesSource(keyword) }
        }
        val focus = LocalFocusManager.current
        val updateQuery: (String) -> Unit = {
            if (!overlay.changingSource) {
                query = it
                listState.requestScrollToItem(0)
            }
        }
        val toggleAuthor: (Boolean) -> Unit = {
            if (!overlay.changingSource) {
                listState.requestScrollToItem(0)
                onToggleCheckAuthor(it)
            }
        }
        val header: @Composable () -> Unit = {
            CurrentSourceCard(currentSourceName, overlay.currentLatestChapter)
            StatusRow(
                overlay = overlay,
                found = candidates.size,
                filtering = keyword.isNotEmpty(),
                onToggleCheckAuthor = toggleAuthor,
            )
            SearchProgress(overlay)
        }
        SourcePicker(listState, query, updateQuery, header) {
            if (candidates.isEmpty() && !overlay.searchingSources) {
                // 空态也在滚动区内，避免矮屏或大字号下清空和重搜按钮被挤出屏幕。
                item(key = "empty") {
                    NoCandidates(
                        overlay = overlay,
                        filteredOut = keyword.isNotEmpty() && all.isNotEmpty(),
                        onClearSearch = { updateQuery("") },
                        onShowMismatched = { toggleAuthor(false) },
                        onRefresh = refresh,
                    )
                }
            } else {
                candidateRows(
                    overlay = overlay,
                    candidates = candidates,
                    keyword = keyword,
                    bookTitle = bookTitle,
                    bookAuthor = bookAuthor,
                    onApplySource = {
                        focus.clearFocus()
                        onApplySource(it)
                    },
                    onShowMismatched = { toggleAuthor(false) },
                )
            }
        }
    }
}

/**
 * 概况一行：搜到哪了、找到几个 + 右边「只看同作者」。
 *
 * 开关从前是一整张「匹配作者」开关卡，占掉一行半，其实很少动；做成 chip 和概况挤一行，拨一下就地重筛、不重新搜。
 * 卡外的字左边与卡里的字对齐（卡离面板边 cardMargin，卡里的行再缩 listHorizontal）。
 */
@Composable
private fun StatusRow(overlay: ReaderOverlayUi, found: Int, filtering: Boolean, onToggleCheckAuthor: (Boolean) -> Unit) {
    val done = overlay.sourcesDone
    val total = overlay.sourcesTotal
    val count = if (filtering) "匹配 $found 个" else "找到 $found 个"
    val text = when {
        overlay.searchingSources && total == 0 -> "正在读取来源…"
        overlay.searchingSources && filtering -> "$count · 正在搜索 $done / $total"
        overlay.searchingSources -> "正在搜索 $done / $total · $count"
        total == 0 -> "没有其他启用的来源"
        done < total -> "上次搜到 $done / $total 就停了 · $count"
        else -> "$count · 共 $total 个来源"
    }
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(start = cardMargin() + Dimens.listHorizontal, end = cardMargin())
            .padding(top = Dimens.gapS),
    ) {
        val styles = MiuixTheme.textStyles
        val chipLabel = "只看同作者"
        // 按字号预留开关和最短进度文案的位置，避免大字号下只剩省略号。
        val minWidth = with(LocalDensity.current) {
            styles.body2.fontSize.toDp() * chipLabel.length + styles.footnote1.fontSize.toDp() * 9
        } + Dimens.gapM * 2 + Dimens.gapS
        val status: @Composable (Modifier) -> Unit = { modifier ->
            Text(
                text,
                modifier,
                style = styles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val chip: @Composable () -> Unit = {
            AppFilterChip(
                selected = overlay.checkAuthor,
                onClick = { onToggleCheckAuthor(!overlay.checkAuthor) },
                label = chipLabel,
            )
        }
        if (maxWidth < minWidth) {
            Column {
                status(Modifier)
                chip()
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                status(Modifier.weight(1f).padding(end = Dimens.gapS))
                chip()
            }
        }
    }
}

/**
 * 搜索进度条。位置一直留着、搜完只是淡掉 —— 收起来的话，下面的候选卡在搜完那一刻整体往上跳一截。
 * 淡入淡出是纯视觉属性，走 effects spec。
 */
@Composable
private fun SearchProgress(overlay: ReaderOverlayUi) {
    val shown = overlay.searchingSources && overlay.sourcesTotal > 0
    val motion = AppTheme.motionScheme
    val alpha by animateFloatAsState(
        targetValue = if (shown) 1f else 0f,
        animationSpec = if (shown) motion.defaultEffectsSpec() else motion.fastEffectsSpec(),
        label = "sourceSearchProgress",
    )
    val progress = if (overlay.sourcesTotal > 0) overlay.sourcesDone.toFloat() / overlay.sourcesTotal else 0f
    DeterminateProgressBar(
        progress = progress,
        modifier = Modifier
            .padding(horizontal = cardMargin(), vertical = Dimens.gapS)
            .graphicsLayer { this.alpha = alpha },
    )
}

private fun LazyListScope.candidateRows(
    overlay: ReaderOverlayUi,
    candidates: List<SearchResult>,
    keyword: String,
    bookTitle: String,
    bookAuthor: String,
    onApplySource: (SearchResult) -> Unit,
    onShowMismatched: () -> Unit,
) {
    val filtering = keyword.isNotEmpty()
    val searching = overlay.searchingSources
    // 搜索中卡的末尾多一行「还在找」：它和候选在同一张卡里，算进分组的行数
    val rows = candidates.size + if (searching) 1 else 0
    // 隐藏数是全部同名书的统计，不能算进来源名筛选后的结果。
    val hidden = if (overlay.checkAuthor && !filtering) overlay.authorMismatched else 0
    // 排列照返回先后，不在手指底下重排；先搜哪些源（以前有这本书的、校验通过的、快的）由 ViewModel 定
    itemsIndexed(candidates, key = { _, it -> "${it.sourceId}|${it.bookUrl}" }) { i, c ->
        SourceCandidateRow(
            candidate = c,
            keyword = keyword,
            mismatch = remember(c, bookTitle, bookAuthor, overlay.checkAuthor) {
                mismatchLine(c, bookTitle, bookAuthor, markAuthor = !overlay.checkAuthor)
            },
            currentLatest = overlay.currentLatestChapter,
            applying = overlay.changingSource && overlay.changingTo == c.sourceId,
            enabled = !overlay.changingSource,
            onClick = { onApplySource(c) },
            modifier = Modifier.groupedCardItem(i, rows),
        )
    }
    if (searching) {
        item(key = "searching") {
            ContentListItem(
                modifier = Modifier.groupedCardItem(rows - 1, rows),
                leadingContent = { AppLoadingIndicator(size = Dimens.buttonSpinner) },
            ) {
                Text(
                    if (filtering && candidates.isEmpty()) "还在查找匹配的来源…" else "还在找其他来源…",
                    style = ContentListDefaults.supportingStyle,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
    // 作者对不上被筛掉的，说出来、给一个出口：从前它们悄悄消失，用户只看到「没找到」，想不到是开关卡掉的
    if (hidden > 0) {
        item(key = "author-hidden") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(top = Dimens.gapS)
                    // 行尾文字按钮自带 gapM 的内边距：扣掉它，按钮的字右边才对得上卡里的字
                    .padding(start = cardMargin() + Dimens.listHorizontal, end = cardMargin() + Dimens.listHorizontal - Dimens.gapM),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "另有 $hidden 个来源找到同名书，作者对不上",
                    Modifier.weight(1f),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                AppTextButton("显示", onClick = onShowMismatched, enabled = !overlay.changingSource)
            }
        }
    }
}

/** 一个候选都没有（且没在搜）：说清是哪种「没有」，再给下一步 */
@Composable
private fun NoCandidates(
    overlay: ReaderOverlayUi,
    filteredOut: Boolean,
    onClearSearch: () -> Unit,
    onShowMismatched: () -> Unit,
    onRefresh: () -> Unit,
) {
    val done = overlay.sourcesDone
    val total = overlay.sourcesTotal
    val hidden = if (overlay.checkAuthor) overlay.authorMismatched else 0
    when {
        filteredOut -> EmptyState(
            icon = AppIcons.Search,
            title = "没有匹配的来源",
            hint = if (hidden > 0) "试试其他关键词，或关闭「只看同作者」" else null,
            actionLabel = "清除搜索",
            onAction = onClearSearch,
        )
        // 作者对不上的放前面：结果其实有，只是被开关挡着 —— 「显示」一下比「重新搜索」近得多
        hidden > 0 -> EmptyState(
            icon = AppIcons.Search,
            title = "没有作者一致的来源",
            hint = "另有 $hidden 个来源找到了同名的书，但作者对不上。不少来源的作者字段是空的，或者带了前缀",
            actionLabel = "显示这 $hidden 个",
            onAction = onShowMismatched,
        )
        // 中途关掉再开：半截且一个都没命中，别说成「都没有」
        total > 0 && done < total -> EmptyState(
            icon = AppIcons.Search,
            title = "上次没搜完",
            hint = "查了 $done / $total 个来源，还没找到这本书",
            actionLabel = "重新搜索",
            onAction = onRefresh,
        )
        total == 0 -> EmptyState(
            icon = AppIcons.Search,
            title = "没有其他启用的来源",
            hint = "在来源管理里导入或启用来源后再来换",
        )
        else -> EmptyState(
            icon = AppIcons.Search,
            title = "没有找到这本书",
            hint = "其他 $total 个来源都没有找到这本书",
            actionLabel = "重新搜索",
            onAction = onRefresh,
        )
    }
}

/**
 * 只在对不上时才写的那一行：书名不完全一样（「精校版」「全本」）、或者关掉「只看同作者」后作者不一样。
 * 一样的不写 —— 从前每行都把书名、作者原样重复一遍，真正不一样的那个反倒淹在里面。
 */
private fun mismatchLine(c: SearchResult, bookTitle: String, bookAuthor: String, markAuthor: Boolean): String? {
    val parts = buildList {
        if (c.title.isNotBlank() && TitleMatch.normalize(c.title) != TitleMatch.normalize(bookTitle)) {
            add("书名：${c.title.compactWhitespace()}")
        }
        val author = c.author?.takeIf { it.isNotBlank() }
        if (markAuthor && author != null && !TitleMatch.authorMatches(author, bookAuthor)) {
            add("作者：${author.compactWhitespace()}")
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}
