package com.radium.inkwell.core.parser.epub

import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.LinkTarget
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EpubRichFeaturesTest {

    @Test
    fun `CssColor parses hex rgb hsl named colors and identifies default black`() {
        assertEquals(0xFFFF0000.toInt(), CssColor.parse("red"))
        assertEquals(0xFFB42318.toInt(), CssColor.parse("#b42318"))
        assertEquals(0xFF112233.toInt(), CssColor.parse("#123"))
        assertEquals(0xFF1D55A6.toInt(), CssColor.parse("rgb(29, 85, 166)"))
        assertEquals(0xFF008000.toInt(), CssColor.parse("hsl(120, 100%, 25%)"))
        assertNull(CssColor.parse("inherit"))
        assertNull(CssColor.parse("transparent"))

        assertTrue(CssColor.isDefaultDocumentBlack(0xFF000000.toInt()))
        assertTrue(CssColor.isDefaultDocumentBlack(0xFF333333.toInt()))
        assertFalse(CssColor.isDefaultDocumentBlack(0xFF777777.toInt()))
        assertFalse(CssColor.isDefaultDocumentBlack(0xFFB42318.toInt()))
    }

    @Test
    fun `EPUB parses CSS text colors, internal TOC links, and EPUB3 plus Duokan footnotes`() {
        val epub = buildTestEpub(
            mapOf(
                "OEBPS/style.css" to """
                    body { color: #000000; }
                    p { color: #222222; }
                    .red { color: #B42318; }
                    .note-gray { color: #777777; }
                    .hidden-note { display: none; }
                """.trimIndent(),
                "OEBPS/toc.xhtml" to """
                    <html><head><link rel="stylesheet" href="style.css"/></head><body>
                      <h1>目录</h1>
                      <p><a href="ch1.xhtml#sec2">跳转到第一章第二节</a></p>
                      <p><a href="https://example.com/guide">外部指南</a></p>
                    </body></html>
                """.trimIndent(),
                "OEBPS/ch1.xhtml" to """
                    <html xmlns:epub="http://www.idpf.org/2007/ops"><head><link rel="stylesheet" href="style.css"/></head><body>
                      <p>普通正文保留默认墨色，这里有<span class="red">朱砂点注</span>和<span style="color: rgb(29, 85, 166)">靛青抄录</span>。</p>
                      <p class="note-gray">编者按次要灰字。</p>
                      <p id="sec2">船过古闸时见到牮桩<a epub:type="noteref" href="#fn1">①</a>，还有跨页注释<a epub:type="noteref" href="notes.xhtml#ext1">[2]</a>。</p>
                      <aside epub:type="footnote" id="fn1"><p>牮桩：江南水乡沿河护岸系缆的石桩。<a href="#sec2">↩</a></p></aside>
                    </body></html>
                """.trimIndent(),
                "OEBPS/notes.xhtml" to """
                    <html><body>
                      <div id="ext1"><p>这是存放在独立尾注文件中的跨文件注释。</p></div>
                    </body></html>
                """.trimIndent(),
            ),
        )
        try {
            EpubParser().open(epub).use { handle ->
                // 目录页内链 + 外链
                val tocChapter = handle.loadChapter(0)
                val tocParas = tocChapter.elements.filterIsInstance<ContentElement.Paragraph>()
                val internalLink = tocParas[0].links.single()
                assertEquals(LinkTarget.Internal(1, "sec2"), internalLink.target)
                val externalLink = tocParas[1].links.single()
                assertEquals(LinkTarget.External("https://example.com/guide"), externalLink.target)

                // 正文章节：body/p 黑字被过滤，行内彩字和灰字保留，EPUB3 <aside> 被隐藏并生成 legacyElements
                val ch1 = handle.loadChapter(1)
                val paras = ch1.elements.filterIsInstance<ContentElement.Paragraph>()
                assertEquals(3, paras.size)
                assertNotNull(ch1.legacyElements)
                assertEquals(2, paras[0].colorSpans.size)
                assertEquals(0xFFB42318.toInt(), paras[0].colorSpans[0].argb)
                assertEquals("朱砂点注", paras[0].text.substring(paras[0].colorSpans[0].start, paras[0].colorSpans[0].endExclusive))
                assertEquals(0xFF1D55A6.toInt(), paras[0].colorSpans[1].argb)
                assertEquals("靛青抄录", paras[0].text.substring(paras[0].colorSpans[1].start, paras[0].colorSpans[1].endExclusive))
                assertEquals(0xFF777777.toInt(), paras[1].colorSpans.single().argb)

                // 同章弹注 + 跨文件懒加载尾注
                assertEquals(2, paras[2].footnotes.size)
                val localFn = ch1.footnotes["fn1"]
                assertNotNull(localFn)
                assertEquals(listOf("牮桩：江南水乡沿河护岸系缆的石桩。"), localFn.paragraphs)
                val crossRef = paras[2].footnotes[1]
                val crossBody = handle.resolveFootnote(crossRef.noteId)
                assertNotNull(crossBody)
                assertEquals(listOf("这是存放在独立尾注文件中的跨文件注释。"), crossBody.paragraphs)
            }
        } finally {
            epub.delete()
        }
    }

    @Test
    fun `only hide notes with an actual in-chapter popup trigger`() {
        val epub = buildTestEpub(
            mapOf(
                "OEBPS/toc.xhtml" to "<html><body>目录</body></html>",
                "OEBPS/ch1.xhtml" to """
                    <html><body>
                      <p>正文<a href="#local">①</a><a href="#empty"></a><a href="#item">②</a><a epub:type="noteref" href="notes.xhtml#ext">③</a></p>
                      <aside epub:type="footnote" id="local"><p>弹注</p></aside>
                      <aside epub:type="note" id="standalone"><p>独立<a href="#extra">注释</a></p></aside>
                      <aside epub:type="footnote" id="empty"><p>空入口</p></aside>
                      <ol class="duokan-footnote-content"><li id="item">多看弹注</li><li id="extra">独立列表项</li></ol>
                    </body></html>
                """.trimIndent(),
                "OEBPS/notes.xhtml" to """<html><body><aside id="ext" role="doc-endnote"><p>尾注</p></aside></body></html>""",
            ),
        )
        try {
            EpubParser().open(epub).use { handle ->
                val content = handle.loadChapter(1)
                val paragraphs = content.elements.filterIsInstance<ContentElement.Paragraph>()
                assertEquals(listOf("正文①②③", "独立注释", "空入口", "独立列表项"), paragraphs.map { it.text })
                assertEquals(setOf("local", "item"), content.footnotes.keys)
                assertNull(content.anchors["local"])
                assertEquals(1, content.anchors["standalone"])
                assertEquals(LinkTarget.Internal(1, "extra"), paragraphs[1].links.single().target)
                val refs = paragraphs.first().footnotes
                assertNull(refs.first().fallbackTarget)
                assertEquals(LinkTarget.Internal(2, "ext"), refs.last().fallbackTarget)
                assertEquals(listOf("尾注"), handle.resolveFootnote(refs.last().noteId)?.paragraphs)
                val notes = handle.loadChapter(2)
                assertEquals("尾注", (notes.elements.single() as ContentElement.Paragraph).text)
                assertEquals(0, notes.anchors["ext"])
            }
        } finally {
            epub.delete()
        }
    }

    @Test
    fun `navigation and plain numeric page links stay links while cross-file noterefs remain popups`() {
        val epub = buildTestEpub(mapOf(
            "OEBPS/toc.xhtml" to """
                <html><body>
                    <nav epub:type="page-list"><ol><li><a href="ch1.xhtml#p42">42</a></li></ol></nav>
                    <div role="doc-toc"><p><a href="ch1.xhtml#p42"><sup>1</sup></a></p></div>
                    <p><a href="ch1.xhtml#p42">42</a></p>
                    <p>注<a href="notes.xhtml#ext">1</a><a epub:type="noteref" href="ch1.xhtml#item">2</a><a href="extra.xhtml#x">3</a></p>
                </body></html>
            """.trimIndent(),
            "OEBPS/ch1.xhtml" to """<html><body><p id="p42">正文</p><aside id="item" role="doc-footnote">注二</aside></body></html>""",
            "OEBPS/notes.xhtml" to """<html><body><p id="ext">注一</p></body></html>""",
            "OEBPS/extra.xhtml" to """<html><body><p id="x">注三</p></body></html>""",
        ))
        try {
            EpubParser().open(epub).use { handle ->
                val paragraphs = handle.loadChapter(0).elements.filterIsInstance<ContentElement.Paragraph>()
                assertEquals(3, paragraphs.sumOf { it.links.size })
                assertTrue(paragraphs.flatMap { it.links }.all { it.target == LinkTarget.Internal(1, "p42") })
                val refs = paragraphs.flatMap { it.footnotes }
                assertEquals(listOf("注一", "注二", "注三"), refs.map { handle.resolveFootnote(it.noteId)?.paragraphs?.single() })
            }
        } finally {
            epub.delete()
        }
    }

    @Test
    fun `footnotes preserve mixed block and inline content in document order without duplicating nested list text`() {
        val epub = buildTestEpub(mapOf(
            "OEBPS/ch1.xhtml" to """
                <html><body>
                    <p>正文<a epub:type="noteref" href="#n">1</a></p>
                    <aside epub:type="footnote" id="n">起始<ol>
                        <li><p>译<em>注</em></p></li>
                        <li>列表前<p>中间 <strong>重点</strong></p>列表后</li>
                    </ol>结尾<br/>补充<a role="doc-backlink" href="#">回到原处</a></aside>
                </body></html>
            """.trimIndent(),
        ))
        try {
            EpubParser().open(epub).use { handle ->
                assertEquals(
                    listOf("起始", "译注", "列表前", "中间 重点", "列表后", "结尾", "补充"),
                    handle.loadChapter(1).footnotes.getValue("n").paragraphs,
                )
            }
        } finally {
            epub.delete()
        }
    }

    private fun buildTestEpub(entries: Map<String, String>): File {
        val file = File.createTempFile("inkwell-rich-", ".epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun put(name: String, body: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            put("mimetype", "application/epub+zip")
            put(
                "META-INF/container.xml",
                """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                   <rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>
                   </container>""",
            )
            put(
                "OEBPS/content.opf",
                """<?xml version="1.0" encoding="utf-8"?>
                   <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                     <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>江南笔记</dc:title><dc:creator>林初</dc:creator></metadata>
                     <manifest>
                       <item id="css" href="style.css" media-type="text/css"/>
                       <item id="toc" href="toc.xhtml" media-type="application/xhtml+xml"/>
                       <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                       <item id="notes" href="notes.xhtml" media-type="application/xhtml+xml"/>
                     </manifest>
                     <spine>
                       <itemref idref="toc"/>
                       <itemref idref="ch1"/>
                       <itemref idref="notes"/>
                     </spine>
                   </package>""",
            )
            entries.forEach(::put)
        }
        return file
    }
}
