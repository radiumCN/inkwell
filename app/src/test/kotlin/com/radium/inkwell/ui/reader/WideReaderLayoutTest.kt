package com.radium.inkwell.ui.reader

import com.radium.inkwell.reader.api.FlipAnimation
import com.radium.inkwell.reader.api.WidePageMode
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.paginate.SpreadSide
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.ui.components.VerticalHinge
import com.radium.inkwell.ui.components.WindowTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WideReaderLayoutTest {

    @Test
    fun resolveDualPageFollowsDeviceTierAndMode() {
        // 直板机与阔折叠（Medium）自动模式不进入双栏。
        assertFalse(resolveDualPage(WidePageMode.AUTO, WindowTier.COMPACT, FlipAnimation.CURL, false, 412f))
        assertFalse(resolveDualPage(WidePageMode.AUTO, WindowTier.MEDIUM, FlipAnimation.CURL, false, 600f))
        // 平板横屏与大折叠竖折痕（Expanded）自动模式进入双栏。
        assertTrue(resolveDualPage(WidePageMode.AUTO, WindowTier.EXPANDED, FlipAnimation.CURL, false, 900f))
        // 滚动与双语永远回退单栏居中。
        assertFalse(resolveDualPage(WidePageMode.AUTO, WindowTier.EXPANDED, FlipAnimation.SCROLL, false, 1120f))
        assertFalse(resolveDualPage(WidePageMode.DUAL, WindowTier.EXPANDED, FlipAnimation.SCROLL, false, 1120f))
        assertFalse(resolveDualPage(WidePageMode.DUAL, WindowTier.EXPANDED, FlipAnimation.COVER, true, 1120f))
        // 窄屏即使手动选双栏也不强拆。
        assertFalse(resolveDualPage(WidePageMode.DUAL, WindowTier.COMPACT, FlipAnimation.COVER, false, 412f))
        // 阔折叠用户显式手动选双栏可允许，选单栏可强制单栏。
        assertTrue(resolveDualPage(WidePageMode.DUAL, WindowTier.MEDIUM, FlipAnimation.COVER, false, 600f))
        assertFalse(resolveDualPage(WidePageMode.SINGLE, WindowTier.EXPANDED, FlipAnimation.COVER, false, 1120f))
    }

    @Test
    fun singleCenteredMarginsCenterReadableMeasure() {
        val (left, right) = computeSingleCenteredMargins(
            viewportWidthPx = 1800,
            baseLeftPx = 72f,
            baseRightPx = 72f,
            maxContentWidthPx = 1400f,
        )
        assertEquals(200f, left, 0.01f)
        assertEquals(200f, right, 0.01f)
        assertEquals(1400f, 1800f - left - right, 0.01f)
    }

    @Test
    fun dualPageLayoutAvoidsPhysicalHingeAndKeepsEqualColumns() {
        // 大折叠 2160px 宽，折痕在 [1065, 1095]，左右安全留白 36px，外边距 72px。
        val hinge = VerticalHinge(leftPx = 1065f, rightPx = 1095f)
        val spread = computeDualPageLayout(
            viewportWidthPx = 2160,
            outerLeftPx = 72f,
            outerRightPx = 72f,
            minGutterPx = 120f,
            minColumnWidthPx = 660f,
            hinge = hinge,
            hingeClearancePx = 36f,
        )
        assertNotNull(spread)
        spread!!
        assertEquals(1080f, spread.spineX, 0.01f)
        // 左栏右边缘绝不侵入折痕安全区；右栏左边缘绝不侵入折痕安全区。
        assertTrue(spread.leftColumnX + spread.columnWidthPx <= hinge.leftPx - 36f + 0.5f)
        assertTrue(spread.rightColumnX >= hinge.rightPx + 36f - 0.5f)
        assertTrue(spread.gutterWidthPx >= hinge.widthPx + 72f - 0.5f)
    }

    @Test
    fun dualPageLayoutReturnsNullWhenColumnsTooNarrow() {
        val spread = computeDualPageLayout(
            viewportWidthPx = 1000,
            outerLeftPx = 60f,
            outerRightPx = 60f,
            minGutterPx = 120f,
            minColumnWidthPx = 500f,
        )
        assertNull(spread)
    }

    @Test
    fun continuousCrossChapterSpreadFillsRightColumnOnOddLastPage() {
        // 第 0 章 3 页（0,1,2），第 1 章 4 页（0,1,2,3），第 2 章 1 页（0）
        val chapters = mapOf(
            0 to ChapterPageMeta(pageCount = 3, complete = true),
            1 to ChapterPageMeta(pageCount = 4, complete = true),
            2 to ChapterPageMeta(pageCount = 1, complete = true),
        )
        val meta: (Int) -> ChapterPageMeta? = chapters::get

        // 第 0 章前两页：(0:0 | 0:1)，下一幅为跨章对开 (0:2 | 1:0)
        val s0 = resolveDualSpread(PageSlot(0, 0), chapterCount = 3, chapterMeta = meta)
        assertEquals(PageSlot(0, 1), s0.right)
        assertEquals(PageSlot(0, 2), s0.nextLeft)
        assertEquals(PageSlot(1, 0), s0.nextRight)
        assertFalse(s0.hasPrev)
        assertTrue(s0.hasNext)

        // 第 0 章末页（奇数第 3 页）：左栏 0:2，右栏顺接下一章第 1 页 1:0；
        // 往后翻不重复 1:0，而是直接进入 (1:1 | 1:2)
        val s1 = resolveDualSpread(PageSlot(0, 2), chapterCount = 3, chapterMeta = meta)
        assertEquals(PageSlot(1, 0), s1.right)
        assertEquals(PageSlot(0, 0), s1.prevLeft)
        assertEquals(PageSlot(0, 1), s1.prevRight)
        assertEquals(PageSlot(1, 1), s1.nextLeft)
        assertEquals(PageSlot(1, 2), s1.nextRight)
        assertTrue(s1.hasPrev)
        assertTrue(s1.hasNext)

        // 从 (1:1 | 1:2) 往回翻，精准还原回 (0:2 | 1:0)；往后翻进入 (1:3 | 2:0)
        val s2 = resolveDualSpread(PageSlot(1, 1), chapterCount = 3, chapterMeta = meta)
        assertEquals(PageSlot(1, 2), s2.right)
        assertEquals(PageSlot(0, 2), s2.prevLeft)
        assertEquals(PageSlot(1, 0), s2.prevRight)
        assertEquals(PageSlot(1, 3), s2.nextLeft)
        assertEquals(PageSlot(2, 0), s2.nextRight)

        // 末幅 (1:3 | 2:0) 已覆盖全书最后一页 2:0，hasNext 必须为 false
        val s3 = resolveDualSpread(PageSlot(1, 3), chapterCount = 3, chapterMeta = meta)
        assertEquals(PageSlot(2, 0), s3.right)
        assertNull(s3.nextLeft)
        assertFalse(s3.hasNext)
        assertTrue(s3.hasPrev)

        // 目录直跳第 1 章开头 (1:0 | 1:1) 后往前翻，应落回第 0 章最后两页 (0:1 | 0:2)
        val tocJump = resolveDualSpread(PageSlot(1, 0), chapterCount = 3, chapterMeta = meta)
        assertEquals(PageSlot(0, 1), tocJump.prevLeft)
        assertEquals(PageSlot(0, 2), tocJump.prevRight)
        assertEquals(1, lastSpreadStartIndex(pageCount = 3, dualPage = true))
        assertEquals(2, lastSpreadStartIndex(pageCount = 4, dualPage = true))
        assertEquals(0, lastSpreadStartIndex(pageCount = 1, dualPage = true))
    }

    @Test
    fun continuousSpreadHandlesUncachedNextChapterAndSingleBookEnd() {
        val onlyCh0 = mapOf(0 to ChapterPageMeta(pageCount = 3, complete = true))
        // 共 2 章但第 1 章尚未分页完成：右栏暂空，但 hasNext=true 且指向加载第 1 章
        val pending = resolveDualSpread(PageSlot(0, 2), chapterCount = 2, chapterMeta = onlyCh0::get)
        assertNull(pending.right)
        assertTrue(pending.hasNext)
        assertEquals(1, pending.nextLoadChapter)

        // 全书只有 1 章且 3 页：第 3 页在左栏，右栏留白且 hasNext=false
        val bookEnd = resolveDualSpread(PageSlot(0, 2), chapterCount = 1, chapterMeta = onlyCh0::get)
        assertNull(bookEnd.right)
        assertFalse(bookEnd.hasNext)
        assertNull(bookEnd.nextLoadChapter)
    }

    @Test
    fun chapterAlignedDualSpreadLeavesOddRightColumnBlankWhenCrossChapterDisabled() {
        val chapters = mapOf(
            0 to ChapterPageMeta(pageCount = 3, complete = true),
            1 to ChapterPageMeta(pageCount = 4, complete = true),
        )
        val meta: (Int) -> ChapterPageMeta? = chapters::get

        // 关闭章末续接：第 0 章第 3 页右栏留白，下一幅从第 1 章 0|1 起排
        val ch0End = resolveDualSpread(PageSlot(0, 2), chapterCount = 2, chapterMeta = meta, crossChapter = false)
        assertEquals(PageSlot(0, 2), ch0End.left)
        assertNull(ch0End.right)
        assertEquals(PageSlot(1, 0), ch0End.nextLeft)
        assertEquals(PageSlot(1, 1), ch0End.nextRight)
        assertTrue(ch0End.hasNext)

        // 从第 1 章第 0 页往前翻，回到第 0 章偶数末页 2|空
        val ch1Start = resolveDualSpread(PageSlot(1, 0), chapterCount = 2, chapterMeta = meta, crossChapter = false)
        assertEquals(PageSlot(0, 2), ch1Start.prevLeft)
        assertNull(ch1Start.prevRight)
        assertEquals(2, lastSpreadStartIndex(pageCount = 3, dualPage = true, crossChapter = false))

        // 13 寸大平板竖屏（autoDualEligible = false）：AUTO 单栏居中，但手动切 DUAL 仍允许双栏
        assertFalse(
            resolveDualPage(WidePageMode.AUTO, WindowTier.EXPANDED, FlipAnimation.COVER, false, 900f, autoDualEligible = false),
        )
        assertTrue(
            resolveDualPage(WidePageMode.DUAL, WindowTier.EXPANDED, FlipAnimation.COVER, false, 900f, autoDualEligible = false),
        )
    }

    @Test
    fun tocExpandableSheetDetentTransitions() {
        val total = 2400f
        val halfTop = 800f

        // 半屏上拉过半或上甩 → 展开全屏
        assertEquals(
            TocSheetDetent.FULL,
            resolveTocSheetTarget(TocSheetDetent.HALF, currentTopPx = 350f, halfTop, total, velocityYPxPerSec = 0f, allowDismiss = true),
        )
        assertEquals(
            TocSheetDetent.FULL,
            resolveTocSheetTarget(TocSheetDetent.HALF, currentTopPx = 720f, halfTop, total, velocityYPxPerSec = -1200f, allowDismiss = true),
        )
        // 半屏下拉或下甩 → 关闭
        assertEquals(
            TocSheetDetent.DISMISSED,
            resolveTocSheetTarget(TocSheetDetent.HALF, currentTopPx = 1250f, halfTop, total, velocityYPxPerSec = 0f, allowDismiss = true),
        )
        assertEquals(
            TocSheetDetent.DISMISSED,
            resolveTocSheetTarget(TocSheetDetent.HALF, currentTopPx = 900f, halfTop, total, velocityYPxPerSec = 1100f, allowDismiss = true),
        )

        // 全屏轻下拉 / 中速下甩 → 还原半屏
        assertEquals(
            TocSheetDetent.HALF,
            resolveTocSheetTarget(TocSheetDetent.FULL, currentTopPx = 320f, halfTop, total, velocityYPxPerSec = 0f, allowDismiss = true),
        )
        assertEquals(
            TocSheetDetent.HALF,
            resolveTocSheetTarget(TocSheetDetent.FULL, currentTopPx = 180f, halfTop, total, velocityYPxPerSec = 1200f, allowDismiss = true),
        )
        // 全屏一口气拉过半屏下沿，或大幅高速下甩 → 直接关闭
        assertEquals(
            TocSheetDetent.DISMISSED,
            resolveTocSheetTarget(TocSheetDetent.FULL, currentTopPx = 1250f, halfTop, total, velocityYPxPerSec = 0f, allowDismiss = true),
        )
        assertEquals(
            TocSheetDetent.DISMISSED,
            resolveTocSheetTarget(TocSheetDetent.FULL, currentTopPx = 400f, halfTop, total, velocityYPxPerSec = 2600f, allowDismiss = true),
        )
        // 禁止关闭（如保存规则中）时不得返回 DISMISSED
        assertEquals(
            TocSheetDetent.HALF,
            resolveTocSheetTarget(TocSheetDetent.FULL, currentTopPx = 1600f, halfTop, total, velocityYPxPerSec = 3000f, allowDismiss = false),
        )
        // 全屏误触微小下拉 → 回弹全屏
        assertEquals(
            TocSheetDetent.FULL,
            resolveTocSheetTarget(TocSheetDetent.FULL, currentTopPx = 100f, halfTop, total, velocityYPxPerSec = 200f, allowDismiss = true),
        )
    }

    @Test
    fun spreadHighlightResolvesExactColumnIncludingCrossChapterAndSplitParagraph() {
        fun spec(chapter: Int, page: Int, elements: IntRange) = PageSpec(
            chapterIndex = chapter,
            pageIndexInChapter = page,
            items = elements.map {
                PageItem.TextSlice(
                    elementIndex = it,
                    startLine = 0,
                    endLine = 1,
                    yTopInPage = 0f,
                    height = 20f,
                    isTitle = false,
                )
            },
            startCharOffset = 0,
            endCharOffset = 10,
        )
        val sel = TextSelection(elementIndex = 2, start = 0, end = 5, text = "渡口旧账")

        // 跨章对开（左第 0 章元素 2..4，右第 1 章元素 0..3）：高亮第 1 章元素 2 只能落在右栏，左栏绝不错亮
        val crossLeft = spec(chapter = 0, page = 2, elements = 2..4)
        val crossRight = spec(chapter = 1, page = 0, elements = 0..3)
        val hitRight = resolveSpreadHighlight(crossLeft, crossRight, chapterIndex = 1, selection = sel)
        assertNotNull(hitRight)
        assertEquals(SpreadSide.RIGHT, hitRight!!.second)

        val hitLeft = resolveSpreadHighlight(crossLeft, crossRight, chapterIndex = 0, selection = sel)
        assertNotNull(hitLeft)
        assertEquals(SpreadSide.LEFT, hitLeft!!.second)

        // 同章跨栏折行（左右两栏都含元素 2）：side 为 null，由绘制层在两栏各自裁出对应行
        val sameLeft = spec(chapter = 0, page = 0, elements = 0..2)
        val sameRight = spec(chapter = 0, page = 1, elements = 2..5)
        val hitBoth = resolveSpreadHighlight(sameLeft, sameRight, chapterIndex = 0, selection = sel)
        assertNotNull(hitBoth)
        assertNull(hitBoth!!.second)

        // 未命中任何一栏返回 null
        assertNull(resolveSpreadHighlight(sameLeft, sameRight, chapterIndex = 3, selection = sel))
    }
}
