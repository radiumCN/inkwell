package com.radium.inkwell.ui.feedback

import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FeedbackCommentTimeTest {
    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun convertsServerOffsetsToTheLocalCalendarDay() {
        assertEquals("2026-12-15 01:03", feedbackCommentTime("2026-12-14T17:03:12Z", zone))
        assertEquals("2026-12-15 01:03", feedbackCommentTime("2026-12-14T18:03:12.100+01:00", zone))
    }

    @Test
    fun leavesUnknownTimestampsIntactWithoutInventingATimezone() {
        assertEquals("昨天", feedbackCommentTime("昨天", zone))
        assertNull(feedbackCommentTime(" ", zone))
    }
}
