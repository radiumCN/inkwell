package com.radium.inkwell.data.repo

import com.radium.inkwell.core.webdav.BackupBook
import com.radium.inkwell.core.webdav.BackupCodec
import com.radium.inkwell.core.webdav.BackupMerger
import com.radium.inkwell.core.webdav.BackupPayload
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ShelfGroups
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShelfGroupsSyncTest {
    private val legacy = "小说,历史，已读"
    private val groups = ShelfGroups.encode(listOf(legacy, "收藏", "书库 / 连载"))
    private val local = BookEntity(
        id = "b", type = BookType.LOCAL_TXT, title = "甲", groupName = "待看",
        addedAt = 1, updatedAt = 10, readChapterIndex = 8, readCharOffset = 123, readAt = 50,
    )
    private val saved = BackupBook(
        id = local.id, type = local.type, title = local.title, groupName = local.groupName,
        updatedAt = local.updatedAt, readChapterIndex = local.readChapterIndex,
        readCharOffset = local.readCharOffset, readAt = local.readAt,
    )

    @Test
    fun `压缩备份原样往返多组名，旧版的逗号单组仍是一组`() {
        for (value in listOf(groups, legacy, "")) {
            val payload = backup("remote", saved.copy(groupName = value, updatedAt = 20))
            val restored = BackupCodec.decode(BackupCodec.encode(payload)).books.single()
            assertEquals(value, restored.groupName)
            val applied = applySyncedBook(local, restored).entity
            assertEquals(value, applied.groupName)
        }
    }

    @Test
    fun `远端分组和隐藏更新覆盖旧组，进度仍取更新的本地记录`() {
        val remote = saved.copy(
            groupName = groups, hidden = true, updatedAt = 20,
            readChapterIndex = 1, readCharOffset = 5, readAt = 30,
        )
        val merged = BackupMerger.merge(backup("local", saved), backup("remote", remote))
        val applied = applySyncedBook(local, merged.changedBooks.single()).entity
        assertEquals(listOf(legacy, "收藏", "书库 / 连载"), ShelfGroups.names(applied.groupName))
        assertTrue(applied.hidden)
        assertEquals(local.readChapterIndex, applied.readChapterIndex)
        assertEquals(local.readCharOffset, applied.readCharOffset)
        assertEquals(local.readAt, applied.readAt)
    }

    @Test
    fun `同步期间本地移出一个组，写回时不恢复该组且仍可更新进度`() {
        val remote = saved.copy(groupName = groups, hidden = true, updatedAt = 20, readChapterIndex = 11, readAt = 60)
        val merged = BackupMerger.merge(backup("local", saved), backup("remote", remote)).changedBooks.single()
        val edited = local.copy(groupName = ShelfGroups.edit(groups, mapOf("收藏" to false)), updatedAt = 30)
        val applied = applySyncedBook(edited, merged).entity
        assertEquals(listOf(legacy, "书库 / 连载"), ShelfGroups.names(applied.groupName))
        assertFalse(applied.hidden)
        assertEquals(remote.readChapterIndex, applied.readChapterIndex)
        assertEquals(remote.readAt, applied.readAt)
    }

    private fun backup(device: String, book: BackupBook) =
        BackupPayload(deviceId = device, exportedAt = 100, books = listOf(book))
}
