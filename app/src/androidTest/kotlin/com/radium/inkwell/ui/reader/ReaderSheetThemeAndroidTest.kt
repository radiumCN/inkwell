package com.radium.inkwell.ui.reader

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.CoverGlassCard
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.FloatingGlassBar
import com.radium.inkwell.ui.components.LocalBarBackdrop
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.currentOverlayBackdrop
import com.radium.inkwell.ui.components.recordGlassBackdrop
import com.radium.inkwell.ui.components.withMainActivity
import com.radium.inkwell.ui.theme.AppThemes
import com.radium.inkwell.ui.theme.InkwellTheme
import com.radium.inkwell.ui.theme.ThemeConfig
import com.radium.inkwell.ui.theme.ThemeMode
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 33)
class ReaderSheetThemeAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun builtInTitleAndSlotFollowPaperAcrossLiveFallback() = withMainActivity { activity ->
        val gray = ReaderTheme.custom(0xFFA0A0A0, 0xFF000000)
        var paper by mutableStateOf(ReaderTheme.NIGHT)
        var style by mutableStateOf(PopupStyle.SOFT_GLASS)
        val mounts = AtomicInteger()
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme(ThemeConfig(mode = ThemeMode.DARK)) {
                    CompositionLocalProvider(LocalPopupStyle provides style) {
                        ReaderOverlayHost(ReaderSettings(theme = paper)) {
                            // 中灰纸上的深色摘要以纯黑插图为最差背景。
                            val page = if (paper == gray) Color.Black else MiuixTheme.colorScheme.surface
                            Box(Modifier.fillMaxSize().recordGlassBackdrop(currentOverlayBackdrop()).background(page))
                            AppBottomSheet(title = "查找正文", onDismissRequest = {}) {
                                DisposableEffect(Unit) {
                                    mounts.incrementAndGet()
                                    onDispose { }
                                }
                                val material = if (LocalPopupGlass.current == null) PopupStyle.SOLID else style
                                val surface = MiuixTheme.colorScheme.surface
                                val actualPaper = when (surface) {
                                    Color(gray.background) -> gray
                                    Color(ReaderTheme.NIGHT.background) -> ReaderTheme.NIGHT
                                    else -> ReaderTheme.IVORY
                                }
                                Text(
                                    actualPaper.label + material.label,
                                    modifier = Modifier.padding(Dimens.gapL),
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                }
            }
        }
        // 每档都在弹层保持打开时换纸，确保主题刷新不依赖材质变化。
        for (next in PopupStyle.entries) {
            for (theme in listOf(ReaderTheme.NIGHT, ReaderTheme.IVORY, gray, ReaderTheme.NIGHT)) {
                instrumentation.runOnMainSync {
                    paper = theme
                    style = next
                }
                // 读取真正的 Miuix 内置标题。只检查声明处的 MiuixTheme 会漏掉宿主重绘时的配色。
                val label = theme.label + next.label
                awaitContrast("查找正文", label, dark = theme.isDark)
            }
        }
        assertEquals("换纸或降级时面板不应销毁重建", 1, mounts.get())
    }

    @Test
    fun customDarkPaperAndWhiteCoverRemainReadableAcrossAllMaterials() = withMainActivity { activity ->
        var style by mutableStateOf(PopupStyle.SOFT_GLASS)
        val theme = ThemeConfig(mode = ThemeMode.DARK, darkPreset = AppThemes.CUSTOM, customDarkBg = 0xFF404040)
        val reader = ReaderSettings(theme = ReaderTheme.custom(0xFF404040, 0xFFFFFFFF))
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme(theme) {
                    CompositionLocalProvider(LocalPopupStyle provides style) {
                        Box(Modifier.fillMaxSize()) {
                            ReaderOverlayHost(reader) {
                                val backdrop = currentOverlayBackdrop()
                                Box(Modifier.fillMaxSize().recordGlassBackdrop(backdrop).background(Color(reader.theme.background)))
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    CompositionLocalProvider(LocalBarBackdrop provides backdrop) {
                                        FloatingGlassBar(visible = true, paper = true) { colors ->
                                            Text(
                                                "返回原处 · " + style.label,
                                                modifier = Modifier.padding(Dimens.gapL),
                                                color = colors.readable(MiuixTheme.colorScheme.onSurface),
                                            )
                                        }
                                    }
                                }
                            }
                            CoverGlassCard(
                                coverTitle = "白封面", coverModel = "white",
                                modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(top = Dimens.touchTarget),
                                coverBackdrop = { Box(Modifier.fillMaxSize().background(Color.White)) },
                            ) {
                                Text(
                                    "继续阅读 · " + style.label,
                                    modifier = Modifier.padding(Dimens.gapL),
                                    color = LocalContentColor.current,
                                )
                            }
                        }
                    }
                }
            }
        }
        for (next in PopupStyle.entries) {
            instrumentation.runOnMainSync { style = next }
            awaitContrast("继续阅读 · " + next.label, "返回原处 · " + next.label, dark = true)
        }
    }

    private fun awaitContrast(first: String, second: String, dark: Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (true) {
            check(SystemClock.uptimeMillis() < deadline) { "$first / $second 的实际文字或背景对比度不足" }
            SystemClock.sleep(100)
            val root = instrumentation.uiAutomation.rootInActiveWindow ?: continue
            val title = bounds(root, first) ?: continue
            val summary = bounds(root, second) ?: continue
            val shot = instrumentation.uiAutomation.takeScreenshot() ?: continue
            try {
                if (legible(shot, title, dark) && legible(shot, summary, dark)) return
            } finally {
                shot.recycle()
            }
        }
    }

    private fun bounds(node: AccessibilityNodeInfo, label: String): Rect? {
        if (node.isVisibleToUser && node.text?.toString() == label) return Rect().also(node::getBoundsInScreen)
        for (i in 0 until node.childCount) {
            bounds(node.getChild(i) ?: continue, label)?.let { return it }
        }
        return null
    }

    private fun legible(shot: Bitmap, box: Rect, dark: Boolean): Boolean {
        if (!box.intersect(0, 0, shot.width, shot.height)) return false
        var min = 1f
        var max = 0f
        var darkPixels = 0
        for (y in box.top until box.bottom) for (x in box.left until box.right) {
            val value = Color(shot.getPixel(x, y)).luminance()
            min = minOf(min, value)
            max = maxOf(max, value)
            if (value < 0.5f) darkPixels++
        }
        // 用占多数的背景像素判定纸色。低密度下粗体笔画占比变大，亮纸的平均亮度也可能低于 0.5。
        val darkBackground = darkPixels * 2 > box.width() * box.height()
        // 字形抗锯齿和 8 位通道取整允许少量误差。纯色的 4.5 下限由 ReaderModalThemeTest 覆盖。
        return darkBackground == dark && (max + 0.05f) / (min + 0.05f) >= 4.3f
    }
}
