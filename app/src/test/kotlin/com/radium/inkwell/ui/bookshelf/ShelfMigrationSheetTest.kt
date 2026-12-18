package com.radium.inkwell.ui.bookshelf

import com.radium.inkwell.core.migration.LegadoBook
import com.radium.inkwell.data.repo.ShelfImportItem
import com.radium.inkwell.data.repo.ShelfImportStatus
import com.radium.inkwell.data.repo.ShelfImportSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShelfMigrationSheetTest {
    private val book = LegadoBook(
        "游记", "", "", "", "", "", true, "游记.epub", emptyList(),
        null, 0, 0, 0L, 0, null, null, null,
    )

    @Test
    fun `文件冲突单独说明原因，其他冲突不透露隐藏状态`() {
        val conflict = ShelfImportItem(book, status = ShelfImportStatus.FILE_CONFLICT)
        assertEquals("多本书匹配同一文件，跳过", conflict.description(matched = false))
        val ambiguous = conflict.copy(status = ShelfImportStatus.AMBIGUOUS)
        assertEquals("无法唯一匹配，跳过", ambiguous.description(matched = false))
    }

    @Test
    fun `本机没有原文件的占位书提示补文件`() {
        val placeholder = ShelfImportItem(book, existingId = "id", canMatchFile = true)
        assertEquals("缺少原文件", placeholder.description(matched = false))
        assertEquals("已有书籍", placeholder.copy(canMatchFile = false).description(matched = false))
    }

    @Test
    fun `恢复项与试读项不显示为已有书籍`() {
        val removed = ShelfImportItem(book, existingId = "id", status = ShelfImportStatus.REMOVED)
        assertEquals("已移出，勾选后重新加入", removed.description(matched = false))
        val deleted = removed.copy(status = ShelfImportStatus.DELETED)
        assertEquals("已删除，勾选后重新加入", deleted.description(matched = false))
        val trial = removed.copy(book = book.copy(isLocal = false, originName = "测试"), status = ShelfImportStatus.TRIAL)
        assertEquals("试读记录，勾选后加入书架 · 测试", trial.description(matched = false))
    }

    @Test
    fun `缺少来源的迁移结果指向阅读页换源`() {
        val result = ShelfImportSummary(added = 1, merged = 0, skipped = 0, sources = 0, missing = 1, failed = emptyList())
        assertTrue("阅读页点「换源」" in result.description())
        assertTrue("换源" !in result.copy(missing = 0).description())
    }
}
