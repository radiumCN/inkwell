package com.radium.inkwell.ui.sourcemanage

import android.content.Intent
import android.util.Log
import androidx.room3.useWriterConnection
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.MainActivity
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.entity.BookSourceEntity
import com.radium.inkwell.data.db.entity.CheckStatus
import java.util.UUID
import kotlinx.coroutines.Dispatchers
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

/**
 * 批量来源校验压力回归。
 *
 * 使用 data: 规则，不访问外网。360 条来源会完整走 SourceChecker 的队列、进度快照、
 * 单源异常隔离和逐条落库，真机若因内存或未处理异常退出，测试会在进度收尾前失败。
 */
@RunWith(AndroidJUnit4::class)
class SourceCheckStressDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun threeHundredSixtyLocalSourcesFinishWithoutProcessExit() = runBlocking {
        val db = GlobalContext.get().get<InkwellDb>()
        val checker = GlobalContext.get().get<SourceChecker>()
        val activity = launchMainActivity()
        val prefix = UUID.randomUUID().toString()
        val sources = List(STRESS_SOURCE_COUNT) { index ->
            val id = "https://$prefix-$index.invalid"
            BookSourceEntity(
                id = id,
                name = "压力来源 $index",
                enabled = false,
                updatedAt = 1,
                // data: 地址在进程内解码，不依赖 DNS、外网或测试服务器。
                json = """{"bookSourceUrl":"$id","bookSourceName":"压力来源 $index",
                    "searchUrl":"<js>'data:;base64,MA=='</js>",
                    "ruleSearch":{"bookList":"a","name":"text","bookUrl":"href"}}""",
            )
        }
        val ids = sources.map { it.id }
        try {
            db.bookSourceDao().upsertAll(sources)
            val speed = InstrumentationRegistry.getArguments().getString("checkSpeed")
                ?.let { CheckSpeed.valueOf(it) } ?: CheckOptions().speed
            checker.setOptions(CheckOptions(checkDetail = false, checkToc = false, checkContent = false, speed = speed))
            val workers = withContext(Dispatchers.Main) {
                assertTrue(checker.start(ids))
                checkNotNull(checker.progress.value).workerCount
            }

            // 每个空搜索结果都会重试。按本轮实际并发度向上取整，每条另留解析和落库时间。
            val batches = (ids.size + workers - 1) / workers
            val retryMs = SOURCE_CHECK_MAX_TRANSIENT_RETRIES * SOURCE_CHECK_RETRY_DELAY_MS
            val timeoutMs = maxOf(MIN_STRESS_TIMEOUT_MS, batches * (retryMs + PROCESSING_MS_PER_SOURCE))
            Log.i("SourceCheckStress", "sources=${ids.size} workers=$workers timeoutMs=$timeoutMs")
            withTimeout(timeoutMs) {
                checker.progress.first { it != null && it.done > 0 }
                checker.progress.first { it == null }
            }

            val checked = ids.count { id ->
                val status = db.bookSourceDao().getById(id)?.checkStatus ?: CheckStatus.UNCHECKED
                status != CheckStatus.UNCHECKED
            }
            assertEquals(STRESS_SOURCE_COUNT, checked)
            assertFalse("校验结束后不应残留运行状态", checker.progress.value != null)
        } finally {
            withContext(Dispatchers.Main) { checker.cancel() }
            db.useWriterConnection { connection ->
                for (id in ids) {
                    connection.usePrepared("DELETE FROM book_source WHERE id = ?") {
                        it.bindText(1, id)
                        it.step()
                    }
                }
            }
            withContext(Dispatchers.Main) { activity.finish() }
        }
    }

    private fun launchMainActivity(): MainActivity {
        val launcher = checkNotNull(
            instrumentation.targetContext.packageManager.getLaunchIntentForPackage(
                instrumentation.targetContext.packageName,
            )?.component,
        )
        val monitor = instrumentation.addMonitor(MainActivity::class.java.name, null, false)
        return try {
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
    }

    private companion object {
        const val STRESS_SOURCE_COUNT = 360
        const val MIN_STRESS_TIMEOUT_MS = 120_000L
        const val PROCESSING_MS_PER_SOURCE = 150L
    }
}
