package com.radium.inkwell.ui.components

import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.MainActivity

/** 在测试线程执行 [block]。UI 操作交给 runOnMainSync，等待绘制和断言留在测试线程。 */
internal fun withMainActivity(block: (MainActivity) -> Unit) {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val launcher = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName)?.component)
    val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
    val activity = try {
        // 经当前桌面别名启动，兼容换图标和 HyperOS 对后台启动 Activity 的限制。
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        val command = "am start -a ${Intent.ACTION_MAIN} -c ${Intent.CATEGORY_LAUNCHER} " +
            "-f $flags -n ${launcher.flattenToShortString()}"
        instrumentation.uiAutomation.executeShellCommand(command).use {
            checkNotNull(monitor.waitForActivityWithTimeout(10_000) as? MainActivity) {
                "未能通过 ${launcher.flattenToShortString()} 启动 MainActivity"
            }
        }
    } finally {
        instrumentation.removeMonitor(monitor)
    }
    try {
        block(activity)
    } finally {
        instrumentation.runOnMainSync { activity.finish() }
        instrumentation.waitForIdleSync()
    }
}
