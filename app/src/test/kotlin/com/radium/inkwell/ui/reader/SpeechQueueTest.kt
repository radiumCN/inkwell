package com.radium.inkwell.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechQueueTest {
    private fun chunk(id: String) = QueuedChunk(id, 0, 0, 1, 0, 1, "读", false)

    @Test fun retrySurvivesReconnectAndOnlyACompletedSentenceOrManualRetryRearmsIt() {
        val queue = SpeechQueue()
        queue.add(chunk("first"))
        queue.nextSubmission()
        assertTrue(queue.tryRecover())
        queue.clear {}
        queue.add(chunk("retry"))
        queue.nextSubmission()
        queue.complete("first") // 旧引擎的晚到回调
        assertFalse(queue.tryRecover())
        queue.complete("retry")
        assertTrue(queue.tryRecover())
        assertFalse(queue.tryRecover())
        queue.resetRecovery()
        assertTrue(queue.tryRecover())
    }

    @Test fun errorStopsOutstandingSpeechAndDropsUnsubmittedSentences() {
        val queue = SpeechQueue()
        listOf("a", "b", "c").forEach { queue.add(chunk(it)) }
        queue.nextSubmission()
        queue.nextSubmission()
        var stops = 0
        queue.clear { stops++ }
        assertEquals(1, stops)
        assertNull(queue["b"])
        assertFalse(queue.hasUnsubmitted)
        queue.clear { stops++ }
        assertEquals(1, stops)
    }

    @Test fun callbacksDuringSubmissionDoNotSkipOrResubmitFollowingSentences() {
        val queue = SpeechQueue()
        listOf("a", "b", "c").forEach { queue.add(chunk(it)) }
        assertEquals("a", queue.nextSubmission().id)
        queue.complete("a")
        queue.add(chunk("d"))
        assertEquals("b", queue.nextSubmission().id)
        assertEquals("c", queue.nextSubmission().id)
        queue.complete("c")
        assertEquals("d", queue.nextSubmission().id)
        assertFalse(queue.hasUnsubmitted)
        queue.complete("d")
        queue.clear { error("已完成的队列无需停止引擎") }
    }
}
