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
import com.radium.inkwell.core.webdav.NativeBackupSync
import com.radium.inkwell.core.webdav.NativeConflictChoice
import com.radium.inkwell.core.webdav.NativeReadingAnchor
import com.radium.inkwell.core.webdav.NativeResolution
import com.radium.inkwell.core.webdav.NATIVE_BACKUP_PATH
import com.radium.inkwell.core.webdav.WebDavClient
import com.radium.inkwell.core.webdav.nativeTextHash
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.entity.BookType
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
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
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
                val dav = WebDavRepository(db, bookDao, chapterDao, sourceDao,
                    cache, prefs, ReaderPrefs(context), AppPrefs(context), ReplaceRuleRepository(db.replaceRuleDao()),
                    LocalNetworkAccess(context), books, OkHttpClient(), ReadingStatsRepository(db, db.readingStatDao(), prefs))
                val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
                val health = SourceReadHealth(db.sourceReadHealthDao(), scope)
                val netBooks = NetBookRepository(db, bookDao, chapterDao, engine, cache, health, dav::nativeAnchor)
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
                    bookUrl = server.url("/book").toString(), tocUrl = oldUrl, totalChapters = 1,
                    coverUrl = server.url("/cover").toString())
                fun snapshot(source: BackupSource, readAt: Long, offset: Int) = NativeBackup(
                    sources = listOf(source),
                    books = listOf(NativeBackupBook(book.copy(readAt = readAt, readCharOffset = offset))),
                )
                suspend fun restore(snapshot: NativeBackup, resolution: NativeResolution? = null) =
                    dav.importNativeBackup(NativeBackupCodec.encode(snapshot), resolution)

                val body = ChapterContent(listOf(ContentElement.Paragraph("旧正文")))
                val anchor = NativeReadingAnchor(chapterUrl, nativeTextHash("旧目录中的章节", body.elements))
                val remoteProgress = NativeBackupBook(book.copy(readChapterIndex = 8, readCharOffset = 4, readAt = 100L), anchor)
                MockWebServer().use { davServer ->
                    val bytes = NativeBackupCodec.encode(NativeBackup(sources = listOf(source), books = listOf(remoteProgress)))
                    davServer.dispatcher = object : Dispatcher() {
                        override fun dispatch(request: RecordedRequest): MockResponse = when (request.method) {
                            "MKCOL" -> MockResponse().setResponseCode(201)
                            "PROPFIND" -> MockResponse().setResponseCode(207).setBody("""<multistatus xmlns="DAV:"/>""")
                            "GET" -> if (request.path == "/$NATIVE_BACKUP_PATH") MockResponse().setBody(Buffer().write(bytes))
                                else MockResponse().setResponseCode(404)
                            "PUT" -> MockResponse().setResponseCode(507)
                            else -> MockResponse().setResponseCode(405)
                        }
                    }
                    val sync = NativeBackupSync(WebDavClient(davServer.url("/").toString(), "user", "password"))
                    val failure = runCatching {
                        sync.runDevices("android:test", initialBase = null, resolution = null,
                            local = { NativeBackup() }, apply = dav::applyNativeBackup,
                            saveBase = { error("上传失败后不能提交同步基线") })
                    }.exceptionOrNull() as WebDavClient.WebDavException
                    assertEquals(507, failure.code)
                }
                val synced = checkNotNull(bookDao.getById(book.id))
                assertEquals(anchor.chapterUrl, synced.nativeChapterUrl)
                assertEquals(anchor.textHash, synced.nativeTextHash)
                assertEquals(anchor, dav.nativeAnchor(synced))
                server.enqueue(MockResponse().setBody("<li><a href='/chapter'>旧目录中的章节</a></li>"))
                netBooks.refreshToc(synced, BookSourceRule.fromJson(source.json)).getOrThrow()
                assertEquals("/old", server.takeRequest(1, TimeUnit.SECONDS)?.path)
                val afterRefresh = checkNotNull(bookDao.getById(book.id))
                assertEquals(8, afterRefresh.readChapterIndex)
                assertEquals(4, afterRefresh.readCharOffset)
                assertEquals(anchor, dav.nativeAnchor(afterRefresh))
                assertEquals(chapterUrl, chapterDao.get(book.id, 0)?.url)
                val exportedProgress = NativeBackupCodec.decode(dav.exportNativeBackup()).books.single()
                assertEquals(anchor, exportedProgress.anchor)
                assertEquals(4, exportedProgress.book.readCharOffset)

                restore(NativeBackup(sources = listOf(source), books = listOf(remoteProgress)))
                val legacy = afterRefresh.copy(nativeChapterUrl = null, nativeTextHash = null)
                bookDao.update(legacy)
                server.enqueue(MockResponse().setBody("<li><a href='/chapter'>旧目录中的章节</a></li>"))
                netBooks.refreshToc(legacy, BookSourceRule.fromJson(source.json)).getOrThrow()
                assertEquals("/old", server.takeRequest(1, TimeUnit.SECONDS)?.path)
                assertEquals(4, bookDao.getById(book.id)?.readCharOffset)
                assertEquals(chapterUrl, bookDao.getById(book.id)?.nativeChapterUrl)
                cache.write(book.id, chapterUrl, body)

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
                assertEquals(NativeReadingAnchor(""), dav.nativeAnchor(pending))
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
                bookDao.updateProgress(book.id, 0, 2, 500L)
                val readLocally = checkNotNull(bookDao.getById(book.id))
                assertNull(readLocally.nativeChapterUrl)
                assertNull(readLocally.nativeTextHash)

                // 迁移后先同步再打开，基线里只有原章号，第一次抓目录应按迁入章名续读。
                val imported = readLocally.copy(
                    id = "migrated", title = "来信", bookUrl = server.url("/letter").toString(),
                    pendingChapterTitle = "归途", readChapterIndex = 5, readCharOffset = 12, readAt = 600L,
                )
                bookDao.upsert(imported)
                val firstSync = NativeBackupCodec.decode(dav.exportNativeBackup())
                assertNull(firstSync.books.single { it.book.id == imported.id }.anchor)
                assertEquals("归途", firstSync.books.single { it.book.id == imported.id }.book.pendingChapterTitle)
                // 模拟另一设备首次接收，不能借用本机迁移时写入的章名。
                bookDao.hardDelete(imported.id)
                restore(firstSync)
                val firstOpen = checkNotNull(bookDao.getById(imported.id))
                assertEquals("归途", firstOpen.pendingChapterTitle)
                assertNull(firstOpen.nativeChapterUrl)
                val syncedAnchor = dav.nativeAnchor(firstOpen)
                server.enqueue(MockResponse().setBody("<li><a href='/intro'>序</a></li><li><a href='/return'>归途</a></li>"))
                assertEquals(0, netBooks.refreshToc(firstOpen, BookSourceRule.fromJson(resolved.json), syncedAnchor).getOrThrow())
                val aligned = checkNotNull(bookDao.getById(imported.id))
                assertEquals(1, aligned.readChapterIndex)
                assertEquals(12, aligned.readCharOffset)
                assertNull(aligned.pendingChapterTitle)
                assertNull(syncedAnchor)
                assertNull(dav.nativeAnchor(aligned))
                val nextSync = NativeBackupCodec.decode(dav.exportNativeBackup())
                assertEquals(server.url("/return").toString(), nextSync.books.single { it.book.id == imported.id }.anchor?.chapterUrl)
                restore(firstSync)
                assertEquals(1, bookDao.getById(imported.id)?.readChapterIndex)

                // 同一来源的远端删除也要使本机目录、离线计划和写入中的缓存失效。
                val epoch = cache.epoch(imported.id)
                val url = server.url("/return").toString()
                cache.write(imported.id, url, body)
                assertTrue(cache.writeOfflinePlan(imported.id, "{}", epoch))
                val record = nextSync.books.single { it.book.id == imported.id }
                val deleted = record.copy(book = record.book.copy(deleted = true, updatedAt = record.book.updatedAt + 1))
                restore(nextSync.copy(books = listOf(deleted)))
                val tombstone = checkNotNull(bookDao.getById(imported.id))
                assertTrue(tombstone.deleted)
                assertEquals(0, tombstone.readChapterIndex)
                assertEquals(0, tombstone.readCharOffset)
                assertEquals(0L, tombstone.readAt)
                assertNull(tombstone.nativeChapterUrl)
                assertTrue(chapterDao.getByBook(imported.id).isEmpty())
                assertNull(cache.read(imported.id, url))
                assertNull(cache.readOfflinePlan(imported.id))
                assertTrue(cache.epoch(imported.id) != epoch)
            }
        } finally {
            scope.cancel()
            db.close()
            root.deleteRecursively()
        }
        Unit
    }
}
