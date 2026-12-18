package com.radium.inkwell.reader.measure

/**
 * 按整段原文识别对白，返回按顺序排列、互不重叠的 UTF-16 闭区间（含引号）。
 * 先保留已配对的内层，外层合拢时再替换它们。这样漏掉右引号时仍能标出后续完整的对白。
 */
internal fun dialogueRanges(text: String): List<IntRange> {
    val openings = ArrayDeque<Int>()
    val ranges = mutableListOf<IntRange>()
    var lastContent = -1
    var escaped = false
    for ((index, char) in text.withIndex()) {
        if (escaped) {
            escaped = false
            if (!char.isWhitespace()) lastContent = index
            continue
        }
        val expected = when (char) {
            '“', '「', '『' -> {
                openings.addLast(index)
                continue
            }
            '”' -> '“'
            '」' -> '「'
            '』' -> '『'
            '"' -> '"'
            else -> {
                escaped = char == '\\'
                if (!char.isWhitespace()) lastContent = index
                continue
            }
        }
        if (openings.isEmpty() || text[openings.last()] != expected) {
            // 直引号没有方向，栈顶不是直引号时开启一对。
            if (char == '"') openings.addLast(index)
            continue
        }
        val start = openings.removeLast()
        if (lastContent <= start) continue
        // 每个区间至多入列、移除各一次。即使深层嵌套也只需线性时间。
        while (ranges.isNotEmpty() && ranges.last().first > start) ranges.removeAt(ranges.lastIndex)
        ranges.add(start..index)
    }
    return if (ranges.isEmpty()) emptyList() else ranges
}
