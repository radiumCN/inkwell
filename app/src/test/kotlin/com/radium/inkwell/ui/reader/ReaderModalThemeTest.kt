package com.radium.inkwell.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.dialogGlassTopAlpha
import com.radium.inkwell.ui.components.popupGlassPalette
import com.radium.inkwell.ui.components.isDarkTheme
import com.radium.inkwell.ui.components.toolbarGlassContrast
import com.radium.inkwell.ui.components.toolbarGlassVeil
import com.radium.inkwell.ui.components.softGlowAlpha
import com.radium.inkwell.ui.components.popupTitleColor
import com.radium.inkwell.ui.components.sheetGlassTopAlpha
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderModalThemeTest {
    @Test
    fun `纸色决定阅读弹层的标题说明和查找结果在各档材质下的对比度`() {
        for (preset in AppThemes.lightPresets + AppThemes.darkPresets) {
            for (theme in ReaderTheme.ALL + ReaderTheme.custom(0xFFA0A0A0, 0xFF000000)) for (style in PopupStyle.entries) {
                val host = readerHostColors(theme, preset.scheme, style)
                val dark = isDarkTheme(host)
                val soft = style.isSoftGlass
                val base = readerOverlayOf(Color(theme.background))
                assertEquals(base, host.background)
                fun check(ink: Color, surface: Color) {
                    val ratio = AppThemes.contrast(ink.compositeOver(surface), surface)
                    assertTrue(ratio >= 4.5f, "${preset.label} ${theme.label} $style $ink / $surface = $ratio")
                }
                check(host.onSurface, base)
                check(host.onSurfaceVariantSummary, base)
                check(host.onPrimary, host.primary)
                check(host.onSurfaceContainerHighest, host.surfaceContainerHighest)
                check(host.onSurfaceContainer, host.surfaceContainer)
                check(host.onSurfaceContainerVariant, host.surfaceContainer)
                if (!style.usesGlass) continue

                for (top in listOf(sheetGlassTopAlpha(dark, soft), dialogGlassTopAlpha(dark, soft))) {
                    val title = popupTitleColor(host, base, top, dark, soft)
                    if (theme == ReaderTheme.NIGHT || theme == ReaderTheme.IVORY) assertNotNull(title)
                    if (title == null) continue // 自定义或中间明度的底色允许回退实色
                    val palette = assertNotNull(popupGlassPalette(host, base, top, dark, soft))
                    val body = palette.colors
                    val glass = palette.style
                    for (bg in readerPanelSurfaces(base, top, Color.Black, Color.White, dark, soft)) {
                        check(host.onSurface, bg)
                        check(body.onSurfaceContainer, glass.innerCardColor.compositeOver(bg))
                        check(body.onSurfaceContainerVariant, glass.innerCardColor.compositeOver(bg))
                        for (layer in listOf(bg, glass.innerCardColor.compositeOver(bg))) {
                            check(body.onSurface, layer)
                            check(body.onSurfaceVariantSummary, layer)
                            check(body.error, layer)
                            check(body.onSurfaceSecondary, layer)
                            check(glass.readablePrimary, layer)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `悬浮条对两端都不可读的纸色回退实色并保留操作色对比度`() {
        for (paper in listOf(0xFF404040L, 0xFF606060L, 0xFFA0A0A0L)) {
            val ink = if (paper == 0xFFA0A0A0L) 0xFF000000L else 0xFFFFFFFFL
            for (soft in listOf(false, true)) {
                val panel = readerColorScheme(ReaderTheme.custom(paper, ink), AppThemes.lightPresets.first().scheme)
                val card = panel.surfaceContainer
                val glass = toolbarGlassContrast(card, true, soft)
                if (paper == 0xFF404040L && soft) assertNull(glass)
                if (paper == 0xFFA0A0A0L) assertNotNull(glass)
                val veil = toolbarGlassVeil(card, true, soft)
                val surfaces = if (glass == null) listOf(card) else {
                    val high = veil.compositeOver(Color.White)
                    listOf(card, veil.compositeOver(Color.Black), veil.compositeOver(panel.surface),
                        if (soft) Color.White.copy(alpha = softGlowAlpha(true)).compositeOver(high) else high)
                }
                for (color in listOf(panel.onSurface, panel.primary, panel.error, panel.onSurfaceVariantSummary)) {
                    val text = glass?.readable(color) ?: AppThemes.readableOn(color, card)
                    for (surface in surfaces) assertTrue(AppThemes.contrast(text, surface) >= 4.5f)
                }
            }
        }
    }

    @Test
    fun `中灰纸上的面板不能兼顾明暗两端时保留原色底板`() {
        val paper = ReaderTheme.custom(0xFF606060, 0xFFFFFFFF)
        val panel = readerHostColors(paper, AppThemes.lightPresets.first().scheme, PopupStyle.SOFT_GLASS)
        assertNull(popupTitleColor(panel, panel.background, sheetGlassTopAlpha(true, true), dark = true, soft = true))
        assertTrue(AppThemes.contrast(panel.onSurface, panel.background) >= 4.5f)
    }
}
