package com.radium.inkwell.data.repo

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import com.radium.inkwell.util.DiagnosticTrace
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
data class FolderImportFailure(
    val size: Long,
    val lastModified: Long?,
    val attemptedAt: Long,
    val name: String = "",
    val folder: String = "",
    val diagnostic: ImportDiagnostic? = null,
    val alternateUri: String? = null,
) {
    /** 临时不可读的文件也能恢复。修改过或系统时间回拨时立即重试。 */
    internal fun shouldWait(book: FolderBook, now: Long): Boolean =
        book.size == size && book.lastModified == lastModified && now - attemptedAt in 0 until FAILURE_RETRY_MS
}

/** 便于验证升级、重启后仍保留扫描范围和排除记录。 */
internal object FolderLibraryState {
    private val json = Json { ignoreUnknownKeys = true }
    fun decode(raw: String): List<WatchedFolder> = json.decodeFromString(raw)
    fun encode(folders: List<WatchedFolder>): String = json.encodeToString(folders)
    fun decodeReport(raw: String): ImportReport = json.decodeFromString(raw)
    fun encodeReport(report: ImportReport): String = json.encodeToString(report)
}

data class FolderImportSummary(
    val added: Int, val skipped: Int, val failed: Int,
    val updates: List<LocalBookUpdate> = emptyList(),
    val reviews: Int = 0,
    val report: ImportReport? = null,
) {
    val message: String get() = "新增 $added 本，跳过 $skipped 本" + if (failed > 0) "，失败 $failed 本" else ""
    val counts: String get() = buildList {
        add("已导入 $added 本")
        if (skipped > 0) add("跳过 $skipped 本")
        if (reviews > 0) add("$reviews 本待确认更新")
        if (failed > 0) add("$failed 本失败")
    }.joinToString("，")
    val details: String get() = "共 ${added + skipped + reviews + failed} 本，$counts"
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
    private val _recent = MutableStateFlow(runCatching {
        prefs.getString("recent", null)?.let(FolderLibraryState::decodeReport)
    }.getOrNull())
    internal val recent = _recent.asStateFlow()

    private fun saveRecent(report: ImportReport?) {
        if (report == _recent.value) return
        check(prefs.edit().putString("recent", report?.let(FolderLibraryState::encodeReport)).commit()) {
            "无法保存导入失败明细"
        }
        _recent.value = report
    }

    // 单文件选择和树授权对同一文档使用不同 URI。只用提供方和文档 ID 认领，不能按文件名销账。
    private fun clearResolved(processed: Set<String>) {
        if (processed.isEmpty() || (_recent.value == null && _folders.value.none { it.failures.isNotEmpty() })) return
        fun identity(key: String): String {
            val uri = Uri.parse(key)
            return uri.documentIdOrNull()?.let { "${uri.authority}:$it" } ?: key
        }
        val ids = processed.mapTo(hashSetOf(), ::identity)
        _recent.value?.let { report ->
            val remaining = report.failures.filterKeys { identity(it) !in ids }
            if (remaining.size != report.failures.size) {
                saveRecent(if (remaining.isEmpty()) null else report.copy(failures = remaining, summary = null))
            }
        }
        save(_folders.value.map { folder ->
            val matched = folder.failures.keys.filter { identity(it) in ids }
            if (matched.isEmpty()) folder else folder.afterRetry(matched, folder.failures - matched.toSet())
        })
    }

    private fun WatchedFolder.afterRetry(processed: Collection<String>, remaining: Map<String, FolderImportFailure>) =
        copy(
            seen = seen + processed, failures = remaining,
            status = if (remaining.isEmpty()) "导入失败的文件已处理" else "还有 ${remaining.size} 个文件待处理",
        )

    internal suspend fun importFiles(uris: List<Uri>, traceId: Int = DiagnosticTrace.nextId()): FolderImportSummary = withContext(Dispatchers.IO) {
        mutex.withLock {
            val entries = uris.distinct().map { context.contentResolver.importEntry(it) }
            val batch = books.importBatch("", entries, false, ImportMethod.FILE, traceId = traceId)
            val report = batch.failures.takeIf { it.isNotEmpty() }?.let { ImportReport(it, summary = batch.summary.details) }
            if (report != null) saveRecent(report)
            clearResolved(batch.processed)
            batch.summary.copy(report = report)
        }
    }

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
        traceId: Int = DiagnosticTrace.nextId(),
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
            val batch = books.importBatch(name, selected, groupByFolder, ImportMethod.FOLDER, old?.failures.orEmpty(), traceId = traceId)
            val summary = batch.summary
            val processed = batch.processed
            val failed = batch.failures
            if (failed.isNotEmpty()) UsageLog.event(
                "bookshelf.folder_import.result", "folder_ref" to UsageLog.reference(tree.toString()),
                "watch" to watch, "added" to summary.added, "skipped" to summary.skipped,
                "failed" to summary.failed, "failure_categories" to batch.categories,
            )
            val managed = watch || old != null
            val report = failed.takeIf { it.isNotEmpty() }?.let {
                ImportReport(it, name, groupByFolder, tree.toString().takeIf { managed }, summary.details)
            }
            if (managed) save(_folders.value.map {
                if (it.uri != tree.toString()) return@map it
                // 开启自动扫描后会马上再扫一次，手动导入已提示过的失败也要记住。
                val remaining = if (watch) emptyMap() else it.failures - processed
                it.copy(
                    seen = (it.seen - failed.keys) + processed,
                    status = summary.message,
                    failures = remaining + failed,
                )
            }) else if (report != null) saveRecent(report)
            clearResolved(processed)
            summary.copy(report = report)
        }
    }

    /** 在 IO 线程确认临时授权是否仍有效。老版本的失败条目尽量从提供方补回文件名。 */
    internal suspend fun openReport(report: ImportReport): ImportReview? = withContext(Dispatchers.IO) {
        val current = currentFailures(report)
        // 树授权覆盖整棵子树，避免大目录为每个子文件各调用一次系统服务。
        val treeGranted = report.watchedUri?.let { hasReadGrant(Uri.parse(it)) } == true
        val blocked = mutableSetOf<String>()
        val entries = report.failures.mapNotNull { (key, old) ->
            val failure = current[key]?.takeIf { it == old || report.watchedUri != null } ?: return@mapNotNull null
            val uri = Uri.parse(failure.alternateUri ?: key)
            val covered = treeGranted && failure.alternateUri == null
            if (!covered && uri.scheme == "content" && !hasReadGrant(uri)) blocked += key
            val entry = if (failure.name.isEmpty() && key !in blocked) {
                context.contentResolver.importEntry(uri, failure.asEntry(key))
            } else failure.asEntry(key)
            key to failure.copy(name = entry.name)
        }.toMap()
        if (entries.isEmpty()) return@withContext null
        val summary = report.summary.takeIf { entries.size == report.failures.size }
        ImportReview(report.copy(failures = entries, summary = summary), blocked)
    }

    private fun currentFailures(report: ImportReport) = if (report.watchedUri == null) {
        _recent.value?.failures.orEmpty()
    } else _folders.value.firstOrNull { it.uri == report.watchedUri }?.failures.orEmpty()

    private fun hasReadGrant(uri: Uri): Boolean = context.checkUriPermission(
        uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION,
    ) == PackageManager.PERMISSION_GRANTED

    internal suspend fun retry(
        review: ImportReview, keys: List<String>, replacement: Uri?,
    ): ImportBatch = withContext(Dispatchers.IO) {
        mutex.withLock {
            val report = review.report
            val current = currentFailures(report)
            require(keys.isNotEmpty() && (replacement == null || keys.size == 1))
            // 从系统选择器回来时可能已完成自动扫描。只允许重试眼前这一次失败，不能重新加入已处理或移除的书。
            check(keys.all { key ->
                val last = current[key]
                last != null && key !in review.resolved && last.attemptedAt == report.failures[key]?.attemptedAt
            }) { "导入记录已更新，请重新打开明细" }
            val entries = keys.map { key ->
                val file = report.failures.getValue(key)
                val old = file.asEntry(key)
                val entry = context.contentResolver.importEntry(replacement ?: old.uri, old)
                if (replacement != null) {
                    // 单文件授权与树授权的 URI 前缀不同，不能直接用字符串比较。
                    val original = Uri.parse(key)
                    val id = original.documentIdOrNull()
                    val sameDocument = original == replacement ||
                        id != null && original.authority == replacement.authority && id == replacement.documentIdOrNull()
                    require(sameDocument || (id == null && report.watchedUri == null && entry.name == old.name)) {
                        "请选择原文件，其他文件请从书架单独导入"
                    }
                }
                entry
            }
            val method = if (report.rootName.isEmpty()) ImportMethod.FILE else ImportMethod.FOLDER
            val batch = books.importBatch(report.rootName, entries, report.grouped, method, current, keys)
            val remaining = current - batch.processed + batch.failures
            if (report.watchedUri == null) {
                saveRecent(if (remaining.isEmpty()) null else report.copy(failures = remaining, summary = null))
            } else {
                save(_folders.value.map { folder ->
                    if (folder.uri != report.watchedUri) folder else folder.afterRetry(batch.processed, remaining)
                })
            }
            clearResolved(batch.processed)
            batch
        }
    }

    /** 回到前台只提示新失败。「立即扫描」跳过等待期，并报告本轮的全部失败。 */
    internal suspend fun scan(manual: Boolean = false, trace: DiagnosticTrace? = null): List<ImportNotice> = withContext(Dispatchers.IO) {
        mutex.lock()
        try {
            val messages = ArrayList<ImportNotice>()
            val allProcessed = mutableSetOf<String>()
            var completed = 0
            var incomplete = 0
            var added = 0
            var failed = 0
            val traceId = trace?.id ?: DiagnosticTrace.nextId()
            for (folder in _folders.value.filter { it.enabled }) {
                // 只记录本次操作的统计和进程内匿名引用，不写文件名、文档 URI 或异常原文。
                fun logResult(outcome: String, notify: Boolean, vararg fields: Pair<String, Any?>) {
                    if (outcome == "complete") completed++ else incomplete++
                    trace?.apply {
                        this["completed"] = completed
                        this["incomplete"] = incomplete
                        this["added"] = added
                        this["failed"] = failed
                        if (incomplete > 0 || failed > 0) this.outcome = "partial"
                    }
                    UsageLog.event(
                        "bookshelf.folder_scan.result", "folder_ref" to UsageLog.reference(folder.uri),
                        "trace_id" to traceId, "outcome" to outcome, "notify" to notify, *fields,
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
                        failures[uri] = if (previous.name.isBlank()) previous.copy(name = entry.name, folder = entry.folder)
                            else previous
                        false
                    }
                    val batch = books.importBatch(
                        folder.name, pending, folder.groupByFolder,
                        if (manual) ImportMethod.SCAN else ImportMethod.AUTO_SCAN, folder.failures, traceId = traceId,
                    )
                    val summary = batch.summary
                    added += summary.added
                    failed += summary.failed
                    val processed = batch.processed
                    val failed = batch.failures
                    failures.putAll(failed)
                    val warning = if (scan.truncated) "，目录过大，扫描未完成，请选择更小的子目录" else ""
                    val status = "已扫描 ${scan.books.size} 本，${failures.size} 本待处理$warning"
                    val seen = if (processed.isEmpty()) folder.seen else folder.seen + processed
                    // 截断时，没走到的旧失败保留用于去重，但不能算作这次看见的失败。完整扫描才清掉已删除项。
                    val remembered = if (scan.truncated) folder.failures - processed + failures else failures
                    val next = folder.copy(seen = seen, status = status, failures = remembered)
                    save(_folders.value.map { if (it.uri == folder.uri) next else it })
                    allProcessed += processed
                    // 比较具体文件，避免一批新文件失败数恰好相同时漏报。静默重试的旧失败不带进新书提示。
                    val notifyFailed = if (manual) summary.failed else failed.keys.count { it !in folder.failures }
                    // 达到上限时每轮列到的文件可能不同，数量变化不需要重复提示目录过大。
                    val warnLimit = scan.truncated && (manual || !folder.status.endsWith(warning))
                    val notify = summary.added > 0 || notifyFailed > 0 || warnLimit
                    if (notify) {
                        messages += ImportNotice(
                            "${folder.name}：${summary.copy(failed = notifyFailed).message}$warning",
                            next.report().takeIf { notifyFailed > 0 },
                        )
                    }
                    logResult(
                        if (scan.truncated) "truncated" else "complete", notify,
                        "found" to scan.books.size, "added" to summary.added, "skipped" to summary.skipped,
                        "failed" to summary.failed, "notify_failed" to notifyFailed, "previous" to folder.failures.size,
                        "remembered" to remembered.size, "failure_categories" to batch.categories,
                    )
                } catch (e: CancellationException) { throw e
                } catch (e: FolderLoadingException) {
                    // 等下一次前台扫描，保留整份上次结果。手动扫描要明确告知未完成。
                    if (manual) messages += ImportNotice("${folder.name}：${e.message}")
                    logResult("loading", manual)
                } catch (_: SecurityException) {
                    save(_folders.value.map { if (it.uri == folder.uri) it.copy(enabled = false, status = "目录授权失效，请重新添加") else it })
                    messages += ImportNotice("${folder.name}：目录授权失效，请重新添加")
                    logResult("permission", true)
                } catch (e: Exception) {
                    val status = "扫描失败：${e.message?.take(80) ?: "无法读取目录"}"
                    save(_folders.value.map { if (it.uri == folder.uri) it.copy(status = status) else it })
                    val notify = manual || status != folder.status
                    if (notify) messages += ImportNotice("${folder.name}：$status")
                    logResult("error", notify, "error" to DiagnosticTrace.category(e))
                }
            }
            clearResolved(allProcessed)
            messages
        } finally { mutex.unlock() }
    }
}
