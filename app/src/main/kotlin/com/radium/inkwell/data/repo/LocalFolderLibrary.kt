package com.radium.inkwell.data.repo

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private const val FAILURE_RETRY_MS = 24 * 60 * 60_000L

/** 目录授权与已处理文件只保存在本机，不进入 WebDAV。已处理记录保留，避免删书后又被自动加入。 */
@Serializable
data class WatchedFolder(
    val uri: String,
    val name: String,
    val groupByFolder: Boolean,
    val enabled: Boolean = true,
    val seen: Set<String> = emptySet(),
    val status: String = "等待扫描",
    /** 与已处理和主动排除的文件分开，按文档 URI 记录，老版本的目录配置默认没有失败记录。 */
    val failures: Map<String, FolderImportFailure> = emptyMap(),
)

@Serializable
data class FolderImportFailure(val size: Long, val lastModified: Long?, val attemptedAt: Long) {
    /** 临时不可读的文件也能恢复。修改过或系统时间回拨时立即重试。 */
    internal fun shouldWait(book: FolderBook, now: Long): Boolean =
        book.size == size && book.lastModified == lastModified && now - attemptedAt in 0 until FAILURE_RETRY_MS
}

/** 便于验证升级、重启后仍保留扫描范围和排除记录。 */
internal object FolderLibraryState {
    private val json = Json { ignoreUnknownKeys = true }
    fun decode(raw: String): List<WatchedFolder> = json.decodeFromString(raw)
    fun encode(folders: List<WatchedFolder>): String = json.encodeToString(folders)
}

data class FolderImportSummary(
    val added: Int, val skipped: Int, val failed: Int,
    val updates: List<LocalBookUpdate> = emptyList(),
) {
    val message: String get() = "新增 $added 本，跳过 $skipped 本" + if (failed > 0) "，失败 $failed 本" else ""
}

class LocalFolderLibrary(
    private val context: Context,
    private val scanner: LocalFolderScanner,
    private val books: BookRepository,
) {
    private val prefs = context.getSharedPreferences("local_folder_library", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val _folders = MutableStateFlow(readFolders())
    val folders = _folders.asStateFlow()

    private fun readFolders(): List<WatchedFolder> = runCatching {
        FolderLibraryState.decode(prefs.getString("folders", "[]") ?: "[]")
    }.getOrDefault(emptyList())

    private fun save(folders: List<WatchedFolder>) {
        if (folders == _folders.value) return
        check(prefs.edit().putString("folders", FolderLibraryState.encode(folders)).commit()) { "无法保存目录配置" }
        _folders.value = folders
    }

    suspend fun setEnabled(uri: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock { save(_folders.value.map { if (it.uri == uri) it.copy(enabled = enabled) else it }) }
    }

    suspend fun remove(uri: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            save(_folders.value.filterNot { it.uri == uri })
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    suspend fun importSelection(
        tree: Uri, name: String, selected: List<FolderBook>, all: List<FolderBook>,
        groupByFolder: Boolean, watch: Boolean, truncated: Boolean,
    ): FolderImportSummary = withContext(Dispatchers.IO) {
        require(!watch || !truncated) { "扫描未完成，请选择更小的子目录开启自动扫描" }
        mutex.withLock {
            val old = _folders.value.firstOrNull { it.uri == tree.toString() }
            if (watch) {
                // 授权失败时保留手动导入入口，由界面明确报告，不能假装已开启自动扫描。
                context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val selectedIds = selected.mapTo(HashSet()) { it.uri.toString() }
                val ignored = all.map { it.uri.toString() }.filterNot { it in selectedIds }
                val config = WatchedFolder(
                    tree.toString(), name, groupByFolder,
                    seen = old?.seen.orEmpty() + ignored,
                    failures = old?.failures.orEmpty().filterKeys { it in selectedIds },
                )
                save(_folders.value.filterNot { it.uri == config.uri } + config)
            } else if (old != null && !truncated) {
                save(_folders.value.map { if (it.uri == old.uri) it.copy(enabled = false) else it })
            }
            val (summary, processed, failed, categories) = importBatch(name, selected, groupByFolder, checkUpdates = true)
            if (failed.isNotEmpty()) UsageLog.event(
                "bookshelf.folder_import.result", "folder_ref" to UsageLog.reference(tree.toString()),
                "watch" to watch, "added" to summary.added, "skipped" to summary.skipped,
                "failed" to summary.failed, "failure_categories" to categories.joinToString(","),
            )
            if (watch || old != null) save(_folders.value.map {
                if (it.uri != tree.toString()) return@map it
                // 开启自动扫描后会马上再扫一次，手动导入已提示过的失败也要记住。
                val remaining = if (watch) emptyMap() else it.failures - processed
                it.copy(
                    seen = it.seen + processed,
                    status = summary.message,
                    failures = remaining + failed.filterKeys { uri -> uri !in it.seen },
                )
            })
            summary
        }
    }

    private data class Batch(
        val summary: FolderImportSummary,
        val processed: Set<String>,
        val failures: Map<String, FolderImportFailure>,
        val failureCategories: Set<String>,
    )

    private suspend fun importBatch(
        name: String, entries: List<FolderBook>, grouped: Boolean, checkUpdates: Boolean = false,
    ): Batch {
        var added = 0
        var skipped = 0
        val failed = mutableMapOf<String, FolderImportFailure>()
        val failureCategories = mutableSetOf<String>()
        val processed = HashSet<String>()
        val updates = mutableListOf<LocalBookUpdate>()
        for (entry in entries) {
            try {
                val initialGroup = if (grouped) FolderBooks.groupName(name, entry.folder) else null
                val result = books.importLocalBook(entry.uri, initialGroup, entry.name, checkUpdates, entry.folder).getOrThrow()
                when (result) {
                    is LocalImportResult.Added -> added++
                    is LocalImportResult.AlreadyOnShelf -> if (result.updates.isEmpty()) skipped++ else updates += result.updates
                }
                processed += entry.uri.toString()
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                failureCategories += when (e) {
                    is AmbiguousTxtImportException -> "ambiguous_txt"
                    is SecurityException -> "permission"
                    is java.io.FileNotFoundException -> "not_found"
                    is java.io.IOException -> "io"
                    else -> "other"
                }
                failed[entry.uri.toString()] = FolderImportFailure(entry.size, entry.lastModified, System.currentTimeMillis())
            }
        }
        return Batch(FolderImportSummary(added, skipped, failed.size, updates), processed, failed, failureCategories)
    }

    /** 回到前台只提示新失败。「立即扫描」跳过等待期，并报告本轮的全部失败。 */
    suspend fun scan(manual: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        mutex.lock()
        try {
            val messages = ArrayList<String>()
            for (folder in _folders.value.filter { it.enabled }) {
                // 只记录本次操作的统计和进程内匿名引用，不写文件名、文档 URI 或异常原文。
                fun logResult(outcome: String, notify: Boolean, vararg fields: Pair<String, Any?>) {
                    UsageLog.event(
                        "bookshelf.folder_scan.result", "folder_ref" to UsageLog.reference(folder.uri),
                        "manual" to manual, "outcome" to outcome, "notify" to notify, *fields,
                    )
                }
                try {
                    val scan = scanner.scan(Uri.parse(folder.uri), maxBooks = 10000, maxDepth = 32)
                    val failures = mutableMapOf<String, FolderImportFailure>()
                    val now = System.currentTimeMillis()
                    val pending = scan.books.filter { entry ->
                        val uri = entry.uri.toString()
                        if (uri in folder.seen) return@filter false
                        val previous = folder.failures[uri]
                        if (manual || previous == null || !previous.shouldWait(entry, now)) return@filter true
                        failures[uri] = previous
                        false
                    }
                    val (summary, processed, failed, categories) = importBatch(folder.name, pending, folder.groupByFolder)
                    failures.putAll(failed)
                    val warning = if (scan.truncated) "，目录过大，扫描未完成，请选择更小的子目录" else ""
                    val status = summary.copy(failed = failures.size).message + warning
                    val seen = if (processed.isEmpty()) folder.seen else folder.seen + processed
                    // 截断时，没走到的旧失败保留用于去重，但不能算作这次看见的失败。完整扫描才清掉已删除项。
                    val remembered = if (scan.truncated) folder.failures - processed + failures else failures
                    val next = folder.copy(seen = seen, status = status, failures = remembered)
                    save(_folders.value.map { if (it.uri == folder.uri) next else it })
                    // 比较具体文件，避免一批新文件失败数恰好相同时漏报。静默重试的旧失败不带进新书提示。
                    val notifyFailed = if (manual) summary.failed else failed.keys.count { it !in folder.failures }
                    // 达到上限时每轮列到的文件可能不同，数量变化不需要重复提示目录过大。
                    val warnLimit = scan.truncated && (manual || !folder.status.endsWith(warning))
                    val notify = summary.added > 0 || notifyFailed > 0 || warnLimit
                    if (notify) {
                        messages += "${folder.name}：${summary.copy(failed = notifyFailed).message}$warning"
                    }
                    logResult(
                        if (scan.truncated) "truncated" else "complete", notify,
                        "found" to scan.books.size, "added" to summary.added, "skipped" to summary.skipped,
                        "failed" to summary.failed, "notify_failed" to notifyFailed, "previous" to folder.failures.size,
                        "remembered" to remembered.size, "failure_categories" to categories.joinToString(","),
                    )
                } catch (e: CancellationException) { throw e
                } catch (e: FolderLoadingException) {
                    // 等下一次前台扫描，保留整份上次结果。手动扫描要明确告知未完成。
                    if (manual) messages += "${folder.name}：${e.message}"
                    logResult("loading", manual)
                } catch (_: SecurityException) {
                    save(_folders.value.map { if (it.uri == folder.uri) it.copy(enabled = false, status = "目录授权失效，请重新添加") else it })
                    messages += "${folder.name}：目录授权失效，请重新添加"
                    logResult("permission", true)
                } catch (e: Exception) {
                    val status = "扫描失败：${e.message?.take(80) ?: "无法读取目录"}"
                    save(_folders.value.map { if (it.uri == folder.uri) it.copy(status = status) else it })
                    val notify = manual || status != folder.status
                    if (notify) messages += "${folder.name}：$status"
                    logResult("error", notify, "error" to e.javaClass.simpleName)
                }
            }
            messages
        } finally { mutex.unlock() }
    }
}
