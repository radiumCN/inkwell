package com.radium.inkwell.data.repo

import com.radium.inkwell.core.migration.LegadoBook
import com.radium.inkwell.core.source.PortableSourceImport
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ShelfGroups
import com.radium.inkwell.data.db.entity.TocRow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShelfImportPlanTest {
    private val origin = "https://books.invalid"
    private val book = LegadoBook(
        "游记", "小林", "$origin/b", "", origin, "测试", false, null, listOf("游记", "精选"),
        "归途", 2, 28, 15L, 8, "尾声", null, null,
    )
    private val local = book.copy(isLocal = true, fileName = "游记.epub")
    private val existing = BookEntity("b", BookType.LOCAL_EPUB, "游记", "小林", addedAt = 1, updatedAt = 1)

    @Test fun duplicatesMergeMembershipAndRetainMostRecentProgress() {
        val other = book.copy(chapterIndex = 8, readAt = 5, groups = listOf("悬疑"))
        val unique = uniqueShelfBooks(listOf(other, book, local))
        assertEquals(2, unique.size)
        assertEquals(2, unique.first().chapterIndex)
        assertEquals(listOf("悬疑", "游记", "精选"), unique.first().groups)
        assertTrue(unique.last().isLocal)
    }

    @Test fun originalAndPortableSourcesMatchWithoutHostGuessing() {
        val id = PortableSourceImport.sourceId(origin)
        assertEquals(id, shelfSourceId(origin, setOf(id)))
        assertEquals(origin, shelfSourceId(origin, setOf(id, origin)))
        assertNull(shelfSourceId(origin, setOf("$origin/path")))
        val migrated = book.asShelfBook(id, 10)
        assertEquals(10L, migrated.readAt)
        assertEquals("归途", migrated.pendingChapterTitle)
        assertEquals(netBookId(id, book.bookUrl), migrated.id)
        val item = planShelfImport(listOf(book), listOf(migrated), setOf(id), emptyList()).single()
        assertEquals(migrated.id, item.existingId)
        assertFalse(item.needsSource)
    }

    @Test fun noLocalFileCannotUseNetworkCopyAndNoRuleCanStillStoreBookshelf() {
        val items = planShelfImport(listOf(local, book), emptyList(), emptySet(), emptyList())
        assertFalse(items[0].selectable)
        assertTrue(items[1].selectable)
        assertTrue(items[1].needsSource)
        val repeated = planShelfImport(listOf(local), listOf(book.asShelfBook(origin, 20)), setOf(origin), emptyList())
        assertFalse(repeated.single().selectable)
    }

    @Test fun placeholderAndLostFileBothNeedAReplacementBeforeMigration() {
        for (row in listOf(existing, existing.copy(localPath = "missing/original.epub"))) {
            val item = planShelfImport(listOf(local), listOf(row), emptySet(), emptyList()).single()
            assertEquals(row.id, item.existingId)
            assertTrue(item.canMatchFile)
            assertFalse(item.selectable)
        }
    }

    @Test fun deletedPortableRuleDoesNotMakeTheExistingBookANewBook() {
        val id = PortableSourceImport.sourceId(origin)
        val converted = book.asShelfBook(id, 20)
        for (existingBook in listOf(converted, converted.copy(id = "other"))) {
            val item = planShelfImport(listOf(book), listOf(existingBook), emptySet(), emptyList()).single()
            assertEquals(existingBook.id, item.existingId)
            assertTrue(item.needsSource)
        }
        val changed = converted.copy(sourceId = "other", bookUrl = "https://other.invalid/book")
        val rebound = planShelfImport(listOf(book), listOf(changed), setOf("other"), emptyList()).single()
        assertEquals(converted.id, rebound.existingId)
        assertEquals("other", rebound.sourceId)
    }

    @Test fun rawAndConvertedCopiesAreAmbiguousEvenWhenOnlyOneSourceIsAvailable() {
        val converted = book.asShelfBook(PortableSourceImport.sourceId(origin), 20)
        val original = book.asShelfBook(origin, 20)
        val plan = planShelfImport(listOf(book), listOf(original, converted), setOf(origin), emptyList())
        assertFalse(plan.single().selectable)
    }

    @Test fun offShelfNetworkBooksReuseTheExistingRowAndHiddenBooksStayProtected() {
        val old = book.asShelfBook(origin, 20)
        val states = listOf(
            old.copy(inShelf = false) to ShelfImportStatus.TRIAL,
            old.copy(inShelf = false, removedFromShelf = true) to ShelfImportStatus.REMOVED,
            old.copy(deleted = true) to ShelfImportStatus.DELETED,
        )
        for ((row, status) in states) {
            val item = planShelfImport(listOf(book), listOf(row), emptySet(), emptyList()).single()
            assertEquals(row.id, item.existingId)
            assertEquals(status, item.status)
            assertTrue(item.restore)
            assertTrue(item.selectable)
            val hidden = planShelfImport(listOf(book), listOf(row.copy(hidden = true)), emptySet(), emptyList())
            assertFalse(hidden.single().selectable)
        }
    }

    @Test fun neverExposeOrEditHiddenOrAmbiguousBooks() {
        for (shelf in listOf(listOf(existing.copy(hidden = true)), listOf(existing, existing.copy(id = "other")))) {
            val plan = planShelfImport(listOf(local), shelf, emptySet(), emptyList())
            assertFalse(plan.single().selectable)
        }
    }

    @Test fun chapterTitleWinsWhenTableOfContentsShifts() {
        val chapters = listOf("序", "归途", "尾声").mapIndexed { i, title -> TocRow(i, title, null, "", false) }
        val result = existing.mergeShelfMetadata(local, chapters, 20)
        assertEquals(1, result.readChapterIndex)
        assertEquals(28, result.readCharOffset)
        val unmatched = existing.mergeShelfMetadata(local.copy(chapterIndex = 10, chapterTitle = "后记"), chapters, 20)
        assertEquals(2, unmatched.readChapterIndex)
        assertEquals(0, unmatched.readCharOffset)
    }

    @Test fun repeatImportDoesNotOverwritePositionOrBumpTimestamps() {
        val read = existing.copy(readAt = 7, readChapterIndex = 1, readCharOffset = 6, groupName = "旧分组")
        val merged = read.mergeShelfMetadata(local, emptyList(), 20)
        assertEquals(listOf("旧分组", "游记", "精选"), ShelfGroups.names(merged.groupName))
        assertEquals(7L, merged.readAt)
        assertEquals(1, merged.readChapterIndex)
        assertEquals(6, merged.readCharOffset)
        assertEquals(merged, merged.mergeShelfMetadata(local, emptyList(), 25))
    }

    @Test fun reimportAllowsAttachingMissingSourceWithoutChangingAnExistingBinding() {
        val original = book.asShelfBook(origin, 25)
        val missing = planShelfImport(listOf(book), listOf(original), emptySet(), emptyList()).single()
        assertTrue(missing.needsSource)
        val other = "https://other.invalid"
        val rebound = original.copy(sourceId = other, bookUrl = "$other/b")
        val item = planShelfImport(listOf(book), listOf(rebound), setOf(other), emptyList()).single()
        assertFalse(item.needsSource)
        assertEquals(original.id, item.existingId)
    }
}
