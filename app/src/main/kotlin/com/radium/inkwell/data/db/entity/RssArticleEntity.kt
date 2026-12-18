package com.radium.inkwell.data.db.entity

import androidx.room3.Entity
import androidx.room3.Index

/** 保留旧版文章缓存和已读记录，兼容原有数据库结构。 */
@Entity(
    tableName = "rss_article",
    primaryKeys = ["feed", "articleKey"],
    indices = [Index(value = ["sourceId"], name = "idx_rss_article_source")],
)
data class RssArticleEntity(
    val feed: String,
    val articleKey: String,
    val sourceId: String,
    val title: String,
    val link: String,
    val description: String?,
    val image: String?,
    val pubDate: String?,
    val pubTime: Long,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val position: Int,
    val readAt: Long = 0,
)
