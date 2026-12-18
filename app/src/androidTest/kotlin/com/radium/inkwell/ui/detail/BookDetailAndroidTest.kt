package com.radium.inkwell.ui.detail

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.data.repo.CoverCandidate
import com.radium.inkwell.ui.components.LocalPageSettled
import com.radium.inkwell.ui.components.withMainActivity
import com.radium.inkwell.ui.theme.InkwellTheme
import com.radium.inkwell.ui.theme.ThemeConfig
import com.radium.inkwell.ui.theme.ThemeMode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(AndroidJUnit4::class)
class BookDetailAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun firstLoadedBookUsesWarmSeedBeforeSlideSettlesWithoutRemounting() = withMainActivity { activity ->
        val seed = Color(0xFF1FB37A)
        var phase by mutableIntStateOf(0)
        val first = Array(3) { AtomicReference<Color>() }
        val committed = Array(3) { CountDownLatch(1) }
        val mounts = AtomicInteger()
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme(ThemeConfig(mode = ThemeMode.LIGHT)) {
                    val step = phase
                    CompositionLocalProvider(LocalPageSettled provides (step == 2)) {
                        CoverTintedTheme(if (step == 0) null else "book", if (step == 0) null else seed) {
                            DisposableEffect(Unit) {
                                mounts.incrementAndGet()
                                onDispose { }
                            }
                            val primary = MiuixTheme.colorScheme.primary
                            SideEffect {
                                first[step].compareAndSet(null, primary)
                                committed[step].countDown()
                            }
                        }
                    }
                }
            }
        }
        for (step in committed.indices) {
            instrumentation.runOnMainSync { phase = step }
            assertTrue(committed[step].await(10, TimeUnit.SECONDS))
        }
        val expected = seedForTheme(seed, dark = false)
        assertTrue(first[0].get() != expected)
        assertEquals(expected, first[1].get())
        assertEquals(expected, first[2].get())
        assertEquals(1, mounts.get())
    }

    @Test
    fun shortCoverEditorWithLargeTextCanScrollToAndSelectLastCandidate() = withMainActivity { activity ->
        val candidates = List(4) { CoverCandidate("file:///missing-$it.png", "候选封面$it", null, "测试") }
        val editor = CoverEditorState("河岸", results = candidates, searched = true, sourceCount = 1)
        val selected = AtomicReference<CoverCandidate>()
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    val density = Density(LocalDensity.current.density, fontScale = 1.4f)
                    CompositionLocalProvider(LocalDensity provides density) {
                        // 模拟横屏或键盘展开后面板能分配给正文的高度。
                        Box(Modifier.padding(top = 64.dp).width(320.dp).height(144.dp)) {
                            CoverEditorContent(editor, {}, {}, {}, selected::set, {})
                        }
                    }
                }
            }
        }
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (selected.get() == null && SystemClock.uptimeMillis() < deadline) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            val title = root?.findVisible { it.text?.toString() == candidates.last().title }
            if (title != null) {
                generateSequence(title) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
                    ?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            } else {
                root?.findVisible { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            }
            SystemClock.sleep(200)
        }
        assertEquals(candidates.last(), selected.get())
    }

    private fun AccessibilityNodeInfo.findVisible(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (isVisibleToUser && match(this)) return this
        for (i in 0 until childCount) getChild(i)?.findVisible(match)?.let { return it }
        return null
    }
}
