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
            val glassPalette = popupGlassPalette(scheme, scheme.background, topAlpha = 0.72f, dark = dark, soft = false)
            val softGlassPalette = popupGlassPalette(scheme, scheme.background, topAlpha = 0.52f, dark = dark, soft = true)
            val styles = listOf(
                Triple("SOLID", scheme, null),
                Triple("GLASS", glassPalette?.colors ?: scheme, glassPalette?.style),
                Triple("SOFT_GLASS", softGlassPalette?.colors ?: scheme, softGlassPalette?.style),
            )
            for ((styleName, effectiveScheme, glassStyle) in styles) {
                for (state in TagFilterState.entries) {
                    val palette = resolveTagChipPalette(effectiveScheme, dark, glassStyle, state)
                    val ratio = AppThemes.contrast(palette.content, palette.effectiveFloor)
                    assertTrue(
                        ratio >= 4.5f,
                        "Low contrast ($ratio) for preset=$presetName dark=$dark style=$styleName state=$state",
                    )
                    if (state == TagFilterState.EXCLUDE) {
                        assertTrue(
                            palette.container.red > palette.container.green && palette.container.red > palette.container.blue,
                            "Exclude chip lost red hue for preset=$presetName dark=$dark style=$styleName container=${palette.container}",
                        )
                    }
                }
            }
        }
    }
}
