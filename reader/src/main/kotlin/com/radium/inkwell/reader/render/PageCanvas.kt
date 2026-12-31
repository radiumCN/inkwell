package com.radium.inkwell.reader.render

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.radium.inkwell.reader.api.DialogueHighlightStyle
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.measure.RubyLayout
import com.radium.inkwell.reader.measure.RubyParagraph
import com.radium.inkwell.reader.paginate.IMAGE_FAILED_LABEL
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.paginate.SpreadSide

/**
 * 水合后的可渲染页：PageSpec + 各元素的测量句柄/图片。
 * [images] 和 [failedImages] 都用 [PageItem.ImageBox.bitmapKey]。分页先保留尺寸，解码后文字位置不变。
 */
class RenderablePage(
    val spec: PageSpec,
    val measured: Map<Int, MeasuredParagraph>,
    val images: Map<Int, ImageBitmap> = emptyMap(),
    val header: String = "",
    val footer: String = "",
    val failedImages: Set<Int> = emptySet(),
) {
    // 几何只随本页的测量结果变化。拖选、朗读和切换样式时复用，离开这页就可释放。
    private var dialogueCache: MutableMap<Int, DialoguePaths?>? = null
    private var annotationCache: MutableMap<Int, SliceAnnotationPaths?>? = null

    internal fun dialoguePaths(
        slice: PageItem.TextSlice,
        paragraph: MeasuredParagraph,
        result: TextLayoutResult,
        fontSizePx: Float,
    ): DialoguePaths? {
        if (paragraph.dialogueRanges.isEmpty()) return null
        val cache = dialogueCache ?: mutableMapOf<Int, DialoguePaths?>().also { dialogueCache = it }
        val index = slice.elementIndex
        if (index !in cache) cache[index] = result.dialoguePaths(paragraph, slice, fontSizePx)
        return cache[index]
    }

    internal fun annotationPaths(
        slice: PageItem.TextSlice,
        paragraph: MeasuredParagraph,
        result: TextLayoutResult,
        fontSizePx: Float,
    ): SliceAnnotationPaths? {
        if (paragraph.colorSpans.isEmpty() && paragraph.links.isEmpty() && paragraph.footnotes.isEmpty()) return null
        val cache = annotationCache ?: mutableMapOf<Int, SliceAnnotationPaths?>().also { annotationCache = it }
        val index = slice.elementIndex
        if (index !in cache) cache[index] = result.annotationPaths(paragraph, slice, fontSizePx)
        return cache[index]
    }
}

/** 双栏对开的一幅页面对：单栏模式下仅 [left] 有效，双栏下 [right] 为空表示章末留白。 */
data class SpreadPages(
    val left: RenderablePage?,
    val right: RenderablePage? = null,
)

/**
 * 自绘一页的内容。跨页段落的行子集用 translate + clipRect 露出属于本页的行，
 * 画的是分页时测量的同一个 TextLayoutResult，像素级一致。
 *
 * 翻页模式下，一页上只有一张图（整页插画、被挪到下一页的大图）时图在这一页上下居中（[loneImageShift]）；
 * 滚动模式没有「一页」，图直接接在字后面，不走这里。
 */
fun DrawScope.drawPage(
    page: RenderablePage?,
    layout: LayoutSpec,
    theme: ReaderTheme,
    selection: TextSelection? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    val bg = Color(theme.background)
    drawRect(bg)
    if (page == null) return
    drawPageContent(page, layout, theme, selection, dialogue, showBookTextColor)
}

/**
 * 绘制双栏对开整幅画面（单栏时自动退化为 [drawPage]）。
 * 选区只在 [selectionSide] 对应的一栏生效，朗读高亮按页内元素区间自动落到所属栏。
 */
fun DrawScope.drawSpread(
    spread: SpreadPages,
    layout: LayoutSpec,
    theme: ReaderTheme,
    selection: TextSelection? = null,
    selectionSide: SpreadSide? = null,
    highlight: TextSelection? = null,
    highlightSide: SpreadSide? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    val bg = Color(theme.background)
    drawRect(bg)
    drawSpreadContent(
        spread = spread,
        layout = layout,
        theme = theme,
        selection = selection,
        selectionSide = selectionSide,
        highlight = highlight,
        highlightSide = highlightSide,
        dialogue = dialogue,
        showBookTextColor = showBookTextColor,
    )
}

internal fun DrawScope.drawSpreadContent(
    spread: SpreadPages,
    layout: LayoutSpec,
    theme: ReaderTheme,
    selection: TextSelection? = null,
    selectionSide: SpreadSide? = null,
    highlight: TextSelection? = null,
    highlightSide: SpreadSide? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    val dual = layout.spread
    if (dual == null) {
        val page = spread.left ?: return
        drawPageContent(page, layout, theme, selection ?: highlight, dialogue, showBookTextColor)
        return
    }
    spread.left?.let { left ->
        val painted = when {
            selection != null && selectionSide == SpreadSide.LEFT -> selection
            highlight != null && (highlightSide == null || highlightSide == SpreadSide.LEFT) -> highlight
            else -> null
        }
        drawPageContent(left, layout.columnLayout(SpreadSide.LEFT), theme, painted, dialogue, showBookTextColor)
    }
    spread.right?.let { right ->
        val painted = when {
            selection != null && selectionSide == SpreadSide.RIGHT -> selection
            highlight != null && (highlightSide == null || highlightSide == SpreadSide.RIGHT) -> highlight
            else -> null
        }
        drawPageContent(right, layout.columnLayout(SpreadSide.RIGHT), theme, painted, dialogue, showBookTextColor)
    }
    drawSpreadSpineHairline(dual.spineX, layout, theme)
}

/** 双栏中缝极细书脊参考线，仅占正文区高度，不喧宾夺主。 */
internal fun DrawScope.drawSpreadSpineHairline(spineX: Float, layout: LayoutSpec, theme: ReaderTheme) {
    val top = layout.marginTopPx + layout.headerHeightPx
    val bottom = (layout.viewportHeightPx - layout.marginBottomPx - layout.footerHeightPx).coerceAtLeast(top)
    if (bottom <= top) return
    drawLine(
        color = Color(theme.textColor).copy(alpha = 0.08f),
        start = Offset(spineX, top),
        end = Offset(spineX, bottom),
        strokeWidth = 1.dp.toPx(),
    )
}

internal fun DrawScope.drawPageContent(
    page: RenderablePage,
    layout: LayoutSpec,
    theme: ReaderTheme,
    selection: TextSelection? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    val contentTop = layout.marginTopPx + layout.headerHeightPx
    drawPageItems(
        page, layout, theme,
        originY = contentTop + page.loneImageShift(layout),
        selection = selection,
        dialogue = dialogue,
        showBookTextColor = showBookTextColor,
    )
}

/**
 * 只画正文项。[originY] 是本页内容区顶边，滚动模式用它把下一页接在当前页正文底下，
 * 而不是再叠一整屏（页底空白会裂开）。
 */
fun DrawScope.drawPageItems(
    page: RenderablePage,
    layout: LayoutSpec,
    theme: ReaderTheme,
    originY: Float,
    selection: TextSelection? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    val text = Color(theme.textColor)
    val title = Color(theme.titleColor)
    val linkAccent = Color(BookColorAdapter.linkAccentColor(theme))
    val contentLeft = layout.marginLeftPx
    page.spec.items.forEach { item ->
        when (item) {
            is PageItem.TextSlice -> {
                val cell = item.tableCell
                if (cell != null) {
                    val topLeft = Offset(contentLeft + cell.left, originY + item.yTopInPage - cell.padding)
                    val size = Size(cell.width, cell.height)
                    if (cell.isHeader) drawRect(text.copy(alpha = 0.08f), topLeft, size)
                    drawRect(text.copy(alpha = 0.24f), topLeft, size, style = Stroke())
                }
                val measured = page.measured[item.elementIndex] ?: return@forEach
                val handle = measured.renderHandle as? TextLayoutResult
                    ?: return@forEach
                val selected = if (selection != null && selection.covers(item.elementIndex)) {
                    selectionPath(handle, measured, item, selection)
                } else null
                val paths = if (dialogue != null) {
                    page.dialoguePaths(item, measured, handle, layout.fontSizePx)
                } else null
                val annotations = page.annotationPaths(item, measured, handle, layout.fontSizePx)
                drawTextSlice(
                    handle, item,
                    left = contentLeft + item.textLeft, top = originY,
                    color = if (item.isTitle) title else text,
                    theme = theme,
                    linkAccent = linkAccent,
                    showBookTextColor = showBookTextColor,
                    annotations = annotations,
                    selection = selected,
                    selectionColor = selection?.highlightTint?.invoke() ?: text.copy(alpha = .25f),
                    keepDialogueInk = selection?.highlightTint != null,
                    dialogue = dialogue, paths = paths,
                    ruby = (measured as? RubyParagraph)?.rubyLayout,
                )
            }
            is PageItem.ImageBox -> {
                val dst = Rect(Offset(contentLeft + item.left, originY + item.top), Size(item.width, item.height))
                val radius = if (item.bitmapKey == item.elementIndex) IMAGE_CORNER_DP.dp.toPx() else 0f
                when {
                    item.failed || item.bitmapKey in page.failedImages -> drawFailedImageRow(
                        dst, radius, theme,
                        if (item.bitmapKey >= 0) page.measured[item.elementIndex]?.renderHandle as? TextLayoutResult else null,
                    )
                    else -> {
                        val bmp = page.images[item.bitmapKey]
                        val clip = Path().apply { addRoundRect(RoundRect(dst, CornerRadius(radius))) }
                        clipPath(clip) {
                            if (bmp != null) {
                                drawFittedImage(bmp, dst)
                                // 深色纸上压暗一档：夜里一张白底插图比整屏字亮好几倍，晃眼
                                if (theme.isDark) drawRect(Color.Black.copy(alpha = DARK_PAPER_IMAGE_DIM), dst.topLeft, dst.size)
                            } else {
                                // 图还在解：先占一块淡底，框的大小分页时已经定好，图来了字不挪
                                drawRect(text.copy(alpha = PLACEHOLDER_ALPHA), dst.topLeft, dst.size)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 「图片没加载出来 · 点按重试」那一条：淡底圆角条，居中一枚图片小图标 + 一行说明色的字。
 * 字是分页时量好的（measured[elementIndex]），这里只管摆到中间。
 */
private fun DrawScope.drawFailedImageRow(dst: Rect, radius: Float, theme: ReaderTheme, label: TextLayoutResult?) {
    val ink = Color(theme.footerColor)
    drawRoundRect(
        Color(theme.textColor).copy(alpha = PLACEHOLDER_ALPHA),
        topLeft = dst.topLeft, size = dst.size, cornerRadius = CornerRadius(radius),
    )
    val icon = minOf(FAILED_ICON_DP.dp.toPx(), dst.width, dst.height)
    val gap = FAILED_ICON_GAP_DP.dp.toPx()
    val textW = label?.let { l -> (0 until l.lineCount).maxOf { l.getLineRight(it) - l.getLineLeft(it) } } ?: 0f
    val textH = label?.size?.height?.toFloat() ?: 0f
    val total = icon + (if (label != null) gap + textW else 0f)
    val startX = dst.left + (dst.width - total).coerceAtLeast(0f) / 2f
    val centerY = dst.top + dst.height / 2f
    drawPictureIcon(Rect(Offset(startX, centerY - icon / 2f), Size(icon, icon)), ink)
    if (label != null) {
        val left = startX + icon + gap - label.getLineLeft(0)
        translate(left = left, top = centerY - textH / 2f) {
            drawIntoCanvas { canvas -> label.multiParagraph.paint(canvas, color = ink) }
        }
    }
}

/** 线条小图标：一张相框里一道山、一轮太阳（同 HyperOS 的线条图标画风） */
private fun DrawScope.drawPictureIcon(box: Rect, color: Color) {
    val stroke = Stroke(width = box.width / 13f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    val inset = box.width * 0.12f
    val frame = Rect(box.left + inset, box.top + inset * 1.4f, box.right - inset, box.bottom - inset * 1.4f)
    drawRoundRect(color, frame.topLeft, frame.size, CornerRadius(box.width * 0.1f), style = stroke)
    val hills = Path().apply {
        moveTo(frame.left, frame.bottom - frame.height * 0.22f)
        lineTo(frame.left + frame.width * 0.3f, frame.top + frame.height * 0.5f)
        lineTo(frame.left + frame.width * 0.55f, frame.bottom - frame.height * 0.3f)
        lineTo(frame.left + frame.width * 0.72f, frame.top + frame.height * 0.62f)
        lineTo(frame.right, frame.bottom - frame.height * 0.18f)
    }
    drawPath(hills, color, style = stroke)
    drawCircle(
        color,
        radius = frame.width * 0.09f,
        center = Offset(frame.left + frame.width * 0.7f, frame.top + frame.height * 0.3f),
        style = stroke,
    )
}

/**
 * 翻页模式下这一页的正文要往下挪多少：页上只有一张图（整页插画，或上一页放不下挪过来的大图）时，
 * 让它在这一页上下居中，而不是顶在页头、底下空一大截。提示条（没取到的图）不算。
 * 长按看大图的命中测试（[imageAt]）用的是同一个值，画在哪就点在哪。
 */
fun RenderablePage.loneImageShift(layout: LayoutSpec): Float {
    val only = spec.items.singleOrNull() as? PageItem.ImageBox ?: return 0f
    if (only.failed) return 0f
    return ((layout.contentHeightPx - only.height) / 2f - only.top).coerceAtLeast(0f)
}

@Composable
fun PageCanvas(
    page: RenderablePage?,
    layout: LayoutSpec,
    theme: ReaderTheme,
    modifier: Modifier = Modifier,
    selection: TextSelection? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    Spacer(modifier.fillMaxSize().drawBehind { drawPage(page, layout, theme, selection, dialogue, showBookTextColor) })
}

@Composable
fun SpreadCanvas(
    spread: SpreadPages,
    layout: LayoutSpec,
    theme: ReaderTheme,
    modifier: Modifier = Modifier,
    selection: TextSelection? = null,
    selectionSide: SpreadSide? = null,
    highlight: TextSelection? = null,
    highlightSide: SpreadSide? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    Spacer(
        modifier.fillMaxSize().drawBehind {
            drawSpread(
                spread = spread,
                layout = layout,
                theme = theme,
                selection = selection,
                selectionSide = selectionSide,
                highlight = highlight,
                highlightSide = highlightSide,
                dialogue = dialogue,
                showBookTextColor = showBookTextColor,
            )
        },
    )
}

/**
 * 按段落坐标生成选区。与文字和对白共用切片的平移与裁切。
 * 跨段选区：起点那段从起点亮到段尾、终点那段从段首亮到终点，中间的段整段亮（clip 只留本页的行）。
 */
private fun selectionPath(
    layoutResult: TextLayoutResult,
    measured: MeasuredParagraph,
    slice: PageItem.TextSlice,
    selection: TextSelection,
): Path? {
    val visibleStart = layoutResult.getLineStart(slice.startLine)
    val visibleEnd = layoutResult.getLineEnd(slice.endLine)
    val start = if (slice.elementIndex == selection.elementIndex) {
        maxOf(measured.layoutOffset(selection.start, afterImages = true), visibleStart)
    } else visibleStart
    val end = if (slice.elementIndex == selection.endElementIndex) {
        minOf(measured.layoutOffset(selection.end, afterImages = false), visibleEnd)
    } else visibleEnd
    if (end <= start) return null
    val highlight = Path()
    layoutResult.forEachSelectionBox(start, end) { highlight.addRect(it) }
    return highlight
}

private fun DrawScope.drawTextSlice(
    layoutResult: TextLayoutResult,
    slice: PageItem.TextSlice,
    left: Float,
    top: Float,
    color: Color,
    theme: ReaderTheme,
    linkAccent: Color,
    showBookTextColor: Boolean,
    annotations: SliceAnnotationPaths?,
    selection: Path?,
    selectionColor: Color,
    keepDialogueInk: Boolean,
    dialogue: DialogueHighlight?,
    paths: DialoguePaths?,
    ruby: RubyLayout?,
) {
    val sliceTopInParagraph = layoutResult.getLineTop(slice.startLine)
    val lastLine = layoutResult.lineCount - 1
    val fullParagraph = slice.startLine == 0 && slice.endLine >= lastLine
    translate(left = left, top = top + slice.yTopInPage - sliceTopInParagraph) {
        // 整段落都在本页：clip 是空操作，paint 也不必被裁掉几百行
        if (fullParagraph && slice.tableCell == null) {
            paintParagraph(
                layoutResult, color, theme, linkAccent, showBookTextColor, annotations,
                selection, selectionColor, keepDialogueInk, dialogue, paths,
            )
        } else {
            clipRect(
                top = sliceTopInParagraph,
                right = if (slice.tableCell != null) layoutResult.size.width.toFloat() else size.width,
                bottom = layoutResult.getLineBottom(slice.endLine),
            ) {
                paintParagraph(
                    layoutResult, color, theme, linkAccent, showBookTextColor, annotations,
                    selection, selectionColor, keepDialogueInk, dialogue, paths,
                )
            }
        }
        if (ruby != null) drawIntoCanvas {
            ruby.draw(it.nativeCanvas, slice.startLine, slice.endLine, color.toArgb())
        }
    }
}

private fun DrawScope.paintParagraph(
    layout: TextLayoutResult,
    color: Color,
    theme: ReaderTheme,
    linkAccent: Color,
    showBookTextColor: Boolean,
    annotations: SliceAnnotationPaths?,
    selection: Path?,
    selectionColor: Color,
    keepDialogueInk: Boolean,
    dialogue: DialogueHighlight?,
    paths: DialoguePaths?,
) {
    if (selection != null) drawPath(selection, selectionColor)
    val noteInk = if (annotations != null && annotations.footnotes.isNotEmpty()) {
        val noteColors = annotations.footnoteColors(Color(theme.background), linkAccent)
        for (marker in annotations.footnotes) {
            val pill = marker.pill
            val icon = marker.ref.inlineImageIndex != null && marker.ref.start == marker.ref.endExclusive
            drawRoundRect(
                color = noteColors.veil,
                topLeft = pill.topLeft,
                size = pill.size,
                cornerRadius = CornerRadius(if (icon) pill.height * 0.35f else pill.height / 2f),
            )
            if (icon) drawCircle(
                color = noteColors.ink,
                radius = (pill.minDimension * 0.22f).coerceAtLeast(2f),
                center = pill.center,
            )
        }
        noteColors.ink
    } else linkAccent

    val colorGroups = if (showBookTextColor) annotations?.colorGroups.orEmpty() else emptyList()
    val linkInk = annotations?.linkInk
    val footnoteInk = annotations?.footnoteInk
    val dialogueInk = if (paths != null && dialogue != null && dialogue.style != DialogueHighlightStyle.WAVE) {
        if (selection == null || keepDialogueInk) paths.ink else Path.combine(PathOperation.Difference, paths.ink, selection)
    } else null

    val hasAnyOverride = colorGroups.isNotEmpty() || linkInk != null || footnoteInk != null || dialogueInk != null
    if (!hasAnyOverride) {
        drawIntoCanvas { layout.multiParagraph.paint(it, color = color) }
    } else {
        // 先汇总所有覆写着墨区域，基础字色只画差集，避免字形边缘重复着墨发粗。
        var exclude = Path()
        for ((_, p) in colorGroups) exclude = Path.combine(PathOperation.Union, exclude, p)
        if (linkInk != null) exclude = Path.combine(PathOperation.Union, exclude, linkInk)
        if (footnoteInk != null) exclude = Path.combine(PathOperation.Union, exclude, footnoteInk)
        if (dialogueInk != null) exclude = Path.combine(PathOperation.Union, exclude, dialogueInk)

        clipPath(exclude, ClipOp.Difference) { drawIntoCanvas { layout.multiParagraph.paint(it, color = color) } }

        // 按优先级由低到高绘出各局部色，高优先级区从低优先级裁剪掉，确保每像素仅着墨一次。
        var higher = Path()
        if (dialogueInk != null) {
            clipPath(dialogueInk) { drawIntoCanvas { layout.multiParagraph.paint(it, color = dialogue!!.color) } }
            higher = Path.combine(PathOperation.Union, higher, dialogueInk)
        }
        if (footnoteInk != null) {
            val clipped = if (higher.isEmpty) footnoteInk else Path.combine(PathOperation.Difference, footnoteInk, higher)
            if (!clipped.isEmpty) {
                clipPath(clipped) { drawIntoCanvas { layout.multiParagraph.paint(it, color = noteInk) } }
            }
            higher = Path.combine(PathOperation.Union, higher, footnoteInk)
        }
        if (linkInk != null) {
            val clipped = if (higher.isEmpty) linkInk else Path.combine(PathOperation.Difference, linkInk, higher)
            if (!clipped.isEmpty) {
                clipPath(clipped) { drawIntoCanvas { layout.multiParagraph.paint(it, color = linkAccent) } }
            }
            higher = Path.combine(PathOperation.Union, higher, linkInk)
        }
        for ((argb, p) in colorGroups) {
            val clipped = if (higher.isEmpty) p else Path.combine(PathOperation.Difference, p, higher)
            if (!clipped.isEmpty) {
                val adapted = Color(BookColorAdapter.adaptTextColor(argb, theme))
                clipPath(clipped) { drawIntoCanvas { layout.multiParagraph.paint(it, color = adapted) } }
            }
        }
    }

    annotations?.linkUnderline?.let { underline ->
        drawPath(
            path = underline,
            color = linkAccent.copy(alpha = 0.55f),
            style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round),
        )
    }
    if (paths != null && dialogue != null && dialogue.style != DialogueHighlightStyle.COLOR) {
        drawPath(paths.wave(), dialogue.color, style = paths.stroke)
    }
}

internal fun DrawScope.drawFittedImage(bitmap: ImageBitmap, dst: Rect) {
    val scale = minOf(dst.width / bitmap.width, dst.height / bitmap.height)
    val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
    val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
    val left = (dst.left + (dst.width - w) / 2f).toInt()
    val top = (dst.top + (dst.height - h) / 2f).toInt()
    drawImage(
        image = bitmap,
        srcOffset = IntOffset.Zero,
        srcSize = IntSize(bitmap.width, bitmap.height),
        dstOffset = IntOffset(left, top),
        dstSize = IntSize(w, h),
    )
}

/**
 * 本页的文字，给读屏用。按切片的行范围从**同一个**测量结果里截：跨页的段落只念属于本页的那几行，
 * 不会把上一页已经念过的半段再念一遍。分隔符不出字；图念「插图」（有 alt 也不念：书里的 alt 多是文件名），
 * 没取到的图念那一行提示。
 */
fun RenderablePage.accessibleText(): String = buildString {
    for (item in spec.items) {
        val piece = when (item) {
            is PageItem.ImageBox -> if (item.failed || item.bitmapKey in failedImages) IMAGE_FAILED_LABEL else "插图"
            is PageItem.TextSlice -> {
                val layout = measured[item.elementIndex]?.renderHandle as? TextLayoutResult ?: continue
                val text = layout.layoutInput.text.text
                val start = layout.getLineStart(item.startLine).coerceIn(0, text.length)
                val end = layout.getLineEnd(item.endLine).coerceIn(start, text.length)
                if (start == end) continue
                text.substring(start, end)
            }
        }
        if (isNotEmpty()) append('\n')
        append(piece)
    }
}

/** 正文图的圆角（dp），和订阅文章里的图（App 的 AppShapes.small）一致 */
private const val IMAGE_CORNER_DP = 8

/** 深色纸上给图压的那层黑：亮度约剩八成 */
private const val DARK_PAPER_IMAGE_DIM = 0.2f

/** 图还没解出来时的淡底、提示条的底：正文色叠这么一层，跟着纸走，浅纸深纸都看得出是一块 */
private const val PLACEHOLDER_ALPHA = 0.07f

private const val FAILED_ICON_DP = 18
private const val FAILED_ICON_GAP_DP = 8

