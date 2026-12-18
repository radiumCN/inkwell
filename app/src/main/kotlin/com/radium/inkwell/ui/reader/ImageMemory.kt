package com.radium.inkwell.ui.reader

import android.content.ComponentCallbacks2
import coil3.memory.MemoryCache

private const val MIB = 1024 * 1024

/** 仅限制可淘汰的位图。活跃页和大图查看器各自持有正在展示的图。 */
internal data class ImageBudget(val covers: Long, val perReader: Int)

internal fun imageBudget(heapBytes: Long, readers: Int, background: Boolean): ImageBudget {
    val covers = (heapBytes / 10).coerceIn(1L, 48L * MIB)
    if (background) return ImageBudget((covers / 4).coerceIn(1L, 4L * MIB), 0)
    if (readers == 0) return ImageBudget(covers, 0)
    // 多窗口也共享同一份正文预算。给仿真翻页、查看大图和解码时的中间图留余量。
    val illustrations = minOf(heapBytes / 8, 36L * MIB)
    return ImageBudget((covers / 2).coerceIn(1L, 12L * MIB), (illustrations / readers).toInt())
}

/** Coil 可以在后台线程首次创建。登记阅读器、更新额度与系统回收串行进行。 */
internal object ImageMemory {
    private val heap = Runtime.getRuntime().maxMemory()
    private var coverCache: MemoryCache? = null
    private val readers = mutableSetOf<ReaderImages>()
    private var inBackground = false

    @Synchronized
    fun newCoverCache(): MemoryCache = MemoryCache.Builder()
        .maxSizeBytes(imageBudget(heap, readers.size, inBackground).covers)
        .build()
        .also { coverCache = it }

    @Synchronized
    fun reading(reader: ReaderImages, active: Boolean) {
        if (active) {
            if (!readers.add(reader)) return
        } else {
            if (!readers.remove(reader)) return
            reader.resizeCache(0)
        }
        rebalance()
    }

    @Synchronized
    fun foreground() {
        inBackground = false
        rebalance()
    }

    @Synchronized
    fun background() {
        inBackground = true
        rebalance()
    }

    // 短暂切出去再切回时，系统会报告 UI_HIDDEN，进程生命周期却可能没有 stop/start。
    // 系统信号只负责即时淘汰，持续额度由进程生命周期切换，避免回到前台仍卡在后台额度。
    @Suppress("DEPRECATION")
    @Synchronized
    fun trim(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                coverCache?.clear()
                readers.forEach { it.trimCache(critical = true) }
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                coverCache?.trimToSize(imageBudget(heap, readers.size, background = true).covers)
                readers.forEach { it.trimCache(critical = true) }
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                coverCache?.let { it.trimToSize(it.size / 2) }
                readers.forEach { it.trimCache(critical = false) }
            }
        }
    }

    private fun rebalance() {
        val budget = imageBudget(heap, readers.size, inBackground)
        coverCache?.maxSize = budget.covers
        readers.forEach { it.resizeCache(budget.perReader) }
    }
}
