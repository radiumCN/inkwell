package com.radium.inkwell.core.parser.txt

import com.radium.inkwell.core.source.detect.ChapterTitles
import kotlin.math.log2

/**
 * txt 拆章：自定义规则优先，其余按全书分布、编号连续性和标题特征择优；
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

    /** 只在胜出规则变化时附带旧目录，供已导入书校验和迁移位置。 */
    internal data class Catalog(val splits: List<Split>, val previous: List<Split> = emptyList())

    fun split(text: String, config: Config = Config()): List<Split> = catalog(text, config).splits

    internal fun catalog(text: String, config: Config): Catalog {
        val lines = scanLines(text, config.maxTitleLength)
        config.customPattern?.let { custom ->
            val hits = lines.filter { custom.matches(it.content) }
            if (hits.isNotEmpty()) return Catalog(buildSplits(text, hits, emptySet()))
        }

        // 只扫一轮短行。卷名和特殊章参与建目录，不充当章节数、连续性或分布的证据。
        val chinese = mutableListOf<Line>()
        val extras = mutableListOf<Line>()
        val volumes = hashSetOf<Int>()
        val english = mutableListOf<Line>()
        val punctuated = mutableListOf<Line>()
        val numbered = mutableListOf<Line>()
        for (line in lines) {
            val content = line.content
            when (content.first()) {
                '第' -> when {
                    CHAPTER.matches(content) -> chinese.add(line)
                    VOLUME.matches(content) -> {
                        extras.add(line)
                        volumes.add(line.start)
                    }
                }
                'C' -> if (EN.matches(content)) english.add(line)
                in '0'..'9' -> {
                    if (NUMERIC.matches(content)) punctuated.add(line)
                    else {
                        val match = numberedTitle.matchEntire(content) ?: continue
                        if (match.groupValues[2].any(Char::isLetter)) numbered.add(line)
                    }
                }
                in "(（零一二三四五六七八九十百" -> if (NUMERIC.matches(content)) punctuated.add(line)
                else -> if (SPECIAL.matches(content)) extras.add(line)
            }
        }

        val candidates = mutableListOf<Candidate>()
        fun add(main: List<Line>, explicit: Boolean, extra: List<Line> = emptyList()) {
            if (main.isEmpty() || main.size < config.minMatches ||
                text.length / (main.size + extra.size) < MIN_SPACING) return
            candidates += Candidate(main, extra, explicit)
        }
        // 同分时沿用旧优先级。第一组达标的候选也是 TXT1 / TXT2 的旧目录。
        add(chinese, true, extras)
        add(english, true)
        add(punctuated, false)
        val titles = numberedChapters(numbered, config.minMatches)
        if (titles.isNotEmpty()) add(titles, false, extras.filter { it.start in volumes })

        fun build(candidate: Candidate): List<Split> {
            val hits = if (candidate.extra.isEmpty()) candidate.main
                else (candidate.main + candidate.extra).sortedBy { it.start }
            return buildSplits(text, hits, volumes)
        }
        val best = candidates.maxByOrNull { it.score(text.length) }
        if (best != null) {
            val prior = candidates.first()
            return Catalog(build(best), if (prior === best) emptyList() else build(prior))
        }
        if (text.isBlank()) return Catalog(emptyList())
        return Catalog(fixedParts(text.length, config.fallbackSliceChars) { start, end -> text.substring(start, end) })
    }

    private const val MIN_SPACING = 200

    private class Candidate(val main: List<Line>, val extra: List<Line>, val explicit: Boolean) {
        /**
         * 章距、覆盖和连续性各占约三成。每段覆盖最多计两倍平均章长，避免一串目录行靠
         * 最后一段超长正文拿满分。数量按倍增给分，防止正文中密集的编号列表压过明确章名。
         */
        fun score(length: Int): Double {
            val cap = 2.0 * length / main.size
            var covered = 0.0
            var spaced = 0
            var consecutive = 0
            var comparable = 0
            var isolated = 0
            var last: Int? = null
            for ((i, line) in main.withIndex()) {
                val gap = (main.getOrNull(i + 1)?.start ?: length) - line.start
                covered += minOf(gap.toDouble(), cap)
                if (i < main.lastIndex && gap >= MIN_SPACING) spaced++
                if (line.isolated()) isolated++
                val number = line.number()
                if (last != null && number != null) {
                    comparable++
                    if (number == last + 1) consecutive++
                }
                last = number
            }
            val sequence = if (comparable == 0) 0.5 else consecutive.toDouble() / comparable
            val spacing = spaced.toDouble() / maxOf(1, main.lastIndex)
            val support = 4 * log2(main.size.toDouble())
            val titleFormat = if (explicit) 8 else 0
            return 30 * covered / length + 25 * spacing + 25 * sequence +
                10.0 * isolated / main.size + support + titleFormat
        }
    }

    // “01 章名”也可能是年份、金额或列表。先排除低可信候选，再与其他格式一起评分。
    private fun numberedChapters(candidates: List<Line>, minMatches: Int): List<Line> {
        val minimum = maxOf(3, minMatches)
        if (candidates.size < minimum) return emptyList()
        val numbers = IntArray(candidates.size) { candidates[it].content.takeWhile(Char::isDigit).toString().toInt() }
        if (numbers.all { it in 1800..2199 }) return emptyList()
        fun consecutive(i: Int) = i in 1..numbers.lastIndex && numbers[i] == numbers[i - 1] + 1
        if (numbers.indices.count(::consecutive) * 4 < (numbers.size - 1) * 3) return emptyList()
        val titles = candidates.filterIndexed { i, _ ->
            // 允许中间单个错号、重号，不凭编号去重或修改原书标题。
            consecutive(i) || consecutive(i + 1) || (i > 0 && i < numbers.lastIndex &&
                numbers[i + 1] == numbers[i - 1] + 2)
        }
        if (titles.size < minimum) return emptyList()
        val spaced = (1..titles.lastIndex).count { titles[it].start - titles[it - 1].start >= MIN_SPACING }
        return if (spaced * 2 > titles.lastIndex) titles else emptyList()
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

        fun number(): Int? {
            val s = title()
            if (s.startsWith('第')) return ChapterTitles.numberOf(s)
            if (s.startsWith("Chapter")) return EN.matchEntire(s)?.groupValues?.get(1)?.toIntOrNull()
            val digits = s.trimStart('(', '（').takeWhile { it in "0123456789零一二三四五六七八九十百" }
            return digits.toIntOrNull() ?: ChapterTitles.parseNumber(digits)
        }

        /** 章名前后都另起空行，文件边界也算。 */
        fun isolated(): Boolean {
            var i = start - 2
            while (i >= 0 && text[i] != '\n') {
                if (!text[i].isWhitespace()) return false
                i--
            }
            i = text.indexOf('\n', to)
            if (i < 0) return true
            i++
            while (i < text.length && text[i] != '\n') {
                if (!text[i].isWhitespace()) return false
                i++
            }
            return true
        }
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
