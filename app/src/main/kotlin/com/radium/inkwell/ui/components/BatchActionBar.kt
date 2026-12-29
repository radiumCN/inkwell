package com.radium.inkwell.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.clearAndSetSemantics
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbarDefaults
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults as BarDefaults
import top.yukonga.miuix.kmp.material.edgeStroke
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「图标在上、字在下」的按钮：用于阅读菜单和选文操作条。走 [AppTextButton]
 * （按下有 Miuix 的压暗反馈，禁用时自动压到 38%，可点高度保底 48dp）。名字由下面的字给，图标不再单独进读屏。
 */
@Composable
fun IconLabelButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = MiuixTheme.colorScheme.onSurface,
    contentPadding: PaddingValues = PaddingValues(horizontal = Dimens.gapM, vertical = Dimens.gapXS),
) {
    AppTextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        contentPadding = contentPadding,
        contentColor = contentColor,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(Dimens.iconMd))
            Text(label, style = MiuixTheme.textStyles.footnote1, maxLines = 1)
        }
    }
}

/** 多选态底部操作条上的一个动作 */
@Immutable
data class BatchAction(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    /** 删除这类不可撤销的：图标和字用 error 色 */
    val destructive: Boolean = false,
    /** 空间不足时使用短标签，读屏仍使用完整的 [label]。 */
    val shortLabel: String = label,
    /** 不经确认就会删除内容的动作只允许直接点按。 */
    val allowSlide: Boolean = true,
)

/**
 * 多选态的玻璃操作栏，放进 [AppScaffold] 的 `floatingToolbar`。列表末尾按整组实测高度留白。
 * [more] 中的低频动作从末尾的「更多」按钮弹出，它和普通动作一起计入分行。
 */
@Composable
fun BatchActionBar(
    visible: Boolean,
    actions: List<BatchAction>,
    onHeightChange: ((Dp) -> Unit)? = null,
    more: List<AppMenuItem> = emptyList(),
) {
    val show = visible && (actions.isNotEmpty() || more.isNotEmpty())
    FloatingBarFrame(show) { surface ->
        // 退场保留最后一组动作，避免「合订」「合并」先消失改变宽度和行数。
        var renderedActions by remember { mutableStateOf(actions) }
        var renderedMore by remember { mutableStateOf(more) }
        if (show) {
            renderedActions = actions
            renderedMore = more
        }
        var open by remember { mutableStateOf(false) }
        if (!show || renderedMore.isEmpty()) open = false
        val menuButton = remember { BatchAction(AppIcons.More, "更多", onClick = { open = true }) }
        val buttons = if (renderedMore.isEmpty()) renderedActions else renderedActions + menuButton
        BoxWithConstraints(
            Modifier.onFloatingToolbarHeightChanged(onHeightChange).padding(Dimens.gapS),
        ) {
            // Scaffold 已扣除系统边距。320dp 刚好容下书架隐藏区的六项，再窄就均分为多行。
            val width = minOf(maxWidth, BarDefaults.MaxWidth)
            val capacity = ((width - BarDefaults.ContentPaddingHorizontal * 2) / Dimens.touchTarget)
                .toInt().coerceAtLeast(1)
            val rows = (buttons.size + capacity - 1) / capacity
            val columns = (buttons.size + rows - 1) / rows
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimens.gapXS),
            ) {
                buttons.chunked(columns).forEach { row ->
                    GlassBatchActionRow(row, width, surface, show, menuButton) {
                        AppDropdownMenu(
                            expanded = open && show,
                            onDismissRequest = { open = false },
                            items = renderedMore.map { item ->
                                item.copy(onClick = {
                                    if (open && show) {
                                        open = false
                                        item.onClick()
                                    }
                                })
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 状态胶囊和朗读控制条。测量整块含外边距的高度，避免动画每帧改变列表留白或触发阅读页重新分页。
 * 书架叠放时由外层测量整组。阅读页使用 ReaderThemeScope 提供的浮层纸色。
 */
@Composable
internal fun FloatingGlassBar(
    visible: Boolean,
    onHeightChange: ((Dp) -> Unit)? = null,
    paper: Boolean = false,
    content: @Composable BoxWithConstraintsScope.(GlassContrast) -> Unit,
) {
    FloatingBarFrame(visible, paper) { surface ->
        AppGlassToolbar(
            surface = surface,
            modifier = Modifier
                .widthIn(max = Dimens.sheetMaxWidth)
                .onFloatingToolbarHeightChanged(onHeightChange)
                .padding(GlassFloatingToolbarDefaults.OutSidePadding),
        ) {
            BoxWithConstraints { content(surface.contrast) }
        }
    }
}

/** 普通浮条和多选操作栏共用进退场高度、取样条件与文字对比度。 */
@Composable
private fun FloatingBarFrame(
    visible: Boolean,
    paper: Boolean = false,
    content: @Composable (FloatingBarSurface) -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.then(if (visible) Modifier else Modifier.clearAndSetSemantics { }).layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            // 收缩到 0 高时同步把宽归零，让 Miuix Scaffold 视为无浮条，消除末尾 4dp 间距跳变。
            if (placeable.height == 0) layout(0, 0) {}
            else layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        },
        enter = floatingBottomBarEnter(),
        exit = floatingBottomBarExit(),
    ) {
        content(rememberFloatingBarSurface(LocalBarBackdrop.current, paper))
    }
}

/** 量取浮条槽占用的高度，非空时计入一次 Scaffold 的上抬。 */
@Composable
internal fun Modifier.onFloatingToolbarHeightChanged(onHeightChange: ((Dp) -> Unit)?): Modifier {
    if (onHeightChange == null) return this
    val density = LocalDensity.current
    return onSizeChanged { size ->
        onHeightChange(if (size.height == 0) 0.dp else with(density) { size.height.toDp() } + TOOLBAR_LIFT)
    }
}

/** Miuix Scaffold 把悬浮工具条摆在导航栏上面时再往上抬的那一截（它的 `FloatingToolbarSpacing`，私有常量） */
private val TOOLBAR_LIFT = Dimens.gapXS

/**
 * dp。Miuix 示例 App 悬浮导航栏的 25：底下的书名照样糊成认不出的一抹，封面的颜色、明暗块还留着，列表一滚就从胶囊里流过去。
 * 别再调回 100（示例「Texture Blur」那一档）：那是给整张卡片铺满的，放在 56dp 高的胶囊上，底下一大片被平均成一个颜色，看着就是实心。
 * 顶栏的玻璃圆按钮 / 胶囊（[BarButtonGroup]）是同一块玻璃，也读它
 */
@Composable
internal fun Modifier.toolbarGlass(
    backdrop: LayerBackdrop?,
    radius: Dp,
    tint: Color,
    dark: Boolean,
    soft: Boolean,
): Modifier {
    val shape = remember(radius) { squircleShape(radius) }
    // 仅顶栏延迟取样时传 null。先在平滑头图上画同一层叠色和细边，滑入时不提前启动模糊和光学着色器。
    val clipped = squircleClip(radius)
    val sampled = if (backdrop == null) clipped else clipped.textureBlur(
        backdrop = backdrop,
        shape = shape,
        blurRadius = glassMaterial(soft).toolbarBlur,
        colors = BlurDefaults.blurColors(),
    )
    val base = sampled.background(toolbarGlassVeil(tint, dark, soft))
    return if (soft && backdrop != null) base.softGlassEdge(tint, radius, dark)
    else base.edgeStroke(shape, smallGlassStroke(dark))
}

/** 操作条玻璃上那层卡片色（为什么要有它见 [BatchActionBar]） */
internal fun toolbarGlassVeil(card: Color, dark: Boolean, soft: Boolean = false): Color {
    val alpha = when {
        soft && dark -> TOOLBAR_SOFT_VEIL_DARK
        soft -> TOOLBAR_SOFT_VEIL_LIGHT
        dark -> TOOLBAR_VEIL_DARK
        else -> TOOLBAR_VEIL_LIGHT
    }
    return card.copy(alpha = alpha)
}

/** 在黑白取样与柔光两端之间没有通用字色时，不再取样，保留 Miuix 的实色工具条。 */
internal fun toolbarGlassContrast(card: Color, dark: Boolean, soft: Boolean = false): GlassContrast? =
    GlassContrast.over(toolbarGlassVeil(card, dark, soft), dark, soft)

// 薄底厚度：CoverGlassTest 按所有预设算「正文压在最坏的页面上够 4.5:1」最少要多厚，这里往上取整
internal const val TOOLBAR_VEIL_LIGHT = 0.55f
internal const val TOOLBAR_VEIL_DARK = 0.75f
// 暗色顶部还会叠 8% 白光。遮罩至少需 0.75 / (1 - 0.08)，避免浅色正文在白底下失去对比度。
internal const val TOOLBAR_SOFT_VEIL_LIGHT = TOOLBAR_VEIL_LIGHT
internal const val TOOLBAR_SOFT_VEIL_DARK = 0.82f
