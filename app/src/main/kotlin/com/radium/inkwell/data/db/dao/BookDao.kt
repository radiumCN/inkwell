package com.radium.inkwell.data.db.dao

import androidx.room3.Dao
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.Update
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.StatsBook
import kotlinx.coroutines.flow.Flow

data class CacheBook(val id: String, val readChapterIndex: Int)

@Dao
interface BookDao {
    @Query("SELECT id, readChapterIndex FROM book WHERE deleted = 0 AND type = :type")
    suspend fun cacheBooks(type: Int): List<CacheBook>

    /** 「最近阅读」= 进度挪动过或打开过，取较晚者（见 [BookEntity.openedAt]） */
    @Query("SELECT * FROM book WHERE deleted = 0 AND inShelf = 1 ORDER BY MAX(readAt, openedAt) DESC, addedAt DESC")
    fun observeAll(): Flow<List<BookEntity>>

    /** 作者补全只需显示名。直接排除隐藏书，避免最近使用、作品数泄露隐藏区。 */
    @Query("SELECT COALESCE(customAuthor, author) FROM book WHERE deleted = 0 AND inShelf = 1 AND hidden = 0")
    fun observeVisibleAuthors(): Flow<List<String>>

    /**
     * 最近在读、**没藏起来**的那一本：设置页概览卡、阅读记录「今天」卡拿它的封面铺底。
     * 隐藏的书不算 —— 这两页一个字都不提隐藏区，藏起来的那本的封面铺在页面最显眼的位置，等于把它说出来。
     * 从没打开过的书（readAt 与 openedAt 都是 0）也不算「在读」。
     */
    @Query(
        "SELECT * FROM book WHERE deleted = 0 AND inShelf = 1 AND hidden = 0 AND MAX(readAt, openedAt) > 0 " +
            "ORDER BY MAX(readAt, openedAt) DESC LIMIT 1",
    )
    fun observeLatestRead(): Flow<BookEntity?>

    @Query("SELECT * FROM book WHERE id = :id")
    suspend fun getById(id: String): BookEntity?

    @Query("SELECT localPath FROM book WHERE type = ${BookType.LOCAL_SERIES} AND inShelf = 1 AND deleted = 0 AND localPath IS NOT NULL")
    suspend fun localSeriesPaths(): List<String>

    @Query("SELECT DISTINCT sourceId FROM book WHERE sourceId IS NOT NULL")
    suspend fun referencedSourceIds(): List<String>

    /** 清除规则生成的目录地址，已删除但以后可能恢复的书也需要重新解析。 */
    @Query("UPDATE book SET tocUrl = NULL WHERE sourceId = :sourceId AND tocUrl IS NOT NULL")
    suspend fun invalidateTocForSource(sourceId: String)

    @Query("SELECT * FROM book WHERE id = :id")
    fun observeById(id: String): Flow<BookEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(book: BookEntity)

    @Update
    suspend fun update(book: BookEntity)

    @Query("UPDATE book SET customTitle = NULLIF(:name, title) WHERE id = :id AND deleted = 0")
    suspend fun rename(id: String, name: String?): Int

    @Query(
        "UPDATE book SET customTitle = NULLIF(:customTitle, title), " +
            "customAuthor = NULLIF(:customAuthor, author), " +
            "updatedAt = :now WHERE id = :id AND deleted = 0",
    )
    suspend fun updateBookInfo(id: String, customTitle: String?, customAuthor: String?, now: Long): Int

    @Query("UPDATE book SET rating = :rating, updatedAt = :now WHERE id = :id AND deleted = 0")
    suspend fun setRating(id: String, rating: Int, now: Long): Int

    /**
     * 软删除：打标记而不是删行，并**同时更新 updatedAt** —— 合并靠它做 LWW 裁决，
     * 不更新的话远端那份旧副本会比墓碑还"新"，删除又被覆盖回来。
     */
    @Query(
        "UPDATE book SET deleted = 1, inShelf = 0, removedFromShelf = 0, newChapterCount = 0, " +
            "readChapterIndex = 0, readCharOffset = 0, readAt = 0, openedAt = 0, " +
            "nativeChapterUrl = NULL, nativeTextHash = NULL, pendingChapterTitle = NULL, " +
            "updatedAt = :now, localPath = NULL, coverPath = NULL, customCoverPath = NULL, " +
            "customTitle = NULL, customAuthor = NULL, rating = 0 WHERE id = :id",
    )
    suspend fun softDelete(id: String, now: Long)

    @Query("UPDATE book SET inShelf = 0, removedFromShelf = 1, newChapterCount = 0, updatedAt = :now WHERE id = :id AND deleted = 0")
    suspend fun removeFromShelf(id: String, now: Long)

    /** 真删，只给「导入失败回滚」用：那行从没成功存在过，留墓碑会同步出一条凭空的删除 */
    @Query("DELETE FROM book WHERE id = :id")
    suspend fun hardDelete(id: String)

    /** 有几行指向这个本机文件。导入回滚前用它确认「事务其实已经提交了」，见 BookRepository.rollbackImport */
    @Query("SELECT COUNT(*) FROM book WHERE localPath = :path")
    suspend fun countByLocalPath(path: String): Int

    /**
     * 写进度；**位置没变就不动 readAt**。同步按 readAt 裁决进度，打开书时首屏、退出时 flush 都会来写一次 ——
     * 一律盖新时间戳的话，还没同步的旧设备开一下书就拿旧位置赢过别的设备。
     * SQLite 的 SET 里各表达式读的都是更新前的行，CASE 比较的是旧位置。
     * 删除后忽略旧阅读器的迟到写入。重新试读时会重新建目录，此时允许记录新进度。
     * readAt 也是写入顺序栅栏：阅读页退出时的旧协程即使晚于新页面恢复，也只能影响更旧的行。
     * 调用方用 [ProgressWriteOrder] 生成单调时间戳，所以同一毫秒内也不会出现并列版本。
     */
    @Query(
        """
        UPDATE book SET
            readAt = CASE WHEN readChapterIndex != :chapterIndex OR readCharOffset != :charOffset
                THEN :readAt ELSE readAt END,
            nativeChapterUrl = CASE WHEN readChapterIndex != :chapterIndex OR readCharOffset != :charOffset
                THEN NULL ELSE nativeChapterUrl END,
            nativeTextHash = CASE WHEN readChapterIndex != :chapterIndex OR readCharOffset != :charOffset
                THEN NULL ELSE nativeTextHash END,
            readChapterIndex = :chapterIndex,
            readCharOffset = :charOffset
        WHERE id = :id
          AND (:expectedLocalPath IS NULL OR localPath = :expectedLocalPath)
          AND :readAt > readAt
          AND (deleted = 0 OR EXISTS (SELECT 1 FROM chapter WHERE bookId = :id))
        """,
    )
    suspend fun updateProgress(id: String, chapterIndex: Int, charOffset: Int, readAt: Long, expectedLocalPath: String? = null): Int

    /** 含墓碑，**只给 WebDAV 备份用** —— 合并要靠 deleted 行表达「这本书被删过」。
     *  面向用户的书架查询需排除墓碑及未上架条目，否则删掉的书会以「已在书架」的身份复活。 */
    @Query("SELECT * FROM book")
    suspend fun getAll(): List<BookEntity>

    /** 不含墓碑、不含试读未上架。与 [observeAll] 同一套过滤，供本地书备份枚举在架文件 */
    @Query("SELECT * FROM book WHERE deleted = 0 AND inShelf = 1")
    suspend fun getAllVisible(): List<BookEntity>

    /** 迁移需要识别同一网络书的保留行，用户确认重新加入前不改动它。 */
    @Query("SELECT * FROM book WHERE type = ${BookType.NET} OR (deleted = 0 AND inShelf = 1)")
    suspend fun getShelfImportCandidates(): List<BookEntity>

    @Query(FIND_SHELF_BOOK_ID_SQL)
    suspend fun findShelfBookId(title: String, author: String, includeHidden: Boolean, whitespace: String): String?

    /** 导入 TXT 可额外取出作者缺失的同名候选，须在仓库中以原文件哈希复核。 */
    @Query(FIND_LOCAL_BOOKS_SQL)
    suspend fun findLocalBooks(
        title: String, author: String, includeRemoved: Boolean, whitespace: String, includeTxt: Boolean = false,
    ): List<BookEntity>

    /** 榜单只需这几列；保留墓碑书的名称，隐藏状态变化也会实时重算。 */
    @Query("SELECT id, COALESCE(customTitle, title) AS title, COALESCE(customAuthor, author) AS author, hidden FROM book ORDER BY id")
    fun observeStatsBooks(): Flow<List<StatsBook>>

    /**
     * 分组、隐藏都是要跨设备同步的元数据，合并按 updatedAt 做 LWW —— 必须同时盖时间戳。
     * 不盖的话改动永远同步不出去，别的设备一追更（刷新了 updatedAt）还会把它改回来：
     * 隐藏的书自己冒回书架、分组掉回原样。
     */
    @Query("UPDATE book SET groupName = :group, updatedAt = :now WHERE id = :id")
    suspend fun setGroup(id: String, group: String, now: Long)

    @Query("UPDATE book SET hidden = :hidden, updatedAt = :now WHERE id = :id")
    suspend fun setHidden(id: String, hidden: Boolean, now: Long)

    /** 打开这本书 = 你已经知道它更新了，红点清零；顺带记下打开时间给书架排序 */
    @Query("UPDATE book SET newChapterCount = 0, openedAt = :now WHERE id = :id AND (deleted = 0 OR EXISTS (SELECT 1 FROM chapter WHERE bookId = :id))")
    suspend fun markOpened(id: String, now: Long)

    /** 书架的远端占位没有本机目录和书签，才允许随同步切换对应的文件版本。 */
    @Query("""SELECT NOT EXISTS(SELECT 1 FROM chapter WHERE bookId = :id)
        AND NOT EXISTS(SELECT 1 FROM bookmark WHERE bookId = :id)""")
    suspend fun hasNoChaptersOrBookmarks(id: String): Boolean

    /** 自动映射阅读进度时只改文件版本时间，仍需触发书架同步。 */
    @Query("SELECT MAX(COALESCE(MAX(updatedAt), 0), COALESCE(MAX(readAt), 0), COALESCE(MAX(localFileUpdatedAt), 0)) FROM book")
    suspend fun lastChangeAt(): Long
}

/** 共享给真实 SQLite 回归，保证 SQL trim 与 Kotlin 的查重键一致。 */
internal const val FIND_LOCAL_BOOKS_SQL = """SELECT * FROM book WHERE deleted = 0 AND type != 3
        AND (inShelf = 1 OR (:includeRemoved AND removedFromShelf = 1))
        AND trim(title, :whitespace) = :title
        AND (trim(author, :whitespace) = :author OR
            (:includeTxt AND type = ${BookType.LOCAL_TXT} AND (:author = '' OR trim(author, :whitespace) = '')))"""

internal const val FIND_SHELF_BOOK_ID_SQL = """SELECT id FROM book WHERE deleted = 0 AND inShelf = 1
        AND (:includeHidden OR hidden = 0)
        AND trim(title, :whitespace) = :title AND trim(author, :whitespace) = :author LIMIT 1"""
