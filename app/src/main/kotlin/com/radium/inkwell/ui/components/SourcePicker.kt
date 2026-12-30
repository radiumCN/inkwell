package com.radium.inkwell.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.core.util.ChapterOrdinal
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 搜索预览和阅读页共用面板内容。来源列表由各页提供，输入关键词只在当前列表里筛选。 */
@Composable
internal fun SourcePicker(
    listState: LazyListState,
    query: String,
    onQueryChange: (String) -> Unit,
    header: @Composable () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        SearchField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = "搜索来源名称或网址",
            containerColor = settingsCardColor(),
            modifier = Modifier.padding(horizontal = cardMargin(), vertical = Dimens.gapS),
        )
        CandidateViewport(listState, header, content)
    }
}

internal fun SearchResult.matchesSource(keyword: String): Boolean =
    sourceName.contains(keyword, ignoreCase = true) || sourceId.contains(keyword, ignoreCase = true)

@Composable
private fun CandidateViewport(
    listState: LazyListState,
    header: @Composable () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 面板宿主负责让开键盘，这里只按可见窗口估算列表高度，避免拖动条顶进状态栏。
        val windowHeight = LocalWindowInfo.current.containerDpSize.height -
            WindowInsets.ime.asPaddingValues().calculateBottomPadding()
        // 候选区定高（不是 heightIn(max)）：结果边搜边出，上限式的高度会让面板随结果一格一格往上长，
        // 手正要点，那一行的位置还在变。按窗口比例取、大屏封顶，和阅读设置面板同一个算法
        val listHeight = (windowHeight * LIST_HEIGHT_FRACTION).coerceIn(Dimens.listItemMinHeight, Dimens.sheetListMaxHeight)
        val bottomInset = sheetBottomInset()
        // 键盘弹出、横屏或大字时，留不下至少一条候选就把当前来源和筛选项一起滚走。
        val em = with(LocalDensity.current) { MiuixTheme.textStyles.body2.fontSize.toDp() }
        val compact = maxHeight < bottomInset + Dimens.listItemMinHeight * 2 + Dimens.touchTarget + em * 6
        val height = if (compact) maxHeight else listHeight + bottomInset
        Column {
            if (!compact) header()
            CardViewport(modifier = Modifier.height(height), clipBottom = false) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.pageScroll(),
                    contentPadding = PaddingValues(bottom = Dimens.gapXL + bottomInset),
                    overscrollEffect = null,
                ) {
                    if (compact) item(key = "source-header") { header() }
                    content()
                }
            }
        }
    }
}

/**
 * 当前源单独一张卡、钉在候选上面：淡强调底 + 行尾「当前」（和目录里「在读」那章同一种「这是你现在的」），
 * 写出它更新到哪一章 —— 下面每个候选都拿它比。候选列表里刻意不含当前源，从前只在标题下写一行「当前：xx」，没法对照。
 */
@Composable
internal fun CurrentSourceCard(
    name: String,
    latestChapter: String?,
    label: String = "当前",
    onClick: (() -> Unit)? = null,
) {
    val scheme = MiuixTheme.colorScheme
    // 整张卡就是「选中」那一档：字也取 onTertiaryContainer（淡强调底上的对比度按它钉过），不用说明灰
    val colors = ContentListColors(
        containerColor = scheme.tertiaryContainer,
        selectedContainerColor = scheme.tertiaryContainer,
        contentColor = scheme.onTertiaryContainer,
        selectedContentColor = scheme.onTertiaryContainer,
        supportingColor = scheme.onTertiaryContainer,
        selectedSupportingColor = scheme.onTertiaryContainer,
    )
    ContentListItem(
        modifier = Modifier.groupedCardItem(0, 1)
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)),
        colors = colors,
        supportingContent = {
            Text(
                latestLine(latestChapter),
                style = ContentListDefaults.supportingStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        trailingContent = {
            Text(label, style = MiuixTheme.textStyles.footnote1, fontWeight = FontWeight.Medium)
        },
    ) {
        Text(
            name.ifBlank { "当前来源" },
            style = ContentListDefaults.titleStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 换源候选行：书源名（主行）→ 最新章（副行）→ 只在对不上时多一行「书名：… · 作者：…」；行尾「多 8 章 / 少 3 章」。
 *
 * 从前是书源名（小灰字）→ 书名（大字）→ 作者 · 最新章：同一本书，每行最大的字都是同一个书名，
 * 要比的书源名反倒最不起眼；作者也是一样的，挤得最新章被截成「04-18…」。
 * 更早主行是 sourceName、副行塞 sourceId（网址），书源没填名称时整行就是裸 URL —— 见 [sourceDisplayName]。
 */
@Composable
internal fun SourceCandidateRow(
    candidate: SearchResult,
    currentLatest: String?,
    keyword: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    mismatch: String? = null,
    applying: Boolean = false,
    enabled: Boolean = true,
) {
    val gap = remember(candidate.latestChapter, currentLatest) { ChapterOrdinal.gap(candidate.latestChapter, currentLatest) }
    // 禁用时行里写死的强调色也得跟着淡（槽位里的 LocalContentColor 由行自己淡掉，写死的颜色它管不着）
    val accentBase = cardAccentColor(MiuixTheme.colorScheme.primary, settingsCardColor(), LocalPopupGlass.current)
    val accent = accentBase.let { if (enabled || applying) it else it.copy(alpha = DISABLED_ALPHA) }
    ContentListItem(
        onClick = onClick,
        // 换源中整张列表不可点；正在换的那一行不跟着变灰 —— 一眼看出点的是哪个（再点一下 ViewModel 那道闸会挡掉）
        enabled = enabled || applying,
        modifier = modifier,
        supportingContent = {
            Column {
                Text(
                    if (applying) "正在换到这个源…" else latestLine(candidate.latestChapter),
                    style = ContentListDefaults.supportingStyle,
                    color = if (applying) accent else LocalContentColor.current,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                mismatch?.let {
                    Text(
                        it,
                        style = MiuixTheme.textStyles.footnote1,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        trailingContent = when {
            applying -> {
                { AppLoadingIndicator(size = Dimens.buttonSpinner) }
            }
            gap != null && gap != 0 -> {
                { ChapterGapTag(gap, enabled) }
            }
            else -> null
        },
    ) {
        val name = candidate.sourceDisplayName()
        Text(
            remember(name, keyword, accent) { highlightMatches(name, keyword, accent) },
            style = ContentListDefaults.titleStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 行尾「多 8 章」（淡强调底的小标签）/「少 3 章」（说明灰字）：和当前源的最新章比。一样多的不标。
 * 换源多半就是为了找更新更快、或者没断更的那个；认不出章号的 [ChapterOrdinal.gap] 给 null，不标、不猜。
 */
@Composable
private fun ChapterGapTag(gap: Int, enabled: Boolean) {
    if (gap > 0) {
        val scheme = MiuixTheme.colorScheme
        val fade = if (enabled) 1f else DISABLED_ALPHA
        Text(
            "多 $gap 章",
            Modifier
                .graphicsLayer { alpha = fade }
                .background(scheme.tertiaryContainer, AppShapes.small)
                .padding(horizontal = Dimens.gapS, vertical = Dimens.gapXS),
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = scheme.onTertiaryContainer,
        )
    } else {
        Text("少 ${-gap} 章", style = MiuixTheme.textStyles.footnote1)
    }
}

/** 「最新：第13370章 xxx」；书源没给就明说，别留一行空白 */
private fun latestLine(latest: String?): String =
    latest?.compactWhitespace()?.takeIf { it.isNotEmpty() }?.let { "最新：$it" } ?: "没有最新章节信息"

/** 书源展示名：有名称用名称；否则从 sourceId 里抠主机名，别把整段 URL 甩到主视觉上 */
internal fun SearchResult.sourceDisplayName(): String {
    sourceName.takeIf { it.isNotBlank() }?.let { return it }
    val host = sourceId
        .removePrefix("https://")
        .removePrefix("http://")
        .substringBefore('/')
        .substringBefore('#')
        .substringBefore('?')
    return host.ifBlank { sourceId }
}

/** 候选区占窗口高度的比例（大屏再由 [Dimens.sheetListMaxHeight] 封顶）。与阅读设置面板的内容区同一档 */
private const val LIST_HEIGHT_FRACTION = 0.42f

/** 换源中其他行变灰的那一档，与列表行禁用时一致 */
private const val DISABLED_ALPHA = 0.38f
