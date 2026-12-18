package com.radium.inkwell.reader.paginate

import com.radium.inkwell.core.model.BookParagraphStyle
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.ContentElement.Paragraph
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.core.model.RubyAnnotation
import com.radium.inkwell.reader.flip.scrollPageHeight
import com.radium.inkwell.reader.measure.InlineImageSpan
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.measure.ResolvedTextStyle
import com.radium.inkwell.reader.measure.TextMeasureFacade
import com.radium.inkwell.reader.render.RenderablePage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EpubPaginationTest {
    private val spec = LayoutSpec(
        viewportWidthPx = 300, viewportHeightPx = 120,
        marginLeftPx = 0f, marginTopPx = 0f, marginRightPx = 0f, marginBottomPx = 0f,
        headerHeightPx = 0f, footerHeightPx = 0f,
        fontSizePx = 20f, lineHeightPx = 32f, paragraphSpacingPx = 12f,
    )
    private val group = BookParagraphStyle(marginBottomEm = 0f, keepGroup = 1)
    private val ruby = listOf(RubyAnnotation(0, 1, "chūn"))
    private val fake = FakeTextMeasureFacade()
    private val paginator = Paginator(fake)

    @Test
    fun `注音和行内图使用段内字号 只对正文计数和定位`() {
        val heading = ContentElement.Heading(2, "春日", ruby)
        val original = Paragraph(
            "春风入院",
            inlineImages = listOf(InlineImage(1, ContentElement.Image("flower"), spaceBefore = true)),
            ruby = ruby,
            bookStyle = group.copy(fontScale = 1.45f, lineHeightEm = 2.1f, letterSpacingEm = 0.04f),
        )
        var calls = 0
        val capturing = object : TextMeasureFacade by fake {
            override fun measureParagraph(
                text: String, style: ResolvedTextStyle, widthPx: Int,
                inlineImages: List<InlineImageSpan>, ruby: List<RubyAnnotation>,
            ): MeasuredParagraph {
                calls++
                assertEquals(this@EpubPaginationTest.ruby, ruby)
                if (text == original.text) {
                    assertEquals(29f, style.fontSizePx, 0.001f)
                    assertEquals(60.9f, style.lineHeightPx, 0.001f)
                    assertEquals(0.04f, style.letterSpacingEm)
                    assertTrue(style.isBodyText)
                    assertEquals(29f, inlineImages.single().height, 0.001f)
                    assertEquals(7.25f, inlineImages.single().spaceBefore, 0.001f)
                } else {
                    assertEquals(heading.text, text)
                    assertFalse(style.isBodyText)
                }
                return fake.measureParagraph(text, style, widthPx)
            }
        }
        val content = ChapterContent(listOf(heading, original, Paragraph("译文", bookStyle = group)))
        val result = Paginator(capturing).paginate(0, "", content, spec.copy(showImages = true)) {
            ImageInfo.Sized(10, 10)
        }
        assertEquals(2, calls)
        assertEquals(listOf(0, 0, 2, 6, 8), result.elementOffsets.toList())
        assertEquals(8, result.chapter.totalChars)
    }

    @Test
    fun `组内放不下译文时整组移页 组前距折叠并留在滚动接缝`() {
        val content = ChapterContent(
            listOf(
                Paragraph("序"),
                Paragraph("原文", bookStyle = group.copy(fontScale = 1.45f, lineHeightEm = 2.1f, marginTopEm = 1f)),
                Paragraph("译文", bookStyle = group.copy(marginBottomEm = 0.9f)),
            ),
            anchors = mapOf("pair" to 1),
        )
        val result = paginator.paginate(0, "", content, spec)
        val pages = result.chapter.pages
        assertEquals(2, pages.size)
        assertEquals(1, pages.first().endCharOffset)
        assertEquals(1, pages.last().startCharOffset)
        assertEquals(1, result.chapter.pageIndexForAnchor("pair"))
        assertEquals(52f, scrollPageHeight(RenderablePage(pages.first(), result.measured)), 0.001f)
        val slices = pages.last().items.filterIsInstance<PageItem.TextSlice>()
        assertEquals(listOf(2, 3), slices.map { it.elementIndex })
        assertEquals(0f, slices.first().yTopInPage)
        assertEquals(60.9f, slices.last().yTopInPage, 0.001f)
        assertEquals(0f, pages.last().trailingGapPx)
    }

    @Test
    fun `组恰好能放下时不为组后距提前换页`() {
        val content = ChapterContent(listOf(
            Paragraph("序"),
            Paragraph("原文", bookStyle = group),
            Paragraph("译文", bookStyle = group.copy(marginBottomEm = 0.9f)),
            Paragraph("评注", bookStyle = BookParagraphStyle(fontScale = 0.95f, marginTopEm = 0.5f)),
        ))
        // 32 + 12 + 32 + 32 = 108，接下来 0.9em、0.5em 两个段距取较大者。
        val pages = paginator.paginate(0, "", content, spec.copy(viewportHeightPx = 108)).chapter.pages
        assertEquals(3, pages.first().items.size)
        assertEquals(18f, pages.first().trailingGapPx, 0.001f)
        assertEquals(30.4f, (pages.last().items.single() as PageItem.TextSlice).height, 0.001f)
    }

    @Test
    fun `用户字号行距和段距依然可以调整书内样式`() {
        val content = ChapterContent(listOf(
            Paragraph("原文", bookStyle = BookParagraphStyle(fontScale = 1.5f, lineHeightEm = 2f, marginBottomEm = 0.9f)),
            Paragraph("评注"),
        ))
        val user = spec.copy(viewportHeightPx = 400, fontSizePx = 24f, lineHeightPx = 48f, paragraphSpacingPx = 24f)
        fun slices(spacing: Float) = paginator.paginate(0, "", content, user.copy(paragraphSpacingPx = spacing))
            .chapter.pages.single().items.filterIsInstance<PageItem.TextSlice>()
        val wide = slices(user.paragraphSpacingPx)
        assertEquals(90f, wide.first().height, 0.001f)
        assertEquals(126f, wide.last().yTopInPage, 0.001f)
        assertEquals(90f, slices(0f).last().yTopInPage, 0.001f)
    }

    @Test
    fun `超长组只向前测一页且每段只测一次 不阻塞首屏`() {
        val content = ChapterContent(listOf(Paragraph("序", bookStyle = group.copy(keepGroup = null))) +
            List(100) { Paragraph("行$it", bookStyle = group) })
        var calls = 0
        val counting = object : TextMeasureFacade {
            override fun measureParagraph(text: String, style: ResolvedTextStyle, widthPx: Int): MeasuredParagraph {
                calls++
                return fake.measureParagraph(text, style, widthPx)
            }
        }
        var firstScreenAt = 0
        val result = Paginator(counting).paginate(0, "", content, spec.copy(viewportHeightPx = 96),
            onPartial = { firstScreenAt = calls })
        assertEquals(5, firstScreenAt) // 序 + 试排到第四行发现本组超过三行整页
        assertEquals(101, calls)
        assertEquals(3, result.chapter.pages.first().items.size)
        assertTrue(result.chapter.pages.zipWithNext().all { (a, b) -> a.endCharOffset == b.startCharOffset })
        calls = 0
        val cancelled = Paginator(counting).paginate(0, "", content, spec, isAbandoned = { calls >= 2 })
        assertFalse(cancelled.complete)
        assertEquals(2, calls)
    }
}
