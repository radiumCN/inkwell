package com.radium.inkwell.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.glassMaterial
import kotlin.math.ceil
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 目录在同一个窗口内取样。模糊层放在遮罩和目录之外，快滚只更新目录内容。 */
@Composable
internal fun ReaderTocBackdrop(
    pageBackdrop: LayerBackdrop?,
    menuBackdrop: LayerBackdrop?,
    style: PopupStyle,
    opacity: () -> Float,
) {
    if (pageBackdrop == null || !style.usesGlass) return
    val material = glassMaterial(style.isSoftGlass)
    val downscale = material.tocDownscale
    val sample = rememberGraphicsLayer()
    val paper = MiuixTheme.colorScheme.surface
    val currentOpacity by rememberUpdatedState(opacity)
    val glassVisible by remember { derivedStateOf(structuralEqualityPolicy()) { currentOpacity() > 0f } }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned { coordinates = it }
            .graphicsLayer {
                // 透明度随面板遮罩更新，返回和拖动收起共用同一段动效。
                alpha = currentOpacity()
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
            .drawWithCache {
                val anchor = coordinates
                if (anchor?.isAttached != true || pageBackdrop.backdropCoordinates?.isAttached != true ||
                    size.width <= 0f || size.height <= 0f
                ) return@drawWithCache onDrawBehind {}

                val sampleSize = IntSize(
                    ceil(size.width / downscale).toInt(),
                    ceil(size.height / downscale).toInt(),
                )
                val sampleRadius = material.tocBlur.toPx() / downscale
                val menu = menuBackdrop?.takeIf { it.backdropCoordinates?.isAttached == true }
                var recorded = false
                onDrawBehind {
                    if (glassVisible) {
                        // 首次可见时取样。以后快滚和淡变只绘制这张 GPU 图层。
                        if (!recorded) {
                            sample.renderEffect = BlurEffect(sampleRadius, sampleRadius, TileMode.Clamp)
                            sample.record(density = this, layoutDirection = layoutDirection, size = sampleSize) {
                                drawRect(paper)
                                with(pageBackdrop) {
                                    drawBackdrop(this@record, anchor, downscaleFactor = downscale)
                                }
                                menu?.let {
                                    with(it) {
                                        drawBackdrop(this@record, anchor, downscaleFactor = downscale)
                                    }
                                }
                            }
                            recorded = true
                        }
                        scale(downscale, downscale, pivot = Offset.Zero) {
                            drawLayer(sample)
                        }
                    }
                }
            },
    )
}
