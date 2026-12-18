package com.radium.inkwell.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * 阅读浮层的强调色：App 任一预设的主色、放在任一款纸上，都得够 4.5:1 ——
 * 它当文字色用（文字按钮），也是实心按钮的底（上面的字是纸色）。不够线就是阅读设置里看不清选中的是哪一档。
 * 有色的纸不再用 App 主色，而是从纸的色相里取（[paperAccent]）：HyperOS 蓝压在米色纸上不协调。
 */
class ReaderAccentTest {

    private fun contrast(a: Color, b: Color): Float {
        val hi = maxOf(a.luminance(), b.luminance()) + 0.05f
        val lo = minOf(a.luminance(), b.luminance()) + 0.05f
        return hi / lo
    }

    @Test
    fun `内置纸色对白够 7 比 1 自定义中灰纸和控件至少够 4_5 比 1`() {
        val custom = listOf(ReaderTheme.custom(0xFF777777, 0xFF000000), ReaderTheme.custom(0xFF7B6281, 0xFFFFFFFF))
        for (paper in ReaderTheme.ALL + custom) {
            val bg = Color(paper.background)
            val ink = dialogueInk(paper, null)
            val minRatio = if (paper in custom) 4.5f else 7f
            assertTrue(contrast(ink, bg) >= minRatio, "${paper.label} 对白")
            if (paper !in custom) {
                assertTrue(!similarDialogueInk(ink, paper), "${paper.label} 对白与旁白接近 $ink")
            }
            for (preset in AppThemes.lightPresets + AppThemes.darkPresets) {
                val accent = readerColorScheme(paper, preset.scheme).primary
                val ratio = contrast(accent, bg)
                assertTrue(ratio >= 4.5f, "${paper.label} × ${preset.label}：%.2f:1".format(ratio))
            }
        }
    }

    @Test
    fun `自动配色避开正文蓝色且不影响纸张控件强调色`() {
        for (theme in listOf(ReaderTheme.WHITE, ReaderTheme.NIGHT)) {
            val blue = dialogueInk(theme, null)
            assertTrue(blue.blue > blue.red)
            val paper = theme.copy(textColor = blue.toArgb().toLong() and 0xFFFFFFFFL)
            val other = dialogueInk(paper, null)
            assertTrue(!similarDialogueInk(other, paper))
            assertTrue(contrast(other, Color(paper.background)) >= 7f)
            val base = AppThemes.lightPresets.first().scheme
            assertEquals(readerColorScheme(theme, base).primary, readerColorScheme(paper, base).primary)
        }
    }

    @Test
    fun `自定义色够清晰时原样保留换纸时只校正显示`() {
        val colors = listOf(0xFF0055EF, 0xFF9141AB, 0xFF1D6A32, 0xFFFFC04A, 0xFF000000, 0xFFFFFFFF)
        for (theme in ReaderTheme.ALL + ReaderTheme.custom(0xFF777777, 0xFF000000)) {
            val paper = Color(theme.background)
            for (color in colors) {
                val ink = dialogueInk(theme, color.toInt())
                assertTrue(contrast(ink, paper) >= 4.5f, "${theme.label} $color")
                if (contrast(Color(color), paper) >= 4.5f) assertEquals(Color(color), ink)
            }
        }
    }

    @Test
    fun `有色的纸取纸的色相，换成哪个 App 主色都一样`() {
        val tinted = listOf(ReaderTheme.PAPER, ReaderTheme.RICE, ReaderTheme.KRAFT, ReaderTheme.IVORY, ReaderTheme.GREEN, ReaderTheme.INKBLUE)
        val hyperOsBlue = Color(0xFF3482FF)
        for (paper in tinted) {
            val bg = Color(paper.background)
            val accent = paperAccent(bg, hyperOsBlue)
            assertNotEquals(hyperOsBlue, accent, paper.label)
            assertEquals(accent, paperAccent(bg, Color(0xFF92400E)), "${paper.label}：强调色不该再跟 App 主色走")
            val ratio = contrast(readerColorScheme(paper, AppThemes.lightPresets.first().scheme).primary, bg)
            assertTrue(ratio >= 4.5f, "${paper.label}：%.2f:1".format(ratio))
        }
    }

    @Test
    fun `米色一族都落在褐色上，不是压浓的土黄`() {
        for (paper in listOf(ReaderTheme.PAPER, ReaderTheme.RICE, ReaderTheme.KRAFT, ReaderTheme.IVORY)) {
            val accent = paperAccent(Color(paper.background), Color(0xFF3482FF))
            // 褐：红 > 绿 > 蓝，且红绿拉得开（土黄的红绿几乎相等）
            assertTrue(accent.red > accent.green && accent.green > accent.blue, paper.label)
            assertTrue(accent.red - accent.green > 0.1f, "${paper.label}：$accent")
        }
    }

    @Test
    fun `无色的纸沿用 App 主色`() {
        val appAccent = Color(0xFF3482FF)
        val neutral = listOf(ReaderTheme.WHITE, ReaderTheme.STONE, ReaderTheme.NIGHT, ReaderTheme.CHARCOAL, ReaderTheme.OBSIDIAN, ReaderTheme.OLED)
        for (paper in neutral) {
            assertEquals(appAccent, paperAccent(Color(paper.background), appAccent), paper.label)
        }
    }

    @Test
    fun `本来就够线的颜色原样不动`() {
        val dark = Color(0xFF2B3A55)
        val base = AppThemes.lightPresets.first().scheme.copy(primary = dark)
        assertEquals(dark, readerColorScheme(ReaderTheme.WHITE, base).primary)
    }

    @Test
    fun `自定义灰色纸的面板和卡片跨过明暗分界时文字仍清晰`() {
        val theme = ReaderTheme.custom(0xFF606060, 0xFFFFFFFF)
        val panel = readerColorScheme(theme, AppThemes.lightPresets.first().scheme).readerControls(onCard = false)
        val card = panel.readerControls(onCard = true)
        assertNotEquals(panel.onSurface, card.onSurface)
        assertTrue(contrast(panel.onSurface, panel.background) >= 4.5f)
        assertTrue(contrast(card.onSurface, card.surfaceContainer) >= 4.5f)
    }

    @Test
    fun `阅读设置在内置和自定义纸色上按面板与卡片分层校正`() {
        val custom = listOf(0xFF555555, 0xFF606060, 0xFF707070, 0xFF7B6281).map {
            ReaderTheme.custom(it, 0xFFFFFFFF)
        }
        for (theme in ReaderTheme.ALL + custom) {
            for (preset in AppThemes.lightPresets + AppThemes.darkPresets) {
                val panel = readerColorScheme(theme, preset.scheme).readerControls(onCard = false)
                val card = panel.readerControls(onCard = true)
                for ((scheme, surface) in listOf(panel to panel.background, card to card.surfaceContainer)) {
                    for (text in listOf(scheme.onSurface, scheme.onBackground, scheme.onSurfaceVariantSummary, scheme.primary)) {
                        val ratio = contrast(text, surface)
                        assertTrue(ratio >= 4.5f, "${theme.label} $text / $surface：%.2f:1".format(ratio))
                    }
                    assertTrue(contrast(scheme.onPrimary, scheme.primary) >= 4.5f)
                }
                assertTrue(contrast(panel.onTertiaryContainer, panel.background) >= 4.5f)
                assertTrue(contrast(card.onTertiaryContainer, card.tertiaryContainer) >= 4.5f)
            }
        }
    }
}
