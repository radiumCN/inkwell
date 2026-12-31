package com.radium.inkwell.ui.search

import com.radium.inkwell.data.db.entity.BookEntity

internal data class ShelfSearchResults(val keyword: String, val books: List<BookEntity>)

/** 只在书架有变动时归一化书名和作者，输入时直接匹配。 */
internal class ShelfSearchIndex(books: List<BookEntity>) {
    private data class Entry(
        val book: BookEntity,
        val title: String,
        val customTitle: String,
        val author: String,
        val customAuthor: String,
    ) {
        fun match(keyword: String): SearchMatch = when {
            keyword == title || keyword == customTitle -> SearchMatch.EXACT_TITLE
            keyword == author || keyword == customAuthor -> SearchMatch.EXACT_AUTHOR
            keyword in title || keyword in customTitle -> SearchMatch.PARTIAL_TITLE
            keyword in author || keyword in customAuthor -> SearchMatch.PARTIAL_AUTHOR
            else -> SearchMatch.NONE
        }
    }

    private val entries = books.mapNotNull { book ->
        if (!book.inShelf || book.deleted || book.hidden) return@mapNotNull null
        Entry(
            book = book,
            title = normalizeSearchMatch(book.title),
            customTitle = book.customTitle?.let(::normalizeSearchMatch).orEmpty(),
            author = normalizeSearchAuthor(book.author),
            customAuthor = book.customAuthor?.let(::normalizeSearchAuthor).orEmpty(),
        )
    }

    fun search(normalizedKeyword: String): List<BookEntity> {
        if (normalizedKeyword.isEmpty()) return emptyList()
        // 相同相关度保留书架的最近阅读顺序。
        return entries.mapNotNull { entry ->
            val match = entry.match(normalizedKeyword)
            if (match == SearchMatch.NONE) null else match to entry.book
        }.sortedBy { it.first }.map { it.second }
    }
}
