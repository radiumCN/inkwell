package com.radium.inkwell.core.util

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.ContentElement.Heading
import com.radium.inkwell.core.model.ContentElement.Image
import com.radium.inkwell.core.model.ContentElement.Paragraph
import com.radium.inkwell.core.model.InlineImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * 章首重复标题。去掉的只能是「标题」：误删一段正文比留一行重复的标题糟得多，
 * 所以下面一半的用例在钉「别动」。
 */
class RepeatedTitleTest {

    private val body = Paragraph("暮色四合，山门外的钟声一下一下地传过来。")

    private fun strip(vararg els: ContentElement, title: String = "第一章 明道宫", book: String = "") =
        RepeatedTitle.strip(els.toList(), title, book)

    @Test
    fun `EPUB 的标题行和章节名一样就去掉`() {
        assertEquals(listOf(body), strip(Heading(2, "第一章 明道宫"), body))
    }

    @Test
    fun `正文第一行就是章节名也去掉`() {
        assertEquals(listOf(body), strip(Paragraph("第一章 明道宫"), body))
    }

    @Test
    fun `空格、标点、全半角不同也算同一行`() {
        assertEquals(listOf(body), strip(Paragraph("第一章　明道宫。"), body))
        assertEquals(listOf(body), strip(Paragraph("【第１章】明道宫"), body, title = "第1章 明道宫"))
        assertEquals(listOf(body), strip(Heading(1, "Chapter ONE"), body, title = "chapter one"))
    }

    @Test
    fun `拆成两行的标题一起去掉`() {
        assertEquals(listOf(body), strip(Heading(2, "第一章"), Heading(3, "明道宫"), body))
        assertEquals(listOf(body), strip(Paragraph("第一章"), Paragraph("明道宫"), body))
        assertEquals(listOf(body), strip(Paragraph("第一章"), Heading(3, "明道宫"), body))
    }

    @Test
    fun `前面带着书名的标题行也去掉`() {
        assertEquals(listOf(body), strip(Paragraph("《雾港》 第一章 明道宫"), body, book = "雾港"))
    }

    @Test
    fun `只写了半截的标题行去掉`() {
        assertEquals(listOf(body), strip(Heading(2, "第一章"), body))
        // 目录里的章节名带着卷名，正文里的标题行没有
        assertEquals(listOf(body), strip(Heading(2, "第一章 明道宫"), body, title = "第一卷 第一章 明道宫"))
    }

    @Test
    fun `标题写了两遍就两遍都去掉`() {
        assertEquals(listOf(body), strip(Heading(1, "第一章 明道宫"), Paragraph("第一章 明道宫"), body))
    }

    @Test
    fun `正文碰巧以章节名里的字开头，不动`() {
        val els = listOf(Paragraph("明道宫里一片寂静，只有风声。"), body)
        assertSame(els, RepeatedTitle.strip(els, "第一章 明道宫"))
    }

    @Test
    fun `普通段落只是半截标题，不动`() {
        // 段落不像标题行那样「被包含就算」：一段「第一章」后面跟的是正文，拼不成整个章节名
        val els = listOf(Paragraph("第一章"), body)
        assertSame(els, RepeatedTitle.strip(els, "第一章 明道宫"))
    }

    @Test
    fun `和章节名对不上的标题行，不动`() {
        val els = listOf(Heading(2, "第一章"), body)
        assertSame(els, RepeatedTitle.strip(els, "楔子"))
        // 单个字也被章节名包含，但那不是标题
        val single = listOf(Heading(2, "一"), body)
        assertSame(single, RepeatedTitle.strip(single, "第一章 明道宫"))
    }

    @Test
    fun `只看开头，正文后面再出现章节名不动`() {
        val els = listOf(body, Paragraph("第一章 明道宫"))
        assertSame(els, RepeatedTitle.strip(els, "第一章 明道宫"))
    }

    @Test
    fun `分隔线挡在前面就不往下找`() {
        val els = listOf(ContentElement.Divider, Paragraph("第一章 明道宫"), body)
        assertSame(els, RepeatedTitle.strip(els, "第一章 明道宫"))
    }

    @Test
    fun `只统一明确标记的章号且标题文字和单位须一致`() {
        assertEquals(listOf(body), strip(Heading(2, "第００１章 明道宫"), body))
        assertEquals(listOf(body), strip(Paragraph("第一百零五回 山雨"), body, title = "第105回 山雨"))
        assertEquals(listOf(body), strip(Paragraph("第一〇五章"), Paragraph("山雨"), body, title = "第105章 山雨"))
        for (text in listOf("第十一章 明道宫", "第一回 明道宫", "第1章 明道宫外", "第1章 山雨")) {
            val elements = listOf(Heading(1, text), body)
            assertSame(elements, RepeatedTitle.strip(elements, "第一章 明道宫"))
        }
        val text = listOf(Paragraph("三个人"), body)
        assertSame(text, RepeatedTitle.strip(text, "3个人"))
    }

    @Test
    fun `图片后的完整标题可以拆行且移除后保留插图与锚点`() {
        val image = Image("banner.png")
        val second = Image("ornament.png")
        val content = ChapterContent(
            elements = listOf(image, second, Heading(1, "第1章"), Paragraph("明道宫"), body),
            anchors = mapOf("first" to 0, "second" to 1, "heading" to 2, "subtitle" to 3, "body" to 4, "end" to 5),
            legacyElements = listOf(image, Paragraph("第一章 明道宫"), body),
        )
        val result = RepeatedTitle.strip(content, "第一章 明道宫")
        assertEquals(listOf(image, second, body), result.elements)
        assertEquals(listOf(image, body), result.legacyElements)
        assertEquals(mapOf("first" to 0, "second" to 1, "heading" to 2, "subtitle" to 2, "body" to 2, "end" to 3), result.anchors)
    }

    @Test
    fun `插图后的半截图注、含图段落和表题都保留`() {
        val image = Image("banner.png")
        val title = "第一章 明道宫"
        for (element in listOf(
            Heading(2, "明道宫"),
            Paragraph(title, inlineImages = listOf(InlineImage(0, image))),
            Paragraph(title, isTableCaption = true),
            body,
        )) {
            val content = ChapterContent(listOf(image, element, Paragraph(title)))
            assertSame(content, RepeatedTitle.strip(content, title))
        }
    }

    @Test
    fun `整章只有一行标题（卷首页），去掉后是空的`() {
        assertEquals(emptyList<ContentElement>(), strip(Heading(1, "第一卷 风起"), title = "第一卷 风起"))
    }

    @Test
    fun `章节名是空的或全是标点，不动`() {
        val els = listOf(Paragraph("……"), body)
        assertSame(els, RepeatedTitle.strip(els, ""))
        assertSame(els, RepeatedTitle.strip(els, "……"))
    }
}
