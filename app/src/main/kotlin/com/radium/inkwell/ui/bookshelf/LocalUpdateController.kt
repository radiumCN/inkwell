package com.radium.inkwell.ui.bookshelf

import android.net.Uri
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.LocalBookUpdate
import com.radium.inkwell.ui.components.MessageBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class LocalUpdateState(
    val items: List<LocalBookUpdate> = emptyList(),
    val busy: Boolean = false,
    val status: String = "",
    val applying: Boolean = false,
)

/** 候选只活在发起操作的页面，URI 和目录不进入导航栈。 */
internal class LocalUpdateController(
    private val scope: CoroutineScope,
    private val books: BookRepository,
    private val messages: MessageBus,
    private val onClose: () -> Unit = {},
    private val afterReplace: suspend (String) -> Unit = {},
) {
    private val current = MutableStateFlow<LocalUpdateState?>(null)
    val state = current.asStateFlow()
    private var job: Job? = null

    fun checkFiles(uris: List<Uri>, targetId: String? = null) = checkDocuments(null, uris, targetId)
    fun checkFolder(uri: Uri) = checkDocuments(uri, emptyList(), null)

    private fun checkDocuments(tree: Uri?, uris: List<Uri>, targetId: String?) {
        if (current.value?.applying == true) return
        job?.cancel()
        current.value = LocalUpdateState(busy = true, status = "正在检查本地书籍…")
        job = scope.launch {
            try {
                val scan = books.localUpdates.check(tree, uris, targetId) { done, total ->
                    withContext(Dispatchers.Main.immediate) {
                        current.value = LocalUpdateState(busy = true, status = "正在检查文件 $done / $total")
                    }
                }
                review(scan.items, buildList {
                    if (scan.truncated) add("目录较大，未检查完全部文件，请改选子目录")
                    if (scan.failed > 0) add("${scan.failed} 个文件检查失败" + scan.error?.let { "，$it" }.orEmpty())
                    if (scan.items.isEmpty() && scan.failed == 0 && !scan.truncated) {
                        add(if (targetId == null) "没有发现可更新的同名本地书" else "没有发现可替换的版本")
                    }
                }.joinToString("\n"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                current.value = LocalUpdateState(status = e.message?.take(100) ?: "无法读取所选目录")
            }
        }
    }

    fun present(items: List<LocalBookUpdate>, status: String = "") {
        if (current.value?.applying == true) return
        job?.cancel()
        job = scope.launch { review(items, status) }
    }

    /** 扫描、导入期间书架也可能因同步改变。第一次核对前不展示旧书名或摘录，移入隐藏区后立即撤下。 */
    private suspend fun review(items: List<LocalBookUpdate>, status: String) {
        if (items.isEmpty()) {
            current.value = LocalUpdateState(status = status)
            return
        }
        current.value = LocalUpdateState(busy = true, status = "正在核对书架…")
        var pending = items.distinctBy { it.key }
        val count = pending.size
        try {
            // 只在对照期间订阅。已失效的候选不重新加入，也不继续显示可能带文件名的错误详情。
            books.books.map { shelf ->
                val visible = shelf.filterNot { it.hidden || it.deleted || !it.inShelf }.associateBy { it.id }
                pending = pending.filter { item ->
                    val book = visible[item.book.id]
                    book != null && book.localPath == item.book.localPath && book.localFileHash == item.book.localFileHash
                }
                pending
            }.takeWhile { it.isNotEmpty() }.collect { available ->
                current.value = LocalUpdateState(
                    items = available,
                    status = if (available.size == count) status else "书架已变化，已跳过部分条目。",
                )
            }
            current.value = LocalUpdateState(status = "书架已变化，请重新检查。")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            current.value = LocalUpdateState(status = "暂时无法核对书架，请重新检查。")
        }
    }

    fun dismiss() {
        if (current.value?.applying == true) return
        job?.cancel()
        current.value = null
        onClose()
    }

    fun apply(selected: Map<LocalBookUpdate, Int>) {
        val state = current.value ?: return
        if (state.applying || state.busy || selected.isEmpty()) return
        val planned = selected.keys
        if (!state.items.toSet().containsAll(planned) || planned.distinctBy { it.book.id }.size != planned.size ||
            planned.distinctBy { it.uri }.size != planned.size) return
        job?.cancel()
        current.value = state.copy(applying = true, status = "正在准备替换…")
        job = scope.launch {
            val completed = mutableSetOf<String>()
            val used = mutableSetOf<Uri>()
            val errors = mutableListOf<String>()
            for ((index, entry) in selected.entries.withIndex()) {
                val item = entry.key
                current.value = state.copy(applying = true, status = "正在替换 ${index + 1} / ${selected.size}")
                try {
                    books.replaceLocalBook(item, entry.value)
                    completed += item.book.id
                    used += item.uri
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    errors += "${item.fileName} · ${e.message?.take(80) ?: "替换失败"}"
                }
            }
            val summary = "已替换 ${completed.size} 本"
            if (errors.isEmpty()) {
                current.value = null
                messages.emit(summary)
                afterReplace(completed.first())
            } else {
                val remaining = state.items.filterNot { it.book.id in completed || it.uri in used }
                review(remaining, "$summary，失败 ${errors.size} 本\n" + errors.take(3).joinToString("\n"))
            }
        }
    }
}
