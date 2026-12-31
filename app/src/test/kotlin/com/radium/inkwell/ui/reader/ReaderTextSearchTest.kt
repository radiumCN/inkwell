package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.reader.api.ReadPosition
import com.radium.inkwell.reader.paginate.PageSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReaderTextSearchTest {
    @Test fun incrementalSimplificationMatchesFullLayoutAndStopsAtTheLimit() {
        val content = ChapterContent(listOf(
            ContentElement.ListItem("𠀀", "·"),
            ContentElement.Divider,
            ContentElement.Quote("  後\n𠀀渡口  "),
            ContentElement.Paragraph("渡口"),
        ), legacyElements = listOf(ContentElement.Paragraph("𠀀後𠀀渡口渡口")))
        fun convert(value: String) = value.replace("𠀀", "一").replace("後", "后")
        val full = simplifyReaderChapter("第𠀀章", content, ::convert)
        val expected = readerTextMatches(full.content, 4, full.title, "渡口", 1)
        var scanned = 0
        val actual = readerTextMatches(content, 4, "第𠀀章", "渡口", 1, simplify = ::convert) { scanned++ }
        assertEquals(expected, actual)
        assertEquals(3, scanned)
    }

    @Test fun chineseAndMixedQueriesKeepTheOriginalOffsetsAndCaseRules() {
        assertFalse("渡口 42".readerNeedsCaseFolding())
        assertTrue("渡口 Ink".readerNeedsCaseFolding())
        val content = ChapterContent(listOf(ContentElement.Paragraph("𠀀渡口 42 渡口 42 渡口 Ink 渡口 ink")))
        val chinese = readerTextMatches(content, 0, "章", "渡口 42", 10)
        assertEquals(listOf(3, 9), chinese.map { it.position.charOffset })
        val mixed = readerTextMatches(content, 0, "", "渡口 INK", 10)
        assertEquals(listOf("渡口 Ink", "渡口 ink"), mixed.map { it.selection.text })
        val both = readerTextMatches(ChapterContent(listOf(ContentElement.Paragraph("後后後"))), 0, "", "後", 10, "后")
        assertEquals(listOf(0, 1, 2), both.map { it.selection.start })
    }

    @Test fun `summary distinguishes empty results from unread and uncached chapters`() {
        val empty = ReaderTextSearchState()
        assertEquals("仅查找已缓存的章节", empty.summary(wholeBook = true, isNetBook = true))
        assertEquals("查找整本书", empty.summary(wholeBook = true, isNetBook = false))
        val partial = empty.copy(total = 12, scanned = 12, missing = 2, failed = 1)
        assertEquals("0 处命中 · 已查 9 / 12 章 · 2 章未缓存 · 1 章读取失败", partial.summary(true, true))
        assertEquals("正文或目录已变化，请重新查找", partial.copy(invalidated = true).summary(true, true))
        val single = empty.copy(total = 1, scanned = 1, missing = 1)
        assertEquals("0 处命中 · 已查 0 / 1 章 · 本章未缓存", single.summary(false, true))
    }

    @Test fun `return to results follows the verified character after repagination`() {
        val match = readerTextMatches(ChapterContent(listOf(ContentElement.Paragraph("渡口"))), 4, "", "渡口", 1).single()
        val destination = ReaderTextSearchDestination(match, charOffset = 60, matchNumber = 1, totalMatches = 1)
        val oldPage = PageSpec(4, 2, emptyList(), 50, 75)
        assertTrue(destination.isOnPage(oldPage))
        assertFalse(destination.isOnPage(oldPage.copy(endCharOffset = 60)))
        assertTrue(destination.isOnPage(oldPage.copy(pageIndexInChapter = 3, startCharOffset = 60)))
        assertFalse(destination.isOnPage(oldPage.copy(chapterIndex = 5)))
        assertFalse(destination.isOnPage(null))
    }

    @Test fun `match offsets follow the reader stream across dividers and images`() {
        val content = ChapterContent(
            listOf(
                ContentElement.Paragraph("开头"),
                ContentElement.Image("illustration"),
                ContentElement.Divider,
                ContentElement.Heading(2, "小题"),
                ContentElement.Paragraph("前面 Ink，后面 ink"),
            ),
        )
        val match = readerTextMatches(content, 4, "标题", "INK", limit = 1).single()

        assertEquals(ReadPosition(4, 10), match.position)
        assertEquals(5, match.selection.elementIndex)
        assertEquals(3, match.selection.start)
        assertEquals("Ink", match.selection.text)
    }

    @Test fun `excerpt highlights the selected occurrence when the same word appears earlier`() {
        val content = ChapterContent(listOf(ContentElement.Paragraph("前".repeat(30) + "渡口与渡口")))
        val matches = readerTextMatches(content, 0, "", "渡口", limit = 2)
        val second = matches.last()

        assertEquals(33, second.selection.start)
        assertEquals(25, second.excerptMatchStart)
        assertEquals("渡口", second.excerpt.substring(second.excerptMatchStart))
        assertEquals("渡口与", second.excerpt.substring(second.excerptMatchStart - 3, second.excerptMatchStart))
    }
}
