package com.radium.inkwell.ui.bookshelf

import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookshelfContentTest {
    @Test
    fun `首批书和继续阅读使用同一个可见顺序`() {
        val unread = book("未读", "随笔")
        val recent = book("正在读", "小说", openedAt = 10)
        val snapshot = bookshelfContent(listOf(unread, recent), null, showHidden = false, frozen = null)

        assertEquals(listOf(unread, recent), snapshot.books)
        assertEquals(listOf("小说", "随笔"), snapshot.groups)
        assertEquals(recent, snapshot.continuingBook)
        assertEquals(listOf(unread), snapshot.booksBelowContinueCard)
    }

    @Test
    fun `收起隐藏区时分组和继续阅读同时恢复到公开书架`() {
        val hidden = book("私密读物", "私密", openedAt = 10, hidden = true)
        val public = book("公开读物", "公开", openedAt = 5)
        val all = listOf(hidden, public)
        val revealed = bookshelfContent(all, "私密", showHidden = true, frozen = null)
        assertEquals(listOf(hidden), revealed.books)
        assertNull(revealed.continuingBook)

        val collapsed = bookshelfContent(all, "私密", showHidden = false, frozen = null)
        assertEquals(listOf(public), collapsed.books)
        assertEquals(listOf("公开"), collapsed.groups)
        assertNull(collapsed.group)
        assertEquals(public, collapsed.continuingBook)
        assertFalse(collapsed.allHidden)
        assertTrue(bookshelfContent(listOf(hidden), null, showHidden = false, frozen = null).allHidden)
    }

    @Test
    fun `收起隐藏区后批量操作立即排除旧快照里的隐藏书和分组外的书`() {
        val hidden = book("隐藏", "随笔", hidden = true)
        val public = book("公开", "随笔")
        val other = book("其他", "小说")
        val books = listOf(hidden, public, other)
        val selected = books.mapTo(mutableSetOf()) { it.id }
        val old = bookshelfContent(books, "随笔", showHidden = true, frozen = null)

        assertEquals(listOf(hidden, public), old.selectedBooks(selected, showHidden = true))
        assertEquals(listOf(public), old.selectedBooks(selected, showHidden = false))
        assertTrue(old.selectedBooks(setOf(hidden.id), showHidden = false).isEmpty())
    }

    @Test
    fun `阅读退出期间冻结书位也冻结继续阅读的书`() {
        val original = book("上一轮在读", "小说", openedAt = 5)
        val opened = book("刚打开", "小说", openedAt = 10)
        val books = listOf(opened, original)
        val frozen = bookshelfContent(
            books,
            null,
            showHidden = false,
            frozen = ShelfVisualSnapshot(listOf(original, opened), original.id),
        )

        assertEquals(listOf(original, opened), frozen.books)
        assertEquals(original, frozen.continuingBook)
        assertEquals(opened, bookshelfContent(books, null, showHidden = false, frozen = null).continuingBook)
    }

    @Test
    fun `冻结五千本书期间保留原实体和原书位`() {
        val before = List(5_000) { book("原书$it", "小说", openedAt = 1) }
        val frozen = ShelfVisualSnapshot(before, before.first().id)
        val updated = before.drop(1).mapIndexed { i, b ->
            b.copy(title = "新书名$i", hidden = i % 11 == 0)
        }
        val added = listOf(book("新书乙", "小说"), book("新书甲", "小说"))
        val now = listOf(added.first()) + updated.asReversed() + added.last()
        val snapshot = bookshelfContent(now, null, showHidden = false, frozen = frozen)
        val visibleIds = updated.filterNot { it.hidden }.mapTo(HashSet()) { it.id }
        val expected = before.filter { it.id in visibleIds }
        assertEquals(expected, snapshot.books)
        assertNull(snapshot.continuingBook)
        assertEquals(expected, snapshot.booksBelowContinueCard)
    }

    @Test
    fun `快速连续进出期间沿用同一份卡片和网格实体`() {
        val first = book("第一本", "小说", openedAt = 10)
        val second = book("第二本", "小说", openedAt = 5)
        val third = book("第三本", "小说", openedAt = 1)
        val frozen = ShelfVisualSnapshot(listOf(first, second, third), first.id)

        val changed = listOf(
            third.copy(openedAt = 30, title = "第三本·最新"),
            second.copy(openedAt = 20, title = "第二本·最新"),
            first.copy(openedAt = 40, title = "第一本·最新"),
        )
        val duringReturn = bookshelfContent(changed, null, showHidden = false, frozen = frozen)

        assertEquals(listOf(first, second, third), duringReturn.books)
        assertEquals(first, duringReturn.continuingBook)
        assertEquals(listOf(second, third), duringReturn.booksBelowContinueCard)

        val afterReturn = bookshelfContent(changed, null, showHidden = false, frozen = null)
        assertEquals(changed, afterReturn.books)
        assertEquals(third.copy(openedAt = 30, title = "第三本·最新"), afterReturn.continuingBook)
    }

    @Test
    fun `切换排序方式时继续阅读卡片仍保持最近活跃书籍且空值沉底`() {
        val b1 = book("白鹭洲", "小说", openedAt = 100, author = "宋迟", rating = 6)
        val b2 = book("海上手记", "小说", openedAt = 20, author = "沈舟", rating = 10)
        val b3 = book("无名草稿", "小说", openedAt = 5, author = "", rating = 0)
        val all = listOf(b1, b2, b3)

        val byRating = bookshelfContent(
            all, null, showHidden = false, frozen = null,
            sort = BookshelfSort.RATING, sortAscending = false,
        )
        assertEquals(listOf(b2, b1, b3), byRating.books)
        assertEquals(b1, byRating.continuingBook)

        val byAuthor = bookshelfContent(
            all, null, showHidden = false, frozen = null,
            sort = BookshelfSort.AUTHOR, sortAscending = true,
        )
        // 空作者沉到末尾
        assertEquals(b3, byAuthor.books.last())
        assertEquals(b1, byAuthor.continuingBook)
    }

    private fun book(
        title: String,
        group: String,
        openedAt: Long = 0,
        hidden: Boolean = false,
        author: String = "",
        rating: Int = 0,
    ) = BookEntity(
        id = title,
        type = BookType.LOCAL_TXT,
        title = title,
        author = author,
        rating = rating,
        addedAt = 0,
        updatedAt = 0,
        groupName = group,
        openedAt = openedAt,
        hidden = hidden,
    )
}
