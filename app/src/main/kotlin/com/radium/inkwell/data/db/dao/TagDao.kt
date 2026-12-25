package com.radium.inkwell.data.db.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.radium.inkwell.data.db.entity.BookTagEntity
import com.radium.inkwell.data.db.entity.TagEntity
import com.radium.inkwell.data.db.entity.TagGroupEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface TagDao {
    @Query("SELECT * FROM tag_group WHERE deleted = 0 ORDER BY sortOrder ASC, name ASC, id ASC")
    fun observeGroups(): Flow<List<TagGroupEntity>>

    @Query("SELECT * FROM tag WHERE deleted = 0 ORDER BY sortOrder ASC, name ASC, id ASC")
    fun observeTags(): Flow<List<TagEntity>>

    @Query("SELECT * FROM book_tag WHERE deleted = 0")
    fun observeBookTags(): Flow<List<BookTagEntity>>

    @Query("SELECT tagId FROM book_tag WHERE bookId = :bookId AND deleted = 0")
    fun observeTagIdsForBook(bookId: String): Flow<List<String>>

    @Query("SELECT * FROM tag_group WHERE deleted = 0 ORDER BY sortOrder ASC, name ASC, id ASC")
    suspend fun getLiveGroups(): List<TagGroupEntity>

    @Query("SELECT * FROM tag WHERE deleted = 0 ORDER BY sortOrder ASC, name ASC, id ASC")
    suspend fun getLiveTags(): List<TagEntity>

    @Query("SELECT * FROM tag_group WHERE id = :id")
    suspend fun getGroupById(id: String): TagGroupEntity?

    @Query("SELECT * FROM tag WHERE id = :id")
    suspend fun getTagById(id: String): TagEntity?

    @Query("SELECT * FROM tag WHERE deleted = 0 AND groupId = :groupId ORDER BY sortOrder ASC, name ASC, id ASC")
    suspend fun getLiveTagsInGroup(groupId: String): List<TagEntity>

    @Query("SELECT * FROM tag WHERE deleted = 0 AND id IN (:ids)")
    suspend fun getLiveTagsByIds(ids: List<String>): List<TagEntity>

    @Query("SELECT * FROM book_tag WHERE deleted = 0 AND tagId IN (:tagIds)")
    suspend fun getLiveBookTagsForTagIds(tagIds: List<String>): List<BookTagEntity>

    @Query("SELECT * FROM book_tag WHERE bookId IN (:bookIds) AND tagId IN (:tagIds)")
    suspend fun getBookTags(bookIds: List<String>, tagIds: List<String>): List<BookTagEntity>

    @Query("SELECT * FROM tag_group ORDER BY id ASC")
    suspend fun getAllGroupsIncludingDeleted(): List<TagGroupEntity>

    @Query("SELECT * FROM tag ORDER BY id ASC")
    suspend fun getAllTagsIncludingDeleted(): List<TagEntity>

    @Query("SELECT * FROM book_tag ORDER BY bookId ASC, tagId ASC")
    suspend fun getAllBookTagsIncludingDeleted(): List<BookTagEntity>

    @Query(
        "SELECT MAX(ts) FROM (" +
            "SELECT COALESCE(MAX(updatedAt), 0) AS ts FROM tag_group " +
            "UNION ALL SELECT COALESCE(MAX(updatedAt), 0) AS ts FROM tag " +
            "UNION ALL SELECT COALESCE(MAX(updatedAt), 0) AS ts FROM book_tag" +
            ")",
    )
    suspend fun lastChangeAt(): Long

    @Upsert
    suspend fun upsertGroup(group: TagGroupEntity)

    @Upsert
    suspend fun upsertGroups(groups: List<TagGroupEntity>)

    @Upsert
    suspend fun upsertTag(tag: TagEntity)

    @Upsert
    suspend fun upsertTags(tags: List<TagEntity>)

    @Upsert
    suspend fun upsertBookTags(edges: List<BookTagEntity>)
}
