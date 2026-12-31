package com.radium.inkwell.reader.paginate

import com.radium.inkwell.core.model.BookParagraphStyle
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.measure.ParagraphCache
import com.radium.inkwell.reader.measure.ParagraphKey
import com.radium.inkwell.reader.measure.ResolvedTextStyle
import com.radium.inkwell.reader.measure.TextMeasureFacade
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ProgressivePaginationTest {
    private val spec = LayoutSpec(
        1080, 2400, 72f, 84f, 72f, 84f, 78f, 54f, 54f, 86.4f, 32.4f,
        firstLineIndentEm = 0f, density = 3f,
    )
    private fun chapter(size: Int) = ChapterContent(List(size) { i ->
        ContentElement.Paragraph((0..3).map { (0x4e00 + ((i shr (4 * it)) and 15)).toChar() }.joinToString("") +
            "春夏秋冬".repeat(14))
    })
    private val content = chapter(500)

    private class Counting : TextMeasureFacade {
        val fake = FakeTextMeasureFacade()
        val cache = ParagraphCache<Any>()
        var calls = 0
        var restores = 0

        override fun measureParagraph(text: String, style: ResolvedTextStyle, widthPx: Int): MeasuredParagraph =
            cache.measure(ParagraphKey(text, style, widthPx), { calls++; Any() }, { restores++; Any() }) { _, handle ->
                object : MeasuredParagraph by fake.measureParagraph(text, style, widthPx) {
                    override val renderHandle get() = handle()
                }
            }
    }

    @Test fun firstTwoScreensArriveBeforeFullChapterAndSnapshotsStayImmutable() = runTest {
        val m = Counting()
        val reports = mutableListOf<Pair<Int, Int>>()
        val snapshots = mutableListOf<Paginator.Result>()
        fun collect(part: Paginator.Result) {
            reports += part.chapter.pages.size to m.calls
            snapshots += part
        }
        val result = Paginator(m).paginateInteractive(
            0, "第一章", content, spec, 0, ::collect, { false }, "第一章",
            ChapterTextOffsets.Identity, emptySet(), null, false, {}, { null }, ::collect,
        )
        assertEquals(listOf(1 to 7, 2 to 12), reports.take(2))
        assertEquals(listOf(1, 2, 4, 8, 16, 32, 64), reports.map { it.first })
        assertEquals(501, m.calls)
        assertEquals(91, result.chapter.pages.size)
        for ((i, snapshot) in snapshots.withIndex()) {
            assertFalse(snapshot.complete)
            assertSame(result.elementOffsets, snapshot.elementOffsets)
            assertEquals(reports[i].second, snapshot.measured.size)
            assertEquals(result.chapter.pages.take(reports[i].first), snapshot.chapter.pages)
            for (page in snapshot.chapter.pages) assertSame(result.chapter.pages[page.pageIndexInChapter], page)
        }
    }

    @Test fun dualPageDeliversWholeSpreadsAndCancellationDoesNotPublishACompleteChapter() = runTest {
        val spread = DualPageLayout(540f, 0f, 0f, 540f, 540)
        val reports = mutableListOf<Int>()
        val result = Paginator(Counting()).paginateInteractive(
            0, "", content, spec.copy(spread = spread), 0, { reports += it.chapter.pages.size },
            { reports.size >= 2 }, "", ChapterTextOffsets.Identity, emptySet(), null, false,
            {}, { null }, { reports += it.chapter.pages.size },
        )
        assertEquals(listOf(2, 4), reports)
        assertFalse(result.complete)
    }

    @Test fun longChapterReflowsAtDeepPositionWithoutMovingAnyCharacterToTheWrongPage() = runTest {
        val book = chapter(2000)
        val m = Counting()
        val paginator = Paginator(m)
        val first = paginator.paginate(0, "第一章", book, spec)
        assertEquals(364, first.chapter.pages.size)
        assertEquals(2001, m.calls)
        val target = 108000
        val layout = spec.copy(footerHeightPx = 0f)
        val reference = Paginator(m.fake).paginate(0, "第一章", book, layout)
        val targetPage = reference.chapter.pageIndexFor(target)
        val deliveries = mutableListOf<Int>()
        fun collect(part: Paginator.Result) {
            deliveries += part.chapter.pages.size
            assertEquals(reference.chapter.pages.take(part.chapter.pages.size), part.chapter.pages)
        }
        val actual = paginator.paginateInteractive(
            0, "第一章", book, layout, target, ::collect, { false }, "第一章",
            ChapterTextOffsets.Identity, emptySet(), null, false, {}, { null }, ::collect,
        )
        assertEquals(listOf(targetPage + 1, targetPage + 2), deliveries)
        assertEquals(2001, m.calls)
        assertEquals(353, actual.chapter.pages.size)
        assertEquals(reference.chapter, actual.chapter)
        assertTrue(reference.elementOffsets.contentEquals(actual.elementOffsets))
        for (offset in 0..actual.chapter.totalChars) {
            assertEquals(reference.chapter.pageIndexFor(offset), actual.chapter.pageIndexFor(offset))
        }
    }

    @Test fun noImagesReadBeforeFirstScreenOfTextAndSectionPreviewsAreNotOverwritten() = runTest {
        val elements = buildList {
            repeat(6) { i ->
                add(ContentElement.Heading(2, "节$i"))
                add(ContentElement.Paragraph("字".repeat(1600)))
                add(ContentElement.Image("图$i"))
            }
        }
        val anchors = (0..5).associate { "a$it" to 3 * it }
        val book = ChapterContent(elements, anchors)
        val reads = mutableListOf<String>()
        suspend fun run(sections: Set<String>, first: (Paginator.Result) -> Unit) =
            Paginator(Counting()).paginateInteractive(
                0, "", book, spec.copy(showImages = true), 0, first, { false }, "",
                ChapterTextOffsets.Identity, sections, "a3", false, {},
                { reads += it.resourceId; ImageInfo.Sized(300, 400) },
                { check(sections.isEmpty()) },
            )
        val normal = run(emptySet()) { assertTrue(reads.isEmpty()) }
        assertTrue(normal.complete)
        assertEquals(6, reads.size)
        reads.clear()
        val epub = run(anchors.keys) {
            assertTrue(it.sectionWindow != null)
            assertEquals(listOf("图2", "图3", "图4"), reads)
        }
        assertTrue(epub.complete)
        assertEquals(6, reads.distinct().size)
    }

    @Test fun verticalReflowReusesMetricsAndRestoresOnlyColdRenderHandles() {
        val m = Counting()
        val paginator = Paginator(m)
        val initial = paginator.paginate(0, "第一章", content, spec)
        val cold = initial.measured.getValue(1)
        assertEquals(501, m.calls)
        for (layout in listOf(spec.copy(footerHeightPx = 0f), spec.copy(marginBottomPx = 256f),
            spec.copy(paragraphSpacingPx = 16f), spec.copy(marginLeftPx = 16f),
            spec.copy(fontSizePx = 60f, lineHeightPx = 96f))) {
            val before = m.calls
            val actual = paginator.paginate(0, "第一章", content, layout)
            val expected = Paginator(m.fake).paginate(0, "第一章", content, layout)
            assertEquals(if (layout.fontSizePx == spec.fontSizePx && layout.contentWidthPx == spec.contentWidthPx) 0 else 501,
                m.calls - before)
            assertEquals(expected.chapter, actual.chapter)
            assertTrue(expected.elementOffsets.contentEquals(actual.elementOffsets))
        }
        assertEquals(0, m.restores)
        val handle = cold.renderHandle
        assertEquals(1, m.restores)
        assertSame(handle, cold.renderHandle)
        assertEquals(1, m.restores)
    }

    @Test fun coldJumpMeasuresAroundTargetBeforeThePrefixAndThenRestoresCanonicalPages() = runTest {
        val book = chapter(2000)
        val target = 108000
        for (layout in listOf(spec, spec.copy(spread = DualPageLayout(540f, 0f, 0f, 540f, 540)))) {
            val m = Counting()
            var callsAtFirst = 0
            val baseline = Paginator(m).paginate(0, "第一章", book, layout, target, { callsAtFirst = m.calls })
            val fresh = Counting()
            val previews = mutableListOf<Paginator.Result>()
            var atPreview = 0
            val result = Paginator(fresh).paginateInteractive(
                0, "第一章", book, layout, target, { part ->
                    atPreview = fresh.calls
                    previews += part
                    assertFalse(part.complete)
                    assertFalse(part.includesStart)
                    assertTrue(part.sectionWindow?.provisional == true)
                    assertTrue(target in part.sectionWindow.chars)
                    val page = part.chapter.pageIndexFor(target)
                    val visible = part.chapter.pages[page]
                    assertTrue(target in visible.startCharOffset until visible.endCharOffset)
                    assertTrue(page > 0 && page + (if (layout.isDualPage) 3 else 1) < part.chapter.pages.size)
                    assertTrue(part.measured.keys.min() > 1700)
                }, { false }, "第一章", ChapterTextOffsets.Identity, emptySet(), null, false, {}, { null },
                onMorePages = { more ->
                    assertTrue(more.sectionWindow?.provisional == true)
                    val first = previews.single().chapter.pages
                    assertTrue(more.chapter.pages.size > first.size)
                    assertEquals(first, more.chapter.pages.take(first.size))
                }, previewDeepJump = true,
            )
            println("dual=${layout.isDualPage} first=$callsAtFirst -> $atPreview full=${fresh.calls}")
            assertEquals(1, previews.size)
            assertTrue(atPreview < 40 && callsAtFirst > 1750)
            assertEquals(2001, fresh.calls)
            assertTrue(result.complete && result.includesStart)
            assertEquals(null, result.sectionWindow)
            assertEquals(baseline.chapter, result.chapter)
            assertTrue(result.elementOffsets.contentEquals(baseline.elementOffsets))
            for ((i, mp) in previews.single().measured) assertSame(mp, result.measured[i])
        }
    }

    @Test fun jumpAtAnImageBoundaryUsesTheFollowingTextAndCanBeCancelledBeforePrefixIo() = runTest {
        val text = chapter(500).elements
        val book = ChapterContent(listOf(ContentElement.Image("cover")) + text.take(420) +
            listOf(ContentElement.Image("a"), ContentElement.Image("b")) + text.drop(420))
        val m = Counting()
        val offset = 420 * 60
        var delivered = false
        val result = Paginator(m).paginateInteractive(
            0, "", book, spec.copy(showImages = true), offset, { part ->
                assertTrue(part.sectionWindow?.provisional == true)
                assertEquals(offset, part.elementOffsets[424])
                assertTrue(424 in part.measured)
                delivered = true
            }, { delivered }, "", ChapterTextOffsets.Identity, emptySet(), null, false,
            {}, { error("不应提前读取前文的图片") }, previewDeepJump = true,
        )
        assertTrue(delivered)
        assertFalse(result.complete)
    }

    @Test fun shortJumpsAlignedSpreadsEndSentinelAndGroupsKeepNormalPagination() = runTest {
        val spread = spec.copy(spread = DualPageLayout(540f, 0f, 0f, 540f, 540))
        for ((layout, offset) in listOf(spec to 1200, spread to 24000, spec to Int.MAX_VALUE, spec to 30040)) {
            var events = 0
            val result = Paginator(Counting()).paginateInteractive(
                0, "", content, layout, offset, {
                    events++
                    assertTrue(it.includesStart)
                    assertSame(content, it.sectionWindow?.content)
                }, { false }, "", ChapterTextOffsets.Identity, emptySet(), null, layout.isDualPage,
                {}, { null }, previewDeepJump = true,
            )
            assertEquals(if (offset >= 30000) 0 else 1, events)
            assertTrue(result.complete)
        }
        val grouped = content.elements.toMutableList()
        grouped[400] = (grouped[400] as ContentElement.Paragraph).copy(
            bookStyle = BookParagraphStyle(keepGroup = 1),
        )
        val book = ChapterContent(grouped)
        val full = Paginator(Counting()).paginateInteractive(
            0, "", book, spec, 24000, { assertTrue(it.includesStart) }, { false }, "",
            ChapterTextOffsets.Identity, emptySet(), null, false, {}, { null }, previewDeepJump = true,
        )
        assertEquals(Paginator(FakeTextMeasureFacade()).paginate(0, "", book, spec).chapter, full.chapter)
    }

    @Test fun inParagraphLinkTargetsUseDisplayOffsetsAndOutOfBoundsLinksWait() = runTest {
        for (local in listOf(28, 61)) {
            val book = content.copy(anchors = mapOf("link" to 450), anchorOffsets = mapOf("link" to local))
            var callbacks = 0
            val full = Paginator(Counting()).paginateInteractive(
                0, "", book, spec, Int.MAX_VALUE, { partial ->
                    callbacks++
                    val target = 450 * 60 + local
                    assertTrue(target in partial.sectionWindow!!.chars)
                    assertEquals(partial.chapter.pageIndexFor(target), partial.chapter.pageIndexForAnchor("link"))
                }, { false }, "", ChapterTextOffsets.Identity, emptySet(), "link", false, {}, { null },
                previewDeepJump = true,
            )
            assertTrue(full.complete)
            assertEquals(if (local == 28) 1 else 0, callbacks)
        }
    }
}
