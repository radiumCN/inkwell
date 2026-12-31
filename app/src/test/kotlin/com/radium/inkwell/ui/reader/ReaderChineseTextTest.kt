package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.core.source.Purifier
import com.radium.inkwell.core.source.PurifyRule
import com.radium.inkwell.reader.paginate.ChapterTextOffsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ReaderChineseTextTest {
    private fun simplifyZhu(text: String): String = text.replace(Regex("著(?!作)"), "着")

    @Test
    fun `search keeps contextual simplified text literal matches`() {
        val original = ChapterContent(listOf(ContentElement.Paragraph("著作 看著")))
        val text = simplifyReaderChapter("", original, ::simplifyZhu)
        val matches = readerTextMatches(text.content, 0, text.title, "著", limit = 10, simplifiedQuery = simplifyZhu("著"))
        assertEquals(listOf("著", "着"), matches.map { it.selection.text })
        val literal = readerTextMatches(text.content, 0, text.title, "着", limit = 10, simplifiedQuery = "着")
        assertEquals(listOf("着"), literal.map { it.selection.text })
    }

    @Test
    fun `selection deletion keeps other uses of the same original character`() {
        val original = ChapterContent(listOf(ContentElement.Paragraph("著作 看著")))
        val purifier = Purifier.lenient(listOf(PurifyRule("着", isRegex = false, matchSimplified = true)))
        val result = purifier.apply(original) { projectSimplifiedText(it, ::simplifyZhu) }
        assertEquals(listOf(ContentElement.Paragraph("著作 看")), result.elements)
    }

    @Test
    fun `projected regex replacements expand groups and preserve surrounding original text`() {
        val purifier = Purifier.strict(listOf(PurifyRule("(着)", "<\$1>", matchSimplified = true)))
        val result = purifier.apply("著作 看著 聽著") { projectSimplifiedText(it, ::simplifyZhu) }
        assertEquals("著作 看<着> 聽<着>", result)
    }

    @Test
    fun `a saved simplified rule matches original variants in other chapters and retains inline images`() {
        val image = ContentElement.Image("figure")
        val purifier = Purifier.lenient(listOf(PurifyRule("发现", "!", isRegex = false, matchSimplified = true)))
        val chapter = ChapterContent(
            listOf(
                ContentElement.Paragraph("𠮷發現 发现", listOf(InlineImage(4, image))),
                ContentElement.Paragraph("後記"),
            ),
            anchors = mapOf("epilogue" to 1),
        )
        val result = purifier.apply(chapter) { source ->
            projectSimplifiedText(source) { it.replace("𠮷", "吉").replace("發現", "发现").replace("後記", "后记") }
        }
        assertEquals(ContentElement.Paragraph("𠮷! !", listOf(InlineImage(3, image))), result.elements.first())
        assertEquals(ContentElement.Paragraph("後記"), result.elements.last())
        assertEquals(chapter.anchors, result.anchors)
        assertEquals("!", purifier.apply("發現") { projectSimplifiedText(it) { "发现" } })
        assertEquals("!", purifier.apply("发现") { projectSimplifiedText(it) { it } })
    }

    @Test
    fun `width changes in title and paragraphs preserve original positions and inline images`() {
        val image = ContentElement.Image("figure")
        val title = "𠮷章"
        val original = ChapterContent(
            listOf(
                ContentElement.Paragraph("甲𠮷乙", listOf(InlineImage(1, image), InlineImage(3, image))),
                ContentElement.Divider,
                ContentElement.Heading(2, "後記"),
            ),
            anchors = mapOf("epilogue" to 2),
        )

        val text = simplifyReaderChapter(title, original, { it.replace("𠮷", "吉").replace("後記", "后记") })
        val paragraph = text.content.elements.first() as ContentElement.Paragraph
        assertEquals("吉章", text.title)
        assertEquals("甲吉乙", paragraph.text)
        assertEquals(listOf(1, 2), paragraph.inlineImages.map { it.offset })
        assertEquals(ContentElement.Heading(2, "后记"), text.content.elements.last())
        assertEquals(original.anchors, text.content.anchors)
        for ((before, after) in listOf(0 to 0, 2 to 1, 3 to 2, 4 to 3, 6 to 4, 8 to 6, 10 to 8)) {
            assertEquals(after, text.offsets.toDisplay(before))
            assertEquals(before, text.offsets.toOriginal(after))
        }
        assertEquals(Int.MAX_VALUE, text.offsets.toDisplay(Int.MAX_VALUE))
        assertEquals(Int.MAX_VALUE, text.offsets.toOriginal(Int.MAX_VALUE))
    }

    @Test
    fun `search and speech share displayed offsets`() {
        val title = "後記"
        val original = ChapterContent(listOf(ContentElement.Paragraph("發現 发现 𠮷")))
        val text = simplifyReaderChapter(title, original, { it.replace("後記", "后记").replace("發現", "发现").replace("𠮷", "吉") })
        val matches = readerTextMatches(text.content, 0, text.title, "发现", limit = 10)
        val speech = speechChapter(0, text.title, text.content, text.offsets)

        assertEquals(listOf(2, 5), matches.map { it.position.charOffset })
        assertEquals(listOf("后记", "发现 发现 吉"), speech.paragraphs.map { it.spokenText })
        assertEquals(10, speech.textOffsets.toOriginal(9))
    }

    @Test
    fun `equal-width conversion shares identity offsets and detects compensating width changes`() {
        val original = ChapterContent(listOf(ContentElement.Paragraph("繁體")))
        val equalWidth = simplifyReaderChapter("", original, { it.replace("體", "体") })
        assertSame(ChapterTextOffsets.Identity, equalWidth.offsets)

        val paired = ChapterContent(listOf(ContentElement.Paragraph("𠮷中後")))
        val sameTotal = simplifyReaderChapter("", paired, { it.replace("𠮷", "吉").replace("後", "𠮷") })
        assertEquals(1, sameTotal.offsets.toDisplay(2))
        assertEquals(3, sameTotal.offsets.toOriginal(2))
        assertEquals(4, sameTotal.offsets.toOriginal(4))
    }

    @Test
    fun `code conversion keeps its language whitespace and reading offsets`() {
        val code = ContentElement.Code("    // 測試𠮷\n\n    return", language = "kotlin")
        val ending = ContentElement.Paragraph("后文")
        val chapter = ChapterContent(listOf(code, ending), anchors = mapOf("end" to 1))
        val converted = simplifyReaderChapter("章", chapter, {
            it.replace("測試", "测试").replace("𠮷", "吉")
        })
        val expected = code.copy(text = "    // 测试吉\n\n    return")

        assertEquals(listOf(expected, ending), converted.content.elements)
        assertEquals(chapter.anchors, converted.content.anchors)
        assertEquals(1 + expected.text.indexOf("return"), converted.offsets.toDisplay(1 + code.text.indexOf("return")))
        assertEquals(1 + code.text.length, converted.offsets.toOriginal(1 + expected.text.length))
    }
}
