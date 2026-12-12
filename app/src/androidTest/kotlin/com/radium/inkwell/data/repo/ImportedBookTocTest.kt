package com.radium.inkwell.data.repo

import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.source.BookInfoRuleSet
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.FetchTrace
import com.radium.inkwell.core.source.RuleTrace
import com.radium.inkwell.core.source.RuleTraceCollector
import com.radium.inkwell.core.source.SourceHttpClient
import com.radium.inkwell.core.source.SourceVariables
import com.radium.inkwell.core.source.TocRuleSet
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportedBookTocTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var db: InkwellDb
    private lateinit var root: File
    private lateinit var book: BookEntity
    private lateinit var rule: BookSourceRule
    private val info = BookInfoRuleSet(init = """@put:{bid:"h1@text"}""", name = "h1@text")

    @Before fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        root = File(context.cacheDir, "import-toc-" + UUID.randomUUID()).apply { mkdirs() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.path) {
                "/book" -> MockResponse().setBody(
                    """<h1>42</h1><a id="toc" href="/new">目录</a><a id="bad" href="/broken">旧地址</a>""",
                )
                "/saved", "/new" -> MockResponse().setBody("""{"items":[{"n":"归途","u":"/chapter"}]}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        rule = BookSourceRule(
            bookSourceUrl = url("/"), ruleBookInfo = info,
            ruleToc = TocRuleSet(chapterList = "$.items", chapterName = "$.n", chapterUrl = "{{$.u}}?bid=@get:{bid}"),
        )
        book = BookEntity(
            id = "sample", type = BookType.NET, title = "样书", sourceId = rule.id,
            bookUrl = url("/book"), tocUrl = url("/saved"), coverPath = url("/cover"),
            pendingChapterTitle = "", addedAt = 1, updatedAt = 1,
        )
    }

    @After fun tearDown() {
        scope.cancel()
        server.close()
        db.close()
        root.deleteRecursively()
    }

    private fun url(path: String) = server.url(path).toString()

    private fun repository(trace: RuleTraceCollector? = null) = NetBookRepository(
        db, db.bookDao(), db.chapterDao(),
        BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true), trace = trace),
        ChapterContentCache(root), SourceReadHealth(db.sourceReadHealthDao(), scope),
    )

    private fun assertRequests(vararg paths: String) {
        assertEquals(paths.size, server.requestCount)
        for (path in paths) assertEquals(path, server.takeRequest(1, TimeUnit.SECONDS)?.path)
    }

    @Test fun restoresDetailVariablesOnceEvenWhenImportedChapterTitleIsEmpty() = runBlocking {
        val repo = repository()
        db.bookDao().upsert(book)
        assertEquals(0, repo.refreshToc(book, rule).getOrThrow())
        val refreshed = checkNotNull(db.bookDao().getById(book.id))
        assertNull(refreshed.pendingChapterTitle)
        assertEquals(book.tocUrl, refreshed.tocUrl)
        assertEquals("42", SourceVariables.decode(refreshed.variable)["bid"])
        assertEquals(url("/chapter?bid=42"), db.chapterDao().get(book.id, 0)?.url)
        assertEquals(0, repo.refreshToc(refreshed, rule).getOrThrow())
        assertEquals(url("/chapter?bid=42"), db.chapterDao().get(book.id, 0)?.url)
        assertRequests("/book", "/saved", "/saved")
    }

    @Test fun prefersTocFromDetailWhenConfigured() = runBlocking {
        db.bookDao().upsert(book)
        assertEquals(0, repository().refreshToc(book, rule.copy(ruleBookInfo = info.copy(tocUrl = "#toc@href"))).getOrThrow())
        assertEquals(url("/new"), db.bookDao().getById(book.id)?.tocUrl)
        assertRequests("/book", "/new")
    }

    @Test fun failedNewTocStillUsesDetailVariablesWithSavedToc() = runBlocking {
        db.bookDao().upsert(book)
        assertEquals(0, repository().refreshToc(book, rule.copy(ruleBookInfo = info.copy(tocUrl = "#bad@href"))).getOrThrow())
        assertEquals(book.tocUrl, db.bookDao().getById(book.id)?.tocUrl)
        assertEquals(url("/chapter?bid=42"), db.chapterDao().get(book.id, 0)?.url)
        assertRequests("/book", "/broken", "/saved")
    }

    @Test fun unavailableDetailDoesNotInvalidateSavedTocOrRetryForCover() = runBlocking {
        val imported = book.copy(pendingChapterTitle = "归途", coverPath = null, bookUrl = url("/broken"))
        db.bookDao().upsert(imported)
        assertEquals(0, repository().refreshToc(imported, rule).getOrThrow())
        assertNull(checkNotNull(db.bookDao().getById(imported.id)).pendingChapterTitle)
        assertRequests("/broken", "/saved")
    }

    @Test fun tocOnlySourceDoesNotNeedTheBookPage() = runBlocking {
        val imported = book.copy(coverPath = null)
        db.bookDao().upsert(imported)
        assertEquals(0, repository().refreshToc(imported, rule.copy(ruleBookInfo = null)).getOrThrow())
        assertRequests("/saved")
    }

    @Test fun cancelledDetailDoesNotStartFallbackOrClearPendingPosition() = runBlocking {
        val repo = repository(object : RuleTraceCollector {
            override fun onFetch(trace: FetchTrace) { throw CancellationException("取消详情请求") }
            override fun onRule(trace: RuleTrace) = Unit
        })
        db.bookDao().upsert(book)
        val failure = runCatching { repo.refreshToc(book, rule) }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals("", db.bookDao().getById(book.id)?.pendingChapterTitle)
        assertRequests("/book")
    }
}
