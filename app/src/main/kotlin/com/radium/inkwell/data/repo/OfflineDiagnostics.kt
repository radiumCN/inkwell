package com.radium.inkwell.data.repo

import com.radium.inkwell.ui.reader.chapterFailureCategory
import com.radium.inkwell.ui.reader.tracePurifyDeletion
import com.radium.inkwell.util.UsageLog
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.TimeSource

/** 每批任务串行执行。正文按章计数，图片按失败资源计数，保留首个异常和首个删空。 */
internal class OfflineDiagnostics(bookId: String, range: String, textOnly: Boolean) {
    private val book = UsageLog.reference(bookId)
    private val batch = sequence.incrementAndGet()
    private val start = TimeSource.Monotonic.markNow()
    private val errors = mutableMapOf<String, Int>()
    var outcome = "interrupted"
    var result: OfflineDownload? = null
    var chapter: Int? = null
    var stage = "prepare"
    var timeouts = 0

    init {
        UsageLog.event("offline.start", "book" to book, "batch_id" to batch, "range" to range, "body_only" to textOnly)
    }

    fun failed(error: Exception?, at: String = stage) {
        val category = error?.let(::chapterFailureCategory) ?: "empty"
        val bucket = when {
            at != "fetch" -> at
            category == "user_purified" -> "purified"
            category == "empty_chapter" -> "empty"
            category.contains("timeout") -> "timeout"
            category == "network" || category.startsWith("http") -> "network"
            else -> "fetch"
        }
        if (errors.isEmpty()) {
            UsageLog.event("offline.sample", "book" to book, "batch_id" to batch, "chapter" to chapter,
                "stage" to at, "error" to category)
        }
        if (bucket == "purified" && bucket !in errors && error != null) {
            tracePurifyDeletion(error, book, chapter ?: -1, "offline", batchId = batch)
        }
        errors[bucket] = (errors[bucket] ?: 0) + 1
    }

    fun end() {
        val status = result
        if (errors.isNotEmpty()) {
            UsageLog.event("offline.failures", "book" to book, "batch_id" to batch,
                *errors.map { it.key to it.value }.toTypedArray())
        }
        UsageLog.event("offline.end", "book" to book, "batch_id" to batch,
            "outcome" to outcome, "total" to status?.total, "done" to status?.done,
            "failed" to status?.failed, "image_chapters" to status?.imageFailures,
            "purify_fallbacks" to timeouts, "duration_ms" to start.elapsedNow().inWholeMilliseconds)
    }

    private companion object {
        val sequence = AtomicInteger()
    }
}
