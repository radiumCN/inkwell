package com.radium.inkwell.ui.reader

import androidx.compose.ui.geometry.Rect
import com.radium.inkwell.core.model.FootnoteBody
import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.LinkTarget
import com.radium.inkwell.reader.paginate.PaginatedChapter
import com.radium.inkwell.reader.paginate.Paginator
import com.radium.inkwell.reader.render.PageAnnotationHit
import java.util.zip.ZipException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.fail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking

class ReaderFootnoteTest {
    private val target = LinkTarget.Internal(5, "fn1")
    private val hit = PageAnnotationHit.Footnote(
        FootnoteRef(3, 6, "fn1", fallbackTarget = target), Rect(1f, 2f, 3f, 4f), 1, chapterIndex = 2,
    )

    @Test
    fun retainedFootnotesFollowThePageWindowAndReloadWhenReturning() = runBlocking {
        fun result(index: Int, text: String) = Paginator.Result(
            PaginatedChapter(index, "", emptyList(), 0), emptyMap(),
            footnotes = mapOf("fn1" to FootnoteBody(paragraphs = listOf(text))),
        )
        val chapters = (0..8).associateWith { result(it, "第 ${it} 章") }.toMutableMap()
        chapters.retainChapterWindow(center = 4, alsoKeep = 8, recentNeighbor = 2)
        assertEquals(setOf(2, 3, 4, 5, 8), chapters.keys)
        chapters.retainChapterWindow(center = 5, alsoKeep = 5, recentNeighbor = null)
        assertEquals(setOf(4, 5), chapters.keys)
        chapters[2] = result(2, "回翻后重排的注释")
        chapters.retainChapterWindow(center = 2, alsoKeep = 2, recentNeighbor = null)
        val note = hit.openFootnote(
            resolve = { chapter, ref -> chapters[chapter]?.footnotes?.get(ref.noteId) },
            onJump = { fail("unexpected jump") },
            onFailure = { fail("missing note") },
        )
        assertEquals(listOf("回翻后重排的注释"), note?.body?.paragraphs)
    }

    @Test
    fun sameNoteIdInAdjacentChaptersUsesTappedChapter() = runBlocking {
        val chapters = (1..2).associateWith { mapOf("fn1" to FootnoteBody(paragraphs = listOf("第 ${it} 章"))) }
        val note = hit.openFootnote(
            resolve = { chapter, ref -> chapters[chapter]?.get(ref.noteId) },
            onJump = { fail("unexpected jump") },
            onFailure = { fail("missing note") },
        )
        assertEquals(ActiveFootnote(chapters.getValue(2).getValue("fn1"), hit.anchorRect, target), note)
    }

    @Test
    fun missingBodyUsesInternalLinkOnlyWhenAvailable() = runBlocking {
        val jumps = mutableListOf<LinkTarget.Internal>()
        var failures = 0
        for (tap in listOf(hit, hit.copy(ref = hit.ref.copy(fallbackTarget = null)))) {
            assertNull(tap.openFootnote({ _, _ -> null }, { jumps.add(it) }, { failures++ }))
        }
        assertEquals(listOf(target), jumps)
        assertEquals(1, failures)
    }

    @Test
    fun damagedBookShowsFailureAndCancellationPropagates() = runBlocking {
        var failures = 0
        suspend fun open(error: Exception) = hit.openFootnote(
            resolve = { _, _ -> throw error },
            onJump = { fail("unexpected jump") },
            onFailure = { failures++ },
        )
        assertNull(open(ZipException()))
        assertNull(open(IllegalArgumentException()))
        assertFailsWith<CancellationException> { open(CancellationException()) }
        assertEquals(2, failures)
    }
}
