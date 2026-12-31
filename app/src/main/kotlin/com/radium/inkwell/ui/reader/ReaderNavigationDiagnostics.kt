package com.radium.inkwell.ui.reader

import android.os.Build
import android.view.FrameMetrics
import android.view.View
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.util.UsageLog
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 主线程上的一次打开、跳章或章内拖动。只在操作结束时发布帧统计，回调不持有窗口。 */
internal class ReaderNavigationDiagnostics(private val scope: CoroutineScope, private val book: String) {
    private class Operation(val action: String) {
        val id = sequence.incrementAndGet()
        val start = System.nanoTime()
        var page: Location? = null
        var registered: PageSpec? = null
        var committed: PageSpec? = null
        var stateMs: Long? = null
        var changed = false
        var end = Long.MAX_VALUE
        var firstMs: Long? = null
        var lastMs: Long? = null
        var frames = 0
        var slow = 0
        var maxNs = 0L
        var dropped = 0
        var percent = 0
        var updates = 0
        var ignored = 0
        var reason: String? = null
        var dragging = action == "seek"
        var timeout: Job? = null
        fun elapsed() = (System.nanoTime() - start) / 1_000_000
    }

    private data class Location(
        val spec: PageSpec, val pages: Int, val offset: Int, val layout: String,
        val logical: Int, val sectionPage: Int, val sectionPages: Int,
    )

    private data class Preview(val chapter: Int, val offset: Int, val logical: Int, val opId: Int)

    private var active: Operation? = null
    private var preview: Preview? = null
    private var ignoredSeek: Operation? = null
    private val draining = mutableListOf<Operation>()
    private val measuring = MutableStateFlow(false)
    val monitoring = measuring.asStateFlow()
    val id get() = active?.id

    fun begin(action: String): Int {
        flushIgnoredSeek()
        finish("superseded")
        if (action == "open") preview = null
        measuring.value = true
        return Operation(action).also { active = it }.id
    }

    fun chapter(chapter: Int, offset: Int, logical: Int?, ignored: String? = null) {
        val op = if (ignored == null) begin("chapter") else sequence.incrementAndGet()
        UsageLog.event("reader.chapter.request", "book" to book, "op_id" to op, "chapter" to chapter,
            "offset" to offset, "logical" to logical, "outcome" to (ignored ?: "requested"))
    }

    fun seek(percent: Float, reason: String? = null) {
        // 被拒绝的拖动不能结束尚在进行的开书或跳章，也不能把原操作的页面当作拖动结果。
        val op = active?.takeIf { it.dragging } ?: ignoredSeek ?: Operation("seek")
        if (op !== active) {
            if (reason == null) {
                ignoredSeek = null
                finish("superseded")
                active = op
                measuring.value = true
            } else ignoredSeek = op
        }
        op.percent = (percent.coerceIn(0f, 1f) * 100).toInt()
        op.updates++
        if (reason != null) {
            op.ignored++
            op.reason = reason
        }
    }

    fun endSeek() {
        flushIgnoredSeek()
        val op = active?.takeIf { it.dragging } ?: return
        reportSeek(op)
        when {
            op.page == null -> finish("ignored")
            !op.changed -> finish("unchanged")
            op.page?.spec === op.committed -> finish("committed")
            else -> waitForCommit(op)
        }
    }

    private fun flushIgnoredSeek() {
        val op = ignoredSeek ?: return
        ignoredSeek = null
        reportSeek(op)
    }

    private fun reportSeek(op: Operation) {
        op.dragging = false
        UsageLog.event("reader.seek", "book" to book, "op_id" to op.id, "percent" to op.percent,
            "updates" to op.updates, "ignored" to op.ignored, "last_ignore" to op.reason,
            "applied" to (op.updates - op.ignored), "duration_ms" to op.elapsed(),
            "outcome" to when (op.ignored) {
                0 -> "applied"
                op.updates -> "ignored"
                else -> "partial"
            })
        op.page?.let { reportPage(it, op.id) }
    }

    fun shown(spec: PageSpec, pages: Int, offset: Int, layout: String, section: EpubSection?, changed: Boolean) {
        val op = active
        if (!changed && op == null) return
        val page = Location(spec, pages, offset, layout, section?.entry?.key ?: spec.chapterIndex,
            section?.pageInSection ?: spec.pageIndexInChapter, section?.pageCount ?: pages)
        if (op?.dragging != true) reportPage(page, op?.id)
        if (op == null) return
        if (op.stateMs == null) op.stateMs = op.elapsed()
        val previous = op.page
        if (changed) op.changed = true
        op.page = page
        if (!changed && previous == null) {
            if (!op.dragging) finish("unchanged")
            return
        }
        if (!op.dragging) waitForCommit(op)
    }

    private fun reportPage(page: Location, opId: Int?) {
        // 同一落点的全量分页替换窗口分页时，页码会变，物理章、原文偏移和目录项不变。
        val previous = preview?.takeIf {
            it.chapter == page.spec.chapterIndex && it.offset == page.offset && it.logical == page.logical
        }
        val landing = opId ?: previous?.opId
        preview = if (page.layout != "complete" && landing != null) {
            Preview(page.spec.chapterIndex, page.offset, page.logical, landing)
        } else null
        UsageLog.event("reader.page.shown", "book" to book, "op_id" to landing,
            "chapter" to page.spec.chapterIndex, "page" to page.spec.pageIndexInChapter, "pages" to page.pages,
            "offset" to page.offset, "logical" to page.logical, "section_page" to page.sectionPage,
            "section_pages" to page.sectionPages, "layout" to page.layout)
    }

    private fun waitForCommit(op: Operation) {
        if (op.timeout != null) return
        op.timeout = scope.launch {
            delay(2_000)
            if (active === op) finish("unobserved")
        }
    }

    // 只在正文分支已提交 Compose 状态后登记。硬件帧提交不等于面板实际呈现。
    fun composed(view: View, spec: PageSpec) {
        val op = active ?: return
        if (op.page?.spec !== spec || op.registered === spec || !view.isHardwareAccelerated) return
        val observer = view.viewTreeObserver
        if (!observer.isAlive) return
        op.registered = spec
        observer.registerFrameCommitCallback {
            if (active !== op) return@registerFrameCommitCallback
            val elapsed = op.elapsed()
            if (op.firstMs == null) op.firstMs = elapsed
            op.committed = spec
            op.lastMs = elapsed
            if (!op.dragging && op.page?.spec === spec) finish("committed")
        }
    }

    fun frame(metrics: FrameMetrics, dropped: Int, fallbackBudgetNs: Long) {
        if (active == null && draining.isEmpty()) return
        val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        val start = metrics.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP)
        if (duration <= 0 || start <= 0) return
        val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else -1L
        fun count(op: Operation) {
            if (start + duration < op.start || start > op.end) return
            if (duration > (if (deadline > 0) deadline else fallbackBudgetNs)) op.slow++
            op.maxNs = maxOf(op.maxNs, duration)
            op.frames++
            op.dropped += dropped
        }
        active?.let { count(it) }
        for (index in draining.indices) count(draining[index])
    }

    fun finish(outcome: String) {
        if (outcome == "stopped") flushIgnoredSeek()
        val op = active ?: return
        active = null
        op.end = System.nanoTime()
        op.timeout?.cancel()
        if (op.dragging) reportSeek(op)
        // FrameMetrics 可能晚于提交回调。只纳入与操作重叠的帧，等待时间不算入耗时。
        if (outcome == "committed") {
            draining.add(op)
            scope.launch {
                try {
                    delay(120)
                } finally {
                    draining.remove(op)
                    reportFrames(op, outcome)
                }
            }
        } else reportFrames(op, outcome)
    }

    private fun reportFrames(op: Operation, outcome: String) {
        if (active == null && draining.isEmpty()) measuring.value = false
        UsageLog.event("reader.navigation.frames", "book" to book, "op_id" to op.id,
            "action" to op.action, "outcome" to outcome, "duration_ms" to (op.end - op.start) / 1_000_000,
            "state_ms" to op.stateMs, "first_commit_ms" to op.firstMs, "last_commit_ms" to op.lastMs,
            "frames" to op.frames, "slow" to op.slow, "max_ms" to op.maxNs / 1_000_000, "dropped" to op.dropped)
    }

    private companion object {
        val sequence = AtomicInteger()
    }
}
