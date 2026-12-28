package com.radium.inkwell.data.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Transaction
import com.radium.inkwell.data.db.entity.ChapterEntity
import com.radium.inkwell.data.db.entity.DetailChapter
import com.radium.inkwell.data.db.entity.TocRow
import kotlinx.coroutines.flow.Flow

data class CacheChapter(val index: Int, val url: String?, val isCached: Boolean)

@Dao
interface ChapterDao {
    @Query("SELECT `index`, url, isCached FROM chapter WHERE bookId = :bookId ORDER BY `index`")
    suspend fun cacheChapters(bookId: String): List<CacheChapter>

    @Query("UPDATE chapter SET isCached = :cached WHERE bookId = :bookId AND url IN (:urls)")
    suspend fun setCachedUrls(bookId: String, urls: List<String>, cached: Boolean)

    @Query("SELECT * FROM chapter WHERE bookId = :bookId ORDER BY `index`")
    suspend fun getByBook(bookId: String): List<ChapterEntity>

    /**
     * 目录的实时流。一次性的 [getByBook] 只能给出"进书那一刻"的快照，而 isCached 是
     * 边读边预取、一直在变的 —— 拿快照渲染的话，预取跑起来了目录也不会亮，
     * 用户只会以为预加载坏了。
     */
    @Query("SELECT `index`, title, isCached FROM chapter WHERE bookId = :bookId ORDER BY `index`")
    fun observeDetailChapters(bookId: String): Flow<List<DetailChapter>>

    @Query("SELECT localPath FROM book WHERE id = :bookId")
    fun observeDetailPath(bookId: String): Flow<String?>

    /** 本地目录跟随私有副本切换。订阅路径和读目录之间也可能发生替换，查询本身必须核对路径。 */
    @Query(
        "SELECT `index`, title, isCached FROM chapter WHERE bookId = :bookId " +
            "AND (SELECT localPath FROM book WHERE id = :bookId) = :path ORDER BY `index`"
    )
    suspend fun localDetailChapters(bookId: String, path: String): List<DetailChapter>

    /** 目录的轻量投影（见 [TocRow]）：阅读页每次 chapter 表有写入后读它，而不是整行 */
    @Query("SELECT `index`, title, url, variable, isCached FROM chapter WHERE bookId = :bookId ORDER BY `index`")
    suspend fun getTocRows(bookId: String): List<TocRow>

    @Query("SELECT * FROM chapter WHERE bookId = :bookId AND `index` = :index")
    suspend fun get(bookId: String, index: Int): ChapterEntity?

    @Query("SELECT * FROM chapter WHERE bookId = :bookId AND url = :url ORDER BY `index`")
    suspend fun getByUrl(bookId: String, url: String): List<ChapterEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(chapters: List<ChapterEntity>)

    @Query("UPDATE chapter SET isCached = 0 WHERE bookId = :bookId AND `index` IN (:indices)")
    suspend fun markUncachedIn(bookId: String, indices: List<Int>)

    /**
     * 一批章节标成未缓存。进书清旧缓存走这里：从前逐章 [markCachedByUrl]，清掉几百章就是几百次写事务，
     * 每次都让目录流把整本目录重查一遍，正好和首章加载抢 IO。分批是为了别撞 SQLite 的绑定参数上限。
     */
    @Transaction
    suspend fun markUncached(bookId: String, indices: List<Int>) {
        for (chunk in indices.chunked(500)) markUncachedIn(bookId, chunk)
    }

    /** 按章节 URL 标记：正文缓存本身就是按 URL 存的，同 URL 的行共用同一份缓存 */
    @Query("UPDATE chapter SET isCached = :cached WHERE bookId = :bookId AND url = :url")
    suspend fun markCachedByUrl(bookId: String, url: String, cached: Boolean)

    @Query("UPDATE chapter SET isCached = 0 WHERE bookId = :bookId")
    suspend fun markAllUncached(bookId: String)

    @Query("DELETE FROM chapter WHERE bookId = :bookId")
    suspend fun deleteByBook(bookId: String)
}
