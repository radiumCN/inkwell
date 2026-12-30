package com.radium.inkwell.ui.sourcemanage

import android.os.SystemClock
import com.radium.inkwell.util.UsageLog

/** 同一轮的并发工作协程共享计数。重试按发起前的阶段计，失败只计最终结果。 */
internal class SourceCheckDiagnostics(private val runId: Long, private val total: Int) {
    private val failures = IntArray(CheckStep.entries.size)
    private val retries = IntArray(CheckStep.entries.size)
    private var other = 0
    private var done = 0
    private var saveFailed = 0
    private var samples = 0
    var interruption: String? = null

    @Synchronized
    fun retry(id: String, result: SourceCheck) {
        result.step?.let { retries[it.ordinal]++ }
        sample(id, "retry", result.step, result.category)
    }

    @Synchronized
    fun completed(id: String, result: SourceCheck, saveError: String?) {
        done++
        if (!result.ok) {
            val step = result.step
            if (step == null) other++ else failures[step.ordinal]++
            sample(id, "failed", step, result.category)
        }
        if (saveError != null) {
            saveFailed++
            sample(id, "save_failed", null, saveError)
        }
    }

    private fun sample(id: String, kind: String, step: CheckStep?, error: String?) {
        if (samples >= 4) return
        samples++
        UsageLog.event("source.check.sample", "run_id" to runId, "source" to UsageLog.reference(id),
            "kind" to kind, "stage" to step?.name?.lowercase(), "error" to error)
    }

    // 即便在调度到首个工作协程之前就取消，仍有唯一一份终态。
    @Synchronized
    fun finish(cancelled: Boolean) {
        val failed = failures.sum() + other
        val outcome = when {
            interruption != null -> interruption
            cancelled -> "cancelled"
            saveFailed > 0 -> "partial"
            else -> "completed"
        }
        if (failed > 0 || retries.sum() > 0) {
            // 字段名使用 body，避开正文原文的敏感字段屏蔽。
            UsageLog.event("source.check.stages", "run_id" to runId, "other" to other,
                "search_failed" to failures[CheckStep.SEARCH.ordinal], "search_retries" to retries[CheckStep.SEARCH.ordinal],
                "detail_failed" to failures[CheckStep.DETAIL.ordinal], "detail_retries" to retries[CheckStep.DETAIL.ordinal],
                "toc_failed" to failures[CheckStep.TOC.ordinal], "toc_retries" to retries[CheckStep.TOC.ordinal],
                "body_failed" to failures[CheckStep.CONTENT.ordinal], "body_retries" to retries[CheckStep.CONTENT.ordinal])
        }
        UsageLog.event("source.check.end", "run_id" to runId, "outcome" to outcome, "total" to total,
            "done" to done, "failed" to failed, "saveFailed" to saveFailed, "retries" to retries.sum(),
            "duration_ms" to (SystemClock.elapsedRealtimeNanos() - runId) / 1_000_000)
    }
}
