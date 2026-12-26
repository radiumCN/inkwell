package com.radium.inkwell.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.FloatingToolbar
import top.yukonga.miuix.kmp.basic.FloatingToolbarDefaults
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.material.edgeStroke
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「图标在上、字在下」的按钮：阅读菜单底部的操作条、多选态的 [BatchActionBar]。走 [AppTextButton]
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
)

/**
 * 多选态的底部操作条，HyperOS 编辑模式的样子：顶栏只留「× · 已选 N 项 · 全选」，批量动作沉到屏幕底部一条悬浮的玻璃胶囊里
 * （[FloatingGlassBar]），图标在上、字在下。放进 [AppScaffold] 的 `floatingToolbar`。
 *
 * 从前批量动作全挤在顶栏：三四个光秃秃的图标加一个 ⋮，认不出哪个是哪个，「设置分组」这种常用的还藏在菜单里。
 * 拇指够得着的是屏幕底部，HyperOS 的相册、笔记、文件管理多选都是这么排的。
 *
 * [onHeightChange] 的用法见 [FloatingGlassBar]：多选态把它垫到列表末尾。
 *
 * @param more 一条放不下的低频动作：末尾放一个「更多」，点开是这些（[AppDropdownMenu]）
 */
@Composable
fun BatchActionBar(
    visible: Boolean,
    actions: List<BatchAction>,
    onHeightChange: ((Dp) -> Unit)? = null,
    more: List<AppMenuItem> = emptyList(),
) {
    // 退场动画期间冻结最后一次可见的动作列表，防止因 selected 清空导致条件按钮（如「合并」「合订」）在滑出途中突然消失、胶囊缩宽。
    var renderedActions by remember { mutableStateOf(actions) }
    var renderedMore by remember { mutableStateOf(more) }
    if (visible) {
        renderedActions = actions
        renderedMore = more
    }
    val scheme = MiuixTheme.colorScheme
    FloatingGlassBar(visible = visible, onHeightChange = onHeightChange) { contrast ->
        Row(Modifier.padding(horizontal = Dimens.gapS)) {
            val delete = contrast.readable(scheme.error)
            val text = contrast.readable(scheme.onSurface)
            renderedActions.forEach { action ->
                IconLabelButton(
                    icon = action.icon,
                    label = action.label,
                    onClick = action.onClick,
                    enabled = action.enabled && visible,
                    contentColor = if (action.destructive) delete else text,
                )
            }
            if (renderedMore.isNotEmpty()) {
                var open by remember { mutableStateOf(false) }
                if (!visible && open) open = false
                // 菜单和「更多」放进同一个 Box，从按钮上弹出来（见 AppDropdownMenu）
                Box {
                    IconLabelButton(
                        icon = AppIcons.More,
                        label = "更多",
                        onClick = { open = true },
                        enabled = visible,
                        contentColor = text,
                    )
                    AppDropdownMenu(
                        expanded = open && visible,
                        onDismissRequest = { open = false },
                        // 点了哪项都先收起菜单，调用方的 onClick 不必各自记得关
                        items = renderedMore.map { item -> item.copy(onClick = { open = false; item.onClick() }) },
                    )
                }
            }
        }
    }
}

/**
 * 屏幕底部悬浮的玻璃胶囊（Miuix [FloatingToolbar]）：多选态的 [BatchActionBar]、书架隐藏区展开后的状态胶囊都是它。
 * 放进 [AppScaffold] 的 `floatingToolbar`，出现 / 收起时从底部滑入滑出（[bottomBarEnter] / [bottomBarExit]）。
 * 使用同一位置的浮条按状态互斥。书架的朗读条和隐藏区胶囊可以垂直叠放。
 *
 * **玻璃**（在 AppScaffold 里才有可取样的页面图层）：对列表取样、糊开 [GlassMaterial.toolbarBlur]，Small Container 那档边缘高光，
 * 上面只垫一层卡片色薄底（同封面玻璃卡：底下是一本黑封面时字照样读得清，厚度见 CoverGlassTest）—— 照 Miuix 示例 App 的悬浮导航栏。
 * 从前是糊 100 + Colored Thick 混色 + 薄底：100 比胶囊还高一截，底下连同四周一大片被平均成近白，混色里还有一层 20% 的灰，
 * 压着封面的那截也是同一片浅灰，被指出「玻璃怎么没有透明的效果」。胶囊的形状自己裁：
 * Miuix 的悬浮工具条只画一块实心底，没有玻璃这一档。不在 AppScaffold 里时退回实色胶囊（卡片色、带一圈分隔线：
 * 深色下卡片色和列表的卡同一个色，只靠阴影 —— 黑底上看不见 —— 分不出条在哪）。
 *
 * **Miuix Scaffold 不把它算进给内容的 padding**：[onHeightChange] 报出它占掉的高度（连同 Scaffold 把它往上抬的那一截），
 * 单条显示时把这段高度垫到列表末尾。叠放时用 [onFloatingToolbarHeightChanged] 测量整组。
 * 提示条（Snackbar）不用管：Miuix Scaffold 自己把它摆在悬浮工具条上面。
 *
 * @param content 标题、说明、操作和图标都用传入的 [GlassContrast.readable] 在实际背景上取色。
 */
@Composable
internal fun FloatingGlassBar(
    visible: Boolean,
    onHeightChange: ((Dp) -> Unit)? = null,
    content: @Composable (GlassContrast) -> Unit,
) {
    val popupStyle = LocalPopupStyle.current
    val softGlass = popupStyle.isSoftGlass
    val candidate = LocalBarBackdrop.current.takeIf { popupStyle.usesGlass }
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.surface.luminance() < 0.5f
    val card = scheme.surfaceContainer
    val contrast = remember(card, dark, softGlass, candidate != null) {
        if (candidate == null) null else toolbarGlassContrast(card, dark, softGlass)
    }
    val backdrop = candidate.takeIf { contrast != null }
    val radius = FloatingToolbarDefaults.CornerRadius
    val glass = if (backdrop != null) {
        Modifier.toolbarGlass(backdrop, radius, scheme.surfaceContainer, dark, softGlass)
    } else {
        Modifier
    }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.layout { measurable, constraints ->
            val placeable = measurable.measure(constraints)
            // 收缩到 0 高时同步把宽归零，让 Miuix Scaffold 视为无浮条，消除末尾 4dp 间距跳变。
            if (placeable.height == 0) layout(0, 0) {}
            else layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        },
        enter = floatingBottomBarEnter(),
        exit = floatingBottomBarExit(),
    ) {
        FloatingToolbar(
            // 量的是连同外边距在内的整块：Scaffold 就按这一块的高度往导航栏上面摆。
            // 外边距挪到玻璃外面来（玻璃只铺胶囊本身），所以 Miuix 那份外边距给 0
            modifier = Modifier
                .widthIn(max = Dimens.sheetMaxWidth)
                .onFloatingToolbarHeightChanged(onHeightChange)
                .padding(FloatingToolbarDefaults.OutSidePadding)
                .then(glass)
                // 只挡胶囊本身（在外边距之后）：按钮之间的空隙别点到下面那本书 / 那一行
                .blockTouchesBelow(),
            color = if (backdrop != null) Color.Transparent else card,
            outSidePadding = PaddingValues(0.dp),
            // 玻璃不投影、不描实心的边：Miuix 的投影和那圈「分隔线」都是画在胶囊底下的实心块，半透明的玻璃会把它们透出来，
            // 胶囊里糊着一层灰。玻璃的边由边缘高光来画。没有玻璃（实色）时照旧描边
            shadowElevation = if (backdrop != null) 0.dp else FLAT_TOOLBAR_SHADOW,
            showDivider = backdrop == null,
        ) {
            content(contrast ?: GlassContrast.solid(card))
        }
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

/** 实色（没有玻璃）时的投影：Miuix 悬浮工具条的默认值 */
private val FLAT_TOOLBAR_SHADOW = Dimens.gapXS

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
