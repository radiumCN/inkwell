package com.radium.inkwell.ui.reader

import com.radium.inkwell.data.repo.translationChunks
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.render.RenderablePage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderTranslationTest {
    @Test
    fun `selection translation stays under its selection when the preview grows`() {
        val anchor = selectionTranslationAnchor(70, 740, 205, 260, 140, 140)
        assertEquals(260, anchor.top(72))
        assertEquals(260, anchor.top(240))
        assertEquals(480, anchor.availableHeight(70, 740))
    }

    @Test
    fun `selection translation uses the space above a selection near the footer`() {
        val selectionTopWithGap = 604
        val anchor = selectionTranslationAnchor(70, 740, selectionTopWithGap, 635, 140, 140)
        for (height in listOf(72, 140, 240)) {
            assertEquals(selectionTopWithGap, anchor.top(height) + height)
        }
    }

    @Test
    fun `a selection across almost the whole screen keeps the translation card onscreen`() {
        val anchor = selectionTranslationAnchor(70, 740, 80, 710, 140, 140)
        assertEquals(600, anchor.top(140))
        assertEquals(740, anchor.top(250) + 250)
    }

    @Test
    fun `the translation card uses the room on the other side before expanding toward both edges`() {
        val anchor = SelectionTranslationAnchor(edge = 600, growsDown = true)
        assertEquals(600, anchor.expandedTop(120, 128, 70, 740))
        assertEquals(420, anchor.expandedTop(120, 300, 70, 740))
        assertEquals(70, anchor.expandedTop(120, 670, 70, 740))
    }

    @Test
    fun `a paragraph continued across pages is translated once per visible slice`() {
        val text = SplitParagraph(listOf("The ferry arrived. ", "We carried the ropes ashore. ", "The bell rang."))

        fun page(index: Int, first: Int, last: Int): RenderablePage {
            val starts = text.lineStartOffset(first)
            val ends = text.lineEndOffset(last)
            val items = listOf(
                PageItem.TextSlice(0, first, last, 0f, 40f, false),
                PageItem.ImageBox(1, "photo", 0f, 40f, 100f, 100f),
            )
            return RenderablePage(PageSpec(0, index, items, starts, ends), mapOf(0 to text))
        }

        fun RenderablePage.texts(layout: ReaderTranslationLayout) =
            bilingualParts(layout == ReaderTranslationLayout.INTERLEAVED).translationBlocks(layout).map { it.text }

        assertEquals(listOf("The ferry arrived.", "We carried the ropes ashore."), page(0, 0, 1).texts(ReaderTranslationLayout.INTERLEAVED))
        assertEquals(listOf("The ferry arrived. We carried the ropes ashore."), page(0, 0, 1).texts(ReaderTranslationLayout.SPLIT))
        assertEquals(listOf("The bell rang."), page(1, 2, 2).texts(ReaderTranslationLayout.INTERLEAVED))
        assertEquals(listOf("The bell rang."), page(1, 2, 2).texts(ReaderTranslationLayout.SPLIT))
    }

    @Test
    fun `long input can be split without losing letters or splitting a surrogate pair`() {
        val source = "字".repeat(319) + "🌙" + "字".repeat(350)
        val chunks = translationChunks(source)

        assertTrue(chunks.size > 1)
        assertTrue(chunks.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
        assertEquals(source, chunks.joinToString(""))
    }

    @Test
    fun `split view groups short paragraphs and starts a new translation at the next chapter`() {
        val parts = listOf(
            BilingualPart.TextBlock("The bell rang.", false, emptyList()),
            BilingualPart.TextBlock("We moored the boat.", false, emptyList()),
            BilingualPart.TextBlock("The Island", true, emptyList()),
            BilingualPart.TextBlock("The fog cleared.", false, emptyList()),
        )
        assertEquals(
            listOf("The bell rang.\n\nWe moored the boat.", "The Island", "The fog cleared."),
            parts.translationBlocks(ReaderTranslationLayout.SPLIT).map { it.text },
        )
    }

    private class SplitParagraph(private val lines: List<String>) : MeasuredParagraph {
        override val lineCount = lines.size
        override val text = lines.joinToString("")
        override val renderHandle: Any? = null
        override fun lineStartOffset(line: Int) = lines.take(line).sumOf(String::length)
        override fun lineEndOffset(line: Int) = lineStartOffset(line + 1)
        override fun lineTop(line: Int) = line * 20f
        override fun lineBottom(line: Int) = lineTop(line + 1)
        override fun offsetForPosition(x: Float, y: Float) = 0
        override fun wordBoundary(offset: Int) = offset..offset
    }
}
