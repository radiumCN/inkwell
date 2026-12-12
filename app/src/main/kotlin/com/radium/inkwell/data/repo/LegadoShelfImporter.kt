package com.radium.inkwell.data.repo

import android.content.Context
import android.net.Uri
import androidx.room3.withWriteTransaction
import com.radium.inkwell.core.migration.LegadoBackup
import com.radium.inkwell.core.migration.LegadoBackupParser
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.entity.BookEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class ShelfImportPreview(
    val uri: Uri,
    val backup: LegadoBackup,
    val items: List<ShelfImportItem>,
    val folder: FolderScan? = null,
    val includeSources: Boolean = false,
    val rules: Map<String, BookSourceRule> = emptyMap(),
)

internal data class ShelfImportSummary(
    val added: Int,
    val merged: Int,
    val skipped: Int,
    val sources: Int,
    val missing: Int,
    val failed: List<String>,
)

/** 只在本机解析，预览不写库。网书和 WebDAV 新恢复的书一样，第一次阅读时才获取目录。 */
class LegadoShelfImporter(
    private val context: Context,
    private val db: InkwellDb,
    private val books: BookRepository,
    private val sources: BookSourceRepository,
    private val scanner: LocalFolderScanner,
) {
    private val dao get() = db.bookDao()

    private fun read(uri: Uri, includeSources: Boolean) =
        requireNotNull(context.contentResolver.openInputStream(uri)) { "无法打开备份，请重新选择文件" }
            .use { LegadoBackupParser.parse(it, context.cacheDir, includeSources) }

    internal suspend fun preview(uri: Uri): ShelfImportPreview = withContext(Dispatchers.IO) {
        val backup = read(uri, false)
        require(backup.books.isNotEmpty()) { "备份中没有可迁移的文本小说" }
        val items = planShelfImport(
            uniqueShelfBooks(backup.books), dao.getShelfImportCandidates(), db.bookSourceDao().getAllIds().toSet(), emptyList(),
        )
        ShelfImportPreview(uri, backup, items)
    }

    internal suspend fun matchFolder(preview: ShelfImportPreview, uri: Uri): ShelfImportPreview = withContext(Dispatchers.IO) {
        val folder = scanner.scan(uri, maxBooks = 10_000, maxDepth = 32)
        val items = planShelfImport(
            preview.items.map { it.book }, dao.getShelfImportCandidates(), db.bookSourceDao().getAllIds().toSet(), folder.books,
        )
        preview.copy(folder = folder, items = items)
    }

    internal suspend fun withSources(preview: ShelfImportPreview): ShelfImportPreview = withContext(Dispatchers.IO) {
        val backup = read(preview.uri, true)
        require(backup.books == preview.backup.books) { "备份已变更，请重新选择文件" }
        val missing = preview.items.filter { it.needsSource }.mapTo(hashSetOf()) { it.book.origin }
        val rules = sources.previewShelfSources(backup.sourcesJson.orEmpty(), missing)
        preview.copy(includeSources = true, rules = rules)
    }

    internal suspend fun import(
        preview: ShelfImportPreview,
        selected: Set<Int>,
        progress: (Int) -> Unit,
    ): ShelfImportSummary = withContext(Dispatchers.IO) {
        val items = preview.items.filterIndexed { index, item -> index in selected && item.selectable }
        val network = items.filterNot { it.book.isLocal }
        val local = items.filter { it.book.isLocal }
        var added = 0
        var merged = 0
        var missing = 0
        val failed = mutableListOf<String>()
        var sourceCount = 0
        if (network.isNotEmpty()) db.withWriteTransaction {
            val origins = network.filter { it.needsSource }.mapTo(hashSetOf()) { it.book.origin }
            val currentIds = db.bookSourceDao().getAllIds().toSet()
            if (preview.includeSources) {
                val required = preview.rules.filterKeys { it in origins && shelfSourceId(it, currentIds) == null }
                sourceCount = sources.addShelfSources(required.values.toList())
            }
            val ids = if (sourceCount == 0) currentIds else db.bookSourceDao().getAllIds().toSet()
            val matching = network.map { it.book.origin }.distinct().associateWith { shelfSourceId(it, ids) }
            val now = System.currentTimeMillis()
            for ((index, item) in network.withIndex()) {
                currentCoroutineContext().ensureActive()
                val book = item.book
                val source = matching[book.origin]
                val candidate = book.asShelfBook(source ?: book.origin, now)
                val old = dao.getById(item.existingId ?: candidate.id)
                when {
                    old == null && item.existingId == null -> {
                        dao.upsert(candidate)
                        added++
                        if (source == null) missing++
                    }
                    old != null && merge(old, item, now) -> {
                        if (item.restore) added++ else merged++
                        if (old.sourceId !in ids) missing++
                    }
                    else -> failed += book.title
                }
                if (index % 25 == 0) progress(index + 1)
            }
        }
        // 文件复制、解包不占 Room 写锁，单本失败可继续导入余下的书。
        for ((index, item) in local.withIndex()) {
            currentCoroutineContext().ensureActive()
            try {
                val result = item.file?.let { file ->
                    if (item.existingId != null) {
                        books.recoverLocalBook(item.existingId, file.uri)
                        LocalImportResult.AlreadyOnShelf(item.existingId)
                    } else books.importLocalBook(
                        file.uri, selectedDisplayName = file.name,
                        expectedBookKey = bookKey(item.book.title, item.book.author),
                    ).getOrThrow()
                }
                val id = requireNotNull(result?.bookId ?: item.existingId)
                val success = db.withWriteTransaction {
                    dao.getById(id)?.let { merge(it, item, System.currentTimeMillis()) } == true
                }
                if (!success) failed += item.book.title
                else if (result is LocalImportResult.Added && item.existingId == null) added++ else merged++
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed += item.book.title
            }
            progress(network.size + index + 1)
        }
        ShelfImportSummary(
            added, merged, preview.backup.skippedCount + preview.backup.books.size - items.size,
            sourceCount, missing, failed,
        )
    }

    private suspend fun merge(old: BookEntity, item: ShelfImportItem, now: Long): Boolean {
        // 预览之后发生的移出、删除或隐藏不能被本次确认撤销。
        if (old.hidden || old.shelfImportStatus() != item.status) return false
        if (item.book.isLocal) {
            if (!old.hasLocalFile()) return false
            if (bookKey(old.title, old.author) != bookKey(item.book.title, item.book.author)) return false
        }
        val toc = if (old.readAt == 0L && old.readChapterIndex == 0 && old.readCharOffset == 0) {
            db.chapterDao().getTocRows(old.id)
        } else emptyList()
        val updated = old.mergeShelfMetadata(item.book, toc, now)
        val merged = if (item.restore) updated.copy(
            deleted = false, inShelf = true, removedFromShelf = false, updatedAt = now,
            // 删除时已清空章节，第一次阅读要重新获取目录，但不能覆盖保留的进度。
            pendingChapterTitle = if (old.deleted) updated.pendingChapterTitle.orEmpty() else updated.pendingChapterTitle,
        ) else updated
        if (merged != old) dao.update(merged)
        return true
    }
}
