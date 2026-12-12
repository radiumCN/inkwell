package com.radium.inkwell.baselineprofile

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 只采集设置侧滑回书架的帧。按返回键不会经过系统手势进度和预览路径。 */
@RunWith(AndroidJUnit4::class)
class NavigationBenchmark {
    @get:Rule val rule = MacrobenchmarkRule()

    @Test
    fun predictiveBackToShelf() {
        val ui = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        assumeTrue("需要手势导航", ui.executeShellCommand("settings get secure navigation_mode").trim() == "2")
        rule.measureRepeated(
            packageName = "com.radium.inkwell",
            metrics = listOf(FrameTimingMetric()),
            compilationMode = CompilationMode.Partial(),
            iterations = 10,
            setupBlock = {
                if (device.currentPackageName != "com.radium.inkwell") {
                    startActivityAndWait { it.putExtra("com.radium.inkwell.seed_profile_book", true) }
                }
                check(device.wait(Until.hasObject(By.textContains("Benchmark")), 20_000L)) { "未看到夹具书" }
                checkNotNull(device.wait(Until.findObject(By.desc("设置")), 5_000L)).click()
                check(device.wait(Until.hasObject(By.text("来源与净化")), 5_000L)) { "未进入设置" }
                device.waitForIdle()
            },
        ) {
            val y = device.displayHeight / 2
            // UiDevice.swipe 按步注入，耗时随设备负载变化。固定时长，覆盖起手、持续拖动和松手。
            device.executeShellCommand("input swipe 1 $y ${device.displayWidth / 2} $y 640")
            check(device.wait(Until.gone(By.text("来源与净化")), 5_000L)) { "设置页未退出" }
            device.waitForIdle()
            check(device.hasObject(By.desc("设置"))) { "未回到书架" }
        }
    }
}
