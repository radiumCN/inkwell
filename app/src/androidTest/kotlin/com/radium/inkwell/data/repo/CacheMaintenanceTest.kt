package com.radium.inkwell.data.repo

import android.os.SystemClock
import android.util.Log
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.BookParserRegistry
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.ContentRuleSet
import com.radium.inkwell.core.source.SearchRuleSet
import com.radium.inkwell.core.source.TocRuleSet
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.dao.WarmupSource
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookSourceEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ChapterEntity
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CacheMaintenanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun withDatabase(test: suspend (InkwellDb) -> Unit) = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            test(db)
        } finally {
            db.close()
        }
    }

    private fun book(id: String, source: String = id) =
        BookEntity(id, BookType.NET, id, sourceId = source, addedAt = 1L, updatedAt = 1L)

    @Test
    fun warmupPrioritizesRecentShelfReadingThenSearchAndLimitsEnabledSources() = withDatabase { db ->
        val sources = db.bookSourceDao()
        fun source(id: String, updatedAt: Long, searchAt: Long = 0L) =
            BookSourceEntity(id, name = id, json = "{}", updatedAt = updatedAt, searchAt = searchAt)

        sources.upsertAll(
            listOf(
                source("disabled", 1, 900).copy(enabled = false),
                source("deleted", 2, 900).copy(deleted = true),
                source("earlier-search", 3, 200),
                source("latest-search", 4, 300),
                source("progress", 5),
                source("opened", 6),
                source("preview", 7).copy(sortOrder = 1),
                source("removed", 8),
            ),
        )
        val books = db.bookDao()
        books.upsert(book("disabled").copy(readAt = 800))
        books.upsert(book("deleted").copy(readAt = 800))
        books.upsert(book("preview").copy(openedAt = 800, inShelf = false))
        books.upsert(book("removed").copy(readAt = 800, deleted = true))
        books.upsert(book("progress").copy(readAt = 80, openedAt = 20))
        books.upsert(book("first", "opened").copy(openedAt = 100))
        books.upsert(book("second", "opened").copy(readAt = 10))

        val expected = listOf(
            WarmupSource("opened", 6), WarmupSource("progress", 5),
            WarmupSource("latest-search", 4), WarmupSource("earlier-search", 3),
            WarmupSource("removed", 8), WarmupSource("preview", 7),
        )
        assertEquals(expected, sources.getWarmupSources(20))
        assertEquals(expected.take(3), sources.getWarmupSources(3))
        assertTrue(sources.getWarmupSources(0).isEmpty())
    }

    /** 用真实 Room 取规则，验证预热上限不截断首次搜索。时间只供对照，不设机器相关的断言。 */
    @Test
    fun coldSearchStillSeesAllEnabledSources() = withDatabase { db ->
        val sources = db.bookSourceDao()
        var inserted = 0
        for (count in listOf(0, 200, 2000)) {
            for (batch in (inserted until count).chunked(100)) {
                sources.upsertAll(batch.map { i ->
                    val rule = BookSourceRule(
                        "https://example.invalid/$i", "来源 $i",
                        searchUrl = "/search?q={{key}}",
                        ruleSearch = SearchRuleSet(bookList = ".book", name = "a@text", bookUrl = "a@href"),
                        ruleToc = TocRuleSet("a.chapter", "text", "href"),
                        ruleContent = ContentRuleSet("main@html"),
                    )
                    BookSourceEntity(rule.id, name = rule.bookSourceName, json = rule.toJson(), updatedAt = 1L)
                })
            }
            inserted = count
            val repo = BookSourceRepository(sources, db.bookSourceHitDao())
            val start = SystemClock.elapsedRealtime()
            repo.prepareExistingNativeRules()
            val warm = SystemClock.elapsedRealtime()
            val first = repo.getEnabledForSwitch()
            val loaded = SystemClock.elapsedRealtime()
            val second = repo.getEnabledForSwitch()
            val end = SystemClock.elapsedRealtime()
            assertEquals(count, first.size)
            assertEquals(first.map { it.rule.id }, second.map { it.rule.id })
            Log.i("InkwellSourceTest", "count=$count warmMs=${warm-start} firstMs=${loaded-warm} secondMs=${end-loaded}")
        }
    }

    @Test
    fun clearProtectsManualDownloadsAndRestartRepairsFlagsEvenWhenExpiryIsDisabled() = withDatabase { db ->
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "cache-maintenance-").toFile()
        try {
            val cache = ChapterContentCache(root)
            val chapters = db.chapterDao()
            fun repository(storage: ChapterContentCache) = BookRepository(
                context, db, db.bookDao(), chapters, db.bookSourceHitDao(), db.replaceRuleDao(),
                BookParserRegistry(emptyList()), storage,
            )
            val content = ChapterContent(listOf(ContentElement.Paragraph("已缓存的正文")))
            val urls = listOf("https://example.invalid/one", "https://example.invalid/two")
            suspend fun flags(id: String) = chapters.getByBook(id).map { it.isCached }
            for (id in listOf("temporary", "manual", "downloading")) {
                db.bookDao().upsert(book(id))
                chapters.upsertAll(urls.mapIndexed { index, url ->
                    cache.write(id, url, content)
                    ChapterEntity(id, index, "第${index + 1}章", url, isCached = true)
                })
            }
            val epoch = cache.epoch("manual")
            assertTrue(cache.writeOfflinePlan("manual", "{}", epoch))
            cache.clearOfflinePlan("manual", epoch)
            assertTrue(cache.writeOfflinePlan("downloading", "{}", cache.epoch("downloading")))

            val repo = repository(cache)
            repo.clearContentCache(includeProtected = false, snapshot = repo.contentStorage())
            assertFalse(cache.hasAny("temporary"))
            assertEquals(listOf(false, false), flags("temporary"))
            assertFalse(cache.needsRepair("temporary"))
            assertEquals(content, cache.read("manual", urls.first()))
            assertEquals(listOf(true, true), flags("manual"))
            assertEquals(listOf(true, true), flags("downloading"))

            // 模拟进程在删除文件后、更新 Room 前被终止。重启后第二章被重新预取。
            val target = cache.storage(listOf("manual")).targets.single()
            assertTrue(cache.clearStorage(target, includeProtected = true))
            assertFalse(cache.hasAny("manual"))
            assertEquals(listOf(true, true), flags("manual"))
            val restarted = ChapterContentCache(root)
            assertTrue(restarted.needsRepair("manual"))
            restarted.write("manual", urls.last(), content)
            chapters.markCachedByUrl("manual", urls.last(), false)
            val books = repository(restarted)
            books.sweepContentCache(0)
            assertEquals(listOf(false, true), flags("manual"))
            assertFalse(restarted.needsRepair("manual"))
            assertEquals(content, restarted.read("manual", urls.last()))
            assertEquals(listOf(false, false), flags("temporary"))

            val preview = books.contentStorage()
            restarted.clearOfflinePlan("downloading", restarted.epoch("downloading"))
            books.clearContentCache(includeProtected = true, snapshot = preview)
            assertEquals(listOf(true, true), flags("downloading"))
            assertFalse(restarted.hasAny("manual"))
            assertEquals(content, restarted.read("downloading", urls.first()))
        } finally {
            root.deleteRecursively()
        }
    }
}
