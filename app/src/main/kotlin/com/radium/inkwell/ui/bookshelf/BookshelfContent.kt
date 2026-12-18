package com.radium.inkwell.ui.bookshelf

import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.ShelfGroups

/** 首屏用同一份书架数据决定筛选栏、书籍位置和继续阅读卡。 */
internal data class BookshelfContent(
    val allBooks: List<BookEntity>,
    val books: List<BookEntity>,
    val groups: List<String>,
    val group: String?,
    val allHidden: Boolean,
    val continuingBook: BookEntity?,
) {
    val booksBelowContinueCard = if (continuingBook == null) books else books.filter { it.id != continuingBook.id }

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
): BookshelfContent {
    val accessible = if (showHidden) allBooks else allBooks.filterNot { it.hidden }
    val groups = accessible.asSequence()
        .flatMap { ShelfGroups.names(it.groupName) }
        .distinct()
        .sorted()
        .toList()
    // 分组删除或收起隐藏区后也在同一帧回到「全部」，避免中间露出一个空分组。
    val activeGroup = group?.takeIf { it == BookshelfViewModel.UNGROUPED || it in groups }
    val currentVisible = if (activeGroup == null) accessible else accessible.filter { it.inBookshelfGroup(activeGroup) }
    // 返回动画期间只保留快照中仍然属于当前筛选范围的书。正常的数据更新留到动画结束后一次性提交。
    val visible = if (frozen == null) {
        currentVisible
    } else {
        val currentIds = currentVisible.asSequence().map { it.id }.toHashSet()
        frozen.books.filter { it.id in currentIds }
    }
    val ordered = visible
    return BookshelfContent(
        allBooks = allBooks,
        books = ordered,
        groups = groups,
        group = activeGroup,
        allHidden = allBooks.isNotEmpty() && accessible.isEmpty(),
        // 冻结期间沿用快照中的卡片身份，避免顶部卡片和网格同时换位。
        continuingBook = if (activeGroup == null) {
            if (frozen == null) ordered.firstOrNull { it.lastActiveAt() > 0L }
            else frozen.continuingBookId?.let { id -> ordered.firstOrNull { it.id == id } }
        } else null,
    )
}

internal fun BookEntity.inBookshelfGroup(group: String?): Boolean = when (group) {
    null -> true
    BookshelfViewModel.UNGROUPED -> groupName.isBlank()
    else -> group in ShelfGroups.names(groupName)
}
