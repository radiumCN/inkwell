package com.radium.inkwell.core.parser.txt

/**
 * txt 拆章：按优先级逐组评估，采用首个通过分布检查的规则；
 * 全部失败则按固定字数强切。产出的是字符区间（相对全文解码后的字符串）。
 */
object TxtChapterSplitter {

    data class Split(
        val title: String,
        /** 章节内容（含标题行）的字符区间，end 开区间 */
        val start: Int,
        val end: Int,
        val level: Int = 1,
    )

    data class Config(
        val customPattern: Regex? = null,
        val maxTitleLength: Int = 40,
        val fallbackSliceChars: Int = 10_000,
        val minMatches: Int = 3,
    )

    val VOLUME = Regex("""^\s*第\s*[0-9零〇一二三四五六七八九十百千两]+\s*[卷部集]\s*\S{0,30}\s*$""")
    val CHAPTER = Regex("""^\s*第\s*[0-9零〇一二三四五六七八九十百千万两]+\s*[章节回篇话]\s*.{0,30}$""")
    val SPECIAL = Regex("""^\s*(序章?|楔子|引子|番外\S{0,10}|尾声|后记|终章|終章)\s*\S{0,20}\s*$""")
    val EN = Regex("""^\s*Chapter\s+([0-9]+|[IVXLCivxlc]+)\b.{0,40}$""")
    val NUMERIC = Regex("""^\s*[(（]?[0-9零一二三四五六七八九十百]{1,6}[)）、.．]\s*\S{0,25}\s*$""")
    internal val numberedTitle = Regex("""([0-9]{1,6})[ \t　]+(\S.*)""")

    private val candidateRules = listOf(
        listOf(CHAPTER, VOLUME, SPECIAL),   // 主规则：章 + 卷 + 特殊章
        listOf(EN),
        listOf(NUMERIC),
    )

    fun split(text: String, config: Config = Config()): List<Split> {
        // 超过标题长度上限的行永远不可能是标题，扫描时就不收
        val lines = scanLines(text, config.maxTitleLength)

        config.customPattern?.let { custom ->
            val hits = lines.filter { custom.matches(it.content) }
            if (hits.isNotEmpty()) return buildSplits(text, hits, emptySet())
        }

        for (rules in candidateRules) {
            val main = rules.first()
            val hits = lines.filter { line -> rules.any { it.matches(line.content) } }
            val mainHits = hits.count { main.matches(it.content) }
            if (mainHits >= config.minMatches && distributionSane(hits, text.length)) {
                val volumeLines = if (VOLUME in rules) {
                    hits.filter { VOLUME.matches(it.content) }.map { it.start }.toSet()
                } else emptySet()
                return buildSplits(text, hits, volumeLines)
            }
        }

        numberedSplits(text, lines, config.minMatches)?.let { return it }
        if (text.isBlank()) return emptyList()
        return fixedParts(text.length, config.fallbackSliceChars) { start, end -> text.substring(start, end) }
    }

    // “01 章名”也可能是年份、金额或列表。只在旧规则全部失配时尝试，要求连续编号和足够的正文。
    private fun numberedSplits(text: String, lines: List<Line>, minMatches: Int): List<Split>? {
        val candidates = lines.mapNotNull { line ->
            val match = numberedTitle.matchEntire(line.content) ?: return@mapNotNull null
            if (match.groupValues[2].none(Char::isLetter)) return@mapNotNull null
            line to match.groupValues[1].toInt()
        }
        val minimum = maxOf(3, minMatches)
        if (candidates.size < minimum || candidates.all { it.second in 1800..2199 }) return null
        fun consecutive(i: Int) = i in 1..candidates.lastIndex && candidates[i].second == candidates[i - 1].second + 1
        if (candidates.indices.count(::consecutive) * 4 < (candidates.size - 1) * 3) return null
        val titles = candidates.filterIndexed { i, _ ->
            // 允许中间单个错号、重号，不凭编号去重或修改原书标题。
            consecutive(i) || consecutive(i + 1) || (i > 0 && i < candidates.lastIndex &&
                candidates[i + 1].second == candidates[i - 1].second + 2)
        }.mapTo(hashSetOf()) { it.first.start }
        if (titles.size < minimum) return null
        val volumes = lines.filter { VOLUME.matches(it.content) }.mapTo(hashSetOf()) { it.start }
        val hits = lines.filter { it.start in titles || it.start in volumes }
        if (!distributionSane(hits, text.length)) return null
        // 一串集中在序言或正文里的短列表，不能因为整本很长就算成目录。
        val chapters = hits.filter { it.start in titles }
        val spaced = (1..chapters.lastIndex).count { chapters[it].start - chapters[it - 1].start >= 200 }
        if (spaced * 2 <= chapters.size - 1) return null
        return buildSplits(text, hits, volumes)
    }

    /**
     * 一行的位置：[start] 是整行起点（章节区间从这里切），[content] 是去掉首尾空白后的视图。
     *
     * 内容是**视图不是拷贝**：从前每个非空行都 `substring` 一份再 `trim` 一份、整张表撑到拆章结束，
     * 等于把全文又复制了一遍（大 txt 的峰值内存就这么翻上去的）。现在只记偏移，标题文本到建章时才取出来。
     */
    private class Line(private val text: String, val start: Int, private val from: Int, private val to: Int) {
        val content: CharSequence get() = java.nio.CharBuffer.wrap(text, from, to)
        fun title(): String = text.substring(from, to)
    }

    /**
     * 逐行扫描，只收 trim 后非空且不长于 [maxLength] 的行。trim 判据与 `String.trim()` 一致（[Char.isWhitespace]），
     * 行尾的 `\r` 也在其中 —— 拆章结果与从前逐行 `substring().trim()` 完全相同。
     */
    private fun scanLines(text: String, maxLength: Int): List<Line> {
        val lines = mutableListOf<Line>()
        var start = 0
        while (start < text.length) {
            var end = text.indexOf('\n', start)
            if (end < 0) end = text.length
            var from = start
            var to = end
            while (from < to && text[from].isWhitespace()) from++
            while (to > from && text[to - 1].isWhitespace()) to--
            if (to > from && to - from <= maxLength) lines += Line(text, start, from, to)
            start = end + 1
        }
        return lines
    }

    /** 命中标题分布检查：平均章长不小于 200 字，防止把对话列表当章节 */
    private fun distributionSane(hits: List<Line>, totalLength: Int): Boolean {
        if (hits.isEmpty()) return false
        return totalLength / hits.size >= 200
    }

    private fun buildSplits(text: String, hits: List<Line>, volumeStarts: Set<Int>): List<Split> {
        val splits = mutableListOf<Split>()
        // 第一个标题前的内容作为"前言"章（判空白不必先把这一大段拷出来）
        val firstStart = hits.first().start
        if (firstStart > 0 && (0 until firstStart).any { !text[it].isWhitespace() }) {
            splits += Split("前言", 0, firstStart)
        }
        hits.forEachIndexed { i, line ->
            val end = if (i + 1 < hits.size) hits[i + 1].start else text.length
            splits += Split(
                title = line.title(),
                start = line.start,
                end = end,
                level = if (line.start in volumeStarts) 0 else 1,
            )
        }
        return splits
    }

    fun fixedPartTitle(index: Int) = "第 ${index + 1} 部分"

    internal fun fixedParts(length: Int, sliceChars: Int, read: (Int, Int) -> String): List<Split> {
        val splits = mutableListOf<Split>()
        var start = 0
        while (start < length) {
            var end = (start + sliceChars).coerceAtMost(length)
            if (end < length) {
                // 在目标点之后找最近的换行，别把段落切碎
                val nl = read(end, minOf(length, end + 2000)).indexOf('\n')
                if (nl >= 0) end += nl + 1
            }
            splits += Split(fixedPartTitle(splits.size), start, end)
            start = end
        }
        return splits
    }
}
