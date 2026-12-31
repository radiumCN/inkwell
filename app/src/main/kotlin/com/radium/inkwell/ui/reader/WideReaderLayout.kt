package com.radium.inkwell.ui.reader

import com.radium.inkwell.reader.api.FlipAnimation
import com.radium.inkwell.reader.api.WidePageMode
import com.radium.inkwell.reader.paginate.DualPageLayout
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.paginate.SpreadSide
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.ui.components.VerticalHinge
import com.radium.inkwell.ui.components.WindowTier
import kotlin.math.floor

/** 双栏下允许启用的最小视口宽度（dp），防止用户手动切双栏后窄屏每栏被压到无法阅读。 */
internal const val DUAL_PAGE_MIN_WIDTH_DP = 560f

/** 单栏最少要保留的正文宽（dp）；算不出两栏这么宽时回退单栏。 */
internal const val DUAL_PAGE_MIN_COLUMN_WIDTH_DP = 220f

/**
 * 裁决当前阅读会话是否进入双栏对开。
 *
 * - 滚动模式与双语对照强制单栏居中（双栏无法自然上下连续滚动，双语已占两层高度）；
 * - 窄于 [DUAL_PAGE_MIN_WIDTH_DP] 强制单栏；
 * - 其余按 [WidePageMode]：`AUTO` 在大折叠物理竖折痕、或横屏宽屏（≥840dp 且宽 ≥ 高）启用双栏，
 *   阔折叠竖持与平板竖屏（含 13" 大平板竖屏）保持单栏居中精排版心；手动选 `DUAL` 则只要宽度 ≥560dp 均允许双栏。
 */
internal fun resolveDualPage(
    mode: WidePageMode,
    tier: WindowTier,
    flipAnimation: FlipAnimation,
    bilingual: Boolean,
    viewportWidthDp: Float,
    autoDualEligible: Boolean = tier == WindowTier.EXPANDED,
): Boolean {
    if (flipAnimation == FlipAnimation.SCROLL || bilingual) return false
    if (viewportWidthDp < DUAL_PAGE_MIN_WIDTH_DP) return false
    return when (mode) {
        WidePageMode.AUTO -> autoDualEligible
        WidePageMode.SINGLE -> false
        WidePageMode.DUAL -> true
    }
}

/**
 * 宽屏单栏居中版心边距计算：将超过 [maxContentWidthPx] 的多余宽度均分折入左右边距，
 * 同时保留各自原有的挖孔/安全边距。
 */
internal fun computeSingleCenteredMargins(
    viewportWidthPx: Int,
    baseLeftPx: Float,
    baseRightPx: Float,
    maxContentWidthPx: Float,
): Pair<Float, Float> {
    if (viewportWidthPx <= 0 || maxContentWidthPx <= 0f) return baseLeftPx to baseRightPx
    val available = viewportWidthPx - baseLeftPx - baseRightPx
    val extra = available - maxContentWidthPx
    if (extra <= 0f) return baseLeftPx to baseRightPx
    val pad = extra / 2f
    return (baseLeftPx + pad) to (baseRightPx + pad)
}

/**
 * 计算双栏对开几何。
 *
 * - 存在竖向物理折痕 [hinge] 时，左右栏分别落在折痕两侧安全区内，两栏取较小宽保证严格等宽，
 *   折痕区绝不落字落图；
 * - 无折痕平板按中心对称排布，中缝至少为 [minGutterPx]。
 * - 若每栏不足 [minColumnWidthPx]，返回 null 优雅回退单栏居中。
 */
internal fun computeDualPageLayout(
    viewportWidthPx: Int,
    outerLeftPx: Float,
    outerRightPx: Float,
    minGutterPx: Float,
    minColumnWidthPx: Float,
    hinge: VerticalHinge? = null,
    hingeClearancePx: Float = 0f,
    maxColumnWidthPx: Float = Float.POSITIVE_INFINITY,
): DualPageLayout? {
    if (viewportWidthPx <= 0) return null
    return if (hinge != null) {
        val leftSafeEnd = hinge.leftPx - hingeClearancePx
        val rightSafeStart = hinge.rightPx + hingeClearancePx
        val leftAvail = leftSafeEnd - outerLeftPx
        val rightAvail = (viewportWidthPx - outerRightPx) - rightSafeStart
        val colWidth = floor(minOf(leftAvail, rightAvail, maxColumnWidthPx)).toInt()
        if (colWidth < minColumnWidthPx) return null
        // 两栏各在自己半屏安全区内居中，确保外侧与中缝的视觉呼吸感均衡。
        val leftX = outerLeftPx + (leftAvail - colWidth) / 2f
        val rightX = rightSafeStart + (rightAvail - colWidth) / 2f
        DualPageLayout(
            spineX = hinge.centerPx,
            gutterWidthPx = (rightX - (leftX + colWidth)).coerceAtLeast(hinge.widthPx + hingeClearancePx * 2f),
            leftColumnX = leftX,
            rightColumnX = rightX,
            columnWidthPx = colWidth,
        )
    } else {
        val spineX = viewportWidthPx / 2f
        val halfGutter = minGutterPx / 2f
        val leftAvail = (spineX - halfGutter) - outerLeftPx
        val rightAvail = (viewportWidthPx - outerRightPx) - (spineX + halfGutter)
        val colWidth = floor(minOf(leftAvail, rightAvail, maxColumnWidthPx)).toInt()
        if (colWidth < minColumnWidthPx) return null
        val leftX = spineX - halfGutter - colWidth
        val rightX = spineX + halfGutter
        DualPageLayout(
            spineX = spineX,
            gutterWidthPx = minGutterPx,
            leftColumnX = leftX,
            rightColumnX = rightX,
            columnWidthPx = colWidth,
        )
    }
}

/** 跨章连续对开下的一页槽位坐标（章下标 + 章内页下标）。 */
internal data class PageSlot(
    val chapterIndex: Int,
    val pageIndex: Int,
)

/** 某一章参与连续对开计算所需的页数与分页完整状态。 */
internal data class ChapterPageMeta(
    val pageCount: Int,
    val complete: Boolean,
    val includesStart: Boolean = true,
)

/** 给定左页后解析出的当前对开、前后相邻对开与翻页可达性。 */
internal data class DualSpreadSlots(
    val left: PageSlot,
    val right: PageSlot?,
    val prevLeft: PageSlot?,
    val prevRight: PageSlot?,
    val nextLeft: PageSlot?,
    val nextRight: PageSlot?,
    val hasPrev: Boolean,
    val hasNext: Boolean,
    /** 当 nextLeft 为空但 hasNext 为真时，需要按需加载的下一目标章（null 表示仍在等待当前/右栏章节分页完成）。 */
    val nextLoadChapter: Int?,
    /** 当 prevLeft 为空但 hasPrev 为真时，需要按需加载的上一目标章。 */
    val prevLoadChapter: Int?,
)

/** 在已分页章节流中前进一步（+1 页）；章末奇数页可无缝跨到下一章第 1 页。 */
internal fun advancePageSlot(
    slot: PageSlot,
    chapterCount: Int,
    chapterMeta: (Int) -> ChapterPageMeta?,
): PageSlot? {
    val meta = chapterMeta(slot.chapterIndex) ?: return null
    if (slot.pageIndex + 1 < meta.pageCount) {
        return PageSlot(slot.chapterIndex, slot.pageIndex + 1)
    }
    if (meta.complete && slot.chapterIndex + 1 < chapterCount) {
        val nextMeta = chapterMeta(slot.chapterIndex + 1)
        // 跳回前一章时，下一份文件可能只排好了中段，窗口第 0 页不能接到本章末尾。
        if (nextMeta != null && nextMeta.includesStart && nextMeta.pageCount > 0) {
            return PageSlot(slot.chapterIndex + 1, 0)
        }
    }
    return null
}

/** 在已分页章节流中后退一步（-1 页）；章首可无缝退回上一章末页。 */
internal fun retreatPageSlot(
    slot: PageSlot,
    chapterMeta: (Int) -> ChapterPageMeta?,
): PageSlot? {
    if (slot.pageIndex > 0) {
        return PageSlot(slot.chapterIndex, slot.pageIndex - 1)
    }
    if (slot.chapterIndex > 0 && chapterMeta(slot.chapterIndex)?.includesStart != false) {
        val prevMeta = chapterMeta(slot.chapterIndex - 1)
        if (prevMeta != null && prevMeta.complete && prevMeta.pageCount > 0) {
            return PageSlot(slot.chapterIndex - 1, prevMeta.pageCount - 1)
        }
    }
    return null
}

/**
 * 双栏对开解析：
 * - [crossChapter] = true（默认）：章末奇数页右栏自动顺接下一章第 1 页（仅全书末章留白），前后翻页步进 2 页且正反严格可逆；
 * - [crossChapter] = false：每章独立从左栏偶数页起排，章末奇数页右栏留白。
 */
internal fun resolveDualSpread(
    left: PageSlot,
    chapterCount: Int,
    chapterMeta: (Int) -> ChapterPageMeta?,
    crossChapter: Boolean = true,
): DualSpreadSlots {
    if (!crossChapter) {
        val meta = chapterMeta(left.chapterIndex)
        val alignedPage = left.pageIndex.coerceAtLeast(0).let { it - (it % 2) }
        val alignedLeft = PageSlot(left.chapterIndex, alignedPage)
        val right = if (meta != null && alignedPage + 1 < meta.pageCount) {
            PageSlot(left.chapterIndex, alignedPage + 1)
        } else null

        val nextLeft: PageSlot?
        val nextRight: PageSlot?
        val hasNext: Boolean
        val nextLoadChapter: Int?
        when {
            meta != null && alignedPage + 2 < meta.pageCount -> {
                nextLeft = PageSlot(left.chapterIndex, alignedPage + 2)
                nextRight = if (alignedPage + 3 < meta.pageCount) PageSlot(left.chapterIndex, alignedPage + 3) else null
                hasNext = true
                nextLoadChapter = null
            }
            meta != null && !meta.complete -> {
                nextLeft = null
                nextRight = null
                hasNext = true
                nextLoadChapter = null
            }
            left.chapterIndex + 1 < chapterCount -> {
                val nextMeta = chapterMeta(left.chapterIndex + 1)?.takeIf { it.complete && it.pageCount > 0 }
                if (nextMeta != null) {
                    nextLeft = PageSlot(left.chapterIndex + 1, 0)
                    nextRight = if (nextMeta.pageCount > 1) PageSlot(left.chapterIndex + 1, 1) else null
                    nextLoadChapter = null
                } else {
                    nextLeft = null
                    nextRight = null
                    nextLoadChapter = left.chapterIndex + 1
                }
                hasNext = true
            }
            else -> {
                nextLeft = null
                nextRight = null
                hasNext = false
                nextLoadChapter = null
            }
        }

        val prevLeft: PageSlot?
        val prevRight: PageSlot?
        val hasPrev: Boolean
        val prevLoadChapter: Int?
        when {
            alignedPage >= 2 -> {
                prevLeft = PageSlot(left.chapterIndex, alignedPage - 2)
                prevRight = PageSlot(left.chapterIndex, alignedPage - 1)
                hasPrev = true
                prevLoadChapter = null
            }
            meta?.includesStart == false -> {
                prevLeft = null
                prevRight = null
                hasPrev = true
                prevLoadChapter = null
            }
            left.chapterIndex > 0 -> {
                val prevMeta = chapterMeta(left.chapterIndex - 1)?.takeIf { it.complete && it.pageCount > 0 }
                if (prevMeta != null) {
                    val lastStart = lastSpreadStartIndex(prevMeta.pageCount, dualPage = true, crossChapter = false)
                    prevLeft = PageSlot(left.chapterIndex - 1, lastStart)
                    prevRight = if (lastStart + 1 < prevMeta.pageCount) PageSlot(left.chapterIndex - 1, lastStart + 1) else null
                    prevLoadChapter = null
                } else {
                    prevLeft = null
                    prevRight = null
                    prevLoadChapter = left.chapterIndex - 1
                }
                hasPrev = true
            }
            else -> {
                prevLeft = null
                prevRight = null
                hasPrev = false
                prevLoadChapter = null
            }
        }

        return DualSpreadSlots(
            left = alignedLeft,
            right = right,
            prevLeft = prevLeft,
            prevRight = prevRight,
            nextLeft = nextLeft,
            nextRight = nextRight,
            hasPrev = hasPrev,
            hasNext = hasNext,
            nextLoadChapter = nextLoadChapter,
            prevLoadChapter = prevLoadChapter,
        )
    }

    val right = advancePageSlot(left, chapterCount, chapterMeta)

    val nextLeft: PageSlot?
    val nextRight: PageSlot?
    val hasNext: Boolean
    val nextLoadChapter: Int?
    if (right != null) {
        nextLeft = advancePageSlot(right, chapterCount, chapterMeta)
        nextRight = nextLeft?.let { advancePageSlot(it, chapterCount, chapterMeta) }
        val rightMeta = chapterMeta(right.chapterIndex)
        when {
            nextLeft != null -> {
                hasNext = true
                nextLoadChapter = null
            }
            rightMeta != null && !rightMeta.complete -> {
                hasNext = true
                nextLoadChapter = null
            }
            right.chapterIndex + 1 < chapterCount -> {
                hasNext = true
                nextLoadChapter = right.chapterIndex + 1
            }
            else -> {
                hasNext = false
                nextLoadChapter = null
            }
        }
    } else {
        nextLeft = null
        nextRight = null
        val leftMeta = chapterMeta(left.chapterIndex)
        when {
            leftMeta != null && !leftMeta.complete -> {
                hasNext = true
                nextLoadChapter = null
            }
            left.chapterIndex + 1 < chapterCount -> {
                hasNext = true
                nextLoadChapter = left.chapterIndex + 1
            }
            else -> {
                hasNext = false
                nextLoadChapter = null
            }
        }
    }

    val back1 = retreatPageSlot(left, chapterMeta)
    val prevLeft: PageSlot?
    val prevRight: PageSlot?
    val hasPrev: Boolean
    val prevLoadChapter: Int?
    if (back1 != null) {
        val back2 = retreatPageSlot(back1, chapterMeta)
        if (back2 != null) {
            prevLeft = back2
            prevRight = back1
        } else {
            prevLeft = back1
            prevRight = advancePageSlot(back1, chapterCount, chapterMeta)
        }
        hasPrev = true
        prevLoadChapter = null
    } else {
        prevLeft = null
        prevRight = null
        val waiting = chapterMeta(left.chapterIndex)?.includesStart == false
        hasPrev = waiting || left.chapterIndex > 0
        prevLoadChapter = if (hasPrev && !waiting) left.chapterIndex - 1 else null
    }

    return DualSpreadSlots(
        left = left,
        right = right,
        prevLeft = prevLeft,
        prevRight = prevRight,
        nextLeft = nextLeft,
        nextRight = nextRight,
        hasPrev = hasPrev,
        hasNext = hasNext,
        nextLoadChapter = nextLoadChapter,
        prevLoadChapter = prevLoadChapter,
    )
}

/**
 * 裁决双栏下的只读高亮（朗读 / 全书搜索 / 书签落点）落在哪一栏：
 * - 单栏模式直接原样返回；
 * - 仅左栏或仅右栏命中（含跨章右栏）返回对应的 [SpreadSide]，防止对侧同下标段落被错亮；
 * - 同一段跨左右两栏折行时返回 `side = null`，交由绘制层在两栏各自裁出对应行；
 * - 两栏均未命中返回 `null`。
 */
internal fun resolveSpreadHighlight(
    leftSpec: PageSpec?,
    rightSpec: PageSpec?,
    chapterIndex: Int,
    selection: TextSelection,
): Pair<TextSelection, SpreadSide?>? {
    if (rightSpec == null) {
        return if (leftSpec == null || leftSpec.chapterIndex == chapterIndex) selection to null else null
    }
    fun PageSpec.containsRange(): Boolean =
        this.chapterIndex == chapterIndex &&
            items.any { it is PageItem.TextSlice && it.elementIndex in selection.elementIndex..selection.endElementIndex }

    val inLeft = leftSpec?.containsRange() == true
    val inRight = rightSpec.containsRange()
    return when {
        inLeft && inRight -> selection to null
        inLeft -> selection to SpreadSide.LEFT
        inRight -> selection to SpreadSide.RIGHT
        else -> null
    }
}

/**
 * 翻回上一章末页时的落点：
 * - 单页：取末页；
 * - 双栏续接下一章：取最后两页的左页（如 3 页章落到 1|2，避免重复显示当前章首页）；
 * - 双栏分章留白：取末幅偶数左页（如 3 页章落到 2|空）。
 */
internal fun lastSpreadStartIndex(
    pageCount: Int,
    dualPage: Boolean,
    crossChapter: Boolean = true,
): Int {
    if (pageCount <= 0) return 0
    if (!dualPage) return pageCount - 1
    return if (crossChapter) {
        (pageCount - 2).coerceAtLeast(0)
    } else {
        val last = pageCount - 1
        last - (last % 2)
    }
}
