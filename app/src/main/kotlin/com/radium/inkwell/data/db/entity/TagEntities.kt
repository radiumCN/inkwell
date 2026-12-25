package com.radium.inkwell.data.db.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.radium.inkwell.core.model.TagGroupMeta
import com.radium.inkwell.core.model.TagMeta
import com.radium.inkwell.core.model.UNGROUPED_TAG_GROUP_ID

@Entity(
    tableName = "tag_group",
    indices = [Index(value = ["deleted", "sortOrder", "name"])],
)
data class TagGroupEntity(
    @PrimaryKey val id: String,
    val name: String,
    val sortOrder: Int = 0,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
) {
    fun toMeta(): TagGroupMeta = TagGroupMeta(id = id, name = name, sortOrder = sortOrder)
}

@Entity(
    tableName = "tag",
    indices = [Index(value = ["deleted", "groupId", "sortOrder", "name"])],
)
data class TagEntity(
    @PrimaryKey val id: String,
    val groupId: String = UNGROUPED_TAG_GROUP_ID,
    val name: String,
    val sortOrder: Int = 0,
    val updatedAt: Long = 0L,
    val deleted: Boolean = false,
) {
    fun toMeta(effectiveGroupId: String = groupId): TagMeta =
        TagMeta(id = id, groupId = effectiveGroupId, name = name, sortOrder = sortOrder)
}

@Entity(
    tableName = "book_tag",
    primaryKeys = ["bookId", "tagId"],
    indices = [
        Index(value = ["tagId", "deleted", "bookId"]),
        Index(value = ["bookId", "deleted"]),
    ],
)
data class BookTagEntity(
    val bookId: String,
    val tagId: String,
    val deleted: Boolean = false,
    val updatedAt: Long = 0L,
)
