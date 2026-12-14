package com.radium.inkwell.data.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import com.radium.inkwell.data.db.entity.BookmarkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmark WHERE bookId = :bookId ORDER BY createdAt DESC, id DESC")
    fun observeByBook(bookId: String): Flow<List<BookmarkEntity>>

    /** 重复添加或撤销删除时已在原位置重新添加，保留现有书签并返回 -1。 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(bookmark: BookmarkEntity): Long

    @Query("DELETE FROM bookmark WHERE bookId = :bookId AND id = :id")
    suspend fun delete(bookId: String, id: String): Int

    /** 仅在删除书籍时调用。书行会用 INSERT OR REPLACE 更新，不能用外键级联。 */
    @Query("DELETE FROM bookmark WHERE bookId = :bookId")
    suspend fun deleteByBook(bookId: String)
}
