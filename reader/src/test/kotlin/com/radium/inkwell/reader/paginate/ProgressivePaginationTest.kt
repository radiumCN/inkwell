package com.radium.inkwell.reader.paginate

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
}
