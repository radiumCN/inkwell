package com.radium.inkwell.ui.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassStyles
import top.yukonga.miuix.kmp.material.ShaderBrushCache
import top.yukonga.miuix.kmp.material.drawGlassEdge
import top.yukonga.miuix.kmp.material.drawGlassRim
import top.yukonga.miuix.kmp.material.edgeStroke
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.squircle.addSquircleRect
import top.yukonga.miuix.kmp.squircle.isSquircleEnabled
import top.yukonga.miuix.kmp.theme.Colors

/**
 * 阅读浮层玻璃底（阅读菜单上下抽屉、选字胶囊、划词翻译、文本弹注）：
 * 统一跟随 [LocalPopupStyle]（柔光玻璃 / 磨砂玻璃 / 实色卡片）：
 * - 柔光玻璃：更轻透的模糊（24dp）+ 72% 浮层薄底 + 柔和内发光 + Miuix AGSL 光学高光边（浮卡形态）；
 * - 磨砂玻璃：60dp 重度磨砂 + 80% 浮层薄底 + 原有边缘高光；
 * - 实色卡片或 [backdrop] 为 null：原样返回，由调用方铺实色底。
 */
@Composable
internal fun Modifier.readerGlass(
    backdrop: LayerBackdrop?,
    shape: Shape,
    tint: Color,
    stroke: EdgeStroke? = null,
    opticalCornerRadius: Dp? = null,
): Modifier {
    val popupStyle = LocalPopupStyle.current
    if (backdrop == null || !popupStyle.usesGlass) return this
    val softGlass = popupStyle.isSoftGlass
    val tintAlpha = if (softGlass) READER_SOFT_GLASS_TINT_ALPHA else READER_GLASS_TINT_ALPHA
    val blurRadius = if (softGlass) READER_SOFT_GLASS_BLUR_RADIUS else READER_GLASS_BLUR_RADIUS
    val colors = BlurDefaults.blurColors(
        blendColors = listOf(BlendColorEntry(color = tint.copy(alpha = tintAlpha))),
    )
    val dark = tint.luminance() < 0.5f
    val rimCache = remember(softGlass, opticalCornerRadius) {
        if (softGlass && opticalCornerRadius != null) ShaderBrushCache() else null
    }
    val edgeCache = remember(softGlass, opticalCornerRadius) {
        if (softGlass && opticalCornerRadius != null) ShaderBrushCache() else null
    }
    val blurred = this.textureBlur(
        backdrop = backdrop,
        shape = shape,
        blurRadius = blurRadius,
        colors = colors,
    )
    if (softGlass && stroke != null && opticalCornerRadius != null && isRenderEffectSupported() && rimCache != null && edgeCache != null) {
        val glassShape = remember(opticalCornerRadius) { GlassShape(opticalCornerRadius) }
        val glassStyle = remember(dark) {
            GlassStyles.forTheme(dark, GlassStyles.CommonSmallRegular, GlassStyles.CommonMediumRegularDark)
        }
        val edgeToken = remember(dark) {
            GlassEdgeStrokes.forTheme(dark, GlassEdgeStrokes.SmallLight, GlassEdgeStrokes.SmallDark)
        }
        val glow = Color.White.copy(alpha = if (dark) 0.08f else 0.22f)
        return blurred.drawWithCache {
            val glowBrush = Brush.verticalGradient(
                listOf(glow, Color.Transparent),
                endY = (size.height * 0.52f).coerceAtLeast(1f),
            )
            onDrawWithContent {
                drawRect(glowBrush)
                drawContent()
                drawGlassRim(glassShape, glassStyle, tint, if (dark) 0.88f else 0.94f, rimCache)
                drawGlassEdge(glassShape, edgeToken, glassStyle, tint, if (dark) 0.86f else 0.92f, edgeCache)
            }
        }
    }
    val softGlow = if (softGlass) {
        val glow = Color.White.copy(alpha = if (dark) 0.07f else 0.20f)
        Modifier.drawWithCache {
            val glowBrush = Brush.verticalGradient(
                listOf(glow, Color.Transparent),
                endY = (size.height * 0.52f).coerceAtLeast(1f),
            )
            onDrawWithContent {
                drawRect(glowBrush)
                drawContent()
            }
        }
    } else {
        Modifier
    }
    return blurred.then(softGlow).then(if (stroke != null) Modifier.edgeStroke(shape, stroke) else Modifier)
}

/**
 * 阅读菜单上下贴边圆角抽屉外轮廓 + 0.5dp 微墨界线：
 * - 顶栏：底角圆角（[topDocked] = true），底缘画 0.5dp 随纸张墨色的淡界线；
 * - 底栏：顶角 28dp 圆角（[topDocked] = false，与阅读设置/目录同心衔接），顶缘画 0.5dp 淡墨界线与柔和微光。
 * 柔光 / 磨砂 / 实色三档统一此柔和收口，告别通栏生硬直白线；背景形状已由调用方按 [squircleShape] 裁剪，此处不再重复套离屏裁剪层。
 */
@Composable
internal fun Modifier.readerDockedDrawerEdge(
    topDocked: Boolean,
    cornerRadius: Dp,
    inkColor: Color,
    dark: Boolean,
    softGlass: Boolean,
): Modifier {
    val squircleEnabled = isSquircleEnabled()
    val topR = if (topDocked) 0.dp else cornerRadius
    val bottomR = if (topDocked) cornerRadius else 0.dp
    return this.drawWithCache {
            val tPx = topR.toPx()
            val bPx = bottomR.toPx()
            val outline = Path().apply {
                addSquircleRect(
                    width = size.width,
                    height = size.height,
                    topLeft = tPx,
                    topRight = tPx,
                    bottomRight = bPx,
                    bottomLeft = bPx,
                    squircleEnabled = squircleEnabled,
                )
            }
            val hairlineColor = if (dark) {
                Color.White.copy(alpha = if (softGlass) 0.14f else 0.10f)
            } else {
                inkColor.copy(alpha = 0.08f)
            }
            val hairlineStroke = Stroke(width = Dimens.strokeThin.toPx())
            val softHighlight = if (softGlass) {
                val c = Color.White.copy(alpha = if (dark) 0.16f else 0.58f)
                if (topDocked) {
                    Brush.verticalGradient(listOf(Color.Transparent, c), startY = (size.height * 0.65f).coerceAtLeast(0f))
                } else {
                    Brush.verticalGradient(listOf(c, Color.Transparent), endY = (size.height * 0.35f).coerceAtLeast(1f))
                }
            } else {
                null
            }
            onDrawWithContent {
                drawContent()
                if (softHighlight != null) {
                    drawPath(outline, softHighlight, style = Stroke(width = Dimens.strokeThick.toPx()))
                }
                drawPath(outline, hairlineColor, style = hairlineStroke)
            }
        }
}

/** dp（miuix-blur 按 dp 收半径，上限 100） */
private const val READER_GLASS_BLUR_RADIUS = 60f
private const val READER_SOFT_GLASS_BLUR_RADIUS = 24f
private const val READER_GLASS_TINT_ALPHA = 0.8f
private const val READER_SOFT_GLASS_TINT_ALPHA = 0.72f

/**
 * 阅读玻璃最坏时的底色：浮层色 [tint] 叠八成（柔光模式 72%），压在一整片正文色 [ink] 上。
 */
internal fun readerGlassFloor(tint: Color, ink: Color, soft: Boolean = false): Color {
    val a = if (soft) READER_SOFT_GLASS_TINT_ALPHA else READER_GLASS_TINT_ALPHA
    return Color(
        red = tint.red * a + ink.red * (1 - a),
        green = tint.green * a + ink.green * (1 - a),
        blue = tint.blue * a + ink.blue * (1 - a),
    )
}

/**
 * 阅读玻璃上的强调色字：纸上够 4.5:1 的强调色，叠到玻璃上按 [readerGlassFloor] 再推一档。
 */
internal fun readerGlassAction(accent: Color, tint: Color, ink: Color, soft: Boolean = false): Color =
    AppThemes.readableOn(accent, readerGlassFloor(tint, ink, soft = soft))

/** 顶栏、底栏既可能透出纸或正文，也可能只画实色。找不到兼顾三种底的字色时保留实色栏。 */
internal fun Colors.readerBarGlassColors(ink: Color, soft: Boolean = false): Colors? {
    val overInk = readerGlassFloor(background, ink, soft = soft)
    val overPaper = readerGlassFloor(background, surface, soft = soft)
    fun readable(color: Color): Color? = AppThemes.readableOn(color, overInk).takeIf {
        AppThemes.contrast(it, background) >= 4.5f && AppThemes.contrast(it, overPaper) >= 4.5f
    }
    return copy(
        primary = readable(primary) ?: return null,
        onSurface = readable(onSurface) ?: return null,
        onSurfaceVariantSummary = readable(onSurfaceVariantSummary) ?: return null,
    )
}
