package com.radium.inkwell.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 卡片里的整行页签。选中项由页面控制，切换需确认时等确认后再移动选中块。 */
@Composable
internal fun AppPageTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val scheme = MiuixTheme.colorScheme
    // Miuix 页签只显示一行。按选中时的粗体给出最小宽度，窄屏或大字号时由原生页签横滚。
    val measurer = rememberTextMeasurer()
    val style = MiuixTheme.textStyles.body2.copy(fontWeight = FontWeight.Bold)
    val sizes = remember(measurer, labels, style) { labels.map { measurer.measure(it, style).size } }
    val density = LocalDensity.current
    val minWidth = with(density) {
        maxOf(Dimens.touchTarget, sizes.maxOf { it.width }.toDp() + Dimens.gapS * 2)
    }
    val height = with(density) {
        // 轮廓内部上下各占 5dp，按 4dp 栅格预留，保证每个可选项本身至少高 48dp。
        maxOf(Dimens.touchTarget, sizes.maxOf { it.height }.toDp() + Dimens.gapXS * 2) + Dimens.gapM
    }
    TabRowWithContour(
        tabs = labels,
        selectedTabIndex = selectedIndex,
        onTabSelected = { if (enabled && it != selectedIndex) onSelect(it) },
        // 组件没有 enabled 参数，传输中向读屏公布当前页，隐藏不可执行的切换动作。
        modifier = if (enabled) modifier else modifier.clearAndSetSemantics {
            role = Role.Tab
            contentDescription = labels[selectedIndex]
            selected = true
            disabled()
        },
        minWidth = minWidth,
        maxWidth = maxOf(minWidth, TabRowDefaults.TabRowWithContourMaxWidth),
        height = height,
        cornerRadius = AppShapes.radiusSmall,
        itemSpacing = Dimens.gapXS,
        colors = TabRowDefaults.tabRowColors(
            backgroundColor = scheme.surfaceContainerHighest,
            contentColor = scheme.onSurfaceContainerHighest,
            selectedBackgroundColor = scheme.primary,
            selectedContentColor = scheme.onPrimary,
        ),
    )
}

/** 短下划线标记当前页，整格至少保留 48dp 的触控区。 */
@Composable
fun AppTextTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    fillWidth: Boolean = false,
    enabled: Boolean = true,
) {
    val scheme = MiuixTheme.colorScheme
    val accent = scheme.onTertiaryContainer
    val indication = LocalIndication.current
    Row(
        modifier.selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS),
    ) {
        labels.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            val pressSource = remember { MutableInteractionSource() }
            Box(
                (if (fillWidth) Modifier.weight(1f) else Modifier.widthIn(min = Dimens.textTabMinWidth))
                    .heightIn(min = Dimens.touchTarget)
                    .selectable(
                        selected = selected,
                        interactionSource = pressSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    modifier = Modifier
                        .padding(vertical = Dimens.gapXS)
                        .squircleClip(AppShapes.radiusSmall)
                        .indication(pressSource, indication)
                        .padding(Dimens.gapXS),
                    style = MiuixTheme.textStyles.body2,
                    textAlign = TextAlign.Center,
                    color = if (selected) accent else scheme.onSurfaceVariantSummary,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                )
                if (selected) {
                    Box(
                        Modifier.align(Alignment.BottomCenter)
                            .padding(bottom = Dimens.gapXS)
                            .size(Dimens.gapL, Dimens.tabIndicatorHeight)
                            .background(accent, CircleShape),
                    )
                }
            }
        }
    }
}

/**
 * 分段页签的内容区：按切换方向轻轻横移 + 淡入淡出。
 *
 * 两条硬约束，都是踩过的：
 * - **横移幅度只取宽度的 1/8**。整页滑过来在面板里太抢戏，像又开了一层导航。
 * - **关掉 SizeTransform**（`using(null)`）。各页高度不同，不关的话切过去会把容器「顶高」——
 *   拉高该由用户自己拖，不该是切 Tab 的副作用。所以调用方要给内容区**定高**或定上限，
 *   别让高度跟着当前页内容变。
 *
 * 动效全部读 [AppTheme.motionScheme]：位移用 spatial、淡入淡出用 effects，与顶栏/底栏/导航转场同一套节奏。
 */
@Composable
fun <T> AppTabContent(
    targetState: T,
    modifier: Modifier = Modifier,
    label: String = "AppTabContent",
    content: @Composable (T) -> Unit,
) {
    val motion = AppTheme.motionScheme
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        label = label,
        transitionSpec = {
            val forward = indexOf(targetState) >= indexOf(initialState)
            val enter = fadeIn(motion.defaultEffectsSpec()) + slideInHorizontally(
                animationSpec = motion.defaultSpatialSpec(),
                initialOffsetX = { if (forward) it / 8 else -it / 8 },
            )
            val exit = fadeOut(motion.fastEffectsSpec()) + slideOutHorizontally(
                animationSpec = motion.fastSpatialSpec(),
                targetOffsetX = { if (forward) -it / 8 else it / 8 },
            )
            (enter togetherWith exit).using(null)
        },
    ) { current -> Column(Modifier.fillMaxWidth()) { content(current) } }
}

/**
 * 只为判断「往左还是往右」。Tab 状态通常就是个 Int；不是 Int 时统一当作前进 ——
 * 方向猜错的代价只是横移方向反了，不值得为此逼调用方额外传一个比较器。
 */
private fun indexOf(state: Any?): Int = (state as? Int) ?: 0
