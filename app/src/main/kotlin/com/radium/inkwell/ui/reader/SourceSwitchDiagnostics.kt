package com.radium.inkwell.ui.reader

import com.radium.inkwell.data.repo.AutoSourceSwitcher.ProbeStage
import com.radium.inkwell.util.UsageLog
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlin.time.TimeSource

/** 一轮并发探测只保留阶段计数、首个异常样本和首个删空样本，不保留候选、异常或正文。 */
internal class SourceSwitchDiagnostics(
    job: Job,
    private val bookRef: String,
    private val chapter: Int,
    private val failedLoadId: Int?,
    private val mode: String,
    private val sourceRef: String? = null,
) {
    val id = sequence.incrementAndGet()
    private val started = TimeSource.Monotonic.markNow()
    private val rejected = IntArray(ProbeStage.entries.size)
    private var errors = 0
    private var timeouts = 0
    private var purified = 0
    private var ended = false
    private val event = if (mode == "auto") "reader.source.auto" else "reader.source.change"

    init {
        UsageLog.event(if (mode == "auto") "$event.start" else "$event.request",
            "book" to bookRef, "switch_id" to id, "mode" to mode, "source" to sourceRef,
            "chapter" to chapter, "failed_load_id" to failedLoadId)
        job.invokeOnCompletion { cause ->
            if (cause is CancellationException) end("cancelled") else end("interrupted", cause)
        }
    }

    @Synchronized
    fun reject(sourceId: String, stage: ProbeStage, error: Exception?) {
        if (ended) return
        rejected[stage.ordinal]++
        if (error == null) return
        val category = chapterFailureCategory(error)
        errors++
        if (category == "timeout" || category == "network_timeout") timeouts++
        if (category == "user_purified") {
            purified++
            if (purified == 1) tracePurifyDeletion(error, bookRef, chapter, "auto_probe", switchId = id)
        }
        if (errors == 1 || (category == "user_purified" && purified == 1)) {
            UsageLog.event("reader.source.auto.sample", "book" to bookRef, "switch_id" to id,
                "source" to UsageLog.reference(sourceId), "stage" to stage.name.lowercase(), "error" to category)
        }
    }

    @Synchronized
    fun end(outcome: String, error: Throwable? = null, done: Int? = null, selected: String? = null) {
        if (ended) return
        ended = true
        if (mode == "auto") {
            UsageLog.event("reader.source.auto.probes", "book" to bookRef, "switch_id" to id,
                "errors" to errors, "timeouts" to timeouts, "purified" to purified,
                *ProbeStage.entries.map { it.name.lowercase() to rejected[it.ordinal] }.toTypedArray())
        }
        UsageLog.event("$event.end", "book" to bookRef, "switch_id" to id, "mode" to mode,
            "source" to (selected?.let(UsageLog::reference) ?: sourceRef), "outcome" to outcome, "done" to done,
            "error" to error?.let(::chapterFailureCategory), "duration_ms" to started.elapsedNow().inWholeMilliseconds)
    }

    private companion object {
        val sequence = AtomicInteger()
    }
}
