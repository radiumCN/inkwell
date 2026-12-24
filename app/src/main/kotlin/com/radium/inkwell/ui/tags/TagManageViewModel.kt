package com.radium.inkwell.ui.tags

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.TagRepository
import com.radium.inkwell.ui.components.MessageBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class TagManageViewModel(
    bookRepo: BookRepository,
    private val tagRepo: TagRepository,
) : ViewModel() {

    val messages = MessageBus()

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
}
