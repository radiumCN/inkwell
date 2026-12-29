package com.radium.inkwell.ui.reader

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.AppGlassToolbar
import com.radium.inkwell.ui.components.AppSurface
import com.radium.inkwell.ui.components.rememberFloatingBarSurface
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.GlassContrast
import com.radium.inkwell.ui.components.blockTouchesBelow
import com.radium.inkwell.ui.components.glassMaterial
import com.radium.inkwell.ui.components.smallGlassStroke
import com.radium.inkwell.ui.components.softGlassEdge
import com.radium.inkwell.ui.components.squircleShape
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.material.edgeStroke
import top.yukonga.miuix.kmp.squircle.addSquircleRect
import top.yukonga.miuix.kmp.squircle.isSquircleEnabled
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbarDefaults
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 贴边抽屉和独立浮卡共用纸色玻璃底，各自按实际轮廓处理裁剪和光学边。 */
@Composable
internal fun Modifier.readerGlass(
    backdrop: LayerBackdrop?,
    shape: Shape,
    tint: Color,
): Modifier {
    val popupStyle = LocalPopupStyle.current
    if (backdrop == null || !popupStyle.usesGlass) return this
    val material = glassMaterial(popupStyle.isSoftGlass)
    return textureBlur(
        backdrop = backdrop,
        shape = shape,
        blurRadius = material.readerBlur,
        colors = BlurDefaults.blurColors(
            blendColors = listOf(BlendColorEntry(color = tint.copy(alpha = material.readerTintAlpha))),
        ),
    )
}

internal data class ReaderFloatingColors(val background: Color, val content: Color, val action: Color) {
    val glass: Boolean get() = background == Color.Transparent
}

/** 选字、提示、注释和手势读数都压在正文或插图上。无法兼顾时整张卡退回纸色实底。 */
internal fun Colors.readerFloatingColors(style: PopupStyle, hasBackdrop: Boolean): ReaderFloatingColors {
    val glass = if (hasBackdrop && style.usesGlass) readerBarGlassColors(soft = style.isSoftGlass) else null
    return ReaderFloatingColors(
        background = if (glass != null) Color.Transparent else background,
        content = glass?.onSurface ?: AppThemes.readableOn(onBackground, background),
        action = glass?.primary ?: AppThemes.readableOn(primary, background),
    )
}

@Composable
internal fun rememberReaderFloatingColors(pageBackdrop: LayerBackdrop?): ReaderFloatingColors {
    val scheme = MiuixTheme.colorScheme
    val style = LocalPopupStyle.current
    val hasBackdrop = pageBackdrop != null
    return remember(
        scheme.background, scheme.surface, scheme.onSurface, scheme.onBackground,
        scheme.onSurfaceVariantSummary, scheme.primary, style, hasBackdrop,
    ) { scheme.readerFloatingColors(style, hasBackdrop) }
}

/** 独立定位的阅读操作栏。外边距和手柄避让由宿主按操作栏的实际尺寸计算。 */
@Composable
internal fun ReaderGlassToolbar(
    pageBackdrop: LayerBackdrop?,
    cornerRadius: Dp = GlassFloatingToolbarDefaults.CornerRadius,
    content: @Composable (ReaderFloatingColors) -> Unit,
) {
    val surface = rememberFloatingBarSurface(pageBackdrop, paper = true)
    val colors = rememberReaderFloatingColors(surface.backdrop)
    AppGlassToolbar(surface, radius = cornerRadius) {
        CompositionLocalProvider(LocalContentColor provides colors.content) { content(colors) }
    }
}

@Composable
internal fun Modifier.readerFloatingGlass(
    pageBackdrop: LayerBackdrop?,
    cornerRadius: Dp,
    colors: ReaderFloatingColors,
): Modifier {
    if (!colors.glass || pageBackdrop == null) return this
    val tint = readerOverlayColor()
    val dark = tint.luminance() < 0.5f
    val shape = remember(cornerRadius) { squircleShape(cornerRadius) }
    // 首帧尚未取到正文时也有不透明的纸色衬底。外层裁剪同时收住顶部漫反射和光学边。
    val base = squircleClip(cornerRadius).background(tint, shape).readerGlass(pageBackdrop, shape, tint)
    return if (LocalPopupStyle.current.isSoftGlass) base.softGlassEdge(tint, cornerRadius, dark)
    else base.edgeStroke(shape, smallGlassStroke(dark))
}

@Composable
internal fun ReaderFloatingSurface(
    pageBackdrop: LayerBackdrop?,
    cornerRadius: Dp,
    modifier: Modifier = Modifier,
    solidBorder: Boolean = false,
    content: @Composable (ReaderFloatingColors) -> Unit,
) {
    val colors = rememberReaderFloatingColors(pageBackdrop)
    AppSurface(
        cornerRadius = cornerRadius,
        modifier = modifier.readerFloatingGlass(pageBackdrop, cornerRadius, colors).blockTouchesBelow(),
        color = colors.background,
        contentColor = colors.content,
        borderColor = if (solidBorder && !colors.glass) MiuixTheme.colorScheme.dividerLine else null,
    ) { content(colors) }
}

/** 磨砂抽屉与正文间的淡墨细线。柔光边由菜单按上下停靠方向绘制。 */
@Composable
internal fun Modifier.readerDockedDrawerEdge(
    topDocked: Boolean,
    cornerRadius: Dp,
    inkColor: Color,
    dark: Boolean,
): Modifier {
    val squircleEnabled = isSquircleEnabled()
    val topR = if (topDocked) 0.dp else cornerRadius
    val bottomR = if (topDocked) cornerRadius else 0.dp
    return drawWithCache {
        val top = topR.toPx()
        val bottom = bottomR.toPx()
        val outline = Path().apply {
            addSquircleRect(
                width = size.width,
                height = size.height,
                topLeft = top,
                topRight = top,
                bottomRight = bottom,
                bottomLeft = bottom,
                squircleEnabled = squircleEnabled,
            )
        }
        val color = if (dark) Color.White.copy(alpha = 0.10f) else inkColor.copy(alpha = 0.08f)
        val stroke = Stroke(width = Dimens.strokeThin.toPx())
        onDrawWithContent {
            drawContent()
            drawPath(outline, color, style = stroke)
        }
    }
}

/** 与 textureBlur 的薄底使用同一个材质参数。 */
internal fun readerGlassFloor(tint: Color, ink: Color, soft: Boolean = false): Color =
    tint.copy(alpha = glassMaterial(soft).readerTintAlpha).compositeOver(ink)

/** 插图和书内颜色可能超出纸色与墨色范围。黑白取样两端也覆盖首帧实底。 */
internal fun Colors.readerBarGlassColors(soft: Boolean = false): Colors? {
    val veil = background.copy(alpha = glassMaterial(soft).readerTintAlpha)
    val contrast = GlassContrast.over(veil, dark = background.luminance() < 0.5f, soft = soft) ?: return null
    return copy(
        primary = contrast.readable(primary),
        onSurface = contrast.readable(onSurface),
        onSurfaceVariantSummary = contrast.readable(onSurfaceVariantSummary),
    )
}
