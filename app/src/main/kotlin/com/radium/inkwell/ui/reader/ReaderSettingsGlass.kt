package com.radium.inkwell.ui.reader

import android.graphics.BlendMode
import android.graphics.LinearGradient
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.supportsGlassEffects
import com.radium.inkwell.ui.components.squircleShape
import com.radium.inkwell.ui.theme.AppShapes
import kotlin.math.ceil
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.squircle.addSquircleRect
import top.yukonga.miuix.kmp.squircle.squircleClip

@Composable
internal fun Modifier.readerSettingsSurface(backdrop: LayerBackdrop?, color: Color, radius: Dp): Modifier {
    val glass = backdrop != null && color.alpha > 0f
    val sample = if (glass) rememberGraphicsLayer() else null
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    val position = if (glass) Modifier.onGloballyPositioned { coordinates = it } else Modifier
    return squircleClip(topStart = radius, topEnd = radius, bottomStart = 0.dp, bottomEnd = 0.dp)
        .then(position)
        .drawWithCache {
            // 只有上沿透出毛玻璃。到渐隐带底部恢复面板底色，设置分组仍落在实色上。
            val bandHeight = SettingsBandHeight.toPx().coerceAtMost(size.height).coerceAtLeast(1f)
            val fill = Brush.verticalGradient(
                listOf(color.copy(alpha = color.alpha * SheetGlassTint), color),
                endY = bandHeight,
            )
            val blurRadius = SettingsBlurRadius.dp.toPx() * color.alpha
            val padding = ceil(blurRadius * 3)
            val sampleSize = IntSize(
                ceil((size.width + padding * 2) * SettingsSampleScale).toInt(),
                ceil((bandHeight + padding * 2) * SettingsSampleScale).toInt(),
            )
            if (sample != null && supportsGlassEffects()) {
                val radiusPx = blurRadius * SettingsSampleScale
                val blur = RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                val fade = RenderEffect.createShaderEffect(
                    LinearGradient(
                        0f, (padding + bandHeight / 2) * SettingsSampleScale,
                        0f, (padding + bandHeight) * SettingsSampleScale,
                        AndroidColor.BLACK, AndroidColor.TRANSPARENT, Shader.TileMode.CLAMP,
                    ),
                )
                sample.renderEffect = RenderEffect.createBlendModeEffect(blur, fade, BlendMode.DST_IN)
                    .asComposeRenderEffect()
            }

            val highlight = glassHighlight(color)
            val rim = Brush.verticalGradient(
                listOf(highlight.copy(alpha = highlight.alpha * color.alpha), Color.Transparent),
                endY = bandHeight,
            )
            val outline = Path().apply { addSquircleRect(size.width, size.height, radius.toPx()) }
            onDrawWithContent {
                val anchor = coordinates
                if (backdrop != null && sample != null && anchor?.isAttached == true &&
                    backdrop.backdropCoordinates?.isAttached == true && size.width > 0f && size.height > 0f
                ) {
                    // 玻璃图层只记录上沿和滤镜取样余量，并以半分辨率模糊。文字与轮廓继续按原尺寸绘制。
                    sample.record(size = sampleSize) {
                        scale(SettingsSampleScale, SettingsSampleScale, pivot = Offset.Zero) {
                            translate(padding, padding) {
                                with(backdrop) { drawBackdrop(this@translate, anchor) }
                            }
                        }
                    }
                    clipRect(bottom = bandHeight) {
                        translate(-padding, -padding) {
                            scale(1f / SettingsSampleScale, 1f / SettingsSampleScale, pivot = Offset.Zero) {
                                drawLayer(sample)
                            }
                        }
                    }
                    drawRect(fill)
                } else {
                    drawRect(color)
                }
                drawContent()
                drawPath(outline, rim, style = Stroke(2.dp.toPx()))
            }
        }
}

@Composable
internal fun ReaderSettingsSlider(
    backdrop: LayerBackdrop?,
    color: Color,
    sheetShown: Float,
    active: Boolean,
    content: @Composable () -> Unit,
) {
    Box(Modifier.alpha(if (active) 1f else sheetShown)) {
        val glassAlpha = 1f - sheetShown
        if (active && glassAlpha > 0f) {
            val radius = AppShapes.radiusLarge
            val shape = remember(radius) { squircleShape(radius) }
            // 与阅读菜单的栏一样，先铺实色再取样。设备跳过模糊时，正文不会透到滑轨和读数上。
            val base = Modifier.background(color, shape)
            val material = if (backdrop == null) base else {
                base.textureBlur(
                    backdrop = backdrop,
                    shape = shape,
                    blurRadius = SettingsBlurRadius,
                    colors = BlurDefaults.blurColors(
                        blendColors = listOf(BlendColorEntry(color = color.copy(alpha = SliderGlassTint))),
                    ),
                )
            }
            Box(
                Modifier.matchParentSize().alpha(glassAlpha).then(material).drawWithCache {
                    val outline = Path().apply { addSquircleRect(size.width, size.height, radius.toPx()) }
                    val rim = Brush.verticalGradient(
                        listOf(glassHighlight(color), Color.Transparent),
                        endY = size.height.coerceAtLeast(1f),
                    )
                    onDrawBehind { drawPath(outline, rim, style = Stroke(1.dp.toPx())) }
                },
            )
        }
        // 滑杆本体始终留在原位，拖动中继续接收同一手势。
        content()
    }
}

private fun glassHighlight(color: Color): Color =
    Color.White.copy(alpha = if (color.luminance() < 0.5f) 0.24f else 0.78f)

private val SettingsBandHeight = 36.dp
private const val SettingsBlurRadius = 16f
private const val SettingsSampleScale = 0.5f
private const val SheetGlassTint = 0.78f
private const val SliderGlassTint = 0.92f
