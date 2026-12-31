package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.measure.ResolvedTextStyle
import com.radium.inkwell.reader.measure.TextMeasureFacade
import com.radium.inkwell.reader.paginate.ChapterTextOffsets
import com.radium.inkwell.reader.paginate.ImageInfo
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.TextSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderBookmarkAnchorsTest {
    private fun Paginator.Result.page(index: Int = 0) = RenderablePage(chapter.pages[index], measured)

    @Test
    fun `page bookmark uses first visible body line even with shortened title and a split paragraph`() {
        val result = paginate("甲乙丙丁戊己庚辛壬癸甲乙丙丁戊己", title = "第一卷 第二章", displayTitle = "第二章", rows = 3)
        val first = result.page()
        val next = result.page(1)
        val top = checkNotNull(result.createBookmark("b", first))
        assertEquals("甲乙丙丁戊己庚辛", top.excerpt)
        assertEquals("第一卷 第二章".length, top.charOffset)
        assertEquals(top.charOffset, top.endOffset)
        val title = TextSelection(0, 0, 3, "第二章")
        val titleMark = checkNotNull(result.createBookmark("b", first, selection = title))
        assertEquals("第一卷 ".length, titleMark.charOffset)
        assertEquals(title, result.bookmarkHighlight(first, titleMark))
        val scroll = result.firstVisibleDisplayOffset(next, 20f)
        assertEquals("第一卷 第二章".length + 12, scroll)
        val lower = checkNotNull(result.createBookmark("b", next, displayOffset = scroll))
        assertEquals("丙丁戊己", lower.excerpt)
        assertEquals(TextSelection(1, 12, 16, "丙丁戊己"), result.bookmarkHighlight(next, lower))
        assertTrue(result.hasPageBookmark(next, listOf(lower)))
        val previous = checkNotNull(result.createBookmark("b", next))
        assertFalse(result.hasPageBookmark(next, listOf(previous), firstVisible = scroll))
        assertTrue(result.hasPageBookmark(next, listOf(lower), firstVisible = scroll))
        assertFalse(result.hasPageBookmark(next, listOf(previous), includeSelections = true, firstVisible = scroll))
        assertFalse(result.hasPageBookmark(first, listOf(lower)))
        assertNull(result.bookmarkHighlight(first, lower))
    }

    @Test
    fun `one selection spans a picture and two paragraphs with no extra offsets for newlines`() {
        val content = listOf(ContentElement.Paragraph("甲乙丙丁"), ContentElement.Image("i"), ContentElement.Paragraph("戊己庚辛"))
        val result = paginate(content = content)
        val selection = TextSelection(1, 1, 2, "乙丙丁\n戊己", 3)
        val mark = checkNotNull(result.createBookmark("b", result.page(), selection = selection))
        assertEquals(1, mark.charOffset)
        assertEquals(6, mark.endOffset)
        assertEquals(selection.text, mark.excerpt)
        assertEquals(selection, result.bookmarkHighlight(result.page(), mark))
        assertFalse(result.hasPageBookmark(result.page(), listOf(mark)))
        assertTrue(result.hasPageBookmark(result.page(), listOf(mark), includeSelections = true))
        val reflow = paginate(content = content, rows = 1)
        assertEquals(TextSelection(1, 1, 4, "乙丙丁"), reflow.bookmarkHighlight(reflow.page(), mark))
    }

    @Test
    fun `position uses original UTF16 offsets when a character shrinks and a hidden image separates words`() {
        val result = paginate(
            "月abCD",
            offsets = ChapterTextOffsets(listOf(ChapterTextOffsets.Change(0, 2, 0, 1))),
            imageSpaces = listOf(3),
        )
        val mark = checkNotNull(result.createBookmark("b", result.page(), selection = TextSelection(1, 1, 5, "abCD")))
        assertEquals(2, mark.charOffset)
        assertEquals(6, mark.endOffset)
        assertEquals("ab CD", mark.excerpt)
        assertEquals(TextSelection(1, 1, 5, "ab CD"), result.bookmarkHighlight(result.page(), mark))
    }

    @Test
    fun `page excerpt does not cut a surrogate pair`() {
        val source = "字".repeat(79) + "🌙后"
        val result = paginate(source, rows = 30)
        assertEquals("字".repeat(79), result.createBookmark("b", result.page())?.excerpt)
    }

    @Test
    fun `save only image pages that can be reached by character offset`() {
        val picture = ContentElement.Image("cover", isPageArtwork = true)
        val art = paginate(content = listOf(picture), rows = 1)
        val mark = checkNotNull(art.createBookmark("b", art.page()))
        assertEquals("图片页", mark.excerpt)
        assertTrue(art.hasPageBookmark(art.page(), listOf(mark)))
        assertNull(art.bookmarkHighlight(art.page(), mark))
        val middle = paginate(content = listOf(picture, ContentElement.Paragraph("下页")), rows = 1)
        assertNull(middle.createBookmark("b", middle.page()))
        assertEquals("下页", middle.createBookmark("b", middle.page(1))?.excerpt)
        val empty = paginate("")
        assertNull(empty.createBookmark("b", empty.page()))
    }

    @Test
    fun `moved chapter uses URL before title and keeps unresolvable bookmarks`() {
        val toc = listOf(
            TocItem(0, "旧名", chapterUrl = "a"),
            TocItem(1, "同址另一章", chapterUrl = "b"),
            TocItem(2, "第二章：渡口", chapterUrl = "b"),
            TocItem(3, "旧名", chapterUrl = "c"),
        )
        fun mark(url: String, title: String, index: Int = 0) = BookmarkEntity(
            bookId = "b", chapterIndex = index, chapterUrl = url, chapterTitle = title,
            charOffset = 8, endOffset = 9, excerpt = "水",
        )
        val marks = listOf(
            mark("c", "同址另一章"), mark("b", "第二章 渡口"), mark("missing", "第二章渡口"),
            mark("missing", "旧名"), mark("missing", "消失"), mark("", "未列出的本地章节", 4),
        )
        val resolved = resolveBookmarks(marks, toc, chapterCount = 5)
        assertEquals(listOf(3, 2, 2, -1, -1, 4), resolved.map { it.chapterIndex })
        assertEquals(marks.map { it.id }, resolved.map { it.id })
        assertEquals(0, marks[0].chapterIndex)
    }

    @Test
    fun `lookup uses nearest literal occurrence after a chapter update and never rewrites stored bookmark`() {
        val old = paginate("前".repeat(12) + "春水一涨")
        val mark = checkNotNull(old.createBookmark("b", old.page(), selection = TextSelection(1, 12, 16, "春水一涨")))
        val current = paginate("春水一涨" + "前".repeat(6) + "春水一涨")
        val moved = current.relocateBookmark(mark)
        assertTrue(old.acceptsBookmarkPosition(mark))
        assertFalse(current.acceptsBookmarkPosition(mark))
        assertTrue(current.acceptsBookmarkPosition(moved))
        assertEquals(12, mark.charOffset)
        assertEquals(10, moved.charOffset)
        assertEquals(14, moved.endOffset)
        assertEquals(mark.excerpt, current.bookmarkHighlight(current.page(), moved)?.text)
        assertEquals(mark, old.relocateBookmark(mark))
        assertEquals(mark, paginate("原句已被移除").relocateBookmark(mark))
    }

    // 每行 4 个 UTF-16 单元，用真实分页器装页并计算偏移。
    private fun paginate(
        text: String = "",
        title: String = "",
        displayTitle: String = title,
        rows: Int = 10,
        content: List<ContentElement> = listOf(ContentElement.Paragraph(text)),
        offsets: ChapterTextOffsets = ChapterTextOffsets.Identity,
        imageSpaces: List<Int> = emptyList(),
    ): Paginator.Result {
        val measure = object : TextMeasureFacade {
            override fun measureParagraph(text: String, style: ResolvedTextStyle, widthPx: Int) =
                object : MeasuredParagraph {
                    override val text = text
                    override val lineCount = (text.length + 3) / 4
                    override val renderHandle: Any? = null
                    override val inlineImageSpaceOffsets = imageSpaces
                    override fun lineStartOffset(line: Int) = line * 4
                    override fun lineEndOffset(line: Int) = minOf(text.length, (line + 1) * 4)
                    override fun lineTop(line: Int) = line * 20f
                    override fun lineBottom(line: Int) = (line + 1) * 20f
                    override fun offsetForPosition(x: Float, y: Float) = 0
                    override fun wordBoundary(offset: Int) = offset..offset
                }
        }
        val spec = LayoutSpec(
            viewportWidthPx = 100, viewportHeightPx = rows * 20,
            marginLeftPx = 0f, marginTopPx = 0f, marginRightPx = 0f, marginBottomPx = 0f,
            headerHeightPx = 0f, footerHeightPx = 0f, fontSizePx = 10f, lineHeightPx = 20f,
            paragraphSpacingPx = 0f, showImages = true,
        )
        return Paginator(measure).paginate(
            0, title, ChapterContent(content), spec, displayTitle = displayTitle, textOffsets = offsets,
            images = { ImageInfo.Sized(100, 100) },
        )
    }
}
