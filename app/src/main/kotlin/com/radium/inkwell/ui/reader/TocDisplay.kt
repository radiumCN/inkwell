package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.util.ChapterOrdinal
import com.radium.inkwell.core.util.VolumeChapterTitle
import com.radium.inkwell.data.prefs.BookTocRule
import kotlin.math.abs
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class TocVolume(val firstChapter: Int, val title: VolumeChapterTitle)

internal data class TocDisplayRow(val item: TocItem, val title: String, val volumeHeading: String?)

private sealed interface TocSearchTarget {
    data class Local(val index: Int, val anchor: String?) : TocSearchTarget
    // 完整地址可能带请求选项；标题和变量也可能参与书源正文规则。
    data class Online(val url: String, val title: String, val variable: String) : TocSearchTarget
}

private data class NumberedRunMatch(val folder: HttpUrl, val titles: List<String>, val offset: Int)

private const val REPEATED_RUN_SIZE = 4

/** 先在原目录上划分相邻卷，搜索隐藏中间条目时也能区分隔开的同名卷。 */
internal fun tocVolumes(titles: List<String>): List<TocVolume?> {
    var previous: String? = null
    var start = 0
    return titles.mapIndexed { index, title ->
        val parts = VolumeChapterTitle.parse(title)
        val volume = parts?.volume
        if (previous != volume) start = index
        previous = volume
        parts?.let { TocVolume(start, it) }
    }
}

internal fun displayToc(
    toc: List<TocItem>,
    volumes: List<TocVolume?>,
    rule: BookTocRule,
    reversed: Boolean = false,
    query: String = "",
    titles: List<String>? = null,
    simplifiedQuery: String = query,
    currentKey: Int? = null,
): List<TocDisplayRow> = buildList {
    val indices = if (reversed) toc.indices.reversed() else toc.indices
    val matchedTargets = if (query.isNotEmpty()) HashMap<TocSearchTarget, Int>() else null
    val matchedRuns = if (query.isNotEmpty()) HashMap<NumberedRunMatch, Int>() else null
    val titleCounts by lazy(LazyThreadSafetyMode.NONE) { toc.groupingBy(TocItem::title).eachCount() }
    var previousVolume: Int? = null
    for (index in indices) {
        val item = toc[index]
        val fullTitle = titles?.get(index) ?: item.title
        val volume = if (rule == BookTocRule.ORIGINAL) null else volumes.getOrNull(index)
        val title = volume?.title?.chapter ?: fullTitle
        if (query.isNotEmpty() && !fullTitle.contains(query, ignoreCase = true) &&
            (simplifiedQuery.isEmpty() || !fullTitle.contains(simplifiedQuery, ignoreCase = true))
        ) continue

        if (matchedTargets != null && matchedRuns != null) {
            val url = item.chapterUrl
            val target = if (url.isNullOrBlank()) {
                TocSearchTarget.Local(item.index, item.anchor)
            } else TocSearchTarget.Online(url, item.title, item.chapterVariable)
            val ordinal = if (target is TocSearchTarget.Online && titleCounts.getValue(item.title) > 1) {
                ChapterOrdinal.of(item.title)
            } else null
            val runMatches = if (ordinal != null) numberedRunMatches(toc, index, ordinal) else emptyList()
            val previous = matchedTargets[target] ?: runMatches.firstNotNullOfOrNull(matchedRuns::get)
            matchedTargets[target] = previous ?: size
            if (previous != null) {
                val row = get(previous)
                if (prefersSearchMatch(item, row.item, currentKey)) set(previous, row.copy(item = item))
                continue
            }
            runMatches.forEach { matchedRuns[it] = size }
        }

        val heading = volume?.title?.volume.takeIf {
            rule == BookTocRule.GROUP_VOLUMES && volume?.firstChapter != previousVolume
        }
        add(TocDisplayRow(item, title, heading))
        previousVolume = volume?.firstChapter
    }
}

/** 同一目录可能把一段编号连续的章节复制到新地址。单个同名条目不足以识别这种重复。 */
private fun numberedRunMatches(toc: List<TocItem>, index: Int, ordinal: Int): List<NumberedRunMatch> {
    val folder = toc[index].plainChapterFolder() ?: return emptyList()
    return (0 until REPEATED_RUN_SIZE).mapNotNull { offset ->
        val start = index - offset
        val end = start + REPEATED_RUN_SIZE
        if (start < 0 || end > toc.size) return@mapNotNull null
        val startNumber = ChapterOrdinal.of(toc[start].title) ?: return@mapNotNull null
        val nextNumber = ChapterOrdinal.of(toc[start + 1].title) ?: return@mapNotNull null
        val step = nextNumber - startNumber
        if (abs(step) != 1 || startNumber != ordinal - offset * step) return@mapNotNull null
        val run = toc.subList(start, end)
        val consecutive = run.indices.all { position ->
            val chapter = run[position]
            ChapterOrdinal.of(chapter.title) == startNumber + position * step && chapter.plainChapterFolder() == folder
        }
        if (consecutive) NumberedRunMatch(folder, run.map(TocItem::title), offset) else null
    }
}

private fun TocItem.plainChapterFolder() = chapterUrl
    ?.takeIf { chapterVariable.isEmpty() && '{' !in it }
    ?.toHttpUrlOrNull()
    ?.takeIf { it.encodedQuery == null && it.encodedFragment == null }
    ?.resolve(".")

private fun prefersSearchMatch(candidate: TocItem, previous: TocItem, currentKey: Int?): Boolean = when {
    candidate.key == currentKey -> true
    previous.key == currentKey -> false
    candidate.cached != previous.cached -> candidate.cached
    candidate.chapterUrl != null && currentKey != null ->
        abs(candidate.index - currentKey) < abs(previous.index - currentKey)
    else -> false
}

internal fun previewToc(
    toc: List<TocItem>,
    volumes: List<TocVolume?>,
    rule: BookTocRule,
    currentKey: Int?,
    titles: List<String>? = null,
): List<TocDisplayRow> {
    val current = toc.indexOfFirst { it.key == currentKey }.coerceAtLeast(0)
    val match = if (rule == BookTocRule.ORIGINAL) -1 else {
        listOf(current, current - 1, current + 1).firstOrNull { volumes.getOrNull(it) != null }
            ?: volumes.indexOfFirst { it != null }
    }
    val from = if (match >= 0) match else current.coerceAtMost((toc.size - 2).coerceAtLeast(0))
    val to = (from + 2).coerceAtMost(toc.size)
    val sampleVolumes = if (volumes.isEmpty()) emptyList() else volumes.subList(from, to)
    return displayToc(toc.subList(from, to), sampleVolumes, rule, titles = titles?.subList(from, to))
}
