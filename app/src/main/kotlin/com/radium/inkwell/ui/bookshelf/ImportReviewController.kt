package com.radium.inkwell.ui.bookshelf

import android.net.Uri
import com.radium.inkwell.data.repo.FolderImportSummary
import com.radium.inkwell.data.repo.ImportNotice
import com.radium.inkwell.data.repo.ImportReport
import com.radium.inkwell.data.repo.ImportReview
import com.radium.inkwell.data.repo.LocalBookUpdate
import com.radium.inkwell.data.repo.LocalFolderLibrary
import com.radium.inkwell.data.repo.report
import com.radium.inkwell.ui.components.MessageBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

internal class ImportReviewController(
    private val scope: CoroutineScope,
    private val library: LocalFolderLibrary,
    private val messages: MessageBus,
    private val updates: LocalUpdateController,
    private val importing: MutableStateFlow<Boolean>,
) {
    private val _review = MutableStateFlow<ImportReview?>(null)
    val review = _review.asStateFlow()
    private val _notices = MutableSharedFlow<ImportNotice>(extraBufferCapacity = 8)
    val notices = _notices.asSharedFlow()
    private var reselectKey: String? = null
    private val pendingUpdates = mutableListOf<LocalBookUpdate>()

    // 临时授权的记录只有这个入口。受管目录始终可以从「自动扫描目录」进入。
    val latest = combine(library.recent, library.folders) { manual, folders ->
        manual ?: folders.asSequence().filter { it.failures.isNotEmpty() }.map { it.report() }
            .maxByOrNull { it.latestAttempt }
    }.flowOn(Dispatchers.Default).stateIn(scope, SharingStarted.WhileSubscribed(), null)

    fun present(result: FolderImportSummary, message: String) {
        if (result.updates.isNotEmpty()) updates.present(result.updates, message)
        val report = result.report
        if (report != null) notify(ImportNotice(result.counts, report))
        else if (result.updates.isEmpty()) messages.emit(message)
    }

    fun notify(notice: ImportNotice) {
        if (notice.report == null) {
            messages.emit(notice.message)
        } else scope.launch {
            // 同一批里有待确认的本地更新时，等更新面板关掉，提示按钮才可点。
            updates.state.first { it == null }
            _notices.emit(notice)
        }
    }

    fun open(report: ImportReport) {
        scope.launch {
            try {
                val available = library.openReport(report)
                if (available == null) messages.emit("这些文件已处理") else _review.value = available
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                messages.emit("无法读取导入明细，请稍后重试")
            }
        }
    }

    fun dismiss() {
        reselectKey = null
        _review.value = null
        if (pendingUpdates.isNotEmpty()) {
            updates.present(pendingUpdates.toList())
            pendingUpdates.clear()
        }
    }

    fun selecting(key: String) { reselectKey = key }

    fun reselected(uri: Uri?) {
        val key = reselectKey ?: return
        reselectKey = null
        if (uri != null) retry(key, uri)
    }

    fun retry(key: String? = null, replacement: Uri? = null) {
        val state = _review.value ?: return
        val keys = key?.let { listOf(it) } ?: state.retryable
        if (keys.isEmpty() || !importing.compareAndSet(false, true)) return
        scope.launch {
            try {
                val batch = library.retry(state, keys, replacement)
                _review.value = state.after(batch)
                pendingUpdates += batch.summary.updates
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _review.value = state.copy(error = e.message?.take(100) ?: "重试失败，请重新打开明细")
            } finally {
                importing.value = false
            }
        }
    }
}
