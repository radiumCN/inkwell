package com.radium.inkwell.ui.tags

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

    fun createGroup(name: String, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                tagRepo.createGroup(name)
                onSuccess()
                messages.emit("已新建标签组「${name.trim()}」")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "新建标签组失败")
            }
        }
    }

    fun renameGroup(groupId: String, newName: String, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                tagRepo.renameGroup(groupId, newName)
                onSuccess()
                messages.emit("已重命名标签组")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "重命名失败")
            }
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

    fun deleteGroup(groupId: String, deleteTags: Boolean) {
        viewModelScope.launch {
            try {
                tagRepo.deleteGroup(groupId, deleteTags)
                messages.emit(if (deleteTags) "已删除标签组及组内标签" else "已删除标签组，组内标签已移至未分组")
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

    fun renameTag(tagId: String, newName: String, onSuccess: () -> Unit = {}) {
        viewModelScope.launch {
            try {
                tagRepo.renameTag(tagId, newName)
                onSuccess()
                messages.emit("已重命名标签")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "重命名失败")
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
        val sources = sourceTagIds.filter { it != targetTagId }
        if (sources.isEmpty()) return
        viewModelScope.launch {
            try {
                tagRepo.mergeTags(sources, targetTagId)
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
            try {
                val snap = snapshot.value
                if (snap.allSections.isEmpty()) {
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
                val text = withContext(Dispatchers.Default) { TagPortableCodec.encode(bundle) }
                val file = writeExportFile(context, "inkwell-tags.json", text)
                _exportFile.emit(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit("导出失败：${e.message?.take(60) ?: "未知错误"}")
            }
        }
    }

    fun importFromFile(uri: Uri) {
        viewModelScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { it.readImportText(MAX_IMPORT_BYTES) }
                        ?: error("无法读取文件")
                }
                prepareImport(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TagPortableFormatException) {
                messages.emit(e.message ?: "标签文件格式无效")
            } catch (e: Exception) {
                messages.emit("读取失败：${e.message?.take(60) ?: "未知错误"}")
            }
        }
    }

    fun importFromClipboard() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (text.isNullOrBlank()) {
            messages.emit("剪贴板是空的")
            return
        }
        viewModelScope.launch {
            try {
                prepareImport(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TagPortableFormatException) {
                messages.emit(e.message ?: "剪贴板内容不是有效的标签 JSON")
            } catch (e: Exception) {
                messages.emit("解析失败：${e.message?.take(60) ?: "未知错误"}")
            }
        }
    }

    private suspend fun prepareImport(raw: String) {
        val bundle = withContext(Dispatchers.Default) { TagPortableCodec.decode(raw) }
        val visibleBooks = visibleShelfBooks()
        val preview = tagRepo.previewPortableImport(bundle, visibleBooks)
        _importPreview.value = preview
    }

    fun dismissImportPreview() {
        _importPreview.value = null
    }

    fun confirmImport() {
        val preview = _importPreview.value ?: return
        _importPreview.value = null
        viewModelScope.launch {
            try {
                val result = tagRepo.importPortable(preview.bundle, visibleShelfBooks())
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
