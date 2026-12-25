package com.radium.inkwell.data.db

import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.BookParserRegistry
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.dao.BookDao
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.ChapterContentCache
import com.radium.inkwell.data.repo.ProgressWriteOrder
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BookProgressDaoTest {
    @Test
    fun strictReadAtGuardRejectsLateOldWriteButAllowsIntentionalBackwardMove() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            val dao = db.bookDao()
            val book = BookEntity("progress-guard", BookType.LOCAL_TXT, "进度", addedAt = 1L, updatedAt = 1L)
            dao.upsert(book)

            dao.updateProgress(book.id, chapterIndex = 18, charOffset = 700, readAt = 100L)
            dao.updateProgress(book.id, chapterIndex = 19, charOffset = 3, readAt = 101L)
            // Simulates the old detached flush resuming after the reopened reader.
            dao.updateProgress(book.id, chapterIndex = 18, charOffset = 700, readAt = 100L)
            var current = dao.getById(book.id)!!
            assertEquals(19, current.readChapterIndex)
            assertEquals(3, current.readCharOffset)
            assertEquals(101L, current.readAt)

            // Chapter 12 is an explicit user move backwards and has a newer token.
            dao.updateProgress(book.id, chapterIndex = 12, charOffset = 20, readAt = 102L)
            current = dao.getById(book.id)!!
            assertEquals(12, current.readChapterIndex)
            assertEquals(20, current.readCharOffset)
            assertEquals(102L, current.readAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun overlappingValuesCommitOldFirstThenNewThroughRoom() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            val dao = db.bookDao()
            val book = BookEntity("progress-overlap-old-first", BookType.LOCAL_TXT, "进度", readAt = 500L, addedAt = 1L, updatedAt = 1L)
            dao.upsert(book)

            // Both actions read the same persisted snapshot. The old value is
            // calculated before the new action is issued, then the new value
            // is calculated before either statement reaches Room.
            val oldAction = ProgressWriteOrder.next(book.id)
            val oldReadAt = ProgressWriteOrder.after(book.id, oldAction, 500L, 200L)
            val newAction = ProgressWriteOrder.next(book.id)
            val newReadAt = ProgressWriteOrder.after(book.id, newAction, 500L, 200L)
            // next() uses the real wall clock. The invariant here is ordering
            // from the same persisted snapshot, not a fixed epoch value.
            assertTrue(oldReadAt > 500L)
            assertTrue(newReadAt > oldReadAt)

            dao.updateProgress(book.id, chapterIndex = 9, charOffset = 90, readAt = oldReadAt)
            var current = dao.getById(book.id)!!
            assertEquals(9, current.readChapterIndex)
            assertEquals(90, current.readCharOffset)
            assertEquals(oldReadAt, current.readAt)

            dao.updateProgress(book.id, chapterIndex = 10, charOffset = 2, readAt = newReadAt)
            current = dao.getById(book.id)!!
            assertEquals(10, current.readChapterIndex)
            assertEquals(2, current.readCharOffset)
            assertEquals(newReadAt, current.readAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun overlappingValuesCommitNewFirstAndRoomRejectsLateOldValue() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            val dao = db.bookDao()
            val book = BookEntity("progress-overlap-new-first", BookType.LOCAL_TXT, "进度", readAt = 500L, addedAt = 1L, updatedAt = 1L)
            dao.upsert(book)
            val oldAction = ProgressWriteOrder.next(book.id)
            val oldReadAt = ProgressWriteOrder.after(book.id, oldAction, 500L, 200L)
            val newAction = ProgressWriteOrder.next(book.id)
            val newReadAt = ProgressWriteOrder.after(book.id, newAction, 500L, 200L)

            dao.updateProgress(book.id, chapterIndex = 10, charOffset = 2, readAt = newReadAt)
            var current = dao.getById(book.id)!!
            assertEquals(newReadAt, current.readAt)
            dao.updateProgress(book.id, chapterIndex = 9, charOffset = 90, readAt = oldReadAt)
            current = dao.getById(book.id)!!
            assertEquals(10, current.readChapterIndex)
            assertEquals(2, current.readCharOffset)
            assertEquals(newReadAt, current.readAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun saveProgressRepositoryPathWritesSequentialUserActions() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            val dao = db.bookDao()
            val book = BookEntity("progress-repository-path", BookType.LOCAL_TXT, "进度", addedAt = 1L, updatedAt = 1L)
            dao.upsert(book)
            val repository = BookRepository(
                context, db, dao, db.chapterDao(), db.bookSourceHitDao(), db.replaceRuleDao(),
                BookParserRegistry(emptyList()), ChapterContentCache(File(context.cacheDir, "progress-repository-path")),
            )

            val oldAction = ProgressWriteOrder.next(book.id)
            repository.saveProgress(book.id, chapterIndex = 9, charOffset = 90, readAt = oldAction)
            var current = dao.getById(book.id)!!
            assertEquals(9, current.readChapterIndex)
            val newAction = ProgressWriteOrder.next(book.id)
            repository.saveProgress(book.id, chapterIndex = 10, charOffset = 2, readAt = newAction)
            current = dao.getById(book.id)!!
            assertEquals(10, current.readChapterIndex)
            assertEquals(2, current.readCharOffset)
            assertTrue(current.readAt > 0L)
        } finally {
            db.close()
        }
    }

    @Test
    fun saveProgressRepositoryPathDoesNotAccumulateOrdinalDriftAcrossContinuousSaves() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            val dao = db.bookDao()
            val future = System.currentTimeMillis() + 3_600_000L
            val book = BookEntity(
                "progress-repository-continuous",
                BookType.LOCAL_TXT,
                "连续进度",
                readAt = future,
                addedAt = 1L,
                updatedAt = 1L,
            )
            dao.upsert(book)
            val repository = BookRepository(
                context, db, dao, db.chapterDao(), db.bookSourceHitDao(), db.replaceRuleDao(),
                BookParserRegistry(emptyList()), ChapterContentCache(File(context.cacheDir, "progress-repository-continuous")),
            )

            var previousReadAt = future
            repeat(256) { chapter ->
                repository.saveProgress(
                    book.id,
                    chapterIndex = chapter,
                    charOffset = chapter + 1,
                    readAt = ProgressWriteOrder.next(book.id),
                )
                val current = dao.getById(book.id)!!
                assertEquals(chapter, current.readChapterIndex)
                assertTrue(current.readAt > previousReadAt)
                previousReadAt = current.readAt
            }
            assertEquals(future + 256L, previousReadAt)
        } finally {
            db.close()
        }
    }

    @Test
    fun saveProgressRepositoryPathRejectsOldCallAfterNewCallCommits() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            val actualDao = db.bookDao()
            val book = BookEntity("progress-repository-overlap", BookType.LOCAL_TXT, "进度", addedAt = 1L, updatedAt = 1L)
            actualDao.upsert(book)
            val oldEnteredDao = CompletableDeferred<Unit>()
            val releaseOldDao = CompletableDeferred<Unit>()
            val firstUpdate = AtomicBoolean(true)
            val gatedDao = Proxy.newProxyInstance(
                BookDao::class.java.classLoader,
                arrayOf(BookDao::class.java),
            ) { _, method, args ->
                if (method.name == "updateProgress" && firstUpdate.compareAndSet(true, false)) {
                    oldEnteredDao.complete(Unit)
                    runBlocking { releaseOldDao.await() }
                }
                method.invoke(actualDao, *(args ?: emptyArray<Any?>()))
            } as BookDao
            val repository = BookRepository(
                context, db, gatedDao, db.chapterDao(), db.bookSourceHitDao(), db.replaceRuleDao(),
                BookParserRegistry(emptyList()), ChapterContentCache(File(context.cacheDir, "progress-repository-overlap")),
            )

            val oldAction = ProgressWriteOrder.next(book.id)
            val oldWrite = async(Dispatchers.IO) {
                repository.saveProgress(book.id, chapterIndex = 9, charOffset = 90, readAt = oldAction)
            }
            oldEnteredDao.await()

            // The old repository call has already calculated its effective
            // value and is paused immediately before its Room update. A new
            // action now goes through the same repository and commits first.
            val newAction = ProgressWriteOrder.next(book.id)
            repository.saveProgress(book.id, chapterIndex = 10, charOffset = 2, readAt = newAction)
            var current = actualDao.getById(book.id)!!
            assertEquals(10, current.readChapterIndex)
            assertEquals(2, current.readCharOffset)

            releaseOldDao.complete(Unit)
            oldWrite.await()
            current = actualDao.getById(book.id)!!
            assertEquals(10, current.readChapterIndex)
            assertEquals(2, current.readCharOffset)
        } finally {
            db.close()
        }
    }
}
