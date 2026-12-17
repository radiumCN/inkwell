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
