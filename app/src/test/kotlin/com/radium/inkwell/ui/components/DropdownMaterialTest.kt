package com.radium.inkwell.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.reader.readerHostColors
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import top.yukonga.miuix.kmp.theme.Colors

class DropdownMaterialTest {
    private val presets = AppThemes.lightPresets + AppThemes.darkPresets

    @Test
    fun `夜色纸张的更多菜单在暗底上保持浅色字和柔光`() {
        for (preset in presets) {
            val scheme = readerHostColors(ReaderTheme.NIGHT, preset.scheme, PopupStyle.SOFT_GLASS)
            val menu = scheme.dropdownMaterial(PopupStyle.SOFT_GLASS, overlay = true)
            assertEquals(PopupStyle.SOFT_GLASS, menu.style)
            assertTrue(menu.topAlpha < 1f)
            val surface = menu.container.copy(alpha = menu.topAlpha).compositeOver(scheme.surface)
            assertTrue(menu.content.luminance() > surface.luminance())
            checkContrast(preset.label, menu, surface)
        }
    }

    @Test
    fun `普通菜单与阅读菜单的正文说明及选中项在两种宿主和三档材质均可读`() {
        for (preset in presets) {
            checkMenus(preset.label, preset.scheme)
            for (paper in ReaderTheme.ALL) {
                checkMenus("${preset.label} × ${paper.label}", preset.scheme, paper)
            }
        }
    }

    @Test
    fun `自定义中灰纸色无法兼顾玻璃明暗两端时菜单整体退实色`() {
        val paper = ReaderTheme.custom(0xFF606060, 0xFFFFFFFF)
        val scheme = readerHostColors(paper, presets.first().scheme, PopupStyle.SOFT_GLASS)
        val solid = scheme.dropdownMaterial(PopupStyle.SOLID, overlay = true)
        for (style in listOf(PopupStyle.GLASS, PopupStyle.SOFT_GLASS)) {
            val menu = scheme.dropdownMaterial(style, overlay = true)
            assertEquals(solid, menu)
            checkContrast(paper.label, menu, menu.container)
        }
    }

    private fun checkMenus(name: String, base: Colors, paper: ReaderTheme? = null) {
        for (style in PopupStyle.entries) for (overlay in listOf(true, false)) {
            val scheme = if (paper == null) base else readerHostColors(paper, base, style)
            val label = "$name × $style，同窗口 $overlay"
            val menu = scheme.dropdownMaterial(style, overlay)
            assertEquals(style, menu.style, label)
            assertEquals(1f, menu.container.alpha, label)
            if (!overlay || style == PopupStyle.SOLID) {
                assertEquals(1f, menu.topAlpha, label)
                assertEquals(1f, menu.bottomAlpha, label)
            } else {
                assertTrue(menu.topAlpha <= menu.bottomAlpha && menu.bottomAlpha < 1f, label)
            }
            checkContrast(label, menu, menu.container)
            for (alpha in listOf(menu.topAlpha, menu.bottomAlpha)) {
                for (under in listOf(Color.Black, Color.White)) {
                    val base = menu.container.copy(alpha = alpha).compositeOver(under)
                    checkContrast(label, menu, base)
                    if (style.isSoftGlass) {
                        val glow = Color.White.copy(alpha = softGlowAlpha(isDarkTheme(scheme)))
                        checkContrast(label, menu, glow.compositeOver(base))
                    }
                }
            }
        }
    }

    private fun checkContrast(label: String, menu: DropdownMaterial, surface: Color) {
        for (ink in listOf(menu.content, menu.summary, menu.accent)) {
            val ratio = AppThemes.contrast(ink.compositeOver(surface), surface)
            assertTrue(ratio >= 4.5f, "$label 对比度 $ratio，文字 $ink，背景 $surface")
        }
    }
}
