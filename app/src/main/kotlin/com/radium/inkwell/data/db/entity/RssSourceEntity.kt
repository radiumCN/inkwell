package com.radium.inkwell.data.db.entity

import androidx.room3.Entity
import androidx.room3.PrimaryKey

/** 兼容旧版数据库，保留用户导入的订阅规则。新版不再访问此表。 */
@Entity(tableName = "rss_source")
data class RssSourceEntity(
    /** 源地址 */
    @PrimaryKey val id: String,
    val name: String,
    val icon: String = "",
    val groupName: String = "",
    val enabled: Boolean = true,
    val sortOrder: Int = 0,
    /** 完整规则 JSON */
    val json: String,
    /** 旧版导入时保留的 Legado 原文 */
    val sourceJson: String = "",
    val converterVersion: Int = 0,
    val updatedAt: Long = 0,
    /** 软删除墓碑，语义见 [BookEntity.deleted] */
    val deleted: Boolean = false,
)
