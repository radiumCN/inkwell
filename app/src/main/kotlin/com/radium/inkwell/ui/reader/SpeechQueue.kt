package com.radium.inkwell.ui.reader

internal data class QueuedChunk(
    val id: String,
    val paragraphIndex: Int,
    val spokenStart: Int,
    val spokenEnd: Int,
    val originalStart: Int,
    val originalEnd: Int,
    val text: String,
    val flush: Boolean,
)

/** 仅在服务主线程操作。已提交给引擎的句子在收到完成回调前仍留在队首。 */
internal class SpeechQueue {
    private val chunks = ArrayDeque<QueuedChunk>()
    private var submitted = 0
    private var recoveryAttempted = false

    val size get() = chunks.size
    val first get() = chunks.firstOrNull()
    val hasUnsubmitted get() = submitted < size

    operator fun get(id: String) = chunks.firstOrNull { it.id == id }

    fun add(chunk: QueuedChunk) = chunks.addLast(chunk)

    fun nextSubmission(): QueuedChunk = chunks[submitted++]

    fun complete(id: String) {
        val index = chunks.indexOfFirst { it.id == id }
        if (index !in 0 until submitted) return
        repeat(index + 1) { chunks.removeFirst() }
        submitted -= index + 1
        resetRecovery()
    }

    /** 自动重连也会清队、重新定位，只有成功读完一句或用户主动重试才恢复额度。 */
    fun tryRecover(): Boolean {
        if (recoveryAttempted) return false
        recoveryAttempted = true
        return true
    }

    fun resetRecovery() {
        recoveryAttempted = false
    }

    fun clear(stopEngine: () -> Unit) {
        val inFlight = submitted > 0
        chunks.clear()
        submitted = 0
        if (inFlight) stopEngine()
    }
}
