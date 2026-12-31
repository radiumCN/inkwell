package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.textOrNull
import com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX
import com.radium.inkwell.core.source.NativeBookSourceV1
import com.radium.inkwell.core.util.toHex
import kotlinx.serialization.Serializable
import kotlinx.serialization.Required
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

const val NATIVE_BACKUP_PATH = "inkwell/native-backup-v1.json.gz"
const val NATIVE_BACKUP_MAX_BYTES = 16 * 1024 * 1024
private const val DECODED_LIMIT = 64 * 1024 * 1024
private const val FORMAT = "inkwell.native-backup"

@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class NativeBackup(
    @Required val format: String = FORMAT,
    @Required val version: Int = 1,
    @Required val sources: List<BackupSource> = emptyList(),
    @Required val books: List<NativeBackupBook> = emptyList(),
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val ruleHistory: Map<String, List<String>> = emptyMap(),
)

@Serializable
data class NativeBackupBook(
    val book: BackupBook,
    val anchor: NativeReadingAnchor? = null,
)

internal fun NativeBackupBook.clearDeletedProgress(): NativeBackupBook =
    if (!book.deleted) this else NativeBackupBook(book.clearDeletedProgress())

/** Positions apply only to the chapter and text projection used to record them. */
@Serializable
data class NativeReadingAnchor(
    val chapterUrl: String,
    val textHash: String? = null,
)

fun nativeTextHash(title: String, elements: List<ContentElement>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(title.toByteArray(Charsets.UTF_8))
    digest.update(0)
    for (element in elements) {
        val text = if (element == ContentElement.Divider) "\u000c" else element.textOrNull.orEmpty()
        digest.update(text.toByteArray(Charsets.UTF_8))
    }
    return digest.digest().toHex()
}

object NativeBackupCodec {
    internal val json = Json { encodeDefaults = true }
    private val serializer = ListSerializer(NativeBackup.serializer())

    @OptIn(ExperimentalSerializationApi::class)
    fun encode(payload: NativeBackup): ByteArray = withBackupEncodeMemoryGuard {
        validate(payload)
        encodeBackupGzip(
            rawLimit = DECODED_LIMIT,
            rawLimitMessage = "原生备份解压后超过 64 MiB",
            compressedLimit = NATIVE_BACKUP_MAX_BYTES,
            compressedLimitMessage = "原生备份超过 16 MiB",
        ) { output -> json.encodeToStream(serializer, listOf(payload.sorted()), output) }
    }

    fun decode(bytes: ByteArray): NativeBackup {
        if (bytes.size > NATIVE_BACKUP_MAX_BYTES) throw BackupLimitExceededException("原生备份超过 16 MiB")
        return decode(bytes.inputStream())
    }

    /** Decodes a bounded compressed response without materializing its compressed bytes. */
    @OptIn(ExperimentalSerializationApi::class)
    fun decode(input: InputStream): NativeBackup = withNativeBackupDecodeMemoryGuard {
        GZIPInputStream(input).use { gzip ->
            val limited = LimitedBackupInputStream(
                gzip, DECODED_LIMIT,
                "原生备份解压后超过 64 MiB",
                throwIllegalArgument = true,
            )
            val raw = Utf8ValidatingInputStream(limited)
            val root = json.decodeFromStream(serializer, raw)
            raw.drainBackupStream()
            require(root.size == 1) { "原生备份封装无效" }
            root.single().also(::validate).sorted()
        }
    }

    private fun validate(payload: NativeBackup) {
        require(payload.format == FORMAT && payload.version == 1) { "原生备份版本不受支持" }
        val ids = HashSet<String>()
        for (source in payload.sources) {
            require(ids.add(source.id) && source.id.startsWith(NATIVE_SOURCE_ID_PREFIX)) {
                "原生备份来源无效"
            }
            try {
                val definition = nativeRule(source)
                require(definition["id"] == JsonPrimitive(source.id.removePrefix(NATIVE_SOURCE_ID_PREFIX))) {
                    "原生备份来源 ID 不匹配"
                }
                require((definition["revision"] as? JsonPrimitive)?.let { !it.isString && it.longOrNull != null } == true) {
                    "修订号须为整数: revision"
                }
                NativeBookSourceV1.parse(definition)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("原生备份中的来源「${source.name}」无效：${e.message}", e)
            }
        }
        require(payload.ruleHistory.all { (id, history) ->
            id in ids && history.all(NATIVE_RULE_DIGEST::matches)
        }) { "原生备份规则历史无效" }
        ids.clear()
        for ((book, anchor) in payload.books) {
            require(ids.add(book.id) && book.id.isNotBlank() && book.type == 3 &&
                book.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true && !book.bookUrl.isNullOrBlank() &&
                book.readChapterIndex >= 0 && book.readCharOffset >= 0 &&
                (anchor == null || anchor.chapterUrl.isNotBlank())) { "原生备份书籍无效" }
        }
    }

    private val NATIVE_RULE_DIGEST = Regex("[a-f0-9]{64}")
}

/**
 * Android 设备可能在解压和解析大型原生备份时先抛 [OutOfMemoryError]，而不是普通异常。
 * 自动同步属于可恢复的后台操作，必须把它降级成同步失败，不能让错误穿透到应用的未捕获异常处理器。
 */
internal inline fun <T> withNativeBackupDecodeMemoryGuard(block: () -> T): T = try {
    block()
} catch (e: OutOfMemoryError) {
    throw IOException("原生备份太大，本机内存不足以解析，本次同步已跳过", e)
}

private fun NativeBackup.sorted() = copy(sources = sources.sortedBy { it.id }, books = books.sortedBy { it.book.id })

internal fun nativeRule(source: BackupSource): JsonObject =
    NativeBackupCodec.json.parseToJsonElement(source.json) as? JsonObject
        ?: throw IllegalArgumentException("规则须为 JSON 对象")

enum class NativeConflictChoice { LOCAL, REMOTE }

data class NativeResolution(val choice: NativeConflictChoice, val token: String)

class NativeBackupConflict(val sourceNames: List<String>, val token: String) :
    IOException("原生来源在两端都有修改：${sourceNames.joinToString("、")}。请选择保留本机或远端规则。")

object NativeBackupMerge {
    fun merge(
        local: NativeBackup,
        remote: NativeBackup,
        base: NativeBackup? = null,
        resolution: NativeResolution? = null,
        metrics: SyncMetrics? = null,
    ): NativeBackup {
        val left = local.sources.associateBy { it.id }
        val right = remote.sources.associateBy { it.id }
        val previous = base?.sources?.associateBy { it.id }.orEmpty()
        val conflicts = mutableListOf<String>()
        val fingerprint = MessageDigest.getInstance("SHA-256")
        val sources = (left.keys + right.keys).sorted().map { id ->
            val l = left[id] ?: return@map right.getValue(id)
            val r = right[id] ?: return@map l
            val before = previous[id]
            val lRule = nativeRule(l)
            val rRule = nativeRule(r)
            val baseRule = before?.let(::nativeRule)
            val rule = when {
                lRule == rRule -> if (l.json <= r.json) l else r
                lRule == baseRule && revision(rRule) > revision(lRule) -> r
                rRule == baseRule && revision(lRule) > revision(rRule) -> l
                else -> {
                    conflicts += l.name.ifBlank { id }
                    for (part in listOf(id, l.json, r.json)) {
                        fingerprint.update(part.toByteArray().size.toString().toByteArray())
                        fingerprint.update(':'.code.toByte())
                        fingerprint.update(part.toByteArray())
                    }
                    when (resolution?.choice) {
                        NativeConflictChoice.LOCAL -> resolvedRule(l, r)
                        NativeConflictChoice.REMOTE -> resolvedRule(r, l)
                        null -> l
                    }
                }
            }
            rule.copy(
                enabled = choose(l.enabled, r.enabled, before?.enabled, l.updatedAt, r.updatedAt),
                groupName = choose(l.groupName, r.groupName, before?.groupName, l.updatedAt, r.updatedAt),
                sortOrder = choose(l.sortOrder, r.sortOrder, before?.sortOrder, l.updatedAt, r.updatedAt),
                deleted = choose(l.deleted, r.deleted, before?.deleted, 0, 0),
                updatedAt = maxOf(l.updatedAt, r.updatedAt),
            )
        }
        if (conflicts.isNotEmpty()) {
            val token = fingerprint.digest().joinToString("") { "%02x".format(it) }
            if (resolution?.token != token) throw NativeBackupConflict(conflicts, token)
        }
        val leftBooks = local.books.associateBy { it.book.id }
        val rightBooks = remote.books.associateBy { it.book.id }
        val oldBooks = base?.books?.associateBy { it.book.id }.orEmpty()
        val books = (leftBooks.keys + rightBooks.keys).sorted().map { id ->
            val l = leftBooks[id] ?: return@map rightBooks.getValue(id).clearDeletedProgress()
            val r = rightBooks[id] ?: return@map l.clearDeletedProgress()
            mergeBook(l, r, oldBooks[id], metrics = metrics)
        }
        return NativeBackup(sources = sources, books = books)
    }

    internal fun resolvedRule(chosen: BackupSource, other: BackupSource): BackupSource {
        val a = nativeRule(chosen)
        val b = nativeRule(other)
        val revision = maxOf(revision(a), revision(b))
        require(revision < Long.MAX_VALUE) { "来源修订号超过可合并范围" }
        return chosen.copy(json = JsonObject(a + ("revision" to JsonPrimitive(revision + 1))).toString())
    }

    internal fun revision(rule: JsonObject): Long = (rule.getValue("revision") as JsonPrimitive).longOrNull!!

    internal fun mergeBook(
        l: NativeBackupBook, r: NativeBackupBook, base: NativeBackupBook?, replica: Boolean = false,
        metrics: SyncMetrics? = null,
    ): NativeBackupBook {
        val a = l.book
        val b = r.book
        val before = base?.book
        val leftStamp = if (replica) a.updatedAt else 0
        val rightStamp = if (replica) b.updatedAt else 0
        val deleted = choose(a.deleted, b.deleted, before?.deleted, leftStamp, rightStamp)
        val removed = choose(a.removedFromShelf, b.removedFromShelf, before?.removedFromShelf, leftStamp, rightStamp)
        val meta = when {
            a.updatedAt > b.updatedAt -> a
            a.updatedAt < b.updatedAt -> b
            compareValuesBy(a, b, { it.title }, { it.author }, { it.customAuthor.orEmpty() },
                { it.rating }, { it.groupName }, { it.hidden },
                { it.intro.orEmpty() }, { it.coverUrl.orEmpty() }) >= 0 -> a
            else -> b
        }
        // 迁入章名首次对齐不会改变 readAt。同一来源的同一时刻优先采用已定位的章节，
        // 即使它在新目录里的序号更小。墓碑不能给重新入架的记录提供位置。
        val pos = when {
            a.deleted != b.deleted -> if (a.deleted == deleted) l else r
            compareValuesBy(l, r, { it.book.readAt }, { it.book.sourceId.orEmpty() },
                { it.book.bookUrl.orEmpty() }, { it.anchor != null }, { it.book.readChapterIndex },
                { it.book.readCharOffset }, { it.anchor?.chapterUrl.orEmpty() }, { it.anchor?.textHash.orEmpty() },
                { it.book.tocUrl.orEmpty() }, { it.book.totalChapters }, { it.book.pendingChapterTitle }) >= 0 -> l
            else -> r
        }
        metrics?.position(a, b, pos.book, replica = replica)
        return NativeBackupBook(
            meta.copy(
                sourceId = pos.book.sourceId, bookUrl = pos.book.bookUrl, tocUrl = pos.book.tocUrl,
                totalChapters = pos.book.totalChapters,
                readAt = pos.book.readAt, readChapterIndex = pos.book.readChapterIndex, readCharOffset = pos.book.readCharOffset,
                pendingChapterTitle = pos.book.pendingChapterTitle.takeIf { pos.anchor == null },
                addedAt = listOf(a.addedAt, b.addedAt).filter { it > 0 }.minOrNull() ?: 0,
                deleted = deleted, removedFromShelf = removed,
            ),
            pos.anchor,
        ).clearDeletedProgress()
    }

    private fun <T : Comparable<T>> choose(l: T, r: T, base: T?, lat: Long, rat: Long): T = when {
        l == r -> l
        l == base -> r
        r == base -> l
        lat > rat -> l
        rat > lat -> r
        l >= r -> l
        else -> r
    }
}
