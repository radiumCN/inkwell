package com.radium.inkwell.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.offset
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassActionBar
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.glass.GlassNavigationBarDefaults as BarDefaults
import top.yukonga.miuix.kmp.glass.GlassNavigationItem
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val DISABLED_ALPHA = 0.38f

/** rc07 的 GlassActionBar 只支持整栏着色。需要逐项控制的行用同材质的 GlassFloatingToolbar。 */
@Composable
internal fun GlassBatchActionRow(
    actions: List<BatchAction>,
    availableWidth: Dp,
    surface: FloatingBarSurface,
    visible: Boolean,
    menuButton: BatchAction,
    menu: @Composable () -> Unit,
) {
    val width = minOf(availableWidth, BarDefaults.maxWidth(actions.size))
    val slot = (width - BarDefaults.ContentPaddingHorizontal * 2) / actions.size
    // rc07 在 1.6 倍切到大字档。按全角汉字宽度预留一点余量，避免末字单独折行。
    val font = if (LocalDensity.current.fontScale >= 1.6f) BarDefaults.LargeLabelSize else BarDefaults.LabelSize
    val labelWidth = slot - BarDefaults.IndicatorOverhang * 2 - Dimens.gapXS
    fun label(action: BatchAction) = if (font * action.label.length > labelWidth) action.shortLabel else action.label

    val scheme = MiuixTheme.colorScheme
    val text = surface.contrast.readable(scheme.onSurface)
    val shape = BarDefaults.shape()
    val modifier = Modifier.width(width)
    if (actions.all { it.enabled && !it.destructive && it !== menuButton }) {
        // 外层已处理进退场，切换可见性时只需取消尚未松开的手势。
        key(visible) {
            GlassActionBar(
                items = actions.map { action ->
                    val caption = label(action)
                    GlassNavigationItem(action.icon, caption, contentDescription = action.label.takeIf { it != caption })
                },
                onAction = { index -> if (visible) actions[index].onClick() },
                modifier = modifier.blockTouchesBelow().floatingBarEdge(surface, shape),
                defaultWindowInsetsPadding = false,
                backdrop = surface.backdrop,
                material = surface.material,
                stroke = surface.stroke,
                shadow = null,
                contentColor = text,
            )
        }
        return
    }

    AppGlassToolbar(surface, modifier, shape = shape) {
        Row(
            modifier = Modifier.padding(horizontal = BarDefaults.ContentPaddingHorizontal),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val danger = surface.contrast.readable(scheme.error)
            actions.forEach { action ->
                key(action.label) {
                    BatchActionButton(
                        action = action,
                        caption = label(action),
                        color = if (action.destructive) danger else text,
                        font = font,
                        visible = visible,
                        modifier = Modifier.weight(1f),
                        menu = if (action === menuButton) menu else null,
                    )
                }
            }
        }
    }
}

/** 点击范围是完整的一格。按压胶囊可以越过格边，菜单和按钮共用这一格的坐标。 */
@Composable
private fun BatchActionButton(
    action: BatchAction,
    caption: String,
    color: Color,
    font: Dp,
    visible: Boolean,
    modifier: Modifier,
    menu: (@Composable () -> Unit)?,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val highlight by animateColorAsState(
        targetValue = if (pressed) BarDefaults.indicatorPressedColor() else Color.Transparent,
        animationSpec = if (pressed) GlassMotion.navPressEnter() else GlassMotion.navPressExit(),
    )
    val opacity by animateFloatAsState(
        targetValue = when {
            !action.enabled -> DISABLED_ALPHA
            pressed -> BarDefaults.PressedAlpha
            else -> 1f
        },
        animationSpec = GlassMotion.navContentFloat(),
    )
    Box(
        modifier = modifier
            .heightIn(min = BarDefaults.Height)
            .clickable(
                enabled = visible && action.enabled,
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = action.onClick,
            )
            .semantics { if (caption != action.label) contentDescription = action.label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .padding(vertical = BarDefaults.IndicatorPaddingVertical)
                // 横向扩出量按左右各自取整，沿用 weight 分配后的实际像素宽度。
                .layout { child, bounds ->
                    val extra = BarDefaults.IndicatorOverhang.roundToPx()
                    val indicator = child.measure(bounds.offset(horizontal = extra * 2))
                    layout(bounds.maxWidth, indicator.height) { indicator.placeRelative(-extra, 0) }
                }
                .background(highlight, BarDefaults.shape()),
        )
        Column(
            modifier = Modifier
                .graphicsLayer { alpha = opacity }
                .padding(horizontal = BarDefaults.IndicatorOverhang, vertical = BarDefaults.ContentPaddingVertical),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(action.icon, contentDescription = null, tint = color, modifier = Modifier.size(BarDefaults.IconSize))
            Text(
                text = caption,
                color = color,
                style = MiuixTheme.textStyles.footnote2.copy(fontSize = with(LocalDensity.current) { font.toSp() }),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        menu?.invoke()
    }
}
