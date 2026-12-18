package com.radium.inkwell.reader.render

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.TextUnit
import com.radium.inkwell.reader.api.DialogueHighlightStyle
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.paginate.PageItem
import kotlin.math.roundToInt

/** 仅影响绘制，不进入排版指纹，也不占用选字、搜索或朗读的临时选区。 */
data class DialogueHighlight(val style: DialogueHighlightStyle, val color: Color)

/** 配色预览里的一行短对白，与正文共用波长、振幅和笔画。 */
fun Modifier.dialogueWavePreview(fontSize: TextUnit, color: Color) = drawWithCache {
    val paths = DialoguePaths(fontSize.toPx())
    paths.add(Rect(0f, 0f, size.width, size.height))
    onDrawBehind { drawPath(paths.wave(), color, style = paths.stroke) }
}

/** 以段落左上角为原点，每段连续的字框只生成一个矩形和一条波浪线。 */
internal class DialoguePaths(private val em: Float) {
    val ink = Path()
    val stroke = Stroke(width = (em * .055f).coerceAtLeast(1f), cap = StrokeCap.Round)
    private var waves: Path? = null
    private val runs = mutableListOf<Rect>()

    fun add(run: Rect) {
        ink.addRect(run)
        runs += run
    }

    fun wave(): Path = waves ?: Path().also { path ->
        for (run in runs) {
            val amplitude = ((run.height - em) * .13f).coerceIn(em * .025f, em * .055f)
            val y = minOf(run.center.y + em * .70f, run.bottom - amplitude - stroke.width / 2)
            // 整数个周期让两端都落在中线上；紧凑行距下也不能画到下一行。
            val cycles = (run.width / (em * .62f)).roundToInt().coerceAtLeast(1)
            val half = run.width / (cycles * 2)
            path.moveTo(run.left, y)
            for (i in 0 until cycles * 2) {
                val x = run.left + half * i
                val crest = y + (if (i % 2 == 0) -amplitude else amplitude) * 4f / 3f
                path.cubicTo(x + half * .32f, crest, x + half * .68f, crest, x + half, y)
            }
        }
        waves = path
    }
}

internal fun TextLayoutResult.dialoguePaths(
    paragraph: MeasuredParagraph,
    slice: PageItem.TextSlice,
    fontSizePx: Float,
): DialoguePaths? {
    val ranges = paragraph.dialogueRanges
    val first = paragraph.lineStartOffset(slice.startLine)
    val limit = paragraph.lineEndOffset(slice.endLine)
    // 找到首个结束位置未落在前一页的区间。后续页也不用从长段开头逐条排除。
    val startIndex = ranges.binarySearch { if (it.last < first) -1 else 1 }.inv()
    val visibleStart = getLineStart(slice.startLine)
    val visibleEnd = getLineEnd(slice.endLine)
    var paths: DialoguePaths? = null
    val rendered = layoutInput.text.text
    for (index in startIndex until ranges.size) {
        val range = ranges[index]
        if (range.first >= limit) break
        val start = maxOf(visibleStart, paragraph.layoutOffset(maxOf(range.first, first), afterImages = true))
        val end = minOf(visibleEnd, paragraph.layoutOffset(minOf(range.last + 1, limit), afterImages = false))
        if (end <= start) continue
        val result = paths ?: DialoguePaths(fontSizePx).also { paths = it }
        var run: Rect? = null
        forEachGlyphBox(start, end) { offset, box ->
            // 行内图占据排版偏移，不占正文偏移。图片与不连续的双向文字都应断开波浪线。
            val last = run
            val image = rendered[offset] == '\uFFFC'
            if (!image && last != null && last.top == box.top &&
                box.left <= last.right + .5f && last.left <= box.right + .5f
            ) {
                run = Rect(minOf(last.left, box.left), box.top, maxOf(last.right, box.right), box.bottom)
            } else {
                if (last != null) result.add(last)
                run = if (image) null else box
            }
        }
        run?.let(result::add)
    }
    return paths
}
