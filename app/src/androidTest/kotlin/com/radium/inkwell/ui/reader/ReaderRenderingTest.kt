package com.radium.inkwell.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.reader.flip.CurlRenderer
import com.radium.inkwell.reader.measure.ComposeTextMeasureFacade
import com.radium.inkwell.reader.paginate.ImageInfo
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.SelectionEnd
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.reader.render.imageAt
import com.radium.inkwell.reader.render.readableSelectionText
import com.radium.inkwell.reader.render.selectionHandlePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderRenderingTest {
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
        val front = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val next = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val renderer = CurlRenderer(width.toFloat(), height.toFloat())
        try {
            for (bottom in listOf(false, true)) {
                val y = if (bottom) height - 1f else 1f
                renderer.draw(Canvas(frame), front, next, -width * 0.95f, y, bottom, Color.WHITE)
                assertTrue(frame.getPixel(1, height / 2) != Color.BLUE)
                // 收尾应在位于目标之前的一帧就把纸背和阴影卷出视口。
                renderer.draw(Canvas(frame), front, next, -width * 1.45f, y, bottom, Color.WHITE)
                assertTrue((0 until height).all { frame.getPixel(0, it) == Color.BLUE })
            }
        } finally {
            front.recycle()
            next.recycle()
            frame.recycle()
        }
    }
}
