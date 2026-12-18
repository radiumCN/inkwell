package com.radium.inkwell.ui.nav

import androidx.compose.animation.EnterExitState.PostExit
import androidx.compose.animation.EnterExitState.PreEnter
import androidx.compose.animation.EnterExitState.Visible
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class PageSlideTest {
    @Test
    fun `前景跟手滑出且底页同步回位，拖回时仍用当前进度`() {
        for (progress in listOf(0f, 0.5f, 0.75f, 0.25f, 0f, 1f)) {
            assertEquals(progress, predictiveOffset(Visible, PostExit, progress))
            assertEquals(-0.25f * (1f - progress), predictiveOffset(PreEnter, Visible, progress))
        }
    }

    @Test
    fun `松手取消和转场被打断时继续使用实际动画位移`() {
        assertNull(predictiveOffset(Visible, PostExit, null))
        assertNull(predictiveOffset(PreEnter, Visible, null))
        assertNull(predictiveOffset(PreEnter, PostExit, 0.2f))
        assertNull(predictiveOffset(PostExit, Visible, 0.2f))
        assertNull(predictiveOffset(Visible, Visible, 0.2f))
    }
}
