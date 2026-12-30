package com.radium.inkwell.ui.tags

import com.radium.inkwell.util.DiagnosticTrace
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.core.model.PortableBookAssignment
import com.radium.inkwell.core.model.PortableBookTagRef
import com.radium.inkwell.core.model.PortableTagBundle
import com.radium.inkwell.core.model.PortableTagGroup
import com.radium.inkwell.core.model.TagPortableCodec
import com.radium.inkwell.core.model.TagPortableFormatException
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.TagImportPreview
import com.radium.inkwell.data.repo.TagRepository
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.components.writeExportFile
import com.radium.inkwell.util.readImportText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class TagManageViewModel(
    private val context: Context,
    private val bookRepo: BookRepository,
    private val tagRepo: TagRepository,
) : ViewModel() {

    val messages = MessageBus()

    private val _exportFile = MutableSharedFlow<File>(extraBufferCapacity = 1)
    val exportFile: SharedFlow<File> = _exportFile.asSharedFlow()

    private val _importPreview = MutableStateFlow<TagImportPreview?>(null)
    val importPreview: StateFlow<TagImportPreview?> = _importPreview.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    val snapshot: StateFlow<VisibleTagSnapshot> = combine(
        bookRepo.books,
        tagRepo.groups,
        tagRepo.tags,
        tagRepo.bookTags,
    ) { books, groups, tags, bookTags ->
        // Strictly hide hidden-only tags in Tag Management to preserve hidden-shelf privacy.
        buildVisibleTagSnapshot(
            allBooks = books,
            groups = groups,
            tags = tags,
            bookTags = bookTags,
            showHidden = false,
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VisibleTagSnapshot.EMPTY)

    init {
        viewModelScope.launch {
            snapshot.collect { snap ->
                val liveIds = snap.visibleTagIds
                _selected.update { sel ->
                    if (sel.isEmpty() || liveIds.containsAll(sel)) sel
                    else sel.filterTo(LinkedHashSet()) { it in liveIds }
                }
            }
        }
    }

    fun setQuery(q: String) {
        _query.value = q
    }

    fun toggleSelect(tagId: String) {
        _selected.update { if (tagId in it) it - tagId else it + tagId }
    }

    fun startSelection(tagId: String) {
        _selected.value = setOf(tagId)
    }

    fun selectAll(visibleIds: Collection<String>) {
        _selected.value = visibleIds.toSet()
    }

    fun clearSelection() {
        _selected.value = emptySet()
    }

    fun createGroup(name: String, onResult: (String?) -> Unit) =
        saveName("已新建标签组「${name.trim()}」", onResult) { tagRepo.createGroup(name) }

    fun renameGroup(groupId: String, newName: String, onResult: (String?) -> Unit) =
        saveName("已重命名标签组", onResult) { tagRepo.renameGroup(groupId, newName) }

    fun renameTag(tagId: String, newName: String, onResult: (String?) -> Unit) =
        saveName("已重命名标签", onResult) { tagRepo.renameTag(tagId, newName) }

    /** 失败原因在仍然打开的输入框下展示，成功后才让弹窗退场。 */
    private fun saveName(success: String, onResult: (String?) -> Unit, save: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                save()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                onResult(e.message ?: "保存失败，请重试")
                return@launch
            }
            onResult(null)
            messages.emit(success)
        }
    }

    fun moveGroup(groupId: String, delta: Int) {
        val explicit = snapshot.value.allSections.filterNot { it.isUngrouped }.map { it.id }
        val index = explicit.indexOf(groupId)
        val target = index + delta
        if (index < 0 || target !in explicit.indices) return
        val reordered = explicit.toMutableList()
        reordered.add(target, reordered.removeAt(index))
        viewModelScope.launch {
            try {
                tagRepo.reorderGroups(reordered)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "调整顺序失败")
            }
        }
    }

    fun deleteGroup(groupId: String, confirmedTagIds: Set<String> = emptySet()) {
        viewModelScope.launch {
            try {
                tagRepo.deleteGroup(groupId, confirmedTagIds)
                messages.emit(if (confirmedTagIds.isNotEmpty()) "已删除标签组及选定标签" else "已删除标签组，组内标签已移至未分组")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "删除标签组失败")
            }
        }
    }

    fun reorderTags(groupId: String, orderedTagIds: List<String>) {
        if (orderedTagIds.size < 2) return
        viewModelScope.launch {
            try {
                tagRepo.reorderTags(groupId, orderedTagIds)
                messages.emit("已更新组内排序")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "调整组内顺序失败")
            }
        }
    }

    fun createTag(name: String, groupId: String, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                tagRepo.createTag(name, groupId)
                onSuccess()
                messages.emit("已新建标签「${name.trim()}」")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "新建标签失败")
            }
        }
    }

    fun moveTags(tagIds: Collection<String>, targetGroupId: String, clearSelectionAfter: Boolean = false) {
        if (tagIds.isEmpty()) return
        viewModelScope.launch {
            try {
                tagRepo.moveTags(tagIds, targetGroupId)
                if (clearSelectionAfter) clearSelection()
                val targetName = snapshot.value.groupNameById[targetGroupId] ?: UNGROUPED_TAG_GROUP_NAME
                messages.emit("已将 ${tagIds.size} 个标签移至「$targetName」")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "移动标签失败")
            }
        }
    }

    fun deleteTags(tagIds: Collection<String>, clearSelectionAfter: Boolean = false) {
        if (tagIds.isEmpty()) return
        viewModelScope.launch {
            try {
                tagRepo.deleteTags(tagIds)
                if (clearSelectionAfter) clearSelection()
                messages.emit("已删除 ${tagIds.size} 个标签")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "删除标签失败")
            }
        }
    }

    fun mergeTags(
        sourceTagIds: Collection<String>,
        targetTagId: String,
        targetTagName: String,
        clearSelectionAfter: Boolean = false,
    ) {
        val sources = sourceTagIds.distinct().filter { it != targetTagId }
        if (sources.isEmpty()) return
        viewModelScope.launch {
            try {
                val trace = DiagnosticTrace("tags.merge", "apply")
                trace["requested"] = sources.size
                trace.record {
                    val merged = tagRepo.mergeTags(sources, targetTagId)
                    trace["merged"] = merged
                    if (merged < sources.size) trace.outcome = if (merged == 0) "missing" else "partial"
                }
                if (clearSelectionAfter) clearSelection()
                messages.emit("已将 ${sources.size} 个标签合并至「$targetTagName」")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "合并标签失败")
            }
        }
    }

    // ---- 便携导出 / 导入（明文 JSON，严格隔离隐藏书） ----

    fun exportTags(includeBookAssignments: Boolean) {
        viewModelScope.launch {
            val trace = DiagnosticTrace("tags.export", "prepare")
            trace["include_books"] = includeBookAssignments
            try {
                val snap = snapshot.value
                if (snap.allSections.isEmpty()) {
                    trace.outcome = "empty"
                    messages.emit("还没有可导出的标签")
                    return@launch
                }
                val groups = snap.allSections
                    .filterNot { it.isUngrouped }
                    .mapIndexed { idx, sec ->
                        PortableTagGroup(
                            name = sec.name,
                            sortOrder = idx,
                            tags = sec.tags.map { it.name },
                        )
                    }
                val ungrouped = snap.allSections
                    .firstOrNull { it.isUngrouped }
                    ?.tags
                    ?.map { it.name }
                    .orEmpty()
                val assignments = if (includeBookAssignments) {
                    val visibleBooks = visibleShelfBooks()
                    visibleBooks.mapNotNull { book ->
                        val bookTags = snap.bookVisibleTags[book.id].orEmpty()
                        if (bookTags.isEmpty()) return@mapNotNull null
                        PortableBookAssignment(
                            title = book.displayTitle,
                            author = book.displayAuthor,
                            tags = bookTags.map { tag ->
                                PortableBookTagRef(
                                    group = if (tag.groupId.isEmpty()) "" else tag.groupName,
                                    name = tag.name,
                                )
                            },
                        )
                    }
                } else {
                    emptyList()
                }
                val bundle = PortableTagBundle(
                    exportedAt = System.currentTimeMillis(),
                    groups = groups,
                    ungroupedTags = ungrouped,
                    bookAssignments = assignments,
                )
                trace["groups"] = groups.size
                trace["assignments"] = assignments.size
                trace.stage = "encode"
                val text = withContext(Dispatchers.Default) { TagPortableCodec.encode(bundle) }
                trace.stage = "write"
                val file = writeExportFile(context, "inkwell-tags.json", text)
                _exportFile.emit(file)
            } catch (e: CancellationException) {
                trace.outcome = "cancelled"
                throw e
            } catch (e: Exception) {
                trace.fail(e)
                messages.emit("导出失败：${e.message?.take(60) ?: "未知错误"}")
            } finally {
                trace.finish()
            }
        }
    }

    private var previewTraceId = 0

    fun importFromFile(uri: Uri) = readImport("file") {
        withContext(Dispatchers.IO) {
            context.contentResolver.openInputStream(uri)?.use { it.readImportText(MAX_IMPORT_BYTES) }
                ?: error("无法读取文件")
        }
    }

    fun importFromClipboard() = readImport("clipboard") {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    }

    private fun readImport(origin: String, read: suspend () -> String?) {
        viewModelScope.launch {
            val trace = DiagnosticTrace("tags.import.preview", "read")
            trace["origin"] = origin
            try {
                val raw = read()
                if (origin == "clipboard" && raw.isNullOrBlank()) {
                    trace.outcome = "empty"
                    messages.emit("剪贴板是空的")
                    return@launch
                }
                trace.stage = "decode"
                val bundle = withContext(Dispatchers.Default) { TagPortableCodec.decode(raw.orEmpty()) }
                trace.stage = "match"
                val preview = tagRepo.previewPortableImport(bundle, visibleShelfBooks())
                trace["matched"] = preview.matchedBookCount
                trace["unmatched"] = preview.unmatchedBookCount
                trace["new_tags"] = preview.newTagCount
                previewTraceId = trace.id
                _importPreview.value = preview
            } catch (e: CancellationException) {
                trace.outcome = "cancelled"
                throw e
            } catch (e: TagPortableFormatException) {
                trace.fail("format")
                messages.emit(e.message ?: if (origin == "file") "标签文件格式无效" else "剪贴板内容不是有效的标签 JSON")
            } catch (e: Exception) {
                trace.fail(e)
                val action = if (origin == "file") "读取" else "解析"
                messages.emit("${action}失败：${e.message?.take(60) ?: "未知错误"}")
            } finally {
                trace.finish()
            }
        }
    }

    fun dismissImportPreview() {
        _importPreview.value = null
    }

    fun confirmImport() {
        val preview = _importPreview.value ?: return
        val trace = DiagnosticTrace("tags.import.result", "apply", previewTraceId)
        _importPreview.value = null
        viewModelScope.launch {
            try {
                val result = trace.record {
                    tagRepo.importPortable(preview.bundle, visibleShelfBooks()).also {
                        trace["groups"] = it.addedGroups
                        trace["tags"] = it.addedTags
                        trace["edges"] = it.addedEdges
                        trace["linked"] = it.linkedBooks
                        trace["unmatched"] = it.unmatchedBooks
                        if (it.unmatchedBooks > 0) trace.outcome = "partial"
                    }
                }
                val parts = buildList {
                    if (result.addedGroups > 0) add("新增 ${result.addedGroups} 个分组")
                    if (result.addedTags > 0) add("新增 ${result.addedTags} 个标签")
                    if (result.addedEdges > 0) add("关联 ${result.linkedBooks} 本书")
                }
                messages.emit(
                    if (parts.isEmpty()) "这些标签和关联都已经有了"
                    else "导入完成：${parts.joinToString("，")}",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit("导入失败：${e.message?.take(60) ?: "未知错误"}")
            }
        }
    }

    private suspend fun visibleShelfBooks(): List<BookEntity> =
        bookRepo.books.first().filter { it.inShelf && !it.deleted && !it.hidden }

    private companion object {
        const val MAX_IMPORT_BYTES = 8 shl 20
    }
}
