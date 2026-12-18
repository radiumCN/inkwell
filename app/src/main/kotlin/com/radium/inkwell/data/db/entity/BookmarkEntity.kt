package com.radium.inkwell.data.db.entity

import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.PrimaryKey
import java.util.UUID

/**
 * 本机书签。位置使用章内原文偏移，选段为 `[charOffset, endOffset)`，页书签两端相等。
 * 网络书的目录可能重排，也可能多章共用一个地址，所以同时保留地址、章名和原序号。
 */
@Entity(
    tableName = "bookmark",
    indices = [
        Index(value = ["bookId", "createdAt"]),
        Index(
            value = ["bookId", "chapterIndex", "chapterUrl", "charOffset", "endOffset"],
            name = "index_bookmark_anchor",
            unique = true,
        ),
    ],
)
data class BookmarkEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val bookId: String,
    val chapterIndex: Int,
    val chapterUrl: String,
    val chapterTitle: String,
    val charOffset: Int,
    val endOffset: Int,
    val excerpt: String,
    val createdAt: Long = System.currentTimeMillis(),
)
