package com.radium.inkwell.data.repo

import com.radium.inkwell.util.DiagnosticTrace

import com.radium.inkwell.core.webdav.WebDavClient
import com.radium.inkwell.data.db.dao.BookDao
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.util.UsageLog
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

data class BookFileBackupItem(
    val bookId: String,
    val title: String,
    val extension: String,
    val size: Long,
    val remoteName: String? = null,
    val shelfHash: String? = null,
    /** 备份到云端时为空。未核实或其他版本必须逐本选择，不能混入全选。 */
    val version: RestoreVersion? = null,
) {
    val key: String get() = remoteName ?: bookId
    val canSelectAll: Boolean get() = version == null || version == RestoreVersion.MATCH
}

enum class RestoreVersion { MATCH, UNVERIFIED, OTHER, BLOCKED }

class LocalBookBackupRepository(
    private val webDav: WebDavRepository,
    private val bookDao: BookDao,
    private val books: BookRepository,
) {
    suspend fun list(restore: Boolean): List<BookFileBackupItem> = list(restore, null)

    internal suspend fun list(restore: Boolean, trace: DiagnosticTrace?): List<BookFileBackupItem> = withContext(Dispatchers.IO) {
        trace?.stage = "shelf"
        val visible = bookDao.getAllVisible()
        val shelf = visible.filter { it.canBackUpFile() }.associateBy { it.id }
        trace?.set("eligible", shelf.size)
        trace?.set("visible", visible.size)
        val items = if (restore) {
            trace?.stage = "remote"
            val client = webDav.bookFilesClient()
            val names = try {
                client.list(DIRECTORY)
            } catch (e: WebDavClient.WebDavException) {
                if (e.code != 409) throw e
                trace?.set("no_directory", true)
                emptyList()
            }
            trace?.set("remote", names.size)
            trace?.stage = "filter"
            val canChange = mutableMapOf<String, Boolean>()
            names.distinct().mapNotNull { name ->
                val remote = RemoteBookFile.parse(name) ?: return@mapNotNull null
                val book = shelf[remote.bookId] ?: return@mapNotNull null
                if (book.existingFile() != null || book.type != localBookTypeForExtension(remote.extension)) return@mapNotNull null
                val version = when {
                    book.localFileHash == null -> RestoreVersion.UNVERIFIED
                    book.localFileHash == remote.hash -> RestoreVersion.MATCH
                    canChange.getOrPut(book.id) { books.canRestoreOtherVersion(book) } -> RestoreVersion.OTHER
                    else -> RestoreVersion.BLOCKED
                }
                BookFileBackupItem(book.id, book.title, remote.extension, remote.size, name, book.localFileHash, version)
            }
        } else {
            trace?.stage = "filter"
            shelf.values.mapNotNull { book ->
                val file = book.existingFile() ?: return@mapNotNull null
                val extension = file.extension.lowercase()
                if (book.type != localBookTypeForExtension(extension)) return@mapNotNull null
                BookFileBackupItem(book.id, book.title, extension, file.length(), shelfHash = book.localFileHash)
            }
        }
        trace?.set("items", items.size)
        trace?.set("blocked", items.count { it.version == RestoreVersion.BLOCKED })
        items.sortedWith(compareBy({ it.title }, { it.key }))
    }

    suspend fun transfer(
        restore: Boolean,
        items: List<BookFileBackupItem>,
        onResult: (BookFileBackupItem, String?) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val started = TimeSource.Monotonic.markNow()
        var outcome = "cancelled"
        var operationError: String? = null
        var succeeded = 0
        var hidden = 0
        val failures = mutableMapOf<String, Int>()
        try {
            // 旧版未存哈希的原件先补指纹，再同步书架。单本读取失败和传输失败一样单独报告。
            val prepared = mutableMapOf<String, Result<String>>()
            if (!restore) for (item in items) {
                if (item.shelfHash != null) continue
                prepared[item.bookId] = try {
                    val book = bookForTransfer(item.bookId)
                    check(book.localFileHash == null) { "本机文件版本已变更，请重新打开备份列表" }
                    val hash = checkNotNull(book.existingFile()) { "本机原文件已移除" }.sha256()
                    books.recordBackupHash(book, hash)
                    Result.success(hash)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
            // 恢复也要先合并书架，否则一个过期的空占位能用异版覆盖另一台设备刚同步的阅读记录。
            val client = webDav.bookFilesClient(syncShelf = true)
            if (!restore) {
                client.mkcol("inkwell")
                client.mkcol(DIRECTORY)
            }
            for (item in items) {
                ensureActive()
                val error = try {
                    if (restore) restore(client, item) else backup(client, item, prepared[item.bookId]?.getOrThrow())
                    succeeded++
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: HiddenBookFileException) {
                    hidden++
                    e.message
                } catch (e: Exception) {
                    val category = syncErrorCategory(e)
                    failures[category] = (failures[category] ?: 0) + 1
                    describeSyncError(e)
                }
                onResult(item, error)
            }
            outcome = when {
                failures.isNotEmpty() -> if (succeeded > 0) "partial" else "failed"
                hidden > 0 -> if (succeeded > 0) "partial" else "skipped"
                else -> "ok"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            outcome = "failed"
            operationError = syncErrorCategory(e)
            throw e
        } finally {
            UsageLog.event(
                "webdav.book_files.result", "operation" to if (restore) "restore" else "backup",
                "outcome" to outcome, "duration_ms" to started.elapsedNow().inWholeMilliseconds,
                "requested" to items.size, "succeeded" to succeeded,
                "skipped_hidden" to hidden, "failed" to failures.values.sum(),
                "error_category" to operationError,
                "failure_categories" to failures.entries.joinToString(",") { "${it.key}=${it.value}" },
            )
        }
    }

    private suspend fun backup(client: WebDavClient, item: BookFileBackupItem, preparedHash: String?) {
        val book = bookForTransfer(item.bookId)
        check(book.localFileHash == (preparedHash ?: item.shelfHash)) { "本机文件版本已变更，请重新打开备份列表" }
        val file = checkNotNull(book.existingFile()) { "本机原文件已移除" }
        check(file.extension.equals(item.extension, ignoreCase = true)) { "本机文件格式已变更，请重新打开备份列表" }
        val hash = preparedHash ?: file.sha256()
        check(hash == book.localFileHash) { "本机原文件校验失败，请检查书籍版本" }
        val name = RemoteBookFile(item.bookId, item.extension, file.length(), hash).name
        // 大文件校验期间书架仍可通过同步更新，发出 PUT 前再检查当前状态。
        check(bookForTransfer(item.bookId).localPath == file.path) { "本机原文件已变更，请重新打开备份列表" }
        client.putFileIfAbsent("$DIRECTORY/$name", file)
    }

    private suspend fun restore(client: WebDavClient, item: BookFileBackupItem) {
        val remote = checkNotNull(RemoteBookFile.parse(item.remoteName.orEmpty()))
        check(remote.bookId == item.bookId) { "云端文件与书架条目不匹配" }
        val book = bookForTransfer(item.bookId)
        check(book.localFileHash == item.shelfHash) { "书架版本已变更，请重新打开恢复列表" }
        if (book.localFileHash != null && book.localFileHash != remote.hash) {
            check(item.version == RestoreVersion.OTHER && books.canRestoreOtherVersion(book)) {
                "此版本与阅读记录不匹配，请选择书架对应版本"
            }
        }
        books.restoreLocalBook(item.bookId, remote.extension, book) { dest ->
            client.downloadFile("$DIRECTORY/${remote.name}", dest, remote.size)
            check(dest.sha256() == remote.hash) { "云端文件校验失败" }
        }
    }

    private suspend fun bookForTransfer(id: String): BookEntity {
        val book = bookDao.getById(id)
        if (book?.hidden == true) throw HiddenBookFileException()
        return checkNotNull(book?.takeIf { it.canBackUpFile() }) { "书架条目已变更，请重新打开书籍列表" }
    }

    companion object {
        const val DIRECTORY = "inkwell/books"
    }
}

internal class HiddenBookFileException : IllegalStateException("此书已移入隐藏书架，已跳过")

internal fun BookEntity.canBackUpFile(): Boolean =
    inShelf && !deleted && !hidden && type in BookType.LOCAL_TXT..BookType.LOCAL_MOBI && BOOK_ID.matches(id)

private fun BookEntity.existingFile(): File? = localPath?.let(::File)?.takeIf { it.isFile }

private const val BOOK_ID_PATTERN = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}"
private val BOOK_ID = Regex(BOOK_ID_PATTERN)
internal val LOCAL_FILE_HASH = Regex("[0-9a-f]{64}")

// 内容放进文件名，同一本书的同一份字节可重试，不同版本则各自保留。
internal data class RemoteBookFile(val bookId: String, val extension: String, val size: Long, val hash: String) {
    val name: String get() = "$bookId-$size-$hash.$extension"

    companion object {
        private val pattern = Regex("($BOOK_ID_PATTERN)-(0|[1-9][0-9]{0,18})-($LOCAL_FILE_HASH)\\.([a-z0-9]+)")

        fun parse(name: String): RemoteBookFile? {
            val match = pattern.matchEntire(name) ?: return null
            val (id, length, hash, extension) = match.destructured
            if (localBookTypeForExtension(extension) == null) return null
            return RemoteBookFile(id, extension, length.toLongOrNull() ?: return null, hash)
        }
    }
}

internal suspend fun File.sha256(): String = withContext(Dispatchers.IO) {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().use { input ->
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    digest.digest().toHexString()
}
