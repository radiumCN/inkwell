package com.radium.inkwell.data.db.entity

import androidx.room3.Entity
import kotlin.math.abs

@Entity(tableName = "chapter", primaryKeys = ["bookId", "index"])
data class ChapterEntity(
    val bookId: String,
    val index: Int,
    val title: String,
    /** 网络章节 URL；本地书为 null */
    val url: String? = null,
    /** 本地书：章节在缓存文本中的字节偏移 */
    val start: Long = -1,
    val end: Long = -1,
    /** 网络书正文是否已缓存到磁盘 */
    val isCached: Boolean = false,
    /**
     * 书源脚本在目录阶段存下的变量（JSON）。Legado 里目录规则用 @put/java.put 存参数，
     * 正文规则再用 @get 取 —— 不落库这条链路就是断的。
     */
    val variable: String = "",
)

/** 同一 URL 可能挂在多章。优先保留目录里的标题和变量，再按原序号就近匹配。 */
internal fun ChapterEntity.closestWithSameUrl(chapters: List<ChapterEntity>, nearIndex: Int): ChapterEntity? {
    if (url == null) return null
    return chapters.asSequence().filter { it.url == url }.minWithOrNull(
        compareBy<ChapterEntity> { it.title != title || it.variable != variable }
            .thenBy { abs(it.index - nearIndex) },
    )
}

/**
 * 阅读页盯目录用的投影：[ChapterEntity] 去掉书 id 和本地书的字节偏移。
 * 留下的够两件事 —— 目录面板（序号、标题、缓存标记），和判断目录结构变没变（地址、标题、变量，同 sameReadingToc）。
 * 每次少建几千个书 id 字符串；目录结构真变了才按 [ChapterEntity] 整行再读（见 ReaderViewModel.observeToc）。
 */
data class TocRow(
    val index: Int,
    val title: String,
    val url: String?,
    val variable: String,
    val isCached: Boolean,
)

/** 书籍详情目录只展示章名、阅读位置和缓存数量。 */
data class DetailChapter(val index: Int, val title: String, val isCached: Boolean)
