package com.radium.inkwell.reader.measure

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.em
import androidx.compose.ui.text.font.Font
import com.radium.inkwell.core.model.RubyAnnotation
import com.radium.inkwell.core.model.inlineImageSpaceOffsets
import com.radium.inkwell.reader.api.ReaderSettings
import java.io.File

/** fontId → FontFamily 的解析 */
interface FontRegistry {
    fun resolve(fontId: String): FontFamily
}

/** 系统预设字体：默认/衬线/无衬线/等宽 */
object SystemFontRegistry : FontRegistry {
    override fun resolve(fontId: String): FontFamily = when (fontId) {
        "serif" -> FontFamily.Serif
        "sans" -> FontFamily.SansSerif
        "mono" -> FontFamily.Monospace
        else -> FontFamily.Default
    }
}

/**
 * 预设字体 + 用户导入的字体文件（`file:<文件名>`，文件在 [fontsDir] 里）。
 *
 * **文件不在就回落默认字体**，而不是抛：字体 id 跟着 WebDAV 同步，A 机导入的字体在 B 机上根本没有；
 * 用户在别处删了字体文件、设置还没跟上，也是同一种情况。读书的人只会看到换回了默认字体，不会看到崩溃。
 *
 * FontFamily 按 (id, 修改时间) 缓存：同一个字体每次分页都 new 一个 FontFamily，Compose 的字体缓存
 * 就认不出是同一个，每章都要重新从磁盘解析一遍。带上修改时间是为了删掉再导入一个同名的不同字体时，
 * 不拿到旧字体的缓存。
 */
class FileFontRegistry internal constructor(
    private val fontsDir: File,
    private val loadFontFamily: (File) -> FontFamily,
) : FontRegistry {
    constructor(fontsDir: File) : this(fontsDir, { FontFamily(Font(it)) })

    private val cache = HashMap<String, Pair<Long, FontFamily>>()

    fun evictAfterDelete(fontId: String, deleteFile: () -> Unit) {
        synchronized(cache) {
            // 与加载共用锁，避免系统正打开字体文件时删掉它。
            deleteFile()
            cache.remove(fontId)
        }
    }

    override fun resolve(fontId: String): FontFamily {
        if (!ReaderSettings.isFileFont(fontId)) return SystemFontRegistry.resolve(fontId)
        // 文件检查与写入缓存一起加锁，避免与删除交错时把旧字体重新放回缓存。
        return synchronized(cache) {
            val file = File(fontsDir, fontId.removePrefix(ReaderSettings.FONT_FILE_PREFIX))
            // 文件名来自同步过来的设置，别让 "../" 之类的东西把读取引到字体目录外面去
            if (file.parentFile?.canonicalPath != fontsDir.canonicalPath || !file.isFile) {
                cache.remove(fontId)
                return@synchronized FontFamily.Default
            }
            val stamp = file.lastModified()
            cache[fontId]?.let { (at, family) -> if (at == stamp) return@synchronized family }
            loadFontFamily(file).also { cache[fontId] = stamp to it }
        }
    }
}

/**
 * 用 Compose TextMeasurer 实现的测量层。手动构造（非 rememberTextMeasurer），
 * 可在 Dispatchers.Default 上调用；同一实例不做跨线程并发复用。
 */
class ComposeTextMeasureFacade(
    private val fontFamilyResolver: FontFamily.Resolver,
    private val density: Density,
    private val fontRegistry: FontRegistry = SystemFontRegistry,
) : TextMeasureFacade {

    private fun newMeasurer() = TextMeasurer(fontFamilyResolver, density, LayoutDirection.Ltr, cacheSize = 0)
    private val measurer = newMeasurer()
    private val paragraphs = ParagraphCache<TextLayoutResult>()
    /** EPUB 可以逐段指定字号和行距，避免为整本书无限保留样式。 */
    private val styleCache = HashMap<ResolvedTextStyle, TextStyle>(4)

    override fun measureParagraph(text: String, style: ResolvedTextStyle, widthPx: Int): MeasuredParagraph {
        val width = widthPx.coerceAtLeast(1)
        val composeStyle = textStyleOf(style)
        fun layout(engine: TextMeasurer): TextLayoutResult {
            val annotated = AnnotatedString(text)
            return if (style.justify && supportsMeasuredJustification(text)) {
                measureJustifiedParagraph(engine, annotated, composeStyle, width, style.letterSpacingEm, density)
            } else {
                engine.measure(annotated, composeStyle, constraints = Constraints(maxWidth = width))
            }
        }
        // 绘制与预热可能和后台排版并发。冷页用独立测量器和原来解析好的样式，避免访问共享锁和字体文件。
        return paragraphs.measure(
            ParagraphKey(text, style, width), { layout(measurer) }, { layout(newMeasurer()) },
        ) { initial, restore ->
            ComposeMeasuredParagraph(initial, style.isBodyText, restore = restore)
        }
    }

    override fun measureParagraph(
        text: String,
        style: ResolvedTextStyle,
        widthPx: Int,
        inlineImages: List<InlineImageSpan>,
    ): MeasuredParagraph = measureParagraph(text, style, widthPx, inlineImages, emptyList())

    override fun measureParagraph(
        text: String,
        style: ResolvedTextStyle,
        widthPx: Int,
        inlineImages: List<InlineImageSpan>,
        ruby: List<RubyAnnotation>,
    ): MeasuredParagraph {
        if (inlineImages.isEmpty() && ruby.isEmpty()) return measureParagraph(text, style, widthPx)
        val positions = if (inlineImages.isEmpty()) NO_IMAGES else IntArray(inlineImages.size)
        val annotated = if (inlineImages.isEmpty()) text else buildString {
            var start = 0
            for ((index, image) in inlineImages.withIndex()) {
                append(text, start, image.offset)
                positions[index] = length
                append('\uFFFC')
                start = image.offset
            }
            append(text, start, text.length)
        }
        val placeholders = if (inlineImages.isEmpty()) emptyList() else inlineImages.mapIndexed { index, image ->
            val placeholder = with(density) {
                Placeholder(
                    width = (image.width + image.spaceBefore + image.spaceAfter).toSp(),
                    height = image.height.toSp(),
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                )
            }
            AnnotatedString.Range(placeholder, positions[index], positions[index] + 1)
        }
        val width = widthPx.coerceAtLeast(1)
        val composeStyle = textStyleOf(style)
        if (ruby.isNotEmpty()) {
            val measured = measureRuby(
                measurer, annotated, composeStyle, style, width, density, fontFamilyResolver,
                placeholders, inlineImages, ruby,
            )
            return ComposeMeasuredParagraph(
                measured.result, style.isBodyText, text, positions, inlineImages, measured,
            )
        }
        val input = AnnotatedString(annotated)
        val result = if (style.justify && supportsMeasuredJustification(text)) {
            measureJustifiedParagraph(measurer, input, composeStyle, width, style.letterSpacingEm, density, placeholders)
        } else {
            measurer.measure(input, composeStyle, constraints = Constraints(maxWidth = width), placeholders = placeholders)
        }
        return ComposeMeasuredParagraph(result, style.isBodyText, text, positions, inlineImages)
    }

    private fun textStyleOf(style: ResolvedTextStyle): TextStyle = styleCache.getOrPut(style) {
        if (styleCache.size >= 64) styleCache.clear()
        val fontSizeSp = with(density) { style.fontSizePx.toSp() }
        val lineHeightSp = with(density) { style.lineHeightPx.toSp() }
        TextStyle(
            fontSize = fontSizeSp,
            lineHeight = lineHeightSp,
            fontFamily = fontRegistry.resolve(style.fontId),
            fontWeight = when {
                style.isBold -> FontWeight.Bold
                style.fontWeight == ReaderSettings.FONT_WEIGHT_LIGHT && ReaderSettings.isFileFont(style.fontId) ->
                    FontWeight.Normal
                else -> FontWeight(style.fontWeight)
            },
            textIndent = TextIndent(firstLine = style.indentWidthEm.em),
            textAlign = if (style.justify) TextAlign.Justify else TextAlign.Start,
            letterSpacing = style.letterSpacingEm.em,
            lineBreak = LineBreak.Paragraph,
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.None,
            ),
            platformStyle = PlatformTextStyle(includeFontPadding = false),
        )
    }

    private class ComposeMeasuredParagraph(
        initial: TextLayoutResult,
        isBodyText: Boolean,
        override val text: String = initial.layoutInput.text.text,
        private val imagePositions: IntArray = NO_IMAGES,
        spans: List<InlineImageSpan> = emptyList(),
        override val rubyLayout: RubyLayout? = null,
        private val restore: (() -> TextLayoutResult)? = null,
    ) : RubyParagraph {
        private val fixed = if (restore == null) initial else null
        private val result: TextLayoutResult get() = fixed ?: checkNotNull(restore).invoke()
        // 同一段可横跨数页。关闭时不扫描正文，打开后只在第一次绘制时配对。
        private var dialogue: List<IntRange>? = if (isBodyText) null else emptyList()
        override val dialogueRanges: List<IntRange>
            get() = dialogue ?: dialogueRanges(text).also { dialogue = it }

        // 行高/偏移抽成连续数组：分页装箱只扫这些，不再每次虚调用进 TextLayoutResult 对象图
        private val lineTops: FloatArray
        private val lineBottoms: FloatArray
        private val lineStarts: IntArray
        private val lineEnds: IntArray

        init {
            val n = initial.lineCount
            lineTops = FloatArray(n)
            lineBottoms = FloatArray(n)
            lineStarts = IntArray(n)
            lineEnds = IntArray(n)
            for (i in 0 until n) {
                lineTops[i] = initial.getLineTop(i)
                lineBottoms[i] = initial.getLineBottom(i)
                lineStarts[i] = textOffset(initial.getLineStart(i))
                lineEnds[i] = textOffset(initial.getLineEnd(i))
            }
        }

        override val lineCount: Int get() = lineTops.size
        override fun lineTop(line: Int): Float = lineTops[line]
        override fun lineBottom(line: Int): Float = lineBottoms[line]
        override fun lineStartOffset(line: Int): Int = lineStarts[line]
        override fun lineEndOffset(line: Int): Int = lineEnds[line]
        override val inlineImageSpaceOffsets = if (spans.isEmpty()) emptyList() else text.inlineImageSpaceOffsets(
            spans.asSequence().filter { it.spaceBefore > 0f || it.spaceAfter > 0f }.map(InlineImageSpan::offset),
        )
        override val inlineImages = spans.mapIndexedNotNull { index, span ->
            if (span.resourceId == null) return@mapIndexedNotNull null
            val position = imagePositions[index]
            val placeholder = initial.layoutInput.placeholders.binarySearchBy(position) { it.start }
            val rect = initial.placeholderRects.getOrNull(placeholder) ?: return@mapIndexedNotNull null
            InlineImagePlacement(span, initial.getLineForOffset(position), rect.left + span.spaceBefore, rect.top)
        }

        private fun textOffset(offset: Int): Int {
            val index = imagePositions.binarySearch(offset)
            return offset - if (index >= 0) index else -index - 1
        }

        override fun layoutOffset(textOffset: Int, afterImages: Boolean): Int {
            // 排版坐标包含之前的占位符。减去下标后才是原文坐标，同位的多张图一起跳过。
            var low = 0
            var high = imagePositions.size
            while (low < high) {
                val mid = (low + high) ushr 1
                val at = imagePositions[mid] - mid
                if (at < textOffset || (afterImages && at == textOffset)) low = mid + 1 else high = mid
            }
            return textOffset + low
        }

        override fun offsetForPosition(x: Float, y: Float): Int =
            textOffset(result.getOffsetForPosition(Offset(x, y)))

        override fun wordBoundary(offset: Int): IntRange {
            val len = text.length
            if (len == 0) return IntRange.EMPTY
            val safe = offset.coerceIn(0, len - 1)
            val range = result.getWordBoundary(layoutOffset(safe, afterImages = true))
            val start = textOffset(range.start)
            val end = textOffset(range.end)
            // 中文常常整段没有词边界，退化成"整个偏移点"——此时至少给一个字，
            // 否则长按下去什么都没选中，用户以为功能坏了
            return if (end > start) {
                start until end
            } else {
                safe until (safe + 1).coerceAtMost(len)
            }
        }

        override val renderHandle: Any get() = result

    }

    private companion object {
        val NO_IMAGES = IntArray(0)
    }
}
