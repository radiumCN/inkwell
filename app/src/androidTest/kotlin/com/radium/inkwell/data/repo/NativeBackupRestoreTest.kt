package com.radium.inkwell.data.repo

import android.content.ContextWrapper
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.BookParserRegistry
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.SourceHttpClient
import com.radium.inkwell.core.webdav.BackupBook
import com.radium.inkwell.core.webdav.BackupSource
import com.radium.inkwell.core.webdav.NativeBackup
import com.radium.inkwell.core.webdav.NativeBackupBook
import com.radium.inkwell.core.webdav.NativeBackupCodec
import com.radium.inkwell.core.webdav.NativeBackupConflict
import com.radium.inkwell.core.webdav.NativeConflictChoice
import com.radium.inkwell.core.webdav.NativeResolution
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ChapterEntity
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.ReaderPrefs
import com.radium.inkwell.data.prefs.WebDavPrefs
import com.radium.inkwell.util.LocalNetworkAccess
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeBackupRestoreTest {
    @Test
    fun changedRulesRefreshDirectoryAndStaleBackupsCannotRestoreItsOldUrl() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "native-restore-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) {
            override fun getFilesDir(): File = root
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            MockWebServer().use { server ->
                val cache = ChapterContentCache(File(root, "chapters"))
                val prefs = WebDavPrefs(context)
                val bookDao = db.bookDao()
                val chapterDao = db.chapterDao()
                val sourceDao = db.bookSourceDao()
                val books = BookRepository(context, db, bookDao, chapterDao, db.bookSourceHitDao(),
                    db.replaceRuleDao(), BookParserRegistry(emptyList()), cache)
                val dav = WebDavRepository(db, bookDao, chapterDao, sourceDao, db.rssSourceDao(),
                    cache, prefs, ReaderPrefs(context), AppPrefs(context), ReplaceRuleRepository(db.replaceRuleDao()),
                    LocalNetworkAccess(context), books, OkHttpClient(), ReadingStatsRepository(db, db.readingStatDao(), prefs))
                val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
                val health = SourceReadHealth(db.sourceReadHealthDao(), scope)
                val netBooks = NetBookRepository(db, bookDao, chapterDao, engine, cache, health)
                val sourceId = "inkwell-v1:tests.restore"
                val oldUrl = server.url("/old").toString()
                val newUrl = server.url("/new").toString()
                val chapterUrl = server.url("/chapter").toString()
                fun rule(revision: Int, selector: String) = """
                    {"format":"inkwell.book-source","schemaVersion":1,"id":"tests.restore","revision":$revision,
                    "name":"同步样例","baseUrl":"${server.url("/")}",
                    "detail":{"fields":{"tocUrl":{"css":"$selector","attr":"href"}}},
                    "toc":{"list":{"css":"li"},"fields":{"title":{"css":"a"},"url":{"css":"a","attr":"href"}}},
                    "content":{"body":{"css":"main","read":"html"}}}
                """.trimIndent()
                val source = BackupSource(sourceId, "同步样例", json = rule(1, "#old"))
                val book = BackupBook("shelf-book", BookType.NET, "样书", sourceId = sourceId,
                    bookUrl = server.url("/book").toString(), tocUrl = oldUrl, totalChapters = 1)
                fun snapshot(source: BackupSource, readAt: Long, offset: Int) = NativeBackup(
                    sources = listOf(source),
                    books = listOf(NativeBackupBook(book.copy(readAt = readAt, readCharOffset = offset))),
                )
                suspend fun restore(snapshot: NativeBackup, resolution: NativeResolution? = null) =
                    dav.importNativeBackup(NativeBackupCodec.encode(snapshot), resolution)

                restore(snapshot(source, 100L, 4))
                chapterDao.upsertAll(listOf(ChapterEntity(book.id, 0, "旧目录中的章节", url = chapterUrl)))
                cache.write(book.id, chapterUrl, ChapterContent(listOf(ContentElement.Paragraph("旧正文"))))

                val remote = snapshot(source.copy(json = rule(2, "#new")), 200L, 8)
                val conflict = runCatching { restore(remote) }.exceptionOrNull() as NativeBackupConflict
                restore(remote, NativeResolution(NativeConflictChoice.REMOTE, conflict.token))
                val resolved = NativeBackupCodec.decode(dav.exportNativeBackup()).sources.single()
                assertTrue(chapterDao.getByBook(book.id).isEmpty())
                assertNull(cache.read(book.id, chapterUrl))
                assertNull(bookDao.getById(book.id)?.tocUrl)
                assertEquals(8, bookDao.getById(book.id)?.readCharOffset)

                restore(snapshot(resolved, 300L, 9))
                val pending = checkNotNull(bookDao.getById(book.id))
                assertNull(pending.tocUrl)
                assertEquals(9, pending.readCharOffset)
                server.enqueue(MockResponse().setBody("<a id='new' href='/new'>新目录</a>"))
                server.enqueue(MockResponse().setBody("<li><a href='/chapter'>新目录中的章节</a></li>"))
                netBooks.refreshToc(pending, BookSourceRule.fromJson(resolved.json)).getOrThrow()
                assertEquals("/book", server.takeRequest(1, TimeUnit.SECONDS)?.path)
                assertEquals("/new", server.takeRequest(1, TimeUnit.SECONDS)?.path)

                restore(snapshot(resolved, 400L, 10))
                val recovered = checkNotNull(bookDao.getById(book.id))
                assertEquals(newUrl, recovered.tocUrl)
                assertEquals(10, recovered.readCharOffset)
                assertEquals(book.sourceId, recovered.sourceId)
                assertEquals(chapterUrl, chapterDao.get(book.id, 0)?.url)
            }
        } finally {
            scope.cancel()
            db.close()
            root.deleteRecursively()
        }
        Unit
    }
}
