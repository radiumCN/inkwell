package com.radium.inkwell.ui.sourcemanage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SourceCheckerSchedulingTest {
    @Test
    fun workerCountIsBoundedByTheValidationLimit() {
        assertEquals(1, sourceCheckWorkerCount(0))
        assertEquals(1, sourceCheckWorkerCount(1))
        assertEquals(SOURCE_CHECK_LOW_MEMORY_WORKER_LIMIT, sourceCheckWorkerCount(1000, memoryClassMb = 256))
        assertEquals(SOURCE_CHECK_LOW_MEMORY_WORKER_LIMIT, sourceCheckWorkerCount(1000, memoryClassMb = 512, lowRamDevice = true))
        assertEquals(SOURCE_CHECK_LOW_MEMORY_WORKER_LIMIT, sourceCheckWorkerCount(1000, memoryClassMb = 256, totalMemoryMb = 4096, availableProcessors = 8))
        assertEquals(2, sourceCheckWorkerCount(1000, memoryClassMb = 256, totalMemoryMb = 12288, availableProcessors = 8))
        assertEquals(1, sourceCheckWorkerCount(1000, memoryClassMb = 512, availableProcessors = 2))
        assertEquals(2, sourceCheckWorkerCount(1000, memoryClassMb = 512, availableProcessors = 4))
        assertEquals(SOURCE_CHECK_WORKER_LIMIT, sourceCheckWorkerCount(1000, memoryClassMb = 512, availableProcessors = 8))
        assertEquals(1, sourceCheckWorkerCount(1000, memoryClassMb = 512, availableProcessors = 8, lowMemory = true))
    }

    @Test
    fun duplicateTargetsAreRemovedBeforeScheduling() {
        assertEquals(listOf("a", "b"), uniqueSourceCheckTargets(listOf("a", "a", "b", "a")))
    }

    @Test
    fun ordinarySourceFailureUsesFallbackAndDoesNotEscape() = runTest {
        val result = isolateSourceCheck<String>(
            block = { error("bad source") },
            fallback = { "failed: ${it.message}" },
        )
        assertEquals("failed: bad source", result)
    }

    @Test
    fun cancellationIsNeverConvertedToAResult() = runTest {
        val cancellation = CancellationException("cancelled")
        var thrown: Throwable? = null
        try {
            isolateSourceCheck<Int>(
                block = { throw cancellation },
                fallback = { 0 },
            )
        } catch (error: Throwable) {
            thrown = error
        }
        assertSame(cancellation, thrown)
    }
}
