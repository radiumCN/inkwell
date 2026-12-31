package com.radium.inkwell.data.repo

import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX
import com.radium.inkwell.core.source.RemoteBookDetail
import com.radium.inkwell.core.source.RemoteChapter
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.core.source.SourceVariables
import com.radium.inkwell.core.source.SourceTocLimits
import com.radium.inkwell.core.source.SourceValidationLimits
import com.radium.inkwell.core.source.bookNameAndAuthor
import androidx.room3.withWriteTransaction
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.dao.BookDao
import com.radium.inkwell.data.db.dao.ChapterDao
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ChapterEntity
import com.radium.inkwell.data.db.entity.hasSameReadingSource
import com.radium.inkwell.core.util.htmlToPlainText
import com.radium.inkwell.core.util.toHex
import com.radium.inkwell.core.webdav.NativeReadingAnchor
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable

/** 网络书：加书架、刷新目录、换源 */
class NetBookRepository(
    private val db: InkwellDb,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val engine: BookSourceEngine,
    private val cache: ChapterContentCache,
    private val readHealth: SourceReadHealth,
    private val readNativeAnchor: suspend (BookEntity) -> NativeReadingAnchor? = { null },
) {

    /** 详情 + 目录。加书架/换源/预览页/书源测试全都走这里，避免各写一份兜底逻辑写出分歧 */
    suspend fun fetchDetailAndToc(
        rule: BookSourceRule,
        bookUrl: String,
        /**
         * 搜索结果带来的变量（[SearchResult.variables]）：手上有那条搜索结果就交进来。接口源常在搜索那步
         * java.put 下签名用的请求头，详情、目录地址再 java.get 拼上 —— 不交，后面每一步都少了请求头
         */
        variables: Map<String, String> = emptyMap(),
        trackReadHealth: Boolean = true,
        /** 批量校验使用较小的目录和响应预算，正常阅读保持完整目录行为。 */
        validation: Boolean = false,
        /** 详情页拿到了、开始取目录时调一下。书源校验靠它分清坏在详情页还是目录 */
        onDetailFetched: () -> Unit = {},
    ): Pair<RemoteBookDetail, List<RemoteChapter>> {
        val tocLimits: SourceTocLimits? = SourceValidationLimits.toc.takeIf { validation }
        if (rule.nativeRevision != null) {
            var stage = ReadStage.DETAIL
            suspend fun load() = engine.getNativeDetailAndToc(
                rule,
                bookUrl,
                onDetailFetched = {
                    if (trackReadHealth) readHealth.record(rule, ReadStage.DETAIL, true)
                    stage = ReadStage.TOC
                    onDetailFetched()
                },
                tocLimits = tocLimits,
            )
            return if (trackReadHealth) {
                readHealth.measure(rule, { stage }, usable = { it.second.isNotEmpty() }) { load() }
            } else load()
        }
        suspend fun detail() = engine.getDetail(rule, bookUrl, variables)
        val detail = if (trackReadHealth) readHealth.measure(rule, ReadStage.DETAIL) { detail() } else detail()
        onDetailFetched()
        suspend fun toc() = engine.getToc(
            rule, detail.tocUrl.ifBlank { bookUrl },
            bookUrl = bookUrl, bookTitle = detail.title, bookAuthor = detail.author.orEmpty(),
            // 详情页 @put 下的书号之类，目录接口地址要拼它（Legado 挂在 Book 上的那张变量表）
            variables = detail.variables,
            tocLimits = tocLimits,
        )
        val toc = if (trackReadHealth) {
            readHealth.measure(rule, ReadStage.TOC, usable = List<RemoteChapter>::isNotEmpty) { toc() }
        } else toc()
        return detail to toc
    }

    fun recordReadTimeout(rule: BookSourceRule, stage: ReadStage) = readHealth.record(rule, stage, false)

    /** 搜索结果 → 详情 + 目录 → 入库，返回 bookId */
    suspend fun addToShelf(result: SearchResult, rule: BookSourceRule): Result<String> = try {
        val (detail, toc) = fetchDetailAndToc(rule, result.bookUrl, result.variables)
        Result.success(persist(rule.id, result.bookUrl, detail, toc, fallback = result, inShelf = true))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** 详情与目录已在预览页抓到时直接入库，避免重复请求 */
    suspend fun addToShelf(
        sourceId: String,
        bookUrl: String,
        detail: RemoteBookDetail,
        toc: List<RemoteChapter>,
        fallback: SearchResult? = null,
        /**
         * true = 用户点了「加入书架」；false = 预览直读，落库供阅读器翻页，但不出现在书架上。
         * 退出阅读时再问要不要留下。已在架的书不会被降成试读。
         */
        inShelf: Boolean = true,
    ): Result<String> = try {
        Result.success(persist(sourceId, bookUrl, detail, toc, fallback, inShelf))
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** 该书是否已在书架；在则返回 bookId */
    suspend fun shelfBookId(sourceId: String, bookUrl: String): String? =
        netBookId(sourceId, bookUrl).takeIf { bookDao.getById(it) != null }

    /** 从指定章节开始读：预览页点目录用 */
    /**
     * 预览页点了第 [chapterIndex] 章。书架上的那本可能是别的书源（甚至本地书）加的，
     * 预览目录的序号在它那里不通用：直接写序号会打开错的章，超出它的目录时进书即报错。
     * 所以按标题在那本书自己的目录里找回对应章；对不上就不动原进度。
     */
    suspend fun setReadPosition(bookId: String, chapterIndex: Int, chapterTitle: String) {
        val readAt = ProgressWriteOrder.next(bookId)
        val chapters = chapterDao.getByBook(bookId)
        val index = chapters.firstOrNull { it.index == chapterIndex && it.title == chapterTitle }?.index
            ?: TitleMatch.alignChapter(
                chapterTitle, chapterIndex, chapters,
                titleOf = { it.title },
                indexOf = { it.index },
            )?.index
            ?: return
        if (!ProgressWriteOrder.isLatest(bookId, readAt)) return
        val persisted = bookDao.getById(bookId) ?: return
        if (!ProgressWriteOrder.isLatest(bookId, readAt)) return
        val effectiveReadAt = ProgressWriteOrder.after(bookId, readAt, persisted.readAt, System.currentTimeMillis())
        if (effectiveReadAt == Long.MIN_VALUE) return
        bookDao.updateProgress(bookId, index, 0, effectiveReadAt)
    }

    private suspend fun persist(
        sourceId: String,
        bookUrl: String,
        detail: RemoteBookDetail,
        toc: List<RemoteChapter>,
        fallback: SearchResult?,
        inShelf: Boolean,
    ): String {
        check(toc.isNotEmpty()) { "目录解析为空" }
        val bookId = netBookId(sourceId, bookUrl)
        // 书名作者以列表上的为准，详情页只补空缺：搜索 / 发现页认「已加入」按的是列表上那一对，见 bookNameAndAuthor
        val (title, author) = bookNameAndAuthor(detail, fallback)
        // 书行与目录一起落库：中途被杀不会留下「有书行没目录」的半成品
        withTocTransaction(bookId, toc) { existing, entities ->
            val now = System.currentTimeMillis()
            val flags = resolveShelfFlags(
                existingInShelf = existing?.inShelf,
                existingDeleted = existing?.deleted,
                requestedInShelf = inShelf,
            )
            val previous = existing?.takeUnless { it.deleted }
            val sameBinding = previous?.takeIf { it.sourceId == sourceId && it.bookUrl == bookUrl }
            // 换源保留原 id。移出后从最初的来源再点进来，id 相同，库里的来源却可能是另一个。
            // 仍在架的书只能经用户确认的 changeSource 改源，不能让迟到的搜索结果把它换回去。
            val rebind = previous != null && sameBinding == null
            check(previous?.inShelf != true || sameBinding != null) { "书架来源已更新，请重新确认来源" }
            val anchored = sameBinding?.takeIf { it.nativeChapterUrl != null }
            val (readIndex, readOffset) = anchored?.let { it.readChapterIndex to it.readCharOffset }
                ?: alignProgress(bookId, previous, toc)
            val pendingRepair = sameBinding != null && sameBinding.tocUrl == null && sourceId.startsWith(NATIVE_SOURCE_ID_PREFIX)
            bookDao.upsert(
                BookEntity(
                    id = bookId,
                    type = BookType.NET,
                    title = title,
                    author = author,
                    coverPath = detail.coverUrl ?: fallback?.coverUrl,
                    customCoverPath = previous?.customCoverPath,
                    customTitle = previous?.customTitle,
                    customAuthor = previous?.customAuthor,
                    rating = previous?.rating ?: 0,
                    intro = (detail.intro ?: fallback?.intro)?.htmlToPlainText(),
                    sourceId = sourceId,
                    bookUrl = bookUrl,
                    tocUrl = if (pendingRepair) null else detail.tocUrl.ifBlank { bookUrl },
                    latestChapterTitle = toc.lastOrNull()?.title,
                    totalChapters = toc.size,
                    readChapterIndex = readIndex,
                    readCharOffset = if (rebind) 0 else readOffset,
                    readAt = if (rebind) now else previous?.readAt ?: 0,
                    openedAt = previous?.openedAt ?: 0,
                    nativeChapterUrl = anchored?.nativeChapterUrl,
                    nativeTextHash = anchored?.nativeTextHash,
                    addedAt = existing?.addedAt ?: now,
                    // 只有换源、在架/墓碑状态真变了（新加、删过又加回来）才算一次用户修改、盖新时间戳。
                    // 已在架的书再从预览进一次也盖 now 的话，这一行就会带着本机的旧分组/隐藏
                    // 在 WebDAV 合并里赢过别的设备刚做的修改（合并按 updatedAt 做 LWW）。
                    updatedAt = existing
                        ?.takeIf { !rebind && it.inShelf == flags.inShelf && it.deleted == flags.deleted }
                        ?.updatedAt
                        ?: now,
                    // upsert 是**整行**替换：这里没列出来的列会被写回默认值。下面这些是用户
                    // 和追更攒下来的状态，跟「这本书从哪个源抓的」无关，重新入库必须原样带过来 ——
                    // 否则分组掉回未分组、隐藏的书自己冒回书架、红点被抹平。
                    // 兄弟方法 changeSource 用 fresh.copy 天然保住了它们，就这条路径漏了。
                    // 书号、请求头等变量只属于同一条未删除的来源绑定，不能从旧源或墓碑继承。
                    variable = SourceVariables.encode(detail.variables).ifEmpty { sameBinding?.variable.orEmpty() },
                    groupName = existing?.groupName ?: "",
                    hidden = existing?.hidden ?: false,
                    newChapterCount = existing?.newChapterCount ?: 0,
                    deleted = flags.deleted,
                    inShelf = flags.inShelf,
                    removedFromShelf = !flags.inShelf && (existing?.removedFromShelf == true),
                )
            )
            replaceToc(bookId, entities)
            if (rebind || existing?.deleted == true) TocCache.CLEAR else TocCache.KEEP
        }
        return bookId
    }

    /** 刷新目录（追更）。返回**新增的章节数**（0 = 已经是最新的） */
    suspend fun refreshToc(
        book: BookEntity,
        rule: BookSourceRule,
        syncedAnchor: NativeReadingAnchor? = null,
    ): Result<Int> = try {
        val detailUrl = book.bookUrl
        val repair = if ((rule.nativeRevision != null || book.pendingChapterTitle != null) && book.tocUrl == null) {
            detailUrl?.let { fetchDetailAndToc(rule, it) }
        } else null

        // 「阅读」备份即使有目录地址，也没带回详情规则 @put / java.put 的书级变量。
        // 首次取目录前补齐，空章名也表示待迁入。仅目录来源直接用备份地址。
        val restoringImport = book.pendingChapterTitle != null && book.tocUrl != null && rule.nativeRevision == null
        val importedDetail = if (restoringImport && rule.ruleBookInfo != null && !detailUrl.isNullOrBlank()) {
            optionalFetch { engine.getDetail(rule, detailUrl, SourceVariables.decode(book.variable)) }
        } else null
        suspend fun loadToc(url: String) = engine.getToc(
            rule, url,
            bookUrl = detailUrl.orEmpty(),
            bookTitle = book.title,
            bookAuthor = book.author.orEmpty(),
            variables = importedDetail?.variables ?: SourceVariables.decode(book.variable),
        )
        // 未命中目录规则时引擎会回填详情页本身。只有明确给出的新地址能取到目录时才替换备份地址。
        val newUrl = importedDetail?.tocUrl?.takeIf {
            !rule.ruleBookInfo?.tocUrl.isNullOrBlank() && it.isNotBlank() && it != detailUrl && it != book.tocUrl
        }
        val newToc = newUrl?.let { optionalFetch { loadToc(it) }?.takeIf(List<RemoteChapter>::isNotEmpty) }
        val toc = repair?.second ?: newToc ?: loadToc(book.tocUrl ?: detailUrl ?: error("缺少目录地址"))
        check(toc.isNotEmpty()) { "目录解析为空" }

        // 旧版 WebDAV 根本不带封面，同步下来的网络书 coverPath 一直是 null；
        // 下拉刷新只追目录、不抓详情，所以联网也永远补不回来。
        // 追更本来就要联网 —— 封面缺了就顺手拉一次详情补上，别逼用户重新加书架。
        // 详情失败不影响追更本身（封面可有可无，目录才是这次要的）。
        // 这一趟也是网络往返，所以必须放在下面「重读最新行」**之前** —— 放在之后，
        // 这几秒里用户删书/隐藏/改分组/读了几页，都会被随后的整行 copy 抹回去（删掉的书复活）。
        val detail = when {
            repair != null -> repair.first
            restoringImport -> importedDetail
            book.coverPath.isNullOrBlank() && !detailUrl.isNullOrBlank() -> optionalFetch { engine.getDetail(rule, detailUrl) }
            else -> null
        }
        // 逐章查缓存是文件 IO，算好了再进事务
        var added = 0
        withTocTransaction(book.id, toc, inspectCache = repair == null) { fresh, entities ->
            // 网络往返可能长达数分钟，其间用户可能已经进书读了几页、删了书、改了分组。
            // 用传入的旧快照整行 copy 会把这些变化抹掉 —— 所有网络都走完之后、在写事务里重读一次为准。
            // 这趟抓的是**快照那一刻的书源**的目录。书架追更是拿一份快照列表在后台慢慢跑的，
            // 这期间手动/自动换源、或 WebDAV 同步来别处的换源都可能先落了库：再把旧源的章节 URL、
            // 按旧目录对齐的进度写到新源的书行上，正文必然抓不出来 → 触发自动换源 → 又换一个源，来回乒乓。
            // 行没了（试读被丢弃）也一样：写下去就是一套没有书行的孤儿目录。
            // 身份变了就整趟作废，当成「没有新章节」—— 新源的目录由换源那条路径自己负责。
            // 已移出的书再次试读也会补目录。只挡住追更期间才发生的移出，不能吞掉本次试读的刷新。
            if (fresh == null || fresh.deleted || (fresh.removedFromShelf && !book.removedFromShelf) ||
                fresh.sourceId != book.sourceId || fresh.bookUrl != book.bookUrl || fresh.tocUrl != book.tocUrl
            ) {
                return@withTocTransaction TocCache.KEEP
            }
            if (rule.nativeRevision != null) {
                val latest = db.bookSourceDao().getById(rule.id)
                check(latest != null && !latest.deleted && BookSourceRule.fromJson(latest.json).toJson() == rule.toJson()) {
                    "来源规则已变化，请重新刷新目录"
                }
            }
            // 追更同样要对齐进度：站点在前面插入公告章/防盗章后目录整体后移，沿用旧序号会直接跳章
            // （从前只有换源做了对齐，追更没做）。对齐要读旧目录，必须在 replaceToc 之前
            // 旧版本的锚点在同步文件里。仅当重排将改变原位置时读取它，避免追更逐本解析备份。
            val originalPosition = fresh.readChapterIndex to fresh.readCharOffset
            val aligned = if (fresh.nativeChapterUrl != null) originalPosition
                else alignProgress(fresh.id, fresh, toc, preferUrl = repair != null)
            val legacyAnchor = if (fresh.nativeChapterUrl == null && rule.nativeRevision != null &&
                fresh.readAt > 0 && aligned != originalPosition) {
                syncedAnchor?.takeIf { fresh.readAt == book.readAt &&
                    fresh.readChapterIndex == book.readChapterIndex && fresh.readCharOffset == book.readCharOffset
                } ?: readNativeAnchor(fresh)
            } else null
            val (readIndex, readOffset) = if (legacyAnchor != null) originalPosition else aligned
            added = if (fresh.pendingChapterTitle != null) 0 else (toc.size - fresh.totalChapters).coerceAtLeast(0)
            val refreshed = fresh.copy(
                pendingChapterTitle = null,
                tocUrl = when {
                    repair != null -> repair.first.tocUrl.ifBlank { detailUrl.orEmpty() }
                    newToc != null -> newUrl
                    else -> fresh.tocUrl
                },
                variable = (repair?.first ?: importedDetail)?.let { SourceVariables.encode(it.variables) } ?: fresh.variable,
                totalChapters = toc.size,
                latestChapterTitle = toc.lastOrNull()?.title,
                readChapterIndex = readIndex,
                readCharOffset = readOffset,
                nativeChapterUrl = fresh.nativeChapterUrl ?: legacyAnchor?.chapterUrl,
                nativeTextHash = fresh.nativeTextHash ?: legacyAnchor?.textHash,
                coverPath = fresh.coverPath.takeUnless { it.isNullOrBlank() } ?: detail?.coverUrl ?: fresh.coverPath,
                intro = fresh.intro.takeUnless { it.isNullOrBlank() }
                    ?: detail?.intro?.htmlToPlainText()
                    ?: fresh.intro,
                // 累加而不是覆盖：连刷两次、第二次没新章，不该把第一次的 5 章抹成 0 ——
                // 红点记的是"自从你上次打开之后"，不是"自从上次刷新之后"
                newChapterCount = fresh.newChapterCount + added,
            )
            replaceToc(book.id, entities)
            // 一个字段都没变就别写库。否则书架的 observeAll 就整表重发一轮 ——
            // 下拉刷"没有新章节"时，全书架反复重组、转圈跟着掉帧。
            //
            // **不盖 updatedAt**。它是 WebDAV 合并书籍元数据（分组/隐藏/删除）的 LWW 裁决依据，
            // 而追更只是「站点上多了几章」，不是用户改了什么。从前这里盖了 now：另一台设备刚改过
            // 分组、还没同步上来，这台一追更，带着**旧分组**的这一行反而成了"更新的那一份"，
            // 同步时把对方的修改盖回去 —— 删掉的书复活、隐藏的书冒回书架。连载中的书几乎必踩。
            // 章数不靠它同步（合并取大），封面走「谁有算谁的」，都不需要这个时间戳背书。
            if (refreshed != fresh) bookDao.update(refreshed)
            // 只由通过绑定和规则校验的刷新清缓存。提交新目录前递增缓存代次，作废旧规则的在途写入。
            if (repair != null) TocCache.CLEAR else TocCache.KEEP
        }
        Result.success(added)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** 请求失败还有备用地址或可缺省字段，取消则立即结束整趟刷新。 */
    private suspend fun <T> optionalFetch(fetch: suspend () -> T): T? = try {
        fetch()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private enum class TocCache { KEEP, CLEAR }

    /** 先按 URL 读取缓存快照，再进 Room 事务。清缓存要等事务里核实最新来源，避免误删刚换好的来源。 */
    private suspend fun withTocTransaction(
        bookId: String,
        toc: List<RemoteChapter>,
        inspectCache: Boolean = true,
        write: suspend (BookEntity?, List<ChapterEntity>) -> TocCache,
    ): Unit = cache.maintenance.withLock {
        val entities = buildToc(bookId, toc, inspectCache)
        var previous: BookEntity? = null
        var detached: ChapterContentCache.Detached? = null
        try {
            db.withWriteTransaction<Unit> {
                previous = bookDao.getById(bookId)
                if (write(previous, entities) == TocCache.KEEP) return@withWriteTransaction
                // 同一站的不同规则可能返回完全相同的章节 URL，快照里的命中不能沿用。
                if (inspectCache && entities.any { it.isCached }) chapterDao.markAllUncached(bookId)
                withContext(Dispatchers.IO) { detached = cache.detach(bookId) }
            }
        } catch (failure: Exception) {
            // 取消可能发生在写事务已经提交后。只给仍是原绑定的书还原离线文件。
            val old = previous
            val retired = detached
            if (old != null && !old.deleted && retired != null) {
                try {
                    withContext(NonCancellable + Dispatchers.IO) {
                        db.withWriteTransaction {
                            val current = bookDao.getById(bookId)
                            // 更新进度、分组不影响绑定，不能因此丢失离线文件。
                            if (current != null && !current.deleted && current.hasSameReadingSource(old) &&
                                current.tocUrl == old.tocUrl && current.removedFromShelf == old.removedFromShelf
                            ) cache.restoreDetached(bookId, retired)
                        }
                    }
                } catch (rollback: Exception) {
                    failure.addSuppressed(rollback)
                }
            }
            throw failure
        }
        val trash = detached ?: return@withLock
        withContext(Dispatchers.IO) {
            trash.directory.deleteRecursively()
            try {
                cache.repaired(bookId)
            } catch (_: IOException) {
                // 目录与来源已经提交。残留标记由下次启动的 repairCacheFlags 处理。
            }
        }
    }

    private suspend fun buildToc(
        bookId: String,
        toc: List<RemoteChapter>,
        keepCache: Boolean = true,
    ): List<ChapterEntity> = withContext(Dispatchers.IO) {
        // 目录只列一次，别逐章 stat（见 ChapterContentCache.cachedChecker）
        val isCached = if (keepCache) {
            cache.purgeLegacy(bookId)
            cache.cachedChecker(bookId)
        } else {
            { _: String -> false }
        }
        toc.map {
            ChapterEntity(
                bookId, it.index, it.title,
                url = it.url,
                isCached = isCached(it.url),
                variable = it.variable,
            )
        }
    }

    /**
     * 换目录 = 先清后写，务必在事务里成对执行：中途被杀不能留下空目录或半套目录。
     *
     * 跟库里那份一模一样就不动：下拉追更绝大多数时候没有新章节，从前照样把几千行整本删掉重插 ——
     * 写一大片不说，章节表一失效，阅读页、详情页的目录流就各自把整本目录重查一遍。
     */
    private suspend fun replaceToc(bookId: String, entities: List<ChapterEntity>) {
        if (chapterDao.getByBook(bookId) == entities) return
        chapterDao.deleteByBook(bookId)
        chapterDao.upsertAll(entities)
    }

    /**
     * 目录换过之后重新定位阅读进度：按当前章节标题在新目录里找回它的新序号。
     * 标题能对上说明还是同一章，字符偏移仍然有效；对不上就只能按序号夹取，偏移已无意义。
     */
    private suspend fun alignProgress(
        bookId: String,
        book: BookEntity?,
        toc: List<RemoteChapter>,
        preferUrl: Boolean = false,
    ): Pair<Int, Int> {
        if (book == null) return 0 to 0
        val oldChapter = chapterDao.get(bookId, book.readChapterIndex)
        if (preferUrl && oldChapter?.url != null) {
            toc.firstOrNull { it.url == oldChapter.url }?.let { return it.index to book.readCharOffset }
        }
        // 本机没有这一章的目录行（同步来的书目录不进备份，或进度来自追更更快的另一台设备）：
        // 没有旧标题可比，也就没有「目录错位」的证据，偏移照旧信任；只有序号被夹取时才作废。
        val oldTitle = oldChapter?.title ?: book.pendingChapterTitle?.takeIf { it.isNotBlank() }
            ?: return book.readChapterIndex.coerceIn(0, toc.lastIndex).let { index ->
                index to if (index == book.readChapterIndex) book.readCharOffset else 0
            }
        val matched = TitleMatch.alignChapter(
            oldTitle, book.readChapterIndex, toc,
            titleOf = { it.title },
            indexOf = { it.index },
        )
        return if (matched != null) matched.index to book.readCharOffset
        else book.readChapterIndex.coerceIn(0, toc.lastIndex) to 0
    }

    /**
     * 换源：新源的搜索结果 → 详情+目录 → 按当前阅读章节标题相似度对齐进度 → 更新原书。
     * 旧正文缓存整目录删除。
     */
    suspend fun changeSource(
        book: BookEntity,
        newResult: SearchResult,
        newRule: BookSourceRule,
        /**
         * 精确还原进度，供「撤销自动换源」用。
         *
         * 常规换源靠 [alignProgress] 按章节标题对齐，且把字符偏移抹成 0（换了站，同一章的分段
         * 与字数都不同，偏移没有意义）。但撤销是**回到原来那个源**，偏移在那儿是有效的 ——
         * 走对齐反而会把用户读到的位置弄丢，撤销就成了另一次破坏。
         */
        restore: ReadAnchor? = null,
        /**
         * 按这个位置（旧目录里的章号）去对齐，而不是库里存的进度。供加载失败后换源用：
         * 用户是在**翻向**某一章时失败的，库里存的还是上一章 —— 按它对齐，换完源就被送回
         * 刚读完那章的开头。
         */
        alignFrom: ReadAnchor? = null,
        /** 自动换源已真实读取目标章，沿用同一次请求的详情变量和目录。 */
        verified: AutoSourceSwitcher.Probe? = null,
        /** 预览页手选的来源已加载过详情和目录，使用用户看到的那一份。 */
        preview: Pair<RemoteBookDetail, List<RemoteChapter>>? = null,
        /** 候选规则在拉取目录或等待提交时可能已被替换。撤销换源不依赖候选列表。 */
        candidateRevision: Long? = verified?.revision,
    ): Result<Unit> = try {
        val newNative = newRule.nativeRevision != null
        require((book.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true) == newNative) {
            "当前书籍不能跨原生与 Legado 来源换源"
        }
        val (detail, toc) = if (verified == null) {
            preview ?: fetchDetailAndToc(newRule, newResult.bookUrl, newResult.variables)
        } else {
            require(verified.rule === newRule && verified.result === newResult)
            readHealth.record(newRule, ReadStage.DETAIL, true)
            readHealth.record(newRule, ReadStage.TOC, true)
            readHealth.record(newRule, ReadStage.CONTENT, true)
            verified.detail to verified.toc
        }
        check(toc.isNotEmpty()) { "新来源目录为空" }

        withTocTransaction(book.id, toc, inspectCache = false) { fresh, entities ->
            // 网络往返期间用户可能已翻了很多页，进度早不是传入快照那一刻的了。在写事务里重读最新行，
            // 既让 alignProgress 按**当前**章节标题对齐（否则换源后跳回进书时的章节），
            // 也避免整行 copy 把 readAt/红点/分组等抹回旧值。从前是在清缓存、算目录**之前**读的 ——
            // 那两步是成千次文件 IO，期间落库的进度/同步照样会被盖掉。
            // 行没了（试读在这期间被丢弃）就别写：给不存在的书写一套目录只会留下孤儿行。
            checkNotNull(fresh) { "这本书已不在库里" }
            check(fresh.hasSameReadingSource(book) && fresh.deleted == book.deleted &&
                fresh.removedFromShelf == book.removedFromShelf) { "书架来源已更新，请重新确认来源" }
            if (preview != null) {
                check(fresh.inShelf && !fresh.deleted && fresh.hidden == book.hidden) { "书架已更新，请重新确认来源" }
            }
            if (candidateRevision != null) {
                val latest = db.bookSourceDao().getById(newRule.id)
                check(latest != null && latest.enabled && !latest.deleted && latest.updatedAt == candidateRevision) {
                    "来源已变更，请重新搜索"
                }
            }
            check((fresh.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true) == newNative)
            val (newIndex, newOffset) = restore
                ?.let { it.chapterIndex.coerceIn(0, toc.lastIndex) to it.charOffset }
                ?: alignProgress(
                    fresh.id,
                    alignFrom?.let { fresh.copy(readChapterIndex = it.chapterIndex, readCharOffset = it.charOffset) }
                        ?: fresh,
                    toc,
                ).let { it.first to 0 }
            replaceToc(book.id, entities)
            val now = System.currentTimeMillis()
            bookDao.update(
                fresh.copy(
                    sourceId = newRule.id,
                    bookUrl = newResult.bookUrl,
                    tocUrl = detail.tocUrl.ifBlank { newResult.bookUrl },
                    // 旧源的变量对新源毫无意义（书号都不是一套），整张换成新源详情页存下的
                    variable = SourceVariables.encode(detail.variables),
                    totalChapters = toc.size,
                    latestChapterTitle = toc.lastOrNull()?.title,
                    readChapterIndex = newIndex,
                    readCharOffset = newOffset,
                    pendingChapterTitle = null,
                    nativeChapterUrl = null,
                    nativeTextHash = null,
                    // 章号只在它所属的那个源里有意义：换源把进度换算进了新目录的坐标系，这本身就是一次
                    // 进度变动，readAt 必须跟着盖新。从前不盖：另一台设备同步时，书源按 updatedAt 取了这边的
                    // 新源，进度却因 readAt 打平留在它自己那份**旧源**的章号上 —— 新源前面多几章公告，
                    // 它就落后几章，还会把这个错位的进度再推回来。WebDAV 合并把「书源 + 进度」当成一个整体
                    // 按 readAt 裁决（见 BackupMerger.mergeBook），这里盖了新时间戳，换源才能连同进度一起赢。
                    readAt = now,
                    updatedAt = now,
                )
            )
            TocCache.CLEAR
        }
        Result.success(Unit)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    /** 阅读位置的真身：第几章 + 章内第几个字 */
    data class ReadAnchor(val chapterIndex: Int, val charOffset: Int)

}

internal fun netBookId(sourceId: String, bookUrl: String): String =
    MessageDigest.getInstance("MD5").digest("$sourceId|$bookUrl".toByteArray()).toHex()

/** 试读入库 vs 正式加架时，inShelf / deleted 怎么落。 */
data class ShelfFlags(val inShelf: Boolean, val deleted: Boolean)

/**
 * 决定落库后的在架/墓碑状态。
 *
 * - 显式加架：一定上架，并抹掉墓碑（用户又把它加回来了）。
 * - 预览直读：新书不上架；已在架的不降成试读；若行还是墓碑，保持墓碑且不上架
 *   （删过的书试读不该自己冒回书架，退出时再问）。
 */
fun resolveShelfFlags(
    existingInShelf: Boolean?,
    existingDeleted: Boolean?,
    requestedInShelf: Boolean,
): ShelfFlags {
    val inShelf = when {
        requestedInShelf -> true
        existingInShelf == null -> false
        existingDeleted == true -> false
        else -> existingInShelf
    }
    val deleted = if (inShelf) false else (existingDeleted ?: false)
    return ShelfFlags(inShelf, deleted)
}
