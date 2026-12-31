package com.radium.inkwell.core.webdav

/** 单次同步串行累计。只保留阶段耗时、冲突计数和决策分布，不保留备份对象或地址。 */
class SyncMetrics(private val onChoice: ((bookId: String, decision: String) -> Unit)? = null) {
    enum class Stage { READ, LOCAL, MERGE, APPLY, WRITE }

    private val nanos = LongArray(Stage.entries.size)
    private val calls = IntArray(Stage.entries.size)
    private val decisions = mutableMapOf<String, Int>()
    val progress: Map<String, Int> get() = decisions
    var lastStage: Stage? = null
        private set
    var conflicts = 0
        private set

    private var replicaNanos = 0L
    var replicaMerges = 0
        private set
    val replicaMergeMillis: Long get() = replicaNanos / 1_000_000

    fun millis(stage: Stage): Long? {
        if (calls[stage.ordinal] == 0) return null
        val nested = if (stage == Stage.READ) replicaNanos else 0L
        return (nanos[stage.ordinal] - nested).coerceAtLeast(0L) / 1_000_000
    }

    /** 旧格式副本边读边合并，这段时间嵌套在 READ 内，和最终的本机合并分开计时。 */
    internal fun <T> mergeReplica(block: () -> T): T {
        val start = System.nanoTime()
        replicaMerges++
        lastStage = Stage.MERGE
        return try {
            block().also { lastStage = Stage.READ }
        } finally {
            replicaNanos += System.nanoTime() - start
        }
    }
    suspend fun <T> read(block: suspend () -> T): T = measure(Stage.READ) { block() }

    internal inline fun <T> measure(stage: Stage, block: () -> T): T {
        lastStage = stage
        calls[stage.ordinal]++
        val start = System.nanoTime()
        return try {
            block()
        } catch (e: WebDavClient.WebDavException) {
            if (e.code == 412) conflicts++
            throw e
        } finally {
            nanos[stage.ordinal] += System.nanoTime() - start
        }
    }

    internal fun position(a: BackupBook, b: BackupBook, selected: BackupBook, file: Boolean = false, replica: Boolean = false) {
        if (a.readAt == b.readAt && a.readChapterIndex == b.readChapterIndex && a.readCharOffset == b.readCharOffset &&
            BackupMerger.sameSource(a, b) && a.deleted == b.deleted
        ) return
        val reason = when {
            a.deleted || b.deleted -> "deletion"
            replica -> if (a.readAt == b.readAt) "replica_tie" else "replica_newer"
            file -> if (selected.readAt == a.readAt && selected.readChapterIndex == a.readChapterIndex &&
                selected.readCharOffset == a.readCharOffset) "file_local" else "file_remote"
            a.readAt == b.readAt -> if (selected === a) "tie_local" else "tie_remote"
            selected === a -> "newer_local"
            else -> "newer_remote"
        }
        decisions[reason] = (decisions[reason] ?: 0) + 1
        val differentSource = !BackupMerger.sameSource(a, b)
        if (differentSource) decisions["source_changed"] = (decisions["source_changed"] ?: 0) + 1
        // 多副本归并的左右两侧不一定是本机和远端，避免误报。仅时间变化时也不留书籍样本。
        if (!replica && !a.hidden && !b.hidden && !a.deleted && !b.deleted &&
            (differentSource || a.readChapterIndex != b.readChapterIndex || a.readCharOffset != b.readCharOffset)
        ) onChoice?.invoke(a.id, reason)
    }
}
