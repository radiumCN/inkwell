package com.radium.inkwell.ui.tags

import com.radium.inkwell.core.model.TagFilterState
import com.radium.inkwell.ui.components.popupGlassPalette
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.test.Test
import kotlin.test.assertTrue

class TagChipContrastTest {

    @Test
    fun `tag filter chips meet WCAG AA 4_5 contrast across all themes and popup styles`() {
        val presets = AppThemes.lightPresets.map { it.label to (it.scheme to false) } +
            AppThemes.darkPresets.map { it.label to (it.scheme to true) }

        for ((presetName, pair) in presets) {
            val (scheme, dark) = pair
            val styles = listOf(
                "SOLID" to null,
                "GLASS" to popupGlassPalette(scheme, scheme.background, topAlpha = 0.72f, dark = dark, soft = false)?.style,
                "SOFT_GLASS" to popupGlassPalette(scheme, scheme.background, topAlpha = 0.52f, dark = dark, soft = true)?.style,
            )
            for ((styleName, glassStyle) in styles) {
                for (state in TagFilterState.entries) {
                    val palette = resolveTagChipPalette(scheme, dark, glassStyle, state)
                    val ratio = AppThemes.contrast(palette.content, palette.effectiveFloor)
                    assertTrue(
                        ratio >= 4.5f,
                        "Low contrast ($ratio) for preset=$presetName dark=$dark style=$styleName state=$state",
                    )
                }
            }
        }
    }
}
