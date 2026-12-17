package com.radium.inkwell.reader.render

import com.radium.inkwell.reader.api.ReaderTheme
import kotlin.test.Test
import kotlin.test.assertTrue

class BookColorAdapterTest {

    @Test
    fun `adapted CSS text colors and link accents preserve at least 4_5 to 1 contrast across all themes`() {
        val sampleCssColors = listOf(
            0xFFB42318.toInt(), // dark red
            0xFFFF0000.toInt(), // bright red
            0xFF000080.toInt(), // navy
            0xFF006400.toInt(), // dark green
            0xFFFFFF00.toInt(), // bright yellow (worst on light paper)
            0xFF87CEFA.toInt(), // light sky blue
            0xFF777777.toInt(), // neutral gray
            0xFFCCCCCC.toInt(), // light gray
            0xFF8B4513.toInt(), // saddle brown
            0xFF800080.toInt(), // purple
        )
        for (theme in ReaderTheme.ALL) {
            val linkAccent = BookColorAdapter.linkAccentColor(theme)
            val linkRatio = ReaderTheme.contrastRatio(theme.background, linkAccent)
            assertTrue(
                linkRatio >= BookColorAdapter.MIN_CONTRAST,
                "Link accent contrast failed on ${theme.id}: $linkRatio",
            )
            for (raw in sampleCssColors) {
                val adapted = BookColorAdapter.adaptTextColor(raw, theme)
                val ratio = ReaderTheme.contrastRatio(theme.background, adapted)
                assertTrue(
                    ratio >= BookColorAdapter.MIN_CONTRAST,
                    "CSS color 0x${raw.toUInt().toString(16)} contrast failed on ${theme.id}: $ratio",
                )
            }
        }
    }
}
