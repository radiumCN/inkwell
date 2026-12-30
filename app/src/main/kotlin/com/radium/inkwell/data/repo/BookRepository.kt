package com.radium.inkwell.data.repo

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.radium.inkwell.core.model.BookHandle
import com.radium.inkwell.core.model.BookParserRegistry
import com.radium.inkwell.core.parser.txt.TxtBookHandle
import com.radium.inkwell.core.parser.txt.TxtChapterSplitter
import com.radium.inkwell.core.util.htmlToPlainText
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.dao.BookDao
import com.radium.inkwell.data.db.dao.BookSourceHitDao
import com.radium.inkwell.data.db.dao.ChapterDao
import com.radium.inkwell.data.db.dao.ReplaceRuleDao
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.data.db.entity.ShelfGroups
import com.radium.inkwell.data.db.entity.hasSameReadingSource
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ChapterEntity
import com.radium.inkwell.data.db.entity.TocRow
import com.radium.inkwell.data.db.entity.closestWithSameUrl
import com.radium.inkwell.ui.bookshelf.DuplicateMerge
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.util.DiagnosticTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

class BookRepository(
    private val context: Context,
    private val db: InkwellDb,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val hitDao: BookSourceHitDao,
    private val replaceRuleDao: ReplaceRuleDao,
    private val parserRegistry: BookParserRegistry,
    private val cache: ChapterContentCache,
    private val updateRules: ReplaceRuleRepository? = null,
) {

    // 前台选文件与目录自动扫描可能同时导入，元数据去重与插入必须串行。
    private val localImportMutex = Mutex()
    private val seriesFiles = LocalSeriesFiles(context.filesDir, context.cacheDir)
    private val localRules by lazy { updateRules ?: ReplaceRuleRepository(replaceRuleDao) }
    internal val localUpdates by lazy {
        LocalBookUpdates(context, db, parserRegistry, this, localRules)
    }

    /** 与保存卷序、删除、补文件共用同一把锁，防止检查关联后又被新合订本引用。 */
    internal suspend fun replaceLocalBook(update: LocalBookUpdate, chapter: Int) = withContext(Dispatchers.IO) {
        val id = update.book.id
        val trace = DiagnosticTrace("reader.progress.replace", "check")
        trace["book"] = UsageLog.reference(id)
        trace["mapping"] = if (update.mappedChapter == null) "manual" else "automatic"
        trace["bookmarks"] = update.bookmarkCount
        trace["unresolved"] = update.unresolved
        trace["commit"] = "not_started"
        trace.record {
            localImportMutex.withLock {
                for (path in bookDao.localSeriesPaths()) {
                    check(seriesFiles.read(path).none { it.bookId == id }) {
                        "此书是合订本分卷，请先移除该卷或拆分合订本"
                    }
                }
                LocalRevisionSessions.replacing(id) { localUpdates.commit(update, chapter, trace) }
            }
        }
    }

    suspend fun migrateSeriesManifests() = withContext(Dispatchers.IO) { seriesFiles.migrateLegacy() }

    val books: Flow<List<BookEntity>> = bookDao.observeAll()
    internal val visibleAuthors: Flow<List<String>> = bookDao.observeVisibleAuthors()

    /**
     * chapter 表每被写一次（哪本书都算）就来一声，不带数据、也不查表；订阅时先来一声。
     *
     * 给阅读页盯目录用（ReaderViewModel.observeToc）：Room 的失效是按整张表的，订阅一条 `SELECT *` 目录流，
     * 预取每落一章、离线缓存每存一章，就把整本目录重读一遍。只听这一声，读不读、读多少由订阅方自己定
     */
    fun chapterTableChanges(): Flow<Unit> = db.invalidationTracker.createFlow("chapter").map { }

    suspend fun getBook(id: String): BookEntity? = bookDao.getById(id)

    /** 单本书的实时流。详情页追更后封面/章数/简介会变，订阅它 UI 才跟得上。 */
    fun observeBook(id: String): Flow<BookEntity?> = bookDao.observeById(id)

    suspend fun renameBook(id: String, name: String?) {
        val trimmed = name?.trim()
        require(trimmed == null || trimmed.isNotEmpty()) { "请输入显示书名" }
        check(bookDao.rename(id, trimmed) == 1) { "书籍已删除" }
    }

    /**
     * 更新显示书名与自定义作者。不改动原始 [BookEntity.title] / [BookEntity.author]，
     * 以保持本地查重、缺失文件找回与换源匹配稳定；更新 updatedAt 使自定义作者参与云端同步。
     */
    suspend fun updateBookInfo(id: String, customTitle: String?, customAuthor: String?) {
        val trimmedTitle = customTitle?.trim()
        require(trimmedTitle == null || trimmedTitle.isNotEmpty()) { "请输入显示书名" }
        val trimmedAuthor = customAuthor?.trim()?.ifEmpty { null }
        val now = System.currentTimeMillis()
        check(bookDao.updateBookInfo(id, trimmedTitle, trimmedAuthor, now) == 1) { "书籍已删除" }
    }

    /** 设置书籍评分（0 = 未评分，1..10 = 0.5..5.0 星），同步更新 updatedAt 参与云端合并。 */
    suspend fun setRating(id: String, rating: Int) {
        require(rating in 0..10) { "评分范围无效" }
        val now = System.currentTimeMillis()
        check(bookDao.setRating(id, rating, now) == 1) { "书籍已删除" }
    }

    suspend fun saveSourceCover(bookId: String, coverUrl: String) {
        val url = coverHttpUrl(coverUrl) ?: error("封面地址无效")
        saveCustomCover(bookId, url)
    }

    suspend fun saveLocalCover(bookId: String, uri: Uri) {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "本地图片地址无效" }
        saveCustomCover(bookId, uri)
    }

    suspend fun localCoverDisplayName(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.queryDisplayName(uri) }.getOrNull()?.takeIf(String::isNotBlank)
    }

    private suspend fun saveCustomCover(bookId: String, model: Any) = withContext(Dispatchers.IO) {
        val request = ImageRequest.Builder(context)
            .data(model)
            .size(1024)
            .allowHardware(false)
            .build()
        val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image
            ?: error("无法读取这张封面，请选择其他封面")
        val file = File.createTempFile("custom-cover-", ".png", coversDir())
        var saved = false
        try {
            file.outputStream().buffered().use {
                check(image.toBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)) { "无法保存封面图片" }
            }
            localImportMutex.withLock {
                withContext(NonCancellable) {
                    val previous = db.withWriteTransaction {
                        val fresh = bookDao.getById(bookId)?.takeUnless { it.deleted } ?: error("书籍已删除")
                        bookDao.update(fresh.copy(customCoverPath = file.absolutePath))
                        fresh.customCoverPath
                    }
                    saved = true
                    deleteCustomCover(previous)
                }
            }
        } finally {
            if (!saved) file.delete()
        }
        Unit
    }

    /**
     * 书架上与该「书名+作者」匹配的书 id。网络书按 (sourceId,bookUrl) 存，但同一本书跨书源
     * 合并靠 (书名,作者) —— 判断"已在书架"、以及直达已存在的那本，都得按这个键，否则换个
     * 代表书源就认不出是同一本，于是要么重复显示"加入"、要么再入库一份重复的。
     *
     * **必须排除墓碑和试读未上架**：删过的书行还在库里，若把它也
     * 认成"已在书架"，预览页会显示「已在书架」而书架上根本没有 —— 加不进去（被这里挡住）、
     * 点"读"打开的是那条墓碑（读得了但永远不回书架）。试读行同样不在架上，不能当成已加入。
     *
     * [includeHidden] = false：**隐藏的书也当作不在架上**。隐藏区上了锁时搜索/预览走这条 ——
     * 认成「已在书架」等于当着旁人说「这本我藏着」，点「开始阅读」还会不经验证直接把它打开。
     * 默认 true 保持原语义：没上锁时隐藏只是把书从列表里收起来，它仍然在架上。
     */
    suspend fun shelfBookIdByKey(title: String, author: String?, includeHidden: Boolean = true): String? {
        val key = bookKey(title, author)
        return bookDao.findShelfBookId(key.first, key.second, includeHidden, BOOK_KEY_WHITESPACE)
    }

    /**
     * 书架上与该「书名+作者」匹配的**本地书** id。
     *
     * 只认本地：同名网络书不挡导入 —— 用户完全可能先从书源加过一本，再导一份本地备份。
     * 墓碑同样排除（见 [shelfBookIdByKey]）。
     */
    suspend fun shelfLocalBookIdByKey(title: String, author: String?): String? =
        shelfLocalBookByKey(title, author)?.id

    private suspend fun localBooksByKey(
        title: String, author: String?, includeRemoved: Boolean = false, includeTxt: Boolean = false,
    ): List<BookEntity> {
        val key = bookKey(title, author)
        return bookDao.findLocalBooks(key.first, key.second, includeRemoved, BOOK_KEY_WHITESPACE, includeTxt)
            .filter { it.type != BookType.LOCAL_SERIES }
    }

    /**
     * 同 [shelfLocalBookIdByKey]，有本机文件的那本优先 —— 同名的既有真书、又有同步来的占位时，
     * 导入该撞上真书（跳过），而不是去补那条占位。
     */
    private suspend fun shelfLocalBookByKey(title: String, author: String?, includeRemoved: Boolean = false): BookEntity? {
        val matches = localBooksByKey(title, author, includeRemoved)
        return matches.firstOrNull { it.inShelf && it.hasLocalFile() }
            ?: matches.firstOrNull { it.inShelf }
            ?: matches.firstOrNull { it.hasLocalFile() } ?: matches.firstOrNull()
    }

    suspend fun needsLocalFile(book: BookEntity): Boolean =
        withContext(Dispatchers.IO) {
            book.type != BookType.NET && book.type != BookType.LOCAL_SERIES && !book.hasLocalFile()
        }

    private fun booksDir(): File = File(context.filesDir, "books").apply { mkdirs() }

    private fun coversDir(): File = File(context.filesDir, "covers").apply { mkdirs() }

    /**
     * SAF 导入：复制到私有目录 → 解析元数据与目录 → 入库。
     *
     * 同一本本地书（书名+作者）已在书架则跳过，不另建副本 —— 以前每次导入都 new UUID，
     * 同一文件选两遍书架上就会出现两本一模一样的。
     */
    suspend fun importLocalBook(
        uri: Uri,
        initialGroup: String? = null,
        selectedDisplayName: String? = null,
        checkUpdates: Boolean = false,
        folder: String = "",
    ): Result<LocalImportResult> = withContext(Dispatchers.IO) {
        val attempt = ImportAttempt(ImportMethod.EXTERNAL)
        try {
            val entry = if (selectedDisplayName == null) context.contentResolver.importEntry(uri).copy(folder = folder)
                else FolderBook(uri, selectedDisplayName, folder, 0, FolderBooks.formatOf(selectedDisplayName).orEmpty())
            Result.success(importDocument(entry, initialGroup, checkUpdates, attempt))
        } catch (e: CancellationException) {
            // 用户离开导入页 —— 这是取消，不是「导入失败」
            throw e
        } catch (e: Exception) {
            attempt.failure(e).log()
            Result.failure(e)
        }
    }

    internal suspend fun importDocument(
        entry: FolderBook, initialGroup: String?, checkUpdates: Boolean, attempt: ImportAttempt,
    ): LocalImportResult {
        attempt.format = FolderBooks.formatOf(entry.name) ?: throw ImportException(ImportProblem.FORMAT_MISMATCH)
        val review = if (checkUpdates) UpdateFile(entry.uri, entry.name, entry.folder) else null
        return importUri(entry.uri, entry.name, initialGroup, review = review, attempt = attempt, size = entry.size)
    }

    internal suspend fun importShelfFile(item: ShelfImportItem): LocalImportResult {
        val file = checkNotNull(item.file)
        return importUri(file.uri, file.name, migration = item)
    }

    private suspend fun importUri(
        uri: Uri, displayName: String, initialGroup: String? = null, migration: ShelfImportItem? = null,
        review: UpdateFile? = null,
        attempt: ImportAttempt? = null, size: Long = 0L,
    ) = importCopy(displayName, initialGroup, migration, review, attempt) { dest ->
        // 提供方重启时可能返回 null，云端文件尚未就绪时可能只读到前半段。重新打开一次，
        // 每次都截断临时副本，避免把半本 TXT 当成成功，或让 EPUB 解析器误报压缩包损坏。
        var expected = size
        repeat(2) { index ->
            attempt?.stage = ImportStage.OPEN
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                attempt?.stage = ImportStage.COPY
                dest.outputStream().use { input.copyTo(it) }
            }
            if (copied != null && copied >= expected && (copied > 0 || index == 1)) return@importCopy
            if (index == 1) throw ImportException(
                if (copied == null) ImportProblem.READ_FAILED else ImportProblem.INCOMPLETE_COPY,
            )
            attempt?.reopenCount = 1
            delay(200)
            // 选择文件至确认导入之间，用户可能换成了更短的新版本。
            if (copied != null) context.contentResolver.importEntry(uri).size.takeIf { it > 0 }?.let { expected = it }
        }
    }

    /**
     * 从已有文件导入（Baseline Profile 夹具、测试用）。走和 SAF 导入同一套解析/去重。
     */
    suspend fun importLocalFile(file: File, displayName: String = file.name): Result<LocalImportResult> =
        withContext(Dispatchers.IO) {
            try {
                Result.success(importCopy(displayName) { dest -> file.copyTo(dest, overwrite = true) })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    /**
     * 复制进私有目录 → 解析 → 入库。中途任何一步失败（含取消）都回滚这次复制出来的书文件和封面 ——
     * 从前复制失败留半截文件、封面在哪条失败路径上都没删过，books/ covers/ 里越攒越多没人认领的文件。
     */
    private suspend fun importCopy(
        displayName: String,
        initialGroup: String? = null,
        migration: ShelfImportItem? = null,
        review: UpdateFile? = null,
        attempt: ImportAttempt? = null,
        copy: suspend (File) -> Unit,
    ): LocalImportResult = localImportMutex.withLock {
        val bookId = UUID.randomUUID().toString()
        val ext = displayName.substringAfterLast('.', "txt").lowercase()
        val dest = File(booksDir(), "$bookId.$ext")
        try {
            copy(dest)
            insertCopiedLocal(dest, displayName, bookId, ext, initialGroup, migration = migration, review = review, attempt = attempt)
        } catch (e: Exception) {
            // 回滚本身要写库，取消之后的挂起调用会直接抛 —— 不顶住的话一样什么都没清
            withContext(NonCancellable) { rollbackImport(dest, bookId) }
            throw e
        }
    }

    private suspend fun rollbackImport(dest: File, bookId: String) {
        // 事务**提交之后**才被取消（写事务返回时会补查一次取消）：书行已经指向这个文件，这次导入其实成了。
        // 从前一律当失败回滚，删掉的是一本已经在书架上的书的文件 —— 留下一条点开就报错的幽灵书。
        if (bookDao.countByLocalPath(dest.absolutePath) > 0) return
        // 解析时（txt）已经按这个路径写过缓存：文件删了它就再也没人用，跟着清
        parserRegistry.evictCaches(dest)
        dest.delete()
        // 封面在入库事务之前就落了盘，失败了也得跟着删（补占位那条路径同样用新 id 起名）
        File(coversDir(), "$bookId.img").delete()
        // 这是**导入失败的回滚**，不是用户删书：这行从没成功存在过，
        // 必须真删。留墓碑会把一条凭空的「删除」同步给其它设备。
        bookDao.hardDelete(bookId)
        chapterDao.deleteByBook(bookId)
    }

    /** 只有没有任何本地位置的空占位才能直接恢复异版备份。 */
    internal suspend fun canRestoreOtherVersion(book: BookEntity): Boolean =
        book.readAt == 0L && book.readChapterIndex == 0 && book.readCharOffset == 0 &&
            !book.hasLocalFile() && bookDao.hasNoChaptersOrBookmarks(book.id)

    /** 老版本导入的原件可能没有指纹。只补本次核对过的那份，不能在哈希计算期间跨版本写入。 */
    internal suspend fun recordBackupHash(snapshot: BookEntity, hash: String) {
        db.withWriteTransaction {
            val book = bookDao.getById(snapshot.id)
            check(book != null && book.canBackUpFile() && book.hasSameReadingSource(snapshot) &&
                (book.localFileHash == null || book.localFileHash == hash)
            ) { "本机文件已变更，请重新打开备份列表" }
            if (book.localFileHash == null) bookDao.update(book.copy(localFileHash = hash))
        }
    }

    internal suspend fun restoreLocalBook(
        bookId: String,
        extension: String,
        expected: BookEntity? = null,
        receive: suspend (File) -> Unit,
    ): Unit = restoreLocalFile(bookId, extension, originalName = null, expected, receive)

    suspend fun recoverLocalBook(bookId: String, uri: Uri) {
        val file = context.contentResolver.resolveExternalFile(uri, mimeType = null)
        require(file is ExternalFile.Book) { "请选择 TXT、EPUB、MOBI、AZW 或 AZW3 书籍文件。" }
        val name = file.displayName
        val extension = name.substringAfterLast('.').lowercase()
        restoreLocalFile(bookId, extension, originalName = name) { part ->
            context.contentResolver.openInputStream(uri)?.use { input ->
                part.outputStream().use { output -> input.copyTo(output) }
            } ?: error("无法读取所选原文件")
        }
    }

    private suspend fun restoreLocalFile(
        bookId: String,
        extension: String,
        originalName: String?,
        expected: BookEntity? = null,
        receive: suspend (File) -> Unit,
    ): Unit = withContext(Dispatchers.IO) {
        val snapshot = checkNotNull(expected ?: bookDao.getById(bookId)) { "书架条目已变更，请同步书架后重试" }
        check(snapshot.id == bookId)
        val fileId = UUID.randomUUID().toString()
        val dest = File(booksDir(), "$fileId.$extension")
        // 先下进缓存目录、下完校验过了再挪进 books/：下到一半进程被杀，回滚那段根本轮不到跑，
        // 直接下进 books/ 的话就留下半截文件，库里没有它、也没人删。缓存目录里的残留系统会清
        val part = File.createTempFile("restore", ".part", context.cacheDir)
        try {
            receive(part)
            check(part.renameTo(dest)) { "无法写入书籍文件" }
            localImportMutex.withLock {
                insertCopiedLocal(dest, originalName ?: dest.name, fileId, extension, restore = snapshot, verifyMetadata = originalName != null)
            }
        } catch (e: Exception) {
            withContext(NonCancellable) {
                part.delete()
                if (bookDao.countByLocalPath(dest.absolutePath) == 0) {
                    parserRegistry.evictCaches(dest)
                    dest.delete()
                    File(coversDir(), "$fileId.img").delete()
                }
            }
            throw e
        }
    }

    private suspend fun insertCopiedLocal(
        dest: File,
        displayName: String,
        bookId: String,
        ext: String,
        initialGroup: String? = null,
        restore: BookEntity? = null,
        verifyMetadata: Boolean = false,
        migration: ShelfImportItem? = null,
        review: UpdateFile? = null,
        attempt: ImportAttempt? = null,
    ): LocalImportResult {
        attempt?.stage = ImportStage.PARSE
        val handle = if (restore != null) parserRegistry.openForReplacement(dest) else parserRegistry.open(dest)
        return handle.use { book ->
            val now = System.currentTimeMillis()
            val type = localBookTypeForExtension(ext) ?: BookType.LOCAL_TXT
            val title = localImportTitle(type, displayName, book)
            // TXT 不含作者元数据。仅在迁移已唯一匹配文件时沿用备份作者，仍须核对文件名中的书名。
            val expectedBookKey = migration?.book?.let { bookKey(it.title, it.author) }
            val author = book.metadata.author.orEmpty().ifBlank {
                if (type == BookType.LOCAL_TXT) expectedBookKey?.second.orEmpty() else ""
            }
            // 目录扫描只能匹配文件名。写入或按书名复用其他书籍前，先核对备份中的身份。
            require(expectedBookKey == null || bookKey(title, author) == expectedBookKey) {
                "书名或作者与备份不同，请检查所选文件"
            }
            var coverFile: File? = null
            val coverPath = book.metadata.cover?.let { cover ->
                attempt?.stage = ImportStage.COVER
                val f = File(coversDir(), "$bookId.img")
                f.writeBytes(cover.data)
                coverFile = f
                f.absolutePath
            }
            if (restore != null) {
                val restoreId = restore.id
                val hash = dest.sha256()
                val chapters = book.chapters.map { ChapterEntity(restoreId, it.index, it.title) }
                val restoredIntro = book.metadata.description?.htmlToPlainText()
                db.withWriteTransaction {
                    val existing = bookDao.getById(restoreId)
                    if (existing?.hidden == true && !verifyMetadata) throw HiddenBookFileException()
                    val eligible = if (verifyMetadata) existing?.isLocalOriginal() == true else existing?.canBackUpFile() == true
                    check(existing != null && eligible && existing.type == type && existing.hasSameReadingSource(restore) &&
                        existing.localFileHash == restore.localFileHash && existing.localFileUpdatedAt == restore.localFileUpdatedAt
                    ) {
                        "书架条目已变更，请同步书架后重试"
                    }
                    check(!existing.hasLocalFile()) { "本机已有原文件" }
                    // 下载时书架仍可同步，写入前再核对版本与本地记录。
                    if (verifyMetadata || existing.localFileHash == null) {
                        // 云端文件名只有 ID 与校验和，不能用缓存文件的随机文件名核对 TXT 书名。
                        val name = if (!verifyMetadata && type == BookType.LOCAL_TXT) existing.title else title
                        verifyOriginal(existing, name, author, hash, chapters, fromBackup = !verifyMetadata)
                    }
                    val switched = existing.localFileHash != null && existing.localFileHash != hash
                    check(!switched || canRestoreOtherVersion(existing)) { "此备份与阅读记录版本不同，请选择原文件" }
                    bookDao.update(existing.copy(
                        localPath = dest.absolutePath,
                        localFileHash = hash,
                        localFileUpdatedAt = if (switched) existing.nextFileUpdate(System.currentTimeMillis()) else existing.localFileUpdatedAt,
                        coverPath = coverPath,
                        totalChapters = chapters.size,
                        latestChapterTitle = chapters.lastOrNull()?.title,
                        intro = if (switched) restoredIntro else existing.intro,
                        nativeChapterUrl = null, nativeTextHash = null, pendingChapterTitle = null,
                    ))
                    chapterDao.deleteByBook(restoreId)
                    chapterDao.upsertAll(chapters)
                }
                return@use LocalImportResult.Added(restoreId)
            }

            // 普通导入按书名和作者去重。仅有一侧缺作者的 TXT，必须由同名且唯一的哈希确认。
            attempt?.stage = ImportStage.MATCH
            val key = bookKey(title, author)
            suspend fun candidates() = localBooksByKey(
                title, author, includeRemoved = true, includeTxt = type == BookType.LOCAL_TXT,
            )
            val matches = candidates()
            val exact = matches.filter { bookKey(it.title, it.author) == key }
            // 同名云端占位可能有多个格式。保留已有本地副本优先规则，补文件只选同格式占位。
            val onShelf = exact.firstOrNull { it.inShelf && it.hasLocalFile() }
                ?: exact.firstOrNull { it.inShelf && it.type == type }
                ?: exact.firstOrNull { it.inShelf }
            fun discardCopy() {
                parserRegistry.evictCaches(dest)
                dest.delete()
                coverFile?.delete()
            }
            if (review == null && migration == null && matches.size == exact.size && onShelf?.hasLocalFile() == true) {
                discardCopy()
                return@use LocalImportResult.AlreadyOnShelf(onShelf.id)
            }
            val hash = dest.sha256()
            // 老记录可能还未保存哈希。读取旧文件放在写事务外。
            suspend fun oldHash(path: String): String? = try {
                File(path).sha256()
            } catch (_: java.io.IOException) {
                null
            }
            val txtMatch = if (matches.size != exact.size && migration?.existingId == null) {
                val sameFile = matches.filter { candidate ->
                    candidate.type == BookType.LOCAL_TXT &&
                        (candidate.localFileHash ?: candidate.localPath?.let { oldHash(it) }) == hash
                }
                if (sameFile.size > 1) throw AmbiguousTxtImportException()
                sameFile.singleOrNull()
            } else null
            // 先识别已有原件，避免把补占位或重新加入的 TXT 当成另一位作者的更新。
            val original = txtMatch ?: if (review != null || (migration == null && onShelf?.hasLocalFile() != true)) {
                val identical = exact.filter { it.type == type && it.localFileHash == hash }
                identical.firstOrNull { it.inShelf && it.hasLocalFile() } ?: identical.singleOrNull()
            } else null
            if (review != null && original == null) {
                val targets = matches.filter { it.isLocalOriginal() && !it.hidden && it.type == type && it.hasLocalFile() }
                if (targets.isNotEmpty()) {
                    attempt?.stage = ImportStage.COMPARE
                    val result = localUpdates.compare(review, dest, book, title, author, targets, hash)
                    discardCopy()
                    return@use result
                }
            }
            // 已移出的同名修订版（哈希不同）仍按新书导入。
            val existing = original ?: onShelf ?: findMatchingRemovedLocalBook(exact, hash, ::oldHash)
            val id = existing?.id ?: bookId
            val useExistingFile = existing?.hasLocalFile() == true
            if (migration == null && existing?.inShelf == true && useExistingFile) {
                discardCopy()
                return@use LocalImportResult.AlreadyOnShelf(id)
            }
            val chapters = if (useExistingFile) emptyList() else book.chapters.map { ChapterEntity(id, it.index, it.title) }
            val toc = if (migration != null && !useExistingFile) chapters.map { TocRow(it.index, it.title, null, "", false) } else null
            val intro = book.metadata.description?.htmlToPlainText()
            // TXT 本身不含作者元数据；保守提取文件名或首章开头显式标注的作者，写入 customAuthor 以免影响查重键。
            val detectedTxtAuthor = if (type == BookType.LOCAL_TXT && author.isBlank()) {
                val headLines = if (book.chapters.isNotEmpty()) {
                    runCatching {
                        book.loadChapter(0).elements
                            .asSequence()
                            .filterIsInstance<com.radium.inkwell.core.model.ContentElement.Paragraph>()
                            .map { it.text }
                            .take(25)
                    }.getOrDefault(emptySequence())
                } else {
                    emptySequence()
                }
                com.radium.inkwell.core.parser.txt.TxtMetadataExtractor.extractAuthor(displayName, headLines)
            } else {
                null
            }
            // 补文件、入架和合并迁移进度必须一起提交。失败时不能留下复活的隐藏书或半条占位。
            attempt?.stage = ImportStage.SAVE
            db.withWriteTransaction {
                val fresh = existing?.let { bookDao.getById(it.id) }
                if (existing != null) {
                    if (fresh == null || fresh.deleted || !fresh.hasSameReadingSource(existing) ||
                        fresh.localFileHash != existing.localFileHash || fresh.hasLocalFile() != useExistingFile ||
                        bookKey(fresh.title, fresh.author) != bookKey(existing.title, existing.author)
                    ) throw ImportException(ImportProblem.SHELF_CHANGED, "书架条目已变更，请重新选择文件")
                }
                if (migration != null) {
                    check(migration.status == ShelfImportStatus.READY && migration.book.isLocal)
                    // 同步可能在复制文件期间增删书行。只接受预览过的占位或当时可见的 TXT 哈希候选。
                    val currentIds = candidates().mapTo(hashSetOf()) { it.id }
                    check(currentIds == matches.mapTo(hashSetOf()) { it.id } && currentIds.containsAll(migration.txtCandidateIds))
                    if (fresh != null) check(fresh.shelfImportStatus() == ShelfImportStatus.READY && fresh.type == type)
                    if (migration.existingId != null) {
                        check(fresh != null && fresh.id == migration.existingId && !useExistingFile)
                        verifyOriginal(fresh, title, author, hash, chapters)
                    } else if (fresh != null) {
                        check(fresh.id == txtMatch?.id && fresh.id in migration.txtCandidateIds)
                    }
                }
                val row = when {
                    fresh == null -> BookEntity(
                        id = id, type = type, title = title, author = author, intro = intro,
                        customAuthor = detectedTxtAuthor,
                        groupName = ShelfGroups.encode(listOfNotNull(initialGroup)),
                        addedAt = now, updatedAt = now,
                    )
                    !fresh.inShelf -> {
                        check(fresh.removedFromShelf && migration == null)
                        fresh.copy(
                            inShelf = true,
                            removedFromShelf = false,
                            customAuthor = fresh.customAuthor ?: detectedTxtAuthor,
                            updatedAt = now,
                        )
                    }
                    // 首次迁入同一 TXT 的作者；保留该行已有的阅读进度、书签和本机设置。
                    migration != null && fresh.author.isBlank() && author.isNotBlank() ->
                        fresh.copy(author = author, updatedAt = now)
                    else -> fresh
                }
                val linked = if (useExistingFile) row else {
                    if (row.localFileHash != null && row.localFileHash != hash) throw ImportException(ImportProblem.ORIGINAL_MISMATCH)
                    if (fresh != null && migration == null) {
                        if (row.type != type) throw ImportException(ImportProblem.ORIGINAL_MISMATCH)
                        verifyOriginal(row, title, author, hash, chapters)
                    }
                    row.copy(
                        type = type, localPath = dest.absolutePath, localFileHash = hash, coverPath = coverPath,
                        intro = row.intro ?: intro, totalChapters = chapters.size,
                    )
                }
                val merged = if (migration == null) linked else {
                    linked.mergeShelfMetadata(migration.book, toc ?: chapterDao.getTocRows(id), now)
                }
                if (fresh == null) bookDao.upsert(merged) else if (merged != fresh) bookDao.update(merged)
                if (!useExistingFile) {
                    if (fresh != null) chapterDao.deleteByBook(id)
                    chapterDao.upsertAll(chapters)
                }
            }
            if (useExistingFile) discardCopy()
            if (migration != null && existing != null) LocalImportResult.AlreadyOnShelf(id)
            else LocalImportResult.Added(id)
        }
    }

    /** 补回原文件时优先按哈希校验，旧版无哈希记录仍核对书名、作者和目录。 */
    private suspend fun verifyOriginal(
        existing: BookEntity, title: String, author: String, hash: String, chapters: List<ChapterEntity>,
        fromBackup: Boolean = false,
    ) {
        if (existing.localFileHash != null) {
            check(hash == existing.localFileHash) { "文件内容与原书不同，请选择原文件" }
            return
        }
        val previous = chapterDao.getByBook(existing.id)
        if (fromBackup && previous.isEmpty() && existing.totalChapters == 0) {
            check(canRestoreOtherVersion(existing)) { "旧书架缺少版本和目录信息，请从书籍详情选择原文件" }
        }
        val originalAuthor = if (existing.type == BookType.LOCAL_TXT) existing.author else author
        if (bookKey(title, originalAuthor) != bookKey(existing.title, existing.author) ||
            existing.readChapterIndex !in chapters.indices ||
            (existing.totalChapters != 0 && existing.totalChapters != chapters.size) ||
            (previous.isNotEmpty() && previous.map { it.title } != chapters.map { it.title })
        ) throw ImportException(ImportProblem.ORIGINAL_MISMATCH, "书名、作者或目录与原书不同，请检查所选文件")
    }

    /**
     * 试读结束选择加入书架。写库前重读最新行：阅读过程中进度/红点可能已经变了。
     */
    suspend fun commitToShelf(id: String) {
        val fresh = bookDao.getById(id) ?: return
        if (fresh.inShelf && !fresh.deleted) return
        bookDao.update(
            fresh.copy(inShelf = true, deleted = false, removedFromShelf = false, updatedAt = System.currentTimeMillis()),
        )
    }

    /**
     * 试读结束选择不加入。这本书从没上过架，不能打墓碑 ——
     * 留墓碑会同步出一条凭空的删除（和导入失败回滚同一条理由）。
     * 若落库前它已经是墓碑（删过又点开试读），则清掉试读写入的目录，墓碑行留下。
     */
    suspend fun discardUnshelved(id: String) = withContext(Dispatchers.IO) {
        val book = bookDao.getById(id) ?: return@withContext
        if (book.inShelf) return@withContext
        // 移出后的再次试读不加入，仍保留用户原有文件与阅读记录。
        if (book.removedFromShelf) return@withContext
        deleteLocalFiles(book)
        val now = System.currentTimeMillis()
        db.withWriteTransaction {
            val fresh = bookDao.getById(id) ?: return@withWriteTransaction
            if (fresh.inShelf || fresh.removedFromShelf) return@withWriteTransaction
            chapterDao.deleteByBook(id)
            db.bookmarkDao().deleteByBook(id)
            hitDao.deleteByBook(id)
            replaceRuleDao.softDeleteByBook(id, now)
            if (!fresh.deleted) bookDao.hardDelete(id) else bookDao.softDelete(id, fresh.updatedAt)
        }
    }

    suspend fun deleteBook(id: String) = deleteBooks(listOf(id))

    /** 移出与删除分开：目录、阅读记录和书内规则始终保留，可选清理本机文件/缓存。 */
    suspend fun removeFromShelf(ids: Collection<String>, clearFiles: Boolean = false) {
        val log = ShelfRemoval()
        log.run(ids.size, clearFiles, delete = false) {
            withContext(Dispatchers.IO) {
                log.trace.stage = "lock"
                localImportMutex.withLock {
                    val now = System.currentTimeMillis()
                    val distinctIds = ids.distinct()
                    log.trace.stage = "database"
                    db.withWriteTransaction {
                        distinctIds.forEach { id ->
                            val book = bookDao.getById(id) ?: return@forEach
                            if (!book.deleted) {
                                log.matched++
                                bookDao.removeFromShelf(id, now)
                            }
                        }
                    }
                    log.committed = true
                    if (clearFiles) {
                        distinctIds.forEach { id ->
                            val book = bookDao.getById(id)?.takeIf { it.removedFromShelf && !it.inShelf }
                            if (book == null) {
                                log.cleanupSkipped++
                                return@forEach
                            }
                            log.trace.stage = "files"
                            if (book.type == BookType.NET) cache.clear(id, log) else deleteLocalFiles(book, true, log)
                            log.cleaned++
                            log.trace.stage = "flags"
                            db.withWriteTransaction {
                                chapterDao.markAllUncached(id)
                                if (book.type != BookType.NET) {
                                    bookDao.getById(id)?.takeIf { it.removedFromShelf && !it.inShelf }?.let {
                                        bookDao.update(it.copy(localPath = null, coverPath = null))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * 删一批书。书架多选删除走这里：从前逐本调 [deleteBook]，每本一个事务，
     * 删 N 本书架流就重发 N 次、整架跟着重排 N 遍。
     */
    suspend fun deleteBooks(ids: Collection<String>) {
        val log = ShelfRemoval()
        log.run(ids.size, clearFiles = true, delete = true) {
            log.trace.stage = "lock"
            withContext(Dispatchers.IO) {
                localImportMutex.withLock {
                    log.trace.stage = "lookup"
                    val books = ids.mapNotNull { bookDao.getById(it) }
                    log.matched = books.size
                    if (books.isEmpty()) return@withLock
                    // 与本地文件恢复串行。文件 IO 放在事务外，目录和删除标记成组提交。
                    log.trace.stage = "files"
                    books.forEach {
                        deleteLocalFiles(it, false, log)
                        log.cleaned++
                    }
                    val now = System.currentTimeMillis()
                    log.trace.stage = "database"
                    db.withWriteTransaction {
                        for (book in books) softDeleteRows(book.id, now)
                    }
                    log.committed = true
                }
            }
        }
    }

    /** 删一本书在库里的几样东西。只在写事务里调（见 [deleteBooks]） */
    private suspend fun softDeleteRows(id: String, now: Long) {
        chapterDao.deleteByBook(id)
        db.bookmarkDao().deleteByBook(id)
        // 换源记忆是按 bookId 存的，书没了就是孤儿行，越攒越多
        hitDao.deleteByBook(id)
        // 本书专属净化规则同样挂 bookId；软删打墓碑，WebDAV 合并才能把删除同步出去
        replaceRuleDao.softDeleteByBook(id, now)
        // 软删除：留下墓碑，否则 WebDAV 同步会把这本书从远端又拉回来。
        // 章节、缓存、封面这些本地附属物照旧真删 —— 它们不参与同步，留着只占地方
        bookDao.softDelete(id, now)
    }

    /**
     * 整理重复的书：每组留 [DuplicateMerge.keepId]、删其余（书架「整理重复的书」面板）。返回删了几本。
     *
     * 删的走 [deleteBooks] 同一套（文件在事务外删、库里的几步成组提交、打墓碑同步出去），另外两件事和删除同一个事务：
     * - **分组**：保留各份书所属分组的并集；
     * - **隐藏**：组里有隐藏的书，留下的那份也隐藏。宁可多藏一本：最常见的重复正是「藏着一本、上锁时又加了一本」，
     *   留下看得见的那份而不藏，整理完藏着的书就摆回了书架上。
     *
     * 留下的那份**在事务里重读**再改：面板开着的时候，进度、分组可能已经被别处改过（同步、另一个页面），
     * 拿打开面板时的快照判断会把新改的分组盖掉。已经不在架上的（别处删了）整组跳过。
     */
    suspend fun mergeDuplicates(merges: List<DuplicateMerge>): Int = withContext(Dispatchers.IO) {
        val plan = merges.mapNotNull { m ->
            val remove = m.removeIds.mapNotNull { bookDao.getById(it) }.filter { !it.deleted && it.inShelf }
            if (remove.isEmpty()) null else m.keepId to remove
        }
        if (plan.isEmpty()) return@withContext 0
        // 先确认留下的那份还在：它若已经被删了，这一组一本都别动，否则整组就没了
        val live = plan.filter { (keepId, _) -> bookDao.getById(keepId)?.let { !it.deleted && it.inShelf } == true }
        live.forEach { (_, remove) -> remove.forEach { deleteLocalFiles(it) } }
        val now = System.currentTimeMillis()
        var removed = 0
        db.withWriteTransaction {
            for ((keepId, remove) in live) {
                val keep = bookDao.getById(keepId)?.takeIf { !it.deleted && it.inShelf } ?: continue
                val fresh = remove.mapNotNull { bookDao.getById(it.id) }.filter { !it.deleted && it.inShelf }
                val groups = ShelfGroups.merge(listOf(keep.groupName) + fresh.map { it.groupName })
                if (groups != keep.groupName) bookDao.setGroup(keep.id, groups, now)
                if (!keep.hidden && fresh.any { it.hidden }) bookDao.setHidden(keep.id, true, now)
                for (book in fresh) softDeleteRows(book.id, now)
                removed += fresh.size
            }
        }
        removed
    }

    // 只串行清理任务。下载和预取继续通过 epoch 校验写入，不在 Room 事务里删文件。
    private val cacheMaintenance get() = cache.maintenance

    suspend fun contentStorage() = withContext(Dispatchers.IO) {
        cache.storage(bookDao.cacheBooks(BookType.NET).map { it.id })
    }

    suspend fun clearContentCache(
        includeProtected: Boolean,
        snapshot: ChapterContentCache.Storage,
    ): Int = withContext(Dispatchers.IO) {
        val log = CacheCleanup("manual")
        log.run {
            log.protected = snapshot.unfinished.books
            for (target in snapshot.targets) {
                if (!includeProtected && !target.temporary) {
                    log.protected++
                    continue
                }
                cacheMaintenance.withLock {
                    try {
                        if (cache.clearStorage(target, includeProtected, log)) log.directories++
                        repairCacheFlags(target.bookId, log)
                    } finally {
                        if (cache.needsRepair(target.bookId)) log.pending++
                    }
                }
            }
            log.directories
        }
    }

    /** 文件移除和数据库更新之间进程可能被回收。下次即使关闭按天清理，也要补完核对。 */
    private suspend fun repairCacheFlags(bookId: String, log: CacheCleanup) {
        if (!cache.needsRepair(bookId)) return
        val epoch = cache.epoch(bookId)
        val rows = chapterDao.cacheChapters(bookId)
        val present = cache.cachedChecker(bookId)
        val missing = HashSet<String>()
        val restored = HashSet<String>()
        for (row in rows) {
            val url = row.url ?: continue
            if (row.isCached) {
                if (!present(url)) missing.add(url)
            } else if (present(url) && cache.hasCurrent(bookId, url)) {
                restored.add(url)
            }
        }
        if (missing.isNotEmpty() || restored.isNotEmpty()) {
            db.withWriteTransaction {
                if (cache.epoch(bookId) != epoch) return@withWriteTransaction
                for (batch in missing.chunked(500)) chapterDao.setCachedUrls(bookId, batch, false)
                for (batch in restored.chunked(500)) chapterDao.setCachedUrls(bookId, batch, true)
            }
            // 快照后新正文可能已写回。地址按批复查，进程被回收时仍由下次启动双向修复。
            val written = cache.cachedChecker(bookId)
            for (batch in missing.filter(written).chunked(500)) {
                if (cache.epoch(bookId) != epoch) return
                chapterDao.setCachedUrls(bookId, batch, true)
            }
        }
        if (cache.epoch(bookId) != epoch) return
        cache.repaired(bookId)
        log.repaired++
    }

    /** 阅读页和后台共用同一套过期、离线保护与目录修复逻辑。 */
    internal suspend fun pruneContentCache(bookId: String, readChapterIndex: Int, days: Int) {
        val log = CacheCleanup("open")
        log.run { pruneContentCache(bookId, readChapterIndex, days, log) }
    }

    private suspend fun pruneContentCache(bookId: String, readChapterIndex: Int, days: Int, log: CacheCleanup) {
        cacheMaintenance.withLock {
            try {
                repairCacheFlags(bookId, log)
                if (days <= 0 || readChapterIndex <= 0) return
                if (!cache.isReclaimable(bookId)) {
                    log.protected++
                    return
                }
                if (!cache.claimPrune(bookId)) return
                val chapters = chapterDao.cacheChapters(bookId)
                if (chapters.isEmpty()) return
                cache.pruneBehindProgress(bookId, readChapterIndex, chapters, days * 86_400_000L, log = log)
                repairCacheFlags(bookId, log)
            } finally {
                if (cache.needsRepair(bookId)) log.pending++
            }
        }
    }

    suspend fun sweepContentCache(maxAgeDays: Int) = withContext(Dispatchers.IO) {
        val log = CacheCleanup("startup")
        log.run {
            val live = bookDao.cacheBooks(BookType.NET)
            cacheMaintenance.withLock {
                cache.cleanTrash(log)
                log.directories += cache.pruneOrphanBooks(live.map { it.id }, graceMs = ORPHAN_GRACE_MS) { log.failed++ }
            }
            for (book in live) pruneContentCache(book.id, book.readChapterIndex, maxAgeDays, log)
        }
    }

    /**
     * 清掉一本书在本机的附属文件：导入的书文件、本地封面、正文缓存。删书、丢弃试读、
     * 同步来的远端删除都走这里。
     *
     * 路径经 [deleteOwnedFile] 限定在对应的私有目录内：同步来的书行里，路径与 id
     * 都出自备份文件，不能拿来直接删（见那里的说明）。只做文件 IO，调用方负责在 IO 线程、事务之外调。
     */
    fun deleteLocalFiles(book: BookEntity, keepCustomCover: Boolean = false) =
        deleteLocalFiles(book, keepCustomCover, null)

    private fun deleteLocalFiles(book: BookEntity, keepCustomCover: Boolean, log: ShelfRemoval?) {
        // 解析缓存（txt 的解码正文 + 章节表）按书文件路径记，先于书文件本身清掉
        if (book.type == BookType.LOCAL_SERIES) {
            seriesFiles.delete(book.localPath, log)
        } else {
            book.localPath?.let { parserRegistry.evictCaches(File(it)) }
            deleteOwnedFile(book.localPath, booksDir(), removal = log)
        }
        deleteOwnedFile(book.coverPath, coversDir(), removal = log)
        if (!keepCustomCover) deleteOwnedFile(book.customCoverPath, coversDir(), removal = log)
        cache.clear(book.id, log)
    }

    internal fun deleteCustomCover(path: String?) = deleteOwnedFile(path, coversDir())

    /** 多选归组 / 隐藏：一个事务，书架流只重发一次（逐本写就是整架连着重排 N 遍） */
    suspend fun editGroups(ids: Collection<String>, changes: Map<String, Boolean>) {
        val now = System.currentTimeMillis()
        db.withWriteTransaction {
            for (id in ids) {
                val book = bookDao.getById(id)?.takeIf { it.inShelf && !it.deleted } ?: continue
                val updated = ShelfGroups.edit(book.groupName, changes)
                if (updated != book.groupName) bookDao.setGroup(id, updated, now)
            }
        }
    }

    suspend fun setHiddenAll(ids: Collection<String>, hidden: Boolean) {
        val now = System.currentTimeMillis()
        db.withWriteTransaction { for (id in ids) bookDao.setHidden(id, hidden, now) }
    }

    /** 打开书就把「有新章节」的红点清掉 —— 打开即已知晓；同时记下打开时间（书架排序） */
    suspend fun markOpened(id: String) {
        bookDao.markOpened(id, System.currentTimeMillis())
    }

    suspend fun setHidden(id: String, hidden: Boolean) {
        bookDao.setHidden(id, hidden, System.currentTimeMillis())
    }

    /**
     * [readAt] is captured when the user action is made, before a detached
     * lifecycle coroutine can be delayed. It remains a wall-clock value so
     * WebDAV's existing readAt last-writer-wins contract stays compatible.
     */
    suspend fun saveProgress(
        id: String,
        chapterIndex: Int,
        charOffset: Int,
        readAt: Long = ProgressWriteOrder.next(id),
        expectedLocalPath: String? = null,
        trigger: ProgressTrigger = ProgressTrigger.DIRECT,
    ) = recordWrite(id, chapterIndex, charOffset, trigger) {
        if (!ProgressWriteOrder.isLatest(id, readAt)) return@recordWrite "superseded"
        val persisted = bookDao.getById(id) ?: return@recordWrite "missing"
        // A newer action may have been captured while getById was suspended.
        // Recheck before lifting a future persisted timestamp, or an old call
        // could turn its stale token into the newest one.
        if (!ProgressWriteOrder.isLatest(id, readAt)) return@recordWrite "superseded"
        val effectiveReadAt = ProgressWriteOrder.after(id, readAt, persisted.readAt, System.currentTimeMillis())
        if (effectiveReadAt == Long.MIN_VALUE) return@recordWrite "superseded"
        // 文件替换与退出阅读的最后一次落盘可能交错。直接用 UPDATE 条件原子地拦住旧文件的位置。
        val changed = bookDao.updateProgress(id, chapterIndex, charOffset, effectiveReadAt, expectedLocalPath)
        if (changed > 0) "written" else "guard_rejected"
    }

    enum class ProgressTrigger { DIRECT, DEBOUNCE, FLUSH, CLOSE, SPEECH, DISPOSE, DETAIL, TRIAL }

    // 只在主动写入、退出、冲突或失败时记位置。朗读逐句回调和常规翻页成功不刷屏。
    private suspend inline fun recordWrite(
        id: String, chapter: Int, offset: Int, trigger: ProgressTrigger, write: () -> String,
    ) {
        var outcome = "failed"
        var error: String? = null
        try {
            outcome = write()
        } catch (e: CancellationException) {
            outcome = "cancelled"
            throw e
        } catch (e: Exception) {
            error = DiagnosticTrace.category(e)
            throw e
        } finally {
            if (outcome != "written" || (trigger != ProgressTrigger.DEBOUNCE && trigger != ProgressTrigger.SPEECH)) {
                UsageLog.event(
                    "reader.progress.write", "book" to UsageLog.reference(id), "chapter" to chapter,
                    "offset" to offset, "trigger" to trigger.name.lowercase(), "outcome" to outcome, "error" to error,
                )
            }
        }
    }

    internal suspend fun readSpeechToc(book: BookEntity): List<ChapterEntity>? = db.withReadTransaction {
        val latest = bookDao.getById(book.id) ?: return@withReadTransaction null
        if (latest.deleted || !book.hasSameReadingSource(latest)) return@withReadTransaction null
        chapterDao.getByBook(book.id)
    }

    /** 朗读时书架也可以换源或追更；后台写入用加载正文时的目录项对齐当前目录。 */
    internal suspend fun saveSpeechProgress(
        book: BookEntity,
        chapterIndex: Int,
        charOffset: Int,
        sourceChapter: ChapterEntity?,
        readAt: Long = ProgressWriteOrder.next(book.id),
    ) = recordWrite(book.id, chapterIndex, charOffset, ProgressTrigger.SPEECH) {
        if (!ProgressWriteOrder.isLatest(book.id, readAt)) return@recordWrite "superseded"
        db.withWriteTransaction {
            val latest = bookDao.getById(book.id) ?: return@withWriteTransaction "missing"
            if (latest.deleted || !book.hasSameReadingSource(latest)) return@withWriteTransaction "source_changed"
            if (!ProgressWriteOrder.isLatest(book.id, readAt)) return@withWriteTransaction "superseded"
            val currentIndex = if (book.type == BookType.NET) {
                val url = sourceChapter?.url ?: return@withWriteTransaction "no_chapter"
                val current = chapterDao.get(book.id, chapterIndex)
                if (current?.url == url && current.title == sourceChapter.title && current.variable == sourceChapter.variable) {
                    chapterIndex
                } else {
                    sourceChapter.closestWithSameUrl(chapterDao.getByUrl(book.id, url), chapterIndex)?.index
                        ?: return@withWriteTransaction "no_chapter"
                }
            } else chapterIndex
            val effectiveReadAt = ProgressWriteOrder.after(book.id, readAt, latest.readAt, System.currentTimeMillis())
            if (effectiveReadAt == Long.MIN_VALUE) return@withWriteTransaction "superseded"
            if (bookDao.updateProgress(book.id, currentIndex, charOffset, effectiveReadAt) > 0) "written" else "guard_rejected"
        }
    }

    suspend fun volumesOf(book: BookEntity): List<LocalSeriesVolume> = withContext(Dispatchers.IO) {
        readSeries(book).mapIndexed { index, volume ->
            val current = bookDao.getById(volume.bookId)
            val title = current?.takeIf { it.isLocalOriginal() && (!it.hidden || book.hidden) }?.title
            volume.copy(title = title ?: "分卷 ${index + 1}（不可用）")
        }
    }

    private fun readSeries(book: BookEntity): List<LocalSeriesVolume> {
        require(book.type == BookType.LOCAL_SERIES)
        return seriesFiles.read(book.localPath).also { volumes ->
            require(volumes.size in 2..MAX_LOCAL_SERIES_VOLUMES &&
                volumes.map { it.bookId }.distinct().size == volumes.size &&
                volumes.all { it.chapterCount > 0 }
            ) {
                "合订本目录文件损坏"
            }
        }
    }

    suspend fun saveLocalSeries(title: String, volumeIds: List<String>, seriesId: String? = null): String =
        withContext(Dispatchers.IO) {
            localImportMutex.withLock {
                val name = title.trim()
                require(name.isNotEmpty() && name.length <= 120) { "请输入不超过 120 字的合订本名称" }
                require(volumeIds.distinct().size == volumeIds.size && volumeIds.size in 2..MAX_LOCAL_SERIES_VOLUMES) {
                    "请选择 2 到 $MAX_LOCAL_SERIES_VOLUMES 本本地书"
                }
                val originals = volumeIds.map { id ->
                    val book = bookDao.getById(id)
                    check(book != null && book.isLocalOriginal() && book.hasLocalFile()) {
                        "有分卷已从书架移出或缺少原文件"
                    }
                    book
                }
                val existing = seriesId?.let { bookDao.getById(it) }
                check(seriesId == null || (existing != null && existing.type == BookType.LOCAL_SERIES && !existing.deleted)) {
                    "合订本已经移除"
                }
                require(originals.all { it.hidden == originals.first().hidden }) { "请选择同一书架中的分卷" }
                require(existing?.hidden != false || !originals.first().hidden) { "请先将合订本移入私密书架" }
                val id = seriesId ?: UUID.randomUUID().toString()
                val chapters = mutableListOf<ChapterEntity>()
                val catalogs = mutableListOf<VolumeCatalog>()
                val volumes = originals.mapIndexed { volumeIndex, original ->
                    openOriginal(original).use { handle ->
                        require(handle.chapters.isNotEmpty()) { "「${original.title}」没有可读章节" }
                        catalogs += VolumeCatalog(handle)
                        val volume = "第 ${volumeIndex + 1} 卷"
                        handle.chapters.forEach { chapter ->
                            chapters += ChapterEntity(id, chapters.size, "$volume · 第 ${chapter.index + 1} 节")
                        }
                        LocalSeriesVolume(original.id, original.title, handle.chapters.size, original.localFileHash)
                    }
                }
                val previousVolumeOrder = existing?.let(::readSeries)
                val draft = seriesFiles.newManifest()
                val now = System.currentTimeMillis()
                try {
                    draft.writeText(Json.encodeToString(volumes))
                    seriesFiles.cacheCatalog(draft.absolutePath, catalogs)
                    db.withWriteTransaction {
                        val fresh = existing?.let { bookDao.getById(it.id) }
                        check(existing == null || (fresh != null && fresh.localPath == existing.localPath && !fresh.deleted)) {
                            "合订本已变更，请重新打开"
                        }
                        val base = fresh ?: BookEntity(
                            id = id,
                            type = BookType.LOCAL_SERIES,
                            title = name,
                            hidden = originals.first().hidden,
                            addedAt = now,
                            updatedAt = now,
                        )
                        val previous = previousVolumeOrder?.let { seriesPosition(it, base.readChapterIndex) }
                        val mapped = previous?.let { seriesIndex(volumes, it) }
                        bookDao.upsert(base.copy(
                            title = name,
                            localPath = draft.absolutePath,
                            totalChapters = chapters.size,
                            readChapterIndex = mapped ?: 0,
                            readCharOffset = if (mapped != null) base.readCharOffset else 0,
                            updatedAt = now,
                        ))
                        chapterDao.deleteByBook(id)
                        chapterDao.upsertAll(chapters)
                        if (previousVolumeOrder != null && previousVolumeOrder != volumes) {
                            val dao = db.bookmarkDao()
                            val marks = dao.getByBook(id)
                            val remapped = remapSeriesBookmarks(marks, previousVolumeOrder, volumes)
                            if (marks != remapped) {
                                // 互换分卷时两个书签可能互占唯一键，必须在同一事务内先删后写。
                                dao.deleteByBook(id)
                                remapped.forEach { check(dao.insert(it) != -1L) }
                            }
                        }
                    }
                } finally {
                    withContext(NonCancellable) {
                        if (bookDao.countByLocalPath(draft.absolutePath) == 0) {
                            seriesFiles.delete(draft.absolutePath)
                        } else {
                            seriesFiles.delete(existing?.localPath)
                        }
                    }
                }
                id
            }
        }

    /** 同章数也可能切在不同位置。只有旧目录每一项都与库中相符，才能套用旧坐标。 */
    private suspend fun TxtBookHandle.storedPrevious(id: String): List<ChapterEntity>? {
        val fixed = replacesFixedParts
        if (!fixed && previousSplits.isEmpty()) return null
        // 已升级的书只查一行，避免每次打开都再读取一遍整本的数据库目录。
        if (fixed) {
            if (chapterDao.get(id, 0)?.title != TxtChapterSplitter.fixedPartTitle(0)) return null
        } else {
            val difference = previousSplits.indices.firstOrNull { previousSplits[it].title != splits.getOrNull(it)?.title }
                ?: previousSplits.size
            if (chapterDao.get(id, difference)?.title != previousSplits.getOrNull(difference)?.title) return null
        }
        val rows = chapterDao.getByBook(id)
        if (rows.isEmpty() || !fixed && rows.size != previousSplits.size) return null
        for ((i, row) in rows.withIndex()) {
            val title = if (fixed) TxtChapterSplitter.fixedPartTitle(i) else previousSplits[i].title
            if (row.index != i || row.title != title) return null
        }
        return rows
    }

    /** 详情和阅读共用入口。按需检查目录，不在启动时扫描书库。 */
    internal suspend fun prepareTxtCatalog(id: String) = withContext(Dispatchers.IO) {
        val book = bookDao.getById(id) ?: return@withContext
        if (book.type != BookType.LOCAL_TXT || book.deleted || !book.hasLocalFile()) return@withContext
        try {
            openOriginal(book).use { parsed ->
                if (parsed !is TxtBookHandle) return@use
                val old = parsed.storedPrevious(id) ?: return@use
                localImportMutex.withLock {
                    if (bookDao.getById(id) != book || chapterDao.getByBook(id) != old) return@use
                    if (book.localFileHash != null && File(checkNotNull(book.localPath)).sha256() != book.localFileHash) return@use
                    val previous = parsed.previousCatalog()
                    if (previous.chapters.size != old.size) return@use
                    val dao = db.bookmarkDao()
                    val marks = dao.getByBook(id)
                    val rules = localRules.localRuleSnapshot(book.title, id)
                    val next = remapTxtCatalog(book, previous, parsed, marks, rules) ?: return@use
                    val chapters = parsed.chapters.map { ChapterEntity(id, it.index, it.title) }
                    LocalRevisionSessions.replacing(id) {
                        db.withWriteTransaction {
                            val current = bookDao.getById(id) ?: return@withWriteTransaction
                            if (current != book || chapterDao.getByBook(id) != old ||
                                dao.getByBook(id).toSet() != marks.toSet() ||
                                localRules.localRuleSnapshot(book.title, id) != rules) return@withWriteTransaction
                            bookDao.update(current.copy(
                                totalChapters = chapters.size, latestChapterTitle = chapters.last().title,
                                readChapterIndex = next.chapter, readCharOffset = next.offset,
                            ))
                            chapterDao.deleteByBook(id)
                            chapterDao.upsertAll(chapters)
                            if (next.bookmarks != marks) {
                                dao.deleteByBook(id)
                                next.bookmarks.forEach { check(dao.insert(it) != -1L) }
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 事务未提交或有旧阅读会话占用时，继续按库中的旧目录阅读，下次再试。
        }
    }

    /** 打开本地书文件或合订本（调用方负责 close）。 */
    suspend fun openLocal(book: BookEntity): BookHandle {
        if (book.type != BookType.LOCAL_SERIES) {
            val handle = openOriginal(book)
            if (handle !is TxtBookHandle) return handle
            return try {
                if (handle.storedPrevious(book.id) != null) handle.previousCatalog() else handle
            } catch (e: Throwable) {
                handle.close()
                throw e
            }
        }
        val volumes = readSeries(book)
        val originals = volumes.map { volume ->
            val original = bookDao.getById(volume.bookId)
            check(
                original != null && !original.deleted && original.type in BookType.LOCAL_TXT..BookType.LOCAL_MOBI &&
                    (!original.hidden || book.hidden) && original.hasLocalFile(),
            ) { "有分卷不可用，请检查原书架条目" }
            check(volume.fileHash == null || volume.fileHash == original.localFileHash) {
                "「${volume.title}」已更换原文件，请重新保存卷序"
            }
            original
        }
        val path = checkNotNull(book.localPath)
        val saved = seriesFiles.readCatalog(path)?.takeIf { list ->
            list.size == volumes.size && list.indices.all { list[it].titles.size == volumes[it].chapterCount }
        }
        fun open(index: Int): BookHandle {
            // 已有合订本的全书位置按创建时的分卷章数累计，不随单本目录升级漂移。
            val count = volumes[index].chapterCount
            val handle = openOriginal(originals[index], saved?.get(index)?.titles, count)
            if (handle.chapters.size == volumes[index].chapterCount) return handle
            handle.close()
            error("「${volumes[index].title}」目录已变更，请重新保存卷序")
        }
        val catalogs = saved ?: volumes.indices.map { open(it).use(::VolumeCatalog) }.also { seriesFiles.cacheCatalog(path, it) }
        return LocalSeriesHandle(book, volumes, catalogs, ::open)
    }

    private fun openOriginal(book: BookEntity, savedTitles: List<String>? = null, seriesCount: Int? = null): BookHandle {
        // 有路径、文件却不在，和没有路径是一回事：从云备份恢复的书行带着原来的路径，
        // 书文件本身不进 Auto Backup（见 res/xml/data_extraction_rules.xml）。不拦的话报的是一串文件路径
        val file = book.localPath?.let(::File)?.takeIf { it.isFile } ?: error(
            if (book.type == BookType.NET) "非本地书籍"
            // 同步只带书架信息、不带文件：别的设备导入的书在这台设备上只是一条占位
            else "这本书的原文件不在本机，可在 WebDAV 同步中恢复，或重新导入原文件",
        )
        val handle = parserRegistry.open(file)
        if (seriesCount == null || handle !is TxtBookHandle) return handle
        val usePrevious = when {
            savedTitles == null -> handle.chapters.size != seriesCount &&
                (handle.replacesFixedParts || handle.previousSplits.size == seriesCount)
            handle.replacesFixedParts -> savedTitles.firstOrNull() == TxtChapterSplitter.fixedPartTitle(0)
            else -> handle.previousSplits.size == seriesCount &&
                savedTitles.indices.all { savedTitles[it] == handle.previousSplits[it].title }
        }
        if (!usePrevious) return handle
        return try {
            handle.previousCatalog()
        } catch (e: Throwable) {
            handle.close()
            throw e
        }
    }
}

/** 孤儿缓存目录至少多久没碰过才删（[BookRepository.sweepContentCache]）：刚加的书可能还没落库，别跟它抢 */
private const val ORPHAN_GRACE_MS = 86_400_000L
private val BOOK_FILE_TYPES = mapOf(
    "txt" to BookType.LOCAL_TXT,
    "epub" to BookType.LOCAL_EPUB,
    "mobi" to BookType.LOCAL_MOBI,
    "azw" to BookType.LOCAL_MOBI,
    "azw3" to BookType.LOCAL_MOBI,
)

internal fun localBookTypeForExtension(extension: String): Int? = BOOK_FILE_TYPES[extension]

/** 同步来的占位书没有路径，曾经导入的原文件也可能已经丢失。 */
internal fun BookEntity.hasLocalFile(): Boolean = localPath?.let { File(it).isFile } == true

/**
 * 在已移出书架的历史本地书里找与当前文件哈希完全一致的那本。
 * 哈希不一致（同名修订版/新版）返回 null，避免误抛「与书架上原书不同」或静默还原旧文件。
 */
internal suspend fun findMatchingRemovedLocalBook(
    candidates: List<BookEntity>,
    fileHash: String,
    computeFileHash: suspend (String) -> String?,
): BookEntity? = candidates
    .filter { !it.inShelf && it.removedFromShelf }
    .firstOrNull { candidate ->
        candidate.localFileHash == fileHash ||
            (candidate.localFileHash == null && candidate.hasLocalFile() && computeFileHash(candidate.localPath!!) == fileHash)
    }

/** 旧版本墓碑可能带着进度；只有明确移出书架才保留阅读位置。 */
internal fun BookEntity.clearDeletedProgress(): BookEntity = if (!deleted) this else copy(
    readChapterIndex = 0, readCharOffset = 0, readAt = 0, openedAt = 0,
    nativeChapterUrl = null, nativeTextHash = null, pendingChapterTitle = null,
    customAuthor = null, rating = 0,
)

internal fun remapSeriesBookmarks(
    marks: List<BookmarkEntity>,
    previous: List<LocalSeriesVolume>,
    current: List<LocalSeriesVolume>,
): List<BookmarkEntity> {
    // 移除的分卷保留摘录，使用互不重复的负章号，避免误跳到后来占用原章号的正文。
    var missingIndex = minOf(0, marks.minOfOrNull { it.chapterIndex } ?: 0)
    return marks.map { mark ->
        if (mark.chapterIndex < 0) return@map mark
        val index = seriesPosition(previous, mark.chapterIndex)?.let { seriesIndex(current, it) }
        mark.copy(chapterIndex = index ?: --missingIndex)
    }
}

/** 「同一本书」的判定键：书名 + 作者（去空白）。与搜索结果的合并键（SearchViewModel.merge）一致 */
fun bookKey(title: String, author: String?): Pair<String, String> =
    title.trim() to author?.trim().orEmpty()

internal class AmbiguousTxtImportException : IllegalStateException("多本同名 TXT 的文件内容一致，请先整理重复书籍")

/** 本地书导入结局：新建 vs 书架上已有同名同作者的本地书 */
sealed interface LocalImportResult {
    val bookId: String
    data class Added(override val bookId: String) : LocalImportResult
    data class AlreadyOnShelf(
        override val bookId: String,
        val updates: List<LocalBookUpdate> = emptyList(),
    ) : LocalImportResult
}

/** SQLite 默认 trim 只认普通空格；这里与 bookKey 的 Kotlin Char.isWhitespace 保持完全相同。 */
internal const val BOOK_KEY_WHITESPACE = "\u0009\u000a\u000b\u000c\u000d\u001c\u001d\u001e\u001f\u0020" +
    "\u00a0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200a" +
    "\u2028\u2029\u202f\u205f\u3000"
