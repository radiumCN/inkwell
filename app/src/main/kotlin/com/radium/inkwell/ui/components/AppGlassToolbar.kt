package com.radium.inkwell.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbar
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbarDefaults
import top.yukonga.miuix.kmp.material.GlassColorBlendMode
import top.yukonga.miuix.kmp.material.GlassColorLayer
import top.yukonga.miuix.kmp.material.GlassMaterial as MiuixGlassMaterial
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 玻璃材质和字色共用同一个叠色。缺少取样层或无法保证对比度时，交给 Miuix 画实色底。 */
internal class FloatingBarSurface(
    candidate: LayerBackdrop?,
    val fill: Color,
    val dark: Boolean,
    val soft: Boolean,
    val paper: Boolean,
) {
    private val params = glassMaterial(soft)
    private val veil = if (paper) fill.copy(alpha = params.readerTintAlpha) else toolbarGlassVeil(fill, dark, soft)
    private val glassContrast = candidate?.let { GlassContrast.over(veil, dark, soft) }
    val backdrop = candidate.takeIf { glassContrast != null }
    val contrast = glassContrast ?: GlassContrast.solid(fill)
    val stroke = if (backdrop != null && !soft) smallGlassStroke(dark) else null
    val material = MiuixGlassMaterial(
        blurRadius = (if (paper) params.readerBlur else params.toolbarBlur).dp,
        first = GlassColorLayer(veil, GlassColorBlendMode.SrcOver),
    )
}

@Composable
internal fun rememberFloatingBarSurface(backdrop: LayerBackdrop?, paper: Boolean): FloatingBarSurface {
    val scheme = MiuixTheme.colorScheme
    val style = LocalPopupStyle.current
    val candidate = backdrop.takeIf { style.usesGlass && supportsGlassEffects() }
    // ReaderThemeScope 的 background 是与正文相差一档的浮层纸色，浅色纸的卡片色与正文相同。
    val fill = if (paper) scheme.background else scheme.surfaceContainer
    val dark = (if (paper) fill else scheme.surface).luminance() < 0.5f
    return remember(candidate, fill, dark, style, paper) {
        FloatingBarSurface(candidate, fill, dark, style.isSoftGlass, paper)
    }
}

@Composable
internal fun Modifier.floatingBarEdge(
    surface: FloatingBarSurface,
    shape: GlassShape,
    radius: Dp = GlassFloatingToolbarDefaults.CornerRadius,
): Modifier {
    if (surface.backdrop == null) return border(Dimens.strokeThin, MiuixTheme.colorScheme.dividerLine, shape)
    // 正文取样首帧仍有纸色托底。仅叠光学边，不在图文上方再铺白光。
    val base = if (surface.paper) background(surface.fill, shape) else this
    return if (surface.soft) base.softGlassEdge(surface.fill, radius, surface.dark, glow = false) else base
}

/** 外距留给调用方测量，只有胶囊本身拦截触摸。玻璃只由 GlassFloatingToolbar 取样一次。 */
@Composable
internal fun AppGlassToolbar(
    surface: FloatingBarSurface,
    modifier: Modifier = Modifier,
    radius: Dp = GlassFloatingToolbarDefaults.CornerRadius,
    shape: GlassShape = remember(radius) { GlassShape(radius) },
    content: @Composable () -> Unit,
) {
    GlassFloatingToolbar(
        modifier = modifier.blockTouchesBelow().floatingBarEdge(surface, shape, radius),
        outSidePadding = PaddingValues(0.dp),
        shape = shape,
        backdrop = surface.backdrop,
        material = surface.material,
        fill = surface.fill,
        stroke = surface.stroke,
        shadow = null,
        content = content,
    )
}
