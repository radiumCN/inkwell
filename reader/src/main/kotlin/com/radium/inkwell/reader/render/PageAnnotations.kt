package com.radium.inkwell.reader.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.TextLayoutResult
import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.TextLink
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import kotlin.math.hypot

/** 页面内可交互电子书元素（弹注或超链接）的点击命中结果。 */
sealed interface PageAnnotationHit {
    /** 点击命中了文本弹注或图标弹注，附带注标在页面坐标系中的锚定矩形（供弹注卡定位）。 */
    data class Footnote(val ref: FootnoteRef, val anchorRect: Rect, val elementIndex: Int) : PageAnnotationHit
    /** 点击命中了书内目录/正文超链接或外部链接。 */
    data class Link(val link: TextLink, val anchorRect: Rect) : PageAnnotationHit
}

/** 单个段落切片在绘制层复用的路径缓存（主题无关，切换纸色或日夜不重算）。 */
internal class SliceAnnotationPaths(
    val colorGroups: List<Pair<Int, Path>>,
    val linkInk: Path?,
    val linkUnderline: Path?,
    val footnoteInk: Path?,
    val footnotePills: List<Rect>,
    val iconFootnoteMarkers: List<Rect>,
) {
    val hasAnyColorOverride: Boolean
        get() = colorGroups.isNotEmpty() || linkInk != null || footnoteInk != null
}

internal fun TextLayoutResult.annotationPaths(
    paragraph: MeasuredParagraph,
    slice: PageItem.TextSlice,
    fontSizePx: Float,
): SliceAnnotationPaths? {
    if (paragraph.colorSpans.isEmpty() && paragraph.links.isEmpty() && paragraph.footnotes.isEmpty()) return null
    val visibleStart = getLineStart(slice.startLine)
    val visibleEnd = getLineEnd(slice.endLine)
    if (visibleEnd <= visibleStart) return null

    fun pathForRange(start: Int, end: Int): Path? {
        val lo = maxOf(paragraph.layoutOffset(start, afterImages = true), visibleStart)
        val hi = minOf(paragraph.layoutOffset(end, afterImages = false), visibleEnd)
        if (hi <= lo) return null
        val path = Path()
        forEachGlyphBox(lo, hi) { _, box -> path.addRect(box) }
        return if (path.isEmpty) null else path
    }

    val colorMap = linkedMapOf<Int, Path>()
    for (span in paragraph.colorSpans) {
        val lo = maxOf(paragraph.layoutOffset(span.start, afterImages = true), visibleStart)
        val hi = minOf(paragraph.layoutOffset(span.endExclusive, afterImages = false), visibleEnd)
        if (hi <= lo) continue
        val path = colorMap.getOrPut(span.argb) { Path() }
        forEachGlyphBox(lo, hi) { _, box -> path.addRect(box) }
    }
    val colorGroups = colorMap.entries.mapNotNull { (argb, p) -> if (p.isEmpty) null else argb to p }

    val linkInk = Path()
    val linkUnderline = Path()
    val underlineOffset = (fontSizePx * 0.08f).coerceAtLeast(1.5f)
    for (link in paragraph.links) {
        val lo = maxOf(paragraph.layoutOffset(link.start, afterImages = true), visibleStart)
        val hi = minOf(paragraph.layoutOffset(link.endExclusive, afterImages = false), visibleEnd)
        if (hi <= lo) continue
        forEachGlyphBox(lo, hi) { _, box ->
            linkInk.addRect(box)
            val y = box.bottom + underlineOffset
            linkUnderline.moveTo(box.left, y)
            linkUnderline.lineTo(box.right, y)
        }
    }

    val footnoteInk = Path()
    val footnotePills = mutableListOf<Rect>()
    val iconFootnoteMarkers = mutableListOf<Rect>()
    val padX = (fontSizePx * 0.14f).coerceAtLeast(2f)
    val padY = (fontSizePx * 0.06f).coerceAtLeast(1f)
    for (note in paragraph.footnotes) {
        val imgIdx = note.inlineImageIndex
        if (imgIdx != null && note.start == note.endExclusive) {
            val placement = paragraph.inlineImages.getOrNull(imgIdx)
            if (placement != null && placement.line in slice.startLine..slice.endLine) {
                iconFootnoteMarkers += Rect(
                    left = placement.left,
                    top = placement.top,
                    right = placement.left + placement.span.width,
                    bottom = placement.top + placement.span.height,
                )
            } else {
                // 关闭正文插图时，为多看无字图标弹注在偏移处画一个紧凑圆角注标，确保仍可见可点。
                val anchorOffset = paragraph.layoutOffset(note.start, afterImages = false).coerceIn(visibleStart, (visibleEnd - 1).coerceAtLeast(visibleStart))
                val line = getLineForOffset(anchorOffset)
                if (line in slice.startLine..slice.endLine) {
                    val x = getHorizontalPosition(anchorOffset, usePrimaryDirection = true)
                    val top = getLineTop(line) + fontSizePx * 0.12f
                    val sz = (fontSizePx * 0.72f).coerceAtLeast(14f)
                    iconFootnoteMarkers += Rect(x, top, x + sz, top + sz)
                }
            }
            continue
        }
        val lo = maxOf(paragraph.layoutOffset(note.start, afterImages = true), visibleStart)
        val hi = minOf(paragraph.layoutOffset(note.endExclusive, afterImages = false), visibleEnd)
        if (hi <= lo) continue
        var union: Rect? = null
        forEachGlyphBox(lo, hi) { _, box ->
            footnoteInk.addRect(box)
            union = union?.union(box) ?: box
        }
        union?.let {
            footnotePills += Rect(it.left - padX, it.top - padY, it.right + padX, it.bottom + padY)
        }
    }

    if (colorGroups.isEmpty() && linkInk.isEmpty && footnoteInk.isEmpty && iconFootnoteMarkers.isEmpty()) return null
    return SliceAnnotationPaths(
        colorGroups = colorGroups,
        linkInk = linkInk.takeUnless { it.isEmpty },
        linkUnderline = linkUnderline.takeUnless { it.isEmpty },
        footnoteInk = footnoteInk.takeUnless { it.isEmpty },
        footnotePills = footnotePills,
        iconFootnoteMarkers = iconFootnoteMarkers,
    )
}

/**
 * 命中测试当前页内的弹注与超链接：
 * - 弹注（体积极小，常为 `[1]` / `①` / 图标）向四周扩展 ±12dp 容错热区，多个命中取中心最近者；
 * - 超链接严格按文字字形包围盒命中（仅扩 2dp 防边缘漏点），把行尾空白与页边距留给九宫格菜单/翻页。
 */
fun RenderablePage.annotationAt(
    x: Float,
    y: Float,
    layout: LayoutSpec,
    originY: Float = layout.marginTopPx + layout.headerHeightPx + loneImageShift(layout),
): PageAnnotationHit? {
    val contentLeft = layout.marginLeftPx
    val footnoteSlop = 12f * layout.density
    val linkSlop = 2f * layout.density

    var bestFootnote: PageAnnotationHit.Footnote? = null
    var bestFootnoteDist = Float.MAX_VALUE
    var hitLink: PageAnnotationHit.Link? = null

    for (item in spec.items) {
        val slice = item as? PageItem.TextSlice ?: continue
        val measured = measured[slice.elementIndex] ?: continue
        if (measured.footnotes.isEmpty() && measured.links.isEmpty()) continue
        val handle = measured.renderHandle as? TextLayoutResult ?: continue

        val sliceLeft = contentLeft + slice.textLeft
        val sliceTopInParagraph = handle.getLineTop(slice.startLine)
        val sliceOriginY = originY + slice.yTopInPage - sliceTopInParagraph
        val slicePageTop = originY + slice.yTopInPage
        val slicePageBottom = slicePageTop + slice.height
        if (y < slicePageTop - footnoteSlop || y > slicePageBottom + footnoteSlop) continue

        val localX = x - sliceLeft
        val localY = y - sliceOriginY
        val visibleStart = handle.getLineStart(slice.startLine)
        val visibleEnd = handle.getLineEnd(slice.endLine)

        for (note in measured.footnotes) {
            val localRect = footnoteLocalRect(handle, measured, slice, note, visibleStart, visibleEnd, layout.fontSizePx)
                ?: continue
            if (localX in (localRect.left - footnoteSlop)..(localRect.right + footnoteSlop) &&
                localY in (localRect.top - footnoteSlop)..(localRect.bottom + footnoteSlop)
            ) {
                val cx = (localRect.left + localRect.right) / 2f
                val cy = (localRect.top + localRect.bottom) / 2f
                val dist = hypot(localX - cx, localY - cy)
                if (dist < bestFootnoteDist) {
                    bestFootnoteDist = dist
                    val pageRect = localRect.translate(Offset(sliceLeft, sliceOriginY))
                    bestFootnote = PageAnnotationHit.Footnote(note, pageRect, slice.elementIndex)
                }
            }
        }
        if (bestFootnote != null) continue

        for (link in measured.links) {
            val lo = maxOf(measured.layoutOffset(link.start, afterImages = true), visibleStart)
            val hi = minOf(measured.layoutOffset(link.endExclusive, afterImages = false), visibleEnd)
            if (hi <= lo) continue
            var matched = false
            var union: Rect? = null
            handle.forEachGlyphBox(lo, hi) { _, box ->
                union = union?.union(box) ?: box
                if (localX in (box.left - linkSlop)..(box.right + linkSlop) &&
                    localY in (box.top - linkSlop)..(box.bottom + linkSlop)
                ) {
                    matched = true
                }
            }
            val resolvedUnion = union
            if (matched && resolvedUnion != null) {
                hitLink = PageAnnotationHit.Link(link, resolvedUnion.translate(Offset(sliceLeft, sliceOriginY)))
                break
            }
        }
    }
    return bestFootnote ?: hitLink
}

private fun footnoteLocalRect(
    handle: TextLayoutResult,
    measured: MeasuredParagraph,
    slice: PageItem.TextSlice,
    note: FootnoteRef,
    visibleStart: Int,
    visibleEnd: Int,
    fontSizePx: Float,
): Rect? {
    val imgIdx = note.inlineImageIndex
    if (imgIdx != null && note.start == note.endExclusive) {
        val placement = measured.inlineImages.getOrNull(imgIdx)
        if (placement != null && placement.line in slice.startLine..slice.endLine) {
            return Rect(placement.left, placement.top, placement.left + placement.span.width, placement.top + placement.span.height)
        }
        val anchorOffset = measured.layoutOffset(note.start, afterImages = false)
            .coerceIn(visibleStart, (visibleEnd - 1).coerceAtLeast(visibleStart))
        val line = handle.getLineForOffset(anchorOffset)
        if (line !in slice.startLine..slice.endLine) return null
        val x = handle.getHorizontalPosition(anchorOffset, usePrimaryDirection = true)
        val top = handle.getLineTop(line) + fontSizePx * 0.12f
        val sz = (fontSizePx * 0.72f).coerceAtLeast(14f)
        return Rect(x, top, x + sz, top + sz)
    }
    val lo = maxOf(measured.layoutOffset(note.start, afterImages = true), visibleStart)
    val hi = minOf(measured.layoutOffset(note.endExclusive, afterImages = false), visibleEnd)
    if (hi <= lo) return null
    var union: Rect? = null
    handle.forEachGlyphBox(lo, hi) { _, box ->
        union = union?.union(box) ?: box
    }
    return union
}

private fun Rect.union(other: Rect): Rect = Rect(
    left = minOf(left, other.left),
    top = minOf(top, other.top),
    right = maxOf(right, other.right),
    bottom = maxOf(bottom, other.bottom),
)
