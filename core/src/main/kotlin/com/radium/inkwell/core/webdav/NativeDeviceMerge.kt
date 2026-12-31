package com.radium.inkwell.core.webdav

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** 用规则版本的内容摘要记录祖先，离线设备的旧规则不会反复触发同一个冲突。 */
internal fun mergeNativeDevices(
    local: NativeBackup,
    remote: List<NativeBackup>,
    base: NativeBackup?,
    resolution: NativeResolution?,
    metrics: SyncMetrics? = null,
): NativeBackup {
    val copies = listOf(local) + remote
    val mine = local.sources.associateBy { it.id }
    val before = base?.sources?.associateBy { it.id }.orEmpty()
    val history = sortedMapOf<String, List<String>>()
    val conflicts = mutableListOf<String>()
    val fingerprint = StringBuilder()
    val sources = copies.flatMap { snapshot ->
        snapshot.sources.map { it to snapshot.ruleHistory[it.id].orEmpty() }
    }.groupBy { it.first.id }.toSortedMap().map { (id, entries) ->
        val candidates = entries.map { NativeRuleHead(it.first) }
        val prior = before[id]?.let(::NativeRuleHead)
        val current = mine[id]?.let(::NativeRuleHead)
        val ancestors = entries.flatMapTo(mutableSetOf()) { it.second }
        if (prior != null && current != null) {
            if (current.hash == prior.hash) ancestors += base?.ruleHistory?.get(id).orEmpty()
            if (current.revision > prior.revision) {
                ancestors += prior.hash
                ancestors += base?.ruleHistory?.get(id).orEmpty()
            }
        }
        val active = candidates.distinctBy { it.hash }.filter { it.hash !in ancestors }
            .sortedWith(compareByDescending<NativeRuleHead> { it.revision }.thenBy { it.hash })
        require(active.isNotEmpty()) { "原生来源规则历史无效" }
        val head = active.first()
        val chosen = if (active.size == 1) head.source else {
            val personal = current ?: head
            conflicts += personal.source.name.ifBlank { id }
            fingerprint.part('s', id).append(personal.hash)
            active.map { it.hash }.sorted().forEach { fingerprint.append(it) }
            fingerprint.append(';')
            ancestors += active.map { it.hash }
            val winner = if (resolution?.choice == NativeConflictChoice.REMOTE) {
                active.first { it.hash != personal.hash }
            } else personal
            val latest = candidates.maxBy { it.revision }
            NativeBackupMerge.resolvedRule(winner.source, latest.source)
        }
        if (ancestors.isNotEmpty()) history[id] = ancestors.sorted()
        val meta = entries.map { it.first }.maxWith(compareBy(
            { it.updatedAt }, { it.deleted }, { it.enabled }, { it.sortOrder }, { it.groupName },
        ))
        chosen.copy(
            enabled = meta.enabled, groupName = meta.groupName, sortOrder = meta.sortOrder,
            deleted = meta.deleted, updatedAt = meta.updatedAt,
        )
    }
    if (conflicts.isNotEmpty()) {
        val token = fingerprint.toString().toByteArray().backupDigest()
        if (resolution?.token != token) throw NativeBackupConflict(conflicts, token)
    }
    val books = sortedMapOf<String, NativeBackupBook>()
    for (snapshot in copies) for (book in snapshot.books) {
        val previous = books[book.book.id]
        books[book.book.id] = if (previous == null) book.clearDeletedProgress()
            else NativeBackupMerge.mergeBook(previous, book, null, replica = true, metrics = metrics)
    }
    return NativeBackup(sources = sources, books = books.values.toList(), ruleHistory = history)
}

private class NativeRuleHead(val source: BackupSource) {
    private val rule = nativeRule(source)
    val revision = NativeBackupMerge.revision(rule)
    val hash = buildString { appendRule(rule) }.toByteArray().backupDigest()
}

private fun StringBuilder.part(kind: Char, value: String): StringBuilder =
    append(kind).append(value.toByteArray().size).append(':').append(value)

/** Length-prefixed UTF-8 atoms and UTF-16 key order are shared with the Web implementation. */
private fun StringBuilder.appendRule(value: JsonElement) {
    when (value) {
        is JsonObject -> {
            append('{')
            for ((key, child) in value.toSortedMap()) {
                part('k', key)
                appendRule(child)
            }
            append('}')
        }
        is JsonArray -> {
            append('[')
            value.forEach { appendRule(it) }
            append(']')
        }
        is JsonPrimitive -> part(if (value.isString) 's' else 'p', value.content)
    }
}
