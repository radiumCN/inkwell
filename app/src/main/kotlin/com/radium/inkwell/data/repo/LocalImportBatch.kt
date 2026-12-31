package com.radium.inkwell.data.repo

import android.net.Uri
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable

/** 手动导入只保存最近一批的失败文件。已管理目录直接使用 WatchedFolder.failures，避免两份记录不同步。 */
@Serializable
data class ImportReport(
    val failures: Map<String, FolderImportFailure>,
    val rootName: String = "",
    val grouped: Boolean = false,
    val watchedUri: String? = null,
    val summary: String? = null,
) {
    val latestAttempt get() = failures.values.maxOfOrNull { it.attemptedAt } ?: 0L
}

internal fun WatchedFolder.report() = ImportReport(failures, name, groupByFolder, uri)

internal data class ImportNotice(val message: String, val report: ImportReport? = null)

/** 成功项只留在当前结果面板，持久化记录和下一次重试都不包含它们。 */
internal data class ImportReview(
    val report: ImportReport,
    val blocked: Set<String>,
    val resolved: Map<String, ImportOutcome> = emptyMap(),
    val retried: Boolean = false,
    val error: String? = null,
) {
    fun problem(key: String): ImportProblem = if (key in blocked) ImportProblem.PERMISSION_REVOKED
        else report.failures.getValue(key).diagnostic?.problem ?: ImportProblem.LEGACY

    val remaining get() = report.failures.size - resolved.size
    val retryable = report.failures.keys.filter { it !in resolved && !problem(it).reselect }
    val summary: String get() {
        if (!retried) return report.summary ?: "${report.failures.size} 个文件待处理"
        return FolderImportSummary(
            resolved.values.count { it == ImportOutcome.ADDED }, resolved.values.count { it == ImportOutcome.SKIPPED },
            remaining, reviews = resolved.values.count { it == ImportOutcome.REVIEW },
        ).counts
    }

    fun after(batch: ImportBatch) = copy(
        report = report.copy(failures = report.failures + batch.failures),
        blocked = blocked - batch.processed - batch.failures.keys,
        resolved = resolved + batch.outcomes,
        retried = true,
        error = null,
    )
}

internal enum class ImportOutcome(val label: String) {
    ADDED("已导入书架"), SKIPPED("已在书架"), REVIEW("等待确认更新"),
}

internal data class ImportBatch(
    val summary: FolderImportSummary,
    val outcomes: Map<String, ImportOutcome>,
    val failures: Map<String, FolderImportFailure>,
) {
    val processed get() = outcomes.keys
    val categories get() = failures.values.mapNotNull { it.diagnostic?.code }.distinct().joinToString(",")
}

/** 手动、扫描、重试共用同一条逐文件处理路径。key 固定为原文档 URI，重新授权后读取 URI 可能不同。 */
internal suspend fun BookRepository.importBatch(
    root: String,
    entries: List<FolderBook>,
    grouped: Boolean,
    method: ImportMethod,
    previous: Map<String, FolderImportFailure> = emptyMap(),
    retryKeys: List<String>? = null,
    traceId: Int = DiagnosticTrace.nextId(),
): ImportBatch {
    val failures = linkedMapOf<String, FolderImportFailure>()
    val outcomes = linkedMapOf<String, ImportOutcome>()
    val updates = mutableListOf<LocalBookUpdate>()
    val batchId = newBatchId()
    var retryCount = 0
    val started = TimeSource.Monotonic.markNow()
    var processed = 0
    var status = "failed"
    val summary: FolderImportSummary
    try {
        for ((index, entry) in entries.withIndex()) {
            currentCoroutineContext().ensureActive()
            val key = retryKeys?.get(index) ?: entry.uri.toString()
            val last = previous[key]?.diagnostic
            if (key in previous) retryCount++
            val attempt = ImportAttempt(
                method = method,
                batchId = batchId,
                id = last?.id ?: "$batchId-${(index + 1).toString().padStart(2, '0')}",
                retries = if (key in previous) (last?.retries ?: 0) + 1 else 0,
            )
            try {
                val group = if (grouped) FolderBooks.groupName(root, entry.folder) else null
                val review = method != ImportMethod.AUTO_SCAN && method != ImportMethod.SCAN
                val outcome = when (val result = importDocument(entry, group, review, attempt)) {
                    is LocalImportResult.Added -> ImportOutcome.ADDED
                    is LocalImportResult.AlreadyOnShelf -> if (result.updates.isEmpty()) ImportOutcome.SKIPPED else {
                        updates += result.updates
                        ImportOutcome.REVIEW
                    }
                }
                outcomes[key] = outcome
                attempt.logSuccess(outcome.name.lowercase())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val diagnostic = attempt.failure(e)
                diagnostic.log()
                failures[key] = FolderImportFailure(
                    entry.size, entry.lastModified, System.currentTimeMillis(), entry.name, entry.folder, diagnostic,
                    alternateUri = entry.uri.toString().takeIf { it != key },
                )
            }
            processed++
        }
        status = if (failures.isEmpty()) "ok" else if (outcomes.isEmpty()) "failed" else "partial"
    } catch (e: CancellationException) {
        status = "cancelled"
        throw e
    } finally {
        summary = FolderImportSummary(
            outcomes.values.count { it == ImportOutcome.ADDED },
            outcomes.values.count { it == ImportOutcome.SKIPPED },
            failures.size, updates, reviews = outcomes.values.count { it == ImportOutcome.REVIEW },
        )
        if (entries.isNotEmpty()) UsageLog.event(
            "bookshelf.import.batch", "batch_id" to batchId, "method" to method.name.lowercase(),
            "count" to entries.size, "added" to summary.added, "skipped" to summary.skipped,
            "failed" to summary.failed, "review" to summary.reviews, "retried" to retryCount,
            "trace_id" to traceId, "processed" to processed, "outcome" to status,
            "duration_ms" to started.elapsedNow().inWholeMilliseconds,
        )
    }
    return ImportBatch(summary, outcomes, failures)
}

/** 旧版只存了时间戳和大小。仍可通过原文档取得文件名，无法还原的错误不猜测原因。 */
internal fun FolderImportFailure.asEntry(key: String): FolderBook {
    val uri = Uri.parse(alternateUri ?: key)
    val display = name.ifBlank { uri.lastPathSegment?.substringAfterLast('/') ?: "未命名文件" }
    return FolderBook(uri, display, folder, size, FolderBooks.formatOf(display).orEmpty(), lastModified)
}
