package com.radium.inkwell.ui.reader

import androidx.compose.ui.graphics.ImageBitmap
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.reader.paginate.ImageInfo
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.render.RenderablePage
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class ImageMemoryTest {
    private val mib = 1024 * 1024

    @Test fun onlyRequestedImageBatchIsReadAndKeptAfterMetadataEviction() = runTest {
        val images = List(9) { ContentElement.Image("id$it") }
        val content = ChapterContent(images.take(8) + ContentElement.Paragraph("图", listOf(InlineImage(0, images[8]))))
        val reads = mutableListOf<String>()
        val sizes = ChapterImageSizes(content, ImageMetadata(1), { error("timeout") }) { id ->
            reads += id
            ImageInfo.Sized(100, 200)
        }
        assertTrue(reads.isEmpty())
        val last = sizes.load("id8")
        assertEquals(setOf("id6", "id7", "id8"), reads.toSet())
        sizes.load("id0")
        assertSame(last, sizes.load("id8"))
        assertEquals(6, reads.size)
    }

    @Test fun readerAndCoversShareProcessBudgetAcrossWindowsAndBackground() {
        val heap = 512L * mib
        assertEquals(ImageBudget(48L * mib, 0), imageBudget(heap, 0, false))
        assertEquals(ImageBudget(12L * mib, 36 * mib), imageBudget(heap, 1, false))
        assertEquals(ImageBudget(12L * mib, 18 * mib), imageBudget(heap, 2, false))
        assertEquals(ImageBudget(4L * mib, 0), imageBudget(heap, 1, true))
        val smallHeap = 80L * mib
        assertEquals(ImageBudget(8L * mib, 0), imageBudget(smallHeap, 0, false))
        assertEquals(ImageBudget(4L * mib, 10 * mib), imageBudget(smallHeap, 1, false))
        assertEquals(ImageBudget(2L * mib, 0), imageBudget(smallHeap, 0, true))
    }

    @Test fun metadataKeepsRecentlyReadEntriesAndExpiresOnlyFailures() {
        var clock = 0L
        val cache = ImageMetadata<String, Int>(2, failureTtlMs = 100L) { clock }
        cache.put("hot", 1, failed = false)
        cache.put("cold", 2, failed = false)
        assertEquals(1, cache["hot"])
        cache.put("missing", 3, failed = true)
        assertNull(cache["cold"])
        clock = 99
        assertEquals(3, cache["missing"])
        clock = 100
        assertNull(cache["missing"])
        assertEquals(1, cache["hot"])
        cache.put("retry", 4, failed = true)
        cache.remove("retry")
        assertNull(cache["retry"])
        cache.put("retry", 5, failed = true)
        cache.forgetFailures()
        assertNull(cache["retry"])
        assertEquals(1, cache["hot"])
    }

    @Test fun largeChapterKeepsAllDimensionsEvenWhenMostHaveBeenEvicted() = runTest {
        val cache = ImageMetadata<String, ImageInfo>(2)
        cache.put("0", ImageInfo.Sized(1, 1), failed = false)
        val ids = (0..1_000).map { it.toString() }.toSet()
        var active = 0
        var peak = 0
        var reads = 0
        val measured = measureChapterImages(ids, cache) { id ->
            reads++
            peak = maxOf(peak, ++active)
            delay(1)
            active--
            ImageInfo.Sized(id.toInt() + 1, 1)
        }
        assertEquals(1_000, reads)
        assertEquals(3, peak)
        assertEquals(ids, measured.keys)
        assertNull(cache["0"])
        assertEquals(ImageInfo.Sized(1, 1), measured["0"])
        assertEquals(ImageInfo.Sized(1_001, 1), measured["1000"])
    }

    @Test fun chapterTimeoutLeavesRetryFramesWithoutDisplacingSuccessfulDimensions() = runTest {
        val cache = ImageMetadata<String, ImageInfo>(1)
        val result = measureChapterImages(setOf("ready", "slow", "later", "last", "unstarted"), cache, 100) {
            if (it != "ready") delay(1_000)
            ImageInfo.Sized(10, 5)
        }
        assertEquals(ImageInfo.Sized(10, 5), result["ready"])
        assertEquals(4, result.values.count { it == ImageInfo.Failed })
        assertEquals(result["ready"], cache["ready"])
        assertNull(cache["slow"])
    }

    @Test fun decodedImageGoesStraightToVisibleFramesAndLeavesOtherSizesIntact() {
        val box = PageItem.ImageBox(0, "a", 0f, 0f, 32f, 64f, bitmapKey = -1)
        val larger = box.copy(width = 64f, bitmapKey = -3)
        val spec = PageSpec(0, 0, listOf(box, box.copy(bitmapKey = -2), larger), 0, 3)
        val large = bitmap()
        val page = RenderablePage(spec, emptyMap(), mapOf(-3 to large))
        val failed = page.withImage(box.imageKey(), null, failed = true)
        assertEquals(setOf(-1, -2), failed.failedImages)
        val retry = failed.withImage(box.imageKey(), null, failed = false)
        assertTrue(retry.failedImages.isEmpty())
        val small = bitmap()
        val ready = retry.withImage(box.imageKey(), small, failed = false)
        assertSame(spec, ready.spec)
        assertSame(small, ready.images[-1])
        assertSame(small, ready.images[-2])
        assertSame(large, ready.images[-3])
        assertSame(ready, ready.withImage(larger.imageKey(), null, failed = true))
        assertSame(ready, ready.withImage(box.copy(resourceId = "b").imageKey(), null, failed = true))
    }

    private fun bitmap() = Proxy.newProxyInstance(
        ImageBitmap::class.java.classLoader, arrayOf(ImageBitmap::class.java),
    ) { _, _, _ -> error("Updating page references must not access pixel data") } as ImageBitmap
}
