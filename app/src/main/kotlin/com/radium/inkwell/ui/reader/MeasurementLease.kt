package com.radium.inkwell.ui.reader

import kotlinx.coroutines.sync.Mutex
import kotlin.time.Duration
import kotlin.time.TimeSource

/** 切到正在预载的章节时，前台接管这章。原任务即使稍后读完图，也不能覆盖新分页。 */
internal class ChapterMeasurements {
    private val mutex = Mutex()
    private val active = mutableMapOf<Int, MeasurementLease>()

    @Synchronized
    fun begin(chapter: Int, userFacing: Boolean): MeasurementLease? {
        val previous = active[chapter]
        if (previous != null && !userFacing) return null
        previous?.superseded = true
        return MeasurementLease(mutex).also { active[chapter] = it }
    }

    @Synchronized
    fun finish(chapter: Int, lease: MeasurementLease) {
        if (active[chapter] === lease) active.remove(chapter)
    }
}

/** 每次分页独享一个持锁标记。等图片时其他章节可以量字，取消时不能误释放别人的锁。 */
internal class MeasurementLease(private val mutex: Mutex) {
    @Volatile var superseded = false
    private var acquired = false
    private var resumeWait = Duration.ZERO
    val resumeWaitMs get() = resumeWait.inWholeMilliseconds

    suspend inline fun <T> withMeasurement(block: () -> T): T {
        mutex.lock()
        acquired = true
        try {
            return block()
        } finally {
            if (acquired) {
                acquired = false
                mutex.unlock()
            }
        }
    }

    suspend inline fun <T> withoutMeasurement(block: () -> T): T {
        check(acquired)
        acquired = false
        mutex.unlock()
        val result = block()
        val started = TimeSource.Monotonic.markNow()
        mutex.lock()
        acquired = true
        resumeWait += started.elapsedNow()
        return result
    }
}
