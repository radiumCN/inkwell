package com.radium.inkwell.data.repo

import androidx.room3.withWriteTransaction
import com.radium.inkwell.core.model.PortableTagBundle
import com.radium.inkwell.core.model.UNGROUPED_TAG_GROUP_ID
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.dao.TagDao
import com.radium.inkwell.data.db.entity.BookEntity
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

    /** 只删除用户确认过且仍在组内的标签。未展示的标签和确认后新加入的标签移至未分组。 */
    suspend fun deleteGroup(groupId: String, confirmedTagIds: Set<String>) {
        db.withWriteTransaction {
            val existing = tagDao.getGroupById(groupId)?.takeUnless { it.deleted }
                ?: return@withWriteTransaction
            val ts = nextTimestamp(existing.updatedAt)
            tagDao.upsertGroup(existing.copy(deleted = true, updatedAt = ts))
            val memberTags = tagDao.getLiveTagsInGroup(groupId)
            val (toDelete, toKeep) = memberTags.partition { it.id in confirmedTagIds }
            if (toDelete.isNotEmpty()) softDeleteTagsLocked(toDelete, ts)
            if (toKeep.isNotEmpty()) {
                val ungrouped = tagDao.getLiveTagsInGroup(UNGROUPED_TAG_GROUP_ID)
                val usedNames = ungrouped.mapTo(HashSet()) { it.name }
                var nextOrder = (ungrouped.maxOfOrNull { it.sortOrder } ?: -1) + 1
                val moved = toKeep.map { tag ->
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

    /** Reorders live tags inside [groupId] (supports both explicit groups and [UNGROUPED_TAG_GROUP_ID]). */
    suspend fun reorderTags(groupId: String, orderedTagIds: List<String>) {
        if (orderedTagIds.isEmpty()) return
        db.withWriteTransaction {
            val resolvedGroupId = resolveLiveGroupIdLocked(groupId)
            val live = tagDao.getLiveTagsInGroup(resolvedGroupId).associateBy { it.id }
            val ts = now()
            val updated = mutableListOf<TagEntity>()
            val seen = HashSet<String>(orderedTagIds.size)
            var order = 0
            for (id in orderedTagIds) {
                if (!seen.add(id)) continue
                val tag = live[id] ?: continue
                if (tag.sortOrder != order) {
                    updated += tag.copy(sortOrder = order, updatedAt = maxOf(ts, tag.updatedAt + 1))
                }
                order++
            }
            // Append any tags not present in orderedTagIds (e.g. hidden-only tags while hidden shelf is collapsed)
            // so their relative order stays deterministic and never collides.
            for (tag in live.values) {
                if (tag.id in seen) continue
                if (tag.sortOrder != order) {
                    updated += tag.copy(sortOrder = order, updatedAt = maxOf(ts, tag.updatedAt + 1))
                }
                order++
            }
            if (updated.isNotEmpty()) tagDao.upsertTags(updated)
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
    suspend fun mergeTags(sourceTagIds: Collection<String>, targetTagId: String): Int {
        val sources = sourceTagIds.distinct().filter { it != targetTagId }
        if (sources.isEmpty()) return 0
        return db.withWriteTransaction {
            val target = tagDao.getTagById(targetTagId)?.takeUnless { it.deleted }
                ?: error("目标标签不存在")
            val liveSources = tagDao.getLiveTagsByIds(sources)
            if (liveSources.isEmpty()) return@withWriteTransaction 0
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
            liveSources.size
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

    /**
     * Previews an incremental portable tag import against live groups/tags and [visibleBooks]
     * (callers MUST pass only non-hidden in-shelf books to preserve hidden-shelf privacy).
     */
    suspend fun previewPortableImport(
        bundle: PortableTagBundle,
        visibleBooks: List<BookEntity>,
    ): TagImportPreview {
        val liveGroups = tagDao.getLiveGroups()
        val liveTags = tagDao.getLiveTags()
        val groupByName = liveGroups.associateBy { it.name }
        val groupIdToName = liveGroups.associate { it.id to it.name }
        val existingTags = liveTags.mapTo(HashSet()) { tag ->
            (groupIdToName[tag.groupId] ?: "") to tag.name
        }

        val bundleGroupNames = LinkedHashSet<String>()
        val bundleTags = LinkedHashSet<Pair<String, String>>()
        for (g in bundle.groups) {
            bundleGroupNames.add(g.name)
            for (t in g.tags) bundleTags.add(g.name to t)
        }
        for (t in bundle.ungroupedTags) bundleTags.add("" to t)
        for (a in bundle.bookAssignments) {
            for (ref in a.tags) {
                if (ref.group.isNotEmpty()) bundleGroupNames.add(ref.group)
                bundleTags.add(ref.group to ref.name)
            }
        }

        val newGroups = bundleGroupNames.count { it !in groupByName }
        val newTags = bundleTags.count { it !in existingTags }
        val existingTagCount = bundleTags.size - newTags
        val bookIndex = buildVisibleBookIndex(visibleBooks)
        var matchedBooks = 0
        var unmatchedBooks = 0
        for (assignment in bundle.bookAssignments) {
            if (matchVisibleBook(assignment.title, assignment.author, bookIndex) != null) matchedBooks++
            else unmatchedBooks++
        }
        return TagImportPreview(
            bundle = bundle,
            newGroupCount = newGroups,
            newTagCount = newTags,
            existingTagCount = existingTagCount,
            matchedBookCount = matchedBooks,
            unmatchedBookCount = unmatchedBooks,
        )
    }

    /**
     * Incrementally imports [bundle] in a single transaction:
     * - Reuses existing same-name groups and tags; never deletes or overwrites existing data.
     * - Attaches matched book assignments strictly against [visibleBooks] (non-hidden).
     */
    suspend fun importPortable(
        bundle: PortableTagBundle,
        visibleBooks: List<BookEntity>,
    ): TagImportResult {
        val bookIndex = buildVisibleBookIndex(visibleBooks)
        return db.withWriteTransaction {
            val ts = now()
            val liveGroups = tagDao.getLiveGroups()
            val groupByName = liveGroups.associateByTo(LinkedHashMap()) { it.name }
            var nextGroupOrder = (liveGroups.maxOfOrNull { it.sortOrder } ?: -1) + 1
            val groupsToUpsert = mutableListOf<TagGroupEntity>()
            var addedGroups = 0

            fun ensureGroup(name: String): String {
                val trimmed = name.trim()
                if (trimmed.isEmpty()) return UNGROUPED_TAG_GROUP_ID
                groupByName[trimmed]?.let { return it.id }
                val created = TagGroupEntity(
                    id = UUID.randomUUID().toString(),
                    name = trimmed,
                    sortOrder = nextGroupOrder++,
                    updatedAt = ts,
                    deleted = false,
                )
                groupByName[trimmed] = created
                groupsToUpsert += created
                addedGroups++
                return created.id
            }

            val liveTags = tagDao.getLiveTags()
            val tagByGroupAndName = HashMap<Pair<String, String>, TagEntity>(liveTags.size)
            val nextOrderByGroup = HashMap<String, Int>()
            for (tag in liveTags) {
                val gid = if (tag.groupId.isNotEmpty() && liveGroups.any { it.id == tag.groupId }) {
                    tag.groupId
                } else {
                    UNGROUPED_TAG_GROUP_ID
                }
                tagByGroupAndName[gid to tag.name] = tag
                val next = tag.sortOrder + 1
                if (next > (nextOrderByGroup[gid] ?: 0)) nextOrderByGroup[gid] = next
            }
            val tagsToUpsert = mutableListOf<TagEntity>()
            var addedTags = 0

            fun ensureTag(groupName: String, tagName: String): TagEntity {
                val gid = ensureGroup(groupName)
                val trimmedName = tagName.trim()
                tagByGroupAndName[gid to trimmedName]?.let { return it }
                val order = nextOrderByGroup[gid] ?: 0
                nextOrderByGroup[gid] = order + 1
                val created = TagEntity(
                    id = UUID.randomUUID().toString(),
                    groupId = gid,
                    name = trimmedName,
                    sortOrder = order,
                    updatedAt = ts,
                    deleted = false,
                )
                tagByGroupAndName[gid to trimmedName] = created
                tagsToUpsert += created
                addedTags++
                return created
            }

            for (group in bundle.groups) {
                ensureGroup(group.name)
                for (tagName in group.tags) ensureTag(group.name, tagName)
            }
            for (tagName in bundle.ungroupedTags) {
                ensureTag("", tagName)
            }

            val desiredEdges = LinkedHashSet<Pair<String, String>>()
            val matchedBookIds = LinkedHashSet<String>()
            var unmatched = 0
            for (assignment in bundle.bookAssignments) {
                val book = matchVisibleBook(assignment.title, assignment.author, bookIndex)
                if (book == null) unmatched++
                for (ref in assignment.tags) {
                    val tag = ensureTag(ref.group, ref.name)
                    if (book != null) {
                        desiredEdges.add(book.id to tag.id)
                        matchedBookIds.add(book.id)
                    }
                }
            }

            if (groupsToUpsert.isNotEmpty()) tagDao.upsertGroups(groupsToUpsert)
            if (tagsToUpsert.isNotEmpty()) tagDao.upsertTags(tagsToUpsert)

            var addedEdges = 0
            if (desiredEdges.isNotEmpty()) {
                val bookIds = desiredEdges.map { it.first }.distinct()
                val tagIds = desiredEdges.map { it.second }.distinct()
                val existing = tagDao.getBookTags(bookIds, tagIds)
                    .associateBy { it.bookId to it.tagId }
                val edgesToUpsert = desiredEdges.mapNotNull { pair ->
                    val prev = existing[pair]
                    if (prev != null && !prev.deleted) null
                    else BookTagEntity(
                        bookId = pair.first,
                        tagId = pair.second,
                        deleted = false,
                        updatedAt = maxOf(ts, (prev?.updatedAt ?: 0L) + 1),
                    )
                }
                if (edgesToUpsert.isNotEmpty()) {
                    tagDao.upsertBookTags(edgesToUpsert)
                    addedEdges = edgesToUpsert.size
                }
            }

            TagImportResult(
                addedGroups = addedGroups,
                addedTags = addedTags,
                linkedBooks = matchedBookIds.size,
                addedEdges = addedEdges,
                unmatchedBooks = unmatched,
            )
        }
    }

    private data class VisibleBookIndex(
        val byRawKey: Map<Pair<String, String>, BookEntity>,
        val byDisplayKey: Map<Pair<String, String>, BookEntity>,
        val byTitleOnly: Map<String, BookEntity?>,
    )

    private fun buildVisibleBookIndex(visibleBooks: List<BookEntity>): VisibleBookIndex {
        val raw = HashMap<Pair<String, String>, BookEntity>(visibleBooks.size)
        val display = HashMap<Pair<String, String>, BookEntity>(visibleBooks.size)
        val byTitle = HashMap<String, BookEntity?>(visibleBooks.size)
        for (book in visibleBooks) {
            if (book.deleted || !book.inShelf || book.hidden) continue
            raw.putIfAbsent(bookKey(book.title, book.author), book)
            display.putIfAbsent(bookKey(book.displayTitle, book.displayAuthor), book)
            val t = book.title.trim()
            if (t.isNotEmpty()) {
                byTitle[t] = if (t in byTitle) null else book
            }
        }
        return VisibleBookIndex(raw, display, byTitle)
    }

    private fun matchVisibleBook(title: String, author: String, index: VisibleBookIndex): BookEntity? {
        val key = bookKey(title, author)
        index.byRawKey[key]?.let { return it }
        index.byDisplayKey[key]?.let { return it }
        if (key.second.isEmpty()) {
            index.byTitleOnly[key.first]?.let { return it }
        }
        return null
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

data class TagImportPreview(
    val bundle: PortableTagBundle,
    val newGroupCount: Int,
    val newTagCount: Int,
    val existingTagCount: Int,
    val matchedBookCount: Int,
    val unmatchedBookCount: Int,
)

data class TagImportResult(
    val addedGroups: Int,
    val addedTags: Int,
    val linkedBooks: Int,
    val addedEdges: Int,
    val unmatchedBooks: Int,
)
