package com.radium.inkwell.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BookListRowTest {
    @Test fun `单行说明复用空格规则且保留原有换行行为`() {
        assertEquals("来源 章节", plainBookCaption("  来源 \n\n  章节  "))
        assertEquals("来源 章节", plainBookCaption("<p>来源</p><p>章节</p>"))
        assertEquals("甲\t乙　丙", plainBookCaption("甲\t乙　丙"))
        assertNull(plainBookCaption(null))
        assertNull(plainBookCaption("  \n "))
    }
}
