package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.source.Purifier
import com.radium.inkwell.core.source.PurifyRule
import com.radium.inkwell.data.source.IcuChineseConverter
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderBookFormatOffsetsTest {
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
