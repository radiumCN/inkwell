package com.radium.inkwell.ui.reader

import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.lifecycle.viewModelScope
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.SourceHttpClient
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.repo.AutoSourceSwitcher
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.BookSourceRepository
import com.radium.inkwell.data.repo.ChapterContentCache
import com.radium.inkwell.data.repo.NetBookRepository
import com.radium.inkwell.data.repo.SourceReadHealth
import com.radium.inkwell.reader.api.FlipDirection
import com.radium.inkwell.reader.measure.ComposeTextMeasureFacade
import com.radium.inkwell.reader.measure.ResolvedTextStyle
import com.radium.inkwell.reader.measure.TextMeasureFacade
import com.radium.inkwell.reader.paginate.LayoutSpec
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ReaderSourceRecoveryTest {
    @Test fun missingSourceCanBeReplacedBeforeTheFirstChapterLoads() = recoverBook()

    @Test fun seekDuringPaginationPreservesTheReadersNextTurn() = jumpWhilePaginating(Jump.SLIDER)
    @Test fun searchDuringPaginationChecksTheMatchBeforeShowingIt() = jumpWhilePaginating(Jump.SEARCH)
    @Test fun bookmarkDuringPaginationLandsOnTheVerifiedExcerpt() = jumpWhilePaginating(Jump.BOOKMARK)

    private enum class Jump { SLIDER, SEARCH, BOOKMARK }

    private fun jumpWhilePaginating(jump: Jump) {
        val bookId = UUID.randomUUID().toString()
        val started = CompletableDeferred<Unit>()
        val resumed = CompletableDeferred<Unit>()
        val allowJump = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val prefixVisits = AtomicInteger()
        val body = buildString {
            repeat(500) { append("<p>第$it 段，" + "我把信放回口袋里。".repeat(6) + "</p>") }
        }
        try {
            recoverBook(body, bookId = bookId, wrap = { facade ->
                object : TextMeasureFacade {
                    override fun measureParagraph(text: String, style: ResolvedTextStyle, widthPx: Int) =
                        facade.measureParagraph(text, style, widthPx).also {
                            if (text.startsWith("第40 段") && prefixVisits.incrementAndGet() == 1) {
                                started.complete(Unit)
                                check(allowJump.await(10, TimeUnit.SECONDS))
                            } else if (text.startsWith("第0 段") && started.isCompleted) {
                                resumed.complete(Unit)
                                check(finish.await(10, TimeUnit.SECONDS))
                            }
                        }
                }
            }) { vm ->
                started.await()
                val match = if (jump == Jump.SLIDER) null else {
                    withContext(Dispatchers.Main) { vm.findText("第450 段", wholeBook = false) }
                    vm.textSearch.first { !it.active && it.total == 1 }.matches.single()
                }
                when (jump) {
                    Jump.SLIDER -> withContext(Dispatchers.Main) { vm.seekToPercent(0.9f) }
                    Jump.SEARCH -> withContext(Dispatchers.Main) { vm.openTextMatch(checkNotNull(match)) }
                    Jump.BOOKMARK -> {
                        val offset = checkNotNull(match).position.charOffset
                        val mark = BookmarkEntity(
                            bookId = bookId, chapterIndex = 0, chapterUrl = "https://test.invalid/chapter",
                            chapterTitle = "归途", charOffset = offset, endOffset = offset + match.selection.text.length,
                            excerpt = match.selection.text,
                        )
                        vm.bookmarks.add(mark)
                        vm.bookmarks.items.first { marks -> marks.any { it.id == mark.id } }
                        withContext(Dispatchers.Main) { vm.openBookmark(mark) }
                    }
                }
                allowJump.countDown()
                resumed.await()
                val target = vm.page.first { (it.pendingChapterProgress ?: 0f) > .89f }
                assertEquals(90f, bookProgressPercent(target, 1), .25f)
                assertTrue(checkNotNull(target.page).measured.keys.min() > 400)
                if (jump == Jump.SEARCH) assertEquals(match, vm.textMatch.value)
                if (jump == Jump.BOOKMARK) {
                    finish.countDown()
                    val landing = vm.bookmarkLanding.first { it != null }
                    assertEquals(match?.selection?.text, landing?.selection?.text)
                    return@recoverBook
                }
                val next = checkNotNull(target.nextPage).spec.startCharOffset
                withContext(Dispatchers.Main) { vm.flip(FlipDirection.FORWARD) }
                vm.page.first { it.page?.spec?.startCharOffset == next }
                finish.countDown()
                val full = vm.page.first { it.pendingChapterProgress == null && it.pageCount > target.pageCount }
                val page = checkNotNull(full.page).spec
                assertTrue(next in page.startCharOffset until page.endCharOffset)
            }
        } finally {
            allowJump.countDown()
            finish.countDown()
        }
    }

    @Test fun flippingDuringPaginationKeepsTheSecondPageWhenTheRestArrives() {
        val paused = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        val body = buildString {
            repeat(160) { append("<p>第$it 段，" + "我把信放回口袋里。".repeat(6) + "</p>") }
            append("<p>完结标记</p>")
        }
        try {
            recoverBook(body, wrap = { facade ->
                object : TextMeasureFacade {
                    override fun measureParagraph(text: String, style: ResolvedTextStyle, widthPx: Int) =
                        facade.measureParagraph(text, style, widthPx).also {
                            if (text.startsWith("第80 段")) {
                                paused.complete(Unit)
                                check(resume.await(10, TimeUnit.SECONDS))
                            }
                        }
                }
            }) { vm ->
                paused.await()
                val preview = vm.page.first { it.nextPage != null }
                val second = checkNotNull(preview.nextPage).spec
                assertTrue(preview.page?.measured?.values?.none { "完结标记" in it.text } == true)
                withContext(Dispatchers.Main) { vm.flip(FlipDirection.FORWARD) }
                vm.page.first { it.pageInChapter == 1 }
                resume.countDown()
                val full = vm.page.first { it.page?.measured?.values?.any { p -> "完结标记" in p.text } == true }
                assertTrue(full.pageCount > preview.pageCount)
                assertEquals(1, full.pageInChapter)
                assertEquals(second, full.page?.spec)
            }
        } finally {
            resume.countDown()
        }
    }

    private fun recoverBook(
        body: String = "<p>我把信放回口袋里。</p>",
        bookId: String = UUID.randomUUID().toString(),
        wrap: (TextMeasureFacade) -> TextMeasureFacade = { it },
        onReady: suspend (ReaderViewModel) -> Unit = {},
    ) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val koin = GlobalContext.get()
        val prefs = koin.get<AppPrefs>()
        val book = BookEntity(
            id = bookId, type = BookType.NET, title = "来信", author = "山川",
            sourceId = "https://missing.invalid", bookUrl = "https://missing.invalid/book",
            pendingChapterTitle = "归途", addedAt = 1L, updatedAt = 1L,
        )
        val root = File(context.cacheDir, book.id)
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        val healthScope = CoroutineScope(Dispatchers.IO)
        val health = SourceReadHealth(db.sourceReadHealthDao(), healthScope)
        val cache = ChapterContentCache(root)
        val books = BookRepository(
            context, db, db.bookDao(), db.chapterDao(), db.bookSourceHitDao(), db.replaceRuleDao(), koin.get(), cache,
        )
        val sources = BookSourceRepository(db.bookSourceDao(), db.bookSourceHitDao(), db = db)
        val engine = BookSourceEngine(SourceHttpClient(client(body)))
        val net = NetBookRepository(db, db.bookDao(), db.chapterDao(), engine, cache, health)
        db.bookDao().upsert(book)
        val vm = ReaderViewModel(
            book.id, books, db.chapterDao(), db.bookSourceHitDao(), koin.get(), sources, net, engine, cache,
            prefs, koin.get(), AutoSourceSwitcher(sources, engine), koin.get(), koin.get(), health,
            koin.get(), koin.get(), koin.get(), bookmarkDao = db.bookmarkDao(),
        )
        try {
            withTimeout(15_000) {
                // 初始库无来源。沿用设备的自动换源偏好，不改用户设置。
                val failure = if (prefs.autoChangeSource.first()) "自动换源失败" else "来源不存在"
                vm.page.first { it.error?.contains(failure) == true && !it.loading }
                assertTrue(vm.session.first { it.originalBookTitle == book.title }.isNetBook)
                // page、session、overlay 各自通过 stateIn 分发，等对应流更新，避免读到上一帧。
                vm.overlay.first { !it.autoChanging }
                val rule = sources.addCreated(BookSourceRule.fromJson(sourceJson))
                withContext(Dispatchers.Main) {
                    vm.onLayoutReady(
                        wrap(ComposeTextMeasureFacade(createFontFamilyResolver(context), Density(1f))),
                        LayoutSpec(600, 900, 0f, 0f, 0f, 0f, 0f, 0f, 24f, 36f, 0f),
                    )
                    vm.searchOtherSources()
                }
                val panel = vm.overlay.first { it.sourceCandidates != null && !it.searchingSources }
                val candidate = checkNotNull(panel.sourceCandidates).single()
                assertEquals(rule.id, candidate.sourceId)
                withContext(Dispatchers.Main) { vm.applyChangeSource(candidate) }
                val page = vm.page.first { it.page != null && !it.loading }
                assertNull(page.error)
                assertEquals("归途", page.chapterTitle)
                onReady(vm)
                assertEquals(rule.id, db.bookDao().getById(book.id)?.sourceId)
                vm.session.first { it.currentSourceName == rule.name }
                vm.overlay.first { it.sourceCandidates == null }
                withContext(Dispatchers.Main) { vm.searchOtherSources() }
                // 缺失的旧来源不能在换源后变成可点的候选。
                assertTrue(vm.overlay.first { it.sourceCandidates != null }.sourceCandidates.orEmpty().isEmpty())
            }
        } finally {
            vm.viewModelScope.cancel()
            healthScope.cancel()
            db.close()
            root.deleteRecursively()
        }
    }

    private val sourceJson = """{
        "bookSourceUrl":"https://test.invalid","bookSourceName":"可用来源","searchUrl":"/search?q={{key}}",
        "ruleSearch":{"bookList":"div.result","name":"a@text","author":"span@text","bookUrl":"a@href"},
        "ruleBookInfo":{"name":"h1@text","tocUrl":"a.toc@href"},
        "ruleToc":{"chapterList":"li a","chapterName":"text","chapterUrl":"href"},
        "ruleContent":{"content":"div#content@html"}
    }"""

    private fun client(body: String) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val html = when (request.url.encodedPath) {
            "/search" -> "<div class='result'><a href='/book'>来信</a><span>山川</span></div>"
            "/book" -> "<h1>来信</h1><a class='toc' href='/toc'>目录</a>"
            "/toc" -> "<ul><li><a href='/chapter'>归途</a></li></ul>"
            "/chapter" -> "<div id='content'>$body</div>"
            else -> error("Unexpected test request")
        }
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(html.toResponseBody()).build()
    }.build()
}
