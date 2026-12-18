package com.radium.inkwell.data.repo

import com.radium.inkwell.data.db.entity.BookmarkEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SeriesBookmarkTest {
    @Test fun bookmarksFollowVolumeAndSectionAcrossReorderInsertionAndRemoval() {
        val a = LocalSeriesVolume("a", "甲", 2, null)
        val b = LocalSeriesVolume("b", "乙", 3, null)
        val c = LocalSeriesVolume("c", "丙", 1, null)
        val marks = (0..4).map { index ->
            BookmarkEntity(
                bookId = "series", chapterIndex = index, chapterUrl = "", chapterTitle = "章节",
                charOffset = 2, endOffset = 4, excerpt = "摘录",
            )
        }
        val order = listOf(b, c, a)
        val swapped = remapSeriesBookmarks(marks, listOf(a, b), order)
        assertEquals(marks.zip(listOf(4, 5, 0, 1, 2)) { mark, index -> mark.copy(chapterIndex = index) }, swapped)
        val remaining = listOf(c, b)
        val removed = remapSeriesBookmarks(swapped, order, remaining)
        assertTrue(removed.take(2).all { it.chapterIndex < 0 })
        assertEquals(5, removed.map { it.chapterIndex }.distinct().size)
        assertEquals(listOf(1, 2, 3), removed.drop(2).map { it.chapterIndex })
        assertEquals(removed.take(2), remapSeriesBookmarks(removed, remaining, order).take(2))
    }
}
