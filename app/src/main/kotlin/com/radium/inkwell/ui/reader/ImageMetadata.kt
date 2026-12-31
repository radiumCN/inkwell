package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.reader.paginate.ImageInfo
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.TimeSource

/** 只让失败记录过期。读取不延长冷却时间，用户手动重试可以直接移除。 */
internal class ImageMetadata<K, V>(
    private val capacity: Int,
    private val failureTtlMs: Long = 60_000L,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private class Entry<V>(val value: V, val failedAt: Long?)
    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)

    @Synchronized
    operator fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (entry.failedAt != null && nowMs() - entry.failedAt >= failureTtlMs) {
            entries.remove(key)
            return null
        }
        return entry.value
    }

    @Synchronized
    fun put(key: K, value: V, failed: Boolean) {
        entries[key] = Entry(value, if (failed) nowMs() else null)
        if (entries.size > capacity) entries.remove(entries.keys.first())
    }

    @Synchronized
    fun remove(key: K) {
        entries.remove(key)
    }

    @Synchronized
    fun forgetFailures() {
        entries.values.removeAll { it.failedAt != null }
    }
}

internal const val MEASURE_PARALLELISM = 3

/** 分页按实际访问顺序拉尺寸。跨章节 XHTML 从目标标题开始，不能先等文件开头或末尾的图。 */
internal class ChapterImageSizes(
    content: ChapterContent,
    private val cache: ImageMetadata<String, ImageInfo>,
    private val onTimeout: (Int) -> Unit,
    private val measure: suspend (String) -> ImageInfo,
) {
    private val snapshot = HashMap<String, ImageInfo>()
    private val batches by lazy(LazyThreadSafetyMode.NONE) {
        val ids = buildSet {
            for (element in content.elements) {
                when (element) {
                    is ContentElement.Image -> add(element.resourceId)
                    is ContentElement.Paragraph -> element.inlineImages.forEach { add(it.image.resourceId) }
                    else -> Unit
                }
            }
        }
        buildMap(ids.size) {
            val iterator = ids.iterator()
            while (iterator.hasNext()) {
                val group = buildSet(MEASURE_PARALLELISM) {
                    while (size < MEASURE_PARALLELISM && iterator.hasNext()) add(iterator.next())
                }
                for (id in group) put(id, group)
            }
        }
    }
    private var elapsed = Duration.ZERO
    private var timedOut = false
    val elapsedMs get() = elapsed.inWholeMilliseconds

    fun cached(id: String): ImageInfo? = snapshot[id] ?: cache[id]?.also { snapshot[id] = it }

    suspend fun load(id: String): ImageInfo {
        cached(id)?.let { return it }
        if (timedOut) return ImageInfo.Failed
        val started = TimeSource.Monotonic.markNow()
        val group = batches[id] ?: setOf(id)
        val result = measureChapterImages(group, cache, timeoutMs = 20_000L - elapsedMs, onTimeout = {
            timedOut = true
            onTimeout(it)
        }, measure = measure)
        elapsed += started.elapsedNow()
        // 尺寸一旦参与过本次分页就固定下来，即使 LRU 已经淘汰。
        for ((key, value) in result) snapshot.putIfAbsent(key, value)
        return snapshot.getValue(id)
    }
}

/** 避免为每张图启动一个协程。分页使用本章快照，超长章节也不会因尺寸 LRU 淘汰而漏图。 */
internal suspend fun measureChapterImages(
    ids: Set<String>,
    cache: ImageMetadata<String, ImageInfo>,
    timeoutMs: Long = 20_000L,
    onTimeout: (Int) -> Unit = {},
    measure: suspend (String) -> ImageInfo,
): Map<String, ImageInfo> {
    if (ids.isEmpty()) return emptyMap()
    val result = ConcurrentHashMap<String, ImageInfo>()
    val missing = ids.filter { id ->
        val cached = cache[id]
        if (cached != null) result[id] = cached
        cached == null
    }
    if (missing.isEmpty()) return result
    val next = AtomicInteger()
    val finished = withTimeoutOrNull(timeoutMs) {
        repeat(minOf(missing.size, MEASURE_PARALLELISM)) {
            launch {
                while (true) {
                    val id = missing.getOrNull(next.getAndIncrement()) ?: break
                    val info = measure(id)
                    cache.put(id, info, failed = info == ImageInfo.Failed)
                    result[id] = info
                }
            }
        }
    }
    if (finished == null) {
        onTimeout(ids.size - result.size)
        // 超时的图片显示重试条，不用超时结果冲掉已量好的尺寸。
        for (id in missing) result.putIfAbsent(id, ImageInfo.Failed)
    }
    return result
}
