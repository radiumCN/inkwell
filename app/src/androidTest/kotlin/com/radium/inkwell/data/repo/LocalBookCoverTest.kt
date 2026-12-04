package com.radium.inkwell.data.repo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.core.model.BookParserRegistry
import com.radium.inkwell.data.db.dao.BookDao
import com.radium.inkwell.data.db.dao.ChapterDao
import com.radium.inkwell.data.db.entity.BookType
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class LocalBookCoverTest {
    @Test fun selectedImageSurvivesOriginalRemovalAndFailedReplacement() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val koin = GlobalContext.get()
        val books = koin.get<BookRepository>()
        val dao = koin.get<BookDao>()
        val export = File(context.cacheDir, "export").also { it.mkdirs() }
        val txt = File.createTempFile("cover-book-", ".txt", export)
        val image = File.createTempFile("cover-image-", ".png", export)
        val brokenImage = File.createTempFile("cover-broken-", ".png", export)
        val authority = context.packageName + ".fileprovider"
        var importedId: String? = null
        try {
            txt.writeText("第一章 渡口\n\n山间的雨停了。")
            val imported = books.importLocalFile(txt).getOrThrow() as LocalImportResult.Added
            val bookId = imported.bookId
            importedId = bookId
            val original = checkNotNull(dao.getById(bookId))
            assertEquals(BookType.LOCAL_TXT, original.type)
            val bitmap = Bitmap.createBitmap(16, 24, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                image.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val uri = FileProvider.getUriForFile(context, authority, image)
            assertEquals(image.name, books.localCoverDisplayName(uri))
            books.saveLocalCover(bookId, uri)
            assertTrue(image.delete())

            val customCoverPath = checkNotNull(dao.getById(bookId)?.customCoverPath)
            brokenImage.writeText("这不是一张图片")
            val brokenUri = FileProvider.getUriForFile(context, authority, brokenImage)
            assertTrue(runCatching { books.saveLocalCover(bookId, brokenUri) }.isFailure)

            val updated = checkNotNull(dao.getById(bookId))
            assertEquals(customCoverPath, updated.displayCoverPath)
            assertEquals(original.localPath, updated.localPath)
            val saved = checkNotNull(BitmapFactory.decodeFile(customCoverPath))
            try {
                assertEquals(Color.BLUE, saved.getPixel(0, 0))
            } finally {
                saved.recycle()
            }
        } finally {
            importedId?.let { id ->
                val book = dao.getById(id)
                books.deleteCustomCover(book?.customCoverPath)
                book?.localPath?.let { path ->
                    val file = File(path)
                    koin.get<BookParserRegistry>().evictCaches(file)
                    file.delete()
                }
                koin.get<ChapterDao>().deleteByBook(id)
                dao.hardDelete(id)
            }
            txt.delete()
            image.delete()
            brokenImage.delete()
        }
        Unit
    }
}
