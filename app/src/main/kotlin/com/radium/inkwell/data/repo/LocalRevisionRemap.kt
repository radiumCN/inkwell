package com.radium.inkwell.data.repo

import com.radium.inkwell.core.model.BookHandle
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.asParagraph
import com.radium.inkwell.core.model.textOrNull
import com.radium.inkwell.core.parser.txt.TxtBookHandle
import com.radium.inkwell.core.source.Purifier
import com.radium.inkwell.core.source.PurifyRule
import com.radium.inkwell.core.source.PurifyTimeoutException
import com.radium.inkwell.core.util.RepeatedTitle
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.data.source.IcuChineseConverter
import com.radium.inkwell.ui.reader.projectSimplifiedText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class LocalRemap(
    val chapterIndex: Int?,
    val charOffset: Int,
    val bookmarks: List<BookmarkEntity>,
    val unresolved: Int,
    val oldExcerpt: String,
    val newExcerpt: String,
    val firstDifference: Int?,
    val ruleSnapshot: List<PurifyRule>,
)

/** 页书签和进度可以正好在同一处。前者还要核对摘录，不能合并成一个待定位的位置。 */
private data class Anchor(val chapter: Int, val start: Int, val end: Int = start, val excerpt: String? = null) {
    val pageExcerpt get() = excerpt?.takeIf { start == end }
}
private fun BookmarkEntity.anchor() = Anchor(chapterIndex, charOffset, endOffset, excerpt)

private enum class Evidence { CONTEXT, PREFIX, BODY, TITLE_AND_BODY }

/**
 * 阅读位置按物理章节记录。EPUB 一份正文可以有多个目录锚点，不能拿逻辑目录下标换算。
 * 只读进度和书签所在章；按旧章分组，比较过一章就释放正文，不为对照保留两整本书。
 */
internal suspend fun remapLocalRevision(
    book: BookEntity,
    before: BookHandle,
    after: BookHandle,
    marks: List<BookmarkEntity>,
    rules: ReplaceRuleRepository,
): LocalRemap = withContext(Dispatchers.IO) {
    val old = before.chapters
    val new = after.chapters
    require(new.isNotEmpty()) { "新文件没有可读章节" }
    val common = minOf(old.size, new.size)
    val difference = (0 until common).firstOrNull { old[it].title != new[it].title }
        ?: common.takeIf { old.size != new.size }
    val snapshot = rules.localRuleSnapshot(book.title, book.id)
    val reader = RevisionReader(book, snapshot)

    val progress = Anchor(book.readChapterIndex, book.readCharOffset)
    val unread = book.readAt == 0L && progress == Anchor(0, 0)
    val positions = marks.mapTo(mutableSetOf()) { it.anchor() }.apply { add(progress) }
        .filter { it.chapter in old.indices }.groupBy { it.chapter }
    val wanted = positions.keys.mapTo(hashSetOf()) { TitleMatch.normalizeChapter(old[it].title) }
    val titles = mutableMapOf<String, MutableList<Int>>()
    new.forEachIndexed { index, ref ->
        val key = TitleMatch.normalizeChapter(ref.title)
        if (key.isNotEmpty() && key in wanted) {
            val indices = titles.getOrPut(key) { mutableListOf() }
            if (indices.size <= MAX_NAMESAKES) indices.add(index)
        }
    }
    var oldExcerpt = ""
    var newExcerpt = ""
    val mapped = mutableMapOf<Anchor, Anchor?>()
    for ((index, anchors) in positions) {
        ensureActive()
        val previous = reader.text(before, index)
        val positionsInText = anchors.associateWith(previous::alignExcerpt)
        if (index == progress.chapter) oldExcerpt = previous.excerpt(progress.start)
        val sameName = titles[TitleMatch.normalizeChapter(previous.title)].orEmpty()
        val hasText = previous.body.isNotBlank()
        // 纯追加时先核对原位，避免每卷都从「第一章」开始的书触发重名上限。
        val stable = index < (difference ?: common)
        val candidates = linkedSetOf<Int>()
        if (stable) candidates.add(index)
        if (sameName.size <= MAX_NAMESAKES) {
            candidates.addAll(sameName)
            // 插章后原来的「第 N 章」可能变成「第 N+1 章」。同名章只有局部命中时也必须核对邻章。
            for (near in (index - 1)..(index + 1)) if (near in new.indices) candidates.add(near)
        }
        var best: Evidence? = null
        for (candidate in candidates) {
            ensureActive()
            val current = reader.text(after, candidate)
            val sameBody = previous.body == current.body
            // 空卷标题也可单独占一页。图片不占文字偏移，不能只因两页都没有文字就判定图片相同。
            val inPlace = stable && candidate == index
            val unchanged = inPlace && sameBody && (hasText || previous.titleOnly && current.titleOnly)
            // 末章可能只是续写了几段。若另有整章匹配，仍以整章为准。
            val extended = inPlace && hasText && !sameBody && index == old.lastIndex && current.body.startsWith(previous.body)
            if (!unchanged && !extended && (sameName.size > MAX_NAMESAKES || !hasText)) continue
            val evidence = when {
                unchanged || sameBody && candidate in sameName -> Evidence.TITLE_AND_BODY
                sameBody -> Evidence.BODY
                extended -> Evidence.PREFIX
                else -> Evidence.CONTEXT
            }
            // 章首的公告或页尾的固定文案不能压过另一章完整一致的正文。只在同一证据等级内判重。
            if (best != null && evidence < best) continue
            if (best != null && evidence > best) anchors.forEach { mapped.remove(it) }
            best = evidence
            for (anchor in anchors) {
                ensureActive()
                val match = previous.locate(positionsInText.getValue(anchor), candidate, current, sameBody || extended) ?: continue
                mapped[anchor] = if (anchor in mapped) null else match
                if (anchor == progress) newExcerpt = current.excerpt(match.start)
            }
            if (unchanged || evidence == Evidence.TITLE_AND_BODY && sameName.size == 1) break
        }
    }
    val next = if (unread) Anchor(0, 0) else mapped[progress]
    if (unread && mapped[progress] != next) newExcerpt = reader.text(after, 0).excerpt(0)

    // 两个旧书签可能同时落到新书的同一位置。保留全部摘录，后者使用独立负章号以避开唯一键。
    val used = mutableSetOf<Anchor>()
    var missing = minOf(0, marks.minOfOrNull { it.chapterIndex } ?: 0)
    val bookmarks = marks.map { mark ->
        if (mark.chapterIndex < 0) return@map mark
        val target = mapped[mark.anchor()]
        if (target == null || !used.add(target)) mark.copy(chapterIndex = --missing)
        else mark.copy(
            chapterIndex = target.chapter,
            chapterTitle = if (new[target.chapter].title == old[mark.chapterIndex].title) mark.chapterTitle
                else new[target.chapter].title,
            charOffset = target.start, endOffset = target.end,
        )
    }
    LocalRemap(
        next?.chapter, next?.start ?: 0, bookmarks, bookmarks.count { it.chapterIndex < 0 },
        oldExcerpt, if (next == null) "" else newExcerpt, difference, snapshot,
    )
}

internal data class TxtPositions(val chapter: Int, val offset: Int, val bookmarks: List<BookmarkEntity>)

/**
 * 只拼与旧章区间重叠的新章。真实标题属于原文，固定分段标题和自动补的前言是额外插入的，
 * 在阅读器实际保存的坐标系中对齐，再把位置分配给各章。重复文字或跨章选段无法确认时保留旧目录。
 */
internal suspend fun remapTxtCatalog(
    book: BookEntity, before: TxtBookHandle, after: TxtBookHandle,
    marks: List<BookmarkEntity>, rules: List<PurifyRule>,
): TxtPositions? = withContext(Dispatchers.IO) {
    val progress = Anchor(book.readChapterIndex, book.readCharOffset)
    // 尚未翻页的书保持在开头，不必为它加载第一部分的所有正文。
    if (progress == Anchor(0, 0) && marks.isEmpty()) return@withContext TxtPositions(0, 0, marks)
    val reader = RevisionReader(book, rules)
    val positions = marks.filter { it.chapterIndex >= 0 }.mapTo(mutableSetOf()) { it.anchor() }
    positions.add(progress)
    val mapped = mutableMapOf<Anchor, Anchor>()
    for ((part, anchors) in positions.groupBy { it.chapter }) {
        ensureActive()
        val range = before.splits.getOrNull(part) ?: return@withContext null
        val old = reader.text(before, part)
        val previous = if (after.replacesFixedParts || part == 0 && old.title == "前言") old
            else RevisionText("", old.title + old.body, titleOnly = false)
        val first = after.splits.binarySearchBy(range.start) { it.start }.let {
            if (it >= 0) it else (-it - 2).coerceAtLeast(0)
        }
        val starts = mutableListOf<Int>()
        val window = buildString {
            for (index in first..after.splits.lastIndex) {
                if (after.splits[index].start >= range.end) break
                ensureActive()
                starts.add(length)
                val current = reader.text(after, index)
                append(current.title).append(current.body)
            }
        }
        val base = window.indexOf(previous.body).takeIf { it >= 0 && window.indexOf(previous.body, it + 1) < 0 }
        for (original in anchors) {
            ensureActive()
            val anchor = previous.alignExcerpt(original)
            if (part == 0 && anchor.start == 0 && anchor.end == 0) {
                mapped[original] = Anchor(0, 0)
                continue
            }
            // 选中了人造标题时不能把选区截短或悄悄变成页书签。
            if (anchor.start < previous.title.length && anchor.start != anchor.end) return@withContext null
            val from = (anchor.start - previous.title.length).coerceAtLeast(0)
            val to = (anchor.end - previous.title.length).coerceAtLeast(0)
            if (to !in from..previous.body.length) return@withContext null
            val at = base?.plus(from) ?: previous.relocate(from, to, window, allowLeftOnly = false)
                ?: return@withContext null
            val local = starts.indexOfLast { it <= at }
            if (local < 0 || at + (to - from) > (starts.getOrNull(local + 1) ?: window.length)) return@withContext null
            val offset = at - starts[local]
            mapped[original] = Anchor(first + local, offset, offset + (to - from))
        }
    }
    val next = mapped.getValue(progress)
    val used = mutableSetOf<Anchor>()
    val bookmarks = marks.map { mark ->
        if (mark.chapterIndex < 0) return@map mark
        val target = mapped.getValue(mark.anchor())
        if (!used.add(target)) return@withContext null
        mark.copy(chapterIndex = target.chapter, chapterTitle = after.chapters[target.chapter].title,
            charOffset = target.start, endOffset = target.end)
    }
    TxtPositions(next.chapter, next.start, bookmarks)
}

private class RevisionReader(private val book: BookEntity, snapshot: List<PurifyRule>) {
    private val purifier = Purifier.lenient(snapshot)
    private val converter = IcuChineseConverter()
    fun text(handle: BookHandle, index: Int): RevisionText = with(handle) {
        val title = chapters[index].title
        val raw = loadChapter(index)
        val cleaned = try {
            purifier.apply(raw) { projectSimplifiedText(it, converter::toSimplified) }
        } catch (_: PurifyTimeoutException) {
            // 与阅读页保持一致，规则超时用原文。
            raw
        }
        val content = RepeatedTitle.strip(cleaned, title, book.title)
        // 阅读器按转简和电子书格式映射之前的 UTF-16 坐标存取；完整章名占位，段与段之间没有换行。
        val body = buildString {
            for (element in content.legacyElements ?: content.elements) {
                if (element == ContentElement.Divider) append('\uFFFC')
                else element.asParagraph().textOrNull?.let { append(it) }
            }
        }
        return RevisionText(title, body, titleOnly = title.isNotBlank() && content.elements.isEmpty())
    }
}

private const val MAX_NAMESAKES = 6
private const val CONTEXT = 28
private const val WIDE_CONTEXT = 160
private const val MIN_CONTEXT = 10

private class RevisionText(val title: String, val body: String, val titleOnly: Boolean) {
    /** 加书签后可能改过净化规则。先在原版确认唯一的长摘录，避免拿已经偏移的坐标去匹配新版。 */
    fun alignExcerpt(anchor: Anchor): Anchor {
        val quote = anchor.excerpt ?: return anchor
        val length = anchor.end - anchor.start
        if (quote.length < MIN_CONTEXT || '\n' in quote || anchor.start < title.length ||
            (length != 0 && length != quote.length) || body.startsWith(quote, anchor.start - title.length)
        ) return anchor
        val at = body.indexOf(quote)
        if (at < 0 || body.indexOf(quote, at + 1) >= 0) return anchor
        val start = title.length + at
        return anchor.copy(start = start, end = start + length)
    }

    fun excerpt(offset: Int): String {
        val focus = (offset - title.length).coerceIn(0, body.length)
        val start = (focus - CONTEXT).coerceAtLeast(0)
        return body.substring(start, (start + 96).coerceAtMost(body.length))
            .trimStart { it.isLowSurrogate() }.trimEnd { it.isHighSurrogate() }.trim()
    }

    fun locate(anchor: Anchor, index: Int, other: RevisionText, keepOffset: Boolean): Anchor? {
        if (anchor.start < 0 || anchor.end !in anchor.start..(title.length + body.length)) return null
        val inTitle = anchor.start < title.length
        if (inTitle && (anchor.start != anchor.end || anchor.pageExcerpt != null) && title != other.title) return null
        val from = (anchor.start - title.length).coerceAtLeast(0)
        val to = (anchor.end - title.length).coerceAtLeast(0)
        val offset = if (keepOffset) from else {
            // 页签的起止相同，摘录才是这页要找的内容。转简、注音等使显示摘录与原文不同时，
            // 至少要求右侧正文仍在，不能仅靠前一段还在就把已删除的书签指到下一段。
            val quote = anchor.pageExcerpt?.takeIf { !inTitle && body.startsWith(it, from) }
            val verifyTo = if (quote == null) to else from + quote.length
            relocate(from, verifyTo, other.body, allowLeftOnly = anchor.pageExcerpt == null || verifyTo > from)
                ?: return null
        }
        if (inTitle) {
            if (offset != 0 && to > 0) return null
            return if (title == other.title) Anchor(index, anchor.start, anchor.end) else Anchor(index, 0)
        }
        val start = other.title.length + offset
        return Anchor(index, start, start + to - from)
    }

    /** 选段必须整体保留；页签和进度优先用双侧上下文。仅一边被修订时另一边仍可定位。 */
    fun relocate(from: Int, to: Int, target: String, allowLeftOnly: Boolean): Int? {
        fun match(start: Int, end: Int): Int? {
            if (end - start < MIN_CONTEXT || !allowLeftOnly && end == from) return null
            val text = body.substring(start, end)
            if (body.indexOf(text) != start || body.indexOf(text, start + 1) >= 0) return null
            val found = target.indexOf(text)
            if (found < 0 || target.indexOf(text, found + 1) >= 0) return null
            return found + from - start
        }
        // 相邻几段可能有相同的开头或结尾。先向两侧扩展到能区别段落的上下文，再尝试单侧。
        fun left(length: Int) = (from - length).coerceAtLeast(0)
        fun right(length: Int) = (to + length).coerceAtMost(body.length)
        match(left(CONTEXT), right(CONTEXT))?.let { return it }
        match(left(WIDE_CONTEXT), right(WIDE_CONTEXT))?.let { return it }
        val before = match(left(CONTEXT), to) ?: match(left(WIDE_CONTEXT), to)
        val after = match(from, right(CONTEXT)) ?: match(from, right(WIDE_CONTEXT))
        if (before != null && after != null && before != after) return null
        return before ?: after ?: match(from, to)
    }
}
