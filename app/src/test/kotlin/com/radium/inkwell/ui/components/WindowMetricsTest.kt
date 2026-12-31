package com.radium.inkwell.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WindowMetricsTest {

    @Test
    fun compactPhoneRemainsCompact() {
        assertEquals(WindowTier.COMPACT, resolveWindowTier(412f, verticalHinge = null))
        assertEquals(WindowTier.COMPACT, resolveWindowTier(599f, verticalHinge = null))
    }

    @Test
    fun wideFoldableWithoutVerticalHingeIsMedium() {
        // 阔折叠（约 600dp 宽，16:10）与平板竖屏（720dp）不拆双栏。
        assertEquals(WindowTier.MEDIUM, resolveWindowTier(600f, verticalHinge = null))
        assertEquals(WindowTier.MEDIUM, resolveWindowTier(720f, verticalHinge = null))
        assertEquals(WindowTier.MEDIUM, resolveWindowTier(839f, verticalHinge = null))
    }

    @Test
    fun tabletLandscapeAndBigFoldVerticalHingeAreExpanded() {
        assertEquals(WindowTier.EXPANDED, resolveWindowTier(840f, verticalHinge = null))
        assertEquals(WindowTier.EXPANDED, resolveWindowTier(1120f, verticalHinge = null))

        // 大折叠展开（720dp 宽，density=3 → 2160px），中部存在竖向折痕。
        val hinge = selectVerticalHinge(
            hingeLeftPx = 1074f,
            hingeTopPx = 0f,
            hingeRightPx = 1086f,
            hingeBottomPx = 2200f,
            viewportWidthPx = 2160f,
            viewportHeightPx = 2200f,
            density = 3f,
        )
        assertNotNull(hinge)
        assertEquals(1080f, hinge!!.centerPx, 0.01f)
        assertEquals(WindowTier.EXPANDED, resolveWindowTier(720f, verticalHinge = hinge))
    }

    @Test
    fun horizontalHingeAndNarrowSidesAreIgnored() {
        // 阔折叠或翻盖折叠屏的横向折痕不触发左右分栏。
        val horizontal = selectVerticalHinge(
            hingeLeftPx = 0f,
            hingeTopPx = 1430f,
            hingeRightPx = 1800f,
            hingeBottomPx = 1450f,
            viewportWidthPx = 1800f,
            viewportHeightPx = 2880f,
            density = 3f,
        )
        assertNull(horizontal)

        // 单侧不足 280dp 时也不强拆双栏。
        val narrow = selectVerticalHinge(
            hingeLeftPx = 740f,
            hingeTopPx = 0f,
            hingeRightPx = 760f,
            hingeBottomPx = 2000f,
            viewportWidthPx = 1500f,
            viewportHeightPx = 2000f,
            density = 3f,
        )
        assertNull(narrow)
    }

    @Test
    fun twoDimensionalOrientationRulesCoverPortraitAndPhoneLandscape() {
        // 13 寸大平板竖屏（900×1366dp）：不启用双栏导航/自动双栏/左焦点柱，目录走居中两档底板。
        val bigTabletPortrait = AppWindowLayout(900f, 1366f, WindowTier.EXPANDED)
        assertEquals(false, bigTabletPortrait.prefersDualPane)
        assertEquals(false, bigTabletPortrait.autoDualPage)
        assertEquals(false, bigTabletPortrait.usesTabletShelfPillar)
        assertEquals(false, bigTabletPortrait.usesInlineShelfFilters)
        assertEquals(false, bigTabletPortrait.usesTocSideDrawer)

        // 阔折叠竖持（600×960dp）与 11 寸平板竖屏（700×1120dp）：目录走居中两档底板（方案 1）。
        val wideFoldPortrait = AppWindowLayout(600f, 960f, WindowTier.MEDIUM)
        assertEquals(false, wideFoldPortrait.usesTocSideDrawer)
        assertEquals(false, wideFoldPortrait.usesTabletShelfPillar)

        // 平板横屏（1120×700dp）与阔折叠横持（960×600dp）：全面开启横屏双栏、书架方案 B 与目录侧边抽屉。
        val tabletLandscape = AppWindowLayout(1120f, 700f, WindowTier.EXPANDED)
        assertEquals(true, tabletLandscape.prefersDualPane)
        assertEquals(true, tabletLandscape.autoDualPage)
        assertEquals(true, tabletLandscape.usesTabletShelfPillar)
        assertEquals(true, tabletLandscape.usesInlineShelfFilters)
        assertEquals(true, tabletLandscape.usesTocSideDrawer)

        // 直板手机横屏（915×412dp）：矮屏禁止书架左焦点柱与双栏设置，保留单行融合顶栏、阅读双栏与目录侧边抽屉。
        val phoneLandscape = AppWindowLayout(915f, 412f, WindowTier.EXPANDED)
        assertEquals(false, phoneLandscape.prefersDualPane)
        assertEquals(false, phoneLandscape.usesTabletShelfPillar)
        assertEquals(true, phoneLandscape.usesInlineShelfFilters)
        assertEquals(true, phoneLandscape.autoDualPage)
        assertEquals(true, phoneLandscape.usesTocSideDrawer)

        // 大折叠内屏（720×840dp，带竖折痕）：阅读器与设置双栏开启、目录走侧栏，但书架不强塞 280dp 左柱。
        val bigFold = AppWindowLayout(720f, 840f, WindowTier.EXPANDED, verticalHinge = VerticalHinge(1070f, 1090f))
        assertEquals(true, bigFold.prefersDualPane)
        assertEquals(true, bigFold.autoDualPage)
        assertEquals(false, bigFold.usesTabletShelfPillar)
        assertEquals(true, bigFold.usesTocSideDrawer)
    }
}
