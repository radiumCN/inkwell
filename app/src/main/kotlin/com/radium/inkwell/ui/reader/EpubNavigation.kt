package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.model.BookHandle
import com.radium.inkwell.core.model.asParagraph
import com.radium.inkwell.core.model.charLength
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.repo.ReplaceRuleRepository
import com.radium.inkwell.data.source.IcuChineseConverter
import com.radium.inkwell.reader.paginate.PaginatedChapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** 详情页点选的逻辑目录序号只属于当时的 EPUB。每次替换都会分配新的私有副本文件名。 */
data class EpubTocTarget(val index: Int, val fileName: String?) {
    fun matches(book: BookEntity): Boolean = if (fileName == null) {
        // 兼容旧的导航栈。没有版本标记时，只允许从未换过文件的书沿用序号。
        book.localFileUpdatedAt == 0L
    } else book.localPath?.substringAfterLast('/') == fileName
}

/** 仅供展示和目录导航。翻页引擎、书签、朗读及进度仍使用文件序号与原文字符偏移。 */
data class EpubSection(
    val entry: TocItem,
    val count: Int,
    val firstPage: Int,
    val pageCount: Int,
    val pageInSection: Int,
    val startOffset: Int,
    /** 下一处目录锚点或正文末尾，不受当前已交付页数的限制。 */
    val endOffset: Int,
    val previousKey: Int?,
    val nextKey: Int?,
)

internal val ReaderPageUi.displayPageIndex get() = epubSection?.pageInSection ?: pageInChapter
internal val ReaderPageUi.displayPageCount get() = epubSection?.pageCount ?: pageCount

/** 一个 XHTML 中的目录项共用物理章号。按锚点偏移找在读项，按钮则保留出版物的目录顺序。 */
internal class EpubReaderNavigation(private val entries: List<TocItem>) {
    private val count = entries.size
    private val byFile = entries.groupBy { it.index }
    val hasSharedFiles = byFile.values.any { items ->
        items.size > 1 && items.any { it.anchor != items.first().anchor }
    }

    /** 正文内的普通小标题不分章。只把同一文件中不同目录目标交给分页器核对。 */
    fun sectionAnchors(chapterIndex: Int): Set<String> {
        val items = byFile[chapterIndex] ?: return emptySet()
        if (items.all { it.anchor == items.first().anchor }) return emptySet()
        return items.mapNotNullTo(mutableSetOf()) { it.anchor }
    }

    private data class Point(val entry: TocItem, val offset: Int)

    // 只缓存最近一个多锚点文件。字号、繁简和净化引起重排时锚点表会更换，不能复用旧位置。
    private var lastOffsets: Map<String, Int>? = null
    private var lastFile = -1
    private var points = emptyList<Point>()

    private fun adjacent(entry: TocItem, direction: Int): Int? {
        var key = entry.key + direction
        while (key in entries.indices) {
            val candidate = entries[key]
            if (candidate.index != entry.index || candidate.anchor != entry.anchor) return key
            key += direction
        }
        return null
    }

    fun section(chapter: PaginatedChapter, page: Int, offset: Int, jumpedAnchor: String? = null): EpubSection? {
        val items = byFile[chapter.chapterIndex] ?: return null
        if (items.size == 1) {
            val item = items.first()
            return EpubSection(
                item, count, 0, chapter.pages.size, page, 0, chapter.totalChars, adjacent(item, -1), adjacent(item, 1),
            )
        }
        if (lastFile != chapter.chapterIndex || lastOffsets !== chapter.anchorOffsets) {
            lastFile = chapter.chapterIndex
            lastOffsets = chapter.anchorOffsets
            points = items.mapNotNull { item ->
                val start = if (item.anchor == null) 0 else chapter.anchorOffsets[item.anchor] ?: return@mapNotNull null
                Point(item, start)
            }.sortedBy { it.offset }
        }
        if (points.isEmpty()) return null

        // 找最后一个不晚于游标的锚点。多个位置挤在同一页时，点目录的精确目标优先。
        var low = 0
        var high = points.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (points[mid].offset <= offset) low = mid + 1 else high = mid
        }
        val jumped = if (jumpedAnchor == null) -1 else points.indexOfFirst { it.entry.anchor == jumpedAnchor }
        var index = jumped.takeIf { it >= 0 } ?: (low - 1).coerceAtLeast(0)
        if (jumped < 0) while (index > 0 && points[index - 1].offset == points[index].offset) index--
        val point = points[index]
        // 下一章可能从本页中间开始，两章都应计入这张物理页。
        val first = if (index == 0) 0 else chapter.pageIndexFor(point.offset)
        var end = index + 1
        while (end < points.size && points[end].offset == point.offset) end++
        val next = points.getOrNull(end)?.offset
        val last = next?.let { chapter.pageIndexFor(it - 1).coerceAtLeast(first) } ?: chapter.pages.lastIndex
        return EpubSection(
            point.entry, count, first, last - first + 1, page.coerceIn(first, last) - first,
            if (index == 0) 0 else point.offset, next ?: chapter.totalChars,
            adjacent(point.entry, -1), adjacent(point.entry, 1),
        )
    }
}

/** 详情页按保存的物理章和原文偏移定位目录。只有同一文件内要区分多个目标时才读取该文件。 */
internal suspend fun BookHandle.epubCurrentTocIndex(
    book: BookEntity,
    replaceRules: ReplaceRuleRepository,
    chineseConverter: IcuChineseConverter,
): Int {
    val chapterIndex = book.readChapterIndex
    // 封面、序言等可能在阅读顺序里但没有目录项，此时不高亮无关章节。
    val first = toc.indexOfFirst { it.chapterIndex == chapterIndex }
    if (first < 0 || book.readCharOffset <= 0) return first
    val title = chapters.getOrNull(chapterIndex)?.title ?: return first
    if (book.readCharOffset < title.length) return first
    if (toc.none { it.chapterIndex == chapterIndex && it.anchor != toc[first].anchor }) return first
    return try {
        val raw = withContext(Dispatchers.IO) { loadChapter(chapterIndex) }
        val purified = purifyReaderContent(raw, book, book.id, replaceRules, chineseConverter).content
        withContext(Dispatchers.Default) {
            val content = prepareReaderChapter(purified, title, book.title)
            // 进度保存时已还原繁简转换，这里只需映射旧版注音、表格等格式造成的偏移差异。
            val offset = bookFormatOffsets(title, content) { ensureActive() }.toDisplay(book.readCharOffset)
            // 与 Paginator 保持同一字符流，章标题计入进度，列表和引用先降为正文，图片不占字符。
            val starts = IntArray(content.elements.size + 1)
            starts[0] = title.length
            content.elements.forEachIndexed { index, element ->
                if (index % 4096 == 0) ensureActive()
                starts[index + 1] = starts[index] + element.asParagraph().charLength
            }
            var current = first
            var nearest = -1
            for ((index, entry) in toc.withIndex()) {
                if (entry.chapterIndex != chapterIndex) continue
                val anchor = entry.anchor ?: continue
                val element = content.anchors[anchor] ?: continue
                val start = starts.getOrNull(element) ?: continue
                val target = start + (content.anchorOffsets[anchor] ?: 0)
                if (target <= offset && target > nearest) {
                    nearest = target
                    current = index
                }
            }
            current
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // 正文损坏不影响已经解析出的目录。保留该物理章的第一项，仍允许选择其他章节。
        first
    }
}
