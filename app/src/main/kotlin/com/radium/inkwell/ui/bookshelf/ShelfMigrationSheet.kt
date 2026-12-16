package com.radium.inkwell.ui.bookshelf

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.data.repo.ShelfImportItem
import com.radium.inkwell.data.repo.ShelfImportStatus
import com.radium.inkwell.data.repo.ShelfImportSummary
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LoadingState
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupPosition
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.pageScroll
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ShelfMigrationSheet(state: MigrationState, migration: ShelfMigration, pickFolder: () -> Unit) {
    val running = state is MigrationState.Importing
    AppBottomSheet(
        title = "从「阅读」迁移",
        onDismissRequest = migration::close,
        allowDismiss = !running,
        startAction = if (!running) {
            { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } }
        } else {
            null
        },
    ) {
        when (state) {
            is MigrationState.Loading -> LoadingState(Modifier.heightIn(max = Dimens.sheetListMaxHeight), label = state.label)
            is MigrationState.Preview -> ShelfPreview(state, migration, pickFolder)
            is MigrationState.Importing -> {
                SettingFootnote("正在迁移 ${state.completed} / ${state.total} 本")
                AppTextButton("停止迁移", onClick = migration::stop, modifier = Modifier.fillMaxWidth())
            }
            is MigrationState.Done -> {
                SettingFootnote(state.result.description())
                PrimaryButton("完成", onClick = { dismiss() }, modifier = Modifier.footer())
            }
            is MigrationState.Error -> {
                SettingFootnote(state.message)
                PrimaryButton("知道了", onClick = { dismiss() }, modifier = Modifier.footer())
            }
        }
    }
}

@Composable
private fun Modifier.footer() = fillMaxWidth().padding(horizontal = cardMargin(), vertical = Dimens.gapM)

@Composable
private fun ShelfPreview(state: MigrationState.Preview, migration: ShelfMigration, pickFolder: () -> Unit) {
    val plan = state.plan
    val items = plan.items
    val local = remember(items) { items.count { it.book.isLocal } }
    val available = remember(items) { items.count { it.selectable } }
    val missing = remember(plan) { items.count { it.needsSource && it.book.origin !in plan.rules } }
    val duplicates = remember(items) { items.count { it.existingId != null && it.selectable && !it.restore } }
    val showFolder = remember(items) { items.any { it.canMatchFile } }
    val showSources = plan.backup.hasSources && (missing > 0 || plan.includeSources)
    val settings = (if (showFolder) 1 else 0) + (if (showSources) 1 else 0)
    val summary = remember(plan) {
        buildList {
            add("本地 $local 本")
            add("网络 ${items.size - local} 本")
            add("${items.asSequence().flatMap { it.book.groups }.distinct().count()} 个分组")
            if (duplicates > 0) add("已有 $duplicates 本")
            val skipped = plan.backup.skippedCount + plan.backup.books.size - items.size
            if (skipped > 0) add("已过滤 $skipped 条重复或不支持的记录")
        }.joinToString(" · ")
    }
    Column(Modifier.fillMaxWidth()) {
        CardViewport(
            modifier = Modifier.weight(1f, fill = false).padding(top = Dimens.gapS).heightIn(max = Dimens.sheetListMaxHeight),
            clipBottom = true,
        ) {
            LazyColumn(modifier = Modifier.pageScroll(), overscrollEffect = null) {
                item {
                    SettingFootnote(summary)
                    if (settings > 0) SettingGroup {
                        if (showFolder) SettingRow(
                            title = "选择小说文件夹",
                            subtitle = plan.folder?.let {
                                "「${it.folderName}」匹配 ${items.count { row -> row.file != null }} 本" +
                                    if (it.truncated) "，扫描未完成，可改选子目录" else ""
                            } ?: "从原文件夹匹配本地书，找不到文件的书将跳过",
                            onClick = pickFolder, position = groupPosition(0, settings),
                        )
                        if (showSources) SwitchRow(
                            title = "导入所需来源",
                            subtitle = if (plan.includeSources) "匹配到 ${plan.rules.size} 个新来源，保留已有规则"
                            else "来源可能包含脚本，仅在信任这份备份时开启",
                            checked = plan.includeSources,
                            onCheckedChange = migration::includeSources, position = groupPosition(settings - 1, settings),
                        )
                    }
                    state.error?.let { SettingFootnote(it) }
                    if (missing > 0) SettingFootnote("有 $missing 本未匹配来源，加入书架后可在阅读页点「换源」。")
                    if (plan.backup.missingGroupCount > 0) SettingFootnote("有 ${plan.backup.missingGroupCount} 本缺少部分分组信息。")
                    if (duplicates > 0) SettingFootnote("已有书会合并分组，保留现有阅读进度。")
                    Row(
                        Modifier.fillMaxWidth().padding(start = cardMargin() + Dimens.listHorizontal, end = cardMargin()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("已选 ${state.selected.size} / $available 本", Modifier.weight(1f), style = MiuixTheme.textStyles.footnote1)
                        if (available > 0) {
                            val all = state.selected.size == available
                            AppTextButton(if (all) "全不选" else "全选", onClick = { migration.selectAll(!all) })
                        }
                    }
                }
                itemsIndexed(items) { index, item ->
                    val selected = index in state.selected
                    val matched = item.book.origin in plan.rules
                    ContentListItem(
                        checked = selected,
                        onCheckedChange = { migration.toggle(index) },
                        enabled = item.selectable,
                        colors = ContentListDefaults.plainColors(),
                        modifier = Modifier.groupedCardItem(index, items.size),
                        supportingContent = {
                            Text(item.description(matched), style = ContentListDefaults.supportingStyle, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        },
                        trailingContent = {
                            if (item.selectable) Checkbox(
                                state = ToggleableState(selected), onClick = null, modifier = Modifier.clearAndSetSemantics {},
                            )
                        },
                    ) {
                        Text(item.book.title, style = ContentListDefaults.titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        PrimaryButton(
            text = if (state.selected.isEmpty()) "迁移到书架" else "迁移 ${state.selected.size} 本",
            onClick = migration::confirm, enabled = state.selected.isNotEmpty(), modifier = Modifier.footer(),
        )
    }
}

internal fun ShelfImportItem.description(matched: Boolean) = buildList {
    add(when {
        status == ShelfImportStatus.FILE_CONFLICT -> "多本书匹配同一文件，跳过"
        conflict -> "无法唯一匹配，跳过"
        status == ShelfImportStatus.REMOVED -> "已移出，勾选后重新加入"
        status == ShelfImportStatus.DELETED -> "已删除，勾选后重新加入"
        status == ShelfImportStatus.TRIAL -> "试读记录，勾选后加入书架"
        book.isLocal && (canMatchFile || existingId == null) -> file?.name ?: "缺少原文件"
        existingId != null -> "已有书籍"
        needsSource && !matched -> "待换源"
        matched -> "将添加来源"
        else -> "已匹配来源"
    })
    book.author.takeIf { it.isNotBlank() }?.let { add(it) }
    if (!book.isLocal) add(book.originName.ifBlank { book.origin })
    if (book.groups.isNotEmpty()) add(book.groups.joinToString("、"))
}.joinToString(" · ") + (book.chapterTitle?.let { "\n读到 $it" } ?: "")

internal fun ShelfImportSummary.description() = buildString {
    append("新增 $added 本，合并 $merged 本，跳过 $skipped 条。")
    if (sources > 0) append("新增 $sources 个来源。")
    if (missing > 0) append("其中 $missing 本缺少来源，请在阅读页点「换源」。")
    if (failed.isNotEmpty()) {
        append("\n${failed.size} 本迁移失败，请检查文件或重新导入。\n")
        append(failed.take(3).joinToString("、") { it.take(24) })
    }
}
