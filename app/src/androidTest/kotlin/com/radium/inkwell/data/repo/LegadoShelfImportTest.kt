package com.radium.inkwell.data.repo

import android.content.ContextWrapper
import android.net.Uri
import androidx.room3.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.migration.LegadoBook
import com.radium.inkwell.core.model.BookParserRegistry
import com.radium.inkwell.core.parser.txt.TxtParser
import com.radium.inkwell.core.source.PortableSourceImport
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ShelfGroups
import com.radium.inkwell.ui.bookshelf.MigrationState
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
                BookParserRegistry(listOf(TxtParser(cacheDir = File(root, "txt")))), ChapterContentCache(File(root, "cache")),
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
            if (status == ShelfImportStatus.REMOVED) books.removeFromShelf(listOf(net.id)) else books.deleteBook(net.id)
            assertEquals(listOf("来信"), importer.import(stale, setOf(1)) {}.failed)
            val restore = importer.preview(uri)
            assertEquals(status, restore.items[1].status)
            assertTrue(1 !in MigrationState.Preview(restore).selected)
            assertTrue(db.bookDao().getAllVisible().isEmpty())
            val restored = importer.import(restore, setOf(1)) {}
            assertEquals(1, restored.added)
            val returned = db.bookDao().getAllVisible().single { it.id == net.id }
            assertTrue(!returned.removedFromShelf)
            assertEquals(5, returned.readChapterIndex)
            assertEquals(36, returned.readCharOffset)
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
