package com.radium.inkwell.reader.flip

import android.graphics.Canvas
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 双栏对开「真·书脊双面仿真」纯几何解算结果，脱离 Android Canvas 可直接单测。
 *
 * 模型：整页装订在书脊 [spineX] 上。
 * - 前翻（[fromRight] = true）：右叶（curRight）从 [width] 绕 [spineX] 翻向左半屏，
 *   过中轴后背面绘清晰正向的 nextLeft 落到 [0, spineX]，右底露出 nextRight，左底 curLeft 静止。
 * - 后翻（[fromRight] = false）：严格镜像对称，左叶（curLeft）从 0 绕 [spineX] 翻向右半屏，
 *   背面绘清晰正向的 prevRight 落到 [spineX, width]，左底露出 prevLeft，右底 curRight 静止。
 */
internal data class DualCurlGeometry(
    /** 翻页进度 0f（未翻）.. 1f（翻完） */
    val progress: Float,
    /** 是否已经跨过书脊中轴（阶段 2：翻叶背面正在向对侧展开） */
    val pastSpine: Boolean,
    /** 翻叶外缘当前所在的中心 X（px） */
    val edgeX: Float,
    /** 翻叶在当前侧的可见水平宽度比例（0f..1f），用于缩放绘制该叶正文 */
    val leafScaleX: Float,
    /** 上/下角揪起时的水平偏斜量（px）：正值表示底角超前，负值表示顶角超前 */
    val cornerSkewPx: Float,
    /** 翻叶外缘贝塞尔弓起量（px） */
    val edgeBowPx: Float,
    /** 翻叶投在底页上的阴影宽（px） */
    val castShadowWidthPx: Float,
    /** 书脊处的折缝阴影宽（px） */
    val spineShadowWidthPx: Float,
    /** 阴影强度系数（0f..1f），起止点归零，过中轴时最明显 */
    val shadowAlpha: Float,
)

internal fun computeDualCurlGeometry(
    width: Float,
    spineX: Float,
    touchX: Float,
    fromRight: Boolean,
    cornerBottom: Boolean,
    pinTouchY: Boolean,
): DualCurlGeometry {
    val safeW = width.coerceAtLeast(1f)
    val safeSpine = spineX.coerceIn(1f, safeW - 1f)
    val clampedX = touchX.coerceIn(0f, safeW)
    val progress = if (fromRight) {
        ((safeW - clampedX) / safeW).coerceIn(0f, 1f)
    } else {
        (clampedX / safeW).coerceIn(0f, 1f)
    }
    val pastSpine = if (fromRight) clampedX < safeSpine else clampedX > safeSpine
    val rightW = (safeW - safeSpine).coerceAtLeast(1f)
    val leftW = safeSpine.coerceAtLeast(1f)

    // 阶段 1 压缩当前翻起叶，阶段 2 展开翻叶背面（正向新页）；中轴处平滑归零衔接。
    val leafScaleX = if (fromRight) {
        if (!pastSpine) ((clampedX - safeSpine) / rightW).coerceIn(0f, 1f)
        else ((safeSpine - clampedX) / leftW).coerceIn(0f, 1f)
    } else {
        if (!pastSpine) ((safeSpine - clampedX) / leftW).coerceIn(0f, 1f)
        else ((clampedX - safeSpine) / rightW).coerceIn(0f, 1f)
    }

    val arch = sin(progress * PI).toFloat().coerceIn(0f, 1f)
    val halfSpan = minOf(leftW, rightW)
    val spineCloseScale = (leafScaleX * 2.5f).coerceIn(0f, 1f)
    val maxSkew = if (pinTouchY) 0f else minOf(halfSpan * 0.14f, 56f)
    val signedSkew = maxSkew * arch * spineCloseScale * (if (cornerBottom) 1f else -1f)
    val bow = (if (pinTouchY) halfSpan * 0.025f else halfSpan * 0.045f) * arch * spineCloseScale
    val castShadow = (halfSpan * 0.24f * arch).coerceAtLeast(0f)
    val spineShadow = (halfSpan * 0.18f * arch).coerceAtLeast(0f)

    return DualCurlGeometry(
        progress = progress,
        pastSpine = pastSpine,
        edgeX = clampedX,
        leafScaleX = leafScaleX,
        cornerSkewPx = signedSkew,
        edgeBowPx = bow,
        castShadowWidthPx = castShadow,
        spineShadowWidthPx = spineShadow,
        shadowAlpha = arch,
    )
}

/**
 * 双栏对开真·书脊双面仿真渲染器。
 *
 * 与单页 [CurlRenderer] 分离：保留单页贝塞尔卷角零改动，双栏由本类独立绘制。
 * 所有阴影 GradientDrawable 与 Path 预分配复用，拖拽期间零堆分配。
 */
internal class DualCurlRenderer(
    private val width: Float,
    private val height: Float,
    private val spineX: Float,
) {
    private val leafPath = Path()
    private val underShadowLR = grad(GradientDrawable.Orientation.LEFT_RIGHT, 0x42111111, 0x00111111)
    private val underShadowRL = grad(GradientDrawable.Orientation.RIGHT_LEFT, 0x42111111, 0x00111111)
    private val spineShadowLR = grad(GradientDrawable.Orientation.LEFT_RIGHT, 0x3A19140E, 0x0019140E)
    private val spineShadowRL = grad(GradientDrawable.Orientation.RIGHT_LEFT, 0x3A19140E, 0x0019140E)
    private val leafLightLR = grad(GradientDrawable.Orientation.LEFT_RIGHT, 0x1E000000, 0x00FFFFFF, 0x26FFFFFF, 0x12000000)
    private val leafLightRL = grad(GradientDrawable.Orientation.RIGHT_LEFT, 0x1E000000, 0x00FFFFFF, 0x26FFFFFF, 0x12000000)

    private fun grad(o: GradientDrawable.Orientation, vararg colors: Int) =
        GradientDrawable(o, colors).apply {
            gradientType = GradientDrawable.LINEAR_GRADIENT
            setBounds(0, 0, 1, 1)
        }

    private fun GradientDrawable.drawAlpha(canvas: Canvas, left: Float, right: Float, alphaFraction: Float) {
        if (right <= left || alphaFraction <= 0.005f) return
        alpha = (alphaFraction.coerceIn(0f, 1f) * 255f).toInt()
        canvas.save()
        canvas.translate(left, 0f)
        canvas.scale(right - left, height)
        draw(canvas)
        canvas.restore()
    }

    /**
     * 绘制一帧双栏书脊仿真。
     *
     * 调用方传入的四个绘制回调均在**整屏坐标系**下绘制对应半屏内容（已含纸色底与正文）：
     * - [drawStaticSide]：不翻动的一侧底页（前翻 = curLeft；后翻 = curRight）
     * - [drawRevealedSide]：翻动侧底下露出的目标页（前翻 = nextRight；后翻 = prevLeft）
     * - [drawLeafFront]：翻起叶正面（前翻 = curRight；后翻 = curLeft）
     * - [drawLeafBack]：翻起叶背面——**清晰正向的目标对侧页**（前翻 = nextLeft；后翻 = prevRight）
     */
    fun draw(
        canvas: Canvas,
        touchX: Float,
        fromRight: Boolean,
        cornerBottom: Boolean,
        pinTouchY: Boolean,
        paperColor: Int,
        drawStaticSide: () -> Unit,
        drawRevealedSide: () -> Unit,
        drawLeafFront: () -> Unit,
        drawLeafBack: () -> Unit,
    ) {
        val g = computeDualCurlGeometry(width, spineX, touchX, fromRight, cornerBottom, pinTouchY)
        canvas.drawColor(paperColor)

        if (g.progress <= 0.001f) {
            drawHalf(canvas, leftHalf = fromRight, draw = drawStaticSide)
            drawHalf(canvas, leftHalf = !fromRight, draw = drawLeafFront)
            return
        }
        if (g.progress >= 0.999f) {
            drawHalf(canvas, leftHalf = fromRight, draw = drawLeafBack)
            drawHalf(canvas, leftHalf = !fromRight, draw = drawRevealedSide)
            return
        }

        // 1. 底层两半屏：静止侧 + 被掀开侧露出的目标页。
        drawHalf(canvas, leftHalf = fromRight, draw = drawStaticSide)
        drawHalf(canvas, leftHalf = !fromRight, draw = drawRevealedSide)

        // 2. 翻叶绘制（严格绕 spineX 装订线翻折）。
        val drawOnRight = if (fromRight) !g.pastSpine else g.pastSpine
        val leafDraw = if (!g.pastSpine) drawLeafFront else drawLeafBack
        val leafFullWidth = if (drawOnRight) (width - spineX) else spineX

        // 2a. 底层书脊阴影（翻叶掀开后在露出侧书脊边留柔和暗带）。
        if (fromRight) {
            spineShadowLR.drawAlpha(canvas, spineX, spineX + g.spineShadowWidthPx, g.shadowAlpha * 0.85f)
        } else {
            spineShadowRL.drawAlpha(canvas, spineX - g.spineShadowWidthPx, spineX, g.shadowAlpha * 0.85f)
        }

        // 2b. 翻叶外缘投在底页上的阴影。
        if (g.leafScaleX > 0.005f) {
            if (drawOnRight) {
                underShadowLR.drawAlpha(canvas, g.edgeX, (g.edgeX + g.castShadowWidthPx).coerceAtMost(width), g.shadowAlpha)
            } else {
                underShadowRL.drawAlpha(canvas, (g.edgeX - g.castShadowWidthPx).coerceAtLeast(0f), g.edgeX, g.shadowAlpha)
            }

            // 2c. 裁剪出带微曲外缘的翻叶多边形，并绕 spineX 水平缩放绘制清晰正文。
            buildLeafPath(drawOnRight, g)
            canvas.save()
            canvas.clipPath(leafPath)
            canvas.drawColor(paperColor)

            canvas.save()
            // 无论正反面，其源内容都已按该半屏正常正向排好，绕 spineX 缩放 leafScaleX 即可无缝贴合书脊并展开。
            canvas.translate(spineX, 0f)
            canvas.scale(g.leafScaleX.coerceAtLeast(0.001f), 1f)
            canvas.translate(-spineX, 0f)
            leafDraw()
            canvas.restore()

            // 2d. 翻叶表面的圆柱光影与书脊折缝暗部，赋予纸张厚度和立体弯折感。
            val leafLeft = if (drawOnRight) spineX else g.edgeX
            val leafRight = if (drawOnRight) g.edgeX else spineX
            val shadeStrength = (0.35f + 0.65f * g.shadowAlpha) * (1f - abs(g.progress - 0.5f) * 1.4f).coerceIn(0.15f, 1f)
            if (drawOnRight) {
                leafLightLR.drawAlpha(canvas, leafLeft, leafRight, shadeStrength)
                spineShadowLR.drawAlpha(canvas, spineX, (spineX + leafFullWidth * 0.14f * g.leafScaleX), g.shadowAlpha * 0.9f)
            } else {
                leafLightRL.drawAlpha(canvas, leafLeft, leafRight, shadeStrength)
                spineShadowRL.drawAlpha(canvas, (spineX - leafFullWidth * 0.14f * g.leafScaleX), spineX, g.shadowAlpha * 0.9f)
            }
            canvas.restore()
        }
    }

    private fun drawHalf(canvas: Canvas, leftHalf: Boolean, draw: () -> Unit) {
        canvas.save()
        if (leftHalf) canvas.clipRect(0f, 0f, spineX, height)
        else canvas.clipRect(spineX, 0f, width, height)
        draw()
        canvas.restore()
    }

    private fun buildLeafPath(drawOnRight: Boolean, g: DualCurlGeometry) {
        leafPath.rewind()
        val dir = if (drawOnRight) 1f else -1f
        val topX = (g.edgeX - g.cornerSkewPx * dir * 0.5f).coerceIn(
            if (drawOnRight) spineX else 0f,
            if (drawOnRight) width else spineX,
        )
        val bottomX = (g.edgeX + g.cornerSkewPx * dir * 0.5f).coerceIn(
            if (drawOnRight) spineX else 0f,
            if (drawOnRight) width else spineX,
        )
        val midCtrlX = ((topX + bottomX) * 0.5f + g.edgeBowPx * dir).coerceIn(
            if (drawOnRight) spineX else 0f,
            if (drawOnRight) width else spineX,
        )
        leafPath.moveTo(spineX, 0f)
        leafPath.lineTo(topX, 0f)
        leafPath.quadTo(midCtrlX, height * 0.5f, bottomX, height)
        leafPath.lineTo(spineX, height)
        leafPath.close()
    }
}
