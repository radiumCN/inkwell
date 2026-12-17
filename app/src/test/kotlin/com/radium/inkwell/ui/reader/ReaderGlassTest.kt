package com.radium.inkwell.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.components.snackbarGlassFloor
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 阅读玻璃上的强调色字（自动换源胶囊的「撤销」）读不读得清。
 *
 * 底按 [readerGlassFloor] 算：浮层色叠八成压在一整片正文色上 —— 纸面上只有纸和字，糊开的底坏不过这个。
 * 强调色和阅读主题里一样取（[paperAccent] → 纸上够线），再经 [readerGlassAction] 推一档。
 */
class ReaderGlassTest {

    private fun contrast(a: Color, b: Color): Float {
        val hi = maxOf(a.luminance(), b.luminance()) + 0.05f
        val lo = minOf(a.luminance(), b.luminance()) + 0.05f
        return hi / lo
    }

    private val presets = AppThemes.lightPresets + AppThemes.darkPresets

    @Test
    fun `书签提示与撤销键在纸张主题和实色降级中保持对比度`() {
        for (paper in ReaderTheme.ALL) {
            for (preset in presets) {
                val scheme = readerColorScheme(paper, preset.scheme)
                val solid = scheme.onSecondaryVariant
                val floor = snackbarGlassFloor(solid)
                for (color in listOf(scheme.primary, scheme.secondaryVariant)) {
                    val ink = AppThemes.readableOn(color, floor)
                    assertTrue(contrast(ink, floor) >= 4.5f, paper.label)
                    assertTrue(contrast(ink, solid) >= 4.5f, paper.label)
                }
            }
        }
    }

    @Test
    fun `顶底栏的主次文字在玻璃和实色上都可读，跨明暗分界时回退实色`() {
        val gray = ReaderTheme.custom(0xFF606060, 0xFFFFFFFF)
        for (theme in ReaderTheme.ALL + gray) {
            val panel = readerColorScheme(theme, presets.first().scheme).readerControls(onCard = false)
            val ink = Color(theme.textColor)
            val glass = panel.readerBarGlassColors(ink)
            if (theme == gray) {
                assertTrue(glass == null)
                continue
            }
            assertTrue(glass != null, theme.label)
            val tint = panel.background
            for (surface in listOf(tint, readerGlassFloor(tint, ink), readerGlassFloor(tint, panel.surface))) {
                assertTrue(contrast(glass.onSurface, surface) >= 4.5f, theme.label)
                assertTrue(contrast(glass.onSurfaceVariantSummary, surface) >= 4.5f, theme.label)
                assertTrue(contrast(glass.primary, surface) >= 4.5f, theme.label)
            }
        }
    }

    @Test
    fun `每一款纸配每一个 App 主色，玻璃上的「撤销」都够 4_5 比 1`() {
        for (paper in ReaderTheme.ALL) {
            val bg = Color(paper.background)
            val ink = Color(paper.textColor)
            val tint = readerOverlayOf(bg)
            for (preset in presets) {
                val name = preset.label
                val accent = readerColorScheme(paper, preset.scheme).primary
                val action = readerGlassAction(accent, tint, ink)
                val ratio = contrast(action, readerGlassFloor(tint, ink))
                assertTrue(ratio >= 4.5f, "${paper.label} × $name：%.2f:1".format(ratio))
            }
        }
    }

    /**
     * 浅纸的玻璃底透进了深色的字，亮度掉到 0.5 以下：要是按「底色亮不亮过 0.5」定方向，褐会被往白里推、越推越糊。
     * 浅纸上只许往深里推，深纸上只许往亮里推
     */
    @Test
    fun `浅纸上的「撤销」往深里推，深纸上往亮里推`() {
        for (paper in ReaderTheme.ALL) {
            val bg = Color(paper.background)
            val tint = readerOverlayOf(bg)
            for (preset in presets) {
                val name = preset.label
                val accent = readerColorScheme(paper, preset.scheme).primary
                val action = readerGlassAction(accent, tint, Color(paper.textColor))
                if (paper.isDark) {
                    assertTrue(action.luminance() >= accent.luminance(), "${paper.label} × $name：深纸上被压暗了")
                } else {
                    assertTrue(action.luminance() <= accent.luminance(), "${paper.label} × $name：浅纸上被提亮了")
                }
            }
        }
    }

    @Test
    fun `阅读设置全板磨砂与玻璃内卡在全部纸色与主题下均满足 4_5 比 1，极端中灰纸回退实色`() {
        val midGray = ReaderTheme.custom(0xFF606060, 0xFFFFFFFF)
        val grayPanel = readerColorScheme(midGray, presets.first().scheme).readerControls(onCard = false)
        assertNull(
            readerSettingsGlass(grayPanel, Color(midGray.textColor), Color(midGray.background)),
            "极端中灰纸应自动回退实色面板",
        )

        for (paper in ReaderTheme.ALL) {
            val paperColor = Color(paper.background)
            val ink = Color(paper.textColor)
            for (preset in presets) {
                val panel = readerColorScheme(paper, preset.scheme).readerControls(onCard = false)
                val glass = assertNotNull(
                    readerSettingsGlass(panel, ink, paperColor),
                    "${paper.label} × ${preset.label} 不应回退实色",
                )
                val overlay = panel.background
                val sheetOverInk = readerSettingsGlassFloor(overlay, glass.topAlpha, ink)
                val sheetOverPaper = readerSettingsGlassFloor(overlay, glass.topAlpha, paperColor)
                val sheetSurfaces = listOf(overlay, sheetOverInk, sheetOverPaper)

                for (surface in sheetSurfaces) {
                    assertTrue(
                        contrast(glass.sheetScheme.onSurface, surface) >= 4.5f,
                        "${paper.label} × ${preset.label} 面板正文对比度不足",
                    )
                    assertTrue(
                        contrast(glass.sheetScheme.onSurfaceVariantSummary, surface) >= 4.5f,
                        "${paper.label} × ${preset.label} 面板次要文字对比度不足",
                    )
                    assertTrue(
                        contrast(glass.sheetScheme.onTertiaryContainer, surface) >= 4.5f,
                        "${paper.label} × ${preset.label} 面板页签强调色对比度不足",
                    )
                    assertTrue(
                        contrast(glass.popupStyle.readablePrimary, surface) >= 4.5f,
                        "${paper.label} × ${preset.label} 面板文字按钮对比度不足",
                    )
                }
                assertTrue(
                    glass.sheetScheme.primary == panel.primary,
                    "${paper.label} × ${preset.label} 滑轨与开关强调色不应被推淡",
                )

                val cardScheme = glass.sheetScheme.readerControls(onCard = true)
                val glassCard = glass.popupStyle.innerCardColor
                val cardSurfaces = listOf(
                    panel.surfaceContainer,
                    glassCard.compositeOver(sheetOverInk),
                    glassCard.compositeOver(sheetOverPaper),
                )
                for (surface in cardSurfaces) {
                    assertTrue(
                        contrast(cardScheme.onSurface, surface) >= 4.5f,
                        "${paper.label} × ${preset.label} 玻璃内卡正文对比度不足",
                    )
                    assertTrue(
                        contrast(cardScheme.onSurfaceVariantSummary, surface) >= 4.5f,
                        "${paper.label} × ${preset.label} 玻璃内卡摘要对比度不足",
                    )
                    assertTrue(
                        contrast(glass.popupStyle.readablePrimary, surface) >= 4.5f,
                        "${paper.label} × ${preset.label} 玻璃内卡文字按钮对比度不足",
                    )
                }
            }
        }
    }

    @Test
    fun `阅读设置柔光玻璃在全部预设纸张下同样满足对比度要求`() {
        for (paper in ReaderTheme.ALL) {
            val paperColor = Color(paper.background)
            val ink = Color(paper.textColor)
            for (preset in presets) {
                val panel = readerColorScheme(paper, preset.scheme).readerControls(onCard = false)
                val glass = assertNotNull(
                    readerSettingsGlass(panel, ink, paperColor, soft = true),
                    "${paper.label} × ${preset.label} 柔光模式不应回退实色",
                )
                assertTrue(glass.soft)
                val overlay = panel.background
                val sheetOverInk = readerSettingsGlassFloor(overlay, glass.topAlpha, ink)
                val sheetOverPaper = readerSettingsGlassFloor(overlay, glass.topAlpha, paperColor)
                for (surface in listOf(overlay, sheetOverInk, sheetOverPaper)) {
                    assertTrue(
                        contrast(glass.sheetScheme.onSurface, surface) >= 4.5f,
                        "${paper.label} × ${preset.label} 柔光面板正文对比度不足",
                    )
                    assertTrue(
                        contrast(glass.popupStyle.readablePrimary, surface) >= 4.5f,
                        "${paper.label} × ${preset.label} 柔光面板文字按钮对比度不足",
                    )
                }
            }
        }
    }

    @Test
    fun `顶底栏与浮卡在柔光玻璃下全部预设纸张都满足 4_5 比 1，跨明暗分界回退实色`() {
        val gray = ReaderTheme.custom(0xFF606060, 0xFFFFFFFF)
        for (theme in ReaderTheme.ALL + gray) {
            val panel = readerColorScheme(theme, presets.first().scheme).readerControls(onCard = false)
            val ink = Color(theme.textColor)
            val glass = panel.readerBarGlassColors(ink, soft = true)
            if (theme == gray) {
                assertNull(glass)
                continue
            }
            assertNotNull(glass, "${theme.label} 柔光顶底栏不应回退实色")
            val tint = panel.background
            for (surface in listOf(tint, readerGlassFloor(tint, ink, soft = true), readerGlassFloor(tint, panel.surface, soft = true))) {
                assertTrue(contrast(glass.onSurface, surface) >= 4.5f, "${theme.label} 柔光顶底栏正文对比度不足")
                assertTrue(contrast(glass.onSurfaceVariantSummary, surface) >= 4.5f, "${theme.label} 柔光顶底栏次要文字对比度不足")
                assertTrue(contrast(glass.primary, surface) >= 4.5f, "${theme.label} 柔光顶底栏强调色对比度不足")
            }
            for (preset in presets) {
                val accent = readerColorScheme(theme, preset.scheme).primary
                val action = readerGlassAction(accent, tint, ink, soft = true)
                val ratio = contrast(action, readerGlassFloor(tint, ink, soft = true))
                assertTrue(ratio >= 4.5f, "${theme.label} × ${preset.label} 柔光强调色：%.2f:1".format(ratio))
            }
        }
    }
}
