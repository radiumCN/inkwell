package com.radium.inkwell.core.cache

import com.radium.inkwell.core.parser.txt.TxtParser
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

class ReaderFileCachesTest {
    private inline fun inCache(block: (File) -> Unit) {
        val root = createTempDirectory("reader-cache").toFile()
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun File.item(number: Int, value: String = "abcd", extension: String = ""): File {
        val key = number.toString(16).padStart(if (extension.isEmpty()) 64 else 32, '0')
        return resolve(key + extension).apply {
            writeText(value)
            check(setLastModified(1000L * number))
        }
    }

    @Test
    fun `译文按最近读取时间与文件数回收，仅统计已提交的译文`() = inCache { root ->
        val dir = root.resolve("reader-translations").apply { mkdir() }
        val first = dir.item(1)
        val second = dir.item(2)
        val third = dir.item(3)
        val untouched = listOf(dir.resolve(first.name + ".new"), dir.resolve("model.gguf"), root.resolve("book.txt"))
        untouched.forEach { it.writeText("保留") }

        assertEquals("abcd", ReaderFileCaches.readTranslation(first))
        FileBudget(bytes = 100, files = 2, batch = 1).trim(dir, Long.MAX_VALUE)

        assertTrue(first.exists())
        assertFalse(second.exists())
        assertTrue(third.exists())
        untouched.forEach { assertEquals("保留", it.readText()) }
        assertEquals(ReaderFileCaches.Usage(8, 2), ReaderFileCaches.stats(root).translations)
    }

    @Test
    fun `字节额度独立生效，空闲空间紧张时收紧至四分之一`() = inCache { dir ->
        val budget = FileBudget(bytes = 16, files = 100, batch = 1)
        val items = (1..5).map { dir.item(it) }
        budget.trim(dir, Long.MAX_VALUE)
        assertEquals(items.drop(1), items.filter { it.exists() })
        budget.trim(dir, usableSpace = 1)
        assertEquals(items.takeLast(1), items.filter { it.exists() })
    }

    @Test
    fun `TXT 索引与正文成对回收，过大的新文件不会挤掉较小缓存`() = inCache { root ->
        val dir = root.resolve("txt").apply { mkdir() }
        fun pair(n: Int, body: String) = listOf(dir.item(n, extension = ".idx"), dir.item(n, body, ".u16"))
        val old = pair(1, "1234")
        val recent = pair(2, "1234")
        val huge = pair(3, "12345")
        val orphans = listOf(dir.item(4, extension = ".idx"), dir.item(5, extension = ".u16"))
        val tmp = dir.resolve("txt123.part").apply { writeText("写入中") }
        assertEquals(ReaderFileCaches.Usage(33, 8), ReaderFileCaches.stats(root).text)

        FileBudget(bytes = 8, files = 10, batch = 1, paired = true).trim(dir, Long.MAX_VALUE)

        (old + huge + orphans).forEach { assertFalse(it.exists()) }
        recent.forEach { assertTrue(it.exists()) }
        assertEquals("写入中", tmp.readText())
        assertEquals(ReaderFileCaches.Usage(8, 2), ReaderFileCaches.stats(root).text)
    }

    @Test
    fun `多次打开同一本 TXT 直至最后关闭才允许清理，清理后可由原件重建`() = inCache { root ->
        val dir = root.resolve("txt")
        val source = root.resolve("book.txt").apply { writeText("第一章 风起\n这是正文。\n") }
        val original = source.readText()
        val parser = TxtParser(cacheDir = dir)
        val first = parser.open(source)
        val pair = dir.listFiles()!!.toList()
        assertEquals(2, pair.size)
        parser.open(source).use { second ->
            // 低空间时仅留 128 个文件，让这本书成为第一个回收候选。
            val later = System.currentTimeMillis() + 3600000
            for (i in 1..64) {
                check(dir.item(i, extension = ".idx").setLastModified(later))
                check(dir.item(i, extension = ".u16").setLastModified(later))
            }
            ReaderFileCaches.text.trim(dir, usableSpace = 1)
            first.close()
            first.close()
            ReaderFileCaches.text.trim(dir, usableSpace = 1)
            pair.forEach { assertTrue(it.exists()) }
            assertTrue(second.loadChapter(0).elements.isNotEmpty())
        }
        ReaderFileCaches.text.trim(dir, usableSpace = 1)
        pair.forEach { assertFalse(it.exists()) }
        assertEquals(original, source.readText())
        parser.open(source).use { assertTrue(it.loadChapter(0).elements.isNotEmpty()) }
        pair.forEach { assertTrue(it.exists()) }
    }

    @Test
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun `合并写入后才维护，被占用的超额文件在释放后自动重试`() = runTest {
        inCache { dir ->
            val budget = FileBudget(bytes = 2, files = 100, batch = 2)
            backgroundScope.launch { budget.maintain(dir) }
            testScheduler.runCurrent()
            val first = dir.item(1)
            budget.written(first.length())
            testScheduler.advanceTimeBy(4000)
            assertTrue(first.exists())

            budget.pin(first).use {
                val second = dir.item(2)
                budget.written(second.length())
                testScheduler.advanceTimeBy(4000)
                assertTrue(first.exists())
                assertFalse(second.exists())
            }
            testScheduler.advanceTimeBy(4000)
            assertFalse(first.exists())
        }
    }
}
