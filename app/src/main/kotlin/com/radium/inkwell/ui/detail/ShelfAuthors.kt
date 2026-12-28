package com.radium.inkwell.ui.detail

import com.radium.inkwell.ui.search.normalizeSearchAuthor

internal data class ShelfAuthor(val name: String, val books: Int) {
    val key = normalizeSearchAuthor(name)
}

internal data class AuthorSuggestions(val query: String, val authors: List<ShelfAuthor>)

/** 用实际显示名归组和回填，归一化只用于检索，避免把笔名里的空格、间隔号改掉。 */
internal class ShelfAuthors(names: List<String>) {
    private val byName = names.asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .groupingBy { it }
        .eachCount()
        .mapValues { (name, count) -> ShelfAuthor(name, count) }

    private val popular = byName.values.sortedWith(compareByDescending<ShelfAuthor> { it.books }.thenBy { it.name })

    fun suggest(query: String, recent: List<String>): AuthorSuggestions {
        // 最近记录可能对应已经隐藏或移出书架的作者。只能按完整姓名回查可见书架。
        if (query.isEmpty()) return AuthorSuggestions(query, recent.mapNotNull(byName::get))
        val keyword = normalizeSearchAuthor(query)
        if (keyword.isEmpty()) return AuthorSuggestions(query, emptyList())
        // 同档按作品数排序。把最可能的候选排到首屏，也保留所有包含该字的笔名。
        val matches = popular.filter { keyword in it.key }.sortedBy {
            when {
                it.key == keyword -> 0
                it.key.startsWith(keyword) -> 1
                else -> 2
            }
        }
        return AuthorSuggestions(query, matches)
    }
}
