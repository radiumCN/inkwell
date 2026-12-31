package com.radium.inkwell.data.repo

import com.radium.inkwell.core.model.BookHandle
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.FootnoteBody
import com.radium.inkwell.core.model.ImageReadFailure
import com.radium.inkwell.reader.api.ReaderBookSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

/** 本地书的阅读数据源：包装 BookHandle，IO 线程加载 */
class LocalReaderBookSource private constructor(private val shared: SharedHandle) : ReaderBookSource, AutoCloseable {
    constructor(handle: BookHandle) : this(SharedHandle(handle))

    private val handle get() = shared.handle
    private var closed = false

    /** 阅读页面和后台朗读各持有一份；正在 IO 线程读取时也不能关文件。 */
    @Synchronized
    internal fun retain(): LocalReaderBookSource {
        check(!closed)
        shared.retain()
        return LocalReaderBookSource(shared)
    }

    val toc get() = handle.toc
    internal val hasNestedToc = handle.toc.any { it.level > 0 }

    override val chapterCount: Int get() = handle.chapters.size

    override fun chapterTitle(index: Int): String? =
        handle.chapters.getOrNull(index)?.title

    override suspend fun loadChapter(index: Int): ChapterContent = withContext(Dispatchers.IO) {
        retain().use { it.handle.loadChapter(index) }
    }

    override suspend fun loadImage(resourceId: String): ByteArray? = readImage(resourceId) {}

    internal suspend fun <T> readImageStream(
        resourceId: String, onFailure: (ImageReadFailure) -> Unit, read: (InputStream) -> T,
    ): T? = withContext(Dispatchers.IO) {
        retain().use { it.handle.readResource(resourceId, onFailure, read) }
    }

    internal suspend fun readImage(resourceId: String, onFailure: (ImageReadFailure) -> Unit): ByteArray? =
        withContext(Dispatchers.IO) {
            retain().use { it.handle.loadResource(resourceId, onFailure)?.data }
        }

    suspend fun resolveFootnote(noteId: String): FootnoteBody? = withContext(Dispatchers.IO) {
        retain().use { it.handle.resolveFootnote(noteId) }
    }

    /**
     * 本地书没有可预热的缓存：默认实现（= loadChapter）会把后面几章完整解析一遍（EPUB 解压 + Jsoup）
     * 再整个扔掉。阅读页在每章首尾几页都会发一轮预取 —— 正是代码里说的「翻页时 GC 停顿掉帧」那种分配。
     * 本地读取本来就快，用到时再解析即可。
     */
    override suspend fun prefetchChapter(index: Int) = Unit

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        shared.release()
    }

    private class SharedHandle(val handle: BookHandle) {
        private var references = 1

        @Synchronized
        fun retain() { references++ }

        @Synchronized
        fun release() {
            references--
            if (references == 0) handle.close()
        }
    }
}
