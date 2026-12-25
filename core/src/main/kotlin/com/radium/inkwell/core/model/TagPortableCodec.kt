package com.radium.inkwell.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

const val TAG_PORTABLE_FORMAT = "inkwell.tags"
const val TAG_PORTABLE_VERSION = 1

class TagPortableFormatException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

@Serializable
data class PortableTagGroup(
    val name: String,
    val sortOrder: Int = 0,
    val tags: List<String> = emptyList(),
)

@Serializable
data class PortableBookTagRef(
    /** 空字符串表示未分组。 */
    val group: String = "",
    val name: String,
)

@Serializable
data class PortableBookAssignment(
    val title: String,
    val author: String = "",
    val tags: List<PortableBookTagRef> = emptyList(),
)

/**
 * 面向用户的明文可读标签交换格式：
 * - 支持仅导出标签体系（分组 + 标签名 + 组内顺序），用于分享分类方案；
 * - 可选附带书籍关联（按 `title + author` 逻辑身份匹配，不依赖本机 UUID），用于跨书架迁移。
 */
@Serializable
data class PortableTagBundle(
    val format: String = TAG_PORTABLE_FORMAT,
    val version: Int = TAG_PORTABLE_VERSION,
    val exportedAt: Long = 0L,
    val groups: List<PortableTagGroup> = emptyList(),
    val ungroupedTags: List<String> = emptyList(),
    val bookAssignments: List<PortableBookAssignment> = emptyList(),
) {
    val totalTagCount: Int
        get() = groups.sumOf { it.tags.size } + ungroupedTags.size
}

object TagPortableCodec {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(bundle: PortableTagBundle): String = json.encodeToString(normalize(bundle))

    fun decode(raw: String): PortableTagBundle {
        val text = raw.trim()
        if (text.isEmpty()) throw TagPortableFormatException("标签文件内容为空")
        val parsed = try {
            json.decodeFromString<PortableTagBundle>(text)
        } catch (e: Exception) {
            throw TagPortableFormatException("无法解析标签 JSON：${e.message?.take(80) ?: "格式无效"}", e)
        }
        if (parsed.format != TAG_PORTABLE_FORMAT) {
            throw TagPortableFormatException("不是 Inkwell 标签文件（format=${parsed.format}）")
        }
        if (parsed.version != TAG_PORTABLE_VERSION) {
            throw TagPortableFormatException("不支持的标签文件版本：${parsed.version}")
        }
        val normalized = normalize(parsed)
        if (normalized.groups.isEmpty() && normalized.ungroupedTags.isEmpty() && normalized.bookAssignments.isEmpty()) {
            throw TagPortableFormatException("文件中没有可导入的标签或分组")
        }
        return normalized
    }

    private fun normalize(bundle: PortableTagBundle): PortableTagBundle {
        val seenGroups = LinkedHashMap<String, Pair<Int, LinkedHashSet<String>>>()
        bundle.groups.sortedBy { it.sortOrder }.forEachIndexed { idx, group ->
            val groupName = group.name.trim()
            if (groupName.isEmpty()) return@forEachIndexed
            val entry = seenGroups.getOrPut(groupName) { idx to LinkedHashSet() }
            for (tag in group.tags) {
                val trimmed = tag.trim()
                if (trimmed.isNotEmpty()) entry.second.add(trimmed)
            }
        }
        val normalizedGroups = seenGroups.entries.mapIndexed { idx, (name, pair) ->
            PortableTagGroup(name = name, sortOrder = idx, tags = pair.second.toList())
        }
        val normalizedUngrouped = bundle.ungroupedTags
            .map { it.trim() }
            .filterTo(LinkedHashSet()) { it.isNotEmpty() }
            .toList()
        val normalizedAssignments = bundle.bookAssignments.mapNotNull { assignment ->
            val title = assignment.title.trim()
            if (title.isEmpty()) return@mapNotNull null
            val author = assignment.author.trim()
            val refs = assignment.tags.mapNotNull { ref ->
                val tagName = ref.name.trim()
                if (tagName.isEmpty()) null else PortableBookTagRef(group = ref.group.trim(), name = tagName)
            }.distinct()
            if (refs.isEmpty()) null else PortableBookAssignment(title = title, author = author, tags = refs)
        }
        return PortableTagBundle(
            format = TAG_PORTABLE_FORMAT,
            version = TAG_PORTABLE_VERSION,
            exportedAt = bundle.exportedAt,
            groups = normalizedGroups,
            ungroupedTags = normalizedUngrouped,
            bookAssignments = normalizedAssignments,
        )
    }
}
