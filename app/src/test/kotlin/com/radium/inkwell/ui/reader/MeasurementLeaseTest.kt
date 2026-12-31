package com.radium.inkwell.ui.reader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MeasurementLeaseTest {
    @Test fun foregroundSupersedesPreloadDuringImageReadWithoutLosingItsOwnLease() = runTest {
        val measurements = ChapterMeasurements()
        val preload = checkNotNull(measurements.begin(3, userFacing = false))
        assertNull(measurements.begin(3, userFacing = false))
        val foreground = preload.withMeasurement {
            preload.withoutMeasurement {
                checkNotNull(measurements.begin(3, userFacing = true)).also { active ->
                    active.withMeasurement { assertTrue(preload.superseded) }
                }
            }
        }
        measurements.finish(3, preload)
        assertNull(measurements.begin(3, userFacing = false))
        assertFalse(foreground.superseded)
        measurements.finish(3, foreground)
        assertTrue(measurements.begin(3, userFacing = false) != null)
    }

    @Test fun cancellationDuringImageReadOrReacquisitionDoesNotUnlockAnotherChapter() = runTest {
        for (cancelDuringRead in listOf(true, false)) {
            val mutex = Mutex()
            val lease = MeasurementLease(mutex)
            val reading = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            val endRead = CompletableDeferred<Unit>()
            val job = launch {
                lease.withMeasurement {
                    assertTrue(mutex.isLocked)
                    lease.withoutMeasurement {
                        reading.complete(Unit)
                        if (cancelDuringRead) awaitCancellation()
                        resume.await()
                        endRead.complete(Unit)
                    }
                }
            }
            reading.await()
            assertTrue(mutex.tryLock())
            resume.complete(Unit)
            if (!cancelDuringRead) endRead.await()
            job.cancelAndJoin()
            assertTrue(mutex.isLocked)
            mutex.unlock()
            lease.withMeasurement {
                lease.withoutMeasurement { assertFalse(mutex.isLocked) }
                assertTrue(mutex.isLocked)
            }
            assertFalse(mutex.isLocked)
        }
    }
}
