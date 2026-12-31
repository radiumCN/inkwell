package com.radium.inkwell.data.repo

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.core.model.asParagraph
import com.radium.inkwell.core.parser.html.isChapterCommentResource
import com.radium.inkwell.core.util.toHex
import com.radium.inkwell.data.db.dao.CacheChapter
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

internal const val TEXT_ONLY_UPGRADE_INTERVAL_MS = 10 * 60 * 1000L

/**
 * 网络书正文磁盘缓存。
 *
 * 以**章节 URL** 而非序号为 key：站点在前面插入章节（公告章、防盗章）后目录整体后移，
 * 若按序号存取，第 5 章会读出旧的第 5 章正文 —— 缓存必须跟着章节走，而不是跟着槽位走。
 *
 * 行格式：普通段落直接一行；`H<级别>:` 标题；`IMG:` 图片地址；`---` 分隔符。
 * 标题、分隔符、图必须原样存回：分页器对它们的处理和普通段落不同（标题另一套字号、
 * 分隔符和图各占 1 个字符偏移），丢掉会让「首次分页」与「读缓存后分页」的页边界和
 * charOffset 对不上，恢复阅读位置就会漂。
 *
 * 正文里的插图另存在书目录下的 `img/`（[readImage] / [writeImage]），按图片地址的 MD5 命名：
 * 跟着书一起清（换源、删书、清缓存），离线也看得到读过的图。
 */
class ChapterContentCache(
    private val root: File,
    /** 应用注入平台图片解码器，裸文件缓存仅判断非空。 */
    private val imageProbe: (InputStream) -> Boolean = { it.read() != -1 },
) {

    private val digest = ThreadLocal.withInitial { MessageDigest.getInstance("MD5") }

    /**
     * 「这本书的缓存被整本清过几次」。后台整本缓存（OfflineDownloader）抓一章要好几秒，这期间书可能换了源、
     * 被删了、被同步改了源 —— 这些路径最后都落到 [clear]。抓之前记下 [epoch]，写的时候用 [writeIfEpoch]：
     * 期间清过就不写，免得把旧源的正文写进新源的缓存（同站点两个规则的章节 URL 一模一样，写进去就成了「已缓存」）。
     * 比较与清除在同一把锁里：查完、还没写的那一刻被清，也写不进去。
     */
    private val epochLock = Any()
    // 目录快照到入库也要避开清理，防止追更把刚清掉的 isCached 写回来。
    internal val maintenance = kotlinx.coroutines.sync.Mutex()
    private val bookEpochs = HashMap<String, Int>()
    private var allEpoch = 0
    private data class UpgradeKey(val bookId: String, val chapterUrl: String, val epoch: Long)
    private val recentUpgrades = LinkedHashMap<UpgradeKey, Long>()
    internal enum class UpgradeClaim { CLAIMED, NOT_NEEDED, DEFERRED }

    /** 后台补图在多个阅读会话之间共用退避，只有仍在磁盘上的旧文字缓存才需要升级。 */
    internal fun claimTextOnlyUpgrade(
        bookId: String,
        chapterUrl: String,
        epoch: Long,
        nowMs: Long = System.nanoTime() / 1_000_000,
    ): UpgradeClaim = synchronized(epochLock) {
        if (epoch(bookId) != epoch) return UpgradeClaim.DEFERRED
        if (!isTextOnly(bookId, chapterUrl)) return UpgradeClaim.NOT_NEEDED
        val key = UpgradeKey(bookId, chapterUrl, epoch)
        val last = recentUpgrades[key]
        if (last != null && nowMs - last < TEXT_ONLY_UPGRADE_INTERVAL_MS) return UpgradeClaim.DEFERRED
        recentUpgrades.remove(key)
        recentUpgrades[key] = nowMs
        if (recentUpgrades.size > MAX_RECENT_UPGRADES) {
            recentUpgrades.remove(recentUpgrades.keys.first())
        }
        UpgradeClaim.CLAIMED
    }

    private fun isTextOnly(bookId: String, chapterUrl: String): Boolean {
        val file = file(bookId, chapterUrl)
        return file.isFile && file.bufferedReader().use { it.readLine() } == TEXT_ONLY_VERSION
    }

    /** 每本书上次清理（[pruneBehindProgress]）的时刻，只记在进程里，见 [claimPrune] */
    private val lastPrunedAt = LinkedHashMap<String, Long>()

    /**
     * 这本书这会儿该不该清：同一本书 [PRUNE_INTERVAL_MS] 里只清一次，答应了就记下。
     *
     * 清理按「天」计龄（最短 7 天），几个小时里清第二遍删不掉什么新东西，却要把全书每章算一遍文件名摘要、
     * 进度之前每章 stat 一次 —— 几千章的书就是几千次系统调用。从前每次进书都来一遍。
     * 冷启动的全书架清理（BookRepository.sweepContentCache）也先问这里：刚清过的书紧接着打开，不再重来。
     * 只记在进程里：进程没了，冷启动那一轮本来就要整个书架过一遍。
     */
    fun claimPrune(bookId: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        synchronized(epochLock) {
            val last = lastPrunedAt[bookId]
            if (last != null && nowMs - last in 0 until PRUNE_INTERVAL_MS) return false
            lastPrunedAt.remove(bookId)
            lastPrunedAt[bookId] = nowMs
            if (lastPrunedAt.size > 512) lastPrunedAt.remove(lastPrunedAt.keys.first())
            return true
        }
    }

    /**
     * 书 id 拼进路径之前先过一道：id 不全是本机生成的 —— WebDAV 同步来的书行出自备份文件，
     * 谁能写备份谁就能填（明文 http 下还有中间人）。`../books` 这样的 id 原样拼进去，
     * [clear] 的 deleteRecursively 就删到缓存根之外（整个导入书目录）。
     *
     * 本机生成的 id 只有 UUID（本地书）和 MD5 hex（网络书），原样用，老缓存目录不用搬；
     * 其余一律换成 `_` + MD5 —— 照常能存能取，只是落不到 [root] 之外。
     */
    private fun bookDir(bookId: String): File =
        File(root, if (SAFE_ID.matches(bookId)) bookId else "_" + key(bookId))

    /**
     * 只拼路径，不建目录。从前这里走 `dir().apply { mkdirs() }`：has() / read() 每问一章都要 mkdirs 一次，
     * 追更逐章算 isCached 时还给没缓存过的书凭空建出空目录。目录只在 [write] 时建。
     */
    private fun file(bookId: String, chapterUrl: String): File =
        File(bookDir(bookId), key(chapterUrl) + ".txt")

    private fun key(chapterUrl: String): String {
        val md = checkNotNull(digest.get())
        md.reset()
        return md.digest(chapterUrl.toByteArray()).toHex()
    }

    // 仅新建的临时缓存允许自动回收。旧版本无法区分已完成的离线任务，按整书保护。
    private fun ensureBookDir(dir: File) {
        if (dir.mkdirs()) dir.resolve(TRANSIENT).createNewFile()
    }

    private fun File.hasPlan() = resolve(OFFLINE_PLAN_FILE).isFile || resolve(TEXT_PLAN_FILE).isFile

    internal fun isReclaimable(bookId: String): Boolean {
        val dir = bookDir(bookId)
        return dir.resolve(TRANSIENT).isFile && !dir.hasPlan()
    }

    fun has(bookId: String, chapterUrl: String): Boolean = file(bookId, chapterUrl).isFile

    /** 这本书有没有任何正文缓存。全书架清理先问这一句，没有就不必去读它几千行的目录 */
    fun hasAny(bookId: String): Boolean =
        bookDir(bookId).list()?.any { name ->
            name == IMAGE_DIR || name.endsWith(".txt")
        } == true

    internal fun readOfflinePlan(bookId: String, textOnly: Boolean = false): String? = synchronized(epochLock) {
        offlinePlanFile(bookId, textOnly).takeIf { it.isFile }?.readText()
    }

    internal fun writeOfflinePlan(bookId: String, plan: String, epoch: Long, textOnly: Boolean = false): Boolean =
        synchronized(epochLock) {
            if (epoch(bookId) != epoch) return false
            val target = offlinePlanFile(bookId, textOnly)
            val dir = checkNotNull(target.parentFile)
            ensureBookDir(dir)
            // 手动离线包含共享插图，按整本保护，任务完成后仍然保留。全文搜索只是临时任务。
            if (!textOnly) Files.deleteIfExists(dir.resolve(TRANSIENT).toPath())
            val temporary = File.createTempFile("offline-", ".part", dir)
            try {
                temporary.writeText(plan)
                Files.move(temporary.toPath(), target.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
            } finally {
                temporary.delete()
            }
            true
        }

    internal fun clearOfflinePlan(bookId: String, epoch: Long, textOnly: Boolean = false) {
        synchronized(epochLock) {
            if (epoch(bookId) == epoch) Files.deleteIfExists(offlinePlanFile(bookId, textOnly).toPath())
        }
    }

    private fun offlinePlanFile(bookId: String, textOnly: Boolean) =
        File(bookDir(bookId), if (textOnly) TEXT_PLAN_FILE else OFFLINE_PLAN_FILE)

    /**
     * 整本目录逐章问 [has] 的批量版：目录只列一次，之后每章算个 MD5 查集合。语义与 [has] 相同（文件在不在）。
     * 追更、加书架、换源都要给几千章各算一个 isCached —— 从前就是几千次文件 stat。
     */
    fun cachedChecker(bookId: String): (String) -> Boolean {
        val names = bookDir(bookId).list()?.toHashSet() ?: return { false }
        return { url -> (key(url) + ".txt") in names }
    }

    /**
     * 有缓存、且格式版本对得上（[read] 不会当它没缓存）。只读首行，不解析正文。
     *
     * 预取问「这章还要不要抓」用它。从前拿 [read] 来问：命中也是整章读进来、切行、建元素表再扔掉，
     * 每到章首章尾都要把后面几章这样过一遍。只看 [has] 又不够 —— 旧版本格式的文件在，
     * read 却当没缓存，预取就该照抓。
     */
    fun hasCurrent(bookId: String, chapterUrl: String): Boolean {
        val f = file(bookId, chapterUrl)
        if (!f.isFile) return false
        return runCatching { f.bufferedReader().use { it.readLine() }.isUsable() }
            .getOrDefault(false)
    }

    /** 读到的一章缓存。[withImages] = 这份解析收过图（v5 起）；v4 的是只有字的那一版，见 [TEXT_ONLY_VERSION] */
    class Entry(val content: ChapterContent, val withImages: Boolean, val lossless: Boolean)

    fun read(bookId: String, chapterUrl: String): ChapterContent? = readEntry(bookId, chapterUrl)?.content

    fun readEntry(bookId: String, chapterUrl: String, onIncompatible: (() -> Unit)? = null): Entry? {
        val f = file(bookId, chapterUrl)
        val reader = try {
            f.bufferedReader()
        } catch (_: java.io.FileNotFoundException) {
            return null
        }
        return reader.use { input ->
            // 版本对不上就当没缓存，逼它重抓一遍。
            // 这里存的是**解析结果**而不是原始 HTML —— 解析器修好了，磁盘上那份旧结果并不会
            // 跟着变好。没有这道校验的话，用户已经读过（也就是最想看到修复效果）的章节
            // 会永远停在旧解析上，升级完一看一模一样。见 [FORMAT_VERSION]。
            val version = input.readLine()
            if (!version.isUsable()) {
                onIncompatible?.invoke()
                return null
            }
            val richText = version.hasRichText()
            val elements = ArrayList<ContentElement>()
            while (true) {
                val line = input.readLine() ?: break
                val element = when {
                    richText && line.startsWith(RICH_PREFIX) -> {
                        val block = try {
                            Json.decodeFromString<CachedText>(line.removePrefix(RICH_PREFIX))
                        } catch (_: SerializationException) {
                            onIncompatible?.invoke()
                            return null
                        }
                        block.toContent()
                    }
                    // 转义过的普通段落：它本来长得像标记行（H1:/IMG:/---），存时加了前缀，这里先剥掉。
                    // 必须排在其它分支之前，否则又会被当成标记。
                    line.startsWith(ESCAPE) -> ContentElement.Paragraph(line.substring(ESCAPE.length))
                    line.isBlank() -> null
                    line == DIVIDER -> ContentElement.Divider
                    line.startsWith(IMG_PREFIX) -> line.substring(IMG_PREFIX.length).trim()
                        .takeIf { it.isNotEmpty() && !isChapterCommentResource(it) }
                        ?.let { ContentElement.Image(it) }
                    // 标题只认 `H<数字>:`。从前是「H 开头且含冒号」，会把 "He said: ..." 这类
                    // 英文段落误判成标题、冒号前整段丢失。
                    HEAD_REGEX.matchAt(line, 0) != null -> ContentElement.Heading(
                        level = line.getOrNull(HEAD_PREFIX.length)?.digitToIntOrNull() ?: 1,
                        text = line.substringAfter(':'),
                    )
                    else -> ContentElement.Paragraph(line)
                }
                if (element != null) elements.add(element)
            }
            // 只剩版本行的截断文件无法排版，交给读取方重新请求。纯图片章仍然有效。
            if (elements.isEmpty()) {
                onIncompatible?.invoke()
                return null
            }
            touch(f)
            Entry(ChapterContent(elements), withImages = version != TEXT_ONLY_VERSION, lossless = richText)
        }
    }

    /** 按小时续期，长时间驻留也能刷新。翻页和预读不再把每个路径留在堆上。 */
    private fun touch(file: File) {
        val now = System.currentTimeMillis()
        if (now - file.lastModified() !in 0 until TOUCH_INTERVAL_MS) file.setLastModified(now)
    }

    private fun String?.hasRichText(): Boolean = this == FORMAT_VERSION || this == RICH_TEXT_VERSION

    private fun String?.isUsable(): Boolean = hasRichText() || this == IMAGE_VERSION || this == TEXT_ONLY_VERSION

    // ---- 正文插图 ----

    private fun imageFile(bookId: String, imageUrl: String): File =
        File(File(bookDir(bookId), IMAGE_DIR), key(imageUrl))

    internal fun acceptsImage(bytes: ByteArray): Boolean = bytes.isNotEmpty() && imageProbe(bytes.inputStream())

    internal fun hasImage(bookId: String, imageUrl: String): Boolean {
        val file = imageFile(bookId, imageUrl)
        if (!file.isFile) return false
        return try {
            file.inputStream().use(imageProbe)
        } catch (_: java.io.IOException) {
            false
        }
    }

    /** 读过的插图。命中同样续命（自动清理按「多久没碰过」算，见 [pruneBehindProgress]） */
    fun readImage(bookId: String, imageUrl: String): ByteArray? {
        val f = imageFile(bookId, imageUrl)
        if (!f.isFile) return null
        val bytes = runCatching { f.readBytes() }.getOrNull() ?: return null
        // 旧版本可能把 HTTP 200 的错误页或接口 JSON 存进图片缓存。跳过坏副本且不续期。
        if (!acceptsImage(bytes)) return null
        touch(f)
        return bytes
    }

    /** 同正文：先写临时文件再改名，进程被杀不留半张图被当成有效缓存 */
    fun writeImage(bookId: String, imageUrl: String, bytes: ByteArray) {
        ensureBookDir(bookDir(bookId))
        val target = imageFile(bookId, imageUrl)
        target.parentFile?.mkdirs()
        val tmp = File.createTempFile("img", ".part", target.parentFile)
        try {
            tmp.writeBytes(bytes)
            try {
                Files.move(tmp.toPath(), target.toPath(), REPLACE_EXISTING, ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** 与正文共享失效代数，清完缓存后旧图片请求也不能把目录重新建出来。 */
    fun writeImageIfEpoch(bookId: String, imageUrl: String, bytes: ByteArray, epoch: Long): Boolean =
        synchronized(epochLock) {
            if (epoch(bookId) != epoch) return false
            writeImage(bookId, imageUrl, bytes)
            true
        }

    /** 段落文本恰好长得像标记行时要转义，否则读回会被误解析 */
    private fun escapeIfAmbiguous(text: String): String {
        val ambiguous = text == DIVIDER ||
            text.startsWith(IMG_PREFIX) ||
            text.startsWith(ESCAPE) ||
            HEAD_REGEX.matchAt(text, 0) != null
        return if (ambiguous) ESCAPE + text else text
    }

    private fun encodeElement(el: ContentElement): String =
        when (el) {
            is ContentElement.Paragraph -> if (el.inlineImages.isNotEmpty() || el.text.any { it == '\n' || it == '\r' }) {
                RICH_PREFIX + Json.encodeToString(CachedText(el.text, images = el.inlineImages.map(::CachedInlineImage)))
            } else escapeIfAmbiguous(el.text)
            is ContentElement.Heading -> if (el.text.any { it == '\n' || it == '\r' }) {
                RICH_PREFIX + Json.encodeToString(CachedText(el.text, level = el.level))
            } else "$HEAD_PREFIX${el.level}:${el.text}"
            is ContentElement.Image -> IMG_PREFIX + el.resourceId
            ContentElement.Divider -> DIVIDER
            // 本地书的块不进网络缓存，作为文本兜底。
            is ContentElement.Code -> RICH_PREFIX + Json.encodeToString(CachedText(el.text))
            is ContentElement.TableCell -> RICH_PREFIX + Json.encodeToString(CachedText(el.text))
            is ContentElement.ListItem, is ContentElement.Quote ->
                escapeIfAmbiguous((el.asParagraph() as ContentElement.Paragraph).text)
        }

    fun write(bookId: String, chapterUrl: String, content: ChapterContent) {
        // 先写临时文件再原子改名：进程被杀留下的半截文件不会被 has()/read() 当成有效缓存，
        // 两个协程（前台加载 + 后台预取）同抓同章时也是「整文件替换」，不会交错出半截内容。
        val target = file(bookId, chapterUrl)
        ensureBookDir(bookDir(bookId))
        val tmp = File.createTempFile("tmp", ".part", target.parentFile)
        try {
            tmp.bufferedWriter().use { out ->
                out.write(FORMAT_VERSION)
                out.write("\n")
                content.elements.forEachIndexed { index, element ->
                    if (index > 0) out.write("\n")
                    out.write(encodeElement(element))
                }
            }
            // 刷新失败时必须留住原文，不能先删目标再重试改名。
            try {
                java.nio.file.Files.move(tmp.toPath(), target.toPath(),
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    fun epoch(bookId: String): Long = synchronized(epochLock) {
        (allEpoch.toLong() shl 32) or (bookEpochs[bookId] ?: 0).toLong()
    }

    /** 自 [epoch] 那一刻起这本书的缓存没被清过才写；返回写没写 */
    fun writeIfEpoch(
        bookId: String,
        chapterUrl: String,
        content: ChapterContent,
        epoch: Long,
        onlyTextOnly: Boolean = false,
    ): Boolean =
        synchronized(epochLock) {
            if (epoch(bookId) != epoch) return false
            if (onlyTextOnly && !isTextOnly(bookId, chapterUrl)) return false
            write(bookId, chapterUrl, content)
            true
        }

    data class Usage(val books: Int = 0, val text: Long = 0, val images: Long = 0) {
        val bytes get() = text + images

        operator fun plus(other: Usage) = Usage(books + other.books, text + other.text, images + other.images)
    }

    internal data class Target(val bookId: String, val epoch: Long, val modified: Long, val temporary: Boolean)

    class Storage internal constructor(
        val temporary: Usage,
        val protected: Usage,
        val unfinished: Usage,
        internal val targets: List<Target>,
    ) {
        val total get() = temporary + protected + unfinished
    }

    internal fun storage(bookIds: List<String>): Storage {
        var temporary = Usage()
        var protected = Usage()
        var unfinished = Usage()
        val targets = mutableListOf<Target>()
        for (id in bookIds) {
            val dir = bookDir(id)
            if (!dir.isDirectory) continue
            val target = synchronized(epochLock) {
                if (dir.hasPlan()) null
                else Target(id, epoch(id), dir.lastModified(), dir.resolve(TRANSIENT).isFile)
            }
            val text = dir.listFiles()?.sumOf { if (it.extension == "txt") it.length() else 0L } ?: 0L
            val images = dir.resolve(IMAGE_DIR).listFiles()?.sumOf { it.length() } ?: 0L
            if (text + images == 0L) continue
            val usage = Usage(1, text, images)
            if (target == null) unfinished += usage else {
                targets += target
                if (target.temporary) temporary += usage else protected += usage
            }
        }
        return Storage(temporary, protected, unfinished, targets)
    }

    // 标志独立于正文目录，进程在改名或 Room 写入前后中断均可重新核对。
    private fun pending(bookId: String) = root.resolve(PENDING + bookDir(bookId).name)

    internal fun needsRepair(bookId: String) = pending(bookId).isFile

    internal fun repaired(bookId: String) {
        Files.deleteIfExists(pending(bookId).toPath())
    }

    /** 改名与 epoch 一起生效。几千个文件的删除在锁外执行，不阻塞其它书的读写。 */
    internal fun clearStorage(expected: Target, includeProtected: Boolean, log: CacheCleanup? = null): Boolean {
        val bookId = expected.bookId
        val trash = synchronized(epochLock) {
            val dir = bookDir(bookId)
            val temporary = dir.resolve(TRANSIENT).isFile
            if (dir.hasPlan() || !includeProtected && dir.isDirectory && !temporary) {
                if (log != null) log.protected++
                return false
            }
            if (!dir.isDirectory || expected != Target(bookId, epoch(bookId), dir.lastModified(), temporary)) {
                if (log != null) log.changed++
                return false
            }
            detach(bookId)?.directory ?: return false
        }
        if (!trash.deleteRecursively()) {
            if (log != null) log.failed++
            throw java.io.IOException("缓存待下次清理")
        }
        return true
    }

    internal data class Detached(val directory: File, val epoch: Long)

    /** 换源提交时只挪走旧目录、作废在途写入；目录里的文件由调用方在写事务结束后清理。 */
    internal fun detach(bookId: String): Detached? = synchronized(epochLock) {
        val dir = bookDir(bookId)
        val trash = if (dir.isDirectory) {
            val target = root.resolve(TRASH + java.util.UUID.randomUUID())
            pending(bookId).createNewFile()
            Files.move(dir.toPath(), target.toPath(), ATOMIC_MOVE)
            target
        } else null
        // 第一章可能还没落盘，即使目录不存在，也不能接收之前发出的请求。
        invalidate(bookId)
        trash?.let { Detached(it, epoch(bookId)) }
    }

    /** 写事务回滚后，不能复活期间主动清掉的缓存，也不能覆盖另一轮请求新写的目录。 */
    internal fun restoreDetached(bookId: String, detached: Detached) = synchronized(epochLock) {
        val dir = bookDir(bookId)
        if (epoch(bookId) == detached.epoch && !dir.exists()) {
            Files.move(detached.directory.toPath(), dir.toPath(), ATOMIC_MOVE)
            invalidate(bookId)
        }
    }

    internal fun cleanTrash(log: CacheCleanup? = null) {
        root.listFiles()?.forEach {
            if (it.name.startsWith(TRASH) && it.isDirectory) {
                val deleted = it.deleteRecursively()
                if (log != null) {
                    if (deleted) log.directories++ else log.failed++
                }
            }
        }
    }

    fun clearAll() {
        synchronized(epochLock) {
            allEpoch++
            bookEpochs.clear()
            recentUpgrades.clear()
            lastPrunedAt.clear()
            root.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    private fun invalidate(bookId: String) {
        bookEpochs[bookId] = (bookEpochs[bookId] ?: 0) + 1
        recentUpgrades.keys.removeAll { it.bookId == bookId }
        lastPrunedAt.remove(bookId)
    }

    fun clear(bookId: String) = clear(bookId, null)

    internal fun clear(bookId: String, removal: ShelfRemoval?) {
        synchronized(epochLock) {
            invalidate(bookId)
            val dir = bookDir(bookId)
            if (removal != null && !dir.exists()) removal.file(null)
            else {
                val deleted = dir.deleteRecursively()
                removal?.file(deleted)
            }
        }
    }

    /** 删掉早先按序号命名的缓存（`0.txt`）：目录一变它们就名不副实，且再也不会被读到 */
    fun purgeLegacy(bookId: String) {
        bookDir(bookId).listFiles()
            ?.filter { it.nameWithoutExtension.toIntOrNull() != null }
            ?.forEach { it.delete() }
    }

    /**
     * 清掉「进度之前」且超过 [maxAgeMs] 未碰过的正文缓存。
     *
     * 当前章与其后（含预取）一律保留 —— 用户可能离线往后翻，或刚预取完还没用。
     * 只索引磁盘上实际过期的文件，避免稀疏目录按最大章号分配数组。
     * 同一 URL 对应多章时，保留当前章或之后仍使用的文件。
     */
    internal fun pruneBehindProgress(
        bookId: String,
        readChapterIndex: Int,
        chapters: List<CacheChapter>,
        maxAgeMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        log: CacheCleanup? = null,
    ): List<Int> {
        if (maxAgeMs <= 0L || !isReclaimable(bookId)) return emptyList()
        val cutoff = nowMs - maxAgeMs
        val dir = bookDir(bookId)
        val expired = HashMap<String, Int>()
        dir.listFiles()?.forEach { file ->
            if (file.extension == "txt" && file.lastModified() <= cutoff) expired[file.nameWithoutExtension] = -1
        }
        for (chapter in chapters) {
            if (expired.isEmpty()) break
            val url = chapter.url?.takeIf { it.isNotBlank() } ?: continue
            val name = key(url)
            val previous = expired[name] ?: continue
            if (chapter.index >= readChapterIndex) expired.remove(name)
            else expired[name] = maxOf(previous, chapter.index)
        }
        val pruned = ArrayList<Int>()
        for ((name, index) in expired) {
            synchronized(epochLock) {
                if (!isReclaimable(bookId)) return pruned.sorted()
                val file = dir.resolve("$name.txt")
                if (file.isFile && file.lastModified() <= cutoff) {
                    if (index >= 0 && pruned.isEmpty()) pending(bookId).createNewFile()
                    val deleted = file.delete()
                    log?.deleted(deleted)
                    if (deleted && index >= 0) pruned.add(index)
                }
            }
        }
        dir.resolve(IMAGE_DIR).listFiles()?.forEach { file ->
            if (file.lastModified() <= cutoff) synchronized(epochLock) {
                if (!isReclaimable(bookId)) return pruned.sorted()
                if (file.isFile && file.lastModified() <= cutoff) file.delete().also { log?.deleted(it) }
            }
        }
        return pruned.sorted()
    }

    /** 已经不在库里的网络书，保留原有的删除宽限期。 */
    fun pruneOrphanBooks(
        liveBookIds: Collection<String>, graceMs: Long, nowMs: Long = System.currentTimeMillis(),
        onDeleteFailed: () -> Unit = {},
    ): Int {
        val live = liveBookIds.mapTo(HashSet()) { bookDir(it).name }
        val cutoff = nowMs - graceMs
        var removed = 0
        root.listFiles()?.forEach { dir ->
            if (!dir.isDirectory || dir.name in live || dir.hasPlan() || !dir.resolve(TRANSIENT).isFile) return@forEach
            // 目录自己的 mtime 只随增删文件变；里面最近碰过的那个文件才说明它还有没有人用
            val newest = dir.listFiles()?.maxOfOrNull { it.lastModified() } ?: dir.lastModified()
            if (newest <= cutoff) {
                if (dir.deleteRecursively()) removed++ else onDeleteFailed()
            }
        }
        return removed
    }

    private companion object {
        const val TRANSIENT = ".transient"
        const val PENDING = ".reconcile-"
        const val TRASH = ".trash-"
        const val TOUCH_INTERVAL_MS = 60 * 60 * 1000L
        const val OFFLINE_PLAN_FILE = "offline-plan.json"
        const val TEXT_PLAN_FILE = "text-search-plan.json"
        const val MAX_RECENT_UPGRADES = 256
        /** 同一本书两次清理之间至少隔多久，见 [claimPrune] */
        const val PRUNE_INTERVAL_MS = 12 * 60 * 60 * 1000L

        /**
         * 缓存格式 / 解析器版本。**任何会改变正文解析结果的改动都必须 +1。**
         *
         * 范围是**整条解析链**，不只是某一个类：书源规则求值（LegadoSelector 的 text/textNodes/
         * html 等提取器）、HtmlToElements 的切段、以及本文件的行格式 —— 任何一环改了输出，都得 +1。
         *
         * 缓存里躺的是解析好的段落，不是原始 HTML。不 +1 的话，用户**已经读过**的章节
         * （恰恰是最想看到修复效果的那些）会永远停在旧解析结果上，改了解析器也白改。
         *
         * v2：修好「靠原始换行分段的源整章挤成一坨」时才发现这件事 —— 当时没有版本号，
         * 用户升级后一看一模一样，因为坏结果早就缓存在磁盘上了。
         * v3：@textNodes 从前用 text()+trim() 取文本，换行被压成空格、段首全角缩进被剥掉，
         * 段落结构在规则求值阶段就没了。改动的是 LegadoSelector 而不是 HtmlToElements ——
         * 正是「范围是整条链」这句话要拦住的情况。
         * v4：HtmlToElements 不再把 img / image 收成正文元素（分页空框、滚动半页空白）。
         * v5：书的正文又收图了（阅读设置「正文显示图片」，见 HtmlToElements），`IMG:` 行读回成图。
         * v6：保留段内换行和行内图片位置。
         * v7：过滤章末的本章说图片接口。旧版保留了完整接口地址，读缓存时也能过滤，沿用 v6 的富文本格式。
         *
         * 用 [ESCAPE] 打头，保证撞不上任何正文：真以 ESCAPE 开头的段落会被
         * escapeIfAmbiguous 再加一层前缀。老缓存没有这一行，读时自然对不上、当没缓存。
         */
        const val FORMAT_VERSION = "\u0001V7"
        const val RICH_TEXT_VERSION = "\u0001V6"
        const val IMAGE_VERSION = "\u0001V5"
        const val RICH_PREFIX = "\u0001J"

        /**
         * v4 只有文字：v5 只是多收了图，字的解析和 v4 一模一样。
         * 阅读器先用这份缓存出字，开着「正文显示图片」时再单独尝试补全图片地址。
         */
        const val TEXT_ONLY_VERSION = "\u0001V4"

        /** 插图在书目录下的子目录 */
        const val IMAGE_DIR = "img"

        const val IMG_PREFIX = "IMG:"
        const val HEAD_PREFIX = "H"
        const val DIVIDER = "---"
        /** 转义前缀：正常正文里不会出现的控制字符，老缓存里也没有，兼容旧文件 */
        const val ESCAPE = "\u0001"
        /** 标题行：`H` + 一或多位数字 + `:` */
        val HEAD_REGEX = Regex("H\\d+:")
        /** 能直接当目录名的书 id：本机生成的 UUID / MD5 hex 都落在这里面，不含 `.` 与路径分隔符 */
        val SAFE_ID = Regex("[A-Za-z0-9-]+")
    }
}

@Serializable
private data class CachedText(
    val text: String,
    val level: Int? = null,
    val images: List<CachedInlineImage> = emptyList(),
) {
    fun toContent(): ContentElement = level?.let { ContentElement.Heading(it, text) }
        ?: ContentElement.Paragraph(text, images.mapNotNull {
            if (isChapterCommentResource(it.url, it.alt)) null else it.toContent()
        })
}

@Serializable
private data class CachedInlineImage(
    val offset: Int,
    val url: String,
    val alt: String?,
    val spaceBefore: Boolean,
    val spaceAfter: Boolean,
) {
    constructor(value: InlineImage) : this(
        value.offset, value.image.resourceId, value.image.alt, value.spaceBefore, value.spaceAfter,
    )

    fun toContent() = InlineImage(offset, ContentElement.Image(url, alt), spaceBefore, spaceAfter)
}
