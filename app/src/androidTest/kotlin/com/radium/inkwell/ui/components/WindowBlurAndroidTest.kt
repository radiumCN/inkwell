package com.radium.inkwell.ui.components

import android.graphics.Bitmap
import android.os.SystemClock
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.ui.theme.InkwellTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class WindowBlurAndroidTest {
    @Test
    fun restoringBlurInAnOpenWindowKeepsPanelOpaque() = withMainActivity { activity ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var style by mutableStateOf(PopupStyle.SOLID)
        var window: Window? = null
        var probe: LayoutCoordinates? = null
        var initialRadius = 0
        var density = 0f
        var mounts = 0
        val crossWindowBlurEnabled = activity.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled
        fun marker(value: PopupStyle) = when (value) {
            PopupStyle.SOLID -> Color.Blue
            PopupStyle.SOFT_GLASS -> Color.Red
            PopupStyle.GLASS -> Color.Green
        }
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    CompositionLocalProvider(
                        LocalPopupStyle provides style,
                        LocalCrossWindowBlurEnabled provides crossWindowBlurEnabled,
                    ) {
                        Box(Modifier.fillMaxSize().background(Color.Black)) {
                            AppBottomSheet(onDismissRequest = {}, backgroundColor = Color.White) {
                                val view = LocalView.current
                                val localDensity = LocalDensity.current
                                DisposableEffect(view) {
                                    mounts++
                                    val dialog = (view.parent as DialogWindowProvider).window
                                    window = dialog
                                    initialRadius = dialog.attributes.blurBehindRadius
                                    density = localDensity.density
                                    onDispose { window = null }
                                }
                                // 左半标记已画出新材质，右半留白检查面板本身，避免读到切换前一帧。
                                val color = marker(LocalPopupStyle.current)
                                Spacer(
                                    Modifier.fillMaxWidth().height(96.dp)
                                        .onGloballyPositioned { probe = it }
                                        .drawBehind { drawRect(color, size = size.copy(width = size.width / 2)) },
                                )
                            }
                        }
                    }
                }
            }
        }
        for (next in listOf(PopupStyle.SOLID, PopupStyle.SOFT_GLASS, PopupStyle.GLASS, PopupStyle.SOLID)) {
            instrumentation.runOnMainSync { style = next }
            val deadline = SystemClock.uptimeMillis() + 10_000
            var lastWindowState = "window=null"
            var lastPixels = "pixels=unread"
            while (true) {
                check(SystemClock.uptimeMillis() < deadline) {
                    "等待独立窗口材质超时 $next, $lastWindowState, $lastPixels, crossWindowBlurEnabled=$crossWindowBlurEnabled"
                }
                SystemClock.sleep(60)
                var left = Offset.Unspecified
                var right = Offset.Unspecified
                instrumentation.runOnMainSync {
                    val attributes = window?.attributes ?: return@runOnMainSync
                    val enabled = attributes.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND != 0
                    val shouldBlur = next.usesGlass && crossWindowBlurEnabled
                    val radius = if (shouldBlur) {
                        next.glassMaterialOrNull()?.let { (it.windowBlur.value * density).roundToInt() } ?: initialRadius
                    } else initialRadius
                    lastWindowState = "enabled=$enabled radius=${attributes.blurBehindRadius} expectedEnabled=$shouldBlur expectedRadius=$radius initial=$initialRadius"
                    if (enabled != shouldBlur || attributes.blurBehindRadius != radius) return@runOnMainSync
                    val area = probe?.takeIf { it.isAttached } ?: return@runOnMainSync
                    left = area.localToScreen(Offset(area.size.width * 0.25f, area.size.height / 2f))
                    right = area.localToScreen(Offset(area.size.width * 0.75f, area.size.height / 2f))
                }
                if (left == Offset.Unspecified || right == Offset.Unspecified) continue
                val shot = instrumentation.uiAutomation.takeScreenshot() ?: continue
                val image = if (shot.config == Bitmap.Config.HARDWARE) {
                    checkNotNull(shot.copy(Bitmap.Config.ARGB_8888, false)).also { shot.recycle() }
                } else shot
                try {
                    fun pixel(point: Offset): Int? {
                        val x = point.x.roundToInt()
                        val y = point.y.roundToInt()
                        return if (x in 0 until image.width && y in 0 until image.height) image.getPixel(x, y) else null
                    }
                    val leftPixel = pixel(left)
                    val rightPixel = pixel(right)
                    lastPixels = "left=$leftPixel expectedLeft=${marker(next).toArgb()} right=$rightPixel expectedRight=${Color.White.toArgb()}"
                    if (!leftPixel.matchesColor(marker(next).toArgb())) continue
                    assertEquals("独立窗口透出黑底 $next", Color.White.toArgb(), rightPixel)
                    break
                } finally {
                    image.recycle()
                }
            }
        }
        instrumentation.runOnMainSync { assertEquals(1, mounts) }
    }
}

private fun Int?.matchesColor(expected: Int, tolerance: Int = 8): Boolean {
    if (this == null) return false
    return abs((this shr 16 and 0xff) - (expected shr 16 and 0xff)) <= tolerance &&
        abs((this shr 8 and 0xff) - (expected shr 8 and 0xff)) <= tolerance &&
        abs((this and 0xff) - (expected and 0xff)) <= tolerance
}
