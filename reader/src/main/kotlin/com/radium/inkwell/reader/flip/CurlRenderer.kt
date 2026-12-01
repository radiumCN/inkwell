package com.radium.inkwell.reader.flip

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 纸背透出的墨的浓度。 */
internal const val CURL_BACK_INK_ALPHA = 13

/**
 * 仿真卷页。几何 + **阴影/背面的绘制结构逐行对齐 legado 的 SimulationPageDelegate**。
 *
 * 下页投影、前页折痕和背面折缝沿用各自的渐变、路径、旋转角和宽度公式。
 * 纸背用绕 control1 的反射矩阵。GPL→MIT：只复刻逻辑与数值，不拷贝其文件。
 *
 * 输入为两页的绘制指令、触点、卷角和纸色。
 */
class CurlRenderer(private val width: Float, private val height: Float) {

    private val touch = PointF()
    private var cornerX = 0f
    private var cornerY = 0f
    private var isRtOrLb = false            // 右上 / 左下（我们只有右上或右下，右上时为 true）
    private var degrees = 0f                // 折缝旋转角（legado 的 mDegrees）
    private var touchToCornerDis = 0f
    private val maxLength = hypot(width.toDouble(), height.toDouble()).toFloat()

    private val bezierStart1 = PointF()
    private val bezierControl1 = PointF()
    private val bezierVertex1 = PointF()
    private val bezierEnd1 = PointF()
    private val bezierStart2 = PointF()
    private val bezierControl2 = PointF()
    private val bezierVertex2 = PointF()
    private val bezierEnd2 = PointF()

    private val pathFront = Path()  // 前页可见区（挖掉卷起区）
    private val pathUnder = Path()  // 露出下页的区
    private val pathBack = Path()   // 卷起页背面
    private val pathTmp = Path()    // 前页折痕投影用的临时四边形
    private val frontBoundary = RectF()
    private var hasFrontBoundary = false

    private val backMatrix = Matrix()
    private val backClipBounds = Rect()
    private val matrixArray = floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f)
    private var paperColor = 0xFFF5EFDC.toInt()

    // ---- 阴影：与 legado 相同的 GradientDrawable（颜色即它的数值）----
    // 下页投影：#111111 不透明 → 透明
    private val backShadowLR = grad(GradientDrawable.Orientation.LEFT_RIGHT, 0xFF111111.toInt(), 0x00111111)
    private val backShadowRL = grad(GradientDrawable.Orientation.RIGHT_LEFT, 0xFF111111.toInt(), 0x00111111)
    // 背面折缝：#333333 透明 → 69%
    private val folderShadowLR = grad(GradientDrawable.Orientation.LEFT_RIGHT, 0x00333333, 0xB0333333.toInt())
    private val folderShadowRL = grad(GradientDrawable.Orientation.RIGHT_LEFT, 0x00333333, 0xB0333333.toInt())
    // 前页折痕投影：#111111 50% → 透明（四个朝向）
    private val frontShadowVLR = grad(GradientDrawable.Orientation.LEFT_RIGHT, 0x81111111.toInt(), 0x00111111)
    private val frontShadowVRL = grad(GradientDrawable.Orientation.RIGHT_LEFT, 0x81111111.toInt(), 0x00111111)
    private val frontShadowHTB = grad(GradientDrawable.Orientation.TOP_BOTTOM, 0x81111111.toInt(), 0x00111111)
    private val frontShadowHBT = grad(GradientDrawable.Orientation.BOTTOM_TOP, 0x81111111.toInt(), 0x00111111)

    private fun grad(o: GradientDrawable.Orientation, vararg colors: Int) =
        GradientDrawable(o, colors).apply {
            gradientType = GradientDrawable.LINEAR_GRADIENT
            setBounds(0, 0, 1, 1)
        }

    /** 在调用方的 save/restore 内拉伸同一份渐变，手指移动时无需重建 shader。 */
    private fun GradientDrawable.drawStretched(canvas: Canvas, left: Int, top: Int, right: Int, bottom: Int) {
        if (left >= right || top >= bottom) return
        val x = left.toFloat()
        val y = top.toFloat()
        if (canvas.quickReject(x, y, right.toFloat(), bottom.toFloat())) return
        canvas.translate(x, y)
        canvas.scale((right - left).toFloat(), (bottom - top).toFloat())
        draw(canvas)
    }

    /**
     * @param cornerBottom 卷角固定在右下(true)/右上(false)，手势开始时锁定
     * @param drawFront 在当前裁剪下绘制卷起页的正面
     * @param drawUnder 在卷起页露出的区域绘制下页
     * @param drawBack 绘制已应用淡墨透明度的纸背。软件画布可用正面绘制指令合成淡墨
     */
    fun draw(
        canvas: Canvas,
        touchX: Float,
        touchY: Float,
        cornerBottom: Boolean,
        paperColor: Int,
        drawFront: () -> Unit,
        drawUnder: () -> Unit,
        drawBack: (() -> Unit)? = null,
    ) {
        if (touchX >= width) {
            // 后翻已到终点。直接画完整的上一页，避免几何钳制在右下角留下最后一片卷角。
            canvas.drawColor(paperColor)
            drawFront()
            return
        }
        this.paperColor = paperColor
        cornerX = width
        cornerY = if (cornerBottom) height else 0f
        // legado 的 mIsRtOrLb：右上角(cornerY==0 且 cornerX==width) 或 左下角。我们只有右上/右下 → 右上时 true
        isRtOrLb = cornerY == 0f
        touch.x = touchX.coerceIn(forwardCurlEndX(width), width - 1.5f)
        touch.y = touchY.coerceIn(1f, height - 1f)
        calcPoints()
        buildPaths()
        hasFrontBoundary = locateFrontBoundary()
        touchToCornerDis = hypot((touch.x - cornerX).toDouble(), (touch.y - cornerY).toDouble()).toFloat()
        degrees = Math.toDegrees(
            atan2((bezierControl1.x - cornerX).toDouble(), (bezierControl2.y - cornerY).toDouble())
        ).toFloat()
        val shadowBottom = curlShadowBottom(width, height, bezierStart1.x, bezierStart1.y, degrees, maxLength)

        // 先铺满纸色。折页路径盖不住的缝、以及 clip 漏出来的像素，
        // 否则会透出底层或未清的缓冲，整屏发褐发紫。
        canvas.drawColor(paperColor)
        // legado onDraw 顺序：前页区 → 下页区+投影 → 前页折痕投影 → 背面。
        // 拖动帧也画三片阴影：关掉会变成「纸片平移」，不像在卷。跟手靠触点只在
        // drawBehind 里读，不靠少画阴影。
        drawPageRegion(canvas, front = true, drawFront)
        drawNextPageAreaAndShadow(canvas, drawUnder, shadowBottom)
        drawCurrentPageShadow(canvas)
        drawCurrentBackArea(canvas, drawFront, drawBack, shadowBottom)
    }

    /**
     * 横向卷页时，贝塞尔弧线停在页边或视口外。中间区域的分界只有 touch → end2 这一根线。
     * 把线的左右极值向外取整，留下抗锯齿余量。只有这条窄带和页边弧线需要原来的路径裁剪。
     */
    private fun locateFrontBoundary(): Boolean {
        if (abs(touch.y - cornerY) > 3f) return false
        val bottomCurl = cornerY == height
        val top = if (bottomCurl) 0f else ceil(touch.y) + 1f
        val bottom = if (bottomCurl) floor(touch.y) - 1f else height
        val farArcOutside = if (bottomCurl) bezierEnd2.y <= -1f else bezierEnd2.y >= height + 1f
        if (top >= bottom || !farArcOutside) return false
        val slope = (bezierEnd2.x - touch.x) / (bezierEnd2.y - touch.y)
        val topX = touch.x + (top - touch.y) * slope
        val bottomX = touch.x + (bottom - touch.y) * slope
        val left = (floor(min(topX, bottomX)) - 1f).coerceIn(0f, width)
        val right = (ceil(max(topX, bottomX)) + 1f).coerceIn(0f, width)
        if (right - left > width / 4f) return false
        frontBoundary.set(left, top, right, bottom)
        return true
    }

    private fun drawPageRegion(canvas: Canvas, front: Boolean, draw: () -> Unit) {
        fun drawClippedPath() {
            if (front) canvas.clipOutPath(pathFront) else canvas.clipPath(pathFront)
            draw()
        }
        if (!hasFrontBoundary) {
            canvas.save()
            drawClippedPath()
            canvas.restore()
            return
        }
        val edge = frontBoundary
        canvas.drawInRect(if (front) 0f else edge.right, edge.top, if (front) edge.left else width, edge.bottom, draw)
        canvas.drawInRect(edge.left, edge.top, edge.right, edge.bottom) { drawClippedPath() }
        val bottomCurl = cornerY == height
        val top = if (bottomCurl) edge.bottom else 0f
        val bottom = if (bottomCurl) height else edge.top
        canvas.drawInRect(0f, top, width, bottom) { drawClippedPath() }
    }

    private inline fun Canvas.drawInRect(left: Float, top: Float, right: Float, bottom: Float, draw: () -> Unit) {
        if (left >= right || top >= bottom) return
        save()
        if (clipRect(left, top, right, bottom)) draw()
        restore()
    }

    /** 下页露出区 + 翻起页投在下页上的阴影（legado 的 backShadow，宽 = 触角距/4） */
    private fun drawNextPageAreaAndShadow(
        canvas: Canvas,
        drawUnder: () -> Unit,
        shadowBottom: Int,
    ) {
        // 底页铺满整个卷起区，背面随后覆盖。贝塞尔曲线与阴影的多边形在页缘
        // 可能不完全重合，底页也裁到阴影多边形时，慢拖会露出一块空白。
        if (hasFrontBoundary) drawPageRegion(canvas, front = false, drawUnder)
        canvas.save()
        canvas.clipPath(pathFront)
        if (!hasFrontBoundary) drawUnder()
        canvas.clipPath(pathUnder)

        canvas.rotate(degrees, bezierStart1.x, bezierStart1.y)
        val w = (touchToCornerDis / 4f)
        val (drawable, left, right) = if (isRtOrLb) {
            Triple(backShadowLR, bezierStart1.x.toInt(), (bezierStart1.x + w).toInt())
        } else {
            Triple(backShadowRL, (bezierStart1.x - w).toInt(), bezierStart1.x.toInt())
        }
        drawable.drawStretched(canvas, left, bezierStart1.y.toInt(), right, shadowBottom)
        canvas.restore()
    }

    /** 前页折痕投影：卷起的纸在前页留下的两片阴影（control1 侧竖向 + control2 侧横向） */
    private fun drawCurrentPageShadow(canvas: Canvas) {
        val angle = if (isRtOrLb) {
            Math.PI / 4 - atan2((bezierControl1.y - touch.y).toDouble(), (touch.x - bezierControl1.x).toDouble())
        } else {
            Math.PI / 4 - atan2((touch.y - bezierControl1.y).toDouble(), (touch.x - bezierControl1.x).toDouble())
        }
        val d1 = 25f * 1.414f * cos(angle).toFloat()
        val d2 = 25f * 1.414f * sin(angle).toFloat()
        val x = touch.x + d1
        val y = if (isRtOrLb) touch.y + d2 else touch.y - d2

        // 两侧折痕共用前页裁剪区，分别保留各自的窄条裁剪和渐变。
        canvas.save()
        canvas.clipOutPath(pathFront)

        // ── control1 侧
        pathTmp.rewind()
        pathTmp.moveTo(x, y)
        pathTmp.lineTo(touch.x, touch.y)
        pathTmp.lineTo(bezierControl1.x, bezierControl1.y)
        pathTmp.lineTo(bezierStart1.x, bezierStart1.y)
        pathTmp.close()
        canvas.save()
        canvas.clipPath(pathTmp)
        val (d1lx, d1rx, d1drawable) = if (isRtOrLb) {
            Triple(bezierControl1.x.toInt(), (bezierControl1.x + 25).toInt(), frontShadowVLR)
        } else {
            Triple((bezierControl1.x - 25).toInt(), (bezierControl1.x + 1).toInt(), frontShadowVRL)
        }
        var rot = Math.toDegrees(
            atan2((touch.x - bezierControl1.x).toDouble(), (bezierControl1.y - touch.y).toDouble())
        ).toFloat()
        canvas.rotate(rot, bezierControl1.x, bezierControl1.y)
        d1drawable.drawStretched(canvas, d1lx, (bezierControl1.y - maxLength).toInt(), d1rx, bezierControl1.y.toInt())
        canvas.restore()

        // ── control2 侧
        pathTmp.rewind()
        pathTmp.moveTo(x, y)
        pathTmp.lineTo(touch.x, touch.y)
        pathTmp.lineTo(bezierControl2.x, bezierControl2.y)
        pathTmp.lineTo(bezierStart2.x, bezierStart2.y)
        pathTmp.close()
        canvas.save()
        canvas.clipPath(pathTmp)
        val (d2lx, d2rx, d2drawable) = if (isRtOrLb) {
            Triple(bezierControl2.y.toInt(), (bezierControl2.y + 25).toInt(), frontShadowHTB)
        } else {
            Triple((bezierControl2.y - 25).toInt(), (bezierControl2.y + 1).toInt(), frontShadowHBT)
        }
        rot = Math.toDegrees(
            atan2((bezierControl2.y - touch.y).toDouble(), (bezierControl2.x - touch.x).toDouble())
        ).toFloat()
        canvas.rotate(rot, bezierControl2.x, bezierControl2.y)
        val temp = if (bezierControl2.y < 0) (bezierControl2.y - height).toDouble() else bezierControl2.y.toDouble()
        val hmg = hypot(bezierControl2.x.toDouble(), temp).toFloat()
        if (hmg > maxLength) {
            d2drawable.drawStretched(
                canvas,
                (bezierControl2.x - 25 - hmg).toInt(), d2lx,
                (bezierControl2.x + maxLength - hmg).toInt(), d2rx,
            )
        } else {
            d2drawable.drawStretched(canvas, (bezierControl2.x - maxLength).toInt(), d2lx, bezierControl2.x.toInt(), d2rx)
        }
        canvas.restore()
        canvas.restore()
    }

    /** 卷起页背面（铺纸色 + 淡墨镜像）+ 背面折缝阴影（legado 的 folderShadow，宽 = min 半距） */
    private fun drawCurrentBackArea(
        canvas: Canvas,
        drawFront: () -> Unit,
        drawBack: (() -> Unit)?,
        shadowBottom: Int,
    ) {
        // 纸背已卷出可见区域时，跳过本帧的裁剪和镜像合成。
        if (canvas.quickReject(pathBack)) return
        val i = (bezierStart1.x + bezierControl1.x) / 2f
        val f1 = abs(i - bezierControl1.x)
        val i1 = (bezierStart2.y + bezierControl2.y) / 2f
        val f2 = abs(i1 - bezierControl2.y)
        val f3 = min(f1, f2)

        canvas.save()
        canvas.clipPath(pathFront)
        canvas.clipPath(pathBack)

        // 背面镜像：绕 control1 按 (f8,f9) 反射 —— legado 的矩阵
        val dis = hypot((cornerX - bezierControl1.x).toDouble(), (bezierControl2.y - cornerY).toDouble()).toFloat()
        val f8 = (cornerX - bezierControl1.x) / dis
        val f9 = (bezierControl2.y - cornerY) / dis
        matrixArray[0] = 1 - 2 * f9 * f9
        matrixArray[1] = 2 * f8 * f9
        matrixArray[3] = matrixArray[1]
        matrixArray[4] = 1 - 2 * f8 * f8
        backMatrix.reset()
        backMatrix.setValues(matrixArray)
        backMatrix.preTranslate(-bezierControl1.x, -bezierControl1.y)
        backMatrix.postTranslate(bezierControl1.x, bezierControl1.y)
        canvas.drawColor(paperColor)
        if (drawBack != null) {
            canvas.save()
            canvas.concat(backMatrix)
            drawBack()
            canvas.restore()
        } else if (canvas.getClipBounds(backClipBounds)) {
            canvas.saveLayerAlpha(
                backClipBounds.left.toFloat(), backClipBounds.top.toFloat(),
                backClipBounds.right.toFloat(), backClipBounds.bottom.toFloat(), CURL_BACK_INK_ALPHA,
            )
            canvas.concat(backMatrix)
            drawFront()
            canvas.restore()
        }

        canvas.rotate(degrees, bezierStart1.x, bezierStart1.y)
        val (drawable, left, right) = if (isRtOrLb) {
            Triple(folderShadowLR, (bezierStart1.x - 1).toInt(), (bezierStart1.x + f3 + 1).toInt())
        } else {
            Triple(folderShadowRL, (bezierStart1.x - f3 - 1).toInt(), (bezierStart1.x + 1).toInt())
        }
        drawable.drawStretched(canvas, left, bezierStart1.y.toInt(), right, shadowBottom)
        canvas.restore()
    }

    // ---------- 几何（与 legado calcPoints 一致）----------

    private fun calcPoints() {
        calcControlPoints()
        if (touch.x > 0f && bezierStart1.x < 0f) {
            val oldDx = cornerX - touch.x
            val correctedX = curlCorrectedTouchX(width, touch.x, bezierStart1.x)
            touch.y = cornerY + (touch.y - cornerY) * (cornerX - correctedX) / oldDx
            touch.x = correctedX
            calcControlPoints()
        }
        bezierStart2.x = cornerX
        bezierStart2.y = bezierControl2.y - (cornerY - bezierControl2.y) / 2f

        // 这两个交点恰好在触点和各自控制点的中间。直接取中点，避免
        // 钉住触点 Y 后折线接近竖直时，斜率求交把卷曲边缘算歪。
        bezierEnd1.set((touch.x + bezierControl1.x) / 2f, (touch.y + bezierControl1.y) / 2f)
        bezierEnd2.set((touch.x + bezierControl2.x) / 2f, (touch.y + bezierControl2.y) / 2f)

        bezierVertex1.x = (bezierStart1.x + 2 * bezierControl1.x + bezierEnd1.x) / 4f
        bezierVertex1.y = (2 * bezierControl1.y + bezierStart1.y + bezierEnd1.y) / 4f
        bezierVertex2.x = (bezierStart2.x + 2 * bezierControl2.x + bezierEnd2.x) / 4f
        bezierVertex2.y = (2 * bezierControl2.y + bezierStart2.y + bezierEnd2.y) / 4f
    }

    private fun calcControlPoints() {
        val midX = (touch.x + cornerX) / 2f
        val midY = (touch.y + cornerY) / 2f
        val dx = cornerX - midX
        val dy = cornerY - midY
        bezierControl1.set(midX - dy * dy / dx, cornerY)
        bezierControl2.set(cornerX, midY - dx * dx / (if (abs(dy) < 0.1f) 0.1f else dy))
        bezierStart1.set(bezierControl1.x - (cornerX - bezierControl1.x) / 2f, cornerY)
    }

    private fun buildPaths() {
        // 前页可见区外缘（legado path0）
        pathFront.rewind()
        pathFront.moveTo(bezierStart1.x, bezierStart1.y)
        pathFront.quadTo(bezierControl1.x, bezierControl1.y, bezierEnd1.x, bezierEnd1.y)
        pathFront.lineTo(touch.x, touch.y)
        pathFront.lineTo(bezierEnd2.x, bezierEnd2.y)
        pathFront.quadTo(bezierControl2.x, bezierControl2.y, bezierStart2.x, bezierStart2.y)
        pathFront.lineTo(cornerX, cornerY)
        pathFront.close()

        // 下页露出区（legado path1 in nextPageArea）
        pathUnder.rewind()
        pathUnder.moveTo(bezierStart1.x, bezierStart1.y)
        pathUnder.lineTo(bezierVertex1.x, bezierVertex1.y)
        pathUnder.lineTo(bezierVertex2.x, bezierVertex2.y)
        pathUnder.lineTo(bezierStart2.x, bezierStart2.y)
        pathUnder.lineTo(cornerX, cornerY)
        pathUnder.close()

        // 背面区（legado path1 in currentBackArea）
        pathBack.rewind()
        pathBack.moveTo(bezierVertex2.x, bezierVertex2.y)
        pathBack.lineTo(bezierVertex1.x, bezierVertex1.y)
        pathBack.lineTo(bezierEnd1.x, bezierEnd1.y)
        pathBack.lineTo(touch.x, touch.y)
        pathBack.lineTo(bezierEnd2.x, bezierEnd2.y)
        pathBack.close()
    }
}

internal fun forwardCurlEndX(width: Float): Float = -width * 1.5f

/** 接近左边缘时逐步解除斜卷保护，使触点跨过 x=0 时的折线连续。 */
internal fun curlCorrectedTouchX(width: Float, touchX: Float, foldStartX: Float): Float {
    val correction = (touchX / (width / 4f)).coerceIn(0f, 1f)
    val correctedX = width - width * (width - touchX) / (width - foldStartX)
    return touchX + (correctedX - touchX) * correction
}

internal fun curlShadowBottom(
    width: Float,
    height: Float,
    pivotX: Float,
    pivotY: Float,
    degrees: Float,
    pageDiagonal: Float,
): Int {
    val radians = Math.toRadians(degrees.toDouble())
    val xProjection = -sin(radians)
    val yProjection = cos(radians)
    // 斜卷收尾时支点可能移出视口。逆旋转后，沿阴影长轴的最大投影取自视口四角之一。
    val farX = if (xProjection >= 0) width else 0f
    val farY = if (yProjection >= 0) height else 0f
    val farthestY = pivotY + (farX - pivotX) * xProjection + (farY - pivotY) * yProjection
    return maxOf((pivotY + pageDiagonal).toInt(), ceil(farthestY).toInt())
}
