package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.asParagraph
import com.radium.inkwell.core.model.textOrNull
import com.radium.inkwell.reader.paginate.ChapterTextOffsets

/** 本地书继续用旧版折叠空白的字符流保存和同步阅读进度。 */
internal fun bookFormatOffsets(title: String, content: ChapterContent, checkActive: () -> Unit = {}): ChapterTextOffsets {
    val legacy = content.legacyElements ?: return ChapterTextOffsets.Identity
    val removed = mutableListOf<ChapterTextOffsets.Change>()
    // 逐字注音会打断所有相邻汉字，不能靠查找相同后缀恢复进度。先剔除旧版的注音和行号。
    val original = legacy.positionText(title.length, removed)
    val addedCaptions = mutableListOf<ChapterTextOffsets.Change>()
    // 表题的位置由解析器确定，即使相邻表格的正文很短，也能逐字对齐。
    val display = content.elements.positionText(title.length, addedCaptions = addedCaptions)
    val changes = mutableListOf<ChapterTextOffsets.Change>()
    var from = 0
    var to = 0
    var steps = 0

    fun skipTo(fromEnd: Int, toEnd: Int) {
        if (fromEnd - from != toEnd - to) {
            changes += ChapterTextOffsets.Change(title.length + from, title.length + fromEnd, title.length + to, title.length + toEnd)
        }
        from = fromEnd
        to = toEnd
    }

    while (from < original.length && to < display.length) {
        if (steps++ % 4096 == 0) checkActive()
        val before = original.codePointAt(from)
        val after = display.codePointAt(to)
        if (before == after) {
            val width = Character.charCount(before)
            from += width
            to += width
        } else if (original[from].isWhitespace() || display[to].isWhitespace()) {
            // 换行、缩进以及旧版把段首/段尾去掉的空白都属于同一个字间位置。
            skipTo(original.afterWhitespace(from), display.afterWhitespace(to))
        } else {
            // 表题等会增删文字。优先在附近找回共同正文，避免误把后面的段落都算作改动。
            val match = sharedTextNear(original, display, from, to)
            if (match != null) {
                skipTo(match.first, match.second)
            } else {
                // 大段内容发生变化时，至少保留仍能精确匹配的末尾。按字符走，避免切开代理对。
                var fromEnd = original.length
                var toEnd = display.length
                while (fromEnd > from && toEnd > to) {
                    val oldEnd = original.beforeWhitespace(from, fromEnd)
                    val newEnd = display.beforeWhitespace(to, toEnd)
                    if (oldEnd == from || newEnd == to) break
                    val point = original.codePointBefore(oldEnd)
                    if (point != display.codePointBefore(newEnd)) break
                    val width = Character.charCount(point)
                    fromEnd = oldEnd - width
                    toEnd = newEnd - width
                }
                skipTo(fromEnd, toEnd)
            }
        }
    }
    skipTo(original.length, display.length)
    return listOf(removed, changes, addedCaptions).fold(ChapterTextOffsets.Identity) { offsets, stage ->
        if (stage.isEmpty()) offsets else offsets.then(ChapterTextOffsets(stage))
    }
}

private fun List<ContentElement>.positionText(
    titleLength: Int = 0,
    removed: MutableList<ChapterTextOffsets.Change>? = null,
    addedCaptions: MutableList<ChapterTextOffsets.Change>? = null,
): String = buildString {
    var skippedLength = 0
    for (element in this@positionText) {
        val ruby = when (element) {
            is ContentElement.Paragraph -> element.legacyRubyRanges
            is ContentElement.Heading -> element.legacyRubyRanges
            else -> emptyList()
        }
        val numbers = (element as? ContentElement.Paragraph)?.legacyLineNumbers.orEmpty()
        when {
            removed != null && (ruby.isNotEmpty() || numbers.isNotEmpty()) -> {
                val text = checkNotNull(element.textOrNull)
                val paragraphStart = length
                var offset = 0
                var r = 0
                var n = 0
                while (r < ruby.size || n < numbers.size) {
                    val isRuby = n == numbers.size || (r < ruby.size && ruby[r].first < numbers[n].first)
                    val range = if (isRuby) ruby[r++] else numbers[n++]
                    append(text, offset, range.first)
                    val displayOffset = titleLength + length
                    val start = displayOffset + skippedLength
                    val width = range.last - range.first + 1
                    val anchor = if (isRuby && length > paragraphStart) {
                        displayOffset - Character.charCount(Character.codePointBefore(this, length))
                    } else displayOffset
                    removed += ChapterTextOffsets.Change(start, start + width, displayOffset, displayOffset, anchor)
                    skippedLength += width
                    offset = range.last + 1
                }
                append(text, offset, text.length)
            }
            addedCaptions != null && element is ContentElement.Paragraph && element.isTableCaption -> {
                val offset = titleLength + length
                val start = offset + skippedLength
                addedCaptions += ChapterTextOffsets.Change(offset, offset, start, start + element.text.length)
                skippedLength += element.text.length
            }
            // Paginator 的分隔线占一位，图片占零位，元素之间不加字符。
            element == ContentElement.Divider -> append('\uFFFC')
            else -> element.asParagraph().textOrNull?.let(::append)
        }
    }
}

private fun String.afterWhitespace(start: Int): Int {
    var end = start
    while (end < length && this[end].isWhitespace()) end++
    return end
}

private fun String.beforeWhitespace(start: Int, end: Int): Int {
    var offset = end
    while (offset > start && this[offset - 1].isWhitespace()) offset--
    return offset
}

private class NonWhitespaceWindow(source: String, start: Int) {
    private val end = minOf(source.length, start + 2048)
    val offsets = IntArray(end - start)
    val text = buildString(end - start) {
        for (offset in start until end) {
            val char = source[offset]
            if (char.isWhitespace()) continue
            offsets[length] = offset
            append(char)
        }
    }
}

private fun sharedTextNear(original: String, display: String, from: Int, to: Int): Pair<Int, Int>? {
    val oldWindow = NonWhitespaceWindow(original, from)
    val newWindow = NonWhitespaceWindow(display, to)
    var nearest: Pair<Int, Int>? = null
    var distance = Int.MAX_VALUE

    fun record(old: Int, new: Int) {
        if (old + new >= distance) return
        nearest = oldWindow.offsets[old] to newWindow.offsets[new]
        distance = old + new
    }

    fun scan(source: String, target: String, recordMatch: (Int, Int) -> Unit) {
        val length = 8
        for (start in 0..minOf(48, source.length - length)) {
            if (start >= distance) break
            if (source[start].isLowSurrogate()) continue
            val match = target.indexOf(source.substring(start, start + length))
            if (match >= 0) recordMatch(start, match)
        }
    }

    scan(oldWindow.text, newWindow.text, ::record)
    scan(newWindow.text, oldWindow.text) { new, old -> record(old, new) }
    return nearest
}
