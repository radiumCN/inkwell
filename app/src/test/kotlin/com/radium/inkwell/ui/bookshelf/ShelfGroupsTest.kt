package com.radium.inkwell.ui.bookshelf

import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ShelfGroups
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShelfGroupsTest {
    private val legacy = "书库 / 武侠,修真，完结"

    @Test
    fun `保留旧的单组名和目录路径，只有换行分隔不同的组`() {
        assertEquals(listOf(legacy), ShelfGroups.names(legacy))
        assertEquals(legacy, ShelfGroups.encode(listOf(legacy)))
        val encoded = ShelfGroups.encode(listOf("  追更", "", legacy, "追更 ", "  ", "收藏"))
        assertEquals("追更\n$legacy\n收藏", encoded)
        assertEquals(listOf("追更", legacy, "收藏"), ShelfGroups.names(" 追更\r\n$legacy\n\n追更\n收藏 "))
        assertEquals(encoded, ShelfGroups.encode(ShelfGroups.names(encoded)))
        assertEquals("", ShelfGroups.encode(listOf(" ", "\t")))
        assertTrue(ShelfGroups.names("  \r\n").isEmpty())
    }

    @Test
    fun `单个输入中的换行不能凭空创建额外分组`() {
        val encoded = ShelfGroups.encode(listOf("甲\n乙", "丙\r丁", "甲 乙"))
        assertEquals(listOf("甲 乙", "丙 丁"), ShelfGroups.names(encoded))
    }

    @Test
    fun `批量编辑只改点过的组，保留各书不同的归属`() {
        val edits = mapOf("待看" to false, "收藏" to true)
        val first = ShelfGroups.edit("待看\n$legacy", edits)
        val second = ShelfGroups.edit("收藏\n追更", edits)
        assertEquals("$legacy\n收藏", first)
        assertEquals("收藏\n追更", second)
        assertEquals(first, ShelfGroups.edit(first, edits))
        assertEquals(second, ShelfGroups.edit(second, emptyMap()))
        assertEquals("收藏", ShelfGroups.edit("", edits))
        assertEquals("", ShelfGroups.edit(first, mapOf(legacy to false, "收藏" to false)))
    }

    @Test
    fun `合并重复书时保留所有分组，沿用保留本的顺序并去重`() {
        val records = listOf("追更\n$legacy", "", "收藏\n追更", "$legacy\n完结")
        val merged = ShelfGroups.merge(records)
        assertEquals("追更\n$legacy\n收藏\n完结", merged)
        assertEquals(merged, ShelfGroups.merge(listOf(merged) + records))
        assertEquals("", ShelfGroups.merge(emptyList()))
    }

    @Test
    fun `同一本书在所属的每组都能找到，在全部中只出现一次`() {
        val shared = book("甲", "$legacy\n追更")
        val other = book("乙", "追更")
        val ungrouped = book("丙", "")
        val books = listOf(shared, other, ungrouped)
        fun filter(group: String?) = bookshelfContent(books, group, showHidden = false, frozenOrder = null)
        assertEquals(books, filter(null).books)
        assertEquals(listOf(legacy, "追更").sorted(), filter(null).groups)
        assertEquals(listOf(shared), filter(legacy).books)
        assertEquals(listOf(shared, other), filter("追更").books)
        assertEquals(listOf(ungrouped), filter(BookshelfViewModel.UNGROUPED).books)
    }

    @Test
    fun `收起隐藏区只留下公开书籍和公开组名，共享组仍可筛选`() {
        val hidden = book("甲", "追更\n私密", hidden = true)
        val visible = book("乙", "追更\n$legacy")
        val books = listOf(hidden, visible)
        fun filter(group: String, showHidden: Boolean) = bookshelfContent(books, group, showHidden, frozenOrder = null)
        assertEquals(books, filter("追更", true).books)
        assertEquals(listOf(hidden), filter("私密", true).books)
        val shared = filter("追更", false)
        assertEquals("追更", shared.group)
        assertEquals(listOf(visible), shared.books)
        assertEquals(listOf(legacy, "追更").sorted(), shared.groups)
        val collapsed = filter("私密", false)
        assertNull(collapsed.group)
        assertEquals(listOf(visible), collapsed.books)
        assertEquals(visible, collapsed.continuingBook)
    }

    private fun book(title: String, groups: String, hidden: Boolean = false) = BookEntity(
        id = title, type = BookType.LOCAL_TXT, title = title, groupName = groups, hidden = hidden,
        addedAt = 1, updatedAt = 2, readAt = 3,
    )
}
