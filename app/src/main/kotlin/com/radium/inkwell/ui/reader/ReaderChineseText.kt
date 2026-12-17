package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.RubyAnnotation
import com.radium.inkwell.core.model.asParagraph
import com.radium.inkwell.core.model.charLength
import com.radium.inkwell.core.source.Purifier
import com.radium.inkwell.reader.paginate.ChapterTextOffsets

internal data class ReaderChineseText(
    val title: String,
    val content: ChapterContent,
    val offsets: ChapterTextOffsets = ChapterTextOffsets.Identity,
)

internal fun projectSimplifiedText(original: String, convert: (String) -> String): Purifier.TextProjection {
    val simplified = convert(original)
    val changes = mutableListOf<ChapterTextOffsets.Change>()
    recordSimplifiedChanges(original, simplified, 0, 0, changes)
    val offsets = if (changes.isEmpty()) ChapterTextOffsets.Identity else ChapterTextOffsets(changes)
    return Purifier.TextProjection(simplified, offsets::toOriginal)
}

internal fun simplifyReaderChapter(
    title: String,
    content: ChapterContent,
    convert: (String) -> String,
    checkActive: () -> Unit = {},
): ReaderChineseText {
    var originalOffset = 0
    var displayOffset = 0
    val changes = mutableListOf<ChapterTextOffsets.Change>()

    fun convertText(text: String): String {
        val simplified = convert(text)
        recordSimplifiedChanges(text, simplified, originalOffset, displayOffset, changes)
        originalOffset += text.length
        displayOffset += simplified.length
        return simplified
    }

    fun remapRuby(
        ruby: List<RubyAnnotation>, changeStart: Int, oldStart: Int, newStart: Int,
    ): List<RubyAnnotation> {
        if (ruby.isEmpty() || changeStart == changes.size) return ruby
        val offsets = ChapterTextOffsets(changes)
        return ruby.mapNotNull {
            val start = offsets.toDisplay(oldStart + it.start) - newStart
            val end = offsets.toDisplay(oldStart + it.endExclusive) - newStart
            if (start < end) it.copy(start = start, endExclusive = end) else null
        }
    }

    fun remapSpan(startInElem: Int, endInElem: Int, offsets: ChapterTextOffsets, oldStart: Int, newStart: Int): Pair<Int, Int>? {
        val start = offsets.toDisplay(oldStart + startInElem) - newStart
        val end = offsets.toDisplay(oldStart + endInElem) - newStart
        return if (start < end) start to end else null
    }

    val simplifiedTitle = convertText(title)
    val elements = content.elements.map { source ->
        checkActive()
        when (val element = source.asParagraph()) {
            is ContentElement.Paragraph -> {
                val oldStart = originalOffset
                val newStart = displayOffset
                val changeStart = changes.size
                val text = convertText(element.text)
                val offsets = if (changes.size == changeStart) null else ChapterTextOffsets(changes)
                val images = if (offsets == null || element.inlineImages.isEmpty()) {
                    element.inlineImages
                } else {
                    element.inlineImages.map { it.copy(offset = offsets.toDisplay(oldStart + it.offset) - newStart) }
                }
                val colors = if (offsets == null || element.colorSpans.isEmpty()) element.colorSpans else {
                    element.colorSpans.mapNotNull { span ->
                        remapSpan(span.start, span.endExclusive, offsets, oldStart, newStart)?.let { (s, e) ->
                            span.copy(start = s, endExclusive = e)
                        }
                    }
                }
                val links = if (offsets == null || element.links.isEmpty()) element.links else {
                    element.links.mapNotNull { link ->
                        remapSpan(link.start, link.endExclusive, offsets, oldStart, newStart)?.let { (s, e) ->
                            link.copy(start = s, endExclusive = e)
                        }
                    }
                }
                val footnotes = if (offsets == null || element.footnotes.isEmpty()) element.footnotes else {
                    element.footnotes.mapNotNull { note ->
                        if (note.inlineImageIndex != null && note.start == note.endExclusive) {
                            val pos = offsets.toDisplay(oldStart + note.start) - newStart
                            note.copy(start = pos, endExclusive = pos)
                        } else {
                            remapSpan(note.start, note.endExclusive, offsets, oldStart, newStart)?.let { (s, e) ->
                                note.copy(start = s, endExclusive = e)
                            }
                        }
                    }
                }
                if (text == element.text) element else element.copy(
                    text = text,
                    inlineImages = images,
                    ruby = remapRuby(element.ruby, changeStart, oldStart, newStart),
                    colorSpans = colors,
                    links = links,
                    footnotes = footnotes,
                )
            }
            is ContentElement.Heading -> {
                val oldStart = originalOffset
                val newStart = displayOffset
                val changeStart = changes.size
                val text = convertText(element.text)
                val offsets = if (changes.size == changeStart) null else ChapterTextOffsets(changes)
                val colors = if (offsets == null || element.colorSpans.isEmpty()) element.colorSpans else {
                    element.colorSpans.mapNotNull { span ->
                        remapSpan(span.start, span.endExclusive, offsets, oldStart, newStart)?.let { (s, e) ->
                            span.copy(start = s, endExclusive = e)
                        }
                    }
                }
                val links = if (offsets == null || element.links.isEmpty()) element.links else {
                    element.links.mapNotNull { link ->
                        remapSpan(link.start, link.endExclusive, offsets, oldStart, newStart)?.let { (s, e) ->
                            link.copy(start = s, endExclusive = e)
                        }
                    }
                }
                if (text == element.text) element else element.copy(
                    text = text,
                    ruby = remapRuby(element.ruby, changeStart, oldStart, newStart),
                    colorSpans = colors,
                    links = links,
                )
            }
            is ContentElement.TableCell -> {
                val text = convertText(element.text)
                if (text == element.text) element else element.copy(text = text)
            }
            is ContentElement.Code -> {
                val text = convertText(element.text)
                if (text == element.text) element else element.copy(text = text)
            }
            else -> {
                originalOffset += element.charLength
                displayOffset += element.charLength
                element
            }
        }
    }
    val offsets = if (changes.isEmpty()) ChapterTextOffsets.Identity else ChapterTextOffsets(changes)
    val formatOffsets = bookFormatOffsets(title, content, checkActive)
    return ReaderChineseText(simplifiedTitle, content.copy(elements = elements), formatOffsets.then(offsets))
}

private fun recordSimplifiedChanges(
    source: String,
    target: String,
    originalOffset: Int,
    displayOffset: Int,
    changes: MutableList<ChapterTextOffsets.Change>,
) {
    if (source == target) return
    if (source.length == target.length && source.indices.none { source[it].isHighSurrogate() != target[it].isHighSurrogate() }) {
        return
    }

    fun record(from: Int, fromEnd: Int, to: Int, toEnd: Int) {
        changes += ChapterTextOffsets.Change(originalOffset + from, originalOffset + fromEnd, displayOffset + to, displayOffset + toEnd)
    }

    if (source.codePointCount(0, source.length) == target.codePointCount(0, target.length)) {
        // ICU 的繁简规则按对应汉字转换。生僻字可能在 BMP 和补充平面之间变化，UTF-16 宽度才会变。
        var from = 0
        var to = 0
        while (from < source.length) {
            val fromEnd = from + Character.charCount(source.codePointAt(from))
            val toEnd = to + Character.charCount(target.codePointAt(to))
            if (fromEnd - from != toEnd - to) record(from, fromEnd, to, toEnd)
            from = fromEnd
            to = toEnd
        }
    } else {
        // 若系统词表改写了字符个数，保留未改动前后缀的位置。
        var start = 0
        var fromEnd = source.length
        var toEnd = target.length
        while (start < fromEnd && start < toEnd && source.codePointAt(start) == target.codePointAt(start)) {
            start += Character.charCount(source.codePointAt(start))
        }
        while (fromEnd > start && toEnd > start && source.codePointBefore(fromEnd) == target.codePointBefore(toEnd)) {
            val width = Character.charCount(source.codePointBefore(fromEnd))
            fromEnd -= width
            toEnd -= width
        }
        record(start, fromEnd, start, toEnd)
    }
}
