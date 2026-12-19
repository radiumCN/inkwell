package com.radium.inkwell.data.repo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

/**
 * Models the BookRepository gate plus the WHERE :readAt > readAt guard in
 * BookDao.updateProgress. The barrier deliberately lets the old statement
 * resume after the newer one has committed, as a detached lifecycle flush can.
 */
class ProgressWriteOrderTest {
    private data class Row(val chapter: Int, val offset: Int, val readAt: Long)

    private class FakeProgressTable {
        var row = Row(0, 0, 0)
            private set
        var beforeGuard: CompletableDeferred<Unit>? = null
        var failNext = false

        fun seed(chapter: Int, offset: Int, readAt: Long) {
            row = Row(chapter, offset, readAt)
        }

        suspend fun daoUpdate(chapter: Int, offset: Int, readAt: Long) {
            beforeGuard?.await()
            // This is the atomic SQL predicate in BookDao.updateProgress.
            if (readAt > row.readAt) row = Row(chapter, offset, readAt)
        }

        suspend fun submit(bookId: String, chapter: Int, offset: Int, readAt: Long) {
            if (!ProgressWriteOrder.isLatest(bookId, readAt)) return
            if (failNext) {
                failNext = false
                throw IllegalStateException("simulated Room failure")
            }
            daoUpdate(chapter, offset, readAt)
        }

        suspend fun submitEffective(chapter: Int, offset: Int, readAt: Long) {
            if (failNext) {
                failNext = false
                throw IllegalStateException("simulated Room failure")
            }
            daoUpdate(chapter, offset, readAt)
        }
    }

    @Test
    fun `old suspended flush cannot overwrite a newer reopened reader`() = runTest {
        val table = FakeProgressTable()
        val oldStarted = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        table.beforeGuard = releaseOld
        val old = ProgressWriteOrder.next("reopened-book")

        val oldWrite = async {
            oldStarted.complete(Unit)
            table.submit("reopened-book", chapter = 18, offset = 700, readAt = old)
        }
        oldStarted.await()

        // A newly opened ViewModel / detail navigation gets a newer request
        // token and may commit while the old detached flush is suspended.
        val newer = ProgressWriteOrder.next("reopened-book")
        table.beforeGuard = null
        table.submit("reopened-book", chapter = 19, offset = 3, readAt = newer)
        assertEquals(Row(19, 3, newer), table.row)

        // The old statement reaches SQLite after the new row is committed.
        releaseOld.complete(Unit)
        oldWrite.await()
        assertEquals(Row(19, 3, newer), table.row)
    }

    @Test
    fun `a user moving backwards is accepted when it is the newer request`() = runTest {
        val table = FakeProgressTable()
        val bookId = "backward-book"
        val forward = ProgressWriteOrder.next(bookId)
        table.submit(bookId, chapter = 40, offset = 900, readAt = forward)

        val backward = ProgressWriteOrder.next(bookId)
        table.submit(bookId, chapter = 12, offset = 20, readAt = backward)

        assertEquals(Row(12, 20, backward), table.row)
    }

    @Test
    fun `a failed lifecycle flush does not poison the next retry`() = runTest {
        val table = FakeProgressTable()
        val bookId = "retry-book"
        table.failNext = true
        val first = ProgressWriteOrder.next(bookId)
        assertFailsWith<IllegalStateException> {
            table.submit(bookId, chapter = 2, offset = 44, readAt = first)
        }
        assertEquals(Row(0, 0, 0), table.row)

        val retry = ProgressWriteOrder.next(bookId)
        table.submit(bookId, chapter = 2, offset = 44, readAt = retry)
        assertEquals(Row(2, 44, retry), table.row)
        check(retry > first)
    }
    @Test
    fun `new actions pass a persisted future readAt after reboot or clock rollback`() {
        assertEquals(501L, ProgressWriteOrder.after("future-book-a", actionStamp = 100L, persistedStamp = 500L, nowMs = 200L))
        assertEquals(501L, ProgressWriteOrder.after("future-book-b", actionStamp = 500L, persistedStamp = 500L, nowMs = 200L))
        assertEquals(900L, ProgressWriteOrder.after("future-book-c", actionStamp = 500L, persistedStamp = 400L, nowMs = 900L))
    }

    @Test
    fun `same persisted plus one timestamp still relies on atomic strict DAO guard`() = runTest {
        val table = FakeProgressTable()
        table.seed(chapter = 8, offset = 40, readAt = 500L)
        val oldStarted = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        table.beforeGuard = releaseOld
        val oldReadAt = ProgressWriteOrder.after("same-base-book", actionStamp = 100L, persistedStamp = 500L, nowMs = 200L)
        val newReadAt = ProgressWriteOrder.after("same-base-book", actionStamp = 101L, persistedStamp = 500L, nowMs = 200L)
        assertEquals(501L, oldReadAt)
        assertEquals(502L, newReadAt)

        val oldWrite = async {
            oldStarted.complete(Unit)
            table.daoUpdate(chapter = 9, offset = 90, readAt = oldReadAt)
        }
        oldStarted.await()
        table.beforeGuard = null
        table.daoUpdate(chapter = 10, offset = 2, readAt = newReadAt)
        releaseOld.complete(Unit)
        oldWrite.await()

        assertEquals(Row(10, 2, 502L), table.row)
    }

    @Test
    fun `overlapping actions commit older value first then newer value`() = runTest {
        val table = FakeProgressTable()
        val bookId = "overlap-old-first-book"
        table.seed(chapter = 8, offset = 40, readAt = 500L)
        val oldAction = ProgressWriteOrder.next(bookId)
        val oldReadAt = ProgressWriteOrder.after(bookId, oldAction, 500L, 200L)
        // The old action has calculated its value but has not reached Room yet.
        val newAction = ProgressWriteOrder.next(bookId)
        val newReadAt = ProgressWriteOrder.after(bookId, newAction, 500L, 200L)
        check(newReadAt > oldReadAt)

        table.daoUpdate(chapter = 9, offset = 90, readAt = oldReadAt)
        assertEquals(Row(9, 90, oldReadAt), table.row)
        table.daoUpdate(chapter = 10, offset = 2, readAt = newReadAt)
        assertEquals(Row(10, 2, newReadAt), table.row)
    }

    @Test
    fun `overlapping actions commit newer value first and reject the old value`() = runTest {
        val table = FakeProgressTable()
        val bookId = "overlap-new-first-book"
        table.seed(chapter = 8, offset = 40, readAt = 500L)
        val oldAction = ProgressWriteOrder.next(bookId)
        val oldReadAt = ProgressWriteOrder.after(bookId, oldAction, 500L, 200L)
        val newAction = ProgressWriteOrder.next(bookId)
        val newReadAt = ProgressWriteOrder.after(bookId, newAction, 500L, 200L)

        table.daoUpdate(chapter = 10, offset = 2, readAt = newReadAt)
        assertEquals(Row(10, 2, newReadAt), table.row)
        table.daoUpdate(chapter = 9, offset = 90, readAt = oldReadAt)
        assertEquals(Row(10, 2, newReadAt), table.row)
    }

    @Test
    fun `long gaps do not double advance the persisted wall clock`() {
        val bookId = "long-gap-book"
        val first = ProgressWriteOrder.next(bookId)
        val firstReadAt = ProgressWriteOrder.after(bookId, first, 0L, first)
        val second = first + 3_600_000L
        val secondReadAt = ProgressWriteOrder.after(bookId, second, firstReadAt, second)
        assertEquals(firstReadAt, first)
        assertEquals(second, secondReadAt)
    }

    @Test
    fun `delayed old calculation cannot rebase above a newer persisted action`() {
        val bookId = "delayed-calculation-book"
        val old = ProgressWriteOrder.next(bookId)
        val oldReadAt = ProgressWriteOrder.after(bookId, old, 500L, 200L)
        val newer = ProgressWriteOrder.next(bookId)
        val newReadAt = ProgressWriteOrder.after(bookId, newer, oldReadAt, 900L)
        assertTrue(newReadAt > oldReadAt)
        assertEquals(Long.MIN_VALUE, ProgressWriteOrder.after(bookId, old, newReadAt, 10_000L))
    }

    @Test
    fun `future imported readAt does not accumulate ordinal drift across saves`() {
        val bookId = "future-continuous-book"
        val first = ProgressWriteOrder.after(bookId, 1_000L, 2_000L, 1_000L)
        val second = ProgressWriteOrder.after(bookId, 1_001L, first, 1_000L)
        val third = ProgressWriteOrder.after(bookId, 1_002L, second, 1_000L)
        assertEquals(2_001L, first)
        assertEquals(2_002L, second)
        assertEquals(2_003L, third)
    }

    @Test
    fun `a failed DAO write can retry the same action without poisoned state`() = runTest {
        val bookId = "after-retry-book"
        val action = ProgressWriteOrder.next(bookId)
        val first = ProgressWriteOrder.after(bookId, action, 10L, 10L)
        val table = FakeProgressTable()
        table.failNext = true
        assertFailsWith<IllegalStateException> {
            table.submitEffective(chapter = 1, offset = 1, readAt = first)
        }
        val retry = ProgressWriteOrder.after(bookId, action, 10L, 10L)
        table.submitEffective(chapter = 1, offset = 1, readAt = retry)
        assertEquals(Row(1, 1, retry), table.row)
        assertTrue(retry > first)
    }

    @Test
    fun `rejected after leaves the previous state intact`() {
        val bookId = "after-rejected-state-book"
        val action = ProgressWriteOrder.next(bookId)
        val first = ProgressWriteOrder.after(bookId, action, 100L, 100L)
        // Deliberately provide an impossible older snapshot for the same token.
        assertEquals(Long.MIN_VALUE, ProgressWriteOrder.after(bookId, action, 0L, 0L))
        val retry = ProgressWriteOrder.after(bookId, action, first, 0L)
        assertTrue(retry > first)
    }

    @Test
    fun `persisted Long MAX fails explicitly without state mutation`() {
        val bookId = "max-read-at-book"
        val action = ProgressWriteOrder.next(bookId)
        assertFailsWith<IllegalStateException> {
            ProgressWriteOrder.after(bookId, action, Long.MAX_VALUE, Long.MAX_VALUE)
        }
        val retry = ProgressWriteOrder.after(bookId, action, 0L, 0L)
        assertTrue(retry > 0L)
    }

}
