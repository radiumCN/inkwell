package com.radium.inkwell.core.parser.epub

import com.radium.inkwell.core.model.BookParseException
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.core.model.charLength
import com.radium.inkwell.core.model.textOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.io.File

class EpubParserTest {

    private fun temp(): File =
        kotlin.io.path.createTempFile(suffix = ".epub").toFile().also { it.deleteOnExit() }

    @Test
    fun `parses metadata spine and ncx toc`() {
        val f = temp()
        EpubFixture.minimalEpub(f, chapterCount = 3)
        EpubParser().open(f).use { book ->
            assertEquals("测试之书", book.metadata.title)
            assertEquals("测试作者", book.metadata.author)
            assertEquals(3, book.chapters.size)
            assertEquals(3, book.toc.size)
            assertEquals("第2章 起承转合", book.toc[1].title)
            assertEquals(1, book.toc[1].chapterIndex)
        }
    }

    @Test
    fun `chapter content converts to paragraph flow`() {
        val f = temp()
        EpubFixture.minimalEpub(f)
        EpubParser().open(f).use { book ->
            val elements = book.loadChapter(0).elements
            val heading = elements.filterIsInstance<ContentElement.Heading>()
            val paras = elements.filterIsInstance<ContentElement.Paragraph>()
            assertEquals(1, heading.size)
            assertEquals(2, paras.size)
            assertTrue(paras[0].text.startsWith("这是第1章的第一段"))
            // 全角缩进被剥离，交给排版层
            assertTrue(!paras[0].text.startsWith("　"))
        }
    }

    @Test
    fun `formula images stay between their words and standalone illustrations remain blocks`() {
        val f = temp()
        EpubFixture.minimalEpub(f, withImages = true, firstChapterExtra = """
            <p id="formula">若 <span><img src="../images/a.png" alt="x"/></span> 和
            <img src="../images/b.jpg" alt="y"/> 相等。</p>
            <p>前文<img src="../images/a.png" style="display: block"/>后文</p>
        """.trimIndent())
        EpubParser().open(f).use { book ->
            val chapter = book.loadChapter(0)
            val paragraph = chapter.elements[chapter.anchors.getValue("formula")] as ContentElement.Paragraph
            assertEquals("若和相等。", paragraph.text)
            assertEquals(5, paragraph.charLength)
            val x = ContentElement.Image("OEBPS/images/a.png", "x")
            val y = ContentElement.Image("OEBPS/images/b.jpg", "y")
            assertEquals(listOf(InlineImage(1, x, true, true), InlineImage(2, y, true, true)), paragraph.inlineImages)
            assertEquals(3, chapter.elements.filterIsInstance<ContentElement.Image>().size)
            assertEquals("PNG-A", book.loadResource(x.resourceId)?.data?.decodeToString())
            assertEquals("PNG", book.readResource(x.resourceId.uppercase(), {}) { it.readNBytes(3).decodeToString() })
            assertNull(book.readResource("OEBPS/missing.png", {}) { it.read() })
            assertEquals("PNG-A", book.readResource("data:image/png;base64,UE5HLUE=", {}) { it.readBytes().decodeToString() })
        }
    }

    @Test
    fun `linked stylesheet keeps captioned illustrations at block size`() {
        val f = temp()
        EpubFixture.minimalEpub(
            f,
            withImages = true,
            stylesheet = """@charset "UTF-8"; p > .illustration, .diagram { width: 100%; display: block; }""",
            firstChapterExtra = """
                <p id="map"><img class="illustration" src="../images/b.jpg" alt="地图"/>地图图注</p>
                <p id="formula">令 <img class="formula" src="../images/a.png" alt="x"/> 为常数。</p>
            """.trimIndent(),
        )
        EpubParser().open(f).use { book ->
            val chapter = book.loadChapter(0)
            val imageIndex = chapter.anchors.getValue("map")
            assertEquals(ContentElement.Image("OEBPS/images/b.jpg", "地图"), chapter.elements[imageIndex])
            assertEquals(ContentElement.Paragraph("地图图注"), chapter.elements[imageIndex + 1])
            val formula = chapter.elements[chapter.anchors.getValue("formula")] as ContentElement.Paragraph
            assertEquals("x", formula.inlineImages.single().image.alt)
        }
    }

    @Test
    fun `an empty introduction uses the body background relative to the linked stylesheet`() {
        val f = temp()
        EpubFixture.minimalEpub(
            f,
            withImages = true,
            firstChapterBody = """<body class="intro"><h2 id="intro" style="display:none" title="内容介绍"></h2><p>&#160;</p></body>""",
            stylesheet = """
                body.intro { background-image: url(../images/a.png); }
                body.intro { background-image: url('../images/b.jpg'); }
                body { background: none; }
            """.trimIndent(),
        )
        EpubParser().open(f).use { book ->
            val image = ContentElement.Image("OEBPS/images/b.jpg", isPageArtwork = true)
            val chapter = book.loadChapter(0)
            assertEquals(listOf(image), chapter.elements)
            assertEquals(0, chapter.anchors["intro"])
            assertEquals("JPG-B", book.loadResource(image.resourceId)?.data?.decodeToString())
        }
    }

    @Test
    fun `inline backgrounds can supply empty pages while readable chapters keep their content`() {
        val f = temp()
        EpubFixture.minimalEpub(
            f,
            withImages = true,
            firstChapterBody = """<body style="background: center / cover no-repeat url('../images/b.jpg')"><p> </p></body>""",
            stylesheet = """body { background-image: url(../images/a.png); }""",
        )
        EpubParser().open(f).use { book ->
            assertEquals(listOf(ContentElement.Image("OEBPS/images/b.jpg", isPageArtwork = true)), book.loadChapter(0).elements)
            val prose = book.loadChapter(1).elements
            assertTrue(prose.any { it is ContentElement.Paragraph })
            assertTrue(prose.none { it is ContentElement.Image })
        }
    }

    @Test
    fun `a reset or an unpackaged background leaves the empty chapter unchanged`() {
        for (background in listOf("none", "url(../images/missing.png)", "url(https://example.com/intro.jpg)")) {
            val f = temp()
            EpubFixture.minimalEpub(
                f,
                withImages = true,
                firstChapterBody = """<body style="background-image: $background"></body>""",
                stylesheet = """body { background-image: url(../images/a.png); }""",
            )
            EpubParser().open(f).use { book -> assertTrue(book.loadChapter(0).elements.isEmpty(), background) }
        }
    }

    @Test
    fun `epub3 nav takes priority over ncx`() {
        val f = temp()
        EpubFixture.minimalEpub(f, withNav = true)
        EpubParser().open(f).use { book ->
            assertEquals("Nav第1章", book.toc[0].title)
        }
    }

    /** landmarks / page-list 排在目录前面时，取的仍是 epub:type="toc" 那个 nav，而不是文档里第一个 */
    @Test
    fun `nav toc is picked by type, not document order`() {
        val f = temp()
        EpubFixture.minimalEpub(f, withNav = true, navExtrasFirst = true)
        EpubParser().open(f).use { book ->
            assertEquals(listOf("Nav第1章", "Nav第2章", "Nav第3章"), book.toc.map { it.title })
        }
    }

    @Test
    fun `href case mismatch is tolerated`() {
        val f = temp()
        EpubFixture.minimalEpub(f, hrefCaseMismatch = true)
        EpubParser().open(f).use { book ->
            val paras = book.loadChapter(0).elements.filterIsInstance<ContentElement.Paragraph>()
            assertTrue(paras.isNotEmpty())
        }
    }

    @Test
    fun `drm epub is rejected`() {
        val f = temp()
        EpubFixture.minimalEpub(f, withEncryption = true)
        assertFailsWith<BookParseException.DrmProtected> { EpubParser().open(f) }
    }

    @Test
    fun `真加密算法照样拒绝`() {
        val f = temp()
        EpubFixture.minimalEpub(
            f, withEncryption = true,
            encryptionAlgorithm = "http://www.w3.org/2001/04/xmlenc#aes128-cbc",
        )
        assertFailsWith<BookParseException.DrmProtected> { EpubParser().open(f) }
    }

    /** 字体混淆只动嵌入字体、正文是明文 —— 出版社书、Sigil 导出常带，不能当 DRM 拒掉 */
    @Test
    fun `只做了字体混淆的书能打开`() {
        for (algorithm in listOf("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC")) {
            val f = temp()
            EpubFixture.minimalEpub(f, withEncryption = true, encryptionAlgorithm = algorithm)
            EpubParser().open(f).use { book ->
                assertEquals(3, book.chapters.size)
            }
        }
    }

    /** 目录项全带锚点时，章节标题仍取目录标题，而不是从书名一路沿用下去 */
    @Test
    fun `目录项带锚点时章节标题仍取目录`() {
        val f = temp()
        EpubFixture.minimalEpub(f, ncxAnchors = true)
        EpubParser().open(f).use { book ->
            assertEquals("c2", book.toc[1].anchor)
            assertEquals(0, book.loadChapter(1).anchors["c2"])
            assertEquals(
                listOf("第1章 起承转合", "第2章 起承转合", "第3章 起承转合"),
                book.chapters.map { it.title },
            )
        }
    }

    @Test
    fun `sniff rejects non zip`() {
        val f = temp()
        f.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        assertTrue(!EpubParser().sniff(f))
    }

    /** href 是 URI：`+` 是字面加号（空格才写 %20）。按表单解码会把它解成空格，章节就找不到了 */
    @Test
    fun `href 里的加号不被解成空格`() {
        assertEquals("OEBPS/Text/chapter+1.xhtml", resolvePath("OEBPS/Text", "chapter+1.xhtml"))
        assertEquals("OEBPS/Text/a b.xhtml", resolvePath("OEBPS/Text", "a%20b.xhtml"))
    }

    /**
     * 插图照收（阅读页显示不显示是阅读设置的事）：地址按本章文件换成包内路径，loadResource 认得它。
     * svg 包着的整页插画（xlink:href）也收；图夹在两段之间，顺序不乱
     */
    @Test
    fun `插图按包内路径收进正文，读得出字节`() {
        val f = temp()
        EpubFixture.minimalEpub(f, withImages = true)
        EpubParser().open(f).use { book ->
            val elements = book.loadChapter(0).elements
            val images = elements.filterIsInstance<ContentElement.Image>()
            assertEquals(
                listOf(ContentElement.Image("OEBPS/images/a.png", "插图"), ContentElement.Image("OEBPS/images/b.jpg")),
                images,
            )
            val first = elements.indexOfFirst { it is ContentElement.Image }
            assertTrue(elements[first - 1] is ContentElement.Paragraph)
            assertTrue(elements.last() is ContentElement.Paragraph)
            assertEquals("PNG-A", String(book.loadResource(images[0].resourceId)!!.data))
            assertEquals("JPG-B", String(book.loadResource(images[1].resourceId)!!.data))
        }
    }

    @Test
    fun `keeps text table rows and preformatted code in a chapter`() {
        val f = temp()
        EpubFixture.minimalEpub(f, firstChapterExtra = """
            <p>表前</p>
            <table id="rules">
              <tr><th>规则</th><th>egg</th><th>Go</th></tr>
              <tr id="shadow"><td>遮蔽</td><td><span id="error">禁止</span><br/>(E106)</td><td>允许</td></tr>
              <tr><td colspan="2">类型转换</td><td></td></tr>
            </table>
            <pre id="example"><code class="language-egg">fn main() {
                const x = 1

                if (x &gt; 0) { }
            }</code></pre>
            <p>代码后</p>
        """.trimIndent())
        EpubParser().open(f).use { book ->
            val chapter = book.loadChapter(0)
            val start = chapter.anchors.getValue("rules")
            assertEquals(listOf(
                ContentElement.TableCell("规则", 0, 3, isHeader = true, startsTable = true),
                ContentElement.TableCell("egg", 1, 3, isHeader = true),
                ContentElement.TableCell("Go", 2, 3, isHeader = true),
                ContentElement.TableCell("遮蔽", 0, 3),
                ContentElement.TableCell("禁止\n(E106)", 1, 3),
                ContentElement.TableCell("允许", 2, 3),
                ContentElement.TableCell("类型转换", 0, 3, columnSpan = 2),
                ContentElement.TableCell("", 2, 3),
            ), chapter.elements.filterIsInstance<ContentElement.TableCell>())
            assertEquals(start + 3, chapter.anchors["shadow"])
            assertEquals(start + 4, chapter.anchors["error"])
            val codeIndex = chapter.anchors.getValue("example")
            assertEquals(
                ContentElement.Code("fn main() {\n    const x = 1\n\n    if (x > 0) { }\n}", "egg"),
                chapter.elements[codeIndex],
            )
            assertEquals(ContentElement.Paragraph("表前"), chapter.elements[start - 1])
            assertEquals(ContentElement.Paragraph("代码后"), chapter.elements[codeIndex + 1])
            val legacy = checkNotNull(chapter.legacyElements).drop(start).dropLast(1)
            assertEquals(listOf(
                "规则", "egg", "Go", "遮蔽", "禁止", "(E106)", "允许", "类型转换",
                "fn main() { const x = 1 if (x > 0) { } }", "代码后",
            ), legacy.map { it.textOrNull })
        }
    }

    @Test
    fun `preserves blank code lines represented by block elements`() {
        val f = temp()
        EpubFixture.minimalEpub(f, firstChapterExtra =
            """<pre><code><div></div><div>first()</div><div></div><div><br/></div><div>last()</div><div></div></code></pre>""",
        )
        EpubParser().open(f).use { book ->
            val code = book.loadChapter(0).elements.filterIsInstance<ContentElement.Code>().single()
            assertEquals("\nfirst()\n\n\nlast()\n\n", code.text)
        }
    }

    @Test
    fun `marks consecutive tables separately and preserves non-renderable code as text`() {
        val f = temp()
        EpubFixture.minimalEpub(f, firstChapterExtra = """
            <table><tr><th>规则</th><th>结果</th></tr><tr><td>类型</td><td>通过</td></tr></table>
            <table><tr><th>选项</th><th>范围</th></tr></table>
            <pre id="line"><code><span class="lineno">7</span></code></pre>
        """.trimIndent())
        EpubParser().open(f).use { book ->
            val chapter = book.loadChapter(0)
            val cells = chapter.elements.filterIsInstance<ContentElement.TableCell>()
            assertEquals(listOf("规则", "选项"), cells.filter { it.startsTable }.map { it.text })
            assertEquals(ContentElement.Paragraph("7"), chapter.elements[chapter.anchors.getValue("line")])
        }
    }

    @Test
    fun `keeps separate EPUB destinations within table cells and explicitly broken code`() {
        val f = temp()
        EpubFixture.minimalEpub(f, firstChapterExtra = """
            <table><tr><th>选项</th><th>值</th></tr>
              <tr><td><p>参数</p><p id="table-target">参数详情</p></td><td>默认值</td></tr>
            </table>
            <pre><code>first line<br/><span id="code-target">second line</span></code></pre>
        """.trimIndent())
        EpubParser().open(f).use { book ->
            val chapter = book.loadChapter(0)
            assertEquals(ContentElement.Paragraph("参数详情"), chapter.elements[chapter.anchors.getValue("table-target")])
            assertEquals(ContentElement.Paragraph("second line"), chapter.elements[chapter.anchors.getValue("code-target")])
            assertNull(chapter.legacyElements)
        }
    }

    @Test
    fun `keeps novel poetry and layout tables in the paragraph flow`() {
        val f = temp()
        EpubFixture.minimalEpub(f, withImages = true, firstChapterExtra = """
            <pre id="letter">Dear Alice,
                Yours truly.</pre>
            <table id="contents"><tr><td>第一章</td><td>从前</td></tr></table>
            <table border="1"><tr><td>出版附注</td></tr></table>
            <pre><code>图前<img src="../images/a.png" alt="插图"/>图后</code></pre>
        """.trimIndent())
        EpubParser().open(f).use { book ->
            val chapter = book.loadChapter(0)
            assertNull(chapter.legacyElements)
            assertEquals(ContentElement.Paragraph("Dear Alice, Yours truly."), chapter.elements[chapter.anchors.getValue("letter")])
            val contents = chapter.anchors.getValue("contents")
            assertEquals(ContentElement.Paragraph("第一章"), chapter.elements[contents])
            assertEquals(ContentElement.Paragraph("从前"), chapter.elements[contents + 1])
            assertEquals(ContentElement.Paragraph("出版附注"), chapter.elements[contents + 2])
            val image = InlineImage(2, ContentElement.Image("OEBPS/images/a.png", "插图"))
            assertEquals(ContentElement.Paragraph("图前图后", listOf(image)), chapter.elements[contents + 3])
        }
    }

    @Test
    fun `内嵌图片以及表格中的图片保留顺序和资源`() {
        val f = temp()
        EpubFixture.minimalEpub(f, withImages = true, firstChapterExtra = """
            <p>表前</p><table><tr><td><p>单元格前</p>
            <img src="data:image/png;base64,UE5HLURBVEE="/>
            <img src="../images/a.png#fragment"/><p>单元格后</p></td></tr></table><p>表后</p>
        """)
        EpubParser().open(f).use { book ->
            val elements = book.loadChapter(0).elements
            val embedded = elements.filterIsInstance<ContentElement.Image>().first { it.resourceId.startsWith("data:") }
            assertEquals("PNG-DATA", String(book.loadResource(embedded.resourceId)!!.data))
            val position = elements.indexOf(embedded)
            assertEquals(ContentElement.Paragraph("单元格前"), elements[position - 1])
            assertEquals("PNG-A", String(book.loadResource((elements[position + 1] as ContentElement.Image).resourceId)!!.data))
            assertEquals(ContentElement.Paragraph("单元格后"), elements[position + 2])
            assertEquals(ContentElement.Paragraph("表后"), elements[position + 3])
        }
    }

    @Test
    fun `空的EPUB3目录回退NCX`() {
        val f = temp()
        EpubFixture.minimalEpub(f, withNav = true, emptyNav = true)
        EpubParser().open(f).use { book ->
            assertEquals("第1章 起承转合", book.toc.first().title)
            assertEquals(3, book.toc.size)
        }
    }

    @Test
    fun `内嵌图片容错及百分号编码`() {
        assertEquals("PNG+", String(decodeImageDataUri("data:image/png,%50%4E%47+")!!.data))
        assertEquals(null, decodeImageDataUri("data:image/png;base64,!!invalid!!"))
        assertEquals(null, decodeImageDataUri("data:text/html;base64,UE5H"))
        assertEquals(null, decodeImageDataUri("data:image/png,%broken"))
    }
}
