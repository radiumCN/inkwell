package com.radium.inkwell.ui.components

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Test
import top.yukonga.miuix.kmp.basic.ListPopupDefaults
import top.yukonga.miuix.kmp.basic.PopupPositionProvider

class OverlayDropdownPositionTest {

    @Test
    fun `dropdown stays 8dp from anchor instead of adding system bar height`() {
        val provider = ListPopupDefaults.DropdownPositionProvider
        val bounds = overlayDropdownDisplayBounds(
            hostOrigin = IntOffset.Zero,
            hostSize = IntSize(1080, 2400),
            windowSize = IntSize(1080, 2400),
            safeLeft = 0,
            safeTop = 120,
            safeRight = 0,
            safeBottom = 96,
            edgeHorizontal = 36,
        )
        // 8dp @ 3x = 24px
        val popupMargin = IntRect(left = 0, top = 24, right = 0, bottom = 24)
        val popupSize = IntSize(660, 620)

        // 第一行左侧书封，向下展开：间距恰好是 24px（8dp），不会多出 96px 导航栏高度；左缘留 36px 屏边距。
        val topAnchor = IntRect(left = 36, top = 620, right = 348, bottom = 1120)
        val below = provider.calculatePosition(
            anchorBounds = topAnchor,
            windowBounds = bounds,
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = popupSize,
            popupMargin = popupMargin,
            alignment = PopupPositionProvider.Align.End,
        )
        assertEquals(topAnchor.bottom + 24, below.y)
        assertEquals(36, below.x)

        // 底部书封，向上展开：间距恰好是 24px（8dp），不会多出 120px 状态栏高度。
        val bottomAnchor = IntRect(left = 732, top = 1720, right = 1044, bottom = 2220)
        val above = provider.calculatePosition(
            anchorBounds = bottomAnchor,
            windowBounds = bounds,
            layoutDirection = LayoutDirection.Ltr,
            popupContentSize = popupSize,
            popupMargin = popupMargin,
            alignment = PopupPositionProvider.Align.End,
        )
        assertEquals(bottomAnchor.top - popupSize.height - 24, above.y)
        assertEquals(bottomAnchor.right - popupSize.width, above.x)
    }

    @Test
    fun `two-pane right host converts window insets into host coordinates`() {
        val bounds = overlayDropdownDisplayBounds(
            hostOrigin = IntOffset(800, 0),
            hostSize = IntSize(1600, 1400),
            windowSize = IntSize(2400, 1400),
            safeLeft = 96,
            safeTop = 80,
            safeRight = 48,
            safeBottom = 64,
            edgeHorizontal = 24,
        )
        assertEquals(IntRect(left = 24, top = 80, right = 1600 - 48 - 24, bottom = 1400 - 64), bounds)
    }
}
