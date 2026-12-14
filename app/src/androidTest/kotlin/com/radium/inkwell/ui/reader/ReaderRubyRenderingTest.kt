package com.radium.inkwell.ui.reader

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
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
import com.radium.inkwell.core.model.RubyAnnotation
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.measure.ComposeTextMeasureFacade
import com.radium.inkwell.reader.paginate.ImageInfo
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.accessibleText
import com.radium.inkwell.reader.render.drawPage
import com.radium.inkwell.reader.render.drawPageItems
import com.radium.inkwell.reader.render.selectWordAt
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.runner.RunWith
import org.junit.Test

@RunWith(AndroidJUnit4::class)
class ReaderRubyRenderingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val facade = ComposeTextMeasureFacade(createFontFamilyResolver(context), Density(1f))
    private val layout = LayoutSpec(
        620, 220, 0f, 0f, 0f, 0f, 0f, 0f, 48f, 102f, 0f, firstLineIndentEm = 0f, showImages = true,
    )
    private val syllables = listOf("chūn", "fēng", "rù", "yuàn")

    @Test
    fun pinyinIsAboveAndCenteredWithoutChangingSelectionOrAccessibleText() {
        val text = "春风入院"
        val ruby = syllables.mapIndexed { i, s -> RubyAnnotation(i, i + 1, s) }
        val page = pages(ContentElement.Paragraph(text, ruby = ruby)).single()
        val result = page.measured.getValue(1).renderHandle as TextLayoutResult
        assertEquals(text, result.layoutInput.text.text)
        assertEquals(text, page.accessibleText())
        assertEquals(layout.lineHeightPx, result.getLineBottom(0) - result.getLineTop(0), 2f)
        val pixels = draw(page, layout)
        val topBand = (result.getLineBaseline(0) - .91f * layout.fontSizePx).toInt()
        for (i in text.indices) {
            val box = result.getBoundingBox(i)
            val ink = (box.left.roundToInt() until box.right.roundToInt()).filter { x ->
                (0 until topBand).any { y -> pixels[y * layout.viewportWidthPx + x] != ReaderTheme.PAPER.background.toInt() }
            }
            assertTrue("基字上方应有独立拼音", ink.isNotEmpty())
            assertTrue("拼音应在基字上方居中", abs((ink.first() + ink.last()) / 2f - box.center.x) < 3f)
            val word = page.selectWordAt(box.center.x, topBand * .7f, layout)
            assertTrue("触摸注音也只选正文", word != null && text[i] in word.text && word.text in text)
        }
    }

    @Test
    fun narrowPagesUseTheSameRubyAndOffsetsInPagedAndScrollReaders() {
        val spec = layout.copy(viewportWidthPx = 180, viewportHeightPx = 195, lineHeightPx = 52f)
        val text = "春风入院".repeat(12)
        val ruby = text.indices.map { RubyAnnotation(it, it + 1, syllables[it % syllables.size]) }
        val pages = pages(ContentElement.Paragraph(text, ruby = ruby), spec)
        assertTrue(pages.size >= 3)
        assertEquals(text, pages.joinToString("") { it.accessibleText() })
        for (page in pages) {
            val slice = page.spec.items.single() as PageItem.TextSlice
            val measured = page.measured.getValue(1)
            assertTrue(measured.lineBottom(slice.startLine) - measured.lineTop(slice.startLine) > spec.lineHeightPx)
            val pixels = draw(page, spec)
            assertArrayEquals(pixels, draw(page, spec, scroll = true))
            assertTrue("新页行首拼音仍然可见", (0 until 26 * spec.viewportWidthPx).any {
                pixels[it] != ReaderTheme.PAPER.background.toInt()
            })
        }
    }

    @Test
    fun multipleBasesMoveTogetherAndInlineImageDoesNotStealRubyOffsets() {
        val text = "花影春风"
        val note = RubyAnnotation(2, 4, "chūn fēng")
        val column = layout.copy(viewportWidthPx = 166)
        val page = pages(ContentElement.Paragraph(text, ruby = listOf(note)), column).single()
        val p = page.measured.getValue(1)
        assertEquals(2, p.lineCount)
        assertEquals(2, p.lineStartOffset(1))
        val image = InlineImage(2, ContentElement.Image("pic"))
        val illustrated = pages(ContentElement.Paragraph(text, inlineImages = listOf(image), ruby = listOf(note))).single()
        val para = illustrated.measured.getValue(1)
        assertEquals(3, para.layoutOffset(2, afterImages = true))
        assertEquals(2, para.layoutOffset(2, afterImages = false))
        assertEquals(text, para.text)
        val box = (para.renderHandle as TextLayoutResult).getBoundingBox(3)
        val word = illustrated.selectWordAt(box.center.x, box.center.y, layout)
        assertTrue(word != null && '春' in word.text && word.text in text)
    }

    private fun pages(body: ContentElement.Paragraph, spec: LayoutSpec = layout): List<RenderablePage> {
        val result = Paginator(facade).paginate(0, "", ChapterContent(listOf(body)), spec) { ImageInfo.Sized(28, 28) }
        return result.chapter.pages.map { RenderablePage(it, result.measured) }
    }

    private fun draw(page: RenderablePage, spec: LayoutSpec, scroll: Boolean = false): IntArray {
        val width = spec.viewportWidthPx
        val height = spec.viewportHeightPx
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            CanvasDrawScope().draw(
                Density(1f), LayoutDirection.Ltr, Canvas(bitmap.asImageBitmap()), Size(width.toFloat(), height.toFloat()),
            ) {
                if (scroll) {
                    drawRect(Color(ReaderTheme.PAPER.background))
                    drawPageItems(page, spec, ReaderTheme.PAPER, 0f)
                } else {
                    drawPage(page, spec, ReaderTheme.PAPER)
                }
            }
            return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        } finally {
            bitmap.recycle()
        }
    }
}
