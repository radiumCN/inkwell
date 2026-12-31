package com.radium.inkwell.data.repo

import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException

/** 移出书架先提交书行，彻底删除先清文件。记录已返回的步骤，不把异常当作全部回滚。 */
internal class ShelfRemoval {
    val trace = DiagnosticTrace("bookshelf.remove.end", "check")
    var matched = 0
    var committed = false
    var cleaned = 0
    var cleanupSkipped = 0
    private var removed = 0
    private var skipped = 0
    private var failed = 0

    fun file(deleted: Boolean?) {
        when (deleted) {
            true -> removed++
            false -> failed++
            null -> skipped++
        }
    }

    suspend fun run(count: Int, clearFiles: Boolean, delete: Boolean, action: suspend () -> Unit) {
        UsageLog.event("bookshelf.remove", "trace_id" to trace.id, "count" to count,
            "clear_files" to clearFiles, "delete_completely" to delete)
        trace.record {
            try {
                if (count > 0) action()
                trace.outcome = when {
                    count == 0 -> "empty"
                    matched == 0 -> "missing"
                    failed > 0 || matched < count || cleanupSkipped > 0 -> "partial"
                    else -> "ok"
                }
            } finally {
                trace["matched"] = matched
                trace["db_committed"] = committed
                trace["cleanup_books"] = cleaned
                trace["cleanup_skipped"] = cleanupSkipped
                trace["deleted"] = removed
                trace["skipped"] = skipped
                trace["failed"] = failed
            }
        }
    }
}

/** 一次手动清理、进书维护或全书架扫描只记一份总数。后台无变化时不发事件。 */
internal class CacheCleanup(private val origin: String) {
    private val trace = DiagnosticTrace("cache.cleanup", origin)
    var directories = 0
    var files = 0
    var failed = 0
    var protected = 0
    var changed = 0
    var repaired = 0
    var pending = 0

    fun deleted(success: Boolean) {
        if (success) files++ else failed++
    }

    suspend fun <T> run(action: suspend () -> T): T = try {
        action().also {
            if (failed > 0) trace.outcome = "partial"
        }
    } catch (e: CancellationException) {
        trace.outcome = "cancelled"
        throw e
    } catch (e: Exception) {
        trace.fail(e)
        throw e
    } finally {
        if (origin == "manual" || trace.outcome != "ok" || directories + files + repaired + pending > 0) {
            trace["directories"] = directories
            trace["files"] = files
            trace["protected"] = protected
            trace["changed"] = changed
            trace["failed"] = failed
            trace["repaired"] = repaired
            trace["pending"] = pending
            trace.finish()
        }
    }
}
