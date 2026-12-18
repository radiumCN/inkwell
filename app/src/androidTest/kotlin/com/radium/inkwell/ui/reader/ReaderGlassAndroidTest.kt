package com.radium.inkwell.ui.reader

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalOverlayBackdropRegistry
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.OverlayBackdropRegistry
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.currentOverlayBackdrop
import com.radium.inkwell.ui.components.currentOverlayPageColor
import com.radium.inkwell.ui.components.recordGlassBackdrop
import com.radium.inkwell.ui.components.supportsGlassEffects
import com.radium.inkwell.ui.components.withMainActivity
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.InkwellTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.yukonga.miuix.kmp.basic.Text

@RunWith(AndroidJUnit4::class)
class ReaderGlassAndroidTest {
    private class Frame(val style: PopupStyle, val paper: ReaderTheme, val lightweight: Boolean = false) {
        val drawn = CountDownLatch(1)
        var glass = false
        var page = Color.Unspecified
        var isolated = false
        var sampling = false
        var effective = PopupStyle.SOLID
    }

    @Test
    fun readerHostSwitchesMaterialsAndBlocksTouchesOnFloatingCard() = withMainActivity { activity ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val taps = AtomicInteger()
        var frame by mutableStateOf(Frame(PopupStyle.SOLID, ReaderTheme.PAPER))
        val outer = OverlayBackdropRegistry()
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    val current = frame
                    CompositionLocalProvider(
                        LocalPopupStyle provides current.style,
                        LocalOverlayBackdropRegistry provides outer,
                    ) {
                        ReaderOverlayHost(ReaderSettings(theme = current.paper, lightweightEffects = current.lightweight)) {
                            val backdrop = currentOverlayBackdrop()
                            val paper = currentOverlayPageColor()
                            val style = LocalPopupStyle.current
                            val isolated = LocalOverlayBackdropRegistry.current == null
                            Box(Modifier.fillMaxSize().drawWithContent {
                                drawContent()
                                current.page = paper
                                current.sampling = backdrop != null
                                current.effective = style
                                current.isolated = isolated
                                current.drawn.countDown()
                            }) {
                                Box(Modifier.fillMaxSize().recordGlassBackdrop(backdrop).background(paper).clickable {
                                    taps.incrementAndGet()
                                })
                                QuickAdjustOverlay(
                                    if (current.paper.isDark) QuickAdjust.Brightness(0.6f) else QuickAdjust.FontSize(22),
                                    backdrop,
                                )
                                ReaderFloatingSurface(backdrop, AppShapes.radiusExtraLarge, Modifier.align(Alignment.Center)) {
                                    current.glass = it.glass
                                    Text("已经是最后一页了", Modifier.padding(Dimens.gapL))
                                }
                            }
                        }
                    }
                }
            }
        }
        fun tap(fraction: Float) {
            instrumentation.runOnMainSync {
                val window = activity.window.decorView
                val down = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, window.width / 2f, window.height * fraction, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    activity.dispatchTouchEvent(event)
                    event.recycle()
                }
            }
            instrumentation.waitForIdleSync()
        }
        for (next in listOf(
            frame,
            Frame(PopupStyle.SOFT_GLASS, ReaderTheme.NIGHT),
            Frame(PopupStyle.GLASS, ReaderTheme.PAPER),
            Frame(PopupStyle.GLASS, ReaderTheme.NIGHT, lightweight = true),
            Frame(PopupStyle.SOFT_GLASS, ReaderTheme.PAPER),
        )) {
            instrumentation.runOnMainSync { frame = next }
            assertTrue("未绘制 ${next.style}", next.drawn.await(10, TimeUnit.SECONDS))
            val expected = if (next.lightweight) PopupStyle.SOLID else next.style
            assertEquals(expected, next.effective)
            assertTrue(next.isolated)
            assertEquals(Color(next.paper.background), next.page)
            assertEquals(expected.usesGlass && supportsGlassEffects(), next.sampling)
            assertEquals(next.sampling, next.glass)
            val before = taps.get()
            tap(0.5f)
            assertEquals("提示点击穿透正文", before, taps.get())
            tap(0.78f)
            assertEquals("浮卡外应允许翻页", before + 1, taps.get())
        }
    }
}
