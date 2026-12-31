package com.radium.inkwell.reader.measure

/** 仅用于同一字体解析器和密度下的纯文本。注音、行内图另有测量输入，不能命中此表。 */
internal data class ParagraphKey(val text: String, val style: ResolvedTextStyle, val width: Int)

/** 双重限额，既限制短段数量，也限制长段总字数。单段超限时只保留它自己。 */
internal class ParagraphLru<T : Any>(private val entries: Int, private val chars: Int) {
    private val values = LinkedHashMap<ParagraphKey, T>(16, 0.75f, true)
    private var length = 0

    @Synchronized
    operator fun get(key: ParagraphKey): T? = values[key]

    @Synchronized
    operator fun set(key: ParagraphKey, value: T) {
        if (values.put(key, value) == null) length += key.text.length
        while (values.size > 1 && (values.size > entries || length > chars)) {
            val oldest = values.keys.first()
            length -= oldest.text.length
            values.remove(oldest)
        }
    }
}

/**
 * 分页长期持有轻量行坐标。刚排完的段和实际在看的段分开保留绘制句柄，
 * 防止后台续排和预载邻章挤掉屏幕上的字。昂贵的重建在锁外执行。
 */
internal class ParagraphCache<L : Any> {
    private val metrics = ParagraphLru<MeasuredParagraph>(2048, 128 * 1024)
    private val recent = ParagraphLru<L>(192, 24 * 1024)
    private val visible = ParagraphLru<L>(96, 12 * 1024)

    fun measure(
        key: ParagraphKey,
        layout: () -> L,
        restore: () -> L,
        extract: (L, () -> L) -> MeasuredParagraph,
    ): MeasuredParagraph {
        metrics[key]?.let { return it }
        val initial = layout()
        recent[key] = initial
        val paragraph = extract(initial) {
            visible[key] ?: (recent[key] ?: restore()).also { visible[key] = it }
        }
        metrics[key] = paragraph
        return paragraph
    }
}
