package com.radium.inkwell.data.repo

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Process-local request ordering for reading progress.
 *
 * The action token is a strictly increasing wall-clock timestamp. Keeping the
 * wall-clock shape preserves WebDAV's existing readAt LWW contract, while the
 * atomic increment handles same-millisecond writes and clock rollback. The
 * persisted timestamp remains an epoch value for WebDAV LWW compatibility.
 * A small per-book state distinguishes concurrent actions that observed the
 * same row without accumulating an ordinal into every later save.
 */
internal object ProgressWriteOrder {
    private val lastIssued = AtomicLong(0L)
    private val latestByBook = ConcurrentHashMap<String, Long>()
    private data class StorageState(val snapshot: Long, val action: Long, val effective: Long)
    private val storageByBook = ConcurrentHashMap<String, StorageState>()
    private val storageLock = Any()

    fun next(bookId: String): Long {
        val stamp = nextStamp()
        latestByBook.compute(bookId) { _, previous -> maxOf(previous ?: 0L, stamp) }
        return stamp
    }

    fun isLatest(bookId: String, stamp: Long): Boolean = latestByBook[bookId] == stamp

    /**
     * Map an action token to a persisted readAt. A later action is allowed to
     * move backwards in the book, so ordering is independent of its chapter.
     * When a restored or remote row is from the future, the per-book state
     * breaks ties without adding a wall-clock gap a second time.
     */
    internal fun after(bookId: String, actionStamp: Long, persistedStamp: Long, nowMs: Long): Long {
        synchronized(storageLock) {
            if (latestByBook[bookId]?.let { it > actionStamp } == true) return Long.MIN_VALUE
            val base = maxOf(actionStamp, successor(persistedStamp), nowMs)
            check(base < Long.MAX_VALUE) { "reading progress timestamp exhausted" }
            val previous = storageByBook[bookId]
            val effective = when {
                previous == null -> base
                // Multiple actions raced after reading the same row. Allocate
                // adjacent values once, in action-token order.
                persistedStamp == previous.snapshot -> maxOf(base, successor(previous.effective))
                // The caller observed our latest row or a newer imported row.
                // Start from that row and do not add the old action interval.
                persistedStamp >= previous.effective -> base
                actionStamp > previous.action -> maxOf(base, successor(previous.effective))
                else -> null
            }
            if (effective == null) return Long.MIN_VALUE
            storageByBook[bookId] = StorageState(persistedStamp, actionStamp, effective)
            return effective
        }
    }

    private fun nextStamp(): Long {
        while (true) {
            val previous = lastIssued.get()
            val candidate = maxOf(System.currentTimeMillis(), successor(previous))
            if (lastIssued.compareAndSet(previous, candidate)) return candidate
        }
    }

    private fun successor(value: Long): Long {
        check(value < Long.MAX_VALUE) { "reading progress timestamp exhausted" }
        return value + 1L
    }
}
