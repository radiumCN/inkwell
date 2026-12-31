package com.radium.inkwell.ui.reader

import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.data.repo.TitleMatch
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.reader.render.readableSelectionText
import kotlin.math.abs

/**
 * 只换算展示用的章号，保留原地址。换源或追更后找不到的书签仍能复制、删除。
 * 本地书按阅读器的章号存取，EPUB 的目录不一定列出每一章，也可能一章有多个锚点。
 */
internal fun resolveBookmarks(
    marks: List<BookmarkEntity>,
    toc: List<TocItem>,
    chapterCount: Int,
): List<BookmarkEntity> {
    if (marks.isEmpty()) return emptyList()
    // 目录缓存状态更新也会重新发射。只给书签涉及的地址建索引，不为每一章分配列表。
    val byUrl by lazy {
        val urls = marks.mapTo(HashSet()) { it.chapterUrl }
        toc.asSequence().filter { it.chapterUrl != null && it.chapterUrl in urls }.groupBy { it.chapterUrl }
    }
    val byTitle by lazy {
        val titles = marks.mapTo(HashSet()) { TitleMatch.normalizeChapter(it.chapterTitle) }
        val indices = HashMap<String, Int>()
        for (item in toc) {
            val title = TitleMatch.normalizeChapter(item.title)
            if (title.isNotEmpty() && title in titles) indices[title] = if (title in indices) -1 else item.index
        }
        indices
    }
    return marks.map { mark ->
        val index = if (mark.chapterUrl.isEmpty()) {
            mark.chapterIndex
        } else {
            val sameUrl = byUrl[mark.chapterUrl]
            val title = TitleMatch.normalizeChapter(mark.chapterTitle)
            // 同一 URL 在不同章节复用时先认标题，其次才是旧章号。地址失效时只接受明确的章名。
            sameUrl?.minWithOrNull(
                compareBy<TocItem> { TitleMatch.normalizeChapter(it.title) != title }
                    .thenBy { abs(it.index - mark.chapterIndex) },
            )?.index ?: byTitle[title]
        }
        val resolved = index?.takeIf { it in 0 until chapterCount } ?: -1
        if (resolved == mark.chapterIndex) mark else mark.copy(chapterIndex = resolved)
    }
}

// 隐藏卷名时，虚拟章标题只排末尾的章名。正文仍从完整标题之后开始。
private fun Paginator.Result.textBase(index: Int): Int = if (index == 0) {
    (elementOffsets[1] - chapter.title.length).coerceAtLeast(0)
} else elementOffsets[index]

/** [hiddenTopPx] 只计滚出正文视口的高度。跳过整行的行内图和空白，优先摘正文。 */
internal fun Paginator.Result.firstVisibleDisplayOffset(page: RenderablePage, hiddenTopPx: Float): Int? {
    if (!complete || elementOffsets.size < 2 || page.spec.chapterIndex != chapter.chapterIndex) return null
    var titleOffset: Int? = null
    for (item in page.spec.items) {
        if (item !is PageItem.TextSlice || item.yTopInPage + item.height <= hiddenTopPx) continue
        val paragraph = page.measured[item.elementIndex] ?: continue
        val top = item.yTopInPage - paragraph.lineTop(item.startLine)
        for (line in item.lineRange) {
            if (top + paragraph.lineBottom(line) <= hiddenTopPx) continue
            var from = paragraph.lineStartOffset(line)
            val to = minOf(paragraph.lineEndOffset(line), paragraph.text.length)
            while (from < to && paragraph.text[from].isWhitespace()) from++
            if (from >= to) continue
            val offset = textBase(item.elementIndex) + from
            if (item.elementIndex != 0) return offset
            titleOffset = offset
            break
        }
    }
    return titleOffset
}

/** 选区保留全文和跨段边界；页签只记一个位置，取首段可见文字作摘要。 */
internal fun Paginator.Result.createBookmark(
    bookId: String,
    page: RenderablePage,
    chapterUrl: String = "",
    selection: TextSelection? = null,
    displayOffset: Int? = null,
    chapterTitle: String = chapter.title,
): BookmarkEntity? {
    val spec = page.spec
    if (!complete || elementOffsets.size < 2 || chapter.pages.getOrNull(spec.pageIndexInChapter) != spec) return null
    val start: Int
    val end: Int
    val excerpt: String
    if (selection != null) {
        if (selection.isEmpty || selection.elementIndex > selection.endElementIndex) return null
        val first = measured[selection.elementIndex] ?: return null
        val last = measured[selection.endElementIndex] ?: return null
        if (selection.start !in first.text.indices || selection.end !in 1..last.text.length) return null
        start = textBase(selection.elementIndex) + selection.start
        end = textBase(selection.endElementIndex) + selection.end
        if (start < spec.startCharOffset || end > spec.endCharOffset || start >= end) return null
        excerpt = page.readableSelectionText(selection)
    } else {
        val visible = displayOffset ?: firstVisibleDisplayOffset(page, 0f)
        start = visible ?: spec.startCharOffset
        end = start
        // 独立插图不占偏移。只保存可按偏移返回的图片页，避免把书签落到下一页。
        excerpt = when {
            visible != null -> visibleText(page, visible, null)?.text?.trimEnd() ?: return null
            spec.items.any { it is PageItem.ImageBox } -> "图片页"
            else -> return null
        }
    }
    val original = textOffsets.toOriginal(start)
    val originalEnd = textOffsets.toOriginal(end)
    if (chapter.pageIndexFor(textOffsets.toDisplay(original)) != spec.pageIndexInChapter ||
        (selection != null && originalEnd <= original) || excerpt.isBlank()
    ) return null
    return BookmarkEntity(
        bookId = bookId,
        chapterIndex = spec.chapterIndex,
        chapterUrl = chapterUrl,
        chapterTitle = chapterTitle,
        charOffset = original,
        endOffset = originalEnd,
        excerpt = excerpt,
    )
}

internal fun Paginator.Result.hasPageBookmark(
    page: RenderablePage,
    marks: List<BookmarkEntity>,
    includeSelections: Boolean = false,
    firstVisible: Int? = null,
): Boolean = marks.any { mark ->
    if (mark.chapterIndex != page.spec.chapterIndex || mark.chapterIndex != chapter.chapterIndex) return@any false
    if (!includeSelections && mark.endOffset != mark.charOffset) return@any false
    val start = textOffsets.toDisplay(mark.charOffset)
    if (chapter.pageIndexFor(start) != page.spec.pageIndexInChapter) return@any false
    // 滚动后，已滑出视口的页首书签不应阻止保存当前可见的首行。
    firstVisible == null || start == firstVisible || (includeSelections && start > firstVisible)
}

/** 有单段摘录且原位置不匹配时，等整章可供查找后再显示，避免先闪过一个错误位置。 */
internal fun Paginator.Result.acceptsBookmarkPosition(mark: BookmarkEntity): Boolean {
    val text = mark.excerpt
    if (elementOffsets.size < 2 || mark.chapterIndex != chapter.chapterIndex) return false
    if (mark.endOffset <= mark.charOffset || text.length < 4 || '\n' in text) return true
    val old = textOffsets.toDisplay(mark.charOffset)
    // 常态只检查目标页。插图可与正文共用起始偏移，不能简单按偏移二分查元素。
    val page = chapter.pages.getOrNull(chapter.pageIndexFor(old)) ?: return false
    for (item in page.items) {
        if (item !is PageItem.TextSlice) continue
        val i = item.elementIndex
        if (measured[i]?.text?.regionMatches(old - textBase(i), text, 0, text.length) == true) return true
    }
    return false
}

/** 正文更新或净化规则删去前文后，优先取离原位置最近的完全匹配。 */
internal fun Paginator.Result.relocateBookmark(mark: BookmarkEntity): BookmarkEntity {
    if (!complete || elementOffsets.size < 2 || mark.chapterIndex != chapter.chapterIndex ||
        chapter.pages.isEmpty() || acceptsBookmarkPosition(mark)
    ) return mark
    val text = mark.excerpt
    val old = textOffsets.toDisplay(mark.charOffset)
    var nearest = old
    var distance = Int.MAX_VALUE
    for ((index, paragraph) in measured) {
        // 失败图片提示也在测量表里，但这类提示没有对应的字符区间。
        if (index == 0 || elementOffsets[index] == elementOffsets[index + 1]) continue
        val base = elementOffsets[index]
        var at = paragraph.text.indexOf(text)
        while (at != -1) {
            if (abs(base + at - old) < distance) {
                nearest = base + at
                distance = abs(nearest - old)
            }
            at = paragraph.text.indexOf(text, at + 1)
        }
    }
    if (nearest == old) return mark
    return mark.copy(charOffset = textOffsets.toOriginal(nearest), endOffset = textOffsets.toOriginal(nearest + text.length))
}

/** 只高亮目标页实际露出的文字。重排后原选区的尾部可能已经在另一页。 */
internal fun Paginator.Result.bookmarkHighlight(page: RenderablePage, mark: BookmarkEntity): TextSelection? {
    if (!complete || elementOffsets.size < 2 || mark.chapterIndex != page.spec.chapterIndex ||
        mark.chapterIndex != chapter.chapterIndex
    ) return null
    val start = textOffsets.toDisplay(mark.charOffset)
    if (start !in page.spec.startCharOffset until page.spec.endCharOffset) return null
    val end = mark.endOffset.takeIf { it > mark.charOffset }?.let(textOffsets::toDisplay)
    return visibleText(page, start, end)
}

private const val PAGE_EXCERPT_LENGTH = 80

/** 显示偏移 → 本页段落坐标。复用选字的抽取逻辑，行内图两边的词之间会补空格。 */
private fun Paginator.Result.visibleText(page: RenderablePage, start: Int, end: Int?): TextSelection? {
    var selection: TextSelection? = null
    for (item in page.spec.items) {
        if (item !is PageItem.TextSlice) continue
        val i = item.elementIndex
        val paragraph = page.measured[i] ?: continue
        val base = textBase(i)
        val from = maxOf(paragraph.lineStartOffset(item.startLine), start - base)
        var to = minOf(paragraph.lineEndOffset(item.endLine), paragraph.text.length)
        if (from >= to) continue
        if (end != null) {
            to = minOf(to, end - base)
        } else if (to - from > PAGE_EXCERPT_LENGTH) {
            to = from + PAGE_EXCERPT_LENGTH
            if (paragraph.text[to - 1].isHighSurrogate()) to--
        }
        if (from >= to) break
        selection = selection?.copy(endElementIndex = i, end = to) ?: TextSelection(i, from, to, "")
        if (end == null || base + to >= end) break
    }
    return selection?.let { it.copy(text = page.readableSelectionText(it)) }
}
