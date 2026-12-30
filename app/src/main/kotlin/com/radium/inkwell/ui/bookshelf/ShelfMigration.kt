package com.radium.inkwell.ui.bookshelf

import android.net.Uri
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.data.repo.LegadoShelfImporter
import com.radium.inkwell.data.repo.ShelfImportPreview
import com.radium.inkwell.data.repo.ShelfImportSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal sealed interface MigrationState {
    data class Loading(val label: String) : MigrationState
    data class Preview(
        val plan: ShelfImportPreview,
        val selected: Set<Int> = plan.items.indices.filterTo(hashSetOf()) {
            plan.items[it].selectable && !plan.items[it].restore
        },
        val error: String? = null,
    ) : MigrationState
    data class Importing(val completed: Int, val total: Int) : MigrationState
    data class Done(val result: ShelfImportSummary) : MigrationState
    data class Error(val message: String) : MigrationState
}

/** 预览与选择随书架 ViewModel 保留，关闭面板后释放备份和来源规则。 */
internal class ShelfMigration(
    private val scope: CoroutineScope,
    private val importer: LegadoShelfImporter,
    private val importing: MutableStateFlow<Boolean>,
) {
    private val current = MutableStateFlow<MigrationState?>(null)
    val state = current.asStateFlow()
    private var job: Job? = null
    private var migrationId = 0

    fun close() {
        if (current.value is MigrationState.Importing) return
        job?.cancel()
        current.value = null
    }

    fun stop() {
        if (current.value !is MigrationState.Importing) return
        job?.cancel()
        current.value = MigrationState.Error("已停止迁移。已加入书架的书会保留，重新导入可以继续合并。")
    }

    private fun prepare(stage: String, label: String, fallback: String, load: suspend () -> MigrationState.Preview) {
        val previous = current.value as? MigrationState.Preview
        job?.cancel()
        if (stage == "read") migrationId = DiagnosticTrace.nextId()
        val trace = DiagnosticTrace("bookshelf.migration.preview", stage, migrationId)
        current.value = MigrationState.Loading(label)
        job = scope.launch {
            try {
                current.value = trace.record {
                    load().also {
                        trace["items"] = it.plan.items.size
                        trace["selected"] = it.selected.size
                        trace["sources"] = it.plan.rules.size
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // JSON、文件路径与规则可能含敏感内容，不向界面转发底层异常。
                current.value = previous?.copy(error = fallback) ?: MigrationState.Error(
                    if (e is IllegalArgumentException && e.javaClass == IllegalArgumentException::class.java)
                        e.message?.take(100) ?: fallback else fallback,
                )
            }
        }
    }

    fun open(uri: Uri) = prepare("read", "正在读取书架…", "无法读取，请选择「阅读」导出的 ZIP 备份") {
        MigrationState.Preview(importer.preview(uri))
    }

    fun folder(uri: Uri) {
        val preview = current.value as? MigrationState.Preview ?: return
        prepare("folder", "正在匹配本地文件…", "无法读取文件夹，请重新选择") {
            val updated = importer.matchFolder(preview.plan, uri)
            val selected = updated.items.indices.filterTo(hashSetOf()) {
                val item = updated.items[it]
                val old = preview.plan.items[it]
                when {
                    !item.selectable -> false
                    item.restore -> it in preview.selected && old.status == item.status && old.existingId == item.existingId
                    else -> it in preview.selected || !old.selectable
                }
            }
            MigrationState.Preview(updated, selected)
        }
    }

    fun includeSources(enabled: Boolean) {
        val preview = current.value as? MigrationState.Preview ?: return
        if (enabled) prepare("sources", "正在检查来源…", "无法读取来源，仍可只迁移书架") {
            preview.copy(plan = importer.withSources(preview.plan), error = null)
        } else current.value = preview.copy(plan = preview.plan.copy(includeSources = false, rules = emptyMap()))
    }

    fun toggle(index: Int) {
        val preview = current.value as? MigrationState.Preview ?: return
        if (!preview.plan.items[index].selectable) return
        current.value = preview.copy(selected = if (index in preview.selected) preview.selected - index else preview.selected + index)
    }

    fun selectAll(select: Boolean) {
        val preview = current.value as? MigrationState.Preview ?: return
        val items = preview.plan.items
        val selected = if (select) items.indices.filterTo(hashSetOf()) { items[it].selectable } else emptySet()
        current.value = preview.copy(selected = selected)
    }

    fun confirm() {
        val preview = current.value as? MigrationState.Preview ?: return
        if (preview.selected.isEmpty() || !importing.compareAndSet(false, true)) {
            DiagnosticTrace("bookshelf.migration.end", "check", migrationId).apply {
                outcome = if (preview.selected.isEmpty()) "empty" else "busy"
                finish()
            }
            return
        }
        current.value = MigrationState.Importing(0, preview.selected.size)
        job = scope.launch {
            try {
                val result = importer.import(preview.plan, preview.selected, migrationId) {
                    current.update { state ->
                        if (state is MigrationState.Importing) state.copy(completed = it) else state
                    }
                }
                current.value = MigrationState.Done(result)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                current.value = MigrationState.Error("迁移中断，请检查存储空间和文件授权后重试。已有进度会保留。")
            } finally {
                importing.value = false
            }
        }
    }
}
