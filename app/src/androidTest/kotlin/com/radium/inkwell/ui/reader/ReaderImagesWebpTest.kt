package com.radium.inkwell.ui.reader

import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.reader.api.ReaderBookSource
import com.radium.inkwell.reader.paginate.ImageInfo
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderImagesWebpTest {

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
            assertEquals(ImageInfo.Sized(3, 2), reader.measure(source, content)[resourceId])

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
