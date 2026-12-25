package com.radium.inkwell.core.parser.txt

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TxtMetadataExtractorTest {

    @Test
    fun `extracts author from common high-confidence Chinese filename conventions`() {
        assertEquals("周往", TxtMetadataExtractor.extractAuthor("《山间来信》作者：周往.txt"))
        assertEquals("沈舟", TxtMetadataExtractor.extractAuthor("海上手记 作者: 沈舟（精校版）.txt"))
        assertEquals("顾弦", TxtMetadataExtractor.extractAuthor("冬夜渡口 by 顾弦.txt"))
        assertEquals("林牧", TxtMetadataExtractor.extractAuthor("原野之声_By 林牧[完结].txt"))
    }

    @Test
    fun `does not mis-split ordinary hyphenated subtitles`() {
        assertNull(TxtMetadataExtractor.extractAuthor("从零开始的异世界生活 - 番外篇.txt"))
        assertNull(TxtMetadataExtractor.extractAuthor("三体-黑暗森林.txt"))
    }

    @Test
    fun `extracts author from TXT header lines before first chapter`() {
        val header = sequenceOf(
            "山间来信",
            "作者：周往",
            "简介：山居四季通信。",
            "第一章 松林来信",
            "正文开始。",
        )
        assertEquals("周往", TxtMetadataExtractor.extractAuthor("山间来信.txt", header))

        val bracketed = sequenceOf("【作者】陆清和", "第一章 晚风")
        assertEquals("陆清和", TxtMetadataExtractor.extractAuthor("湖畔夜话.txt", bracketed))
    }

    @Test
    fun `ignores chapter body author notes and placeholder authors`() {
        val afterChapter = sequenceOf(
            "第一章 晚风",
            "作者：不该被提取",
        )
        assertNull(TxtMetadataExtractor.extractAuthor("湖畔夜话.txt", afterChapter))

        val authorNote = sequenceOf("作者有话说：欢迎阅读")
        assertNull(TxtMetadataExtractor.extractAuthor("湖畔夜话.txt", authorNote))

        assertNull(TxtMetadataExtractor.extractAuthor("《无名书》作者：佚名.txt"))
        assertNull(TxtMetadataExtractor.extractAuthor("《无名书》作者：未知.txt"))
    }
}
