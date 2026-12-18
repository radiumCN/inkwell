package com.radium.inkwell.data.repo

import android.content.ContextWrapper
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.migration.LegadoBook
import com.radium.inkwell.core.model.BookParserRegistry
import com.radium.inkwell.core.parser.epub.EpubParser
import com.radium.inkwell.core.parser.txt.TxtParser
import com.radium.inkwell.core.source.PortableSourceImport
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ShelfGroups
import com.radium.inkwell.ui.bookshelf.MigrationState
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LegadoShelfImportTest {
    @Test fun oneFileCannotSupplyTwoBooksEvenWithDifferentMatchMethods() {
        val file = FolderBook(Uri.parse("content://shelf/example"), "河岸.txt", "", 200, "TXT")
        val book = LegadoBook(
            "河岸", "甲", "", "", "loc_book", "", true, null, emptyList(),
            null, 0, 0, 0, 0, null, null, null,
        )
        val exact = book.copy(fileName = file.name)
        for (a in listOf(book, exact)) for (b in listOf(book, exact)) {
            val plan = planShelfImport(listOf(a, b.copy(author = "乙")), emptyList(), emptySet(), listOf(file))
            assertTrue(plan.all { it.status == ShelfImportStatus.FILE_CONFLICT && !it.selectable && it.file == null })
        }
        val other = file.copy(uri = Uri.parse("content://shelf/other"), name = "另一本.txt")
        val unique = planShelfImport(listOf(book, book.copy(title = "另一本")), emptyList(), emptySet(), listOf(file, other))
        assertEquals(listOf(file, other), unique.map { it.file })
    }

    private fun withBackup(
        test: suspend (InkwellDb, BookRepository, LegadoShelfImporter, Uri, FolderBook) -> Unit,
    ) = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "shelf-test-" + UUID.randomUUID()).apply { mkdirs() }
        val context = object : ContextWrapper(target) {
            override fun getFilesDir() = root
            override fun getCacheDir() = root
        }
        val db = Room.inMemoryDatabaseBuilder(context, InkwellDb::class.java).build()
        try {
            val books = BookRepository(
                context, db, db.bookDao(), db.chapterDao(), db.bookSourceHitDao(), db.replaceRuleDao(),
                BookParserRegistry(listOf(TxtParser(cacheDir = File(root, "txt")), EpubParser())), ChapterContentCache(File(root, "cache")),
            )
            val sources = BookSourceRepository(db.bookSourceDao(), db.bookSourceHitDao(), db = db)
            val importer = LegadoShelfImporter(context, db, books, sources, LocalFolderScanner(context))
            val local = File(root, "河岸.txt")
            local.writeText(listOf("初见", "木屋", "归途").mapIndexed { i, title ->
                "第" + (i + 1) + "章 " + title + "\n" + "这里是河岸，天气晴朗。\n".repeat(30)
            }.joinToString("\n"))
            val file = FolderBook(Uri.fromFile(local), local.name, "", local.length(), "TXT")
            val backup = File(root, "backup.zip")
            ZipOutputStream(backup.outputStream()).use { zip ->
                fun json(name: String, text: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.toByteArray())
                    zip.closeEntry()
                }
                json("bookshelf.json", """[
                    {"name":"河岸","type":264,"origin":"loc_book","originName":"河岸.txt","group":3,
                     "durChapterTitle":"第2章 木屋","durChapterIndex":0,"durChapterPos":12,"durChapterTime":15},
                    {"name":"来信","bookUrl":"https://shelf.invalid/book","origin":"https://shelf.invalid","group":1,
                     "durChapterTitle":"归途","durChapterIndex":2,"durChapterTime":13}
                ]""")
                json("bookGroup.json", """[{"groupId":1,"groupName":"旅行"},{"groupId":2,"groupName":"待读"}]""")
                json("bookSource.json", """[
                    {"bookSourceUrl":"https://shelf.invalid","bookSourceName":"示例","bookSourceType":0,
                     "searchUrl":"/find?q={{key}}","ruleSearch":{"bookList":"@css:ol > li.book","name":"@css:a@text","bookUrl":"@css:a@href"},
                     "ruleBookInfo":{"name":"@css:h1@text","tocUrl":"@css:a.toc@href"},
                     "ruleToc":{"chapterList":"@css:ol.chapter > li > a","chapterName":"text","chapterUrl":"href"},
                     "ruleContent":{"content":"@css:div#chapter@html"}},
                    {"bookSourceUrl":"https://unused.invalid","bookSourceName":"无关来源","bookSourceType":0}
                ]""")
            }
            test(db, books, importer, Uri.fromFile(backup), file)
        } finally {
            db.close()
            root.deleteRecursively()
        }
    }

    @Test fun txtUsesBackupAuthorOnlyWhenTitleMatches() = withBackup { db, _, importer, uri, file ->
        val preview = importer.preview(uri)
        val local = preview.items.first().book.copy(author = "小林", fileName = file.name)
        suspend fun import(book: LegadoBook): ShelfImportSummary {
            val plan = planShelfImport(listOf(book), db.bookDao().getAll(), emptySet(), listOf(file))
            return importer.import(preview.copy(items = plan), setOf(0)) {}
        }
        assertEquals(listOf("山间"), import(local.copy(title = "山间")).failed)
        assertTrue(db.bookDao().getAll().isEmpty())
        assertEquals(1, import(local).added)
        assertEquals(1, import(local).merged)
        val row = db.bookDao().getAllVisible().single()
        assertEquals("小林", row.author)
        assertEquals(1, row.readChapterIndex)
        assertEquals(12, row.readCharOffset)
    }

    @Test fun migratedTxtRetainsProgressAndBookmarksAcrossFileImports() = withBackup { db, books, importer, uri, file ->
        val preview = importer.preview(uri)
        val local = preview.items.first().book.copy(author = "小林")
        val plan = planShelfImport(listOf(local), emptyList(), emptySet(), listOf(file))
        assertEquals(1, importer.import(preview.copy(items = plan), setOf(0)) {}.added)
        val original = db.bookDao().getAll().single()
        val mark = BookmarkEntity(
            bookId = original.id, chapterIndex = 1, chapterUrl = "", chapterTitle = "木屋",
            charOffset = 10, endOffset = 12, excerpt = "晴朗",
        )
        db.bookmarkDao().insert(mark)
        suspend fun reimport(): LocalImportResult = books.importLocalBook(file.uri, selectedDisplayName = file.name).getOrThrow()
        assertEquals(LocalImportResult.AlreadyOnShelf(original.id), reimport())
        for (clear in listOf(false, true)) {
            books.removeFromShelf(listOf(original.id), clearFiles = clear)
            assertEquals(LocalImportResult.Added(original.id), reimport())
            val returned = db.bookDao().getAll().single()
            assertEquals(original.id, returned.id)
            assertEquals("小林", returned.author)
            assertEquals(12, returned.readCharOffset)
            assertEquals(listOf(mark), db.bookmarkDao().getByBook(original.id))
            assertTrue(returned.inShelf && returned.hasLocalFile())
        }
        File(checkNotNull(file.uri.path)).appendText("新增的结尾")
        val updated = reimport()
        assertTrue(updated is LocalImportResult.Added && updated.bookId != original.id)
        assertEquals(2, db.bookDao().getAll().size)
    }

    @Test fun ordinaryTxtMatchesMigrationByUniqueHashAndRejectsAmbiguity() = withBackup { db, books, importer, uri, file ->
        val txt = File(checkNotNull(file.uri.path))
        val id = books.importLocalFile(txt).getOrThrow().bookId
        db.bookDao().updateProgress(id, 2, 36, 600L)
        val preview = importer.preview(uri)
        val local = preview.items.first().book.copy(author = "小林")
        val plan = planShelfImport(listOf(local), db.bookDao().getShelfImportCandidates(), emptySet(), listOf(file))
        val result = importer.import(preview.copy(items = plan), setOf(0)) {}
        assertEquals(1, result.merged)
        assertEquals(0, result.added)
        val row = db.bookDao().getAll().single()
        assertEquals(id, row.id)
        assertEquals("小林", row.author)
        assertEquals(36, row.readCharOffset)
        assertEquals(listOf("旅行", "待读"), ShelfGroups.names(row.groupName))
        db.bookDao().upsert(row.copy(id = "ambiguous", author = "另一人", localPath = null))
        val before = db.bookDao().getAll().toSet()
        assertTrue(books.importLocalFile(txt).isFailure)
        assertEquals(before, db.bookDao().getAll().toSet())
    }

    @Test fun migrationCannotRestoreRemovedHiddenBooksOrRelinkAStalePlaceholder() = withBackup { db, books, importer, uri, file ->
        val id = books.importLocalFile(File(checkNotNull(file.uri.path))).getOrThrow().bookId
        db.bookDao().setHidden(id, true, 300L)
        books.removeFromShelf(listOf(id))
        val preview = importer.preview(uri)
        suspend fun plan() = preview.copy(items = planShelfImport(
            preview.backup.books, db.bookDao().getShelfImportCandidates(), emptySet(), listOf(file),
        ))
        suspend fun reject(stale: ShelfImportPreview) {
            val before = db.bookDao().getAll().single()
            val chapters = db.chapterDao().getByBook(id)
            val result = importer.import(stale, setOf(0)) {}
            assertEquals(listOf("河岸"), result.failed)
            assertEquals(before, db.bookDao().getAll().single())
            assertEquals(chapters, db.chapterDao().getByBook(id))
        }
        reject(plan())
        books.removeFromShelf(listOf(id), clearFiles = true)
        reject(plan())
        val old = checkNotNull(db.bookDao().getById(id))
        db.bookDao().update(old.copy(hidden = false, inShelf = true, removedFromShelf = false))
        val stale = plan()
        assertEquals(id, stale.items.first().existingId)
        db.bookDao().setHidden(id, true, 400L)
        reject(stale)
        db.bookDao().setHidden(id, false, 500L)
        books.removeFromShelf(listOf(id))
        reject(stale)
    }

    @Test fun swappedSeriesBookmarksDoNotCollideAtTheSameOffset() = withBackup { db, books, _, _, file ->
        val txt = File(checkNotNull(file.uri.path))
        val a = books.importLocalFile(txt).getOrThrow().bookId
        val b = books.importLocalFile(txt, "山间.txt").getOrThrow().bookId
        val series = books.saveLocalSeries("合订本", listOf(a, b))
        val count = checkNotNull(db.bookDao().getById(a)).totalChapters
        val first = BookmarkEntity(
            bookId = series, chapterIndex = 1, chapterUrl = "", chapterTitle = "木屋",
            charOffset = 10, endOffset = 12, excerpt = "晴朗",
        )
        val second = first.copy(id = "second", chapterIndex = count + 1, excerpt = "天气")
        db.bookmarkDao().insert(first)
        db.bookmarkDao().insert(second)
        books.saveLocalSeries("合订本", listOf(b, a), series)
        assertEquals(
            setOf(first.copy(chapterIndex = count + 1), second.copy(chapterIndex = 1)),
            db.bookmarkDao().getByBook(series).toSet(),
        )
    }

    @Test fun sameFileNameCannotImportOrMergeADifferentBook() = withBackup { db, books, importer, uri, file ->
        val epub = File(File(checkNotNull(file.uri.path)).parentFile, "book.epub")
        ZipOutputStream(epub.outputStream()).use { zip ->
            fun put(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            put("mimetype", "application/epub+zip")
            put("META-INF/container.xml", """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""")
            put("content.opf", """<package xmlns:dc="http://purl.org/dc/elements/1.1/">
                <metadata><dc:title>山间</dc:title><dc:creator>小林</dc:creator></metadata>
                <manifest><item id="ch" href="ch.xhtml" media-type="application/xhtml+xml"/></manifest>
                <spine><itemref idref="ch"/></spine></package>""")
            put("ch.xhtml", "<html><body><h1>远山</h1><p>山间的风</p></body></html>")
        }
        val folder = FolderBook(Uri.fromFile(epub), epub.name, "", epub.length(), "EPUB")
        val preview = importer.preview(uri)
        val local = preview.items.first().book.copy(fileName = epub.name, author = "小林")
        suspend fun verifyMismatch(book: LegadoBook) {
            val before = db.bookDao().getAll()
            val plan = planShelfImport(listOf(book), before, emptySet(), listOf(folder))
            assertTrue(plan.single().selectable)
            val summary = importer.import(preview.copy(items = plan), setOf(0)) {}
            assertEquals(listOf(book.title), summary.failed)
            assertEquals(0, summary.added + summary.merged)
            assertEquals(before, db.bookDao().getAll())
        }
        verifyMismatch(local)
        val added = books.importLocalFile(epub).getOrThrow()
        val actual = db.bookDao().getAll().single()
        assertEquals(added.bookId, actual.id)
        assertEquals("山间", actual.title)
        assertEquals("小林", actual.author)
        verifyMismatch(local)
        verifyMismatch(local.copy(title = actual.title, author = "另一位作者"))
    }

    @Test fun missingLocalFileMustBeReplacedBeforeMerging() = withBackup { db, _, importer, uri, file ->
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val original = File(checkNotNull(file.uri.path))
        val export = File(context.cacheDir, "export").apply { mkdirs() }
        val selected = File.createTempFile("shelf", ".txt", export)
        try {
            original.copyTo(selected, overwrite = true)
            val contentUri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", selected, file.name)
            val placeholder = BookEntity("placeholder", BookType.LOCAL_TXT, "河岸", addedAt = 1, updatedAt = 1)
            db.bookDao().upsert(placeholder)
            val preview = importer.preview(uri)
            assertTrue(0 !in MigrationState.Preview(preview).selected)
            val items = planShelfImport(preview.backup.books, listOf(placeholder), emptySet(), listOf(file.copy(uri = contentUri)))
            assertEquals(1, importer.import(preview.copy(items = items), setOf(0)) {}.merged)
            val restored = db.bookDao().getAll().single()
            assertEquals(placeholder.id, restored.id)
            assertEquals(12, restored.readCharOffset)
            val stale = importer.preview(uri)
            assertTrue(stale.items.first().selectable)
            assertTrue(File(checkNotNull(restored.localPath)).delete())
            assertEquals(listOf("河岸"), importer.import(stale, setOf(0)) {}.failed)
        } finally {
            selected.delete()
        }
    }

    @Test fun deletedSourceStaysUnavailableUntilExplicitlyRestored() = withBackup { db, _, importer, uri, _ ->
        val sources = BookSourceRepository(db.bookSourceDao(), db.bookSourceHitDao(), db = db)
        val origin = "https://shelf.invalid"
        importer.import(importer.preview(uri), setOf(1)) {}
        importer.import(importer.withSources(importer.preview(uri)), setOf(1)) {}
        assertNotNull(sources.getRule(origin))
        db.bookSourceDao().softDeleteById(origin, System.currentTimeMillis())
        assertEquals(1, importer.import(importer.preview(uri), setOf(1)) {}.missing)
        val row = db.bookDao().getAll().single()
        assertEquals(origin, row.sourceId)
        assertNull(sources.getRule(origin))
        importer.import(importer.withSources(importer.preview(uri)), setOf(1)) {}
        assertNotNull(sources.getRule(origin))
        assertEquals(row.id, db.bookDao().getAll().single().id)
    }

    @Test fun backupPreviewAndRepeatImportPreserveLocalProgressAndGroups() = withBackup { db, _, importer, uri, file ->
        val preview = importer.preview(uri)
        assertTrue(preview.items.first().selectable.not())
        val withRules = importer.withSources(preview)
        assertTrue(db.bookDao().getAll().isEmpty())
        assertTrue(db.bookSourceDao().getAllIds().isEmpty())
        val plan = withRules.copy(items = planShelfImport(withRules.backup.books, emptyList(), emptySet(), listOf(file)))
        val result = importer.import(plan.copy(includeSources = false), setOf(0, 1)) {}
        assertEquals(2, result.added)
        assertEquals(1, result.missing)
        assertTrue(db.bookSourceDao().getAllIds().isEmpty())
        val shelf = db.bookDao().getAllVisible()
        val txt = shelf.single { it.type == BookType.LOCAL_TXT }
        assertEquals(listOf("旅行", "待读"), ShelfGroups.names(txt.groupName))
        assertEquals(1, txt.readChapterIndex)
        assertEquals(12, txt.readCharOffset)
        val net = shelf.single { it.type == BookType.NET }
        assertEquals("归途", net.pendingChapterTitle)
        assertTrue(db.chapterDao().getByBook(net.id).isEmpty())
        db.bookDao().updateProgress(txt.id, 2, 35, 50L)
        val recheck = importer.withSources(importer.preview(uri))
        assertEquals(1, recheck.rules.size)
        val repeated = importer.import(recheck, setOf(0, 1)) {}
        assertEquals(1, repeated.sources)
        assertEquals(listOf("https://shelf.invalid"), db.bookSourceDao().getAllIds())
        assertEquals(2, repeated.merged)
        assertEquals(2, db.bookDao().getAllVisible().size)
        assertEquals(35, db.bookDao().getById(txt.id)?.readCharOffset)
    }

    @Test fun onlyAnExplicitSelectionRejoinsAnOffShelfBook() = withBackup { db, books, importer, uri, _ ->
        assertEquals(1, importer.import(importer.preview(uri), setOf(1)) {}.added)
        val net = db.bookDao().getAllVisible().single()
        db.bookDao().updateProgress(net.id, 5, 36, 60L)
        for (status in listOf(ShelfImportStatus.REMOVED, ShelfImportStatus.DELETED)) {
            val stale = importer.preview(uri)
            if (status == ShelfImportStatus.REMOVED) {
                books.removeFromShelf(listOf(net.id))
            } else {
                val current = checkNotNull(db.bookDao().getById(net.id))
                db.bookDao().update(current.copy(openedAt = 70, nativeChapterUrl = "url", nativeTextHash = "hash"))
                books.deleteBook(net.id)
                db.bookDao().markOpened(net.id, 80)
                db.bookDao().updateProgress(net.id, 6, 40, 90)
                val deleted = checkNotNull(db.bookDao().getById(net.id))
                assertEquals(0L, deleted.readAt)
                assertEquals(0L, deleted.openedAt)
                assertEquals(0, deleted.readChapterIndex)
                assertEquals(0, deleted.readCharOffset)
                assertNull(deleted.pendingChapterTitle)
                assertNull(deleted.nativeChapterUrl)
                assertNull(deleted.nativeTextHash)
            }
            assertEquals(listOf("来信"), importer.import(stale, setOf(1)) {}.failed)
            val restore = importer.preview(uri)
            assertEquals(status, restore.items[1].status)
            assertTrue(1 !in MigrationState.Preview(restore).selected)
            assertTrue(db.bookDao().getAllVisible().isEmpty())
            val restored = importer.import(restore, setOf(1)) {}
            assertEquals(1, restored.added)
            val returned = db.bookDao().getAllVisible().single { it.id == net.id }
            assertTrue(!returned.removedFromShelf)
            if (status == ShelfImportStatus.REMOVED) {
                assertEquals(5, returned.readChapterIndex)
                assertEquals(36, returned.readCharOffset)
            } else {
                assertEquals(2, returned.readChapterIndex)
                assertEquals(0, returned.readCharOffset)
                assertEquals("归途", returned.pendingChapterTitle)
            }
        }
    }

    @Test fun deletingConvertedSourceAndReimportingNeverSplitsProgress() = withBackup { db, _, importer, uri, _ ->
        val ready = importer.withSources(importer.preview(uri))
        val convertedId = PortableSourceImport.sourceId("https://shelf.invalid")
        assertEquals(convertedId, ready.rules.values.single().id)
        assertEquals(1, importer.import(ready, setOf(1)) {}.sources)
        val net = db.bookDao().getAllVisible().single()
        db.bookDao().updateProgress(net.id, 5, 36, 60L)
        db.bookSourceDao().softDeleteById(convertedId, System.currentTimeMillis())
        val missing = importer.preview(uri)
        assertEquals(net.id, missing.items[1].existingId)
        assertTrue(missing.items[1].needsSource)
        val withoutRule = importer.import(missing, setOf(1)) {}
        assertEquals(1, withoutRule.merged)
        assertEquals(1, withoutRule.missing)
        val withRule = importer.import(importer.withSources(importer.preview(uri)), setOf(1)) {}
        assertEquals(1, withRule.sources)
        assertEquals(0, withRule.missing)
        val restored = db.bookDao().getAllVisible().single()
        assertEquals(net.id, restored.id)
        assertEquals(5, restored.readChapterIndex)
        assertEquals(36, restored.readCharOffset)
    }
}
