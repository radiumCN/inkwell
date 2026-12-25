package com.radium.inkwell.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.squircle.squircleSurface
import com.radium.inkwell.ui.theme.AppTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 一排单选 chip。
 *
 * **内部固定横向滚动**，而不是让调用方自己记得加。原来阅读菜单里的 ChipRow 是个固定宽度的
 * Row：选项一多就塞不下，Row 把剩余宽度硬分给最后一个 chip，
 * 它的文字被压成竖排单字 ——「45s」变成了三行。这种事只要有一处忘了加滚动就会再犯，
 * 所以把它焊死在组件里。
 *
 * 整排是一个 selectableGroup、每颗是单选按钮语义：读屏念「45 秒，已选中，3/7」。
 *
 * @param trailing 跟在选项后面的额外 chip（如书源页「分组」打开选择面板），仍在同一条横滚里
 * @param compact 阅读设置的紧凑选项。只给选中项加淡强调底，和 [SegmentedChoice] 的紧凑样式一致。
 * @param fontFamilies 每颗 chip 的字用哪款字体（与 [options] 一一对应，null = 默认）。阅读设置的字体条：
 *   字体名用那款字本身写，换之前就看得到长相
 * @param longClickActions 每颗 chip 的长按动作（与 [options] 一一对应，null = 不能长按）。导入的字体长按删除；
 *   [longClickLabel] 是读屏念的那个动作名
 * @param bringSelectedIntoView 选中项换了就把它横滚进视野。给「选中项不是手点出来的」条用：协议页的节 chip
 *   跟着正文滚动亮，亮到条外面去了得自己滚过来。默认关 —— 手点的那颗本来就在眼前，
 *   而 bringIntoView 会一路往外层滚动容器传，条放在可滚动的页面里时会把整页也拽一下
 */
@Composable
fun ChipRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    /** 首尾边距，随内容滚动 —— 让发现页的分类条也能收敛到这个组件 */
    contentPadding: PaddingValues = PaddingValues(0.dp),
    compact: Boolean = false,
    fontFamilies: List<FontFamily?>? = null,
    longClickActions: List<(() -> Unit)?>? = null,
    longClickLabel: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    bringSelectedIntoView: Boolean = false,
) {
    val selectedRequester = if (bringSelectedIntoView && !compact) remember { BringIntoViewRequester() } else null
    if (selectedRequester != null) {
        LaunchedEffect(selectedIndex) {
            // 等这一帧排好版：新选中的那颗刚挂上 requester，还没有位置
            withFrameNanos { }
            selectedRequester.bringIntoView()
        }
    }
    val chip: @Composable (Int) -> Unit = { i ->
        val interactionSource = remember { MutableInteractionSource() }
        val selected = i == selectedIndex
        val onLongClick = longClickActions?.getOrNull(i)
        val bring = if (selectedRequester != null && selected) {
            Modifier.bringIntoViewRequester(selectedRequester)
        } else Modifier
        ChipPill(
            selected = selected,
            label = options[i],
            compact = compact,
            interactionSource = interactionSource,
            fontFamily = fontFamilies?.getOrNull(i),
            modifier = bring.then(if (onLongClick == null) {
                Modifier.selectable(
                    selected = selected,
                    onClick = { onSelect(i) },
                    role = Role.RadioButton,
                    interactionSource = interactionSource,
                    indication = null,
                )
            } else {
                // 能长按的那几颗：combinedClickable 没有「已选中」语义，单选的那一半自己补上
                Modifier
                    .combinedClickable(
                        interactionSource = interactionSource,
                        indication = null,
                        role = Role.RadioButton,
                        onLongClickLabel = longClickLabel,
                        onLongClick = onLongClick,
                        onClick = { onSelect(i) },
                    )
                    .semantics { this.selected = selected }
            }),
        )
    }
    val spacing = Arrangement.spacedBy(Dimens.chipSpacing)
    if (compact && bringSelectedIntoView) {
        // 阅读设置还有外层纵向滚动。只定位横排，防止每次回到常用页都把亮度条滚出屏幕。
        val scroll = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0))
        LaunchedEffect(selectedIndex) {
            if (selectedIndex !in options.indices) return@LaunchedEffect
            withFrameNanos { }
            val layout = scroll.layoutInfo
            val item = layout.visibleItemsInfo.firstOrNull { it.index == selectedIndex }
            if (item == null || item.offset < 0 || item.offset + item.size > layout.viewportEndOffset) {
                scroll.scrollToItem(selectedIndex)
            }
        }
        LazyRow(
            modifier = modifier.fillMaxWidth().selectableGroup(),
            state = scroll,
            contentPadding = contentPadding,
            // 内置字体尽量铺满「导入字体」左侧的可用宽度，导入更多字体后允许横滑。
            horizontalArrangement = if (fontFamilies != null) Arrangement.SpaceBetween else spacing,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(options.size) { chip(it) }
            if (trailing != null) item { Row(content = trailing) }
        }
        return
    }
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(contentPadding)
            .selectableGroup(),
        horizontalArrangement = spacing,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.indices.forEach { chip(it) }
        trailing?.invoke(this)
    }
}

/**
 * 单个独立 chip（开关语义）。[ChipRow] 装不下的场合用它：阅读菜单的「系统亮度」、书源页的「分组」——
 * 它们是横滚条尾巴上的独立开关，不属于那组单选项。
 */
@Composable
fun AppFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    ChipPill(
        selected = selected,
        label = label,
        compact = false,
        interactionSource = interactionSource,
        modifier = modifier.toggleable(
            value = selected,
            onValueChange = { onClick() },
            role = Role.Checkbox,
            interactionSource = interactionSource,
            indication = null,
        ),
    )
}

/**
 * chip 的样子：HyperOS 筛选条那种胶囊。选中是淡强调底 + 强调色字（`tertiaryContainer` 一对，
 * Miuix 下拉菜单的选中项也是这一对），未选中是默认按钮那档浅灰。
 *
 * [compact] 缩小文字左右的留白，未选中时露出卡片。两三个字的选项也要留够横向触控范围。
 *
 * 可点区（[modifier] 上的 selectable/toggleable）挂在 48dp 高的外框上，按压反馈却画在 32dp 的胶囊里 ——
 * 两者共用一个 [interactionSource]：外框只管「点到了没有」、不画反馈（`indication = null`），
 * 胶囊按同一个交互源画 Miuix 的压暗。否则压暗会是一块 48dp 高的方块，比胶囊大一圈。
 */
@Composable
private fun ChipPill(
    selected: Boolean,
    label: String,
    compact: Boolean,
    interactionSource: MutableInteractionSource,
    modifier: Modifier,
    fontFamily: FontFamily? = null,
) {
    val scheme = MiuixTheme.colorScheme
    val spec = AppTheme.motionScheme.defaultEffectsSpec<Color>()
    val container by animateColorAsState(
        when {
            selected -> scheme.tertiaryContainer
            compact -> Color.Transparent
            else -> scheme.secondaryVariant
        },
        spec,
        label = "chipContainer",
    )
    val content by animateColorAsState(
        when {
            selected -> scheme.onTertiaryContainer
            compact -> scheme.onSurfaceVariantSummary
            else -> scheme.onSecondaryVariant
        },
        spec,
        label = "chipContent",
    )
    Box(
        modifier.defaultMinSize(minWidth = if (compact) Dimens.touchTarget else 0.dp, minHeight = Dimens.touchTarget),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                // 系统大字号时让胶囊跟随文字增高，避免固定高度截掉字的下沿。
                .heightIn(min = Dimens.chipHeight)
                // 两头全圆的胶囊，用 squircle 画（半径 = 半高）：Miuix 的胶囊控件也是这么画的，和按钮、卡片一个弯法
                .squircleSurface(container, Dimens.chipHeight / 2)
                .indication(interactionSource, LocalIndication.current)
                .padding(horizontal = if (compact) Dimens.gapS else Dimens.gapM),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                style = MiuixTheme.textStyles.body2,
                color = content,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                fontFamily = fontFamily,
                maxLines = 1,
            )
        }
    }
}

/**
 * 统一的小号可点胶囊：外框保底 48dp 触控区（[Dimens.touchTarget]）并关闭外框按压反馈（`indication = null`），
 * 内层视觉胶囊沿连续圆角 [cornerRadius] 裁切，经共享 [MutableInteractionSource] 在胶囊轮廓内绘制 Miuix 按压压暗。
 *
 * 凡是视觉高度小于 48dp 的可点圆角胶囊/标签（分组选择、筛选条件、排除整组、书籍详情标签等）一律走这里，
 * 避免直接在 48dp 外框上挂 `clickable()` 把按压阴影画成超出圆角的一块矩形。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun InteractivePill(
    onClick: () -> Unit,
    containerColor: Color,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    borderColor: Color = Color.Transparent,
    minPillHeight: Dp = Dimens.chipHeight,
    contentPadding: PaddingValues = PaddingValues(horizontal = Dimens.gapS, vertical = Dimens.gapXS),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.spacedBy(Dimens.gapXS),
    enabled: Boolean = true,
    role: Role = Role.Button,
    onLongClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val clickModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role,
            onClick = onClick,
            onLongClick = onLongClick,
        )
    } else {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role,
            onClick = onClick,
        )
    }
    Box(
        modifier = modifier
            .defaultMinSize(minHeight = Dimens.touchTarget)
            .then(clickModifier),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = minPillHeight)
                .squircleSurface(containerColor, cornerRadius)
                .then(
                    if (borderColor.alpha > 0f) {
                        Modifier.squircleOverlayBorder(Dimens.strokeThin, borderColor, cornerRadius)
                    } else {
                        Modifier
                    },
                )
                .indication(interactionSource, LocalIndication.current)
                .padding(contentPadding),
            horizontalArrangement = horizontalArrangement,
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
    }
}
