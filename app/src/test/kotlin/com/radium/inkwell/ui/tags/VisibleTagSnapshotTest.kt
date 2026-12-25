package com.radium.inkwell.ui.tags

import com.radium.inkwell.core.model.BookTagFilter
import com.radium.inkwell.core.model.UNGROUPED_TAG_GROUP_ID
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookTagEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.TagEntity
import com.radium.inkwell.data.db.entity.TagGroupEntity
import com.radium.inkwell.ui.bookshelf.bookshelfContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VisibleTagSnapshotTest {

    private fun book(
        id: String,
        groupName: String = "",
        hidden: Boolean = false,
        readAt: Long = 0L,
    ) = BookEntity(
        id = id,
        type = BookType.LOCAL_TXT,
        title = "Book $id",
        groupName = groupName,
        hidden = hidden,
        readAt = readAt,
        addedAt = 100L,
        updatedAt = 100L,
        inShelf = true,
        deleted = false,
    )

    @Test
    fun `hidden-only tags are completely invisible when showHidden is false and reappear when true`() {
        val books = listOf(
            book("pub1", groupName = "在追"),
            book("hid1", groupName = "在追", hidden = true),
        )
        val groups = listOf(TagGroupEntity("g1", "题材", 0))
        val tags = listOf(
            TagEntity("t_shared", "g1", "玄幻", 0),
            TagEntity("t_hidden_only", "g1", "私密标签", 1),
            TagEntity("t_empty", "g1", "预建空标签", 2),
        )
        val edges = listOf(
            BookTagEntity("pub1", "t_shared"),
            BookTagEntity("hid1", "t_shared"),
            BookTagEntity("hid1", "t_hidden_only"),
        )

        val collapsed = buildVisibleTagSnapshot(books, groups, tags, edges, showHidden = false)
        assertEquals(setOf("t_shared", "t_empty"), collapsed.visibleTagIds)
        assertFalse("t_hidden_only" in collapsed.visibleTagIds)
        // Count on shared tag MUST NOT include hidden book
        assertEquals(1, collapsed.tagById.getValue("t_shared").visibleBookCount)
        assertEquals(0, collapsed.tagById.getValue("t_empty").visibleBookCount)

        val revealed = buildVisibleTagSnapshot(books, groups, tags, edges, showHidden = true)
        assertEquals(setOf("t_shared", "t_hidden_only", "t_empty"), revealed.visibleTagIds)
        assertEquals(2, revealed.tagById.getValue("t_shared").visibleBookCount)
        assertEquals(1, revealed.tagById.getValue("t_hidden_only").visibleBookCount)
    }

    @Test
    fun `bookshelfContent combines bookshelf group and tag filter orthogonally and prunes on collapse`() {
        val books = listOf(
            book("b1", groupName = "在追", readAt = 1000L),
            book("b2", groupName = "在追"),
            book("b3", groupName = "囤书"),
            book("b4", groupName = "在追", hidden = true),
        )
        val groups = listOf(
            TagGroupEntity("g_genre", "题材", 0),
            TagGroupEntity("g_status", "状态", 1),
        )
        val tags = listOf(
            TagEntity("t_xuanhuan", "g_genre", "玄幻", 0),
            TagEntity("t_kehuan", "g_genre", "科幻", 1),
            TagEntity("t_finished", "g_status", "已完结", 0),
            TagEntity("t_secret", "g_genre", "密藏", 2),
        )
        val edges = listOf(
            BookTagEntity("b1", "t_xuanhuan"),
            BookTagEntity("b1", "t_finished"),
            BookTagEntity("b2", "t_kehuan"),
            BookTagEntity("b3", "t_xuanhuan"),
            BookTagEntity("b3", "t_finished"),
            BookTagEntity("b4", "t_secret"),
        )

        // Orthogonal: group "在追" AND (xuanhuan OR kehuan) AND finished -> only b1
        val filter = BookTagFilter(includedTagIds = setOf("t_xuanhuan", "t_kehuan", "t_finished"))
        val content = bookshelfContent(
            allBooks = books,
            group = "在追",
            showHidden = false,
            frozen = null,
            tagGroups = groups,
            tags = tags,
            bookTags = edges,
            tagFilter = filter,
        )
        assertEquals(listOf("b1"), content.books.map { it.id })
        assertEquals(listOf("b1", "b2"), content.booksInGroup.map { it.id })
        assertNull(content.continuingBook)

        // When hidden shelf collapses while filtering on a hidden-only tag, filter is pruned immediately
        val secretFilter = BookTagFilter(includedTagIds = setOf("t_secret"))
        val collapsedContent = bookshelfContent(
            allBooks = books,
            group = null,
            showHidden = false,
            frozen = null,
            tagGroups = groups,
            tags = tags,
            bookTags = edges,
            tagFilter = secretFilter,
        )
        assertFalse(collapsedContent.tagFilter.isActive)
        assertEquals(listOf("b1", "b2", "b3"), collapsedContent.books.map { it.id })
    }

    @Test
    fun `tags whose group was deleted fall back to ungrouped bucket`() {
        val books = listOf(book("b1"))
        val groups = listOf(TagGroupEntity("g_deleted", "已删组", 0, deleted = true))
        val tags = listOf(TagEntity("t1", "g_deleted", "孤儿标签", 0))
        val edges = listOf(BookTagEntity("b1", "t1"))

        val snap = buildVisibleTagSnapshot(books, groups, tags, edges, showHidden = false)
        assertEquals(UNGROUPED_TAG_GROUP_ID, snap.tagToGroup["t1"])
        assertEquals(1, snap.filterSections.size)
        assertTrue(snap.filterSections.single().isUngrouped)
    }
}
