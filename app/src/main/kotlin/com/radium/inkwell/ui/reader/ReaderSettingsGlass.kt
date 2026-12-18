package com.radium.inkwell.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.GlassContrast
import com.radium.inkwell.ui.components.glassInnerCardColor
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.PopupGlassStyle
import com.radium.inkwell.ui.components.glassMaterial
import com.radium.inkwell.ui.components.popupGlassStyle
import com.radium.inkwell.ui.components.popupGlassSurface
import com.radium.inkwell.ui.components.softGlowAlpha
import com.radium.inkwell.ui.components.squircleShape
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.Colors

/**
 * 阅读设置弹出层处于全板玻璃态时的配色与内卡上下文。
 *
 * 与全站 [PopupGlassStyle] 保持一致的分层语言，但完全跟随 [ReaderThemeScope] 纸色体系：
 * - 面板底板按纸色浮层 [readerOverlayColor] 叠柔和纵向渐变，顶缘到侧缘绘玻璃高光；
 * - 面板内分组卡（[ReaderGroup]）采用半透明提亮内卡 + `strokeThin` 玻璃细边；
 * - 任意自定义纸色若无法在「玻璃透字 / 玻璃透纸 / 实色降级」三种底上同时满足 ≥ 4.5:1，
 *   [readerSettingsGlass] 返回 null，自动退回实色面板与实色卡片。
 */
@Immutable
internal data class ReaderSettingsGlass(
    val sheetScheme: Colors,
    val popupStyle: PopupGlassStyle,
    val topAlpha: Float,
    val bottomAlpha: Float,
    val dark: Boolean,
    val soft: Boolean = false,
)

/**
 * 为阅读设置面板计算兼顾「磨砂/柔光透正文、透纸面、实色降级」的文字与卡片配色。
 * 找不到同时满足 ≥ 4.5:1 的方案（如中灰自定义纸）时返回 null，调用方无痕回退实色面板。
 */
internal fun readerSettingsGlass(panel: Colors, ink: Color, paper: Color, soft: Boolean = false): ReaderSettingsGlass? {
    val dark = paper.luminance() <= 0.5f
    val topAlpha = when {
        soft && dark -> READER_SOFT_SHEET_GLASS_TOP_DARK
        soft -> READER_SOFT_SHEET_GLASS_TOP_LIGHT
        dark -> READER_SHEET_GLASS_TOP_DARK
        else -> READER_SHEET_GLASS_TOP_LIGHT
    }
    val bottomAlpha = when {
        soft && dark -> READER_SOFT_SHEET_GLASS_BOTTOM_DARK
        soft -> READER_SOFT_SHEET_GLASS_BOTTOM_LIGHT
        dark -> READER_SHEET_GLASS_BOTTOM_DARK
        else -> READER_SHEET_GLASS_BOTTOM_LIGHT
    }
    val overlay = panel.background
    val solidCard = panel.surfaceContainer
    val glassCard = glassInnerCardColor(panel, overlay, dark, soft)

    val sheetSurfaces = readerPanelSurfaces(overlay, topAlpha, paper, ink, dark, soft)
    // 拖动时胶囊单独压在正文上，字号读数仍读取卡片文字色。
    val sliderSurfaces = readerPanelSurfaces(solidCard, readerSliderAlpha(dark, soft), paper, ink, dark, soft)
    val cardSurfaces = sliderSurfaces + sheetSurfaces.map { glassCard.compositeOver(it) }

    val all = GlassContrast.across(sheetSurfaces + cardSurfaces) ?: return null
    val sheet = GlassContrast.across(sheetSurfaces) ?: return null
    val card = GlassContrast.across(cardSurfaces) ?: return null
    val sheetOnSurface = sheet.readable(panel.onSurface)
    val sheetSummary = sheet.readable(panel.onSurfaceVariantSummary)
    val sheetAccent = sheet.readable(panel.primary)
    val cardOnSurface = card.readable(panel.onSurfaceContainer)
    val cardSummary = card.readable(panel.onSurfaceContainerVariant)

    // 保留 primary / onPrimary 原色，让滑轨、开关与选中色块圈保持鲜明的纸张/强调色；
    // 落在玻璃底上的页签读 onTertiaryContainer，文字按钮与数值读 PopupGlassStyle.readablePrimary 保对比度。
    val sheetScheme = panel.copy(
        onSurface = sheetOnSurface,
        onBackground = sheetOnSurface,
        onSurfaceVariantSummary = sheetSummary,
        onBackgroundVariant = sheetSummary,
        onSurfaceVariantActions = sheetSummary,
        onTertiaryContainer = sheetAccent,
        onSurfaceContainer = cardOnSurface,
        onSurfaceContainerVariant = cardSummary,
    )
    return ReaderSettingsGlass(
        sheetScheme = sheetScheme,
        popupStyle = popupGlassStyle(panel, overlay, dark, soft, all),
        topAlpha = topAlpha,
        bottomAlpha = bottomAlpha,
        dark = dark,
        soft = soft,
    )
}

internal fun readerSettingsGlassFloor(overlay: Color, alpha: Float, under: Color): Color =
    overlay.copy(alpha = alpha).compositeOver(under)

/** 覆盖实色回退、玻璃最薄处以及柔光顶端的白色漫反射。 */
internal fun readerPanelSurfaces(
    tint: Color,
    alpha: Float,
    underA: Color,
    underB: Color,
    dark: Boolean,
    soft: Boolean,
): List<Color> {
    val first = readerSettingsGlassFloor(tint, alpha, underA)
    val second = readerSettingsGlassFloor(tint, alpha, underB)
    val surfaces = listOf(tint, first, second)
    if (!soft) return surfaces
    val glow = Color.White.copy(alpha = softGlowAlpha(dark))
    return surfaces + listOf(glow.compositeOver(first), glow.compositeOver(second))
}

/** 整张面板与滑轨共用弹层取样器。拖动时仅让底板淡出，保留内容和手势。 */
@Composable
internal fun Modifier.readerSettingsSurface(
    backdrop: LayerBackdrop?,
    paperColor: Color,
    overlayColor: Color,
    inkColor: Color,
    shown: () -> Float,
    radius: Dp,
    glass: ReaderSettingsGlass?,
    contentRevision: Any,
): Modifier {
    if (glass == null || backdrop == null) {
        return squircleClip(topStart = radius, topEnd = radius, bottomStart = 0.dp, bottomEnd = 0.dp)
            .background(overlayColor.copy(alpha = shown().coerceIn(0f, 1f)))
    }
    return popupGlassSurface(
        backdrop = backdrop,
        pageColor = paperColor,
        tintColor = overlayColor,
        inkColor = inkColor,
        topAlpha = glass.topAlpha,
        bottomAlpha = glass.bottomAlpha,
        blurRadius = glassMaterial(glass.soft).readerSheetBlur,
        topCornerRadius = radius,
        bottomCornerRadius = 0.dp,
        dark = glass.dark,
        bottomDocked = true,
        softGlass = glass.soft,
        opacity = shown,
        contentRevision = contentRevision,
    )
}

/** 深纸柔光需要略加深底色，让最亮的正文和顶部漫反射同时透出时仍看得清字号。 */
internal fun readerSliderAlpha(dark: Boolean, soft: Boolean): Float = when {
    soft && dark -> 0.80f
    soft -> 0.70f
    dark -> 0.76f
    else -> 0.74f
}

@Composable
internal fun ReaderSettingsSlider(
    backdrop: LayerBackdrop?,
    paperColor: Color,
    inkColor: Color,
    color: Color,
    sheetShown: Float,
    active: Boolean,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    Box(Modifier.graphicsLayer { alpha = if (active) 1f else sheetShown }) {
        val glassAlpha = (1f - sheetShown).coerceIn(0f, 1f)
        if (active && glassAlpha > 0f) {
            val radius = AppShapes.radiusLarge
            val style = LocalPopupStyle.current
            val pillModifier = if (backdrop != null && style.usesGlass) {
                Modifier.popupGlassSurface(
                    backdrop = backdrop,
                    pageColor = paperColor,
                    tintColor = color,
                    inkColor = inkColor,
                    topAlpha = readerSliderAlpha(dark, style.isSoftGlass),
                    bottomAlpha = READER_SLIDER_GLASS_BOTTOM,
                    blurRadius = glassMaterial(style.isSoftGlass).readerSliderBlur,
                    topCornerRadius = radius,
                    bottomCornerRadius = radius,
                    dark = dark,
                    softGlass = style.isSoftGlass,
                )
            } else {
                Modifier.background(color, remember(radius) { squircleShape(radius) })
            }
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = glassAlpha }
                    .then(pillModifier),
            )
        }
        // 滑杆本体始终留在原位，拖动中继续接收同一手势。
        content()
    }
}

private const val READER_SLIDER_GLASS_BOTTOM = 0.86f

internal const val READER_SHEET_GLASS_TOP_LIGHT = 0.64f
internal const val READER_SHEET_GLASS_BOTTOM_LIGHT = 0.80f
internal const val READER_SHEET_GLASS_TOP_DARK = 0.72f
internal const val READER_SHEET_GLASS_BOTTOM_DARK = 0.84f

internal const val READER_SOFT_SHEET_GLASS_TOP_LIGHT = 0.56f
internal const val READER_SOFT_SHEET_GLASS_BOTTOM_LIGHT = 0.72f
internal const val READER_SOFT_SHEET_GLASS_TOP_DARK = 0.71f
internal const val READER_SOFT_SHEET_GLASS_BOTTOM_DARK = 0.78f
