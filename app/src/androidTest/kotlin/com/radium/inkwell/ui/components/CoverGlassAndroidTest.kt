package com.radium.inkwell.ui.components

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.ui.settings.ReleaseNotesPanel
import com.radium.inkwell.ui.theme.InkwellTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CoverGlassAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private class Frame(val style: PopupStyle, val model: String? = "cover") {
        val drawn = CountDownLatch(1)
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun coverBlurSoftensOnlyTheBackgroundAndTracksLateArtwork() = withMainActivity { activity ->
        // 同一条黑白边缘，上方直接画在前景，下方通过卡片背景。抓取窗口实际合成的像素，
        // 防止只验证了取样开启，却把没有模糊的原封面也直接画在半透明卡片下面。
        fun DrawScope.splitCover() {
            drawRect(Color.Black)
            drawRect(Color.White, topLeft = Offset(size.width / 2f, 0f))
        }
        var loaded by mutableStateOf(false)
        val bounds = Rect()
        val initialDraw = CountDownLatch(1)
        val imagesDrawn = CountDownLatch(PopupStyle.entries.count { it.usesGlass })
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            Modifier.width(248.dp).onGloballyPositioned {
                                val b = it.boundsInWindow()
                                bounds.set(b.left.roundToInt(), b.top.roundToInt(), b.right.roundToInt(), b.bottom.roundToInt())
                            }.drawWithContent {
                                drawContent()
                                initialDraw.countDown()
                            },
                        ) {
                            PopupStyle.entries.forEach { style ->
                                CompositionLocalProvider(LocalPopupStyle provides style) {
                                    CoverGlassCard(
                                        coverTitle = "测试",
                                        coverModel = "cover",
                                        modifier = Modifier.fillMaxWidth().height(72.dp),
                                        coverBackdrop = {
                                            Canvas(Modifier.fillMaxSize()) {
                                                if (loaded) {
                                                    splitCover()
                                                    imagesDrawn.countDown()
                                                }
                                            }
                                        },
                                    ) {
                                        Canvas(Modifier.fillMaxWidth().height(24.dp)) { splitCover() }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        assertTrue(initialDraw.await(10, TimeUnit.SECONDS))
        instrumentation.runOnMainSync { loaded = true }
        assertTrue("异步封面未更新", imagesDrawn.await(10, TimeUnit.SECONDS))
        val committed = CountDownLatch(1)
        instrumentation.runOnMainSync {
            val view = activity.window.decorView
            view.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
            view.invalidate()
        }
        assertTrue(committed.await(10, TimeUnit.SECONDS))
        val pixels = Bitmap.createBitmap(bounds.width(), bounds.height(), Bitmap.Config.ARGB_8888)
        val copied = CountDownLatch(1)
        var result = PixelCopy.ERROR_UNKNOWN
        PixelCopy.request(activity.window, bounds, pixels, {
            result = it
            copied.countDown()
        }, Handler(Looper.getMainLooper()))
        assertTrue(copied.await(10, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, result)
        val height = pixels.height / PopupStyle.entries.size
        val center = pixels.width / 2
        fun delta(y: Int, dx: Int): Int {
            fun red(x: Int) = android.graphics.Color.red(pixels.getPixel(x, y))
            return abs(red(center + dx) - red(center - dx))
        }
        PopupStyle.entries.forEachIndexed { index, style ->
            val near = (pixels.width / 100).coerceAtLeast(1)
            val y = height * index
            assertTrue("$style 前景也模糊了", delta(y + height / 6, near) > 220)
            val close = delta(y + height * 2 / 3, near)
            val far = delta(y + height * 2 / 3, pixels.width / 4)
            if (style.usesGlass) {
                assertTrue("$style 缺少封面色差 $far", far > 20)
                assertTrue("$style 背景仍有锐边 $close / $far", close < far / 2)
            } else {
                assertTrue("实色背景仍透出封面 $far", far <= 2)
            }
        }
    }

    @Test
    fun coverSamplingFollowsStyleWithoutRecreatingForeground() = withMainActivity { activity ->
        var frame by mutableStateOf(Frame(PopupStyle.SOLID))
        val sampling = AtomicBoolean()
        val foregrounds = AtomicInteger()
        val headerDraws = AtomicInteger()
        val painter = object : Painter() {
            override val intrinsicSize = Size(100f, 150f)
            override fun DrawScope.onDraw() {
                headerDraws.incrementAndGet()
                drawRect(Color.Red)
            }
        }
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    val current = frame
                    CompositionLocalProvider(LocalPopupStyle provides current.style) {
                        Column(Modifier.drawWithContent {
                            drawContent()
                            current.drawn.countDown()
                        }) {
                            val size = Modifier.fillMaxWidth().height(96.dp)
                            CoverGlassCard(
                                coverTitle = "继续阅读",
                                coverModel = current.model,
                                modifier = size,
                                coverBackdrop = {
                                    DisposableEffect(Unit) {
                                        sampling.set(true)
                                        onDispose { sampling.set(false) }
                                    }
                                },
                            ) {
                                DisposableEffect(Unit) {
                                    foregrounds.incrementAndGet()
                                    onDispose { }
                                }
                            }
                            CoverHeaderBackground("详情", painter, size)
                            CoverMosaicGlassCard(listOf("甲" to null, "乙" to null), size) {}
                        }
                    }
                }
            }
        }
        fun awaitFrame(expected: Frame) {
            assertTrue("首帧未绘制 ${expected.style}", expected.drawn.await(10, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            assertEquals(expected.style.usesGlass && expected.model != null, sampling.get())
            assertEquals(1, foregrounds.get())
        }
        awaitFrame(frame)
        assertEquals(0, headerDraws.get())
        if (!supportsGlassEffects()) return@withMainActivity
        for (next in listOf(
            Frame(PopupStyle.GLASS),
            Frame(PopupStyle.SOFT_GLASS),
            Frame(PopupStyle.SOFT_GLASS, model = null),
            Frame(PopupStyle.SOLID),
        )) {
            val previous = frame
            val before = headerDraws.get()
            instrumentation.runOnMainSync { frame = next }
            awaitFrame(next)
            // 同一张图切换玻璃后需重新烘焙。仅书架图加载失败不应重录详情，实色也不能继续绘制。
            assertEquals(next.style.usesGlass && previous.style != next.style, headerDraws.get() > before)
        }
    }

    @Test
    fun solidReleaseNotesExposeTextAndScrollActions() = withMainActivity { activity ->
        val notes = (1..24).joinToString("\n") { "fix：修复第${it}项" }
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    CompositionLocalProvider(LocalPopupStyle provides PopupStyle.SOLID) {
                        Box(Modifier.padding(top = 64.dp)) {
                            ReleaseNotesPanel(notes, Modifier.height(180.dp))
                        }
                    }
                }
            }
        }
        val automation = instrumentation.uiAutomation
        // Compose 的正文是虚拟无障碍节点，沿树确认文字和滚动动作属于同一个面板。
        fun findNotes(
            node: AccessibilityNodeInfo?,
            action: Int,
            parent: AccessibilityNodeInfo? = null,
        ): AccessibilityNodeInfo? {
            if (node == null) return null
            val scrollable = if (node.isScrollable && node.actionList.any { it.id == action }) node else parent
            if (node.isVisibleToUser && node.text?.contains("修复第") == true) return scrollable
            for (index in 0 until node.childCount) {
                findNotes(node.getChild(index), action, scrollable)?.let { return it }
            }
            return null
        }
        fun awaitScrollable(action: Int): AccessibilityNodeInfo {
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (SystemClock.uptimeMillis() < deadline) {
                findNotes(automation.rootInActiveWindow, action)?.let { return it }
                SystemClock.sleep(80)
            }
            error("未找到更新说明文字或滚动操作 $action")
        }
        val forward = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        assertTrue(awaitScrollable(forward).performAction(forward))
        awaitScrollable(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    }
}
