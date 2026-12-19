package com.radium.inkwell.ui.sourcemanage

import android.app.ActivityManager
import android.content.Intent
import androidx.room3.useWriterConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.MainActivity
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.entity.BookSourceEntity
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class SourceCheckServiceTest {
    @Test
    fun restartThenBackgroundFinishesAndReleasesService() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val db = GlobalContext.get().get<InkwellDb>()
        val checker = GlobalContext.get().get<SourceChecker>()
        val manager = context.getSystemService(ActivityManager::class.java)
        // Android 8 起仍可通过此接口检查自己进程中的服务。
        @Suppress("DEPRECATION")
        fun foreground() = manager.getRunningServices(Int.MAX_VALUE).any {
            it.service.className == SourceCheckService::class.java.name && it.foreground
        }

        val launcher = checkNotNull(
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.component,
        )
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        val activity = try {
            // MainActivity 首帧会等待主题与弹层偏好，startActivitySync 还会额外等待主线程完全 idle，
            // 在带持续重组的 Compose 首页上可能误报 45 秒启动超时。shell 启动只等待 Activity 实例出现。
            val flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            val command = "am start -a ${Intent.ACTION_MAIN} -c ${Intent.CATEGORY_LAUNCHER} " +
                "-f $flags -n ${launcher.flattenToShortString()}"
            instrumentation.uiAutomation.executeShellCommand(command).use {
                checkNotNull(monitor.waitForActivityWithTimeout(10_000) as? MainActivity) {
                    "未能启动 MainActivity"
                }
            }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        // 两批本地空结果，避免依赖外网、真实站点和通知授权状态。
        val prefix = UUID.randomUUID()
        val sources = List(12) { index ->
            val id = "https://$prefix-$index.invalid"
            BookSourceEntity(
                id = id, name = "Test $index", enabled = false, updatedAt = 1,
                json = """{"bookSourceUrl":"$id","bookSourceName":"Test $index",
                    "searchUrl":"<js>Packages.java.lang.Thread.sleep(1500); 'data:;base64,MA=='</js>",
                    "ruleSearch":{"bookList":"a","name":"text","bookUrl":"href"}}""",
            )
        }
        val targets = sources.map { it.id }
        try {
            db.bookSourceDao().upsertAll(sources)
            // 低内存设备把校验并发降为 1，这批 12 条规则每条会故意等待 1.5 秒。
            // 留出队列串行执行以及前台服务切后台的启动时间，避免把并发降级误判成超时。
            withTimeout(45_000) {
                withContext(Dispatchers.Main) {
                    assertTrue(checker.start(targets))
                    assertFalse(checker.start(targets))
                    checker.cancel()
                    assertTrue(checker.start(targets))
                }
                while (!foreground()) delay(50)
                withContext(Dispatchers.Main) { assertTrue(activity.moveTaskToBack(true)) }
                checker.progress.first { it != null && it.done in 1 until targets.size }
                assertTrue(foreground())
                checker.progress.first { it == null }
                while (foreground()) delay(50)
                for (id in targets) {
                    assertEquals("搜索无结果", db.bookSourceDao().getById(id)?.checkMessage)
                }
            }
        } finally {
            withContext(Dispatchers.Main) {
                checker.cancel()
                activity.finish()
            }
            db.useWriterConnection { connection ->
                for (id in targets) {
                    connection.usePrepared("DELETE FROM book_source WHERE id = ?") {
                        it.bindText(1, id)
                        it.step()
                    }
                }
            }
        }
    }
}
