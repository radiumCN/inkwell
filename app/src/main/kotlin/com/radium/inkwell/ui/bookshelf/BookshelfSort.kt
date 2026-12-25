package com.radium.inkwell.ui.bookshelf

import com.radium.inkwell.data.db.entity.BookEntity
import java.text.Collator
import java.util.Locale

/**
 * 书架排序方式。存在 [com.radium.inkwell.data.prefs.AppPrefs]，同步进 WebDAV 备份。
 */
enum class BookshelfSort(
    val label: String,
    val shortLabel: String,
    val defaultAscending: Boolean,
    val descHint: String,
    val ascHint: String,
) {
    RECENT_READ("最近阅读", "最近阅读", false, "刚读过在前", "最早读过在前"),
    RECENT_ADDED("最近加入", "加入时间", false, "最新加入在前", "最早加入在前"),
    RECENT_UPDATE("最近更新", "最近更新", false, "有新章与刚更新在前", "较早更新在前"),
    TITLE("书名", "书名", true, "按书名倒序 Z–A", "按书名正序 A–Z"),
    AUTHOR("作者", "作者", true, "按作者倒序 Z–A", "按作者正序 A–Z"),
    PROGRESS("阅读进度", "进度", false, "读得越多越前", "读得越少越前"),
    RATING("我的评分", "评分", false, "高分在前", "低分在前");

    fun directionHint(ascending: Boolean): String = if (ascending) ascHint else descHint
}

/**
 * 按指定排序方式重排书架列表。在后台线程（[BookshelfViewModel.content] 的 Default 调度）调用。
 *
 * - 空作者、未评分、未读进度在任意方向下都沉到末尾，避免一大排空白书把有值的书挤出首屏；
 * - 书名与作者使用中文 [Collator] 按拼音顺序排序，同值时回退到「最近阅读 → 最近加入 → id」保持稳定。
 */
internal fun sortBookshelf(
    books: List<BookEntity>,
    sort: BookshelfSort,
    ascending: Boolean,
): List<BookEntity> {
    if (books.size <= 1) return books
    val tieBreak = compareByDescending<BookEntity> { it.lastActiveAt() }
        .thenByDescending { it.addedAt }
        .thenBy { it.id }

    // 默认「最近阅读降序」与 BookDao.observeAll() 的 ORDER BY 完全一致，直接复用原序避免无效重排
    if (sort == BookshelfSort.RECENT_READ && !ascending) {
        return books
    }

    val collator by lazy { Collator.getInstance(Locale.CHINA) }

    val primary = Comparator<BookEntity> { a, b ->
        when (sort) {
            BookshelfSort.RECENT_READ -> {
                val cmp = a.lastActiveAt().compareTo(b.lastActiveAt())
                if (ascending) cmp else -cmp
            }
            BookshelfSort.RECENT_ADDED -> {
                val cmp = a.addedAt.compareTo(b.addedAt)
                if (ascending) cmp else -cmp
            }
            BookshelfSort.RECENT_UPDATE -> {
                val aHasNew = if (a.newChapterCount > 0) 1 else 0
                val bHasNew = if (b.newChapterCount > 0) 1 else 0
                val newCmp = aHasNew.compareTo(bHasNew)
                val cmp = if (newCmp != 0) newCmp else a.updatedAt.compareTo(b.updatedAt)
                if (ascending) cmp else -cmp
            }
            BookshelfSort.TITLE -> {
                val cmp = collator.compare(a.displayTitle, b.displayTitle)
                if (ascending) cmp else -cmp
            }
            BookshelfSort.AUTHOR -> {
                val aa = a.displayAuthor.trim()
                val ba = b.displayAuthor.trim()
                when {
                    aa.isEmpty() && ba.isEmpty() -> 0
                    aa.isEmpty() -> 1
                    ba.isEmpty() -> -1
                    else -> {
                        val cmp = collator.compare(aa, ba)
                        if (ascending) cmp else -cmp
                    }
                }
            }
            BookshelfSort.PROGRESS -> {
                val ap = a.readingProgress()
                val bp = b.readingProgress()
                when {
                    ap == null && bp == null -> 0
                    ap == null -> 1
                    bp == null -> -1
                    else -> {
                        val cmp = ap.compareTo(bp)
                        if (ascending) cmp else -cmp
                    }
                }
            }
            BookshelfSort.RATING -> {
                val ar = a.rating.coerceIn(0, 10)
                val br = b.rating.coerceIn(0, 10)
                when {
                    ar == 0 && br == 0 -> 0
                    ar == 0 -> 1
                    br == 0 -> -1
                    else -> {
                        val cmp = ar.compareTo(br)
                        if (ascending) cmp else -cmp
                    }
                }
            }
        }
    }

    return books.sortedWith(primary.then(tieBreak))
}
