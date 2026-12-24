package com.radium.inkwell.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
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

    @Test fun `imeAwareContentInsets keeps bottom anchor continuous across ime teardown`() {
        val density = Density(3f)
        val windowHeight = 2656
        val navHeight = 72
        var currentSystemBottom = 0 // Simulates Android 17 navigationBars momentarily reporting 0 on IME teardown
        var currentImeBottom = 900

        val systemBars = mutableBottomInsets(top = 120) { currentSystemBottom }
        val navigation = mutableBottomInsets { navHeight }
        val ime = mutableBottomInsets { currentImeBottom }
        val insets = imeAwareContentInsets(systemBars, navigation, ime)

        fun effectiveBottomEdge(): Int {
            val imeH = ime.getBottom(density)
            val navH = navigation.getBottom(density)
            val scaffoldH = if (imeH == 0) windowHeight else imeViewportHeight(windowHeight, 0, windowHeight, maxOf(imeH, navH))
            return scaffoldH - insets.getBottom(density)
        }

        // Open keyboard
        assertEquals(windowHeight - 900, effectiveBottomEdge())
        // Tail of keyboard animation below nav bar height
        currentImeBottom = 20
        assertEquals(windowHeight - navHeight, effectiveBottomEdge())
        currentImeBottom = 1
        assertEquals(windowHeight - navHeight, effectiveBottomEdge())
        // Final onEnd frame: ime drops to 0 while systemBars.bottom is still 0
        currentImeBottom = 0
        assertEquals(windowHeight - navHeight, effectiveBottomEdge())
        // Next frame: systemBars.bottom restores to navHeight
        currentSystemBottom = navHeight
        assertEquals(windowHeight - navHeight, effectiveBottomEdge())
        assertEquals(120, insets.getTop(density))
    }

    private fun mutableBottomInsets(top: Int = 0, bottom: () -> Int): WindowInsets = object : WindowInsets {
        override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int = 0
        override fun getTop(density: Density): Int = top
        override fun getRight(density: Density, layoutDirection: LayoutDirection): Int = 0
        override fun getBottom(density: Density): Int = bottom()
    }
}
