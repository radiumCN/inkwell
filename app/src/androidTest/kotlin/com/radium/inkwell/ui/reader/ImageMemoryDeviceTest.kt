package com.radium.inkwell.ui.reader

import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.SingletonImageLoader
import com.radium.inkwell.reader.api.ReaderBookSource
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageMemoryDeviceTest {
    @Suppress("DEPRECATION")
    @Test
    fun realBitmapSurvivesEvictionAndCoverCacheRecovers() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val covers = checkNotNull(SingletonImageLoader.get(context).memoryCache)
        val heap = Runtime.getRuntime().maxMemory()
        val reader = ReaderImages()
        val key = ReaderImageKey("test.png", 256, 256)
        val bytes = ByteArrayOutputStream().also {
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()
        val src = object : ReaderBookSource {
            override val chapterCount = 1
            override fun chapterTitle(index: Int) = "测试"
            override suspend fun loadChapter(index: Int) = error("不读取章节")
            override suspend fun loadImage(resourceId: String) = bytes
        }
        try {
            ImageMemory.foreground()
            reader.visible = true
            val shelf = covers.maxSize
            assertEquals(imageBudget(heap, 0, false).covers, shelf)
            val page = checkNotNull(reader.decode(src, key, fit = true))
            assertSame(page, reader.bitmap(key))
            val reading = covers.maxSize
            assertEquals(imageBudget(heap, 1, false).covers, reading)
            ImageMemory.trim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            assertNull(reader.bitmap(key))
            assertFalse(page.asAndroidBitmap().isRecycled)
            assertEquals(reading, covers.maxSize)
            ImageMemory.background()
            assertEquals(imageBudget(heap, 1, true).covers, covers.maxSize)
            Log.i("InkwellImageTest", "heap=$heap shelf=$shelf reading=$reading background=${covers.maxSize}")
            ImageMemory.foreground()
            checkNotNull(reader.decode(src, key, fit = true))
            reader.visible = false
            assertNull(reader.bitmap(key))
            assertEquals(shelf, covers.maxSize)
        } finally {
            reader.stopCaching()
            ImageMemory.foreground()
        }
    }
}
