package com.radium.inkwell.core.migration

import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LegadoBackupParserTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun `恢复文本书进度和多分组，保留高位分组并按原顺序排列`() {
        val shelf = """
            [
              {"name":" 归途 ", "author":" 甲 ", "type":24, "origin":"https://books.example",
               "originName":"书站", "bookUrl":"https://books.example/1", "tocUrl":"https://books.example/1/toc",
               "group":4611686018427387905, "durChapterTitle":" 第三章 ", "durChapterIndex":"2", "durChapterPos":17,
               "durChapterTime":1710000000123, "totalChapterNum":45, "latestChapterTitle":"第四十五章",
               "customIntro":"自定义简介", "intro":"原简介", "customCoverUrl":"file:///private.jpg",
               "coverUrl":"https://books.example/cover.jpg", "variable":"不导入", "readConfig":{"openCredits":1}},
              {"name":"待匹配", "bookUrl":"https://books.example/2", "group":"9"},
              {"name":"未分组", "bookUrl":"https://books.example/3", "type":0}
            ]
        """.trimIndent()
        val groups = """
            [
              {"groupId":-1, "groupName":"全部"},
              {"groupId":1, "groupName":"收藏", "order":5},
              {"groupId":3, "groupName":"错误的组合"},
              {"groupId":4, "groupName":"空组", "order":9},
              {"groupId":"4611686018427387904", "groupName":"追更", "order":1}
            ]
        """.trimIndent()
        val result = parse(zip("bookshelf.json" to "\uFEFF$shelf", "bookGroup.json" to groups))
        assertEquals(listOf("追更", "收藏", "空组"), result.groups)
        assertEquals(listOf("归途", "待匹配", "未分组"), result.books.map { it.title })
        assertEquals(0, result.skippedCount)
        assertEquals(1, result.missingGroupCount)
        assertFalse(result.hasSources)
        with(result.books.first()) {
            assertFalse(isLocal)
            assertNull(fileName)
            assertEquals("甲", author)
            assertEquals("书站", originName)
            assertEquals("https://books.example", origin)
            assertEquals("https://books.example/1", bookUrl)
            assertEquals("https://books.example/1/toc", tocUrl)
            assertEquals(listOf("追更", "收藏"), this.groups)
            assertEquals("第三章", chapterTitle)
            assertEquals(2, chapterIndex)
            assertEquals(17, charOffset)
            assertEquals(1710000000123L, readAt)
            assertEquals(45, totalChapters)
            assertEquals("第四十五章", latestChapterTitle)
            assertEquals("自定义简介", intro)
            assertEquals("https://books.example/cover.jpg", coverUrl)
        }
        assertEquals("", result.books[1].origin)
        assertEquals(listOf("收藏"), result.books[1].groups)
        assertTrue(result.books.last().groups.isEmpty())
    }

    @Test
    fun `本地书用原文件名或文档 URI 末段匹配，保留重复并清理异常进度`() {
        val shelf = """
            [
              {"name":"旧书", "origin":"loc_book", "originName":"原书名.epub", "bookUrl":"content://provider/42",
               "durChapterIndex":-1, "durChapterPos":"-1", "durChapterTime":-1, "group":2},
              {"name":"旧书", "type":264, "bookUrl":"content://doc/primary%3ADownload%2FA+B%20C.txt?x=42"},
              {"name":"解压书", "origin":"loc_book::藏书.zip", "type":776, "originName":"path\\book.AZW3"},
              {"name":"本地", "bookUrl":"/storage/books/原%20名.txt"},
              {"name":"待匹配", "type":256}
            ]
        """.trimIndent()
        val result = parse(zip("bookshelf.json" to shelf))
        val expected: List<String?> = listOf("原书名.epub", "A+B C.txt", "book.AZW3", "原%20名.txt", null)
        assertEquals(expected, result.books.map { it.fileName })
        assertEquals(1, result.missingGroupCount)
        assertTrue(result.books.all { it.isLocal && it.groups.isEmpty() && it.bookUrl.isEmpty() })
        assertEquals(0, result.books.first().chapterIndex)
        assertEquals(0, result.books.first().charOffset)
        assertEquals(0L, result.books.first().readAt)
    }

    @Test
    fun `跳过不支持的类型和无效书，统计跳过数量`() {
        val other = listOf(4, 32, 64, 128, 1024, 40, 1, 2, 3).joinToString(",") {
            """{"type":$it,"bookUrl":"https://example.org/other","name":"其他"}"""
        }
        val shelf = """
            [
              $other, null, 2, {}, {"name":"缺少地址"}, {"name":"PDF","origin":"loc_book","originName":"book.pdf"},
              {"name":"有效","type":"8","bookUrl":"https://example.org/text"}
            ]
        """.trimIndent()
        val backup = parse(zip("bookshelf.json" to shelf))
        assertEquals(14, backup.skippedCount)
        assertEquals("有效", backup.books.single().title)
    }

    @Test
    fun `地址只能是静态网络 URL，拒绝脚本、请求配置和凭据`() {
        val shelf = """
            [
              {"name":"A","bookUrl":"javascript:false"},
              {"name":"B","bookUrl":"https://example.org/@JS:false"},
              {"name":"C","bookUrl":"https://example.org/1","origin":"file:///tmp/test"},
              {"name":"D","bookUrl":"https://example.org/1","tocUrl":"https://example.org/{{false}}"},
              {"name":"E","bookUrl":"https://example.org/1,{'method':'GET'}"},
              {"name":"F","bookUrl":"https://user:pwd@example.org/1"},
              {"name":"G","bookUrl":"https://example.org/1","coverUrl":"https://example.org/<js>false</js>"}
            ]
        """.trimIndent()
        val result = parse(zip("bookshelf.json" to shelf))
        assertEquals(6, result.skippedCount)
        assertEquals("G", result.books.single().title)
        assertNull(result.books.single().coverUrl)
    }

    @Test
    fun `跳过过长的名称并限制简介大小`() {
        val longText = "一".repeat(10000)
        val shelf = """
            [
              {"name":"$longText","bookUrl":"https://example.org/1"},
              {"name":"书","bookUrl":"https://example.org/2","intro":"$longText","group":1}
            ]
        """.trimIndent()
        val groups = """[{"groupId":1, "groupName":"$longText"}]"""
        val result = parse(zip("bookshelf.json" to shelf, "bookGroup.json" to groups))
        assertEquals(1, result.skippedCount)
        assertEquals(1, result.missingGroupCount)
        assertEquals(8192, result.books.single().intro?.length)
    }

    @Test
    fun `默认不读取来源，仅显式导入根目录的来源文件`() {
        val sources = """[{"bookSourceUrl":"https://books.example","bookSourceName":"书站"}]"""
        val archive = zip(
            "cookie.json" to "不应读取",
            "bookshelf.json" to "[]",
            "bookSource.json" to "\uFEFF$sources",
            "other/bookGroup.json" to "不是 JSON",
            "other/bookSource.json" to "不是 JSON",
        )
        val shelf = parse(archive)
        assertTrue(shelf.hasSources)
        assertNull(shelf.sourcesJson)
        assertEquals(sources, parse(archive, includeSources = true).sourcesJson)
        assertTrue(temp.root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `限制实际读取的文件，备份含有过大的来源时仍可单独迁移书架`() {
        val file = temp.newFile()
        ZipOutputStream(file.outputStream()).use { output ->
            output.putNextEntry(ZipEntry("bookshelf.json"))
            output.write("[]".toByteArray())
            output.putNextEntry(ZipEntry("bookSource.json"))
            val chunk = ByteArray(1024 * 1024)
            repeat(33) { output.write(chunk) }
        }
        assertTrue(LegadoBackupParser.parse(file).hasSources)
        assertFailsWith<IllegalArgumentException> { LegadoBackupParser.parse(file, includeSources = true) }
    }

    @Test
    fun `书架损坏、缺失或路径伪装时拒绝迁移且清理临时文件`() {
        for (bytes in listOf(
            byteArrayOf(0, 1, 2),
            zip("bookSource.json" to "[]"),
            zip("other/bookshelf.json" to "[]"),
            zip("bookshelf.json" to """{"group":0}"""),
            zip("bookshelf.json" to """[{"name":"未完成"}"""),
            zip("bookshelf.json" to "[]", "bookGroup.json" to "broken"),
        )) {
            assertFailsWith<IllegalArgumentException> { parse(bytes) }
            assertTrue(temp.root.listFiles().orEmpty().isEmpty())
        }
    }

    @Test
    fun `即使篡改后的内容仍是有效 JSON 也要核对校验和`() {
        val file = temp.newFile()
        val shelf = """[{"name":"ZZZZZ", "origin":"loc_book"}]""".toByteArray()
        ZipOutputStream(file.outputStream()).use { output ->
            output.putNextEntry(ZipEntry("bookshelf.json").apply {
                method = ZipEntry.STORED
                size = shelf.size.toLong()
                crc = CRC32().apply { update(shelf) }.value
            })
            output.write(shelf)
        }
        val data = file.readBytes()
        val position = data.toString(Charsets.ISO_8859_1).indexOf("ZZZZZ")
        data[position] = 'A'.code.toByte()
        file.writeBytes(data)
        assertFailsWith<IllegalArgumentException> { LegadoBackupParser.parse(file) }
    }

    private fun parse(bytes: ByteArray, includeSources: Boolean = false) =
        bytes.inputStream().use { LegadoBackupParser.parse(it, temp.root, includeSources) }

    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { output ->
            entries.forEach { (path, text) ->
                output.putNextEntry(ZipEntry(path))
                output.write(text.toByteArray())
            }
        }
        return bytes.toByteArray()
    }
}
