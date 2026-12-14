package com.radium.inkwell.reader.measure

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.em
import com.radium.inkwell.core.model.RubyAnnotation
import kotlin.math.ceil

internal interface RubyParagraph : MeasuredParagraph {
    val rubyLayout: RubyLayout?
}

/** 仅在分页时量字。翻页和滚动共用正文切片的坐标，按行找出本页需要画的读音。 */
internal class RubyLayout(
    val result: TextLayoutResult,
    private val paint: Paint,
    private val labels: List<Label>,
) {
    class Label(
        val line: Int, val text: String, val x: Float, val baseline: Float, val size: Float, val scaleX: Float,
    )

    fun draw(canvas: Canvas, firstLine: Int, lastLine: Int, color: Int) {
        paint.color = color
        val start = if (firstLine == 0) 0 else labels.binarySearch { if (it.line < firstLine) -1 else 1 }.inv()
        var previous: Label? = null
        for (index in start until labels.size) {
            val label = labels[index]
            if (label.line > lastLine) break
            if (previous == null || previous.size != label.size) paint.textSize = label.size
            if (previous == null || previous.scaleX != label.scaleX) paint.textScaleX = label.scaleX
            previous = label
            canvas.drawText(label.text, label.x, label.baseline, paint)
        }
    }
}

private class Run(
    val start: Int, val end: Int, val text: String, val size: Float, val inkWidth: Float, val inkCenter: Float,
)

/**
 * 原文仍由 Compose 排版，不能用占位符换掉基字，否则一个多字注音里只能选整组。
 * 拼音比基字宽时给该组多留一点字距，行高先用书内已有的空间，紧凑行距才补高。
 */
internal fun measureRuby(
    measurer: TextMeasurer,
    text: String,
    composeStyle: TextStyle,
    style: ResolvedTextStyle,
    width: Int,
    density: Density,
    fonts: FontFamily.Resolver,
    placeholders: List<AnnotatedString.Range<Placeholder>>,
    images: List<InlineImageSpan>,
    ruby: List<RubyAnnotation>,
): RubyLayout {
    val em = style.fontSizePx
    val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = fonts.resolve(composeStyle.fontFamily, composeStyle.fontWeight ?: FontWeight.Normal).value as? Typeface
        textSize = em
    }
    val paint = Paint(basePaint)
    val bounds = Rect()
    basePaint.getTextBounds(text, 0, text.length, bounds)
    val baseTop = minOf(bounds.top.toFloat(), -.85f * em)
    val baseHeight = maxOf(basePaint.descent() - minOf(basePaint.ascent(), baseTop), 1.2f * em)
    val gap = maxOf(1f, em * .055f)
    val builder = AnnotatedString.Builder(text)
    val runs = ArrayList<Run>(ruby.size)
    var imageIndex = 0
    var lastEnd = 0
    var rubyTop = 0
    var rubyBottom = 0
    for (note in ruby) {
        if (note.start < lastEnd || note.endExclusive <= note.start || note.endExclusive > text.length - images.size ||
            note.text.isBlank() || !note.fontScale.isFinite()
        ) continue
        lastEnd = note.endExclusive
        // 行内图占排版位置，但不占原文字符。与组首同位的图片在基字左侧，组尾同理。
        while (imageIndex < images.size && images[imageIndex].offset <= note.start) imageIndex++
        val start = note.start + imageIndex
        while (imageIndex < images.size && images[imageIndex].offset < note.endExclusive) imageIndex++
        val end = note.endExclusive + imageIndex
        val size = em * note.fontScale.coerceIn(.25f, .8f)
        paint.textSize = size
        paint.getTextBounds(note.text, 0, note.text.length, bounds)
        // 字母有上下伸部，共用一条拼音基线，避免「fēng」的 g 使这一组整体上移。
        rubyTop = minOf(rubyTop, bounds.top)
        rubyBottom = maxOf(rubyBottom, bounds.bottom)
        val noteWidth = bounds.width().toFloat()
        val baseWidth = basePaint.measureText(text, start, end)
        val spacing = (noteWidth + gap - baseWidth) / (em * text.codePointCount(start, end))
        if (spacing > style.letterSpacingEm) {
            builder.addStyle(SpanStyle(letterSpacing = spacing.coerceAtMost(.8f).em), start, end)
        }
        runs += Run(start, end, note.text, size, noteWidth, bounds.exactCenterX())
    }
    val headroom = rubyBottom - rubyTop + gap + 2f
    val height = maxOf(style.lineHeightPx, ceil(baseHeight + headroom))
    val above = (.5f + .5f * headroom / (height - baseHeight)).coerceAtMost(1f)
    val rubyStyle = composeStyle.copy(
        lineHeight = with(density) { height.toSp() },
        lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment(above), LineHeightStyle.Trim.None),
    )
    fun measure() = measurer.measure(
        builder.toAnnotatedString(), rubyStyle, constraints = Constraints(maxWidth = width), placeholders = placeholders,
    )
    var result = measure()
    // 多字共用注音时尽量整组换行。用段落边界提示换行，正文和行内图的偏移都不变。
    if (result.lineCount > 1) {
        var first = text.length
        for (i in runs.indices.reversed()) {
            val run = runs[i]
            if (run.end <= run.start + 1) continue
            val line = result.getLineForOffset(run.start)
            if (run.start > result.getLineStart(line) && run.end > result.getLineEnd(line)) {
                builder.addStyle(ParagraphStyle(textIndent = TextIndent.None), run.start, first)
                first = run.start
            }
        }
        if (first < text.length) result = measure()
    }
    val labels = ArrayList<RubyLayout.Label>(runs.size)
    for (run in runs) {
        val first = result.getLineForOffset(run.start)
        val last = if (run.end == run.start + 1) first else result.getLineForOffset(run.end - 1)
        // 极窄屏下长词本身超过整行，按基字所在行分配读音，避免跨页重复。
        val parts = if (first == last) null else splitRuby(text, run, result, first, last)
        for (line in first..last) {
            val reading = parts?.get(line - first) ?: run.text
            if (reading.isBlank()) continue
            val start = maxOf(run.start, result.getLineStart(line))
            val end = minOf(run.end, result.getLineEnd(line))
            if (end <= start) continue
            val a = result.getBoundingBox(start)
            val b = if (end == start + 1) a else result.getBoundingBox(end - 1)
            val left = minOf(a.left, b.left).coerceAtLeast(0f)
            val right = maxOf(a.right, b.right).coerceAtMost(width.toFloat())
            if (right <= left) continue
            var inkWidth = run.inkWidth
            var inkCenter = run.inkCenter
            if (parts != null) {
                paint.textSize = run.size
                paint.getTextBounds(reading, 0, reading.length, bounds)
                inkWidth = bounds.width().toFloat()
                inkCenter = bounds.exactCenterX()
            }
            val room = (right - left - gap).coerceAtLeast(1f)
            val scale = minOf(1f, room / maxOf(1f, inkWidth))
            val x = (left + right) / 2f - inkCenter * scale
            val baseline = maxOf(
                result.getLineTop(line) - rubyTop + 1f,
                result.getLineBaseline(line) + baseTop - gap - rubyBottom,
            )
            labels += RubyLayout.Label(line, reading, x, baseline, run.size, scale)
        }
    }
    return RubyLayout(result, paint, labels)
}

private fun splitRuby(text: String, run: Run, layout: TextLayoutResult, first: Int, last: Int): List<String> {
    val count = text.codePointCount(run.start, run.end)
    val syllables = run.text.split(' ')
    // 有分词的拼音保留完整音节，其余读音按字符簇分，避免从代理对或组合音标中间切开。
    val parts = if (syllables.size > 1) syllables else {
        val iter = java.text.BreakIterator.getCharacterInstance(java.util.Locale.ROOT)
        iter.setText(run.text)
        buildList {
            var start = iter.first()
            var end = iter.next()
            while (end != java.text.BreakIterator.DONE) {
                add(run.text.substring(start, end))
                start = end
                end = iter.next()
            }
        }
    }
    var taken = 0
    var cells = 0
    return List(last - first + 1) { index ->
        val line = index + first
        cells += text.codePointCount(maxOf(run.start, layout.getLineStart(line)), minOf(run.end, layout.getLineEnd(line)))
        val end = ((cells.toLong() * parts.size + count - 1) / count).toInt()
        val piece = parts.subList(taken, end).joinToString(if (syllables.size > 1) " " else "")
        taken = end
        piece
    }
}
