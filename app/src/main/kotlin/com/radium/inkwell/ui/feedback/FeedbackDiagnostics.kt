package com.radium.inkwell.ui.feedback

import com.radium.inkwell.data.repo.FeedbackReplyResult
import com.radium.inkwell.data.repo.FeedbackResult
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.LogSnapshotTimeout
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import java.io.File

/** 只在当前页面内比较已有请求编号。日志用独立的进程内序号，不写请求编号或其摘要。 */
internal class FeedbackAttempts(private val action: String) {
    private var previous: String? = null
    private var group = 0
    private var attempt = 0

    fun begin(requestId: String?, files: Int = 0): DiagnosticTrace {
        val event = if (action == "submit") "feedback.result" else "feedback.$action.result"
        val trace = DiagnosticTrace(event, "prepare")
        if (requestId == null || requestId != previous) {
            group = trace.id
            attempt = 0
        }
        previous = requestId
        attempt++
        trace["group_id"] = group
        trace["attempt"] = attempt
        trace["files"] = files
        // 在快照之前留入口，上传结果只能在后续快照看到。
        UsageLog.event("feedback.start", "action" to action, "trace_id" to trace.id,
            "group_id" to group, "attempt" to attempt, "files" to files)
        return trace
    }
}

internal fun feedbackFailure(error: Exception): String = when (error) {
    is FeedbackFilesTooLarge -> "too_large"
    is TooManyFeedbackFiles -> "too_many"
    is LogSnapshotTimeout -> "timeout"
    else -> DiagnosticTrace.category(error)
}

/** 调用方仍负责在 finally 里删除生成的文件。只记录归档大小区间。 */
internal suspend fun DiagnosticTrace.archiveStep(step: String, create: suspend () -> File): File {
    stage = step
    val part = DiagnosticTrace("feedback.archive", step, id)
    return try {
        val file = create()
        val size = file.length()
        part["size"] = when {
            size < 256 * 1024 -> "under_256k"
            size < 1024 * 1024 -> "under_1m"
            size < 5 * 1024 * 1024 -> "under_5m"
            else -> "large"
        }
        file
    } catch (e: CancellationException) {
        part.outcome = "cancelled"
        throw e
    } catch (e: Exception) {
        part.fail(feedbackFailure(e))
        throw e
    } finally {
        part.finish()
    }
}

internal fun FeedbackResult.diagnosticOutcome() = when (this) {
    is FeedbackResult.Success -> "success"
    FeedbackResult.Pending -> "pending"
    is FeedbackResult.NetworkError -> "network_error"
    is FeedbackResult.RateLimited -> "rate_limited"
    FeedbackResult.InvalidContent -> "invalid_content"
    FeedbackResult.InvalidAttachment -> "invalid_attachment"
    FeedbackResult.TooLong -> "too_long"
    FeedbackResult.AttachmentTooLarge -> "too_large"
    FeedbackResult.ServerDown -> "server_down"
}

internal fun FeedbackReplyResult.diagnosticOutcome() = when (this) {
    is FeedbackReplyResult.Sent -> "sent"
    FeedbackReplyResult.Forbidden -> "forbidden"
    FeedbackReplyResult.InvalidAttachment -> "invalid_attachment"
    FeedbackReplyResult.AttachmentTooLarge -> "too_large"
    FeedbackReplyResult.RateLimited -> "rate_limited"
    FeedbackReplyResult.Unconfirmed -> "unconfirmed"
}
