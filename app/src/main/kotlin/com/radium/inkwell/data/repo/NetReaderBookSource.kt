package com.radium.inkwell.data.repo

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.RemoteChapterContent
import com.radium.inkwell.data.db.dao.ChapterDao
import com.radium.inkwell.data.db.entity.ChapterEntity
import com.radium.inkwell.reader.api.ReaderBookSource
import com.radium.inkwell.util.SingleFlight
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.TimeSource

/** 网络书的阅读数据源：磁盘缓存优先，未命中走书源引擎抓取并落盘 */
class NetReaderBookSource(
    private val bookId: String,
    chapters: List<ChapterEntity>,
    private val rule: BookSourceRule,
    private val engine: BookSourceEngine,
    private val cache: ChapterContentCache,
    private val chapterDao: ChapterDao,
    private val readHealth: SourceReadHealth,
    /** 详情页存下的书级变量（BookEntity.variable 解出来的）；正文规则 @get 取不到本章变量时落到这里 */
    private val bookVariables: Map<String, String> = emptyMap(),
    // 与换源探测保持一致，正文脚本可能直接读取 book.bookUrl 和 book.name。
    private val bookUrl: String = "",
    private val bookTitle: String = "",
) : ReaderBookSource {

    /**
     * 目录 + 由它派生的 URL 止步集，成对换（一个 volatile 引用，读的人不会拿到「新目录配旧止步集」）。
     *
     * 从前进书时拍一张快照就再也不动：阅读中后台追更换了目录（插入公告章、补上新章），目录面板读的是库里的
     * 新目录，这里还按旧的那张取章 —— 新章点了没反应，插入点之后点第 i 章打开的是旧目录的第 i 章。
     * 现在由阅读页在目录变化时 [updateChapters]，序号与目录面板始终是同一套。
     */
    private class Toc(val chapters: List<ChapterEntity>) {
        /** 交给引擎作为正文翻页的止步集：翻到别的章节说明本章已完 */
        val urls: Set<String> by lazy { chapters.mapNotNullTo(HashSet()) { it.url } }
    }

    @Volatile
    private var toc = Toc(chapters)

    /** 当前这份目录（序号 = 下标）。阅读页拿它和库里的新目录比对、按章节 URL 重新对位 */
    val chapters: List<ChapterEntity> get() = toc.chapters

    fun updateChapters(chapters: List<ChapterEntity>) {
        toc = Toc(chapters)
    }

    /**
     * 换源进行中：抓到的正文照常交给阅读页显示，但**不落盘、不打已缓存标记**。
     *
     * 换源会先清掉整本书的正文缓存再写新目录。这期间用户关掉面板接着翻，正文还是走这个旧源抓的 ——
     * 落了盘，清缓存之后它就成了新目录里的「已缓存」：两个书源规则抓同一个站点时 URL 一模一样，
     * 换源多半就是嫌旧规则抓出来的正文不对，结果新源读到的还是旧规则那份。换源失败则由阅读页恢复写入。
     */
    @Volatile
    var cacheWritesHeld: Boolean = false

    override val chapterCount: Int get() = toc.chapters.size

    override fun chapterTitle(index: Int): String? = toc.chapters.getOrNull(index)?.title

    /**
     * 同一章同时只抓一次（按章节 URL 合并）。
     *
     * 阅读页每出一页就可能排一轮邻章（showPage、showPosition、半排版回调各一次），每轮都对 center±1
     * 调 loadChapter —— 不合并的话同一章被并发抓两到四遍：白耗流量不说，JS 源要在 WebView 渲染锁上
     * 排队、限速源要排令牌，用户正等着的那一章被这些重复请求挤到超时，随后误触发自动换源、清缓存。
     */
    private enum class WriteStatus { WRITTEN, HELD, INVALIDATED, ALREADY_UPDATED, IO_ERROR, DB_ERROR, FAILED }

    private data class FetchedChapter(
        val chapter: Result<ChapterContent>,
        val fetchMs: Long,
        val cacheWriteMs: Long? = null,
        val writeStatus: WriteStatus? = null,
    )

    private val loads = SingleFlight<Pair<String, Long>, FetchedChapter>(Dispatchers.IO)

    internal class LoadTiming {
        var cacheState = "unresolved"
        var cacheReadMs: Long? = null
        var fetchWaitMs: Long? = null
        var fetchMs: Long? = null
        var cacheWriteMs: Long? = null
        var cacheWritten: Boolean? = null
        var writeStatus: String? = null
    }

    /** 显式刷新必须绕过磁盘缓存和正在进行的普通加载；抓取失败不触碰原文。 */
    suspend fun fetchFreshChapter(index: Int, loadId: Int? = null): ChapterContent {
        val toc = toc
        val chapter = toc.chapters.getOrNull(index) ?: error("章节不存在: $index")
        val url = chapter.url ?: error("章节缺少地址")
        return fetchChapter(index, chapter, url, toc.urls, "refresh", loadId)
    }

    private suspend fun fetchChapter(
        index: Int, chapter: ChapterEntity, url: String, chapterUrls: Set<String>, operation: String, loadId: Int? = null,
    ): ChapterContent {
        val remote = readHealth.measure(rule, ReadStage.CONTENT, usable = { it.elements.isNotEmpty() }) {
            engine.getContent(
                rule, url, chapterUrls,
                chapterVariable = chapter.variable,
                chapterTitle = chapter.title.orEmpty(),
                chapterIndex = index,
                bookUrl = bookUrl,
                bookTitle = bookTitle,
                variables = bookVariables,
            )
        }
        return remote.forReader(index, operation, loadId)
    }

    private fun RemoteChapterContent.forReader(index: Int, operation: String, loadId: Int? = null): ChapterContent {
        timedOutPurifier?.let {
            UsageLog.event("reader.chapter.purify.timeout", "book" to UsageLog.reference(bookId), "chapter" to index,
                "stage" to "fetch", "purifier" to it.name.lowercase(), "operation" to operation, "load_id" to loadId)
        }
        return ChapterContent(elements)
    }

    /** 新正文成功排版后才替换缓存，URL 在发起请求时固定，目录插章不会写错章。 */
    fun cacheEpoch(): Long = cache.epoch(bookId)

    suspend fun cacheFreshChapter(url: String, content: ChapterContent, epoch: Long) {
        check(!cacheWritesHeld) { "正在切换来源" }
        check(store(url, content, epoch) == WriteStatus.WRITTEN) { "来源或缓存已变化，请重新获取本章" }
    }

    override suspend fun loadChapter(index: Int): ChapterContent = loadChapter(index, null)

    internal suspend fun loadChapter(
        index: Int, timing: LoadTiming?, loadId: Int? = null, operation: String = "load",
    ): ChapterContent {
        val toc = toc
        val chapter = toc.chapters.getOrNull(index) ?: error("章节不存在: $index")
        val url = chapter.url ?: error("章节缺少地址")
        // 缓存以章节 URL 为 key：目录变动后序号会错位，按序号读会读出别的章节。
        // 读盘（含 MD5 计算）切到 IO：阅读器在主线程调用，翻章时别拿它掉帧。
        val cacheStarted = timing?.let { TimeSource.Monotonic.markNow() }
        val epoch = cacheEpoch()
        var incompatible = false
        var readFailed = false
        val cached = try {
            withContext(Dispatchers.IO) { cache.readEntry(bookId, url) { incompatible = true } }
        } catch (_: IOException) {
            readFailed = true
            null
        } finally {
            if (cacheStarted != null) timing.cacheReadMs = cacheStarted.elapsedNow().inWholeMilliseconds
        }
        if (cached != null) {
            timing?.cacheState = if (cached.withImages) "hit" else "text_only_hit"
            return cached.content
        }
        timing?.cacheState = when {
            readFailed -> "read_failed"
            incompatible -> "incompatible"
            else -> "miss"
        }
        val fetchWaitStarted = timing?.let { TimeSource.Monotonic.markNow() }
        return try {
            val fetched = loads.run(url to epoch) {
                val fetchStarted = TimeSource.Monotonic.markNow()
                // 共享的是本次抓取的结果和耗时，每个等待方再原样抛出异常。取消不转成失败。
                val content = try {
                    fetchChapter(index, chapter, url, toc.urls, operation, loadId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@run FetchedChapter(Result.failure(e), fetchStarted.elapsedNow().inWholeMilliseconds)
                }
                val fetchMs = fetchStarted.elapsedNow().inWholeMilliseconds
                val writeStarted = TimeSource.Monotonic.markNow()
                // 章节已经抓到，空间不足等缓存写入错误不应触发换源。显式下载和刷新仍报告写入失败。
                val status = try {
                    store(url, content, epoch)
                } catch (_: IOException) {
                    WriteStatus.IO_ERROR
                } catch (_: android.database.sqlite.SQLiteException) {
                    WriteStatus.DB_ERROR
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@run FetchedChapter(Result.failure(e), fetchMs,
                        writeStarted.elapsedNow().inWholeMilliseconds, WriteStatus.FAILED)
                }
                FetchedChapter(Result.success(content), fetchMs, writeStarted.elapsedNow().inWholeMilliseconds, status)
            }
            if (timing != null) {
                timing.fetchMs = fetched.fetchMs
                timing.cacheWriteMs = fetched.cacheWriteMs
                timing.cacheWritten = fetched.writeStatus?.let { it == WriteStatus.WRITTEN }
                timing.writeStatus = fetched.writeStatus?.name?.lowercase()
            }
            fetched.chapter.getOrThrow()
        } finally {
            if (fetchWaitStarted != null) timing.fetchWaitMs = fetchWaitStarted.elapsedNow().inWholeMilliseconds
        }
    }

    internal suspend fun upgradeTextOnlyChapter(index: Int, onStage: (String) -> Unit): String {
        val toc = toc
        val chapter = toc.chapters.getOrNull(index) ?: return "not_needed"
        val url = chapter.url ?: return "not_needed"
        val epoch = cacheEpoch()
        if (cacheWritesHeld) return "deferred"
        when (withContext(Dispatchers.IO) { cache.claimTextOnlyUpgrade(bookId, url, epoch) }) {
            ChapterContentCache.UpgradeClaim.NOT_NEEDED -> return "not_needed"
            ChapterContentCache.UpgradeClaim.DEFERRED -> return "deferred"
            ChapterContentCache.UpgradeClaim.CLAIMED -> Unit
        }
        onStage("fetch")
        val content = fetchChapter(index, chapter, url, toc.urls, "cache_upgrade")
        onStage("write")
        return if (store(url, content, epoch, onlyTextOnly = true) == WriteStatus.WRITTEN) "ready" else "discarded"
    }

    override suspend fun prefetchChapter(index: Int) {
        val toc = toc
        val chapter = toc.chapters.getOrNull(index) ?: return
        val url = chapter.url ?: return
        val epoch = cacheEpoch()
        // 只问「有没有」，别 read：命中时整章读进来解析一遍再扔掉，每到章首章尾都要这样过几章（见 hasCurrent）
        if (withContext(Dispatchers.IO) { cache.hasCurrent(bookId, url) }) return
        // 预取禁止 JS 渲染：WebView 只能在主线程跑，翻页/卷页跟手会被 Chromium 抢走。
        // 静态抓不到就放弃，等用户真翻到这一章再走 loadChapter 的渲染回退。
        val remote = engine.getContent(
            rule, url, toc.urls,
            chapterVariable = chapter.variable,
            allowJsRender = false,
            chapterTitle = chapter.title.orEmpty(),
            chapterIndex = index,
            bookUrl = bookUrl,
            bookTitle = bookTitle,
            variables = bookVariables,
        )
        store(url, remote.forReader(index, "prefetch"), epoch)
    }

    /**
     * 落盘 + 在目录里标「已缓存」。
     *
     * 标记按章节 URL 认行，而不是信传进来的序号：抓一章要好几秒，这期间后台追更可能已经整本换过目录 ——
     * 旧序号上躺着的是另一章，打错了标记，目录里没缓存的章亮着、缓存了的反倒灭着。
     * 一条按 URL 的 UPDATE 搞定：先查后改的两步之间目录照样可能被换掉。
     */
    private suspend fun store(
        url: String,
        content: ChapterContent,
        epoch: Long,
        onlyTextOnly: Boolean = false,
    ): WriteStatus {
        if (cacheWritesHeld) return WriteStatus.HELD
        return withContext(Dispatchers.IO) {
            ensureActive()
            if (cacheWritesHeld) return@withContext WriteStatus.HELD
            if (!cache.writeIfEpoch(bookId, url, content, epoch, onlyTextOnly)) {
                return@withContext if (cacheEpoch() != epoch) WriteStatus.INVALIDATED else WriteStatus.ALREADY_UPDATED
            }
            // 文件写入后可能已经被清理；不要给旧请求打新目录的缓存标记。
            if (cacheEpoch() == epoch) {
                chapterDao.markCachedByUrl(bookId, url, true)
                if (cacheEpoch() != epoch) {
                    chapterDao.markCachedByUrl(bookId, url, cache.hasCurrent(bookId, url))
                }
            }
            WriteStatus.WRITTEN
        }
    }

    /** 同一张图同时只取一次：本章排版、邻章预载、看大图可能一起要它 */
    private val imageLoads = SingleFlight<Pair<String, Long>, ImageRead>(Dispatchers.IO)

    internal class ImageRead(val bytes: ByteArray, val writeEpoch: Long? = null) {
        // 正文和大图共享下载，各自解码。只有首个成功的调用方负责写盘。
        val writeClaimed = AtomicBoolean()
    }

    /**
     * 正文插图：先看缓存（离线也看得到读过的图），没有再经引擎取 —— 带上来源的请求头、防盗链时补 Referer、
     * 私网防护和超时都和正文同一套（地址同样出自书源规则，不可信），见 [BookSourceEngine.getImage]。
     * 直接取字节的调用方先验证图片。阅读页使用 [readImage]，等实际解码成功后才写盘。
     */
    override suspend fun loadImage(resourceId: String): ByteArray? = try {
        withContext(Dispatchers.IO) {
            val image = readImage(resourceId)
            if (!cache.acceptsImage(image.bytes)) return@withContext null
            cacheDecodedImage(resourceId, image)
            image.bytes
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** 手动重试跳过旧磁盘副本。仍然合并同代的在途下载，不会与普通读取共享一次磁盘命中。 */
    internal suspend fun readImage(resourceId: String, bypassCache: Boolean = false): ImageRead =
        withContext(Dispatchers.IO) {
            val epoch = cacheEpoch()
            if (!bypassCache) {
                cache.readImage(bookId, resourceId)?.let { return@withContext ImageRead(it) }
            }
            imageLoads.run(resourceId to epoch) {
                val writeEpoch = epoch.takeUnless { cacheWritesHeld }
                ImageRead(engine.getImage(rule, resourceId), writeEpoch)
            }
        }

    internal suspend fun cacheDecodedImage(resourceId: String, image: ImageRead) {
        val epoch = image.writeEpoch ?: return
        withContext(Dispatchers.IO) {
            if (cacheWritesHeld || !image.writeClaimed.compareAndSet(false, true)) return@withContext
            try {
                cache.writeImageIfEpoch(bookId, resourceId, image.bytes, epoch)
            } catch (_: IOException) {
                // 缓存写入失败不影响本次已经解码的图片。
            }
        }
    }
}
