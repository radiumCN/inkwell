package com.radium.inkwell.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GlassMaterialTest {
    @Test
    fun `系统和页面限制只影响有效材质且移除限制后恢复原选项`() {
        val switches = listOf(true, false)
        for (requested in PopupStyle.entries) {
            for (supported in switches) for (enabled in switches) {
                val effective = resolvedPopupStyle(requested, supported, enabled)
                val expected = if (supported && enabled) requested else PopupStyle.SOLID
                assertEquals(expected, effective)
                assertEquals(expected, effective.forReader(lightweightEffects = false))
                assertEquals(PopupStyle.SOLID, effective.forReader(lightweightEffects = true))
                assertNull(effective.forReader(lightweightEffects = true).glassMaterialOrNull())
                if (expected == PopupStyle.SOLID) {
                    assertNull(effective.glassMaterialOrNull())
                    assertEquals(1f, popupPanelAlpha(effective))
                }
            }
            assertEquals(requested, resolvedPopupStyle(requested, true, true))
        }
    }

    @Test
    fun `同窗口与独立窗口都区分两档玻璃`() {
        val soft = glassMaterial(true)
        val frosted = glassMaterial(false)
        assertEquals(soft, PopupStyle.SOFT_GLASS.glassMaterialOrNull())
        assertEquals(frosted, PopupStyle.GLASS.glassMaterialOrNull())
        assertEquals(4f, soft.downscale)
        assertEquals(6f, frosted.downscale)
        assertTrue(popupGlassBlurLarge(true) < popupGlassBlurLarge(false))
        assertTrue(popupGlassBlurMenu(true) < popupGlassBlurMenu(false))
        assertTrue(soft.windowBlur < frosted.windowBlur)
        assertTrue(soft.barBlur < frosted.barBlur && soft.barTintAlpha < frosted.barTintAlpha)
        assertTrue(soft.toolbarBlur < frosted.toolbarBlur && soft.snackbarBlur < frosted.snackbarBlur)
        assertTrue(popupPanelAlpha(PopupStyle.SOFT_GLASS) < popupPanelAlpha(PopupStyle.GLASS))
        assertTrue(popupPanelAlpha(PopupStyle.GLASS) < 1f)
    }

    @Test
    fun `深色柔光按遮罩上方叠加白光后的底色推算文字`() {
        val base = Color(0xff17191c)
        val glow = Color.White.copy(alpha = softGlowAlpha(true))
        val alpha = menuGlassTopAlpha(dark = true, soft = true)
        val floor = base.copy(alpha = alpha).compositeOver(Color.White)
        assertEquals(floor, overlayGlassFloor(base, alpha, dark = true))
        assertEquals(glow.compositeOver(floor), overlayGlassFloor(base, alpha, dark = true, soft = true))
    }
}
