package com.radium.inkwell.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.repo.netBookId
import java.io.IOException
import kotlinx.coroutines.flow.first

/**
 * 退出阅读会销毁探测任务，但重新打开同一章不应马上重跑整轮搜索。
 * 探测前就登记，覆盖退出、超时和手动接管。始终允许加载当前来源和手动换源。
 */
internal class SourceRetryHistory(private val store: DataStore<Preferences>) {
    companion object {
        val recent = stringSetPreferencesKey("recent_source_attempts")
        private const val PAUSE_MS = 10 * 60_000L
        private const val MAX_ENTRIES = 64
    }

    // 换源后书架 id 不变，必须把来源绑定算进去。不要保存书名或网址。
    private fun key(book: BookEntity, chapter: Int) =
        "${book.id}:${netBookId(book.sourceId.orEmpty(), book.bookUrl.orEmpty())}:$chapter"

    suspend fun reserve(book: BookEntity, chapter: Int, manual: Boolean = false): Boolean {
        val key = key(book, chapter)
        var allowed = false
        try {
            store.edit { prefs ->
                val now = System.currentTimeMillis()
                val active = prefs[recent].orEmpty().mapNotNull { entry ->
                    val time = entry.substringBefore(':').toLongOrNull() ?: return@mapNotNull null
                    if (now - time in 0 until PAUSE_MS) entry.substringAfter(':') to time else null
                }.toMap().toMutableMap()
                if (!manual && key in active) return@edit
                active[key] = now
                prefs[recent] = active.entries.sortedByDescending { it.value }.take(MAX_ENTRIES)
                    .mapTo(mutableSetOf()) { "${it.value}:${it.key}" }
                allowed = true
            }
        } catch (_: IOException) {
            // 无法记录时保留手动入口，避免意外换走用户刚选的来源。
            return false
        }
        return allowed
    }

    suspend fun onReadable(book: BookEntity, chapter: Int) {
        try {
            val entries = store.data.first()[recent].orEmpty()
            if (entries.isEmpty()) return
            val key = key(book, chapter)
            val match = entries.firstOrNull { it.substringAfter(':') == key } ?: return
            store.edit { prefs ->
                // 只移除读到的那条，不能抹掉另一个会话刚写入的记录。
                prefs[recent] = prefs[recent].orEmpty() - match
            }
        } catch (_: IOException) {
            // 读取已经成功，剩余记录会自行过期。
        }
    }
}
