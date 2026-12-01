package com.radium.inkwell.ui.reader

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PaperColorEditorTest {
    @Test fun `classifies text contrast for the paper color editor`() {
        assertEquals(PaperTextContrast.Unreadable, paperTextContrast(1.0))
        assertEquals(PaperTextContrast.Unreadable, paperTextContrast(4.499))
        assertEquals(PaperTextContrast.Low, paperTextContrast(4.5))
        assertEquals(PaperTextContrast.Low, paperTextContrast(6.999))
        assertEquals(PaperTextContrast.Good, paperTextContrast(7.0))
    }

    @Test fun `accepts opaque RGB with or without hash`() {
        assertEquals(0xFF123ABCL, parsePaperColor("  #123Abc  "))
        assertEquals(0xFF00FFFFL, parsePaperColor("00ffff"))
    }

    @Test fun `rejects incomplete or unsupported colors`() {
        for (input in listOf("", "#ABC", "#FF112233", "-12345", "22Q455")) {
            assertNull(parsePaperColor(input), input)
        }
    }
}
