package com.radium.inkwell.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.TextColorSpan
import com.radium.inkwell.reader.api.FlipAnimation
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.flip.FlipController
import com.radium.inkwell.reader.flip.PageFlipContainer
import com.radium.inkwell.reader.flip.ReaderTrace
import com.radium.inkwell.reader.measure.ComposeTextMeasureFacade
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.ui.components.withMainActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderCurlColorTest {
    @Test
    fun pendingAndSoftwareCurlKeepTheBookColorPreference() = withMainActivity { activity ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val layout = LayoutSpec(480, 620, 0f, 0f, 0f, 0f, 0f, 0f, 42f, 60f, 0f, firstLineIndentEm = 0f)
        val text = "原书彩色文字".repeat(60)
        val body = ContentElement.Paragraph(text, colorSpans = listOf(TextColorSpan(0, text.length, Color.RED)))
        val result = Paginator(ComposeTextMeasureFacade(createFontFamilyResolver(activity), Density(1f)))
            .paginate(1, "", ChapterContent(listOf(body)), layout)
        fun page(index: Int) = RenderablePage(result.chapter.pages[index], result.measured)
        lateinit var view: View
        // 用软画布重放同一个正在拖动的 Compose 视图，避开仅走硬件录制的截图路径。
        fun hasRedInk(): Boolean {
            val bitmap = Bitmap.createBitmap(480, 620, Bitmap.Config.ARGB_8888)
            try {
                instrumentation.runOnMainSync { view.draw(Canvas(bitmap)) }
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                return pixels.count { Color.red(it) - Color.green(it) > 80 } > 100
            } finally {
                bitmap.recycle()
            }
        }
        for (ready in listOf(false, true)) {
            val expected = if (ready) ReaderTrace.Render.CURL_LAYERS else ReaderTrace.Render.CURL_PENDING_PAGE
            val laidOut = CountDownLatch(1)
            val following = CountDownLatch(1)
            val updated = CountDownLatch(1)
            val controller = FlipController()
            var show by mutableStateOf(false)
            instrumentation.runOnMainSync {
                activity.setContent {
                    key(ready) {
                        view = LocalView.current
                        PageFlipContainer(
                            current = page(0), prev = null, next = if (ready) page(1) else null,
                            layout = layout, theme = ReaderTheme.WHITE, animation = FlipAnimation.CURL,
                            animationsEnabled = true, gesturesEnabled = true, canFlip = { true },
                            onCommit = {}, onCenterTap = {}, controller = controller, showBookTextColor = show,
                            onTrace = { if (it.render == expected) following.countDown() },
                            modifier = Modifier.drawWithContent { drawContent(); laidOut.countDown() },
                        )
                        if (show) SideEffect { updated.countDown() }
                    }
                }
            }
            assertTrue(laidOut.await(10, TimeUnit.SECONDS))
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, x: Float) = instrumentation.runOnMainSync {
                val window = activity.window.decorView
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x * window.width, window.height / 2f, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                activity.dispatchTouchEvent(event)
                event.recycle()
            }
            send(MotionEvent.ACTION_DOWN, 0.85f)
            try {
                send(MotionEvent.ACTION_MOVE, 0.35f)
                assertTrue("未进入 $expected", following.await(10, TimeUnit.SECONDS))
                assertFalse("$expected 关闭彩字后仍有红色", hasRedInk())
                instrumentation.runOnMainSync { show = true }
                assertTrue(updated.await(10, TimeUnit.SECONDS))
                assertTrue("$expected 开启彩字后没有红色", hasRedInk())
            } finally {
                send(MotionEvent.ACTION_CANCEL, 0.35f)
            }
        }
    }
}
