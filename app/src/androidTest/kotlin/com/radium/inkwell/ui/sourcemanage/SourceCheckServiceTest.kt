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

        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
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
            withTimeout(20_000) {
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
