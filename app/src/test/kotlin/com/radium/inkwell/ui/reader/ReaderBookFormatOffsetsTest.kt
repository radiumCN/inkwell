package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.textOrNull
import com.radium.inkwell.core.parser.epub.EpubParser
import com.radium.inkwell.core.source.Purifier
import com.radium.inkwell.core.source.PurifyRule
import com.radium.inkwell.data.source.IcuChineseConverter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempFile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderBookFormatOffsetsTest {
    @Test
    fun `ruby positions return to base characters and the following paragraph still round trips`() {
        val title = "第一章"
        val sentence = "<ruby>春<rt>chūn</rt></ruby><ruby>𠀀<rt>xī</rt></ruby>"
        val content = epubChapter(title, "<h2>$sentence</h2><p>${sentence.repeat(160)}</p><p>译文</p>")
        val offsets = bookFormatOffsets(title, content)
        val plain = "春𠀀"
        val legacy = "春chūn𠀀xī"
        assertEquals(plain.repeat(161) + "译文", content.elements.joinToString("") { it.textOrNull.orEmpty() })
        repeat(161) { index ->
            val old = title.length + index * legacy.length
            val now = title.length + index * plain.length
            assertEquals(now, offsets.toDisplay(old + 2))
            assertEquals(now + 1, offsets.toDisplay(old + legacy.lastIndex))
            assertEquals(old, offsets.toOriginal(now))
            assertEquals(old + 5, offsets.toOriginal(now + 1))
        }
        val end = title.length + 161 * legacy.length
        assertEquals(title.length + 161 * plain.length, offsets.toDisplay(end))
        assertEquals(end + 2, offsets.toOriginal(offsets.toDisplay(end + 2)))
        assertEquals(Int.MAX_VALUE, offsets.toOriginal(Int.MAX_VALUE))
    }

    @Test
    fun `simplification and purification move readings along with the retained base`() {
        val title = "短句"
        val text = "删𠀀<ruby>春<rt>chūn</rt></ruby><ruby>风<rt>fēng</rt></ruby>"
        val content = epubChapter(title, "<h2>$text</h2><p style='font-size:1.4em'>$text</p><p>译文</p>")
        for (rule in listOf(PurifyRule("删", "", isRegex = false), PurifyRule("(?s)删", ""))) {
            val cleaned = Purifier.strict(listOf(rule)).apply(content)
            val result = simplifyReaderChapter(title, cleaned, { it.replace("𠀀", "甲") })
            val heading = result.content.elements.first() as ContentElement.Heading
            val p = result.content.elements[1] as ContentElement.Paragraph
            assertEquals("甲春风", p.text)
            assertEquals(listOf("春", "风"), p.ruby.map { p.text.substring(it.start, it.endExclusive) })
            assertEquals(heading.ruby, p.ruby)
            assertEquals(1.4f, p.bookStyle?.fontScale)
            val end = title.length + "𠀀春chūn风fēng".length * 2
            assertEquals(title.length + 6, result.offsets.toDisplay(end))
            assertEquals(end, result.offsets.toOriginal(title.length + 6))
        }
    }

    @Test
    fun `numbered short code lines keep their legacy offsets`() {
        val title = "示例"
        val raw = numberedChapter(title)
        val cleaned = Purifier.strict(listOf(PurifyRule("pass", "return", isRegex = false))).apply(raw)
        assertShortCodeOffsets(title, raw, "pass", 100)
        assertShortCodeOffsets(title, cleaned, "return", 100)
    }

    @Test
    fun `partial line number purification keeps legacy offsets`() {
        val title = "示例"
        val rule = PurifyRule("""(?<!\S)\d{2,}(?=pass)""", "")
        val book = numberedChapter(title)
        for (rules in listOf(listOf(rule), listOf(rule, PurifyRule("(?s)不存在的附注", "")))) {
            val cleaned = Purifier.strict(rules).apply(book)
            assertShortCodeOffsets(title, cleaned, "pass", 9)
        }
    }

    @Test
    fun `adjacent short table captions do not absorb saved positions in cells`() {
        val title = "示例"
        val chapter = epubChapter(title, """
            <table><caption>表一</caption><tr><td>东南</td><td>西北</td></tr></table>
            <table><caption>表二</caption><tr><td>上下</td><td>左右</td></tr></table>
        """.trimIndent())
        val original = "东南西北上下左右"
        val display = "表一东南西北表二上下左右"
        val cleaned = Purifier.strict(listOf(PurifyRule("(?s)不存在的附注", ""))).apply(chapter)

        for (content in listOf(chapter, cleaned)) {
            val offsets = bookFormatOffsets(title, content)
            assertEquals(original, checkNotNull(content.legacyElements).joinToString("") { it.textOrNull.orEmpty() })
            assertEquals(display, content.elements.joinToString("") { it.textOrNull.orEmpty() })
            for ((index, char) in original.withIndex()) {
                val saved = title.length + index
                val rendered = title.length + display.indexOf(char)
                assertEquals(char.toString(), rendered, offsets.toDisplay(saved))
                assertEquals(char.toString(), saved, offsets.toOriginal(rendered))
            }
        }
    }

    @Test
    fun `captured code is not removed from saved offsets when a rule strips its line number`() {
        val title = "示例"
        val chapter = epubChapter(title, """<pre><code><span class="lineno">1</span>print</code></pre>""")
        val replace = PurifyRule("""^\d+(print)$""", "\$1")
        val named = PurifyRule("""^\d+(?<code>print)$""", "\${code}")
        for (rules in listOf(listOf(replace), listOf(named, PurifyRule("(?s)不存在", "")))) {
            val cleaned = Purifier.strict(rules).apply(chapter)
            val legacyCode = checkNotNull(cleaned.legacyElements).single() as ContentElement.Paragraph
            assertEquals("print", legacyCode.text)
            assertEquals(emptyList<IntRange>(), legacyCode.legacyLineNumbers)
            assertEquals("print", cleaned.elements.single().textOrNull)

            val offsets = bookFormatOffsets(title, cleaned)
            for (index in 0..legacyCode.text.length) {
                val offset = title.length + index
                assertEquals(offset, offsets.toDisplay(offset))
                assertEquals(offset, offsets.toOriginal(offset))
            }
        }

        val retained = Purifier.strict(listOf(PurifyRule("""^(\d+)(print)$""", "\$1\$2"))).apply(chapter)
        assertEquals(listOf(0..0), (checkNotNull(retained.legacyElements).single() as ContentElement.Paragraph).legacyLineNumbers)
        assertEquals(title.length + 3, bookFormatOffsets(title, retained).toOriginal(title.length + 2))
    }

    private fun numberedChapter(title: String): ChapterContent {
        val numbered = (1..100).joinToString("\n") { """<span class="lineno">$it</span>pass""" }
        return epubChapter(title, "<p>前文</p><pre><code>$numbered</code></pre><p>回到正文。</p>")
    }

    private fun epubChapter(title: String, body: String): ChapterContent {
        val input = createTempFile(suffix = ".epub").toFile()
        return try {
            val entries = mapOf(
                "mimetype" to "application/epub+zip",
                "META-INF/container.xml" to """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                    <rootfiles><rootfile full-path="book.opf"/></rootfiles></container>""",
                "book.opf" to """<package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                    <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>$title</dc:title></metadata>
                    <manifest><item id="ch" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest>
                    <spine><itemref idref="ch"/></spine></package>""",
                "chapter.xhtml" to "<html><body>$body</body></html>",
            )
            ZipOutputStream(input.outputStream()).use { zip ->
                for ((name, text) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
            }
            EpubParser().open(input).use { it.loadChapter(0) }
        } finally {
            input.delete()
        }
    }

    private fun assertShortCodeOffsets(title: String, chapter: ChapterContent, token: String, numberedLines: Int) {
        val original = title + checkNotNull(chapter.legacyElements).joinToString("") { it.textOrNull.orEmpty() }
        val display = title + chapter.elements.joinToString("") { it.textOrNull.orEmpty() }
        val legacyLines = Regex("""(\d*)$token""").findAll(original).toList()
        val displayLines = Regex(token).findAll(display).toList()
        assertEquals(100, legacyLines.size)
        assertEquals(100, displayLines.size)
        assertEquals(numberedLines, legacyLines.count { it.groupValues[1].isNotEmpty() })
        val offsets = bookFormatOffsets(title, chapter)
        for ((index, legacyLine) in legacyLines.withIndex()) {
            val saved = legacyLine.range.first + legacyLine.groupValues[1].length + 1
            val rendered = displayLines[index].range.first + 1
            assertEquals("line ${index + 1} ($token)", rendered, offsets.toDisplay(saved))
            assertEquals("line ${index + 1} ($token)", saved, offsets.toOriginal(rendered))
        }
        assertEquals(display.indexOf("回到正文"), offsets.toDisplay(original.indexOf("回到正文")))
        assertEquals(original.indexOf("回到正文"), offsets.toOriginal(display.indexOf("回到正文")))
    }

    @Test
    fun `reopens saved offsets within a table and code and after both`() = runTest {
        val title = "第一章"
        val code = "fn main() {\n    const x = 1\n\n    return x\n}"
        val legacyCode = "fn main() { const x = 1 return x }"
        val table = "类型\n转换"
        val ending = ContentElement.Paragraph("回到正文。")
        val heading = ContentElement.Heading(2, title)
        val noise = ContentElement.Paragraph("章首附注")
        val raw = ChapterContent(
            listOf(noise, heading, ContentElement.TableCell(table, 0, 1), ContentElement.Code(code), ending),
            anchors = mapOf("end" to 4),
            legacyElements = listOf(noise, heading, ContentElement.Paragraph("类型"), ContentElement.Paragraph("转换"),
                ContentElement.Paragraph(legacyCode), ending),
        )
        val purifier = Purifier.strict(listOf(PurifyRule(noise.text, isRegex = false)))
        val prepared = prepareReaderChapter(purifier.apply(raw), title, "样书")
        val text = readerChapterText(title, prepared, simplify = false, IcuChineseConverter())
        val legacy = title + "类型转换" + legacyCode + ending.text
        val display = title + table + code + ending.text

        for (target in listOf("转换", "const", "return", ending.text)) {
            val saved = legacy.indexOf(target)
            val rendered = display.indexOf(target)
            assertEquals(target, rendered, text.offsets.toDisplay(saved))
            assertEquals(target, saved, text.offsets.toOriginal(rendered))
        }
        assertEquals(2, text.content.anchors["end"])
        assertEquals(legacy.length, text.offsets.toOriginal(display.length))
        assertEquals(Int.MAX_VALUE, text.offsets.toDisplay(Int.MAX_VALUE))
    }

    @Test
    fun `an added caption and simplified characters still resolve saved reading offsets`() {
        val title = "𠮷章"
        val caption = "表一．运行结果"
        val cell = "測試𠮷\n轉換結果很長"
        val ending = "下一節的正文用來校對位置。"
        val content = ChapterContent(
            listOf(ContentElement.Paragraph(caption), ContentElement.TableCell(cell, 0, 1), ContentElement.Paragraph(ending)),
            legacyElements = listOf(ContentElement.Paragraph("測試𠮷"), ContentElement.Paragraph("轉換結果很長"), ContentElement.Paragraph(ending)),
        )
        val text = simplifyReaderChapter(title, content, {
            it.replace("𠮷", "吉").replace("測試", "测试").replace("轉換", "转换").replace("節", "节")
        })
        val legacy = title + "測試𠮷轉換結果很長" + ending
        val expected = text.title + caption + "测试吉\n转换結果很長" + ending.replace("節", "节")
        val speech = speechChapter(0, text.title, text.content, text.offsets)
        val match = readerTextMatches(text.content, 0, text.title, "转换", limit = 1).single()

        assertEquals(expected.indexOf("测试"), text.offsets.toDisplay(legacy.indexOf("測試")))
        assertEquals(expected.indexOf("转换"), text.offsets.toDisplay(legacy.indexOf("轉換")))
        assertEquals(legacy.indexOf("轉換"), text.offsets.toOriginal(match.position.charOffset))
        assertEquals(legacy.indexOf(ending), speech.textOffsets.toOriginal(speech.paragraphs.last().offset))
    }
}
