package com.radium.inkwell.ui.reader

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.measure.ComposeTextMeasureFacade
import com.radium.inkwell.reader.measure.ResolvedTextStyle
import com.radium.inkwell.reader.paginate.ChapterTextOffsets
import com.radium.inkwell.reader.paginate.ImageInfo
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.SelectionEnd
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.reader.render.drawPage
import com.radium.inkwell.reader.render.drawPageItems
import com.radium.inkwell.reader.render.selectionHandlePosition
import com.radium.inkwell.reader.render.selectWordAt
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderHanJustificationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val facade = ComposeTextMeasureFacade(createFontFamilyResolver(context), Density(1f))
    private val style = ResolvedTextStyle(32f, 48f, "system", 2f)

    @Test
    fun coldJumpUsesFreshMeasurersAndMatchesEveryFinalPage() = runBlocking {
        val chapter = ChapterContent(List(2000) { i ->
            val id = (0..3).map { (0x4e00 + ((i shr (4 * it)) and 15)).toChar() }.joinToString("")
            ContentElement.Paragraph(id + "春夏秋冬".repeat(14))
        })
        val spec = LayoutSpec(1080, 2400, 72f, 84f, 72f, 84f, 78f, 54f, 54f, 86.4f, 32.4f,
            firstLineIndentEm = 0f, density = 3f)
        val target = 108000
        val sequential = mutableListOf<Long>()
        val focused = mutableListOf<Long>()
        suspend fun run(focus: Boolean): Paginator.Result {
            val engine = Paginator(ComposeTextMeasureFacade(createFontFamilyResolver(context), Density(3f)))
            val start = System.nanoTime()
            return engine.paginateInteractive(
                0, "第一章", chapter, spec, target, { partial ->
                    val page = partial.chapter.pages[partial.chapter.pageIndexFor(target)]
                    assertTrue(target in page.startCharOffset until page.endCharOffset)
                    for (item in page.items) {
                        if (item is PageItem.TextSlice) partial.measured.getValue(item.elementIndex).renderHandle
                    }
                    (if (focus) focused else sequential) += (System.nanoTime() - start) / 1000
                }, { false }, "第一章", ChapterTextOffsets.Identity, emptySet(), null, false, {}, { null },
                previewDeepJump = focus,
            )
        }
        repeat(3) { round ->
            val a = run(round % 2 != 0)
            val b = run(round % 2 == 0)
            assertEquals(a.chapter, b.chapter)
        }
        assertEquals(3, sequential.size)
        assertEquals(3, focused.size)
        Log.i("InkwellJump", "target=$target sequential_us=$sequential focus_us=$focused")
        Unit
    }

    @Test
    fun reusingMetricsForVerticalReflowProducesTheSamePagesAsFreshMeasurement() {
        val chapter = ChapterContent(List(300) { i ->
            ContentElement.Paragraph(i.toString() + "远山映着清澈的湖水，岸边的芦苇随风摇动。".repeat(3))
        })
        val spec = LayoutSpec(562, 1200, 0f, 0f, 0f, 0f, 0f, 64f, 32f, 48f, 12f)
        val reflow = spec.copy(footerHeightPx = 0f)
        val retained = Paginator(facade)
        val initial = retained.paginate(0, "第一章", chapter, spec)
        val freshTimes = mutableListOf<Long>()
        val reusedTimes = mutableListOf<Long>()
        fun run(engine: Paginator, samples: MutableList<Long>): Paginator.Result {
            val start = System.nanoTime()
            val result = engine.paginate(0, "第一章", chapter, reflow, onPartial = { partial ->
                // 计入首屏的句柄准备。后续页面只有在读到时才恢复绘制对象。
                for (item in partial.chapter.pages.first().items) {
                    if (item is PageItem.TextSlice) partial.measured.getValue(item.elementIndex).renderHandle
                }
            })
            samples += (System.nanoTime() - start) / 1000
            return result
        }
        repeat(6) { round ->
            val fresh = Paginator(ComposeTextMeasureFacade(createFontFamilyResolver(context), Density(1f)))
            val a = if (round % 2 == 0) run(fresh, freshTimes) else run(retained, reusedTimes)
            val b = if (round % 2 == 0) run(retained, reusedTimes) else run(fresh, freshTimes)
            assertEquals(a.chapter, b.chapter)
            assertSame(initial.measured.getValue(1), (if (round % 2 == 0) b else a).measured.getValue(1))
        }
        fun median(values: List<Long>) = values.drop(1).sorted()[2]
        Log.i("InkwellReflow", "paragraphs=300 fresh_us=${median(freshTimes)} reused_us=${median(reusedTimes)}")
    }

    @Test
    fun adjacentImagesAtSameOffsetStayOutsideSelectedText() {
        val image = ContentElement.Image("a")
        val content = ChapterContent(listOf(ContentElement.Paragraph(
            "渡口", listOf(InlineImage(0, image), InlineImage(1, image), InlineImage(1, image)),
        )))
        val config = LayoutSpec(562, 1200, 0f, 0f, 0f, 0f, 0f, 64f, 32f, 48f, 12f, showImages = true)
        val result = Paginator(facade).paginate(0, "", content, config) { ImageInfo.Sized(12, 12) }
        val p = result.measured.getValue(1)
        assertEquals(3, p.inlineImages.size)
        assertEquals(0, p.layoutOffset(0, afterImages = false))
        assertEquals(1, p.layoutOffset(0, afterImages = true))
        assertEquals(2, p.layoutOffset(1, afterImages = false))
        assertEquals(4, p.layoutOffset(1, afterImages = true))
        assertEquals(5, p.layoutOffset(2, afterImages = false))
    }

    @Test
    fun coldParagraphRestoresIdenticalLineBreaksAndVerticalReflowKeepsSelection() {
        val text = "晨雾沿着旧码头慢慢散开，渡船还停在河心。".repeat(4)
        val chapter = ChapterContent(List(320) { ContentElement.Paragraph(text + it) })
        val config = LayoutSpec(562, 1200, 0f, 0f, 0f, 0f, 0f, 64f, 32f, 48f, 12f)
        val engine = Paginator(facade)
        val first = engine.paginate(0, "", chapter, config)
        val paragraph = first.measured.getValue(1)
        val before = paragraph.renderHandle as TextLayoutResult
        for (i in 2..140) first.measured.getValue(i).renderHandle
        val reflow = engine.paginate(0, "", chapter, config.copy(footerHeightPx = 0f))
        val restored = reflow.measured.getValue(1)
        val after = restored.renderHandle as TextLayoutResult
        assertSame(paragraph, restored)
        assertNotSame(before, after)
        assertEquals(before.lineCount, after.lineCount)
        for (line in 0 until before.lineCount) {
            assertEquals(before.getLineStart(line), after.getLineStart(line))
            assertEquals(before.getLineEnd(line), after.getLineEnd(line))
            assertEquals(before.getLineRight(line), after.getLineRight(line), .01f)
        }
        val center = before.getBoundingBox(3).center
        assertEquals(before.getOffsetForPosition(center), restored.offsetForPosition(center.x, center.y))
    }

    @Test
    fun firstLineIndentCountsFullHanAdvancesIncludingLetterSpacing() {
        val sample = "田".repeat(18)
        val chapter = ChapterContent(listOf(ContentElement.Paragraph(sample)))
        val paginator = Paginator(facade)
        for (spacing in listOf(0.15f, 0.08f, 0f)) {
            for (indent in 2 downTo 0) {
                for (justify in listOf(true, false)) {
                    val layout = LayoutSpec(
                        640, 200, 0f, 0f, 0f, 0f, 0f, 0f, 46f, 88f, 0f,
                        firstLineIndentEm = indent.toFloat(), letterSpacingEm = spacing, justify = justify,
                    )
                    val paginated = paginator.paginate(0, "", chapter, layout)
                    val paragraph = paginated.measured.getValue(1)
                    val result = paragraph.renderHandle as TextLayoutResult
                    val label = "spacing=$spacing indent=$indent justify=$justify"
                    assertEquals(2, result.lineCount)
                    assertEquals(sample, paragraph.text)
                    // 直接比较两行相同字形的左缘。末行没有两端对齐带来的额外拉伸。
                    val page = RenderablePage(paginated.chapter.pages.single(), paginated.measured)
                    val bitmap = renderPage(layout) { drawPage(page, layout, ReaderTheme.PAPER) }
                    try {
                        fun inkLeft(line: Int, fromX: Int): Int {
                            val ys = result.getLineTop(line).roundToInt() until result.getLineBottom(line).roundToInt()
                            return (fromX until bitmap.width).first { x ->
                                ys.any { y -> bitmap.getPixel(x, y) != ReaderTheme.PAPER.background.toInt() }
                            }
                        }
                        val column = result.getBoundingBox(result.getLineStart(1) + indent)
                        val expected = inkLeft(1, column.left.roundToInt())
                        assertEquals(label, expected.toFloat(), inkLeft(0, 0).toFloat(), 1f)
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
    }

    @Test
    fun wideInlineImageFitsAfterSpacedIndent() {
        val image = InlineImage(0, ContentElement.Image("wide"))
        val chapter = ChapterContent(listOf(ContentElement.Paragraph("文", inlineImages = listOf(image))))
        val layout = LayoutSpec(
            640, 300, 0f, 0f, 0f, 0f, 0f, 0f, 46f, 88f, 0f,
            firstLineIndentEm = 2f, letterSpacingEm = 0.15f, showImages = true,
        )
        val result = Paginator(facade).paginate(0, "", chapter, layout, images = { ImageInfo.Sized(1000, 20) })
        val placement = result.measured.getValue(1).inlineImages.single()
        assertEquals(0, placement.line)
        assertEquals(106f, placement.left, 1f)
        assertTrue(placement.left + placement.span.width <= layout.contentWidthPx)
    }

    @Test
    fun justifiedHanKeepsOffsetsIndentAndLastLineWhileFillingTheRightMargin() {
        val sample = "晨雾沿着旧码头慢慢散开渡船还停在河心岸边的钟声已经响了三遍船上的旅客起身把行李搬到门边等着舷梯落下才依次走到岸上"
        val glyphWidth = layout("晨", 200, justify = false).getLineRight(0) - 2 * style.fontSizePx
        val width = (glyphWidth * 9.65f).roundToInt()
        val plain = layout(sample, width, justify = false)
        val paragraph = facade.measureParagraph(sample, style, width)
        val justified = paragraph.renderHandle as TextLayoutResult

        assertTrue(plain.lineCount > 2)
        assertEquals(sample, justified.layoutInput.text.text)
        assertEquals(plain.lineCount, justified.lineCount)
        assertEquals(plain.getLineLeft(0), justified.getLineLeft(0), 1f)
        val last = plain.lineCount - 1
        assertEquals(plain.getLineRight(last), justified.getLineRight(last), 1f)
        assertTrue((0 until last).any { width - plain.getLineRight(it) > 8f })
        for (line in 0..last) {
            assertEquals(plain.getLineStart(line), justified.getLineStart(line))
            assertEquals(plain.getLineEnd(line), justified.getLineEnd(line))
            if (line < last) assertEquals("line $line", width.toFloat(), justified.getLineRight(line), 2f)
        }

        val offset = justified.getLineEnd(1) - 2
        val box = justified.getBoundingBox(offset)
        val hitX = box.left + box.width / 4f
        assertEquals(offset, paragraph.offsetForPosition(hitX, box.center.y))
        val selection = justified.getPathForRange(offset, offset + 1).getBounds()
        assertTrue(selection.contains(box.center))
    }

    @Test
    fun mixedChineseAndEnglishDistributeSpaceWithoutSpacingInsideLatinWords() {
        val sample = "旧码头的打印机显示 Offline mode。林舟重新接上电源，屏幕里出现 Ready to print，她把纸摊平等着新的提示。"
        val width = 343
        val plain = layout(sample, width, justify = false)
        val justified = layout(sample, width, justify = true)
        val spans = justified.layoutInput.text.spanStyles
        assertEquals(plain.lineCount, justified.lineCount)
        assertTrue(spans.isNotEmpty())
        for (word in listOf("Offline", "mode", "Ready", "print")) {
            val start = sample.indexOf(word)
            assertTrue(spans.none { it.start < start + word.length && it.end > start })
        }
        val last = plain.lineCount - 1
        assertEquals(plain.getLineRight(last), justified.getLineRight(last), 1f)
    }

    @Test
    fun highlightReachesSelectionHandleWhenSelectionEndsAtWrappedHanLine() {
        assertWrappedHanSelectionHighlight(firstVisibleLine = 0, selectedLine = 0)
    }

    @Test
    fun highlightStaysOnSelectedHanLineAfterWrap() {
        assertWrappedHanSelectionHighlight(firstVisibleLine = 0, selectedLine = 1)
        assertWrappedHanSelectionHighlight(firstVisibleLine = 1, selectedLine = 1)
    }

    @Test
    fun justifiedEnglishSelectionCoversRenderedWordAndHitsItsLastGlyph() {
        val sample = "The ferry crossed the quiet harbor before sunrise and the morning crew saw the lighthouse " +
            "shine above the water and heard the bell from the old pier"
        for (width in listOf(342, 378, 415)) {
            for (spacing in listOf(0f, 0.08f)) {
                val paragraph = facade.measureParagraph(sample, style.copy(letterSpacingEm = spacing), width)
                val textLayout = paragraph.renderHandle as TextLayoutResult
                val height = textLayout.getLineBottom(textLayout.lineCount - 1)
                val layout = LayoutSpec(width, height.roundToInt(), 0f, 0f, 0f, 0f, 0f, 0f, 32f, 48f, 0f)
                val slice = PageItem.TextSlice(0, 0, textLayout.lineCount - 1, 0f, height, false)
                val page = RenderablePage(PageSpec(0, 0, listOf(slice), 0, sample.length), mapOf(0 to paragraph))
                val bitmap = renderPage(layout) { drawPage(page, layout, ReaderTheme.PAPER) }
                try {
                    for (line in 0 until textLayout.lineCount - 1) {
                        val lineStart = textLayout.getLineStart(line)
                        val lineText = sample.substring(lineStart, textLayout.getLineEnd(line, visibleEnd = true)).trimEnd()
                        val lineEnd = lineStart + lineText.length
                        val firstWord = lineText.substringBefore(' ')
                        val lastWord = lineText.substringAfterLast(' ')
                        val firstSelection = TextSelection(0, lineStart, lineStart + firstWord.length, firstWord)
                        val lastSelection = TextSelection(0, lineEnd - lastWord.length, lineEnd, lastWord)
                        val first = checkNotNull(page.selectionHandlePosition(firstSelection, SelectionEnd.START, layout))
                        val last = checkNotNull(page.selectionHandlePosition(lastSelection, SelectionEnd.END, layout))
                        val background = ReaderTheme.PAPER.background.toInt()
                        val ink = (0 until width).filter { x ->
                            (textLayout.getLineTop(line).roundToInt() until textLayout.getLineBottom(line).roundToInt())
                                .any { y -> bitmap.getPixel(x, y) != background }
                        }
                        val label = "width=$width spacing=$spacing line=$line ink=${ink.first()}..${ink.last()} " +
                            "handles=${first.anchor.x}..${last.anchor.x}"
                        assertTrue(label, first.anchor.x <= ink.first() + 1f)
                        assertTrue(label, last.anchor.x >= ink.last() - 1f)
                        assertEquals(label, lastWord, page.selectWordAt(ink.last().toFloat(), last.lineCenterY, layout)?.text)
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }

    @Test
    fun paginatedSelectionFollowsReflowedReaderSettings() {
        val sample = "晨雾沿着旧码头慢慢散开，渡船停在河心，岸边的灯还亮着。".repeat(72)
        val chapter = ChapterContent(listOf(ContentElement.Paragraph("港湾"), ContentElement.Paragraph(sample)))
        val presets = listOf(
            ReaderSettings(),
            ReaderSettings(
                fontSizeSp = ReaderSettings.FONT_SIZE_MIN, lineSpacingMult = 1.2f,
                firstLineIndentEm = 0f, paragraphSpacingEm = 0f,
                marginHorizontalDp = 8f, marginVerticalDp = 0f, showHeader = false, showFooter = false,
                fontId = ReaderSettings.FONT_SERIF,
            ),
            ReaderSettings(
                fontSizeSp = ReaderSettings.FONT_SIZE_MAX, lineSpacingMult = 2.2f,
                letterSpacingEm = 0.15f, paragraphSpacingEm = 1f,
                marginHorizontalDp = 48f, marginVerticalDp = 48f, bodyFontWeight = ReaderSettings.FONT_WEIGHT_BOLD,
                fontId = ReaderSettings.FONT_SANS,
            ),
        )
        val paginator = Paginator(facade)
        for (settings in presets) {
            for (viewport in listOf(IntSize(360, 640), IntSize(640, 360))) {
                for (justify in listOf(true, false)) {
                    val layout = buildLayoutSpec(
                        viewport, settings.copy(justify = justify), Density(1f),
                        cutout = IntInsets(0, 0, 0, 0), infoLineHeight = 18.sp, speechInsetPx = 0f,
                    )
                    val result = paginator.paginate(0, "渡口", chapter, layout)
                    val pageSpec = result.chapter.pages.first { page ->
                        page.items.filterIsInstance<PageItem.TextSlice>().any { it.startLine > 0 }
                    }
                    val slice = pageSpec.items.filterIsInstance<PageItem.TextSlice>().first { it.startLine > 0 }
                    val page = RenderablePage(pageSpec, result.measured)
                    val paragraph = result.measured.getValue(slice.elementIndex)
                    val textLayout = paragraph.renderHandle as TextLayoutResult
                    val line = slice.startLine
                    val start = textLayout.getLineStart(line) + 1
                    val end = start + 2
                    assertTrue(end < textLayout.getLineEnd(line, visibleEnd = true))
                    val selected = TextSelection(slice.elementIndex, start, end, paragraph.text.substring(start, end))
                    val startHandle = checkNotNull(page.selectionHandlePosition(selected, SelectionEnd.START, layout))
                    val endHandle = checkNotNull(page.selectionHandlePosition(selected, SelectionEnd.END, layout))
                    val lineHeight = paragraph.lineBottom(line) - paragraph.lineTop(line)
                    val bottom = layout.marginTopPx + layout.headerHeightPx + slice.yTopInPage + lineHeight
                    val description = "viewport=$viewport, font=${settings.fontSizeSp}, justify=$justify"
                    assertEquals(description, bottom, startHandle.anchor.y, 0.1f)
                    assertEquals(description, bottom, endHandle.anchor.y, 0.1f)
                    val x = ((startHandle.anchor.x + endHandle.anchor.x) / 2).roundToInt()
                    val y = bottom.roundToInt() - 3
                    val plain = renderPage(layout) { drawPage(page, layout, settings.theme) }
                    val highlighted = renderPage(layout) { drawPage(page, layout, settings.theme, selected) }
                    try {
                        assertTrue(description, plain.getPixel(x, y) != highlighted.getPixel(x, y))
                        assertEquals(description, plain.getPixel(x, y + 6), highlighted.getPixel(x, y + 6))
                    } finally {
                        plain.recycle()
                        highlighted.recycle()
                    }
                }
            }
        }
    }

    private fun assertWrappedHanSelectionHighlight(firstVisibleLine: Int, selectedLine: Int) {
        val sample = "晨雾沿着旧码头慢慢散开渡船还停在河心岸边的钟声已经响了三遍"
        val glyphWidth = layout("晨", 200, justify = false).getLineRight(0) - 2 * style.fontSizePx
        val width = (glyphWidth * 9.65f).roundToInt()
        val paragraph = facade.measureParagraph(sample, style, width)
        val textLayout = paragraph.renderHandle as TextLayoutResult
        val lastLine = textLayout.lineCount - 1
        assertTrue(lastLine > selectedLine)
        val end = textLayout.getLineEnd(selectedLine)
        val start = end - 2
        val selection = TextSelection(0, start, end, sample.substring(start, end))
        val sliceTop = textLayout.getLineTop(firstVisibleLine)
        val height = textLayout.getLineBottom(lastLine) - sliceTop
        val layout = LayoutSpec(
            viewportWidthPx = width + 16, viewportHeightPx = height.roundToInt() + 8,
            marginLeftPx = 8f, marginTopPx = 0f, marginRightPx = 8f, marginBottomPx = 0f,
            headerHeightPx = 0f, footerHeightPx = 0f, fontSizePx = style.fontSizePx,
            lineHeightPx = style.lineHeightPx, paragraphSpacingPx = 0f,
        )
        val slice = PageItem.TextSlice(0, firstVisibleLine, lastLine, 0f, height, false)
        val page = RenderablePage(PageSpec(0, 0, listOf(slice), 0, sample.length), mapOf(0 to paragraph))
        val handle = checkNotNull(page.selectionHandlePosition(selection, SelectionEnd.END, layout))
        val sampleX = handle.anchor.x.roundToInt()
        val sampleY = handle.anchor.y.roundToInt() - 3
        val plain = renderPage(layout) { drawPageItems(page, layout, ReaderTheme.PAPER, originY = 0f) }
        val highlighted = renderPage(layout) {
            drawPageItems(page, layout, ReaderTheme.PAPER, originY = 0f, selection = selection)
        }
        try {
            assertTrue(
                "选区高亮应当贴在第 ${selectedLine + 1} 行的手柄上方",
                highlighted.getPixel(sampleX - 2, sampleY) != plain.getPixel(sampleX - 2, sampleY),
            )
            assertEquals(plain.getPixel(sampleX + 2, sampleY), highlighted.getPixel(sampleX + 2, sampleY))
            if (selectedLine > firstVisibleLine) {
                val precedingY = (textLayout.getLineBottom(selectedLine - 1) - sliceTop).roundToInt() - 3
                assertEquals(plain.getPixel(sampleX - 2, precedingY), highlighted.getPixel(sampleX - 2, precedingY))
            }
        } finally {
            plain.recycle()
            highlighted.recycle()
        }
    }

    private fun renderPage(layout: LayoutSpec, draw: DrawScope.() -> Unit): Bitmap {
        val bitmap = Bitmap.createBitmap(layout.viewportWidthPx, layout.viewportHeightPx, Bitmap.Config.ARGB_8888)
        CanvasDrawScope().draw(
            Density(1f), LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()),
            Size(bitmap.width.toFloat(), bitmap.height.toFloat()),
            block = draw,
        )
        return bitmap
    }

    @Test
    fun englishLinesStillJustifyWhenOnlyTheLastLineHasHanCharacters() {
        val sample = "The old captain walked along the quiet harbor ".repeat(4) + "最后"
        val width = 380
        val plain = layout(sample, width, justify = false)
        val justified = layout(sample, width, justify = true)
        val last = plain.lineCount - 1

        assertTrue(last > 1)
        assertTrue(plain.getLineStart(last) <= sample.indexOf('最'))
        assertTrue((0 until last).any { justified.getLineRight(it) > plain.getLineRight(it) + 2f })
        assertEquals(plain.getLineRight(last), justified.getLineRight(last), 1f)
    }

    @Test
    fun separateChineseAndEnglishLinesJustifyInTheSameParagraph() {
        val chinese = "晨雾沿着码头慢慢散开渡船停在河心".repeat(3)
        val english = "The old captain walked along the quiet harbor ".repeat(4)
        val sample = "$chinese $english 最后"
        val englishStart = chinese.length + 1
        val englishEnd = englishStart + english.length
        val fixture = (330..440 step 5).firstNotNullOf { width ->
            val plain = layout(sample, width, justify = false)
            val eligible = (0 until plain.lineCount - 1).filter { width - plain.getLineRight(it) > 5f }
            val hanLine = eligible.firstOrNull {
                plain.getLineStart(it) > 0 && plain.getLineEnd(it, visibleEnd = true) <= chinese.length
            }
            val wordLine = eligible.firstOrNull {
                val start = plain.getLineStart(it)
                val end = plain.getLineEnd(it, visibleEnd = true)
                start >= englishStart && end <= englishEnd && sample.substring(start, end).trim().contains(' ')
            }
            if (hanLine != null && wordLine != null) Triple(width, hanLine, wordLine) else null
        }
        val (width, hanLine, wordLine) = fixture
        val plain = layout(sample, width, justify = false)
        val justified = layout(sample, width, justify = true)

        assertEquals(sample, justified.layoutInput.text.text)
        assertEquals(plain.lineCount, justified.lineCount)
        for (line in 0 until plain.lineCount) {
            assertEquals(plain.getLineStart(line), justified.getLineStart(line))
            assertEquals(plain.getLineEnd(line), justified.getLineEnd(line))
        }
        assertEquals(width.toFloat(), justified.getLineRight(hanLine), 2f)
        assertEquals(width.toFloat(), justified.getLineRight(wordLine), 2f)
        val last = plain.lineCount - 1
        assertEquals(plain.getLineRight(last), justified.getLineRight(last), 1f)
    }

    private fun layout(text: String, width: Int, justify: Boolean): TextLayoutResult =
        facade.measureParagraph(text, style.copy(justify = justify), width).renderHandle as TextLayoutResult
}
