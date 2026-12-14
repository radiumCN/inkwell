package com.radium.inkwell.reader.measure

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DialogueRangesTest {

    private fun matches(text: String) = dialogueRanges(text).map { text.substring(it) }

    @Test
    fun `同段多处对白保留引号并跳过旁白`() {
        val text = "“有啊。”老人笑着说，“就等你了。”「快来！」『别急。』\"OK\""
        assertEquals(listOf("“有啊。”", "“就等你了。”", "「快来！」", "『别急。』", "\"OK\""), matches(text))
    }

    @Test
    fun `跨行对白的首尾偏移以原文 UTF16 码元计算`() {
        val text = "🚢“走吧\n🌙”岸边「好」"
        assertEquals(listOf(2..8, 11..13), dialogueRanges(text))
    }

    @Test
    fun `嵌套的同类和异类引号只高亮一次`() {
        val dialogue = "“他说“晚安”，还留了「写着『再见』的信」和\"钥匙\"。”"
        assertEquals(listOf(dialogue), matches("她说，$dialogue"))
    }

    @Test
    fun `无对白或只有空白时不着色`() {
        for (text in listOf("", "旁白", "‘单引号’ don't", "“”「　」『\t\n』\"   \"", "“「」”")) {
            assertTrue(dialogueRanges(text).isEmpty(), text)
        }
        assertEquals(listOf("“……”"), matches("“……”"))
    }

    @Test
    fun `孤立或错配引号不拖累后续完整对白`() {
        assertTrue(dialogueRanges("”错开了「没有结尾』").isEmpty())
        val text = "“漏掉右引号。她说：“别走。”他回头。「好。」又有一句没说完的『话"
        assertEquals(listOf("“别走。”", "「好。」"), matches(text))
    }

    @Test
    fun `奇数个反斜杠转义引号偶数个仍配对`() {
        val dialogue = "\"他说\\\"好\\\"，然后写下\\\\\""
        assertEquals(listOf(dialogue), matches("\\\"忽略\\\" $dialogue"))
        assertEquals(listOf("“先\\”后”"), matches("\\“忽略\\” “先\\”后”"))
    }

    @Test
    fun `大量嵌套不会耗尽调用栈`() {
        val text = "“".repeat(10_000) + "好" + "”".repeat(10_000)
        assertEquals(listOf(text.indices), dialogueRanges(text))
    }
}
