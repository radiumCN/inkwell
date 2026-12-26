package com.radium.inkwell.reader.flip

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DualCurlGeometryTest {

    @Test
    fun forwardStartsFlatCrossesSpineAndFinishesFlat() {
        val w = 1000f
        val s = 500f

        val start = computeDualCurlGeometry(w, s, touchX = w, fromRight = true, cornerBottom = true, pinTouchY = false)
        assertEquals(0f, start.progress, 0.001f)
        assertFalse(start.pastSpine)
        assertEquals(1f, start.leafScaleX, 0.001f)
        assertEquals(0f, start.shadowAlpha, 0.001f)
        assertEquals(0f, start.cornerSkewPx, 0.001f)

        val mid = computeDualCurlGeometry(w, s, touchX = s, fromRight = true, cornerBottom = true, pinTouchY = false)
        assertEquals(0.5f, mid.progress, 0.001f)
        assertEquals(0f, mid.leafScaleX, 0.001f)
        assertEquals(1f, mid.shadowAlpha, 0.001f)
        assertEquals(0f, mid.cornerSkewPx, 0.001f)

        val past = computeDualCurlGeometry(w, s, touchX = 250f, fromRight = true, cornerBottom = true, pinTouchY = false)
        assertTrue(past.pastSpine)
        assertEquals(0.5f, past.leafScaleX, 0.001f)
        assertTrue(past.cornerSkewPx > 0f)

        val end = computeDualCurlGeometry(w, s, touchX = 0f, fromRight = true, cornerBottom = true, pinTouchY = false)
        assertEquals(1f, end.progress, 0.001f)
        assertTrue(end.pastSpine)
        assertEquals(1f, end.leafScaleX, 0.001f)
        assertEquals(0f, end.shadowAlpha, 0.001f)
    }

    @Test
    fun backwardIsSymmetricToForward() {
        val w = 1200f
        val s = 600f
        for (fraction in listOf(0f, 0.15f, 0.45f, 0.55f, 0.85f, 1f)) {
            val fwd = computeDualCurlGeometry(w, s, touchX = w * (1f - fraction), fromRight = true, cornerBottom = true, pinTouchY = false)
            val bwd = computeDualCurlGeometry(w, s, touchX = w * fraction, fromRight = false, cornerBottom = true, pinTouchY = false)
            assertEquals(fwd.progress, bwd.progress, 0.001f)
            assertEquals(fwd.pastSpine, bwd.pastSpine)
            assertEquals(fwd.leafScaleX, bwd.leafScaleX, 0.001f)
            assertEquals(fwd.shadowAlpha, bwd.shadowAlpha, 0.001f)
            assertEquals(fwd.cornerSkewPx, bwd.cornerSkewPx, 0.001f)
        }
    }

    @Test
    fun pinnedTouchYDisablesCornerSkew() {
        val g = computeDualCurlGeometry(1000f, 500f, touchX = 750f, fromRight = true, cornerBottom = true, pinTouchY = true)
        assertEquals(0f, g.cornerSkewPx, 0.001f)
        assertTrue(g.edgeBowPx > 0f)
    }

    @Test
    fun offCenterHingeAndOutOfRangeTouchStayFinite() {
        val g1 = computeDualCurlGeometry(1000f, 480f, touchX = -200f, fromRight = true, cornerBottom = false, pinTouchY = false)
        val g2 = computeDualCurlGeometry(1000f, 480f, touchX = 1400f, fromRight = false, cornerBottom = false, pinTouchY = false)
        assertFalse(g1.leafScaleX.isNaN())
        assertFalse(g2.leafScaleX.isNaN())
        assertEquals(1f, g1.progress, 0.001f)
        assertEquals(1f, g2.progress, 0.001f)
    }
}
