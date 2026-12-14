package com.radium.inkwell.data.db

import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.BookParserRegistry
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.ChapterContentCache
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookmarkDaoTest {
    private val book = BookEntity("book", BookType.LOCAL_TXT, "河岸来信", addedAt = 1L, updatedAt = 1L)
    private val page = BookmarkEntity(
        bookId = book.id, chapterIndex = 4, chapterTitle = "渡口的灯", chapterUrl = "",
        charOffset = 32, endOffset = 32, excerpt = "春水一涨，就接他回家。", createdAt = 10L,
    )

    @Test
    fun sameOffsetCanHoldPageAndExcerptButRepeatedSavesKeepOriginalIdentity() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            db.bookDao().upsert(book)
            val dao = db.bookmarkDao()
            val excerpt = page.copy(id = "quote", endOffset = 42, createdAt = 20L)
            assertTrue(dao.insert(page) > 0)
            assertTrue(dao.insert(excerpt) > 0)
            assertEquals(-1L, dao.insert(page.copy(id = "repeat", excerpt = "重新排版后", createdAt = 30L)))
            assertEquals(-1L, dao.insert(excerpt.copy(id = "repeatQuote")))
            assertEquals(listOf(excerpt, page), dao.observeByBook(book.id).first())
            assertEquals(0, dao.delete("other", excerpt.id))
            assertEquals(1, dao.delete(book.id, excerpt.id))
            assertEquals(listOf(page), dao.observeByBook(book.id).first())
            assertTrue(dao.insert(excerpt) > 0)
            assertEquals(listOf(excerpt, page), dao.observeByBook(book.id).first())
        } finally {
            db.close()
        }
    }

    @Test
    fun replacingBookOrRemovingFromShelfKeepsMarksButDeletingAndDiscardingPreviewClearThem() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            val books = BookRepository(
                context, db, db.bookDao(), db.chapterDao(), db.bookSourceHitDao(), db.replaceRuleDao(),
                BookParserRegistry(emptyList()), ChapterContentCache(File(context.cacheDir, page.id)),
            )
            val preview = book.copy(id = "preview", inShelf = false)
            val otherPage = page.copy(id = "other", bookId = preview.id)
            val dao = db.bookmarkDao()
            db.bookDao().upsert(book)
            db.bookDao().upsert(preview)
            dao.insert(page)
            dao.insert(otherPage)
            db.bookDao().upsert(book.copy(title = "新书名"))
            books.removeFromShelf(listOf(book.id))
            books.discardUnshelved(book.id)
            assertEquals(listOf(page), dao.observeByBook(book.id).first())
            books.deleteBook(book.id)
            assertTrue(dao.observeByBook(book.id).first().isEmpty())
            assertEquals(listOf(otherPage), dao.observeByBook(preview.id).first())
            books.discardUnshelved(preview.id)
            assertTrue(dao.observeByBook(preview.id).first().isEmpty())
        } finally {
            db.close()
        }
    }
}
