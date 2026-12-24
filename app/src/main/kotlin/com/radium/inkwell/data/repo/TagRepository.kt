package com.radium.inkwell.data.repo

import androidx.room3.withWriteTransaction
import com.radium.inkwell.core.model.UNGROUPED_TAG_GROUP_ID
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.dao.TagDao
import com.radium.inkwell.data.db.entity.BookTagEntity
import com.radium.inkwell.data.db.entity.TagEntity
import com.radium.inkwell.data.db.entity.TagGroupEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

class TagRepository(
    private val db: InkwellDb,
    private val tagDao: TagDao,
) {
    val groups: Flow<List<TagGroupEntity>> = tagDao.observeGroups()
    val tags: Flow<List<TagEntity>> = tagDao.observeTags()
    val bookTags: Flow<List<BookTagEntity>> = tagDao.observeBookTags()

    fun observeTagIdsForBook(bookId: String): Flow<Set<String>> =
        tagDao.observeTagIdsForBook(bookId).map { it.toSet() }

    suspend fun createGroup(name: String): TagGroupEntity {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "请输入标签组名称" }
        return db.withWriteTransaction {
            val live = tagDao.getLiveGroups()
            require(live.none { it.name == trimmed }) { "已存在同名标签组" }
            val nextOrder = (live.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val entity = TagGroupEntity(
                id = UUID.randomUUID().toString(),
                name = trimmed,
                sortOrder = nextOrder,
                updatedAt = now(),
                deleted = false,
            )
            tagDao.upsertGroup(entity)
            entity
        }
    }

    suspend fun renameGroup(groupId: String, newName: String) {
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty()) { "请输入标签组名称" }
        db.withWriteTransaction {
            val existing = tagDao.getGroupById(groupId)?.takeUnless { it.deleted }
                ?: error("标签组不存在")
            if (existing.name == trimmed) return@withWriteTransaction
            val live = tagDao.getLiveGroups()
            require(live.none { it.id != groupId && it.name == trimmed }) { "已存在同名标签组" }
            tagDao.upsertGroup(existing.copy(name = trimmed, updatedAt = nextTimestamp(existing.updatedAt)))
        }
    }

    /**
     * Soft-deletes a tag group.
     * - [deleteTags] = false: moves all tags inside to the implicit ungrouped bucket (`""`).
     * - [deleteTags] = true: soft-deletes all tags inside AND their book-tag edges.
     */
    suspend fun deleteGroup(groupId: String, deleteTags: Boolean) {
        db.withWriteTransaction {
            val existing = tagDao.getGroupById(groupId)?.takeUnless { it.deleted }
                ?: return@withWriteTransaction
            val ts = nextTimestamp(existing.updatedAt)
            tagDao.upsertGroup(existing.copy(deleted = true, updatedAt = ts))
            val memberTags = tagDao.getLiveTagsInGroup(groupId)
            if (memberTags.isEmpty()) return@withWriteTransaction
            if (deleteTags) {
                softDeleteTagsLocked(memberTags, ts)
            } else {
                val ungrouped = tagDao.getLiveTagsInGroup(UNGROUPED_TAG_GROUP_ID)
                val usedNames = ungrouped.mapTo(HashSet()) { it.name }
                var nextOrder = (ungrouped.maxOfOrNull { it.sortOrder } ?: -1) + 1
                val moved = memberTags.map { tag ->
                    val safeName = uniqueName(tag.name, usedNames)
                    usedNames.add(safeName)
                    tag.copy(
                        groupId = UNGROUPED_TAG_GROUP_ID,
                        name = safeName,
                        sortOrder = nextOrder++,
                        updatedAt = maxOf(ts, tag.updatedAt + 1),
                    )
                }
                tagDao.upsertTags(moved)
            }
        }
    }

    suspend fun reorderGroups(orderedIds: List<String>) {
        if (orderedIds.isEmpty()) return
        db.withWriteTransaction {
            val live = tagDao.getLiveGroups().associateBy { it.id }
            val ts = now()
            val updated = mutableListOf<TagGroupEntity>()
            var order = 0
            for (id in orderedIds) {
                val group = live[id] ?: continue
                if (group.sortOrder != order) {
                    updated += group.copy(sortOrder = order, updatedAt = maxOf(ts, group.updatedAt + 1))
                }
                order++
            }
            if (updated.isNotEmpty()) tagDao.upsertGroups(updated)
        }
    }

    suspend fun createTag(name: String, groupId: String = UNGROUPED_TAG_GROUP_ID): TagEntity {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "请输入标签名称" }
        return db.withWriteTransaction {
            val resolvedGroupId = resolveLiveGroupIdLocked(groupId)
            val siblings = tagDao.getLiveTagsInGroup(resolvedGroupId)
            require(siblings.none { it.name == trimmed }) { "该分组下已存在同名标签" }
            val nextOrder = (siblings.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val entity = TagEntity(
                id = UUID.randomUUID().toString(),
                groupId = resolvedGroupId,
                name = trimmed,
                sortOrder = nextOrder,
                updatedAt = now(),
                deleted = false,
            )
            tagDao.upsertTag(entity)
            entity
        }
    }

    /**
     * Creates a tag in [groupId] (or reuses an existing live tag with the same name in that group)
     * and assigns it to all [bookIds] in a single transaction.
     */
    suspend fun createTagAndAssign(
        name: String,
        groupId: String = UNGROUPED_TAG_GROUP_ID,
        bookIds: Collection<String>,
    ): TagEntity {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "请输入标签名称" }
        return db.withWriteTransaction {
            val resolvedGroupId = resolveLiveGroupIdLocked(groupId)
            val siblings = tagDao.getLiveTagsInGroup(resolvedGroupId)
            val ts = now()
            val tag = siblings.firstOrNull { it.name == trimmed } ?: TagEntity(
                id = UUID.randomUUID().toString(),
                groupId = resolvedGroupId,
                name = trimmed,
                sortOrder = (siblings.maxOfOrNull { it.sortOrder } ?: -1) + 1,
                updatedAt = ts,
                deleted = false,
            ).also { tagDao.upsertTag(it) }

            val distinctBooks = bookIds.distinct()
            if (distinctBooks.isNotEmpty()) {
                val existing = tagDao.getBookTags(distinctBooks, listOf(tag.id))
                    .associateBy { it.bookId }
                val edges = distinctBooks.mapNotNull { bookId ->
                    val prev = existing[bookId]
                    if (prev != null && !prev.deleted) null
                    else BookTagEntity(
                        bookId = bookId,
                        tagId = tag.id,
                        deleted = false,
                        updatedAt = maxOf(ts, (prev?.updatedAt ?: 0L) + 1),
                    )
                }
                if (edges.isNotEmpty()) tagDao.upsertBookTags(edges)
            }
            tag
        }
    }

    suspend fun renameTag(tagId: String, newName: String) {
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty()) { "请输入标签名称" }
        db.withWriteTransaction {
            val existing = tagDao.getTagById(tagId)?.takeUnless { it.deleted }
                ?: error("标签不存在")
            if (existing.name == trimmed) return@withWriteTransaction
            val resolvedGroupId = resolveLiveGroupIdLocked(existing.groupId)
            val siblings = tagDao.getLiveTagsInGroup(resolvedGroupId)
            require(siblings.none { it.id != tagId && it.name == trimmed }) { "该分组下已存在同名标签" }
            tagDao.upsertTag(
                existing.copy(
                    groupId = resolvedGroupId,
                    name = trimmed,
                    updatedAt = nextTimestamp(existing.updatedAt),
                ),
            )
        }
    }

    suspend fun moveTags(tagIds: Collection<String>, targetGroupId: String) {
        val ids = tagIds.distinct()
        if (ids.isEmpty()) return
        db.withWriteTransaction {
            val resolvedTarget = resolveLiveGroupIdLocked(targetGroupId)
            val toMove = tagDao.getLiveTagsByIds(ids).filter { it.groupId != resolvedTarget }
            if (toMove.isEmpty()) return@withWriteTransaction
            val targetSiblings = tagDao.getLiveTagsInGroup(resolvedTarget)
            val existingNames = targetSiblings.mapTo(HashSet()) { it.name }
            for (tag in toMove) {
                require(tag.name !in existingNames) {
                    "目标分组已存在同名标签「${tag.name}」，请先合并或重命名"
                }
                existingNames.add(tag.name)
            }
            val ts = now()
            var nextOrder = (targetSiblings.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val updated = toMove.map { tag ->
                tag.copy(
                    groupId = resolvedTarget,
                    sortOrder = nextOrder++,
                    updatedAt = maxOf(ts, tag.updatedAt + 1),
                )
            }
            tagDao.upsertTags(updated)
        }
    }

    /** Batch soft-deletes tags and all their book-tag edges atomically. */
    suspend fun deleteTags(tagIds: Collection<String>) {
        val ids = tagIds.distinct()
        if (ids.isEmpty()) return
        db.withWriteTransaction {
            val live = tagDao.getLiveTagsByIds(ids)
            if (live.isEmpty()) return@withWriteTransaction
            softDeleteTagsLocked(live, now())
        }
    }

    /**
     * Merges [sourceTagIds] into [targetTagId]: every book carrying any source tag receives a live
     * edge to [targetTagId], and the source tags + their edges are soft-deleted atomically.
     */
    suspend fun mergeTags(sourceTagIds: Collection<String>, targetTagId: String) {
        val sources = sourceTagIds.distinct().filter { it != targetTagId }
        if (sources.isEmpty()) return
        db.withWriteTransaction {
            val target = tagDao.getTagById(targetTagId)?.takeUnless { it.deleted }
                ?: error("目标标签不存在")
            val liveSources = tagDao.getLiveTagsByIds(sources)
            if (liveSources.isEmpty()) return@withWriteTransaction
            val ts = now()
            val sourceEdges = tagDao.getLiveBookTagsForTagIds(liveSources.map { it.id })
            val affectedBookIds = sourceEdges.map { it.bookId }.distinct()
            if (affectedBookIds.isNotEmpty()) {
                val existingTargetEdges = tagDao.getBookTags(affectedBookIds, listOf(target.id))
                    .associateBy { it.bookId }
                val newTargetEdges = affectedBookIds.mapNotNull { bookId ->
                    val prev = existingTargetEdges[bookId]
                    if (prev != null && !prev.deleted) null
                    else BookTagEntity(
                        bookId = bookId,
                        tagId = target.id,
                        deleted = false,
                        updatedAt = maxOf(ts, (prev?.updatedAt ?: 0L) + 1),
                    )
                }
                if (newTargetEdges.isNotEmpty()) tagDao.upsertBookTags(newTargetEdges)
            }
            softDeleteTagsLocked(liveSources, ts)
        }
    }

    /**
     * Applies partial per-tag add/remove changes across one or more books.
     * Tags absent from [tagChanges] are left untouched (preserving indeterminate state in multi-select).
     */
    suspend fun editBookTags(bookIds: Collection<String>, tagChanges: Map<String, Boolean>) {
        val books = bookIds.distinct()
        if (books.isEmpty() || tagChanges.isEmpty()) return
        db.withWriteTransaction {
            val tagIds = tagChanges.keys.toList()
            val existing = tagDao.getBookTags(books, tagIds)
                .associateBy { it.bookId to it.tagId }
            val ts = now()
            val upserts = mutableListOf<BookTagEntity>()
            for (bookId in books) {
                for ((tagId, shouldHave) in tagChanges) {
                    val prev = existing[bookId to tagId]
                    val currentlyHas = prev != null && !prev.deleted
                    if (currentlyHas == shouldHave) continue
                    upserts += BookTagEntity(
                        bookId = bookId,
                        tagId = tagId,
                        deleted = !shouldHave,
                        updatedAt = maxOf(ts, (prev?.updatedAt ?: 0L) + 1),
                    )
                }
            }
            if (upserts.isNotEmpty()) tagDao.upsertBookTags(upserts)
        }
    }

    private suspend fun softDeleteTagsLocked(tags: List<TagEntity>, ts: Long) {
        val deletedTags = tags.map { tag ->
            tag.copy(deleted = true, updatedAt = maxOf(ts, tag.updatedAt + 1))
        }
        tagDao.upsertTags(deletedTags)
        val liveEdges = tagDao.getLiveBookTagsForTagIds(tags.map { it.id })
        if (liveEdges.isNotEmpty()) {
            tagDao.upsertBookTags(
                liveEdges.map { edge ->
                    edge.copy(deleted = true, updatedAt = maxOf(ts, edge.updatedAt + 1))
                },
            )
        }
    }

    private suspend fun resolveLiveGroupIdLocked(groupId: String): String {
        if (groupId.isEmpty()) return UNGROUPED_TAG_GROUP_ID
        val group = tagDao.getGroupById(groupId)
        return if (group != null && !group.deleted) group.id else UNGROUPED_TAG_GROUP_ID
    }

    private fun uniqueName(base: String, used: Set<String>): String {
        if (base !in used) return base
        var suffix = 2
        while ("$base ($suffix)" in used) suffix++
        return "$base ($suffix)"
    }

    private fun now(): Long = System.currentTimeMillis()
    private fun nextTimestamp(prev: Long): Long = maxOf(now(), prev + 1)
}
