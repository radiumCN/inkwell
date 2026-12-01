package com.radium.inkwell.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance

/** 关于页用普通径向渐变绘制柔光，避免首次打开时编译专用背景着色器。 */
@Composable
internal fun FlowBackground(baseColor: Color, modifier: Modifier = Modifier) {
    val motion = if (animationsEnabled()) {
        rememberInfiniteTransition(label = "aboutBackground").animateFloat(
            initialValue = -1f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 7_500, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "aboutGlowOffset",
        )
    } else {
        null
    }
    val dark = baseColor.luminance() < 0.5f
    val blue = if (dark) Color(0xFF23377A) else Color(0xFFB5CCFF)
    val pink = if (dark) Color(0xFF492B65) else Color(0xFFF6C9DE)
    Spacer(
        modifier
            .clipToBounds()
            .background(baseColor)
            .drawWithCache {
                if (size.width <= 0f || size.height <= 0f) return@drawWithCache onDrawBehind {}
                val width = size.width
                val height = size.height
                val margin = width * 0.08f
                val area = Size(width + 2 * margin, height)
                val left = Offset(-margin, 0f)
                val blueGlow = Brush.radialGradient(
                    listOf(blue, blue.copy(alpha = 0f)),
                    center = Offset(width * 0.78f, height * 0.20f),
                    radius = maxOf(width * 0.7f, height),
                )
                val pinkGlow = Brush.radialGradient(
                    listOf(pink, pink.copy(alpha = 0f)),
                    center = Offset(width * 0.15f, height * 0.45f),
                    radius = maxOf(width * 0.62f, height * 0.8f),
                )
                onDrawBehind {
                    val shift = margin * (motion?.value ?: 0f)
                    translate(left = shift) { drawRect(blueGlow, topLeft = left, size = area) }
                    translate(left = -shift) { drawRect(pinkGlow, topLeft = left, size = area) }
                }
            },
    )
}
