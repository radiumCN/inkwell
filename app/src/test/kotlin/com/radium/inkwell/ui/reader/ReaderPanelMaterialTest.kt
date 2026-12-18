package com.radium.inkwell.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.popupPanelAlpha
import com.radium.inkwell.ui.components.softGlowAlpha
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderPanelMaterialTest {
    private val presets = AppThemes.lightPresets + AppThemes.darkPresets
    private val gray = ReaderTheme.custom(0xFF606060, 0xFFFFFFFF)

    @Test
    fun `目录与书签在缺少取样层或纸色无法兼顾明暗背景时一起回退`() {
        for (style in PopupStyle.entries) {
            for (paper in ReaderTheme.ALL + gray) {
                val scheme = readerColorScheme(paper, presets.first().scheme)
                for (hasBackdrop in listOf(true, false)) {
                    val panel = scheme.readerTocMaterial(style, hasBackdrop)
                    val expected = if (hasBackdrop && paper != gray) style else PopupStyle.SOLID
                    assertEquals(expected, panel.style, "${paper.label} × $style，取样层 $hasBackdrop")
                    assertEquals(scheme.background, panel.scheme.background)
                    if (expected == PopupStyle.SOLID) {
                        assertNull(panel.glass)
                        assertEquals(1f, popupPanelAlpha(panel.style))
                    } else {
                        assertTrue(assertNotNull(panel.glass).innerCardColor.alpha < 1f)
                    }
                }
            }
        }
    }

    @Test
    fun `两种目录玻璃在黑白底与顶端漫反射下均可读，内卡随风格变化`() {
        for (paper in ReaderTheme.ALL) for (preset in presets) {
            val scheme = readerColorScheme(paper, preset.scheme)
            val soft = scheme.readerTocMaterial(PopupStyle.SOFT_GLASS, hasBackdrop = true)
            val frost = scheme.readerTocMaterial(PopupStyle.GLASS, hasBackdrop = true)
            assertTrue(popupPanelAlpha(soft.style) < popupPanelAlpha(frost.style))
            val softCard = assertNotNull(soft.glass).innerCardColor
            val frostCard = assertNotNull(frost.glass).innerCardColor
            assertTrue(softCard.alpha < frostCard.alpha)
            for (panel in listOf(soft, frost)) {
                val colors = panel.scheme
                val glass = assertNotNull(panel.glass)
                val tint = colors.background.copy(alpha = popupPanelAlpha(panel.style))
                val label = "${paper.label} × ${preset.label} × ${panel.style}"
                for (under in listOf(Color.Black, Color.White)) {
                    for (surface in surfaces(tint, under, panel.style.isSoftGlass, paper.isDark)) {
                        checkContrast(label, surface, colors.onSurface, colors.onSurfaceVariantSummary, colors.primary)
                        val card = glass.innerCardColor.compositeOver(surface)
                        checkContrast(label, card, colors.onSurfaceContainer, colors.onSurfaceContainerVariant, glass.readablePrimary)
                    }
                }
            }
        }
    }

    @Test
    fun `设置面板与独立滑轨在纸墨及黑白插图上保留玻璃并保持可读，跨明暗边界回退`() {
        for (soft in listOf(true, false)) {
            val grayPanel = readerColorScheme(gray, presets.first().scheme).readerControls(onCard = false)
            assertNull(readerSettingsGlass(grayPanel, soft))
            for (paper in ReaderTheme.ALL) for (preset in presets) {
                val panel = readerColorScheme(paper, preset.scheme).readerControls(onCard = false)
                val ink = Color(paper.textColor)
                val page = Color(paper.background)
                val label = "${paper.label} × ${preset.label}，柔光 $soft"
                val glass = assertNotNull(readerSettingsGlass(panel, soft), label)
                assertEquals(soft, glass.soft, label)
                assertTrue(glass.topAlpha < glass.bottomAlpha && glass.bottomAlpha < 1f, label)
                val style = if (soft) PopupStyle.SOFT_GLASS else PopupStyle.GLASS
                val toc = assertNotNull(panel.readerTocMaterial(style, hasBackdrop = true).glass, label)
                assertEquals(toc.innerCardColor, glass.popupStyle.innerCardColor, label)
                val colors = glass.sheetScheme
                val accent = glass.popupStyle.readablePrimary
                val sheet = colors.background.copy(alpha = glass.topAlpha)
                val slider = colors.surfaceContainer.copy(alpha = readerSliderAlpha(paper.isDark, soft))
                for (under in listOf(ink, page, Color.Black, Color.White)) {
                    for (surface in surfaces(sheet, under, soft, paper.isDark)) {
                        checkContrast(label, surface, colors.onSurface, colors.onSurfaceVariantSummary, accent)
                        checkContrast(label, surface, colors.onBackground, colors.onBackgroundVariant, colors.onTertiaryContainer)
                        val card = glass.popupStyle.innerCardColor.compositeOver(surface)
                        checkContrast(label, card, colors.onSurfaceContainer, colors.onSurfaceContainerVariant, accent)
                    }
                    for (surface in surfaces(slider, under, soft, paper.isDark)) {
                        checkContrast(label, surface, colors.onSurfaceContainer, colors.onSurfaceContainerVariant, accent)
                    }
                }
            }
        }
    }

    private fun surfaces(tint: Color, under: Color, soft: Boolean, dark: Boolean): List<Color> {
        val base = tint.compositeOver(under)
        val glow = Color.White.copy(alpha = softGlowAlpha(dark))
        return if (soft) listOf(base, glow.compositeOver(base)) else listOf(base)
    }

    private fun checkContrast(label: String, surface: Color, title: Color, summary: Color, accent: Color) {
        for (ink in listOf(title, summary, accent)) {
            val contrast = AppThemes.contrast(ink, surface)
            assertTrue(contrast >= 4.5f, "$label 对比度 $contrast，文字 $ink，背景 $surface")
        }
    }
}
