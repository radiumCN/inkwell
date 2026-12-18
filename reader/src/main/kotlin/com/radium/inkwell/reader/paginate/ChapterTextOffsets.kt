package com.radium.inkwell.reader.paginate

/** 阅读进度沿用原文的 UTF-16 偏移，分页使用转换后的偏移。只记录长度发生变化的区段。 */
class ChapterTextOffsets private constructor(
    private val changes: List<Change>,
    private val next: ChapterTextOffsets?,
) {
    constructor(changes: List<Change>) : this(changes, null)

    data class Change(
        val originalStart: Int, val originalEnd: Int, val displayStart: Int, val displayEnd: Int,
        /** 存在旧注音里的进度回到基字。区间结束后仍从下一个正文字符接续。 */
        val removedAnchor: Int = displayStart,
    )

    fun toDisplay(original: Int): Int {
        val offset = map(original, toDisplay = true)
        return next?.toDisplay(offset) ?: offset
    }

    fun toOriginal(display: Int): Int = map(next?.toOriginal(display) ?: display, toDisplay = false)

    /** 按顺序应用两个转换，保存位置时按反顺序还原。 */
    fun then(displayOffsets: ChapterTextOffsets): ChapterTextOffsets = when {
        this === Identity -> displayOffsets
        displayOffsets === Identity -> this
        else -> ChapterTextOffsets(changes, next?.then(displayOffsets) ?: displayOffsets)
    }

    private fun map(offset: Int, toDisplay: Boolean): Int {
        if (offset == Int.MAX_VALUE) return offset
        // 注音书每个字都可能有一处变化。两侧区间都有序，同一位置的多次删除取最后一次。
        var low = 0
        var high = changes.size
        while (low < high) {
            val mid = (low + high) ushr 1
            val change = changes[mid]
            val start = if (toDisplay) change.originalStart else change.displayStart
            if (start <= offset) low = mid + 1 else high = mid
        }
        if (low == 0) return offset
        val change = changes[low - 1]
        val fromEnd = if (toDisplay) change.originalEnd else change.displayEnd
        val toEnd = if (toDisplay) change.displayEnd else change.originalEnd
        if (offset >= fromEnd) return offset + (toEnd - fromEnd)
        if (toDisplay && change.displayStart == change.displayEnd) return change.removedAnchor
        val fromStart = if (toDisplay) change.originalStart else change.displayStart
        val toStart = if (toDisplay) change.displayStart else change.originalStart
        // 例如从一个代理对缩成单个 BMP 字时，代理对中的偏移仍指向该字。
        return toStart + (offset - fromStart).coerceAtMost((toEnd - toStart - 1).coerceAtLeast(0))
    }

    companion object {
        val Identity = ChapterTextOffsets(emptyList())
    }
}
