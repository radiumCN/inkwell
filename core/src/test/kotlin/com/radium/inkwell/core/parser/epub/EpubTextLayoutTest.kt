package com.radium.inkwell.core.parser.epub

import com.radium.inkwell.core.model.BookParagraphStyle
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.RubyAnnotation
import com.radium.inkwell.core.parser.html.HtmlToElements
import org.jsoup.Jsoup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EpubTextLayoutTest {
    private fun chapter(body: String, css: String? = null): ChapterContent {
        val file = kotlin.io.path.createTempFile(suffix = ".epub").toFile()
        try {
            EpubFixture.minimalEpub(file, firstChapterBody = body, stylesheet = css)
            return EpubParser().open(file).use { it.loadChapter(0) }
        } finally {
            file.delete()
        }
    }

    private val ChapterContent.rows get() = elements.filterIsInstance<ContentElement.Paragraph>()

    @Test
    fun `原文译文保留相对字号和组间距，注音和普通版正文一致`() {
        val css = """
            body { line-height: 1.5 }
            .verse { margin: 0 0 .9em; page-break-inside: avoid }
            .original { font-size: 145%; line-height: 2.1; letter-spacing: .04em; margin: 0 }
            .original rt { font-size: .4em; }
            .plain .original { line-height: 1.6 }
            .meaning { margin: 0 }
            .note { font-size: .95em }
        """.trimIndent()
        fun sample(plain: Boolean) = chapter("""
            <body class="${if (plain) "plain" else "ruby"}">
              <div class="verse"><p class="original">${if (plain) "春风" else "<ruby>春<rt>chūn</rt></ruby><ruby>风<rt>fēng</rt></ruby>"}。</p>
                <p class="meaning">春日的风。</p></div>
              <div class="verse"><p class="original">细雨。</p><p class="meaning">轻轻落雨。</p></div>
              <p class="note">一段评注。</p>
            </body>
        """.trimIndent(), css)
        val ruby = sample(false)
        val plain = sample(true)
        assertEquals(plain.rows.map { it.text }, ruby.rows.map { it.text })
        val first = ruby.rows.first()
        assertEquals("春风。", first.text)
        assertEquals(listOf(RubyAnnotation(0, 1, "chūn", .4f), RubyAnnotation(1, 2, "fēng", .4f)), first.ruby)
        val group = assertNotNull(first.bookStyle?.keepGroup)
        assertEquals(BookParagraphStyle(1.45f, 2.1f, .04f, 0f, 0f, group), first.bookStyle)
        assertEquals(BookParagraphStyle(1f, 1.5f, null, 0f, .9f, group), ruby.rows[1].bookStyle)
        assertNotEquals(group, ruby.rows[2].bookStyle?.keepGroup)
        assertEquals(ruby.rows[2].bookStyle?.keepGroup, ruby.rows[3].bookStyle?.keepGroup)
        assertEquals(BookParagraphStyle(.95f, 1.5f), ruby.rows.last().bookStyle)
        assertEquals(1.6f, plain.rows[0].bookStyle?.lineHeightEm)
        assertNull(plain.legacyElements)
        val old = ruby.legacyElements!!.first() as ContentElement.Paragraph
        assertEquals("春chūn风fēng。", old.text)
        assertEquals(listOf(1..4, 6..9), old.legacyRubyRanges)
        assertNull(old.bookStyle)
    }

    @Test
    fun `嵌套文字和回退括号按 UTF16 定位，图不占正文偏移`() {
        val book = chapter("""
            <body>
            <h2><ruby>风<rt>fēng</rt></ruby>起</h2>
            <p id="a">　　𠮷  X <img src="a.png"> <ruby><b>𠮷</b><rp>(</rp><rt id="r">jí</rt><rp>)</rp></ruby>、
              <ruby><span>春</span>风<rt>chūn fēng</rt></ruby> (text)
            　　<ruby>风<rt>fēng</rt></ruby>。</p>
            <p id="b">末段</p></body>
        """.trimIndent())
        val title = book.elements.first() as ContentElement.Heading
        assertEquals(ContentElement.Heading(2, "风起", listOf(RubyAnnotation(0, 1, "fēng"))), title)
        val row = book.rows.first()
        assertEquals("𠮷 X𠮷、 春风 (text)", row.text)
        assertEquals(listOf(RubyAnnotation(4, 6, "jí"), RubyAnnotation(8, 10, "chūn fēng")), row.ruby)
        assertEquals(4, row.inlineImages.single().offset)
        assertEquals(listOf(RubyAnnotation(0, 1, "fēng")), book.rows[1].ruby)
        assertEquals(1, book.anchors["a"])
        assertEquals(1, book.anchors["r"])
        assertEquals(3, book.anchors["b"])
        val legacy = assertNotNull(book.legacyElements)
        assertEquals(listOf(1..4), (legacy.first() as ContentElement.Heading).legacyRubyRanges)
        val old = legacy[1] as ContentElement.Paragraph
        assertEquals("𠮷 X𠮷(jí)、 春风chūn fēng (text)", old.text)
        assertEquals(listOf("(", "jí", ")", "chūn fēng"), old.legacyRubyRanges.map { old.text.substring(it) })
        assertEquals(row.text, old.legacyRubyRanges.reversed().fold(old.text) { s, range -> s.removeRange(range) })
    }

    @Test
    fun `含注音的表格转为段落时保留表题、行锚点和旧版字符流`() {
        val book = chapter("""
            <body><table><caption id="cap">节气</caption>
              <thead id="head"><tr><th>名称</th></tr></thead>
              <tbody><tr id="row"><td><ruby>春<rt>chūn</rt></ruby>分</td></tr></tbody>
            </table><p id="tail">下文</p></body>
        """.trimIndent())
        assertEquals(listOf("节气", "名称", "春分", "下文"), book.rows.map { it.text })
        assertTrue(book.rows.first().isTableCaption)
        assertEquals(listOf(RubyAnnotation(0, 1, "chūn")), book.rows[2].ruby)
        assertEquals(listOf(0, 1, 2, 3), listOf("cap", "head", "row", "tail").map(book.anchors::get))
        val old = assertNotNull(book.legacyElements).filterIsInstance<ContentElement.Paragraph>()
        assertEquals(listOf("名称", "春chūn分", "下文"), old.map { it.text })
        assertEquals(listOf(1..4), old[1].legacyRubyRanges)
    }

    @Test
    fun `一组多对，连续 rb，整词注音和空标注`() {
        val book = chapter("""
            <body><p><ruby>春<rt>chūn</rt>风<rt>fēng</rt></ruby></p>
            <p><ruby><rb>春</rb><rb>风</rb><rt>chūn</rt><rt>fēng</rt></ruby></p>
            <p><ruby><rb>春</rb><rb>风</rb><rt>chūn fēng</rt></ruby></p>
            <p><ruby><rt>保留</rt></ruby><ruby>原文<rt></rt></ruby>(foo)<rt>bar</rt></p></body>
        """.trimIndent())
        val pairs = listOf(RubyAnnotation(0, 1, "chūn"), RubyAnnotation(1, 2, "fēng"))
        assertEquals(pairs, book.rows[0].ruby)
        assertEquals(pairs, book.rows[1].ruby)
        assertEquals(listOf(RubyAnnotation(0, 2, "chūn fēng")), book.rows[2].ruby)
        assertEquals("保留原文(foo)bar", book.rows[3].text)
        assertTrue(book.rows[3].ruby.isEmpty())
    }

    @Test
    fun `限定书内样式层叠范围，标题脚本和外部资源不参与取值`() {
        val book = chapter("""
            <body><style>p{line-height:1.9} .lead { font-size:110% } </style>
            <div class="intro"><p class="lead" id="first" style="font-size: 1.2em; margin-top:.5em">前</p></div>
            <p class="lead" style="line-height:4; letter-spacing:80em; margin: 8em 0">后</p>
            <p style="font-size: 1px; margin-top:url(https://example.test/a)">末</p></body>
        """.trimIndent(), """
            @import url("https://example.test/bad");
            .intro > p { font-size: 120%; margin: 0.2em 0 .4em }
            #first { font-size: 1.5em !important; }
            p { line-height: 1.8; color: red; font-family: abc }
            p::before { font-size: 3em }
        """.trimIndent())
        assertEquals(BookParagraphStyle(1.5f, 1.9f, null, .75f, .6f), book.rows[0].bookStyle)
        assertEquals(BookParagraphStyle(1.1f, 3f, .5f, 4f, 4f), book.rows[1].bookStyle)
        assertEquals(BookParagraphStyle(lineHeightEm = 1.9f), book.rows[2].bookStyle)
    }

    @Test
    fun `跨选择器索引的声明顺序、重复属性与异常注释`() {
        val book = chapter("""
            <body><p class="last first">前</p>
            <p id="next" class="first">后</p></body>
        """.trimIndent(), """
            /* 颜色等非排版属性不改变字号 */ .first { font-size: 120% }
            .last { font-size: 140%; line-height: 1.7 !important; line-height: 1.1 }
            p#next { margin-top: 1em; margin: 0; }
            /* .first { font-size: 2em }
        """.trimIndent())
        assertEquals(BookParagraphStyle(1.4f, 1.7f), book.rows[0].bookStyle)
        assertEquals(BookParagraphStyle(1.2f, marginTopEm = 0f, marginBottomEm = 0f), book.rows[1].bookStyle)
    }

    @Test
    fun `连续读音中空注音占用对应的基字 多出的文字不丢失`() {
        val book = chapter("""
            <body><p><ruby><rb>立</rb><rb>春</rb><rt></rt><rt>chūn</rt></ruby></p>
            <p><ruby>春<rt>chūn</rt><rt>额外说明</rt></ruby>。</p></body>
        """.trimIndent())
        assertEquals("立春", book.rows[0].text)
        assertEquals(listOf(RubyAnnotation(1, 2, "chūn")), book.rows[0].ruby)
        assertEquals("春额外说明。", book.rows[1].text)
        assertEquals(listOf(RubyAnnotation(0, 1, "chūn")), book.rows[1].ruby)
        val old = assertNotNull(book.legacyElements)[1] as ContentElement.Paragraph
        assertEquals("春chūn额外说明。", old.text)
        assertEquals(listOf(1..4), old.legacyRubyRanges)
    }

    @Test
    fun `书内排版缩进与异常读音不应吞字`() {
        val book = chapter("""
            <body><p>看<ruby>
                春
                <rt>chūn</rt>
                风
                <rt>fēng</rt>
            </ruby>。</p>
            <p><ruby><rt>原</rt>文</ruby></p></body>
        """.trimIndent())
        assertEquals("看春风。", book.rows[0].text)
        assertEquals(listOf(RubyAnnotation(1, 2, "chūn"), RubyAnnotation(2, 3, "fēng")), book.rows[0].ruby)
        assertEquals("原文", book.rows[1].text)
    }

    @Test
    fun `无 EPUB 布局的 HTML 和 MOBI 转换不改变旧行为`() {
        val body = Jsoup.parse("<p style='font-size:145%'><ruby>春<rt>chūn</rt></ruby></p>").body()
        val converter = HtmlToElements()
        val old = listOf(ContentElement.Paragraph("春chūn"))
        assertEquals(old, converter.convert(body))
        assertEquals(ChapterContent(old), converter.convertBook(body))
    }
}
