package com.radium.inkwell.reader.measure

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HanJustificationTest {
    @Test fun spacesAndHanIncludingSupplementaryCharactersSupportSpacing() {
        for (text in listOf("海边", "𠀀", "abc漢", "a b", "㐀")) {
            assertTrue(supportsMeasuredJustification(text), text)
        }
        for (text in listOf("", "abc", "カナ", "😀", "a\tb")) {
            assertFalse(supportsMeasuredJustification(text), text)
        }
    }

    @Test fun explicitBreaksDisableJustificationEvenAfterAHanRun() {
        for (separator in listOf("\n", "\r", "\u2028", "\u2029", "\u0085")) {
            assertFalse(supportsMeasuredJustification("明月 $separator 海上"))
        }
    }
}
