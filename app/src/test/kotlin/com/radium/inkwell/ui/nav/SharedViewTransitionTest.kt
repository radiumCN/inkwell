package com.radium.inkwell.ui.nav

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.IntSize
import com.itgsa.animation.sharedview.ViewAnimationExtras
import com.itgsa.animation.sharedview.ViewAnimationType
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class SharedViewTransitionTest {

    @Test
    fun `SharedView 模糊只在 ROM 声明能力时请求`() {
        assertFalse(supportsSharedViewBlur(emptyMap()))
        assertTrue(supportsSharedViewBlur(mapOf(ViewAnimationExtras.EXTRA_BLUR to "boolean")))
    }

    @Test
    fun `bounds 坐标系按协议第二段 token 优先解析并保留老格式兜底`() {
        assertEquals(SharedViewCoordinateSpace.SCREEN, parseBoundsCoordinateSpace(null))
        assertEquals(SharedViewCoordinateSpace.SCREEN, parseBoundsCoordinateSpace(""))
        assertEquals(SharedViewCoordinateSpace.SCREEN, parseBoundsCoordinateSpace("rect"))
        assertEquals(SharedViewCoordinateSpace.SCREEN, parseBoundsCoordinateSpace("rect|View bounds on screen"))
        assertEquals(SharedViewCoordinateSpace.SCREEN, parseBoundsCoordinateSpace("rect|SCREEN|View bounds"))
        assertEquals(SharedViewCoordinateSpace.WINDOW, parseBoundsCoordinateSpace("rect|WINDOW|View bounds"))
        assertEquals(SharedViewCoordinateSpace.WINDOW, parseBoundsCoordinateSpace("rect| window |desc"))
        // 第二段已明确声明 SCREEN 时，描述里带 window 字样也不应被误判
        assertEquals(SharedViewCoordinateSpace.SCREEN, parseBoundsCoordinateSpace("rect|SCREEN|window relative note"))
        // 老格式无标准 token 时，靠描述里包含 WINDOW 兜底
        assertEquals(SharedViewCoordinateSpace.WINDOW, parseBoundsCoordinateSpace("rect|View bounds in window"))
    }

    @Test
    fun `返回与兜底动画类型只按设备声明的支持集合选取`() {
        assertNull(chooseFallbackBackAnimType(null))
        assertNull(chooseFallbackBackAnimType(emptyMap()))
        assertNull(chooseExceptionFallbackAnimType(emptyMap()))

        // 仅声明 int（可写但精确集合未知）时使用推荐的中心收缩退出
        val generic = mapOf(
            ViewAnimationExtras.EXTRA_BACK_ANIM_TYPE to "int",
            ViewAnimationExtras.EXTRA_FALLBACK_ANIM_TYPE to "int",
        )
        assertEquals(ViewAnimationType.VIEW_ANIM_EXPLODE_OUT, chooseFallbackBackAnimType(generic))
        assertEquals(ViewAnimationType.VIEW_ANIM_EXPLODE_OUT, chooseExceptionFallbackAnimType(generic))

        // 机器可读支持集合里不包含 EXPLODE_OUT 时，按 FADE_OUT -> FOLLOW_SYSTEM 降级
        val fadeOnly = mapOf(
            ViewAnimationExtras.EXTRA_BACK_ANIM_TYPE to "int|VIEW_ANIM_DEFAULT,VIEW_ANIM_FADE_OUT,VIEW_ANIM_FOLLOW_SYSTEM|Back",
            ViewAnimationExtras.EXTRA_FALLBACK_ANIM_TYPE to "int|VIEW_ANIM_DEFAULT,VIEW_ANIM_NONE|Fallback",
        )
        assertEquals(ViewAnimationType.VIEW_ANIM_FADE_OUT, chooseFallbackBackAnimType(fadeOnly))
        // fallback 仅支持 DEFAULT / NONE 时不写入不在支持集合内的兜底类型
        assertNull(chooseExceptionFallbackAnimType(fadeOnly))

        // 第二段含未知 token 时按规范视为精确集合未知，回落推荐值
        val unknownToken = mapOf(
            ViewAnimationExtras.EXTRA_BACK_ANIM_TYPE to "int|VIEW_ANIM_FUTURE|desc",
        )
        assertNull(parseSupportedAnimTypes(unknownToken[ViewAnimationExtras.EXTRA_BACK_ANIM_TYPE]))
        assertEquals(ViewAnimationType.VIEW_ANIM_EXPLODE_OUT, chooseFallbackBackAnimType(unknownToken))
    }

    @Test
    fun `缩略图尺寸按比例限制在最大边内，防 Binder 超限`() {
        assertEquals(0 to 0, computeThumbnailSize(0, 100, 360))
        assertEquals(0 to 0, computeThumbnailSize(100, -1, 360))
        assertEquals(240 to 320, computeThumbnailSize(240, 320, 360))
        assertEquals(270 to 360, computeThumbnailSize(600, 800, 360))
        assertEquals(360 to 180, computeThumbnailSize(1000, 500, 360))
    }

    @Test
    fun `进书缩放原点在有效边界下归一化，缺失时回退中心`() {
        assertEquals(TransformOrigin.Center, transformOriginOf(null, IntSize(1000, 2000)))
        assertEquals(TransformOrigin.Center, transformOriginOf(Rect(0f, 0f, 100f, 100f), IntSize(0, 2000)))
        assertEquals(TransformOrigin(0.25f, 0.5f), transformOriginOf(Rect(200f, 900f, 300f, 1100f), IntSize(1000, 2000)))
    }

    @Test
    fun `顶底遮挡占比按窗口高度换算并限制在合法区间`() {
        assertNull(computeCoverRatio(0, 100f, 50f))
        assertNull(computeCoverRatio(2000, 0f, 0f))
        val ratio = checkNotNull(computeCoverRatio(2000, 300f, 100f))
        assertEquals(0.15f, ratio[0])
        assertEquals(0.05f, ratio[1])
        // 极端遮挡夹紧在 0.5 以内
        val clamped = checkNotNull(computeCoverRatio(1000, 800f, 700f))
        assertEquals(0.5f, clamped[0])
        assertEquals(0.5f, clamped[1])
    }

    @Test
    fun `封面越过顶栏或底栏遮挡线时识别为被半遮`() {
        val clean = Rect(36f, 400f, 362f, 835f)
        assertEquals(false, isOccludedByOverlayBars(clean, 2400, topCoverPx = 290f, bottomCoverPx = 120f))

        val underTopBar = Rect(36f, 120f, 362f, 555f)
        assertEquals(true, isOccludedByOverlayBars(underTopBar, 2400, topCoverPx = 290f, bottomCoverPx = 120f))

        val underBottomBar = Rect(36f, 1950f, 362f, 2385f)
        assertEquals(true, isOccludedByOverlayBars(underBottomBar, 2400, topCoverPx = 290f, bottomCoverPx = 120f))

        assertEquals(false, isOccludedByOverlayBars(null, 2400, topCoverPx = 290f, bottomCoverPx = 120f))
    }

    @Test
    fun `掩膜填充色保持非零最小透明度并沿用当前页面底色 RGB`() {
        assertEquals(0x01F7F7F7, transparentMaskColor(0xFFF7F7F7.toInt()))
        assertEquals(0x01000000, transparentMaskColor(0xFF000000.toInt()))
        assertEquals(0x01123456, transparentMaskColor(0x00123456))
    }
}
