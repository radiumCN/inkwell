package com.radium.inkwell.ui.detail

import com.radium.inkwell.core.util.htmlToPlainText
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

class BookDetailIntroTest {
    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun `缓存章节和进度变化不重复解析简介，内容更新或书籍移除时同步替换`() = runTest {
        val initial = BookEntity(
            id = "book", type = BookType.NET, title = "河岸",
            intro = "<p>简介</p>", addedAt = 1, updatedAt = 1,
        )
        val books = MutableStateFlow<BookEntity?>(initial)
        val cached = MutableStateFlow(0)
        val parsed = mutableListOf<String>()
        var state: Triple<Int?, String, Int>? = null
        val details = books.withPlainIntro {
            parsed += it
            it.htmlToPlainText()
        }
        combine(details, cached) { (book, intro), count ->
            state = Triple(book?.readChapterIndex, intro, count)
        }.launchIn(backgroundScope)
        fun expect(index: Int?, text: String, count: Int) {
            runCurrent()
            assertEquals(Triple(index, text, count), state)
        }
        expect(0, "简介", 0)
        cached.value = 1
        expect(0, "简介", 1)
        books.value = initial.copy(readChapterIndex = 3)
        expect(3, "简介", 1)
        books.value = initial.copy(intro = "<b>新简介</b>")
        expect(0, "新简介", 1)
        books.value = null
        expect(null, "", 1)
        assertEquals(listOf("<p>简介</p>", "<b>新简介</b>"), parsed)
    }
}
