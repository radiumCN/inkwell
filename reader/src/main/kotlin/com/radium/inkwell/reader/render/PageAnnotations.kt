package com.radium.inkwell.reader.render

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.TextLink
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import kotlin.math.hypot

/** 页面内可交互电子书元素（弹注或超链接）的点击命中结果。 */
sealed interface PageAnnotationHit {
    /** 点击命中了文本弹注或图标弹注，附带注标在页面坐标系中的锚定矩形（供弹注卡定位）。 */
    data class Footnote(
        val ref: FootnoteRef,
        val anchorRect: Rect,
        val elementIndex: Int,
        val chapterIndex: Int,
    ) : PageAnnotationHit
    /** 点击命中了书内目录/正文超链接或外部链接。 */
    data class Link(val link: TextLink, val anchorRect: Rect) : PageAnnotationHit
}

/** 文字注标换行时每行一个锚点，点击和绘制共用同一份字形范围。 */
internal class FootnoteMarker(val ref: FootnoteRef, val bounds: Rect, val pill: Rect = bounds)

/** 只加深或提亮注标，保留普通链接的颜色。中灰纸上连纯黑/白都不够时撤掉薄底。 */
internal class FootnoteColors(val paper: Color, val accent: Color) {
    val ink: Color
    val veil: Color

    init {
        val tint = accent.copy(alpha = 0.14f)
        val surface = tint.compositeOver(paper).toArgb().toLong()
        val stronger = if (accent.luminance() < paper.luminance()) Color.Black else Color.White
        val readable = (0..20).firstNotNullOfOrNull { step ->
            val candidate = stronger.copy(alpha = step / 20f).compositeOver(accent)
            candidate.takeIf {
                ReaderTheme.contrastRatio(surface, it.toArgb().toLong()) >= BookColorAdapter.MIN_CONTRAST
            }
        }
        ink = readable ?: accent
        veil = if (readable == null) Color.Transparent else tint
    }
}

/** 单个段落切片在绘制层复用的路径缓存，切换纸色或日夜只更新颜色。 */
internal class SliceAnnotationPaths(
    val colorGroups: List<Pair<Int, Path>>,
    val linkInk: Path?,
    val linkUnderline: Path?,
    val footnoteInk: Path?,
    val footnotes: List<FootnoteMarker>,
) {
    private var cachedColors: FootnoteColors? = null

    fun footnoteColors(paper: Color, accent: Color): FootnoteColors {
        val previous = cachedColors
        if (previous != null && previous.paper == paper && previous.accent == accent) return previous
        return FootnoteColors(paper, accent).also { cachedColors = it }
    }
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
    val footnotes = mutableListOf<FootnoteMarker>()
    val padX = (fontSizePx * 0.14f).coerceAtLeast(2f)
    val padY = (fontSizePx * 0.06f).coerceAtLeast(1f)
    for (note in paragraph.footnotes) {
        if (note.inlineImageIndex != null && note.start == note.endExclusive) {
            iconFootnoteRect(paragraph, slice, note, fontSizePx)?.let { footnotes += FootnoteMarker(note, it) }
            continue
        }
        val lo = maxOf(paragraph.layoutOffset(note.start, afterImages = true), visibleStart)
        val hi = minOf(paragraph.layoutOffset(note.endExclusive, afterImages = false), visibleEnd)
        if (hi <= lo) continue
        fun addMarker(bounds: Rect) {
            val pill = Rect(bounds.left - padX, bounds.top - padY, bounds.right + padX, bounds.bottom + padY)
            footnotes += FootnoteMarker(note, bounds, pill)
        }
        var run: Rect? = null
        forEachGlyphBox(lo, hi) { _, box ->
            footnoteInk.addRect(box)
            val previous = run
            run = when {
                previous == null -> box
                previous.top != box.top || previous.right + 1f < box.left || box.right + 1f < previous.left -> {
                    addMarker(previous)
                    box
                }
                else -> previous.union(box)
            }
        }
        run?.let(::addMarker)
    }

    if (colorGroups.isEmpty() && linkInk.isEmpty && footnotes.isEmpty()) return null
    return SliceAnnotationPaths(
        colorGroups = colorGroups,
        linkInk = linkInk.takeUnless { it.isEmpty },
        linkUnderline = linkUnderline.takeUnless { it.isEmpty },
        footnoteInk = footnoteInk.takeUnless { it.isEmpty },
        footnotes = footnotes,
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

        val markers = if (measured.footnotes.isEmpty()) emptyList()
            else annotationPaths(slice, measured, handle, layout.fontSizePx)?.footnotes.orEmpty()
        for (marker in markers) {
            val localRect = marker.bounds
            if (localX in (localRect.left - footnoteSlop)..(localRect.right + footnoteSlop) &&
                localY in (localRect.top - footnoteSlop)..(localRect.bottom + footnoteSlop)
            ) {
                val cx = (localRect.left + localRect.right) / 2f
                val cy = (localRect.top + localRect.bottom) / 2f
                val dist = hypot(localX - cx, localY - cy)
                if (dist < bestFootnoteDist) {
                    bestFootnoteDist = dist
                    val pageRect = localRect.translate(Offset(sliceLeft, sliceOriginY))
                    bestFootnote = PageAnnotationHit.Footnote(marker.ref, pageRect, slice.elementIndex, spec.chapterIndex)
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

/** 绘制和点击共用同一个注标位置。缺图时按原始偏移找所属行，不能把别页的注标夹进本页。 */
private fun TextLayoutResult.iconFootnoteRect(
    paragraph: MeasuredParagraph,
    slice: PageItem.TextSlice,
    note: FootnoteRef,
    fontSizePx: Float,
): Rect? {
    val sourceIndex = note.inlineImageIndex ?: return null
    val images = paragraph.inlineImages
    val placement = images.getOrNull(images.binarySearchBy(sourceIndex) { it.span.sourceIndex })
    if (placement != null) {
        if (placement.line !in slice.lineRange) return null
        return Rect(placement.left, placement.top, placement.left + placement.span.width, placement.top + placement.span.height)
    }
    val anchor = paragraph.layoutOffset(note.start, afterImages = false)
    if (anchor !in 0..layoutInput.text.length) return null
    val line = getLineForOffset(anchor)
    if (line !in slice.lineRange) return null
    val side = (fontSizePx * 0.72f).coerceAtLeast(14f)
    val x = getHorizontalPosition(anchor, usePrimaryDirection = true).coerceIn(0f, (size.width - side).coerceAtLeast(0f))
    val top = getLineTop(line) + fontSizePx * 0.12f
    return Rect(x, top, x + side, top + side)
}

private fun Rect.union(other: Rect): Rect = Rect(
    left = minOf(left, other.left),
    top = minOf(top, other.top),
    right = maxOf(right, other.right),
    bottom = maxOf(bottom, other.bottom),
)
