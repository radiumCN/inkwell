package com.radium.inkwell.core.migration

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.CRC32
import java.util.zip.CheckedInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** 保留原书架顺序和重复项，是否与已有书合并由导入预览决定。 */
data class LegadoBackup(
    val books: List<LegadoBook>,
    val groups: List<String>,
    val skippedCount: Int,
    /** 书籍中带有无法在分组表找到的位标记的本数。 */
    val missingGroupCount: Int,
    val hasSources: Boolean,
    /** 仅显式选择时读取，交给现有来源导入流程预览，不在这里执行任何规则。 */
    val sourcesJson: String?,
)

data class LegadoBook(
    val title: String,
    val author: String,
    val bookUrl: String,
    val tocUrl: String,
    val origin: String,
    val originName: String,
    val isLocal: Boolean,
    /** 只作匹配线索，不要用备份中的路径打开本机文件。 */
    val fileName: String?,
    val groups: List<String>,
    val chapterTitle: String?,
    val chapterIndex: Int,
    val charOffset: Int,
    val readAt: Long,
    val totalChapters: Int,
    val latestChapterTitle: String?,
    val coverUrl: String?,
    val intro: String?,
)

/**
 * 阅读的备份把书架、分组、来源和其它私有数据分别写在 ZIP 根目录。只按名称读取所需条目，
 * 不解包、不导入登录信息。用 ZipFile 跳过其它文件，即使很大的无关条目也不必解压。
 */
@OptIn(ExperimentalSerializationApi::class)
object LegadoBackupParser {
    private const val SHELF = "bookshelf.json"
    private const val GROUPS = "bookGroup.json"
    private const val SOURCES = "bookSource.json"
    private const val ZIP_LIMIT = 128 shl 20
    private const val SHELF_LIMIT = 32 shl 20
    private const val GROUP_LIMIT = 1 shl 20
    private const val SOURCE_LIMIT = 32 shl 20
    private const val MAX_BOOKS = 50_000

    private val json = Json {
        maxNestingDepth = 64
        exceptionsWithDebugInfo = false
    }

    /** 供 Android 文件选择器使用，调用方负责关闭 input，临时文件在返回或失败时清除。 */
    fun parse(input: InputStream, cacheDir: File, includeSources: Boolean = false): LegadoBackup = readBackup {
        val temp = File.createTempFile("legado-", ".zip", cacheDir)
        try {
            temp.outputStream().use { output -> LimitedInput(input, ZIP_LIMIT, "备份").copyTo(output) }
            parse(temp, includeSources)
        } finally {
            temp.delete()
        }
    }

    fun parse(file: File, includeSources: Boolean = false): LegadoBackup = readBackup {
        require(file.length() <= ZIP_LIMIT) { "备份超过 128 MiB" }
        ZipFile(file).use { zip ->
            require(zip.size() <= 4096) { "备份中的文件过多" }
            val entries = HashMap<String, ZipEntry>()
            for (entry in zip.entries()) {
                when (entry.name) {
                    SHELF, GROUPS, SOURCES -> require(entries.put(entry.name, entry) == null) {
                        "备份中存在同名文件，请重新导出"
                    }
                }
            }
            val shelf = requireNotNull(entries[SHELF]) { "没有找到书架，请在「阅读」备份时勾选书架" }
            val groups = entries[GROUPS]?.let { zip.readGroups(it) }.orEmpty()
            val knownGroups = groups.fold(0L) { bits, group -> bits or group.id }
            val books = ArrayList<LegadoBook>()
            var skipped = 0
            var missing = 0
            zip.readArray(shelf, SHELF_LIMIT, MAX_BOOKS) { obj ->
                val mask = obj?.number("group")?.longOrNull?.coerceAtLeast(0) ?: 0L
                val book = obj?.toBook(groups, mask)
                if (book == null) skipped++ else {
                    if (mask and knownGroups.inv() != 0L) missing++
                    books += book
                }
            }
            val sources = entries[SOURCES]
            LegadoBackup(
                books = books,
                groups = groups.map { it.name }.distinct(),
                skippedCount = skipped,
                missingGroupCount = missing,
                hasSources = sources != null,
                sourcesJson = if (includeSources && sources != null) {
                    zip.readEntry(sources, SOURCE_LIMIT) { it.bufferedReader(Charsets.UTF_8).readText() }
                } else null,
            )
        }
    }

    private data class Group(val id: Long, val name: String, val order: Int)

    private fun ZipFile.readGroups(entry: ZipEntry): List<Group> {
        val groups = ArrayList<Group>()
        readArray(entry, GROUP_LIMIT, 1024) { obj ->
            val id = obj?.number("groupId")?.longOrNull ?: return@readArray
            // 系统分组的 ID 是负数，用户分组每组只占一个二进制位，不能把组合掩码当成单组。
            if (id <= 0 || id and (id - 1) != 0L) return@readArray
            val name = obj.text("groupName")?.takeIf { it.length <= 128 }
                ?.replace('\n', ' ')?.replace('\r', ' ') ?: return@readArray
            groups += Group(id, name, obj.number("order")?.intOrNull ?: 0)
        }
        return groups.sortedBy { it.order }.distinctBy { it.id }
    }

    // Legado BookType 是位标记，和来源里的 bookSourceType 枚举不同。保留更新失败和解压过的文本书，
    // 排除音频、漫画、视频、仅下载和未上架的临时书。早期文本书也有 type=0。
    private const val TEXT = 8
    private const val UPDATE_ERROR = 16
    private const val LOCAL = 256
    private const val ARCHIVE = 512
    private const val TEXT_FLAGS = TEXT or UPDATE_ERROR or LOCAL or ARCHIVE

    private fun JsonObject.toBook(groups: List<Group>, mask: Long): LegadoBook? {
        val type = if ("type" in this) (number("type")?.intOrNull ?: return null) else TEXT
        if (type and TEXT_FLAGS.inv() != 0) return null
        val title = text("name") ?: return null
        val author = text("author").orEmpty()
        val origin = text("origin").orEmpty()
        val originName = text("originName").orEmpty()
        val url = text("bookUrl").orEmpty()
        val toc = text("tocUrl").orEmpty()
        if (title.length > 512 || author.length > 512 || originName.length > 1024 ||
            origin.length > 4096 || url.length > 8192 || toc.length > 8192
        ) return null
        val localPath = url.startsWith("content://") || url.startsWith("file:") || url.startsWith('/')
        val local = type and LOCAL != 0 || origin == "loc_book" || origin.startsWith("loc_book::") ||
            origin.startsWith("webDav::") || (origin.isEmpty() && localPath)
        if (!local) {
            if (!isPlainUrl(url)) return null
            if (toc.isNotEmpty() && !isPlainUrl(toc)) return null
            if (origin.isNotEmpty() && !isPlainUrl(origin)) return null
        }
        val fileName = if (local) localName(originName, url) else null
        if (fileName?.substringAfterLast('.', "")?.lowercase() in unsupportedFormats) return null
        return LegadoBook(
            title = title,
            author = author,
            bookUrl = if (local) "" else url,
            tocUrl = if (local) "" else toc,
            origin = if (local) "" else origin,
            originName = if (local) fileName.orEmpty() else originName,
            isLocal = local,
            fileName = fileName,
            groups = groups.filter { mask and it.id != 0L }.map { it.name }.distinct(),
            chapterTitle = text("durChapterTitle")?.take(1024),
            chapterIndex = nonnegative("durChapterIndex"),
            charOffset = nonnegative("durChapterPos"),
            // 按导入时间校正未来时间戳留给入库层，书架预览和稍后读取来源时的解析结果要一致。
            readAt = number("durChapterTime")?.longOrNull?.coerceAtLeast(0) ?: 0L,
            totalChapters = nonnegative("totalChapterNum"),
            latestChapterTitle = text("latestChapterTitle")?.take(1024),
            // 不恢复阅读本机的私有路径、持久化封面或脚本变量。
            coverUrl = if (local) null else sequenceOf(text("customCoverUrl"), text("coverUrl"))
                .filterNotNull().firstOrNull(::isPlainUrl),
            intro = (text("customIntro") ?: text("intro"))?.take(8192),
        )
    }

    // 阅读来源引擎会把 URL 中的脚本、模板和请求配置当作规则求值。书架数据不是来源规则。
    private fun isPlainUrl(url: String): Boolean {
        if (url.length > 8192 || !(url.startsWith("https://", true) || url.startsWith("http://", true))) return false
        if (url.contains("@js:", true) || url.any { it in "{}<>\\" || it.isISOControl() }) return false
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.username.isEmpty() && parsed.password.isEmpty()
    }

    private val unsupportedFormats = setOf("pdf", "umd", "cbz", "cbr", "zip", "rar", "7z")

    private fun localName(originName: String, url: String): String? {
        // 阅读的 originName 直接存储原文件名。部分旧书缺少这个字段，退回到 URI 的最后一段。
        val path = originName.ifBlank {
            if (url.startsWith('/')) url else {
                val encoded = url.substringBefore('?').substringBefore('#')
                try {
                    URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
                } catch (_: IllegalArgumentException) {
                    encoded
                }
            }
        }
        return path.substringAfterLast('/').substringAfterLast('\\')
            .takeUnless { it.isBlank() || it == "." || it == ".." || it.length > 1024 }
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)
        ?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }

    private fun JsonObject.number(key: String) = get(key) as? JsonPrimitive
    private fun JsonObject.nonnegative(key: String) = number(key)?.intOrNull?.coerceAtLeast(0) ?: 0

    /** 流式解析书架，避免数千本书的完整 JSON 树和导入模型同时常驻。 */
    private fun ZipFile.readArray(entry: ZipEntry, limit: Int, maxItems: Int, consume: (JsonObject?) -> Unit) {
        readEntry(entry, limit) { input ->
            try {
                json.decodeToSequence<JsonElement>(input, DecodeSequenceMode.ARRAY_WRAPPED).forEachIndexed { i, item ->
                    require(i < maxItems) { "备份中的条目过多（最多 $maxItems 条）" }
                    consume(item as? JsonObject)
                }
            } catch (_: SerializationException) {
                throw IllegalArgumentException("无法读取 ${entry.name}，请重新导出备份")
            }
        }
    }

    private fun <T> ZipFile.readEntry(entry: ZipEntry, limit: Int, read: (InputStream) -> T): T {
        require(entry.size in 0L..limit.toLong()) { "${entry.name} 解压后超过 ${limit shr 20} MiB" }
        val crc = CRC32()
        return getInputStream(entry).use { raw ->
            val input = CheckedInputStream(LimitedInput(raw, limit, entry.name), crc).buffered()
            input.mark(3)
            if (input.read() != 0xef || input.read() != 0xbb || input.read() != 0xbf) input.reset()
            val result = read(input)
            require(input.read() == -1 && crc.value == entry.crc) { "备份内容损坏，请重新导出" }
            result
        }
    }

    /** 声明的解压大小不可信，读取时再次限制实际字节数。 */
    private class LimitedInput(input: InputStream, limit: Int, private val label: String) : FilterInputStream(input) {
        private var remaining = limit

        override fun read(): Int = super.read().also { if (it >= 0) advance(1) }

        override fun read(buffer: ByteArray, off: Int, len: Int): Int =
            super.read(buffer, off, minOf(len, remaining + 1)).also { if (it > 0) advance(it) }

        private fun advance(count: Int) {
            remaining -= count
            require(remaining >= 0) { "$label 太大，无法导入" }
        }
    }

    private inline fun <T> readBackup(block: () -> T): T = try {
        block()
    } catch (_: IOException) {
        throw IllegalArgumentException("无法读取「阅读」备份，请选择完整的 ZIP 文件")
    }
}
