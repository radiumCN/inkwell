package com.radium.inkwell.ui.reader

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.argbToHsv
import com.radium.inkwell.ui.theme.hsvToColor
import com.radium.inkwell.ui.theme.toArgbLong
import top.yukonga.miuix.kmp.basic.HsvHueSlider
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal data class PaperPaletteColor(val hue: Float, val saturation: Float, val brightness: Float) {
    fun argb(): Long = hsvToColor(hue, saturation, brightness).toArgbLong()

    companion object {
        fun from(argb: Long, previousHue: Float = 0f): PaperPaletteColor {
            val (hue, saturation, brightness) = argbToHsv(argb)
            return PaperPaletteColor(if (saturation == 0f) previousHue else hue, saturation, brightness)
        }
    }
}

@Composable
internal fun PaperPalette(palette: State<PaperPaletteColor>, onPick: (PaperPaletteColor) -> Unit) {
    val color = palette.value
    val latestOnPick = rememberUpdatedState(onPick)
    val outline = MiuixTheme.colorScheme.dividerLine
    fun adjust(next: PaperPaletteColor): Boolean {
        if (next == color) return false
        onPick(next)
        return true
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
        Spacer(
            Modifier.fillMaxWidth()
                .height(Dimens.paperPaletteHeight)
                .squircleClip(AppShapes.radiusMedium)
                .squircleBorder(Dimens.strokeThin, outline, AppShapes.radiusMedium)
                .drawWithCache {
                    val inset = Dimens.gapM.toPx()
                    val width = paletteSpan(size.width, inset)
                    val height = paletteSpan(size.height, inset)
                    val saturation = Brush.horizontalGradient(
                        listOf(Color.White, Color.White.copy(alpha = 0f)),
                        startX = inset, endX = inset + width,
                    )
                    val brightness = Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0f), Color.Black),
                        startY = inset, endY = inset + height,
                    )
                    onDrawBehind {
                        val current = palette.value
                        drawRect(hsvToColor(current.hue, 1f, 1f))
                        drawRect(saturation)
                        drawRect(brightness)
                        val center = Offset(inset + current.saturation * width, inset + (1f - current.brightness) * height)
                        drawCircle(Color.Black, Dimens.gapS.toPx() + Dimens.strokeThin.toPx(), center)
                        drawCircle(Color.White, Dimens.gapS.toPx(), center)
                        drawCircle(Color(current.argb()), Dimens.gapS.toPx() - Dimens.strokeThick.toPx(), center)
                    }
                }
                .pointerInput(palette) {
                    val inset = Dimens.gapM.toPx()
                    fun pick(position: Offset) {
                        latestOnPick.value(palette.value.copy(
                            saturation = paletteFraction(position.x, size.width.toFloat(), inset),
                            brightness = 1f - paletteFraction(position.y, size.height.toFloat(), inset),
                        ))
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        down.consume()
                        pick(down.position)
                        drag(down.id) {
                            it.consume()
                            pick(it.position)
                        }
                    }
                }
                .semantics {
                    contentDescription = "调色盘"
                    stateDescription = paperColorHex(color.argb())
                    customActions = listOf(
                        CustomAccessibilityAction("颜色更鲜艳") {
                            adjust(color.copy(saturation = (color.saturation + 0.05f).coerceAtMost(1f)))
                        },
                        CustomAccessibilityAction("颜色更淡") {
                            adjust(color.copy(saturation = (color.saturation - 0.05f).coerceAtLeast(0f)))
                        },
                        CustomAccessibilityAction("颜色更亮") {
                            adjust(color.copy(brightness = (color.brightness + 0.05f).coerceAtMost(1f)))
                        },
                        CustomAccessibilityAction("颜色更暗") {
                            adjust(color.copy(brightness = (color.brightness - 0.05f).coerceAtLeast(0f)))
                        },
                    )
                },
        )
        Box(Modifier.semantics(mergeDescendants = true) { contentDescription = "色相" }) {
            // Miuix 0.9.5 的色相条接收角度，回调给的是轨道进度。
            HsvHueSlider(color.hue, { fraction -> onPick(palette.value.copy(hue = fraction * 360f)) })
        }
    }
}

private fun paletteSpan(length: Float, inset: Float): Float = (length - 2f * inset).coerceAtLeast(1f)

private fun paletteFraction(position: Float, length: Float, inset: Float): Float =
    ((position - inset) / paletteSpan(length, inset)).coerceIn(0f, 1f)
