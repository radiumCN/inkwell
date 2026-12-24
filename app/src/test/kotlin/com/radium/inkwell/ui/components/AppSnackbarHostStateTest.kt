package com.radium.inkwell.ui.components

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import top.yukonga.miuix.kmp.basic.SnackbarResult

@OptIn(ExperimentalCoroutinesApi::class)
class AppSnackbarHostStateTest {

    @Test
    fun `showSnackbar exposes entry and clears on dismiss`() = runTest {
        val state = AppSnackbarHostState()
        val deferred = async { state.showSnackbar("已新建标签") }
        runCurrent()

        val entry = requireNotNull(state.currentSnackbarData)
        assertEquals("已新建标签", entry.visuals.message)

        entry.dismiss()
        runCurrent()

        assertEquals(SnackbarResult.Dismissed, deferred.await())
        assertNull(state.currentSnackbarData)
    }

    @Test
    fun `performAction completes with ActionPerformed and clears entry`() = runTest {
        val state = AppSnackbarHostState()
        val deferred = async { state.showSnackbar("已删除书签", actionLabel = "撤销") }
        runCurrent()

        val entry = requireNotNull(state.currentSnackbarData)
        assertEquals("撤销", entry.visuals.actionLabel)

        entry.performAction()
        runCurrent()

        assertEquals(SnackbarResult.ActionPerformed, deferred.await())
        assertNull(state.currentSnackbarData)
    }

    @Test
    fun `new showSnackbar immediately replaces active entry and creates fresh instance`() = runTest {
        val state = AppSnackbarHostState()
        val first = async { state.showSnackbar("已是最新版本") }
        runCurrent()
        val firstEntry = requireNotNull(state.currentSnackbarData)

        val second = async { state.showSnackbar("已是最新版本") }
        runCurrent()

        assertEquals(SnackbarResult.Dismissed, first.await())
        val secondEntry = requireNotNull(state.currentSnackbarData)
        assertNotSame(firstEntry, secondEntry)
        assertEquals("已是最新版本", secondEntry.visuals.message)

        state.dismissCurrent()
        runCurrent()
        assertEquals(SnackbarResult.Dismissed, second.await())
        assertNull(state.currentSnackbarData)
    }

    @Test
    fun `cancelling showSnackbar coroutine clears currentSnackbarData`() = runTest {
        val state = AppSnackbarHostState()
        val job = launch { state.showSnackbar("临时提示") }
        runCurrent()
        assertSame("临时提示", state.currentSnackbarData?.visuals?.message)

        job.cancel()
        runCurrent()

        assertNull(state.currentSnackbarData)
    }

    @Test
    fun `verticalPlus defers reading mutable base padding values`() {
        var top = 56.dp
        var bottom = 24.dp
        val dynamicBase = object : PaddingValues {
            override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 12.dp
            override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 12.dp
            override fun calculateTopPadding(): Dp = top
            override fun calculateBottomPadding(): Dp = bottom
        }
        val wrapped = dynamicBase.verticalPlus(top = 8.dp, bottom = 16.dp)
        assertEquals(64.dp, wrapped.calculateTopPadding())
        assertEquals(40.dp, wrapped.calculateBottomPadding())
        assertEquals(0.dp, wrapped.calculateLeftPadding(LayoutDirection.Ltr))
        assertEquals(0.dp, wrapped.calculateRightPadding(LayoutDirection.Ltr))

        top = 108.dp
        bottom = 0.dp
        assertEquals(116.dp, wrapped.calculateTopPadding())
        assertEquals(16.dp, wrapped.calculateBottomPadding())
    }
}
