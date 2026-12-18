package com.radium.inkwell.reader.render

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import com.radium.inkwell.reader.api.ReaderTheme
import kotlin.test.Test
import kotlin.test.assertTrue

class BookColorAdapterTest {
    @Test
    fun `note foreground remains readable over the actual pill and mid-gray paper can drop its tint`() {
        val gray = ReaderTheme.custom(0xFF777777, 0xFF000000)
        for (theme in ReaderTheme.ALL + gray + ReaderTheme.custom(0xFF707070, 0xFFFFFFFF)) {
            val paper = Color(theme.background)
            val accent = Color(BookColorAdapter.linkAccentColor(theme))
            val colors = FootnoteColors(paper, accent)
            val surface = colors.veil.compositeOver(paper)
            val contrast = ReaderTheme.contrastRatio(surface.toArgb().toLong(), colors.ink.toArgb().toLong())
            assertTrue(contrast >= BookColorAdapter.MIN_CONTRAST, "${theme.label} 注标对比度 $contrast")
            if (theme == ReaderTheme.WHITE) {
                assertTrue(colors.veil.alpha > 0f)
                assertTrue(colors.ink != accent)
            }
            if (theme == gray) assertTrue(colors.veil.alpha == 0f)
        }
    }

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
