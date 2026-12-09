package com.radium.inkwell.ui.search

import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShelfSearchIndexTest {
    @Test fun `matches the original title, custom title and author across groups and book types`() {
        val local = book("local", "《ＡＢＣ 星海》", "作者：吴一").copy(
            customTitle = "航海日记",
            groupName = "科幻",
        )
        val online = book("online", "远航", "吴一").copy(type = BookType.NET, groupName = "连载")
        val index = ShelfSearchIndex(listOf(local, online))

        assertEquals(listOf(local), index.search(normalizeSearchMatch("abc 星")))
        assertEquals(listOf(local), index.search(normalizeSearchMatch("航海")))
        assertEquals(listOf(local, online), index.search(normalizeSearchMatch("吴一")))
    }

    @Test fun `exact matches come first and ties keep shelf order`() {
        val partial = book("partial", "星海续篇")
        val author = book("author", "远航", "星海")
        val recent = book("recent", "别名").copy(customTitle = "《星海》")
        val older = book("older", "星海")
        val index = ShelfSearchIndex(listOf(partial, author, recent, older))

        assertEquals(listOf(recent, older, author, partial), index.search(normalizeSearchMatch("星海")))
    }

    @Test fun `hidden, removed, deleted and preview books are excluded`() {
        val visible = book("visible", "星海")
        val index = ShelfSearchIndex(listOf(
            visible.copy(id = "hidden", hidden = true),
            visible.copy(id = "removed", inShelf = false, removedFromShelf = true),
            visible.copy(id = "deleted", deleted = true),
            visible.copy(id = "preview", type = BookType.NET, inShelf = false),
            visible,
        ))

        assertEquals(listOf(visible), index.search(normalizeSearchMatch("星海")))
        assertTrue(index.search(normalizeSearchMatch("　《 》")).isEmpty())
    }

    private fun book(id: String, title: String, author: String = "") = BookEntity(
        id = id,
        type = BookType.LOCAL_TXT,
        title = title,
        author = author,
        addedAt = 0,
        updatedAt = 0,
    )
}
