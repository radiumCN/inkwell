package com.radium.inkwell.ui.reader

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.radium.inkwell.core.model.BookHandle
import com.radium.inkwell.core.model.BookMetadata
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ChapterRef
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.ImageReadFailure
import com.radium.inkwell.core.model.TocEntry
import com.radium.inkwell.data.repo.LocalReaderBookSource
import com.radium.inkwell.reader.api.ReaderBookSource
import com.radium.inkwell.reader.paginate.ImageInfo
import java.io.InputStream
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderImagesWebpTest {
    @Test
    fun localImageBoundsUseTheStreamAndKeepTheBookOpenDuringDecode() = runBlocking {
        val bytes = Base64.getDecoder().decode(WEBP_IMAGE_BASE64)
        val content = ChapterContent(listOf(ContentElement.Image("page.webp")))
        var closed = false
        lateinit var source: LocalReaderBookSource
        val handle = object : BookHandle {
            override val metadata = BookMetadata("测试")
            override val chapters = emptyList<ChapterRef>()
            override val toc = emptyList<TocEntry>()
            override fun loadChapter(index: Int) = content
            override fun loadResource(resourceId: String) = error("量尺寸不应加载整个文件")
            override fun <T> readResource(
                resourceId: String, onFailure: (ImageReadFailure) -> Unit, read: (InputStream) -> T,
            ): T {
                source.close()
                check(!closed)
                return bytes.inputStream().use(read)
            }
            override fun close() { closed = true }
        }
        source = LocalReaderBookSource(handle)
        val reader = ReaderImages()
        try {
            assertEquals(ImageInfo.Sized(3, 2), reader.chapterSizes(source, content, 1).load("page.webp"))
            check(closed)
        } finally {
            reader.stopCaching()
            source.close()
        }
    }

    @Test
    fun `reader measures and decodes static webp`() = runBlocking {
        val resourceId = "https://example.com/chapter/scene.webp"
        val bytes = Base64.getDecoder().decode(WEBP_IMAGE_BASE64)
        val source = object : ReaderBookSource {
            override val chapterCount = 1
            override fun chapterTitle(index: Int) = "测试"
            override suspend fun loadChapter(index: Int) = error("不读取章节")
            override suspend fun loadImage(resourceId: String) = bytes
        }
        val reader = ReaderImages()

        try {
            val content = ChapterContent(listOf(ContentElement.Image(resourceId)))
            assertEquals(ImageInfo.Sized(3, 2), reader.chapterSizes(source, content, 1).load(resourceId))

            val image = reader.decode(source, ReaderImageKey(resourceId, 3, 2), fit = true)
            assertNotNull(image)
            val bitmap = image!!.asAndroidBitmap()
            assertEquals(3, bitmap.width)
            assertEquals(2, bitmap.height)
        } finally {
            reader.stopCaching()
        }
    }

    private companion object {
        const val WEBP_IMAGE_BASE64 = "UklGRh4AAABXRUJQVlA4TBEAAAAvAkAAAAdQs840s/+BiOh/AAA="
    }
}
