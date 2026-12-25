package com.radium.inkwell.core.parser.txt

/**
 * 保守的高置信度 TXT 作者提取器（纯 JVM，脱离 Android 可单测）。
 *
 * 只识别带有明确「作者」或「by」标记的常见网文命名与文首格式，避免用普通短横线 `-` 误拆带副标题的书名。
 * 提取结果写入 `customAuthor` 而非原始 `author`，从而不破坏本地导入查重、原文件找回校验与换源键。
 */
object TxtMetadataExtractor {

    private const val MAX_AUTHOR_LENGTH = 30
    private const val MAX_HEADER_LINES = 25

    private val FILENAME_PATTERNS = listOf(
        // 例如：《山间来信》作者：周往 / 山间来信 作者: 周往
        Regex("""(?:^|[\s》】)）_\-])作者\s*[:：]\s*([^\s《》【】()（）\[\]/\\]+(?:\s+[^\s《》【】()（）\[\]/\\]+)?)"""),
        // 例如：山间来信 by 周往 / 山间来信 By 周往
        Regex("""(?:^|[\s》】)）_\-])[bB][yY]\s+([^\s《》【】()（）\[\]/\\]+(?:\s+[^\s《》【】()（）\[\]/\\]+)?)"""),
    )

    private val HEADER_AUTHOR_LINE = Regex(
        """^\s*(?:【\s*作者\s*】\s*[:：]?|作者\s*[:：]|作者\s+)\s*(.+?)\s*$""",
    )

    private val CHAPTER_HEADING_LINE = Regex(
        """^\s*第\s*[零〇一二三四五六七八九十百千万两0-9]+\s*[章节回卷部篇集].*$""",
    )

    private val TRAILING_NOISE = Regex("""[\s\[【(（《].*$""")

    fun extractAuthor(displayName: String, headerLines: Sequence<String> = emptySequence()): String? {
        extractFromFileName(displayName)?.let { return it }
        return extractFromHeader(headerLines)
    }

    fun extractFromFileName(displayName: String): String? {
        val base = displayName.substringBeforeLast('.').trim()
        if (base.isEmpty()) return null
        for (pattern in FILENAME_PATTERNS) {
            val match = pattern.find(base) ?: continue
            val candidate = sanitize(match.groupValues[1])
            if (candidate != null) return candidate
        }
        return null
    }

    fun extractFromHeader(lines: Sequence<String>): String? {
        var inspected = 0
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            inspected++
            if (inspected > MAX_HEADER_LINES) break
            if (CHAPTER_HEADING_LINE.matches(line)) break
            val match = HEADER_AUTHOR_LINE.matchEntire(line) ?: continue
            val candidate = sanitize(match.groupValues[1])
            if (candidate != null) return candidate
        }
        return null
    }

    private fun sanitize(raw: String): String? {
        val cleaned = raw
            .trim()
            .replace(TRAILING_NOISE, "")
            .trim(' ', '\t', '　', '：', ':', '-', '_', '—', '·', '。', '，', ',', ';', '；', '"', '\'', '“', '”', '《', '》', '【', '】', '(', ')', '（', '）')
        if (cleaned.isEmpty() || cleaned.length > MAX_AUTHOR_LENGTH) return null
        if (cleaned in INVALID_AUTHORS) return null
        return cleaned
    }

    private val INVALID_AUTHORS = setOf("未知", "佚名", "无", "暂无", "不详", "unknown", "Unknown", "UNKNOWN")
}
