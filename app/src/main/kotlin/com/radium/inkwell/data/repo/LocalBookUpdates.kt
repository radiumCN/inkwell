package com.radium.inkwell.data.repo

import android.content.Context
import android.net.Uri
import androidx.room3.withWriteTransaction
import com.radium.inkwell.core.model.BookHandle
import com.radium.inkwell.core.model.BookParserRegistry
import com.radium.inkwell.core.util.htmlToPlainText
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.data.db.entity.ChapterEntity
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class UpdateFile(val uri: Uri, val name: String, val folder: String = "") {
    val extension get() = name.substringAfterLast('.', "").lowercase()
    val type get() = localBookTypeForExtension(extension)
}

/** 对照结果只在当前会话保留。一个外部文件可能对应多个旧条目，不能把查询到的第一本直接当替换目标。 */
class LocalBookUpdate internal constructor(
    val book: BookEntity,
    internal val file: UpdateFile,
    val fileTitle: String,
    val fileAuthor: String,
    val fileHash: String,
    val oldSize: Long,
    val newSize: Long,
    val oldCount: Int,
    val oldLast: String,
    val oldChapter: String,
    val chapters: List<String>,
    internal val originalMarks: List<BookmarkEntity>,
    internal val mapping: LocalRemap,
) {
    val uri get() = file.uri
    val fileName get() = file.name
    val folder get() = file.folder
    val key = "${book.id}:${file.uri}"
    val mappedChapter get() = mapping.chapterIndex
    val oldExcerpt get() = mapping.oldExcerpt
    val newExcerpt get() = mapping.newExcerpt
    val bookmarkCount get() = originalMarks.size
    val unresolved get() = mapping.unresolved
    val firstDifference get() = mapping.firstDifference
}

internal data class LocalUpdateScan(
    val items: List<LocalBookUpdate>,
    val failed: Int,
    val error: String?,
    val truncated: Boolean,
)

/** 检查不写书架，也不改变监视目录的排除记录。每次只暂存一本，确认时重新读取并核对内容。 */
internal class LocalBookUpdates(
    private val context: Context,
    private val db: InkwellDb,
    private val parsers: BookParserRegistry,
    private val books: BookRepository,
    private val rules: ReplaceRuleRepository,
) {
    private val bookDao = db.bookDao()
    private val marks = db.bookmarkDao()
    private val scanner = LocalFolderScanner(context)

    suspend fun check(
        tree: Uri? = null,
        uris: List<Uri> = emptyList(),
        targetId: String? = null,
        progress: suspend (Int, Int) -> Unit,
    ): LocalUpdateScan = withContext(Dispatchers.IO) {
        val visible = bookDao.getAllVisible().filter {
            !it.hidden && it.isLocalOriginal() && it.localPath != null && (targetId == null || it.id == targetId)
        }
        if (visible.isEmpty()) return@withContext LocalUpdateScan(emptyList(), 0, null, false)
        val byTitle = visible.groupBy { it.type to it.title.trim() }
        val formats = visible.mapTo(hashSetOf()) { it.type }
        val knownFiles = visible.groupBy { it.localFileHash }
        val scan = tree?.let { scanner.scan(it, maxBooks = 10_000, maxDepth = 32) }
        val files = scan?.books?.map { UpdateFile(it.uri, it.name, it.folder) }
            ?: uris.distinct().map { UpdateFile(it, "") }
        val results = mutableListOf<LocalBookUpdate>()
        var failed = 0
        var error: String? = null
        for ((index, input) in files.withIndex()) {
            ensureActive()
            if (index % 10 == 0 || index == files.lastIndex) progress(index + 1, files.size)
            try {
                val file = if (input.name.isNotEmpty()) input else {
                    val resolved = context.contentResolver.resolveExternalFile(input.uri, null)
                    require(resolved is ExternalFile.Book) { "请选择支持的本地书籍文件" }
                    input.copy(name = resolved.displayName)
                }
                val type = file.type ?: continue
                val forced = if (targetId == null) null else visible.single()
                require(forced == null || forced.type == type) { "请选择与原书格式相同的文件" }
                if (type !in formats) continue
                // TXT 用文件名查重。整目录复核时无须打开与任何在架书都不相干的 TXT。
                val fallback = file.name.substringBeforeLast('.').trim()
                if (forced == null && type == BookType.LOCAL_TXT && (type to fallback) !in byTitle) continue
                val tmp = File.createTempFile("revision-", ".${file.extension}", context.cacheDir)
                try {
                    // 大部分文件没有变化。复制时一次完成校验，命中原文件就不再解包、拆章。
                    val hash = copyDocument(file.uri, tmp)
                    if (knownFiles[hash].orEmpty().any {
                            it.type == type && (forced != null || type != BookType.LOCAL_TXT || it.title.trim() == fallback) &&
                                it.hasLocalFile()
                        }) continue
                    parsers.open(tmp).use { handle ->
                        val title = localImportTitle(type, file.name, handle)
                        val author = handle.metadata.author.orEmpty()
                        val targets = if (forced != null) listOf(forced) else {
                            byTitle[type to title.trim()].orEmpty().filter {
                                it.author.trim() == author.trim() ||
                                    (type == BookType.LOCAL_TXT && (it.author.isBlank() || author.isBlank()))
                            }
                        }.filter { it.hasLocalFile() }
                        if (targets.isNotEmpty()) {
                            results += compare(file, tmp, handle, title, author, targets, hash).updates
                        }
                    }
                } finally {
                    parsers.evictCaches(tmp)
                    tmp.delete()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                error = e.message?.take(80)
            }
        }
        LocalUpdateScan(results.distinctBy { it.key }, failed, error, scan?.truncated == true)
    }

    /** 手动导入和单独检查都从这里进入。相同文件只跳过，不给同名的另一份建议反向替换。 */
    suspend fun compare(
        file: UpdateFile, copy: File, after: BookHandle, title: String, author: String, targets: List<BookEntity>,
        hash: String,
    ): LocalImportResult.AlreadyOnShelf {
        require(after.chapters.isNotEmpty()) { "所选书籍没有可读章节" }
        for (target in targets) {
            val oldHash = target.localFileHash ?: File(checkNotNull(target.localPath)).sha256()
            if (hash == oldHash) return LocalImportResult.AlreadyOnShelf(target.id)
        }
        val titles = after.chapters.map { it.title }
        val updates = targets.map { target ->
            val saved = bookmarks(target.id)
            books.openLocal(target).use { before ->
                val mapped = remapLocalRevision(target, before, after, saved, rules)
                LocalBookUpdate(
                    target, file, title, author, hash, File(checkNotNull(target.localPath)).length(), copy.length(),
                    before.chapters.size, before.chapters.lastOrNull()?.title.orEmpty(),
                    before.chapters.getOrNull(target.readChapterIndex)?.title.orEmpty(), titles, saved, mapped,
                )
            }
        }
        return LocalImportResult.AlreadyOnShelf(targets.first().id, updates)
    }

    private suspend fun bookmarks(id: String) = marks.getByBook(id).sortedBy { it.id }

    private suspend fun copyDocument(uri: Uri, dest: File): String {
        val job = currentCoroutineContext()
        val hash = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { out ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    job.ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    hash.update(buffer, 0, count)
                    out.write(buffer, 0, count)
                }
            }
        } ?: error("无法读取所选文件")
        return hash.digest().toHexString()
    }

    private suspend fun checkedBook(item: LocalBookUpdate): BookEntity {
        val old = item.book
        val fresh = bookDao.getById(old.id)
        check(fresh != null && fresh.isLocalOriginal() && !fresh.hidden && fresh.type == old.type &&
            fresh.localPath == old.localPath && fresh.localFileHash == old.localFileHash &&
            fresh.title == old.title && fresh.author == old.author &&
            fresh.readChapterIndex == old.readChapterIndex && fresh.readCharOffset == old.readCharOffset &&
            fresh.readAt == old.readAt && bookmarks(old.id) == item.originalMarks
        ) { "书籍、进度或书签已变化，请重新检查" }
        return fresh
    }

    /** 调用方已与本地导入、阅读和朗读互斥。先完整验证独立副本，最后一次事务切换所有引用。 */
    suspend fun commit(item: LocalBookUpdate, chapter: Int, trace: DiagnosticTrace) {
        require(chapter in item.chapters.indices && (item.mappedChapter == null || chapter == item.mappedChapter))
        val old = checkedBook(item)
        trace.stage = "copy"
        val id = old.id
        val key = UUID.randomUUID().toString()
        val dir = File(context.filesDir, "books").apply { mkdirs() }
        val covers = File(context.filesDir, "covers").apply { mkdirs() }
        val dest = File(dir, "$key.${item.file.extension}")
        val cover = File(covers, "$key.img")
        val part = File.createTempFile("revision-", ".part", context.cacheDir)
        try {
            check(copyDocument(item.uri, part) == item.fileHash) { "所选文件已变化，请重新检查" }
            check(part.renameTo(dest)) { "无法保存书籍文件" }
            val chapters: List<ChapterEntity>
            val intro: String?
            val coverPath: String?
            trace.stage = "remap"
            parsers.openForReplacement(dest).use { after ->
                check(after.chapters.map { it.title } == item.chapters) { "目录已变化，请重新检查" }
                val verified = books.openLocal(old).use { before ->
                    remapLocalRevision(old, before, after, item.originalMarks, rules)
                }
                check(verified == item.mapping) { "阅读位置或规则已变化，请重新检查" }
                if (verified.chapterIndex == null) after.loadChapter(chapter)
                chapters = after.chapters.map { ChapterEntity(id, it.index, it.title) }
                intro = after.metadata.description?.htmlToPlainText()
                coverPath = after.metadata.cover?.let {
                    cover.writeBytes(it.data)
                    cover.absolutePath
                }
            }
            val mapped = item.mapping
            trace.stage = "transaction"
            trace["commit"] = "unknown"
            db.withWriteTransaction {
                val fresh = checkedBook(item)
                check(rules.localRuleSnapshot(fresh.title, id) == mapped.ruleSnapshot) { "净化规则已变化，请重新检查" }
                val now = System.currentTimeMillis()
                // 文件、书架操作和阅读进度分别裁决。自动迁移不算翻页，手选续读章节才发出新进度。
                val readAt = if (mapped.chapterIndex != null) fresh.readAt else {
                    val action = ProgressWriteOrder.next(id)
                    ProgressWriteOrder.after(id, action, fresh.readAt, now).also {
                        check(it != Long.MIN_VALUE) { "阅读位置已变化，请重新检查" }
                    }
                }
                bookDao.update(fresh.copy(
                    localPath = dest.absolutePath, localFileHash = item.fileHash,
                    localFileUpdatedAt = fresh.nextFileUpdate(now),
                    coverPath = coverPath, intro = intro ?: fresh.intro,
                    totalChapters = chapters.size, latestChapterTitle = chapters.last().title,
                    readAt = readAt, readChapterIndex = chapter, readCharOffset = if (mapped.chapterIndex == null) 0 else mapped.charOffset,
                    nativeChapterUrl = null, nativeTextHash = null, pendingChapterTitle = null,
                ))
                db.chapterDao().deleteByBook(id)
                db.chapterDao().upsertAll(chapters)
                if (mapped.bookmarks != item.originalMarks) {
                    check(mapped.bookmarks.map { it.id }.toSet() == item.originalMarks.map { it.id }.toSet())
                    marks.deleteByBook(id)
                    mapped.bookmarks.forEach { check(marks.insert(it) != -1L) { "书签位置冲突，已保留原书" } }
                }
            }
        } finally {
            // Room 在提交后也可能收到取消，不能靠是否抛异常决定清理哪一份。
            withContext(NonCancellable) {
                part.delete()
                val referenced = bookDao.countByLocalPath(dest.absolutePath) != 0
                if (trace.stage == "transaction") trace["commit"] = if (referenced) "applied" else "rolled_back"
                if (!referenced) {
                    parsers.evictCaches(dest)
                    dest.delete()
                    cover.delete()
                } else if (bookDao.countByLocalPath(checkNotNull(old.localPath)) == 0) {
                    books.deleteLocalFiles(old, keepCustomCover = true)
                }
            }
        }
    }
}

internal fun BookEntity.nextFileUpdate(now: Long): Long {
    check(localFileUpdatedAt < Long.MAX_VALUE - 1) { "书籍版本时间异常，请检查同步数据" }
    return maxOf(now, localFileUpdatedAt + 1)
}

internal fun localImportTitle(type: Int, displayName: String, book: BookHandle): String {
    val fallback = displayName.substringBeforeLast('.').trim()
    if (type == BookType.LOCAL_TXT) return fallback.ifBlank { "未命名" }
    return book.metadata.title.takeIf { it.isNotBlank() && it != "未命名" }
        ?: fallback.ifBlank { "未命名" }
}
