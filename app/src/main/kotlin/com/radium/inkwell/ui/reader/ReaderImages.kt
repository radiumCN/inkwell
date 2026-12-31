package com.radium.inkwell.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ImageReadFailure
import com.radium.inkwell.data.repo.LocalReaderBookSource
import com.radium.inkwell.data.repo.NetReaderBookSource
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.reader.api.ReaderBookSource
import com.radium.inkwell.reader.paginate.ImageInfo
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.render.RenderablePage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream

internal data class ReaderImageKey(val resourceId: String, val width: Int, val height: Int)

internal fun PageItem.ImageBox.imageKey() =
    ReaderImageKey(resourceId, width.toInt().coerceAtLeast(1), height.toInt().coerceAtLeast(1))

/** 同一资源可能有多个尺寸、多个行内位置。只替换匹配的框，保留其他已显示的图。 */
internal fun RenderablePage.withImage(key: ReaderImageKey, bitmap: ImageBitmap?, failed: Boolean): RenderablePage {
    var updated: MutableMap<Int, ImageBitmap>? = null
    var failures: MutableSet<Int>? = null
    for (box in spec.items) {
        if (box !is PageItem.ImageBox || box.failed || box.resourceId != key.resourceId || box.imageKey() != key) continue
        val index = box.bitmapKey
        if (bitmap != null && images[index] !== bitmap) {
            (updated ?: images.toMutableMap().also { updated = it })[index] = bitmap
        }
        if ((index in failedImages) != failed && (bitmap != null || index !in images)) {
            val set = failures ?: failedImages.toMutableSet().also { failures = it }
            if (failed) set.add(index) else set.remove(index)
        }
    }
    if (updated == null && failures == null) return this
    return RenderablePage(spec, measured, updated ?: images, header, footer, failures ?: failedImages)
}

/**
 * 阅读页的正文插图（阅读设置「正文显示图片」开着时才用得上）。三件事：
 *
 * - **本地书排到插图时量尺寸**（[chapterSizes]）。网络书先排固定框，当前页附近的插图再按需取。
 * - **画的时候解码**（[bitmap] / [decode]）：按页上的框解一张正好大小的位图，放进按字节数算的 LRU。
 *   位图一律软件位图（ARGB_8888）：仿真翻页要把整页画进软件画布（renderPageBitmap），硬件位图画不进去，会崩。
 * - **看大图**（[decodeForViewer]）：长按时另解一张大一些的，给双指放大留余量，不进 LRU。
 *
 * 字节从 [ReaderBookSource.loadImage] 来：本地书读包里的资源，网上的书走正文缓存旁边的图片缓存、没有再下载。
 * 尺寸表和失败记录只保存近期访问的图，分页期间需要的完整尺寸由本章快照保存。
 */
internal class ReaderImages(private val book: String? = null) {
    // 同类故障在第 1、2、4、8… 次留样，避免整本损坏或断网时淹没其他事件。
    private val failures = mutableMapOf<String, Int>()

    @Synchronized
    private fun failure(src: ReaderBookSource, id: String?, phase: String, reason: String, loadId: Int?, missing: Int? = null) {
        val origin = if (src is NetReaderBookSource) "network" else "local"
        val key = "$origin/$phase/$reason"
        val count = (failures[key] ?: 0) + 1
        failures[key] = count
        if (count.countOneBits() != 1) return
        UsageLog.event("reader.image.failed", "book" to book, "image" to id?.let(UsageLog::reference),
            "origin" to origin, "phase" to phase, "error" to reason, "count" to count,
            "load_id" to loadId, "missing" to missing)
    }

    /** resourceId → 量好的尺寸 / 没取到。没量过的不在表里 */
    private val sizes = ImageMetadata<String, ImageInfo>(512)
    private val undecodable = ImageMetadata<ReaderImageKey, Unit>(128)

    /** 相邻多章同时预排时，合计最多读取并测量三张。 */
    private val permits = Semaphore(MEASURE_PARALLELISM)

    /** 解好的位图，按字节数算容量。不手动 recycle：页对象可能还拿着它，交给 GC */
    private val bitmaps = object : LruCache<ReaderImageKey, ImageBitmap>(1) {
        override fun sizeOf(key: ReaderImageKey, value: ImageBitmap) = value.asAndroidBitmap().allocationByteCount
    }

    private var hasImages = false

    /** 纯文字阅读不挤占封面缓存。离开阅读页时释放 LRU，保留页面仍在绘制的图。 */
    var visible = false
        set(value) {
            field = value
            if (hasImages) ImageMemory.reading(this, value)
        }

    /** 阅读设置关闭插图后立即归还正文预算，重新开启时等第一次解码再申请。 */
    fun stopCaching() {
        hasImages = false
        ImageMemory.reading(this, active = false)
    }

    fun resizeCache(bytes: Int) {
        // Android LruCache 的 maxSize 必须为正，最小软件位图也超过 1 字节。
        bitmaps.resize(bytes.coerceAtLeast(1))
    }

    fun trimCache(critical: Boolean) {
        if (critical) bitmaps.evictAll() else bitmaps.trimToSize(bitmaps.size() / 2)
    }

    fun chapterSizes(src: ReaderBookSource, content: ChapterContent, loadId: Int): ChapterImageSizes =
        ChapterImageSizes(content, sizes, onTimeout = { missing ->
            failure(src, null, "measure", "batch_timeout", loadId, missing)
        }) { measureOne(src, it, loadId) }

    /** 点「重试」：忘掉失败记录、再取一次；返回这次取到没有 */
    suspend fun retry(src: ReaderBookSource, resourceId: String, retry: DiagnosticTrace): Boolean {
        sizes.remove(resourceId)
        val info = measureOne(src, resourceId, retry = retry)
        sizes.put(resourceId, info, failed = info == ImageInfo.Failed)
        return info is ImageInfo.Sized
    }

    /** 新的阅读会话（进书、换源）：上次没取到的不再记着，让它们有机会重新取 */
    fun forgetFailures() {
        sizes.forgetFailures()
        undecodable.forgetFailures()
    }

    private suspend fun measureOne(
        src: ReaderBookSource, id: String, loadId: Int? = null, retry: DiagnosticTrace? = null,
    ): ImageInfo =
        permits.withPermit {
            readAndDecode(src, id, "measure", loadId, retry, fromStream = { input ->
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(input, null, options)
                if (options.outWidth > 0 && options.outHeight > 0) {
                    ImageInfo.Sized(options.outWidth, options.outHeight)
                } else null
            }) {
                boundsOf(it) as? ImageInfo.Sized
            } ?: ImageInfo.Failed
        }

    /** 已经解好、正好是这个大小的位图；没有返回 null（调用方再去 [decode]） */
    fun bitmap(key: ReaderImageKey): ImageBitmap? = bitmaps.get(key)

    /** 网络失败或文件损坏时，短时间内反复翻到同一页不重复加载。 */
    fun isUndecodable(key: ReaderImageKey): Boolean = undecodable[key] != null

    fun allowRetry(key: ReaderImageKey) {
        undecodable.remove(key)
    }

    /** 按页上的框解一张：先按 2 的幂降采样到不小于框，再缩到正好框的大小（框的比例就是原图的比例） */
    suspend fun decode(
        src: ReaderBookSource,
        key: ReaderImageKey,
        fit: Boolean,
        retry: DiagnosticTrace? = null,
    ): ImageBitmap? {
        if (!hasImages) {
            hasImages = true
            if (visible) ImageMemory.reading(this, active = true)
        }
        bitmaps.get(key)?.let { return it }
        val (resourceId, width, height) = key
        val bmp = readAndDecode(src, resourceId, "decode", retry = retry) {
            if (fit) decodeFitted(it, width, height) else decodeSampled(it, width, height, exact = true)
        }
        if (bmp == null) {
            undecodable.put(key, Unit, failed = true)
            return null
        }
        return bmp.asImageBitmap().also {
            // 单张超预算时直接交给活跃页，避免把同一页的其他小图全部挤掉。
            if (bmp.allocationByteCount <= bitmaps.maxSize()) bitmaps.put(key, it)
        }
    }

    /** 看大图：解到不超过 [maxWidth]×[maxHeight]（调用方给屏幕的两倍，放大了也不糊），不进缓存 */
    suspend fun decodeForViewer(src: ReaderBookSource, resourceId: String, maxWidth: Int, maxHeight: Int): ImageBitmap? {
        return readAndDecode(src, resourceId, "viewer") { bytes ->
            val bounds = boundsOf(bytes) as? ImageInfo.Sized ?: return@readAndDecode null
            val scale = minOf(1f, maxWidth.toFloat() / bounds.width, maxHeight.toFloat() / bounds.height)
            val w = (bounds.width * scale).toInt().coerceAtLeast(1)
            val h = (bounds.height * scale).toInt().coerceAtLeast(1)
            decodeSampled(bytes, w, h, exact = false)?.asImageBitmap()
        }
    }

    private suspend fun <T : Any> readAndDecode(
        src: ReaderBookSource, id: String, phase: String, loadId: Int? = null,
        retry: DiagnosticTrace? = null, fromStream: ((InputStream) -> T?)? = null, decode: (ByteArray) -> T?,
    ): T? {
        var stage = "${phase}_read"
        fun failed(reason: String) {
            retry?.stage = stage
            retry?.fail(reason)
            failure(src, id, stage, reason, loadId)
        }
        var localFailure: ImageReadFailure? = null
        var networkImage: NetReaderBookSource.ImageRead? = null
        suspend fun read() = when (src) {
            is NetReaderBookSource -> src.readImage(id, bypassCache = retry != null).also { networkImage = it }.bytes
            is LocalReaderBookSource -> src.readImage(id) { localFailure = it }
            else -> src.loadImage(id)
        }
        return try {
            // 查看大图沿用原请求时限。区分读取正常返回 null 和单张超时。
            var returned = false
            if (fromStream != null && src is LocalReaderBookSource) {
                val result = withTimeoutOrNull(IMAGE_TIMEOUT_MS) {
                    src.readImageStream(id, { localFailure = it }) { input ->
                        stage = phase
                        fromStream(input)
                    }.also { returned = true }
                }
                if (result == null) failed(when {
                    !returned -> "timeout"
                    stage == phase -> "invalid_image"
                    else -> localFailure?.code ?: "missing"
                })
                return result
            }
            val bytes = if (phase == "viewer") read().also { returned = true }
                else withTimeoutOrNull(IMAGE_TIMEOUT_MS) { read().also { returned = true } }
            if (bytes == null || bytes.isEmpty()) {
                failed(if (returned) localFailure?.code ?: "missing" else "timeout")
                return null
            }
            stage = phase
            val result = withContext(Dispatchers.Default) { decode(bytes) }
            if (result == null) {
                failed("invalid_image")
            } else if (src is NetReaderBookSource) {
                networkImage?.let { src.cacheDecodedImage(id, it) }
            }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(chapterFailureCategory(e))
            null
        } catch (_: OutOfMemoryError) {
            // 内存不足时日志自身也可能无法分配。
            try { failed("out_of_memory") } catch (_: OutOfMemoryError) {}
            null
        }
    }

    private companion object {
        /** 一张图最多等这么久（网上的书）。本地书几毫秒就回来，用不着它 */
        const val IMAGE_TIMEOUT_MS = 15_000L

        fun boundsOf(bytes: ByteArray): ImageInfo {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
            return if (o.outWidth > 0 && o.outHeight > 0) ImageInfo.Sized(o.outWidth, o.outHeight) else ImageInfo.Failed
        }

        fun decodeFitted(bytes: ByteArray, width: Int, height: Int): Bitmap? {
            val bounds = boundsOf(bytes) as? ImageInfo.Sized ?: return null
            val scale = minOf(1f, width.toFloat() / bounds.width, height.toFloat() / bounds.height)
            return decodeSampled(
                bytes,
                (bounds.width * scale).toInt().coerceAtLeast(1),
                (bounds.height * scale).toInt().coerceAtLeast(1),
                exact = true,
            )
        }

        /**
         * 降采样解码：inSampleSize 取「解出来仍不小于目标」的最大 2 的幂，大图不会整张解进内存。
         * [exact] 时再缩到正好目标大小（页上的框）；看大图时保留降采样后的大小。
         */
        fun decodeSampled(bytes: ByteArray, width: Int, height: Int, exact: Boolean): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= width && bounds.outHeight / (sample * 2) >= height) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                // 软件位图：硬件位图画不进仿真翻页的软件画布（见类注释）
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            return when {
                decoded == null -> null
                !exact || (decoded.width == width && decoded.height == height) -> decoded
                else -> Bitmap.createScaledBitmap(decoded, width, height, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            }
        }
    }
}
