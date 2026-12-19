package com.radium.inkwell.ui.nav

import android.graphics.Color
import android.os.SystemClock
import android.view.View
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.ReaderActivity
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.LocalImportResult
import com.radium.inkwell.ui.components.withMainActivity
import com.radium.inkwell.ui.theme.InkwellTheme
import com.radium.inkwell.util.UsageLog
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

/**
 * 在支持 SharedView 的真机上走一遍真实 Activity 进出场，而不是只读取协议版本。
 *
 * 书籍通过正式 BookRepository 导入，源封面使用 Compose 的 CoverAnchor，随后统一调用
 * SharedViewReaderBridge。测试同时检查 ROM 回调写入的 sharedview.anim start/end 日志，
 * 这样 ReaderActivity 的启动成功不会被误当成一镜到底已经完成。
 */
@RunWith(AndroidJUnit4::class)
class SharedViewTransitionDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun importedBookOpensAndReturnsWithSharedViewCallbacks() = runBlocking {
        assumeTrue("当前 ROM 未启用 SharedView", SharedViewReaderBridge.isSupported())
        runCatching { UsageLog.clear() }

        val context = instrumentation.targetContext
        val repository = GlobalContext.get().get<BookRepository>()
        val sourceFile = File.createTempFile("sharedview-device-", ".txt", context.cacheDir)
        sourceFile.writeText("第一章\n\n一镜到底真机验证。")
        var bookId: String? = null
        try {
            bookId = (repository.importLocalFile(sourceFile).getOrThrow() as LocalImportResult.Added).bookId
            val id = bookId
            withMainActivity { activity ->
                val anchor = CoverAnchor()
                val anchorReady = CountDownLatch(1)
                instrumentation.runOnMainSync {
                    activity.setContent {
                        InkwellTheme {
                            SharedViewSourceFixture(anchor, anchorReady)
                        }
                    }
                }
                assertTrue("SharedView 源封面未完成布局", anchorReady.await(10, TimeUnit.SECONDS))
                instrumentation.waitForIdleSync()

                val hostView = activity.window.decorView
                val monitor = instrumentation.addMonitor(ReaderActivity::class.java.name, null, false)
                try {
                    val source = BookLaunchSource.fromAnchor(
                        anchor = anchor,
                        windowSize = IntSize(hostView.width, hostView.height),
                        title = "一镜到底真机验证",
                        cornerRadiusPx = 16f,
                    )
                    var launched = false
                    instrumentation.runOnMainSync {
                        launched = SharedViewReaderBridge.tryLaunchReader(
                            activity = activity,
                            hostView = hostView,
                            bookId = id,
                            source = source,
                            surfaceArgb = Color.WHITE,
                            animate = true,
                        )
                    }
                    assertTrue("SharedView 未启动 ReaderActivity", launched)
                    val reader = monitor.waitForActivityWithTimeout(10_000) as? ReaderActivity
                    assertTrue("ReaderActivity 未收到 SharedView 启动", reader != null)
                    instrumentation.waitForIdleSync()
                    assertTrue("SharedView 会话未进入打开状态", SharedViewReaderBridge.readerOpen.value)

                    instrumentation.runOnMainSync { reader!!.finish() }
                    val deadline = SystemClock.uptimeMillis() + 8_000L
                    while (SharedViewReaderBridge.readerOpen.value && SystemClock.uptimeMillis() < deadline) {
                        instrumentation.waitForIdleSync()
                        SystemClock.sleep(50)
                    }
                    assertFalse("SharedView 返回后会话仍被锁住", SharedViewReaderBridge.readerOpen.value)
                } finally {
                    instrumentation.removeMonitor(monitor)
                }
            }

            val log = UsageLog.snapshot()
            assertTrue("未记录 SharedView open 事件", log.contains("sharedview.open"))
            assertTrue("未记录 SharedView 动画 start 事件", log.contains("sharedview.anim") && log.contains("start"))
            assertTrue("未记录 SharedView 动画 end 事件", log.contains("sharedview.anim") && log.contains("end"))
        } finally {
            runCatching { repository.deleteBook(bookId ?: return@runBlocking) }
            sourceFile.delete()
        }
    }

    @Composable
    private fun SharedViewSourceFixture(anchor: CoverAnchor, ready: CountDownLatch) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .size(180.dp)
                    .onGloballyPositioned {
                        anchor.coordinates = it
                        ready.countDown()
                    },
            )
        }
    }
}
