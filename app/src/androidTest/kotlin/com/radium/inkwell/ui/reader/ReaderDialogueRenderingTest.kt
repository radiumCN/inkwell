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
import com.radium.inkwell.reader.api.DialogueHighlightStyle
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.measure.ComposeTextMeasureFacade
import com.radium.inkwell.reader.paginate.ImageInfo
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.DialogueHighlight
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.reader.render.drawPage
import com.radium.inkwell.reader.render.drawPageItems
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderDialogueRenderingTest {
    private val layout = LayoutSpec(
        viewportWidthPx = 480, viewportHeightPx = 380,
        marginLeftPx = 20f, marginTopPx = 24f, marginRightPx = 20f, marginBottomPx = 24f,
        headerHeightPx = 0f, footerHeightPx = 0f, fontSizePx = 24f, lineHeightPx = 40f,
        paragraphSpacingPx = 12f, showImages = true,
    )
    private val theme = ReaderTheme.PAPER
    private val paper = theme.background.toInt()

    @Test
    fun changingInkOnTheSamePageRecolorsOnlyDialogueAndWaves() {
        val text = "她说，“明天见。”"
        val page = pages(ContentElement.Paragraph(text)).single()
        val slice = page.spec.items.single() as PageItem.TextSlice
        val handle = page.measured.getValue(slice.elementIndex).renderHandle as TextLayoutResult
        val spoken = handle.getBoundingBox(text.indexOf('明'))
        val narration = handle.getBoundingBox(0)
        fun Int.inColumn(box: androidx.compose.ui.geometry.Rect): Boolean =
            (this % layout.viewportWidthPx - layout.marginLeftPx).let { it > box.left && it < box.right }

        for (paperTheme in listOf(ReaderTheme.KRAFT, ReaderTheme.GREEN, ReaderTheme.INKBLUE, ReaderTheme.NIGHT)) {
            val auto = dialogueInk(paperTheme, null)
            val custom = dialogueInk(paperTheme, 0xFF00AA62.toInt())
            for (style in DialogueHighlightStyle.entries) {
                val before = draw(page, style, paperTheme = paperTheme, ink = auto)
                val after = draw(page, style, paperTheme = paperTheme, ink = custom)
                assertTrue("${paperTheme.label} $style", before.indices.any { it.inColumn(spoken) && before[it] != after[it] })
                assertTrue(before.indices.all { !it.inColumn(narration) || before[it] == after[it] })
                val scroll = draw(page, style, scroll = true, paperTheme = paperTheme, ink = custom)
                assertSameContent(after, scroll)
            }
        }
    }

    @Test
    fun stylesAffectBothQuotesButLeaveNarrationAndSelectedInkAlone() {
        val first = "“有啊。”"
        val text = first + "老人说，“等你呢。”"
        val page = pages(ContentElement.Paragraph(text)).single()
        val slice = page.spec.items.single() as PageItem.TextSlice
        val handle = page.measured.getValue(slice.elementIndex).renderHandle as TextLayoutResult
        val plain = draw(page)
        val color = draw(page, DialogueHighlightStyle.COLOR)
        val wave = draw(page, DialogueHighlightStyle.WAVE)
        val both = draw(page, DialogueHighlightStyle.BOTH)

        // 单行样本，按实测字框取该字下方在内的整列，无需假定字形、基线或波峰的位置。
        fun column(char: Char): List<Int> {
            val box = handle.getBoundingBox(text.indexOf(char))
            return plain.indices.filter {
                val x = it % layout.viewportWidthPx - layout.marginLeftPx
                x > box.left && x < box.right
            }
        }
        val left = column('有')
        val right = column('等')
        for (pixels in listOf(left, right)) {
            assertTrue("变色只需改变字墨", pixels.any {
                plain[it] != paper && wave[it] == plain[it] && color[it] != plain[it] && both[it] == color[it]
            })
            assertTrue("波浪线应落在原来空白的纸面上", pixels.any {
                plain[it] == paper && color[it] == paper && wave[it] != paper && both[it] == wave[it]
            })
        }
        assertTrue("旁白不变", column('人').all {
            color[it] == plain[it] && wave[it] == plain[it] && both[it] == plain[it]
        })

        val selection = TextSelection(slice.elementIndex, 0, first.length, first)
        val selectedPlain = draw(page, selection = selection)
        val selected = draw(page, DialogueHighlightStyle.BOTH, selection)
        val ink = left.filter { plain[it] != paper && plain[it] == wave[it] }
        assertTrue("选区保留原字色", ink.all { selected[it] == selectedPlain[it] })
        assertTrue("选区内仍有波浪线", left.any { plain[it] != wave[it] && selected[it] != selectedPlain[it] })
        assertTrue("选区底色可见", left.any { wave[it] == paper && selected[it] != paper })
        assertTrue("另一处对白不受选区影响", right.all { selected[it] == both[it] })
        assertArrayEquals("关闭后恢复原样", plain, draw(page))
    }

    @Test
    fun dialogueContinuesAcrossPagesAndFollowsScrollOrigin() {
        val pages = pages(ContentElement.Paragraph("「" + "灯还亮着".repeat(120) + "」"))
        assertTrue("应包含没有引号的中间页", pages.size >= 3)
        for (page in pages) {
            val plain = draw(page)
            val both = draw(page, DialogueHighlightStyle.BOTH)
            assertTrue(plain.indices.any { plain[it] != paper && plain[it] != both[it] })
            assertTrue(plain.indices.any { plain[it] == paper && both[it] != paper })
            val scroll = draw(page, DialogueHighlightStyle.BOTH, scroll = true)
            assertSameContent(both, scroll)
        }
    }

    @Test
    fun titlesCodeAndTablesKeepTheirOriginalAppearance() {
        val page = pages(
            ContentElement.Heading(2, "「标题」"),
            ContentElement.Code("val s = \"hello\""),
            ContentElement.Paragraph("“表题”", isTableCaption = true),
            ContentElement.TableCell("『单元格』", 0, 1, startsTable = true),
            title = "“章名”",
        ).single()
        assertArrayEquals(draw(page), draw(page, DialogueHighlightStyle.BOTH))
    }

    @Test
    fun inlineImagesInterruptWavesWithoutShiftingTheClosingQuote() {
        val page = pages(ContentElement.Paragraph("“上船吧。”旁白", listOf(
            InlineImage(0, ContentElement.Image("before")),
            InlineImage(2, ContentElement.Image("inside")),
        ))).single()
        val plain = draw(page)
        val marked = draw(page, DialogueHighlightStyle.BOTH)
        val images = page.spec.items.filterIsInstance<PageItem.ImageBox>()
        assertTrue(images.size == 2)
        for (image in images) {
            // 从图片顶部到波浪线下方都应与未开启时相同，排除圆头两端的抗锯齿像素。
            assertTrue(plain.indices.all {
                val x = it % layout.viewportWidthPx - layout.marginLeftPx
                x <= image.left + 2 || x >= image.left + image.width - 2 || plain[it] == marked[it]
            })
        }
        val handle = page.measured.getValue(1).renderHandle as TextLayoutResult
        val quote = handle.getBoundingBox(handle.layoutInput.text.text.indexOf('”'))
        assertTrue(plain.indices.any {
            val x = it % layout.viewportWidthPx - layout.marginLeftPx
            x > quote.left && x < quote.right && plain[it] != paper && plain[it] != marked[it]
        })
    }

    private fun assertSameContent(paged: IntArray, scroll: IntArray) {
        val skip = layout.marginTopPx.toInt() * layout.viewportWidthPx
        assertArrayEquals(paged.copyOfRange(skip, paged.size), scroll.copyOfRange(0, scroll.size - skip))
    }

    private fun pages(vararg content: ContentElement, title: String = ""): List<RenderablePage> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val paginator = Paginator(ComposeTextMeasureFacade(createFontFamilyResolver(context), Density(1f)))
        val result = paginator.paginate(0, title, ChapterContent(content.toList()), layout, images = { ImageInfo.Sized(24, 24) })
        return result.chapter.pages.map { RenderablePage(it, result.measured) }
    }

    private fun draw(
        page: RenderablePage,
        style: DialogueHighlightStyle? = null,
        selection: TextSelection? = null,
        scroll: Boolean = false,
        paperTheme: ReaderTheme = theme,
        ink: Color = Color.Red,
    ): IntArray {
        val width = layout.viewportWidthPx
        val height = layout.viewportHeightPx
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val dialogue = style?.let { DialogueHighlight(it, ink) }
        try {
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr,
                Canvas(bitmap.asImageBitmap()), Size(width.toFloat(), height.toFloat())) {
                if (scroll) {
                    drawRect(Color(paperTheme.background))
                    drawPageItems(page, layout, paperTheme, 0f, selection, dialogue)
                } else {
                    drawPage(page, layout, paperTheme, selection, dialogue)
                }
            }
            return IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
        } finally {
            bitmap.recycle()
        }
    }
}
