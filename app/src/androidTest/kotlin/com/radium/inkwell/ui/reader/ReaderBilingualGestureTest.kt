package com.radium.inkwell.ui.reader

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.MainActivity
import com.radium.inkwell.data.repo.ReaderTranslator
import com.radium.inkwell.reader.api.FlipAnimation
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.measure.SystemFontRegistry
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.render.RenderablePage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderBilingualGestureTest {
    @Test
    fun tapAndDragDismissMenuWithoutTurningPageInBilingualScrollMode() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ready = AtomicReference(CountDownLatch(1))
        val dismissed = AtomicReference(CountDownLatch(1))
        val flips = AtomicInteger()
        var menuVisible by mutableStateOf(true)
        val context = instrumentation.targetContext
        val launcher = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)?.component)
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        val activity = try {
            // 由测试驱动发起桌面启动。HyperOS 会拦截刚启动的后台测试进程自己拉起 Activity。
            val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            val command = "am start -a ${Intent.ACTION_MAIN} -c ${Intent.CATEGORY_LAUNCHER} " +
                "-f $flags -n ${launcher.flattenToShortString()}"
            instrumentation.uiAutomation.executeShellCommand(command).use {
                checkNotNull(monitor.waitForActivityWithTimeout(10_000) as? MainActivity) {
                    "The launcher ${launcher.flattenToShortString()} did not create MainActivity within 10 seconds."
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        try {
            instrumentation.runOnMainSync {
                val page = RenderablePage(PageSpec(0, 0, emptyList(), 0, 0), emptyMap())
                val body = BilingualPart.TextBlock("Short text", false, emptyList())
                val spec = LayoutSpec(480, 720, 0f, 0f, 0f, 0f, 0f, 0f, 24f, 36f, 0f)
                activity.setContent {
                    val scope = rememberCoroutineScope()
                    val translation = remember { ReaderTranslationSession(ReaderTranslator(activity), scope) }
                    ReaderBilingualPage(
                        page, listOf(body), emptyList(), ReaderTranslationLayout.INTERLEAVED, spec,
                        ReaderSettings(flipAnimation = FlipAnimation.SCROLL), SystemFontRegistry, translation,
                        gesturesEnabled = !menuVisible, hasPrev = true, hasNext = true,
                        onFlip = { flips.incrementAndGet() }, onMenu = { menuVisible = true },
                        onDismissMenu = if (menuVisible) ({
                            menuVisible = false
                            dismissed.get().countDown()
                        }) else null,
                        onOpenTranslationSettings = {}, onImage = {},
                    )
                    SideEffect { if (menuVisible) ready.get().countDown() }
                }
            }
            assertTrue("Reader is visible", ready.get().await(15, TimeUnit.SECONDS))
            fun touch(drag: Boolean) = instrumentation.runOnMainSync {
                val window = activity.window.decorView
                val x = window.width / 2f
                val y = window.height / 2f
                val down = SystemClock.uptimeMillis()
                fun send(action: Int, screenY: Float) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, screenY, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    activity.dispatchTouchEvent(event)
                    event.recycle()
                }
                send(MotionEvent.ACTION_DOWN, y)
                if (drag) repeat(5) { send(MotionEvent.ACTION_MOVE, y - (it + 1) * 30) }
                send(MotionEvent.ACTION_UP, if (drag) y - 150 else y)
            }
            touch(drag = false)
            assertTrue("A tap dismisses the menu", dismissed.get().await(5, TimeUnit.SECONDS))
            dismissed.set(CountDownLatch(1))
            ready.set(CountDownLatch(1))
            instrumentation.runOnMainSync { menuVisible = true }
            assertTrue("Menu is open again", ready.get().await(5, TimeUnit.SECONDS))
            touch(drag = true)
            assertTrue("A drag dismisses the menu", dismissed.get().await(5, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
            assertEquals("The dismissing gesture does not turn the page", 0, flips.get())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }
}
