package com.radium.inkwell.ui.reader

import com.radium.inkwell.data.db.dao.BookmarkDao
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.render.TextSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 每次操作有独立身份，旧提示的退场和按钮不能撤销下一条。 */
internal class BookmarkNotice(
    val message: String,
    val added: BookmarkEntity? = null,
    val deleted: BookmarkEntity? = null,
)

internal class BookmarkLanding(val page: PageSpec, val selection: TextSelection?)

/** 按书观察，与正文翻页及分页缓存无关。目录换序仅改变显示和跳转用的章号。 */
internal class ReaderBookmarks(
    private val bookId: String,
    private val dao: BookmarkDao,
    private val scope: CoroutineScope,
    toc: StateFlow<List<TocItem>>,
    session: StateFlow<ReaderSessionUi>,
) {
    private val stored = dao.observeByBook(bookId).stateIn(scope, SharingStarted.Eagerly, emptyList())
    val items = combine(stored, toc, session.map { it.chapterCount }.distinctUntilChanged()) { marks, entries, count ->
        if (marks.isEmpty()) emptyList() else resolveBookmarks(marks, entries, count)
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _notice = MutableStateFlow<BookmarkNotice?>(null)
    val notice = _notice.asStateFlow()
    private val writes = Mutex()

    fun dismiss(notice: BookmarkNotice) {
        _notice.compareAndSet(notice, null)
    }

    private fun write(action: String, block: suspend (DiagnosticTrace) -> Unit) {
        scope.launch {
            val trace = DiagnosticTrace("reader.bookmark.write", action)
            trace["book"] = UsageLog.reference(bookId)
            try {
                trace.record { writes.withLock { block(trace) } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _notice.value = BookmarkNotice("书签保存失败，请重试")
            }
        }
    }

    fun add(mark: BookmarkEntity?) {
        if (mark == null) {
            _notice.value = BookmarkNotice("这里暂时无法添加书签")
            return
        }
        if (mark.bookId != bookId) return
        write("add") { trace ->
            val duplicate = items.value.firstOrNull {
                it.chapterIndex == mark.chapterIndex && it.charOffset == mark.charOffset && it.endOffset == mark.endOffset
            }
            if (duplicate != null || dao.insert(mark) == -1L) {
                trace.outcome = "duplicate"
                // 双击时保留第一次添加的撤销机会。
                val added = _notice.value?.added
                val repeated = added != null && (added.id == duplicate?.id ||
                    (added.chapterIndex == mark.chapterIndex && added.chapterUrl == mark.chapterUrl &&
                        added.charOffset == mark.charOffset && added.endOffset == mark.endOffset))
                if (!repeated) _notice.value = BookmarkNotice("已有这条书签")
            } else {
                _notice.value = BookmarkNotice("已添加书签", added = mark)
            }
        }
    }

    fun delete(mark: BookmarkEntity) {
        if (mark.bookId != bookId) return
        write("delete") { trace ->
            // 失效条目的显示章号为 -1，撤销一定要还原库里那一行。
            val original = stored.value.firstOrNull { it.id == mark.id }
            if (original == null || dao.delete(bookId, original.id) == 0) {
                trace.outcome = "missing"
            } else {
                _notice.value = BookmarkNotice("已删除书签", deleted = original)
            }
        }
    }

    fun undo(notice: BookmarkNotice) {
        if (!_notice.compareAndSet(notice, null)) return
        notice.added?.let { mark ->
            write("undo_add") { if (dao.delete(bookId, mark.id) == 0) it.outcome = "missing" }
        }
        notice.deleted?.let { mark ->
            write("undo_delete") { if (dao.insert(mark) == -1L) it.outcome = "duplicate" }
        }
    }
}
