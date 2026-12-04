package com.radium.inkwell.ui.components

import kotlin.test.Test
import kotlin.test.assertEquals

class ImeViewportTest {
    @Test fun `full height and already resized viewports reach the same keyboard edge`() {
        assertEquals(1628, imeViewportHeight(2656, 0, 2656, 1028))
        assertEquals(1628, imeViewportHeight(2656, 0, 1628, 1028))
        assertEquals(1628, imeViewportHeight(2656, 0, 2000, 1028))
    }

    @Test fun `inset container measures against the window keyboard edge`() {
        assertEquals(1328, imeViewportHeight(2656, 300, 2340, 1028))
        assertEquals(800, imeViewportHeight(2656, 300, 800, 1028))
        assertEquals(0, imeViewportHeight(2656, 1800, 800, 1028))
    }
}
