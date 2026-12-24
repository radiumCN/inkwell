package com.radium.inkwell.core.webdav

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

const val TAG_BACKUP_PATH = "inkwell/tags-backup-v1.json.gz"
const val TAG_BACKUP_MAX_BYTES = 8 * 1024 * 1024
private const val TAG_BACKUP_DECODED_LIMIT = 32 * 1024 * 1024
private const val TAG_BACKUP_FORMAT = "inkwell.tag-backup"

@Serializable
data class BackupTagGroup(
    val id: String,
    val name: String,
    val sortOrder: Int = 0,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
)

@Serializable
data class BackupTag(
    val id: String,
    val groupId: String = "",
    val name: String,
    val sortOrder: Int = 0,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
)

@Serializable
data class BackupBookTag(
    val bookId: String,
    val tagId: String,
    val deleted: Boolean = false,
    val updatedAt: Long = 0L,
)

@Serializable
data class TagBackup(
    @Required val format: String = TAG_BACKUP_FORMAT,
    @Required val version: Int = 1,
    @Required val groups: List<BackupTagGroup> = emptyList(),
    @Required val tags: List<BackupTag> = emptyList(),
    @Required val bookTags: List<BackupBookTag> = emptyList(),
) {
    val isEmpty: Boolean
        get() = groups.isEmpty() && tags.isEmpty() && bookTags.isEmpty()

    fun canonical(): TagBackup = copy(
        groups = groups.sortedBy { it.id },
        tags = tags.sortedBy { it.id },
        bookTags = bookTags.sortedWith(compareBy<BackupBookTag> { it.bookId }.thenBy { it.tagId }),
    )
}

object TagBackupCodec {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun encode(payload: TagBackup): ByteArray = withBackupEncodeMemoryGuard {
        validate(payload)
        encodeBackupGzip(
            rawLimit = TAG_BACKUP_DECODED_LIMIT,
            rawLimitMessage = "标签备份解压后超过 32 MiB",
            compressedLimit = TAG_BACKUP_MAX_BYTES,
            compressedLimitMessage = "标签备份超过 8 MiB",
        ) { output ->
            json.encodeToStream(TagBackup.serializer(), payload.canonical(), output)
        }
    }

    fun decode(bytes: ByteArray): TagBackup {
        if (bytes.size > TAG_BACKUP_MAX_BYTES) {
            throw BackupLimitExceededException("标签备份超过 8 MiB")
        }
        return decode(bytes.inputStream())
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun decode(input: InputStream): TagBackup = withTagBackupDecodeMemoryGuard {
        GZIPInputStream(input).use { gzip ->
            val limited = LimitedBackupInputStream(
                gzip,
                TAG_BACKUP_DECODED_LIMIT,
                "标签备份解压后超过 32 MiB",
                throwIllegalArgument = true,
            )
            val raw = Utf8ValidatingInputStream(limited)
            val payload = json.decodeFromStream(TagBackup.serializer(), raw)
            raw.drainBackupStream()
            validate(payload)
            payload.canonical()
        }
    }

    private fun validate(payload: TagBackup) {
        require(payload.format == TAG_BACKUP_FORMAT && payload.version == 1) {
            "标签备份版本不受支持"
        }
        val groupIds = HashSet<String>(payload.groups.size)
        for (group in payload.groups) {
            require(group.id.isNotBlank() && groupIds.add(group.id)) {
                "标签备份中的分组记录无效"
            }
        }
        val tagIds = HashSet<String>(payload.tags.size)
        for (tag in payload.tags) {
            require(tag.id.isNotBlank() && tagIds.add(tag.id)) {
                "标签备份中的标签记录无效"
            }
        }
        val edgeKeys = HashSet<Pair<String, String>>(payload.bookTags.size)
        for (edge in payload.bookTags) {
            require(
                edge.bookId.isNotBlank() &&
                    edge.tagId.isNotBlank() &&
                    edgeKeys.add(edge.bookId to edge.tagId)
            ) {
                "标签备份中的书籍关联无效"
            }
        }
    }
}

/**
 * Commutative, associative, idempotent LWW merge for tag groups, tags, and per-edge book-tag links.
 * Ties on equal [updatedAt] break deterministically (tombstone wins over live, then canonical field order),
 * ensuring multi-device self-hosted merges converge identically regardless of read order.
 */
object TagBackupMerge {
    fun merge(local: TagBackup, remote: TagBackup): TagBackup {
        val groups = mergeByKey(
            local = local.groups,
            remote = remote.groups,
            keyOf = { it.id },
            choose = ::pickGroup,
        )
        val tags = mergeByKey(
            local = local.tags,
            remote = remote.tags,
            keyOf = { it.id },
            choose = ::pickTag,
        )
        val bookTags = mergeByKey(
            local = local.bookTags,
            remote = remote.bookTags,
            keyOf = { it.bookId to it.tagId },
            choose = ::pickBookTag,
        )
        return TagBackup(groups = groups, tags = tags, bookTags = bookTags).canonical()
    }

    fun mergeAll(local: TagBackup, remotes: List<TagBackup>): TagBackup =
        remotes.fold(local.canonical(), ::merge)

    private inline fun <K, V> mergeByKey(
        local: List<V>,
        remote: List<V>,
        keyOf: (V) -> K,
        choose: (V, V) -> V,
    ): List<V> {
        val merged = LinkedHashMap<K, V>(local.size + remote.size)
        for (item in local) {
            val key = keyOf(item)
            val prev = merged[key]
            merged[key] = if (prev == null) item else choose(prev, item)
        }
        for (item in remote) {
            val key = keyOf(item)
            val prev = merged[key]
            merged[key] = if (prev == null) item else choose(prev, item)
        }
        return merged.values.toList()
    }

    private fun pickGroup(a: BackupTagGroup, b: BackupTagGroup): BackupTagGroup {
        if (a.updatedAt != b.updatedAt) return if (a.updatedAt > b.updatedAt) a else b
        if (a.deleted != b.deleted) return if (a.deleted) a else b
        val nameCmp = a.name.compareTo(b.name)
        if (nameCmp != 0) return if (nameCmp > 0) a else b
        return if (a.sortOrder >= b.sortOrder) a else b
    }

    private fun pickTag(a: BackupTag, b: BackupTag): BackupTag {
        if (a.updatedAt != b.updatedAt) return if (a.updatedAt > b.updatedAt) a else b
        if (a.deleted != b.deleted) return if (a.deleted) a else b
        val groupCmp = a.groupId.compareTo(b.groupId)
        if (groupCmp != 0) return if (groupCmp > 0) a else b
        val nameCmp = a.name.compareTo(b.name)
        if (nameCmp != 0) return if (nameCmp > 0) a else b
        return if (a.sortOrder >= b.sortOrder) a else b
    }

    private fun pickBookTag(a: BackupBookTag, b: BackupBookTag): BackupBookTag {
        if (a.updatedAt != b.updatedAt) return if (a.updatedAt > b.updatedAt) a else b
        if (a.deleted != b.deleted) return if (a.deleted) a else b
        return a
    }
}

internal inline fun <T> withTagBackupDecodeMemoryGuard(block: () -> T): T = try {
    block()
} catch (e: OutOfMemoryError) {
    throw IOException("标签备份太大，本机内存不足以解析，本次同步已跳过", e)
}
