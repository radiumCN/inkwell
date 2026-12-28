package com.radium.inkwell.ui.bookshelf

import com.radium.inkwell.core.model.BookTagFilter
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookTagEntity
import com.radium.inkwell.data.db.entity.ShelfGroups
import com.radium.inkwell.data.db.entity.TagEntity
import com.radium.inkwell.data.db.entity.TagGroupEntity
import com.radium.inkwell.ui.tags.VisibleTagSnapshot
import com.radium.inkwell.ui.tags.buildVisibleTagSnapshot

/** 首屏用同一份书架数据决定筛选栏、书籍位置和继续阅读卡。 */
internal data class BookshelfContent(
    val allBooks: List<BookEntity>,
    /** 当前书架分组内、尚未应用标签筛选时的可见书籍（供标签筛选面板实时统计匹配本数）。 */
    val booksInGroup: List<BookEntity>,
    val books: List<BookEntity>,
    val groups: List<String>,
    val group: String?,
    val tagFilter: BookTagFilter = BookTagFilter.EMPTY,
    val tagSnapshot: VisibleTagSnapshot = VisibleTagSnapshot.EMPTY,
    val allHidden: Boolean,
    val continuingBook: BookEntity?,
) {
    val booksBelowContinueCard = if (continuingBook == null) books else books.filter { it.id != continuingBook.id }
    // 在生成快照的后台线程检查一次，避免书架每次重组都遍历列表。
    val containsHiddenBooks = books.any { it.hidden }

    /** 收起隐藏区时，后台筛选的新快照和收窄的选中集合都可能还没到。 */
    fun selectedBooks(selected: Set<String>, showHidden: Boolean): List<BookEntity> =
        if (selected.isEmpty()) emptyList() else books.filter { it.id in selected && (showHidden || !it.hidden) }
}

/**
 * 阅读页返回期间保留的书架视觉快照。
 *
 * 书籍实体也要一起保留。只冻结 ID 会让阅读进度、封面或章节摘要在返回动画下方先换一遍，
 * 再和排序及「继续阅读」卡片一起重排，快速进出时会出现多个视觉状态叠在一起。
 */
internal data class ShelfVisualSnapshot(
    val books: List<BookEntity>,
    val continuingBookId: String?,
)

internal fun bookshelfContent(
    allBooks: List<BookEntity>,
    group: String?,
    showHidden: Boolean,
    frozen: ShelfVisualSnapshot?,
    tagGroups: List<TagGroupEntity> = emptyList(),
    tags: List<TagEntity> = emptyList(),
    bookTags: List<BookTagEntity> = emptyList(),
    tagFilter: BookTagFilter = BookTagFilter.EMPTY,
    sort: BookshelfSort = BookshelfSort.RECENT_READ,
    sortAscending: Boolean = false,
): BookshelfContent {
    val accessible = if (showHidden) allBooks else allBooks.filterNot { it.hidden }
    val groups = accessible.asSequence()
        .flatMap { ShelfGroups.names(it.groupName) }
        .distinct()
        .sorted()
        .toList()
    // 分组删除或收起隐藏区后也在同一帧回到「全部」，避免中间露出一个空分组。
    val activeGroup = group?.takeIf { it == BookshelfViewModel.UNGROUPED || it in groups }
    val inGroup = if (activeGroup == null) accessible else accessible.filter { it.inBookshelfGroup(activeGroup) }

    val tagSnapshot = buildVisibleTagSnapshot(
        allBooks = allBooks,
        groups = tagGroups,
        tags = tags,
        bookTags = bookTags,
        showHidden = showHidden,
    )
    // 标签删除或隐藏区收起后同一帧裁剪筛选条件，不让私密标签残留哪怕一帧。
    val activeTagFilter = tagSnapshot.pruneFilter(tagFilter)
    val currentVisible = if (!activeTagFilter.isActive) {
        inGroup
    } else {
        val matcher = activeTagFilter.compile(tagSnapshot.tagToGroup)
        inGroup.filter { book -> matcher.matches(tagSnapshot.bookTagIds[book.id].orEmpty()) }
    }

    // 继续阅读卡片始终按「最近活跃」独立选出，不随书架排序（如按书名、按作者）漂移；
    // 默认「最近阅读降序」下直接沿用数据库排序结果中的第一本在读书，与既有语义一致。
    val latestActiveBook = if (activeGroup == null && !activeTagFilter.isActive) {
        if (sort == BookshelfSort.RECENT_READ && !sortAscending) {
            currentVisible.firstOrNull { it.lastActiveAt() > 0L }
        } else {
            currentVisible
                .asSequence()
                .filter { it.lastActiveAt() > 0L }
                .maxWithOrNull(compareBy<BookEntity> { it.lastActiveAt() }.thenBy { it.addedAt })
        }
    } else {
        null
    }

    val sortedCurrent = sortBookshelf(currentVisible, sort, sortAscending)

    // 返回动画期间只保留快照中仍然属于当前筛选范围的书。正常的数据更新留到动画结束后一次性提交。
    val visible = if (frozen == null) {
        sortedCurrent
    } else {
        val currentIds = sortedCurrent.asSequence().map { it.id }.toHashSet()
        frozen.books.filter { it.id in currentIds }
    }
    val ordered = visible
    return BookshelfContent(
        allBooks = allBooks,
        booksInGroup = inGroup,
        books = ordered,
        groups = groups,
        group = activeGroup,
        tagFilter = activeTagFilter,
        tagSnapshot = tagSnapshot,
        allHidden = allBooks.isNotEmpty() && accessible.isEmpty(),
        // 冻结期间沿用快照中的卡片身份，避免顶部卡片和网格同时换位。
        continuingBook = if (activeGroup == null && !activeTagFilter.isActive) {
            if (frozen == null) latestActiveBook
            else frozen.continuingBookId?.let { id -> ordered.firstOrNull { it.id == id } }
        } else null,
    )
}

internal fun BookEntity.inBookshelfGroup(group: String?): Boolean = when (group) {
    null -> true
    BookshelfViewModel.UNGROUPED -> groupName.isBlank()
    else -> group in ShelfGroups.names(groupName)
}
