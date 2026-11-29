package com.radium.inkwell.core.model

/** 图两侧的空白只用于文本输出，段落本身仍使用旧的阅读进度偏移。 */
fun ContentElement.Paragraph.inlineImageSpaceOffsets(): List<Int> =
    text.inlineImageSpaceOffsets(inlineImages.asSequence().filter { it.spaceBefore || it.spaceAfter }.map(InlineImage::offset))

fun String.inlineImageSpaceOffsets(offsets: Sequence<Int>): List<Int> =
    offsets.filter { it > 0 && it < length && !this[it - 1].isWhitespace() && !this[it].isWhitespace() }
        .distinct().sorted().toList()

/** 选择或分页边界上的图片不引入首尾空格。 */
fun String.withInlineImageSpaces(offsets: List<Int>, start: Int = 0, end: Int = length): String {
    if (offsets.isEmpty()) return substring(start, end)
    return buildString {
        var previous = start
        for (offset in offsets) {
            if (offset <= previous || offset >= end) continue
            append(this@withInlineImageSpaces, previous, offset)
            append(' ')
            previous = offset
        }
        append(this@withInlineImageSpaces, previous, end)
    }
}
