package com.radium.inkwell.data.repo

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.radium.inkwell.data.db.dao.FIND_LOCAL_BOOKS_SQL
import com.radium.inkwell.data.db.dao.FIND_SHELF_BOOK_ID_SQL
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LocalBookLookupTest {
    @Test fun `SQL trim character set equals Kotlin whitespace semantics`() {
        assertEquals(Char.MIN_VALUE.rangeTo(Char.MAX_VALUE).filter { it.isWhitespace() }.toSet(), BOOK_KEY_WHITESPACE.toSet())
    }

    @Test fun `SQL matches Kotlin Unicode whitespace and filters net deleted preview and removed books`() {
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execSQL("CREATE TABLE book (id TEXT, title TEXT, author TEXT, type INTEGER, deleted INTEGER, inShelf INTEGER, removedFromShelf INTEGER)")
            val variants = listOf(" ", "\t\n", "　", "\u00a0", "\u2003\u202f", "")
            variants.forEachIndexed { i, space ->
                db.prepare("INSERT INTO book VALUES (?, ?, ?, 0, 0, 1, 0)").use {
                    it.bindText(1, "v$i"); it.bindText(2, space + "书名" + space); it.bindText(3, space + "作者" + space); it.step()
                }
                assertEquals("书名" to "作者", bookKey(space + "书名" + space, space + "作者" + space))
            }
            db.execSQL("INSERT INTO book VALUES ('net', '书名', '作者', 3, 0, 1, 0), ('deleted', '书名', '作者', 0, 1, 1, 0), ('preview', '书名', '作者', 0, 0, 0, 0), ('removed', '书名', '作者', 0, 0, 0, 1), ('other', '另一书', '作者', 0, 0, 1, 0)")
            db.execSQL("""
                INSERT INTO book VALUES
                    ('punctuation', '《书名》', '作者', 0, 0, 1, 0),
                    ('other-author', '书名', '另一作者', 0, 0, 1, 0),
                    ('lowercase', 'fog harbor', '', 0, 0, 1, 0),
                    ('uppercase', 'Fog Harbor', '', 0, 0, 1, 0)
            """.trimIndent())
            fun lookup(
                includeRemoved: Boolean, title: String = "书名", author: String = "作者", includeTxt: Boolean = false,
            ): Set<String> = db.prepare(FIND_LOCAL_BOOKS_SQL).use {
                it.bindLong(1, if (includeRemoved) 1 else 0)
                it.bindText(2, BOOK_KEY_WHITESPACE)
                it.bindText(3, title)
                it.bindText(4, author)
                it.bindLong(5, if (includeTxt) 1 else 0)
                buildSet { while (it.step()) add(it.getText(0)) }
            }
            val onShelf = variants.indices.mapTo(HashSet()) { "v$it" }
            assertEquals(onShelf, lookup(false))
            assertEquals(onShelf + "removed", lookup(true))
            assertEquals(setOf("lowercase"), lookup(false, "fog harbor", ""))
            assertEquals(setOf("uppercase"), lookup(false, "Fog Harbor", ""))
            assertEquals(setOf("punctuation"), lookup(false, "《书名》"))
            assertEquals(setOf("other-author"), lookup(false, author = "另一作者"))
            db.execSQL("""
                INSERT INTO book VALUES
                    ('txt', '书名', '　', 0, 0, 1, 0),
                    ('epub', '书名', '', 1, 0, 1, 0)
            """.trimIndent())
            assertEquals(onShelf, lookup(false))
            assertEquals(onShelf + "txt", lookup(false, includeTxt = true))
            assertEquals(onShelf + setOf("txt", "epub", "other-author", "removed"), lookup(true, author = "", includeTxt = true))
        }
    }

    @Test fun shelfLookupUsesTitleAndAuthorAndHonorsHiddenState() {
        BundledSQLiteDriver().open(":memory:").use { db ->
            db.execSQL("CREATE TABLE book (id TEXT, title TEXT, author TEXT, hidden INTEGER, deleted INTEGER, inShelf INTEGER)")
            db.execSQL("""
                INSERT INTO book VALUES
                    ('tombstone', 'Fog Harbor', '作者', 0, 1, 1),
                    ('preview', 'Fog Harbor', '作者', 0, 0, 0),
                    ('hidden', 'Fog Harbor', '作者', 1, 0, 1),
                    ('visible', '　Fog Harbor　', ' 作者 ', 0, 0, 1),
                    ('anonymous', '佚名书', '', 0, 0, 1)
            """.trimIndent())

            fun lookup(title: String, author: String?, includeHidden: Boolean = false): String? {
                val key = bookKey(title, author)
                return db.prepare(FIND_SHELF_BOOK_ID_SQL).use {
                    it.bindLong(1, if (includeHidden) 1 else 0)
                    it.bindText(2, BOOK_KEY_WHITESPACE)
                    it.bindText(3, key.first)
                    it.bindText(4, key.second)
                    if (it.step()) it.getText(0) else null
                }
            }

            assertEquals("visible", lookup(" Fog Harbor", "作者\t"))
            assertEquals("anonymous", lookup("佚名书", null))
            assertEquals(null, lookup("fog harbor", "作者"))
            assertEquals(null, lookup("《Fog Harbor》", "作者"))
            assertEquals(null, lookup("Fog Harbor", "另一作者"))
            db.execSQL("DELETE FROM book WHERE id = 'visible'")
            assertEquals(null, lookup("Fog Harbor", "作者"))
            assertEquals("hidden", lookup("Fog Harbor", "作者", includeHidden = true))
        }
    }

    @Test fun `removed local book only relinks when file hash matches`() = kotlinx.coroutines.runBlocking {
        val clearedOld = BookEntity(
            id = "removed-cleared",
            type = BookType.LOCAL_EPUB,
            title = "冬夜渡口",
            author = "沈知远",
            localPath = null,
            localFileHash = "hash-v1",
            inShelf = false,
            removedFromShelf = true,
            addedAt = 1L,
            updatedAt = 1L,
        )
        val keptOld = BookEntity(
            id = "removed-kept",
            type = BookType.LOCAL_EPUB,
            title = "冬夜渡口",
            author = "沈知远",
            localPath = "/tmp/old.epub",
            localFileHash = "hash-v1",
            inShelf = false,
            removedFromShelf = true,
            addedAt = 1L,
            updatedAt = 1L,
        )
        // 同名修订版（哈希不同）：既不报错也不误还原旧版，返回 null 让导入流程作为新书入架。
        assertNull(findMatchingRemovedLocalBook(listOf(clearedOld, keptOld), "hash-v2") { "hash-v1" })
        // 相同文件重新导入：命中已移出记录，恢复原阅读进度。
        assertEquals("removed-cleared", findMatchingRemovedLocalBook(listOf(clearedOld), "hash-v1") { null }?.id)
        assertEquals("removed-kept", findMatchingRemovedLocalBook(listOf(keptOld), "hash-v1") { "hash-v1" }?.id)
    }
}
