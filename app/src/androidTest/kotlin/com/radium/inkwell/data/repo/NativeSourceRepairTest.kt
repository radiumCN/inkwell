package com.radium.inkwell.data.repo

import androidx.lifecycle.viewModelScope
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.core.source.SourceHttpClient
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.source.SourceLoginSessions
import com.radium.inkwell.ui.sourcedetail.SourceDetailViewModel
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeSourceRepairTest {
    @Test
    fun verifiedDraftReplacesRulesAndRefreshesBoundBookInPlace() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        val cacheDir = File(context.cacheDir, "repair-${UUID.randomUUID()}")
        val cache = ChapterContentCache(cacheDir)
        val readHealthScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val health = SourceReadHealth(db.sourceReadHealthDao(), readHealthScope)
        val sources = BookSourceRepository(db.bookSourceDao(), db.bookSourceHitDao(), health, db)
        val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
        val books = NetBookRepository(db, db.bookDao(), db.chapterDao(), engine, cache, health)
        val server = MockWebServer().apply { start() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = when (request.requestUrl?.encodedPath) {
                    "/book" -> "<a id='old' href='/old'>旧目录</a><a id='new' href='/new'>新目录</a>"
                    "/old" -> "<ul><li><a href='/chapter'>旧标题</a></li></ul>"
                    "/new" -> "<ul><li><a href='/notice'>公告</a></li><li><a href='/chapter'>改版标题</a></li></ul>"
                    "/notice" -> "<main></main>"
                    "/chapter" -> "<main><p>修复后的正文</p></main>"
                    else -> return MockResponse().setResponseCode(404)
                }
                return MockResponse().setHeader("Content-Type", "text/html; charset=utf-8").setBody(body)
            }
        }
        val sourceId = "inkwell-v1:tests.repair"
        val bookUrl = server.url("/book").toString()
        val chapterUrl = server.url("/chapter").toString()
        fun rule(toc: String, body: String, revision: Int = 1, name: String = "修复验收") = """
            {"format":"inkwell.book-source","schemaVersion":1,"id":"tests.repair","revision":$revision,
            "name":"$name","baseUrl":"${server.url("/")}",
            "detail":{"fields":{"tocUrl":{"css":"$toc","attr":"href"}}},
            "toc":{"list":{"css":"li"},"fields":{"title":{"css":"a"},"url":{"css":"a","attr":"href"}}},
            "content":{"body":{"css":"$body","read":"html"}}}
        """.trimIndent()
        val originalJson = rule("#old", "main")
        sources.confirmImport(sources.previewImport(originalJson), null)
        val original = checkNotNull(sources.getRule(sourceId))
        val bookId = books.addToShelf(SearchResult("样书", bookUrl, sourceId = sourceId), original).getOrThrow()
        db.bookDao().updateProgress(bookId, 0, 4, 123L)
        val oldCache = ChapterContent(listOf(ContentElement.Paragraph("旧版缓存正文")))
        cache.write(bookId, chapterUrl, oldCache)
        val model = withContext(Dispatchers.Main) {
            SourceDetailViewModel(sourceId, sources, books, engine, SourceLoginSessions(context))
        }
        try {
            withTimeout(10_000) { model.state.first { it.loaded } }
            withContext(Dispatchers.Main) {
                model.openRepair()
                model.setRepairSample(bookUrl)
                model.setRepairJson(rule("#new", "article"))
                model.testRepair()
            }
            val failed = withTimeout(10_000) {
                checkNotNull(model.state.first { it.repair?.let { draft -> !draft.testing && draft.report.isNotBlank() } == true }.repair)
            }
            assertFalse(failed.passed)
            assertEquals(1L, sources.getRule(sourceId)?.nativeRevision)
            assertEquals(oldCache, cache.read(bookId, chapterUrl))

            withContext(Dispatchers.Main) {
                model.setRepairJson(rule("#new", "main"))
                model.testRepair()
            }
            withTimeout(10_000) { model.state.first { it.repair?.passed == true } }
            withContext(Dispatchers.Main) {
                model.setRepairSample("$bookUrl?test=1")
                model.saveRepair()
                assertFalse(checkNotNull(model.state.value.repair).passed)
                model.testRepair()
            }
            withTimeout(10_000) { model.state.first { it.repair?.passed == true } }
            assertEquals(1L, sources.getRule(sourceId)?.nativeRevision)
            withContext(Dispatchers.Main) { model.saveRepair() }
            withTimeout(10_000) { model.state.first { it.repair == null && it.revision == 2L } }

            val stale = checkNotNull(db.bookDao().getById(bookId))
            assertEquals(sourceId, stale.sourceId)
            assertNull(stale.tocUrl)
            assertEquals(4, stale.readCharOffset)
            assertEquals(oldCache, cache.read(bookId, chapterUrl))
            val updated = checkNotNull(sources.getRule(sourceId))
            assertEquals(1, books.refreshToc(stale, updated).getOrThrow())
            val refreshed = checkNotNull(db.bookDao().getById(bookId))
            assertEquals(server.url("/new").toString(), refreshed.tocUrl)
            assertEquals(1, refreshed.readChapterIndex)
            assertEquals(4, refreshed.readCharOffset)
            assertEquals(123L, refreshed.readAt)
            assertTrue(refreshed.inShelf)
            assertEquals(chapterUrl, db.chapterDao().get(bookId, 1)?.url)
            assertNull(cache.read(bookId, chapterUrl))

            val newCache = ChapterContent(listOf(ContentElement.Paragraph("新目录的缓存正文")))
            cache.write(bookId, chapterUrl, newCache)
            // 模拟另一个从同一旧书行开始的请求在新目录和缓存落地后才返回。
            assertEquals(0, books.refreshToc(stale, updated).getOrThrow())
            assertEquals(newCache, cache.read(bookId, chapterUrl))

            val renamed = rule("#new", "main", revision = 3, name = "新名称")
            assertEquals(1, sources.confirmImport(sources.previewImport(renamed), null).updated)
            assertEquals(refreshed.tocUrl, db.bookDao().getById(bookId)?.tocUrl)

            val imported = rule("#old", "main", revision = 4, name = "新名称")
            assertEquals(1, sources.confirmImport(sources.previewImport(imported), null).updated)
            val pending = checkNotNull(db.bookDao().getById(bookId))
            assertNull(pending.tocUrl)
            assertEquals(newCache, cache.read(bookId, chapterUrl))
            val importedRule = checkNotNull(sources.getRule(sourceId))
            books.refreshToc(pending, importedRule).getOrThrow()
            assertEquals(server.url("/old").toString(), db.bookDao().getById(bookId)?.tocUrl)
            assertNull(cache.read(bookId, chapterUrl))
        } finally {
            model.viewModelScope.cancel()
            readHealthScope.cancel()
            db.close()
            server.shutdown()
            cacheDir.deleteRecursively()
        }
        Unit
    }
}
