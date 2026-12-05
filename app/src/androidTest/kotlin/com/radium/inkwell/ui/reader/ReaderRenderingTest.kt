package com.radium.inkwell.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.reader.flip.CurlRenderer
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.measure.ComposeTextMeasureFacade
import com.radium.inkwell.reader.paginate.ImageInfo
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.SelectionEnd
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.reader.render.drawPage
import com.radium.inkwell.reader.render.imageAt
import com.radium.inkwell.reader.render.readableSelectionText
import com.radium.inkwell.reader.render.selectWordAt
import com.radium.inkwell.reader.render.selectionHandlePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderRenderingTest {
    @Test
    fun tableAndCodeDrawAndRetainSelectableText() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val paginator = Paginator(ComposeTextMeasureFacade(createFontFamilyResolver(context), Density(1f)))
        val spec = LayoutSpec(
            viewportWidthPx = 480, viewportHeightPx = 620,
            marginLeftPx = 20f, marginTopPx = 24f, marginRightPx = 20f, marginBottomPx = 24f,
            headerHeightPx = 0f, footerHeightPx = 0f, fontSizePx = 24f, lineHeightPx = 36f,
            paragraphSpacingPx = 12f,
        )
        val code = "fun main() {\n    val result = 1\n\n}"
        val content = ChapterContent(listOf(
            ContentElement.TableCell("规则", 0, 2, isHeader = true, startsTable = true),
            ContentElement.TableCell("Go", 1, 2, isHeader = true),
            ContentElement.TableCell("类型转换", 0, 2, columnSpan = 2),
            ContentElement.Code(code),
        ))
        val result = paginator.paginate(0, "", content, spec)
        val page = RenderablePage(result.chapter.pages.single(), result.measured)
        val slices = page.spec.items.filterIsInstance<PageItem.TextSlice>()
        val right = slices[1]
        val measured = result.measured.getValue(right.elementIndex).renderHandle as TextLayoutResult
        val glyph = measured.getBoundingBox(0).center
        val selected = page.selectWordAt(spec.marginLeftPx + right.textLeft + glyph.x,
            spec.marginTopPx + right.yTopInPage + glyph.y, spec)
        assertEquals("Go", selected?.text)
        assertEquals(code, page.readableSelectionText(TextSelection(4, 0, code.length, code)))
        assertEquals(listOf("规则", "Go", "类型转换", code),
            page.bilingualParts(splitSentences = false).filterIsInstance<BilingualPart.TextBlock>().map { it.text })

        val bitmap = Bitmap.createBitmap(spec.viewportWidthPx, spec.viewportHeightPx, Bitmap.Config.ARGB_8888)
        try {
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr,
                androidx.compose.ui.graphics.Canvas(bitmap.asImageBitmap()), Size(480f, 620f)) {
                drawPage(page, spec, ReaderTheme.PAPER, selected)
            }
            val y = spec.marginTopPx.toInt() + 3
            assertTrue(bitmap.getPixel(spec.marginLeftPx.toInt() + 3, y) != bitmap.getPixel(0, y))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun inlineFormulasShareTheTextLineAndKeepCharacterOffsets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val paginator = Paginator(ComposeTextMeasureFacade(createFontFamilyResolver(context), Density(1f)))
        val spec = LayoutSpec(
            viewportWidthPx = 480, viewportHeightPx = 720,
            marginLeftPx = 20f, marginTopPx = 24f, marginRightPx = 20f, marginBottomPx = 24f,
            headerHeightPx = 0f, footerHeightPx = 0f, fontSizePx = 24f, lineHeightPx = 36f,
            paragraphSpacingPx = 12f, firstLineIndentEm = 0f, showImages = true,
        )
        val text = "Beforebetweenafter"
        val paragraph = ContentElement.Paragraph(text, listOf(
            InlineImage(6, ContentElement.Image("x.png"), spaceBefore = true, spaceAfter = true),
            InlineImage(13, ContentElement.Image("y.png"), spaceBefore = true, spaceAfter = true),
        ))
        val content = ChapterContent(listOf(paragraph))
        val result = paginator.paginate(0, "", content, spec, images = { ImageInfo.Sized(30, 20) })
        val page = RenderablePage(result.chapter.pages.single(), result.measured)
        val slice = page.spec.items.filterIsInstance<PageItem.TextSlice>().single()
        val (first, second) = page.spec.items.filterIsInstance<PageItem.ImageBox>()

        assertEquals(text.length, result.chapter.totalChars)
        assertEquals(slice.startLine, slice.endLine)
        assertEquals(first.top, second.top, 0.1f)
        assertTrue(first.left + first.width < second.left)
        assertTrue(first.bitmapKey != second.bitmapKey)
        assertEquals(first, page.imageAt(spec.marginLeftPx + first.left + first.width / 2f,
            spec.marginTopPx + first.top + first.height / 2f, spec))

        val after = TextSelection(slice.elementIndex, 13, text.length, "after")
        val start = checkNotNull(page.selectionHandlePosition(after, SelectionEnd.START, spec))
        assertTrue(start.anchor.x >= spec.marginLeftPx + second.left + second.width)

        val all = TextSelection(slice.elementIndex, 0, text.length, text)
        assertEquals("Before between after", page.readableSelectionText(all))
        val block = page.bilingualParts(splitSentences = true).single() as BilingualPart.TextBlock
        assertEquals("Before between after", block.text)
        assertEquals(listOf(6, 14), block.images.map { it.offset })

        val hidden = paginator.paginate(0, "", content, spec.copy(showImages = false))
        assertEquals(text.length, hidden.chapter.totalChars)
        assertTrue(hidden.chapter.pages.single().items.none { it is PageItem.ImageBox })
        val hiddenPage = RenderablePage(hidden.chapter.pages.single(), hidden.measured)
        assertEquals("Before between after", hiddenPage.readableSelectionText(all))
    }

    @Test
    fun forwardCurlClearsTheLeftEdgeBeforeItsFinalFrameCommits() {
        val width = 320
        val height = 720
        val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        val renderer = CurlRenderer(width.toFloat(), height.toFloat())
        val drawFront = { canvas.drawColor(Color.RED) }
        val drawUnder = { canvas.drawColor(Color.BLUE) }
        try {
            for (bottom in listOf(false, true)) {
                val y = if (bottom) height - 1f else 1f
                renderer.draw(canvas, -width * 0.95f, y, bottom, Color.WHITE, drawFront, drawUnder)
                assertTrue(frame.getPixel(1, height / 2) != Color.BLUE)
                // 收尾应在位于目标之前的一帧就把纸背和阴影卷出视口。
                renderer.draw(canvas, -width * 1.45f, y, bottom, Color.WHITE, drawFront, drawUnder)
                assertTrue((0 until height).all { frame.getPixel(0, it) == Color.BLUE })
            }
        } finally {
            frame.recycle()
        }
    }
}
