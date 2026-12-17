package com.radium.inkwell.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.PopupGlassStyle
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.rememberCrossWindowBlurEnabled
import com.radium.inkwell.ui.components.squircleShape
import com.radium.inkwell.ui.components.supportsGlassEffects
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.math.abs
import kotlin.math.ceil
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassStyles
import top.yukonga.miuix.kmp.material.ShaderBrushCache
import top.yukonga.miuix.kmp.material.drawGlassEdge
import top.yukonga.miuix.kmp.material.drawGlassRim
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.squircle.addSquircleRect
import top.yukonga.miuix.kmp.squircle.isSquircleEnabled
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.Colors

/**
 * 阅读设置弹出层处于全板磨砂玻璃态时的配色与内卡上下文。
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
    val cardAlpha = when {
        soft && dark -> READER_SOFT_CARD_GLASS_ALPHA_DARK
        soft -> READER_SOFT_CARD_GLASS_ALPHA_LIGHT
        dark -> READER_CARD_GLASS_ALPHA_DARK
        else -> READER_CARD_GLASS_ALPHA_LIGHT
    }

    val overlay = panel.background
    val solidCard = panel.surfaceContainer
    val glassCard = solidCard.copy(alpha = cardAlpha)

    val sheetOverInk = readerSettingsGlassFloor(overlay, topAlpha, ink)
    val sheetOverPaper = readerSettingsGlassFloor(overlay, topAlpha, paper)
    val sheetSurfaces = listOf(overlay, sheetOverInk, sheetOverPaper)

    val cardOverInk = glassCard.compositeOver(sheetOverInk)
    val cardOverPaper = glassCard.compositeOver(sheetOverPaper)
    val cardSurfaces = listOf(solidCard, cardOverInk, cardOverPaper)

    fun hardest(surfaces: List<Color>): Color = if (dark) {
        surfaces.maxBy { it.luminance() }
    } else {
        surfaces.minBy { it.luminance() }
    }

    fun readableOnAll(color: Color, surfaces: List<Color>): Color? {
        val anchor = hardest(surfaces)
        val opaque = if (color.alpha < 1f) color.compositeOver(anchor) else color
        val pushed = AppThemes.readableOn(opaque, anchor)
        return pushed.takeIf { candidate -> surfaces.all { AppThemes.contrast(candidate, it) >= 4.5f } }
    }

    val sheetOnSurface = readableOnAll(panel.onSurface, sheetSurfaces) ?: return null
    val sheetSummary = readableOnAll(panel.onSurfaceVariantSummary, sheetSurfaces) ?: return null
    val sheetAccent = readableOnAll(panel.primary, sheetSurfaces) ?: return null

    val cardOnSurface = readableOnAll(panel.onSurfaceContainer, cardSurfaces) ?: return null
    val cardSummary = readableOnAll(panel.onSurfaceContainerVariant, cardSurfaces) ?: return null
    val allSurfaces = sheetSurfaces + cardSurfaces
    val readablePrimary = readableOnAll(panel.primary, allSurfaces) ?: return null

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
    val popupStyle = PopupGlassStyle(
        dark = dark,
        readablePrimary = readablePrimary,
        innerCardColor = glassCard,
        innerCardBorder = Color.White.copy(alpha = if (dark) READER_CARD_BORDER_DARK else READER_CARD_BORDER_LIGHT),
        pillButtonColor = solidCard.copy(alpha = if (dark) READER_CARD_GLASS_ALPHA_DARK else READER_CARD_GLASS_ALPHA_LIGHT),
        pillButtonBorder = if (dark) Color.White.copy(alpha = 0.16f) else sheetOnSurface.copy(alpha = 0.08f),
        actionCircleColor = if (dark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.72f),
        actionCircleBorder = Color.White.copy(alpha = if (dark) 0.18f else 0.90f),
    )
    return ReaderSettingsGlass(
        sheetScheme = sheetScheme,
        popupStyle = popupStyle,
        topAlpha = topAlpha,
        bottomAlpha = bottomAlpha,
        dark = dark,
        soft = soft,
    )
}

internal fun readerSettingsGlassFloor(overlay: Color, alpha: Float, under: Color): Color =
    overlay.copy(alpha = alpha).compositeOver(under)

/**
 * 阅读设置弹出层的全板磨砂玻璃表面：
 * - 复用全站弹层的 **1/6 降采样 + 单次烘焙静态离屏 `GraphicsLayer`**，仅在画布尺寸或 [contentRevision]
 *   （纸色 / 正文重排）变化时重绘一次；面板进退场、内部长列表 60fps 滚动、页签横滑与拖动收起全程零重模糊。
 * - [shown] 由拖动亮度/字号滑轨驱动（1f → 0f）：淡出时直接通过硬件图层 alpha 与渐变透明度平滑让出整屏正文，
 *   不触发重组也不重新烘焙。
 * - [backdrop] 为 null（轻量显示）或 [glass] 为 null（系统关模糊 / 极端中灰纸色）时回退纯实色 [overlayColor]。
 */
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
    val activeGlass = glass?.takeIf { backdrop != null && supportsGlassEffects() }
    val softGlass = activeGlass?.soft == true
    val rawSample = if (activeGlass != null) rememberGraphicsLayer() else null
    val bakedSample = if (activeGlass != null) rememberGraphicsLayer() else null
    val rimBrushCache = remember(softGlass) { if (softGlass) ShaderBrushCache() else null }
    val edgeBrushCache = remember(softGlass) { if (softGlass) ShaderBrushCache() else null }
    val squircleEnabled = isSquircleEnabled()
    val downscale = if (softGlass) READER_SOFT_GLASS_DOWNSCALE else READER_GLASS_DOWNSCALE
    val blurDp = if (softGlass) READER_SOFT_GLASS_BLUR_SHEET else READER_GLASS_BLUR_SHEET
    val miuixGlassShape = remember(softGlass, radius) {
        if (!softGlass) null else GlassShape(topStart = radius, topEnd = radius, bottomEnd = 0.dp, bottomStart = 0.dp)
    }
    val darkFlag = activeGlass?.dark ?: (overlayColor.luminance() < 0.5f)
    val miuixGlassStyle = remember(softGlass, darkFlag) {
        if (!softGlass) null else GlassStyles.forTheme(darkFlag, GlassStyles.CommonMediumRegularLowLight, GlassStyles.CommonMediumRegularDark)
    }
    val miuixEdgeStroke = remember(softGlass, darkFlag) {
        if (!softGlass) null else GlassEdgeStrokes.forTheme(darkFlag, GlassEdgeStrokes.BigLight, GlassEdgeStrokes.BigDark)
    }
    val useMiuixOpticalRim = softGlass && isRenderEffectSupported() &&
        miuixGlassShape != null && miuixGlassStyle != null && miuixEdgeStroke != null &&
        rimBrushCache != null && edgeBrushCache != null

    return squircleClip(topStart = radius, topEnd = radius, bottomStart = 0.dp, bottomEnd = 0.dp)
        .drawWithCache {
            val r = radius.toPx()
            val outline = Path().apply {
                addSquircleRect(
                    width = size.width,
                    height = size.height,
                    topLeft = r,
                    topRight = r,
                    bottomRight = 0f,
                    bottomLeft = 0f,
                    squircleEnabled = squircleEnabled,
                )
            }
            val dark = activeGlass?.dark ?: (overlayColor.luminance() < 0.5f)
            val veilBrush = if (activeGlass != null) {
                Brush.verticalGradient(
                    listOf(
                        overlayColor.copy(alpha = activeGlass.topAlpha),
                        overlayColor.copy(alpha = activeGlass.bottomAlpha),
                    ),
                )
            } else {
                null
            }
            val softGlowBrush = if (softGlass) {
                val glow = Color.White.copy(alpha = if (dark) 0.08f else 0.22f)
                Brush.verticalGradient(
                    listOf(glow, glow.copy(alpha = glow.alpha * 0.25f), Color.Transparent),
                    endY = (size.height * 0.48f).coerceAtLeast(1f),
                )
            } else {
                null
            }
            val rimTop = Color.White.copy(alpha = if (dark) READER_RIM_TOP_DARK else READER_RIM_TOP_LIGHT)
            val rimEndY = (size.height * 0.45f).coerceAtLeast(1f)
            val rimBrush = Brush.verticalGradient(listOf(rimTop, Color.Transparent), endY = rimEndY)
            val rimStroke = Stroke(width = Dimens.strokeThick.toPx())
            val outerEdgeColor = if (dark) {
                if (softGlass) Color.White.copy(alpha = 0.14f) else Color.Transparent
            } else {
                inkColor.copy(alpha = 0.08f)
            }
            val outerEdgeStroke = Stroke(width = Dimens.strokeThin.toPx())
            val sampleBlurPx = blurDp.toPx() / downscale
            var recordedSize = IntSize.Zero
            var recordedRevision: Any? = null

            onDrawWithContent {
                val opacity = shown().coerceIn(0f, 1f)
                if (opacity <= 0.001f) {
                    drawContent()
                    return@onDrawWithContent
                }
                val bCoords = backdrop?.backdropCoordinates
                val canSample = activeGlass != null && veilBrush != null && rawSample != null && bakedSample != null &&
                    bCoords?.isAttached == true &&
                    bCoords.size.width > 0 && bCoords.size.height > 0 &&
                    size.width > 0f && size.height > 0f

                if (canSample) {
                    val bSize = bCoords.size
                    if (recordedSize != bSize || recordedRevision != contentRevision) {
                        val sampleSize = IntSize(
                            ceil(bSize.width / downscale).toInt().coerceAtLeast(1),
                            ceil(bSize.height / downscale).toInt().coerceAtLeast(1),
                        )
                        rawSample.renderEffect = BlurEffect(sampleBlurPx, sampleBlurPx, TileMode.Clamp)
                        rawSample.record(density = this, layoutDirection = layoutDirection, size = sampleSize) {
                            // pageBackdrop 仅录正文笔迹，不带外层纸色，先铺纸色再叠正文图层。
                            drawRect(paperColor)
                            scale(1f / downscale, 1f / downscale, pivot = Offset.Zero) {
                                drawLayer(backdrop.graphicsLayer)
                            }
                        }
                        bakedSample.compositingStrategy = CompositingStrategy.Offscreen
                        bakedSample.record(density = this, layoutDirection = layoutDirection, size = sampleSize) {
                            drawLayer(rawSample)
                        }
                        recordedSize = bSize
                        recordedRevision = contentRevision
                    }
                    bakedSample.alpha = opacity
                    val offsetX = ((bSize.width - size.width) / 2f).coerceAtLeast(0f)
                    val offsetY = (bSize.height - size.height).coerceAtLeast(0f)
                    translate(-offsetX, -offsetY) {
                        scale(downscale, downscale, pivot = Offset.Zero) {
                            drawLayer(bakedSample)
                        }
                    }
                    drawRect(veilBrush, alpha = opacity)
                    if (softGlowBrush != null) {
                        drawRect(softGlowBrush, alpha = opacity)
                    }
                } else {
                    drawRect(overlayColor, alpha = overlayColor.alpha * opacity)
                }
                drawContent()
                if (useMiuixOpticalRim) {
                    drawGlassRim(
                        shape = miuixGlassShape,
                        style = miuixGlassStyle,
                        surface = overlayColor,
                        alpha = opacity * (if (dark) 0.88f else 0.94f),
                        brushCache = rimBrushCache,
                    )
                    drawGlassEdge(
                        shape = miuixGlassShape,
                        stroke = miuixEdgeStroke,
                        style = miuixGlassStyle,
                        surface = overlayColor,
                        alpha = opacity * (if (dark) 0.84f else 0.90f),
                        brushCache = edgeBrushCache,
                    )
                } else {
                    drawPath(outline, rimBrush, alpha = opacity, style = rimStroke)
                }
                if (activeGlass != null && outerEdgeColor.alpha > 0f) {
                    drawPath(outline, outerEdgeColor, alpha = opacity, style = outerEdgeStroke)
                }
            }
        }
}

/**
 * 拖动亮度 / 字号滑轨时的悬浮玻璃胶囊：
 * 面板淡出后仅保留当前滑轨浮在清晰正文上方，同样使用 1/6 降采样单次烘焙层，拖动期间 0 逐帧模糊开销。
 */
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
    val canGlass = backdrop != null &&
        LocalPopupStyle.current.usesGlass &&
        supportsGlassEffects() &&
        rememberCrossWindowBlurEnabled()
    val rawSample = if (canGlass) rememberGraphicsLayer() else null
    val bakedSample = if (canGlass) rememberGraphicsLayer() else null
    var anchorOffset by remember { mutableStateOf(Offset.Unspecified) }
    val squircleEnabled = isSquircleEnabled()

    Box(
        Modifier
            .graphicsLayer { alpha = if (active) 1f else sheetShown }
            .then(
                if (canGlass) {
                    Modifier.onGloballyPositioned { coords ->
                        val bCoords = backdrop.backdropCoordinates
                        if (coords.isAttached && bCoords?.isAttached == true) {
                            val next = bCoords.localPositionOf(coords, Offset.Zero)
                            val prev = anchorOffset
                            if (prev == Offset.Unspecified ||
                                abs(next.x - prev.x) > 1f ||
                                abs(next.y - prev.y) > 1f
                            ) {
                                anchorOffset = next
                            }
                        }
                    }
                } else {
                    Modifier
                },
            ),
    ) {
        val glassAlpha = 1f - sheetShown
        if (active && glassAlpha > 0f) {
            val radius = AppShapes.radiusLarge
            val shape = remember(radius) { squircleShape(radius) }
            val pillModifier = if (canGlass && rawSample != null && bakedSample != null) {
                Modifier
                    .squircleClip(radius)
                    .drawWithCache {
                        val outline = Path().apply {
                            addSquircleRect(
                                width = size.width,
                                height = size.height,
                                cornerRadius = radius.toPx(),
                                squircleEnabled = squircleEnabled,
                            )
                        }
                        val topAlpha = if (dark) READER_SLIDER_GLASS_TOP_DARK else READER_SLIDER_GLASS_TOP_LIGHT
                        val bottomAlpha = if (dark) READER_SLIDER_GLASS_BOTTOM_DARK else READER_SLIDER_GLASS_BOTTOM_LIGHT
                        val veil = Brush.verticalGradient(
                            listOf(color.copy(alpha = topAlpha), color.copy(alpha = bottomAlpha)),
                        )
                        val rimTop = Color.White.copy(alpha = if (dark) READER_RIM_TOP_DARK else READER_RIM_TOP_LIGHT)
                        val rim = Brush.verticalGradient(
                            listOf(rimTop, Color.Transparent),
                            endY = size.height.coerceAtLeast(1f),
                        )
                        val rimStroke = Stroke(width = Dimens.strokeThin.toPx())
                        val outerEdge = if (dark) Color.Transparent else inkColor.copy(alpha = 0.08f)
                        val sampleBlurPx = READER_GLASS_BLUR_SLIDER.toPx() / READER_GLASS_DOWNSCALE
                        var recordedSize = IntSize.Zero
                        var recordedPaper = Color.Unspecified

                        onDrawBehind {
                            val bCoords = backdrop.backdropCoordinates
                            val offset = anchorOffset
                            if (bCoords?.isAttached == true &&
                                bCoords.size.width > 0 && bCoords.size.height > 0 &&
                                offset != Offset.Unspecified
                            ) {
                                val bSize = bCoords.size
                                if (recordedSize != bSize || recordedPaper != paperColor) {
                                    val sampleSize = IntSize(
                                        ceil(bSize.width / READER_GLASS_DOWNSCALE).toInt().coerceAtLeast(1),
                                        ceil(bSize.height / READER_GLASS_DOWNSCALE).toInt().coerceAtLeast(1),
                                    )
                                    rawSample.renderEffect = BlurEffect(sampleBlurPx, sampleBlurPx, TileMode.Clamp)
                                    rawSample.record(density = this, layoutDirection = layoutDirection, size = sampleSize) {
                                        drawRect(paperColor)
                                        scale(1f / READER_GLASS_DOWNSCALE, 1f / READER_GLASS_DOWNSCALE, pivot = Offset.Zero) {
                                            drawLayer(backdrop.graphicsLayer)
                                        }
                                    }
                                    bakedSample.compositingStrategy = CompositingStrategy.Offscreen
                                    bakedSample.record(density = this, layoutDirection = layoutDirection, size = sampleSize) {
                                        drawLayer(rawSample)
                                    }
                                    recordedSize = bSize
                                    recordedPaper = paperColor
                                }
                                translate(-offset.x, -offset.y) {
                                    scale(READER_GLASS_DOWNSCALE, READER_GLASS_DOWNSCALE, pivot = Offset.Zero) {
                                        drawLayer(bakedSample)
                                    }
                                }
                                drawRect(veil)
                            } else {
                                drawRect(color)
                            }
                            drawPath(outline, rim, style = rimStroke)
                            if (outerEdge.alpha > 0f) {
                                drawPath(outline, outerEdge, style = rimStroke)
                            }
                        }
                    }
            } else {
                Modifier
                    .background(color, shape)
                    .drawWithCache {
                        val outline = Path().apply {
                            addSquircleRect(
                                width = size.width,
                                height = size.height,
                                cornerRadius = radius.toPx(),
                                squircleEnabled = squircleEnabled,
                            )
                        }
                        val rimTop = Color.White.copy(alpha = if (dark) READER_RIM_TOP_DARK else READER_RIM_TOP_LIGHT)
                        val rim = Brush.verticalGradient(
                            listOf(rimTop, Color.Transparent),
                            endY = size.height.coerceAtLeast(1f),
                        )
                        onDrawBehind { drawPath(outline, rim, style = Stroke(Dimens.strokeThin.toPx())) }
                    }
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

private const val READER_GLASS_DOWNSCALE = 6f
private const val READER_SOFT_GLASS_DOWNSCALE = 4f
private val READER_GLASS_BLUR_SHEET = 30.dp
private val READER_SOFT_GLASS_BLUR_SHEET = 20.dp
private val READER_GLASS_BLUR_SLIDER = 24.dp

internal const val READER_SHEET_GLASS_TOP_LIGHT = 0.64f
internal const val READER_SHEET_GLASS_BOTTOM_LIGHT = 0.80f
internal const val READER_SHEET_GLASS_TOP_DARK = 0.72f
internal const val READER_SHEET_GLASS_BOTTOM_DARK = 0.84f

internal const val READER_SOFT_SHEET_GLASS_TOP_LIGHT = 0.56f
internal const val READER_SOFT_SHEET_GLASS_BOTTOM_LIGHT = 0.72f
internal const val READER_SOFT_SHEET_GLASS_TOP_DARK = 0.68f
internal const val READER_SOFT_SHEET_GLASS_BOTTOM_DARK = 0.78f

internal const val READER_CARD_GLASS_ALPHA_LIGHT = 0.80f
internal const val READER_CARD_GLASS_ALPHA_DARK = 0.74f
internal const val READER_SOFT_CARD_GLASS_ALPHA_LIGHT = 0.72f
internal const val READER_SOFT_CARD_GLASS_ALPHA_DARK = 0.68f

private const val READER_SLIDER_GLASS_TOP_LIGHT = 0.74f
private const val READER_SLIDER_GLASS_BOTTOM_LIGHT = 0.86f
private const val READER_SLIDER_GLASS_TOP_DARK = 0.76f
private const val READER_SLIDER_GLASS_BOTTOM_DARK = 0.86f

private const val READER_CARD_BORDER_LIGHT = 0.88f
private const val READER_CARD_BORDER_DARK = 0.14f
private const val READER_RIM_TOP_LIGHT = 0.92f
private const val READER_RIM_TOP_DARK = 0.30f
