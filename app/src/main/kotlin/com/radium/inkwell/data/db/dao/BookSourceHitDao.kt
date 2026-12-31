package com.radium.inkwell.data.db.dao

import androidx.room3.Dao
import androidx.room3.Query
import com.radium.inkwell.data.db.entity.BookSourceHitEntity

@Dao
interface BookSourceHitDao {

    @Query("SELECT * FROM book_source_hit WHERE bookId = :bookId")
    suspend fun getByBook(bookId: String): List<BookSourceHitEntity>

    /** 离开阅读页后搜索仍可完成。写入和检查放在同一条 SQL，防止删书、删源后又写回孤儿行。 */
    @Query("""
        INSERT OR REPLACE INTO book_source_hit
            (bookId, sourceId, hit, bookUrl, checkedAt, queryTitle, sourceRevision, candidateJson)
        SELECT :bookId, :sourceId, :hit, :bookUrl, :checkedAt, :queryTitle, :sourceRevision, :candidateJson
        WHERE EXISTS (SELECT 1 FROM book WHERE id = :bookId AND deleted = 0 AND title = :queryTitle)
          AND EXISTS (SELECT 1 FROM book_source WHERE id = :sourceId AND deleted = 0
                      AND enabled = 1 AND updatedAt = :sourceRevision)
    """)
    suspend fun record(
        bookId: String, sourceId: String, hit: Boolean, bookUrl: String?, checkedAt: Long,
        queryTitle: String, sourceRevision: Long, candidateJson: String?,
    )

    /** 书被删掉时一起清，别在库里养孤儿行 */
    @Query("DELETE FROM book_source_hit WHERE bookId = :bookId")
    suspend fun deleteByBook(bookId: String)

    /** 书源被删/换 id 时同理 */
    @Query("DELETE FROM book_source_hit WHERE sourceId = :sourceId")
    suspend fun deleteBySource(sourceId: String)

    /** 批量删源时用；逐条走几百个源会很慢 */
    @Query("DELETE FROM book_source_hit WHERE sourceId IN (:sourceIds)")
    suspend fun deleteBySources(sourceIds: List<String>)
}
