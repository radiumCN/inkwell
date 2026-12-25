package com.radium.inkwell.data.source

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WebViewSessionPolicyTest {
    @Test
    fun `session rendering fails closed when isolated profiles are unavailable`() {
        assertFalse(canRenderWithSession("source-session", multiProfileSupported = false))
    }

    @Test
    fun `ordinary rendering remains available without a session`() {
        assertTrue(canRenderWithSession(null, multiProfileSupported = false))
    }

    @Test
    fun `session rendering remains available when profiles are supported`() {
        assertTrue(canRenderWithSession("source-session", multiProfileSupported = true))
    }
}
