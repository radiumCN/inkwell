package com.radium.inkwell.data.repo

import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.PurifyRule
import com.radium.inkwell.data.db.dao.ReplaceRuleDao
import com.radium.inkwell.data.db.entity.ReplaceRuleEntity
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ReplaceRuleSelectionTest {
    @Test
    fun `选字规则保存成功时重取与本地重排能读到所选范围`() = runBlocking {
        val dao = DelayedRuleDao()
        val repo = ReplaceRuleRepository(dao)
        try {
            withTimeout(5_000) {
                val bookSave = async(start = CoroutineStart.UNDISPATCHED) {
                    repo.createFromSelection("book-a", "鞋")
                }
                val globalSave = async(start = CoroutineStart.UNDISPATCHED) {
                    repo.createFromSelection("", "一双草鞋", "一双布鞋", matchSimplified = true)
                }
                assertFalse(bookSave.isCompleted)
                assertFalse(globalSave.isCompleted)

                val global = PurifyRule("一双草鞋", "一双布鞋", isRegex = false, matchSimplified = true)
                val reflow = async(start = CoroutineStart.UNDISPATCHED) {
                    repo.observeForBook("book-b").first { it.isNotEmpty() }
                    assertEquals(listOf(global), repo.purifyForLocalBook("乙书"))
                }
                dao.publish()
                bookSave.await()
                globalSave.await()
                assertEquals(listOf(global), repo.purifyFor(BookSourceRule("https://example.org"), "乙书"))
                assertEquals(listOf(PurifyRule("鞋", isRegex = false)), repo.purifyForBook("book-a"))
                assertEquals(emptyList(), repo.purifyForBook("book-b"))
                reflow.await()
            }
        } finally {
            dao.changes.close()
        }
    }

    @Test
    fun `保存和并发删除合并为一次通知时能结束等待`() = runBlocking {
        val dao = DelayedRuleDao()
        val repo = ReplaceRuleRepository(dao)
        try {
            withTimeout(5_000) {
                dao.publish()
                repo.observeAll().first()
                val save = async(start = CoroutineStart.UNDISPATCHED) {
                    repo.createFromSelection("", "要删除的词")
                }
                dao.softDelete(dao.getAll().single().id, 1)
                dao.publish()
                save.await()
                assertEquals(emptyList(), repo.purifyForLocalBook("甲书"))
            }
        } finally {
            dao.changes.close()
        }
    }

    /** Room 写入和观察查询可以发生在不同时间。publish 由测试控制。 */
    private class DelayedRuleDao : ReplaceRuleDao {
        private val rows = linkedMapOf<String, ReplaceRuleEntity>()
        val changes = Channel<List<ReplaceRuleEntity>>(Channel.UNLIMITED)
        suspend fun publish() = changes.send(rows.values.filterNot { it.deleted })
        override fun observeAll() = changes.receiveAsFlow()
        override suspend fun getAll() = rows.values.toList()
        override suspend fun getById(id: String) = rows[id]
        override suspend fun upsert(rule: ReplaceRuleEntity) { rows[rule.id] = rule }
        override suspend fun maxSortOrder() = rows.values.maxOfOrNull { it.sortOrder } ?: 0
        override suspend fun softDelete(id: String, now: Long) {
            rows[id]?.let { rows[id] = it.copy(deleted = true, updatedAt = now) }
        }
        override suspend fun upsertAll(rules: List<ReplaceRuleEntity>) = error("unused")
        override suspend fun softDeleteByIds(ids: List<String>, now: Long) = error("unused")
        override suspend fun softDeleteByBook(bookId: String, now: Long) = error("unused")
        override suspend fun setEnabled(id: String, enabled: Boolean, now: Long) = error("unused")
        override suspend fun setEnabledByIds(ids: List<String>, enabled: Boolean, now: Long) = error("unused")
        override suspend fun lastChangeAt(): Long = error("unused")
    }
}
