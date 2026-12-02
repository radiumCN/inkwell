package com.radium.inkwell.reader.paginate

/** 阅读进度沿用原文的 UTF-16 偏移，分页使用转换后的偏移。只记录长度发生变化的区段。 */
class ChapterTextOffsets(private val changes: List<Change>) {
    data class Change(val originalStart: Int, val originalEnd: Int, val displayStart: Int, val displayEnd: Int)

    fun toDisplay(original: Int): Int = map(original, toDisplay = true)

    fun toOriginal(display: Int): Int = map(display, toDisplay = false)

    private fun map(offset: Int, toDisplay: Boolean): Int {
        if (offset == Int.MAX_VALUE) return offset
        var delta = 0
        for (change in changes) {
            val fromStart = if (toDisplay) change.originalStart else change.displayStart
            if (offset < fromStart) break
            val fromEnd = if (toDisplay) change.originalEnd else change.displayEnd
            val toStart = if (toDisplay) change.displayStart else change.originalStart
            val toEnd = if (toDisplay) change.displayEnd else change.originalEnd
            if (offset < fromEnd) {
                // 例如从一个代理对缩成单个 BMP 字时，代理对中的偏移仍指向该字。
                return toStart + (offset - fromStart).coerceAtMost((toEnd - toStart - 1).coerceAtLeast(0))
            }
            delta = toEnd - fromEnd
        }
        return offset + delta
    }

    companion object {
        val Identity = ChapterTextOffsets(emptyList())
    }
}
