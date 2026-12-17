package com.radium.inkwell.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.radium.inkwell.core.model.FootnoteBody
import com.radium.inkwell.core.model.LinkTarget
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppSurface
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.blockTouchesBelow
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.smallGlassStroke
import com.radium.inkwell.ui.components.squircleShape
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class ActiveFootnote(
    val body: FootnoteBody,
    val anchorRect: Rect,
    val fallbackTarget: LinkTarget.Internal? = null,
)

/**
 * 电子书文本弹注浮层卡片：锚定在注标上方或下方，自动避开屏幕上下安全区与挖孔；
 * 遵循 [ReaderThemeScope] 纸色与 [LocalPopupStyle]（磨砂玻璃 / 实色卡片自动降级），长注释支持卡内滚动。
 */
@Composable
internal fun ReaderFootnoteCard(
    footnote: ActiveFootnote,
    pageBackdrop: LayerBackdrop?,
    onCopy: (String) -> Unit,
    onJump: ((LinkTarget.Internal) -> Unit)?,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    val overlayColor = readerOverlayColor()
    val popupStyle = LocalPopupStyle.current
    val useGlass = pageBackdrop != null && popupStyle.usesGlass
    val floor = if (useGlass) readerGlassFloor(overlayColor, scheme.onSurface, soft = popupStyle.isSoftGlass) else overlayColor
    val titleColor = remember(scheme.primary, floor) { AppThemes.readableOn(scheme.primary, floor) }
    val bodyColor = remember(scheme.onBackground, floor) { AppThemes.readableOn(scheme.onBackground, floor) }
    val shape = remember { squircleShape(AppShapes.radiusLarge) }
    val fullText = remember(footnote.body) { footnote.body.paragraphs.joinToString("\n") }

    val density = LocalDensity.current
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val safeTopPx = safeInsets.getTop(density)
    val safeBottomPx = safeInsets.getBottom(density)
    val gapPx = with(density) { Dimens.gapM.roundToPx() }
    val edgePx = with(density) { Dimens.listHorizontal.roundToPx() }
    var cardHeightPx by remember { mutableIntStateOf(0) }

    BoxWithConstraints(modifier) {
        val maxH = constraints.maxHeight
        val maxCardDp = with(density) { ((maxH - safeTopPx - safeBottomPx) * 0.44f).coerceAtLeast(180f).toDp() }
        val preferBelow = footnote.anchorRect.bottom + gapPx + cardHeightPx <= maxH - safeBottomPx - edgePx ||
            footnote.anchorRect.top - gapPx - cardHeightPx < safeTopPx + edgePx
        val yPx = if (preferBelow) {
            (footnote.anchorRect.bottom.roundToInt() + gapPx)
                .coerceAtMost((maxH - safeBottomPx - edgePx - cardHeightPx).coerceAtLeast(safeTopPx + edgePx))
        } else {
            (footnote.anchorRect.top.roundToInt() - gapPx - cardHeightPx)
                .coerceAtLeast(safeTopPx + edgePx)
        }

        val cardModifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.listHorizontal)
            .offset { IntOffset(0, yPx) }
            .onSizeChanged { cardHeightPx = it.height }
            .blockTouchesBelow()

        val content: @Composable () -> Unit = {
            Column(Modifier.padding(start = Dimens.listHorizontal, end = Dimens.gapS, top = Dimens.gapXS, bottom = Dimens.gapXS)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        footnote.body.title?.takeIf { it.isNotBlank() } ?: "注释",
                        style = MiuixTheme.textStyles.subtitle,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                    )
                    AppIconButton(onClick = onDismiss) {
                        Icon(AppIcons.Close, contentDescription = "关闭注释", tint = bodyColor)
                    }
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxCardDp)
                        .pageScroll()
                        .verticalScroll(rememberScrollState(), overscrollEffect = null)
                        .padding(end = Dimens.gapS, bottom = Dimens.gapS),
                    verticalArrangement = Arrangement.spacedBy(Dimens.gapS),
                ) {
                    footnote.body.paragraphs.forEach { para ->
                        Text(
                            para,
                            style = MiuixTheme.textStyles.body2,
                            color = bodyColor,
                        )
                    }
                }
                HorizontalDivider(Modifier.padding(end = Dimens.gapS))
                Row(
                    Modifier.fillMaxWidth().padding(end = Dimens.gapXS),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppTextButton("复制", onClick = { onCopy(fullText) }, contentColor = titleColor)
                    val jumpTarget = footnote.fallbackTarget
                    if (jumpTarget != null && onJump != null) {
                        Spacer(Modifier.padding(horizontal = Dimens.gapXS))
                        AppTextButton("跳转原处", onClick = { onJump(jumpTarget) }, contentColor = titleColor)
                    }
                }
            }
        }

        if (useGlass) {
            Box(
                cardModifier.readerGlass(
                    backdrop = pageBackdrop,
                    shape = shape,
                    tint = overlayColor,
                    stroke = smallGlassStroke(overlayColor.luminance() < 0.5f),
                    opticalCornerRadius = AppShapes.radiusLarge,
                ),
            ) {
                content()
            }
        } else {
            AppSurface(
                modifier = cardModifier,
                cornerRadius = AppShapes.radiusLarge,
                color = overlayColor,
                contentColor = bodyColor,
                borderColor = scheme.dividerLine,
            ) {
                content()
            }
        }
    }
}
