package com.radium.inkwell.data.db.entity

import androidx.room3.ColumnInfo
import androidx.room3.Entity
import androidx.room3.PrimaryKey

object BookType {
    const val LOCAL_TXT = 0
    const val LOCAL_EPUB = 1
    const val LOCAL_MOBI = 2
    const val NET = 3
    const val LOCAL_SERIES = 4
}

@Entity(tableName = "book")
data class BookEntity(
    @PrimaryKey val id: String,
    val type: Int,
    val title: String,
    val author: String = "",
    /**
     * 封面。同一列对两类书是两种东西：本地书存**本机绝对路径**（`filesDir/covers/xx.img`），
     * 网络书存**远程 URL** —— Coil 两种都吃，所以 UI 侧不用分。
     *
     * 但凡跨设备就必须分：WebDAV 只带得走后者，前者换台机器就是条死路径
     * （封面文件本身不上传）。见 `BackupBook.coverUrl`。
     */
    val coverPath: String? = null,
    val intro: String? = null,
    /** 本地书：应用私有目录内的副本路径 */
    val localPath: String? = null,
    /** 用于校验缺失后选回的本地原文件。旧书可为空。 */
    val localFileHash: String? = null,
    /** 网络书：当前书源与地址（换源时更新） */
    val sourceId: String? = null,
    val bookUrl: String? = null,
    val tocUrl: String? = null,
    val latestChapterTitle: String? = null,
    val totalChapters: Int = 0,
    /** 阅读进度：真身为 (章节索引, 章内字符偏移) */
    val readChapterIndex: Int = 0,
    val readCharOffset: Int = 0,
    /**
     * 进度**真的挪动过**的时间戳，WebDAV 同步冲突裁决用。
     *
     * 只在章或章内偏移变了时才更新（见 BookDao.updateProgress）：打开书、原地退出也盖新时间戳的话，
     * 一台还没同步的旧设备只要开一下书，就拿旧位置赢过另一台设备的真实进度、扩散到所有设备。
     */
    val readAt: Long = 0,
    /**
     * 最近一次打开的时间，**只在本机**用于书架「最近阅读」排序，不进备份。
     *
     * 和 [readAt] 分开存，正是因为上面那条：readAt 不再随「打开」刷新，书架却仍该把刚打开的书排到前面。
     */
    val openedAt: Long = 0,
    val addedAt: Long,
    val updatedAt: Long,
    /** 书源脚本在详情阶段存下的变量（JSON）；见 ChapterEntity.variable */
    val variable: String = "",
    /** 书架分组，读写使用 [ShelfGroups]，空串表示未分组 */
    val groupName: String = "",
    /**
     * 从书架隐藏。**不是删除** —— 书、进度、缓存都还在，只是列表里不显示。
     * 想看回来：长按书架顶栏的「书架」标题展开隐藏区（刻意做成暗号，菜单里平时看不到）。
     */
    val hidden: Boolean = false,
    /**
     * 上次刷新目录时**新增了几章**，且你还没打开过这本书。书架上的红点读的就是它。
     *
     * 不能用「totalChapters - readChapterIndex」当红点 —— 那是"还有多少没读完"，
     * 对几乎每本书都成立，红点会永远亮着，等于没有红点。红点要回答的是
     * 「**自从我上次看过之后，它更新了吗**」，这是两件事。
     *
     * 打开这本书就清零（打开 = 已知晓），刷新时累加。
     */
    val newChapterCount: Int = 0,
    /**
     * 软删除墓碑。删除不真的删行，只打标记 —— 否则「删过」这件事在多设备同步里
     * 无从表达：本地行没了，远端还在，合并就把它当成「别的设备新加的」补回来。
     *
     * 打标记时**必须同时更新 updatedAt** —— 合并靠它做 LWW 裁决。
     * 所有面向用户的查询都要过滤掉 deleted = 1。
     */
    val deleted: Boolean = false,
    /**
     * 是否在书架上。阅读器要靠书行+目录才能翻页，所以从预览「直接读」也必须先落库；
     * 但那不是用户点了「加入书架」。false = 试读：书架列表不显示，退出阅读再问要不要留下。
     *
     * 默认 true：老数据、导入、显式加架都是真正在架上的书。只有预览直读会写成 false。
     */
    val inShelf: Boolean = true,
    /** 用户主动移出书架，保留文件、目录与进度；与从未加入的试读区分，参与同步。 */
    val removedFromShelf: Boolean = false,
    /** 同步进度仍待本地定位。空串表示同步记录未附带章节 URL。 */
    val nativeChapterUrl: String? = null,
    val nativeTextHash: String? = null,
    /** 用户选择并保存的本机封面。和从原文件或来源自动获取的封面分开。 */
    val customCoverPath: String? = null,
    /** 本机显示书名。导入匹配、净化规则及换源仍使用 title。 */
    val customTitle: String? = null,
    /** 自定义显示作者（含 TXT 启发式提取结果）。导入查重、原文件校验与换源仍使用 author。 */
    val customAuthor: String? = null,
    /** 个人评分：0 表示未评分，1..10 对应 0.5..5.0 星（步进 0.5 星）。 */
    val rating: Int = 0,
    /** 迁入书架时还没有目录。第一次取回目录时用原章名对齐位置，随后清空。 */
    val pendingChapterTitle: String? = null,
    /** 只记录用户更换本地文件的时间。编辑标签和继续阅读都不能让旧版重新成为云端新版。 */
    @ColumnInfo(defaultValue = "0")
    val localFileUpdatedAt: Long = 0,
) {
    val displayTitle: String get() = customTitle ?: title
    val displayAuthor: String get() = customAuthor ?: author
    val displayCoverPath: String? get() = customCoverPath ?: coverPath
}

internal fun formatBookRating(rating: Int): String {
    val clamped = rating.coerceIn(0, 10)
    if (clamped == 0) return ""
    val whole = clamped / 2
    val half = if (clamped % 2 == 1) 5 else 0
    return "$whole.$half"
}

internal fun BookEntity.hasSameReadingSource(other: BookEntity): Boolean =
    type == other.type && localPath == other.localPath && sourceId == other.sourceId && bookUrl == other.bookUrl

/** 阅读统计的轻量书目；不读取文件路径、封面、简介与阅读进度。 */
data class StatsBook(val id: String, val title: String, val author: String, val hidden: Boolean)
