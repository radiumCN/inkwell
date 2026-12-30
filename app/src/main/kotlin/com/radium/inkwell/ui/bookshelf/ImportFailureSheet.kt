package com.radium.inkwell.ui.bookshelf

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.data.repo.FolderBooks
import com.radium.inkwell.data.repo.FolderImportFailure
import com.radium.inkwell.data.repo.ImportDiagnostic
import com.radium.inkwell.data.repo.ImportOutcome
import com.radium.inkwell.data.repo.ImportProblem
import com.radium.inkwell.data.repo.ImportReview
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SecondaryButton
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SettingBlock
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SheetPageHeader
import com.radium.inkwell.ui.components.SheetPages
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.settingsCardColor
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ImportFailureSheet(
    state: ImportReview,
    busy: Boolean,
    onDismiss: () -> Unit,
    onRetry: (String?) -> Unit,
    onReselect: (String) -> Unit,
    onFeedback: (ImportDiagnostic?) -> Unit,
) {
    val list = rememberLazyListState()
    var detail by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state) {
        if (state.retried && state.error == null) detail = null
    }
    AppBottomSheet(onDismissRequest = onDismiss, allowDismiss = !busy) {
        SheetPages(
            page = detail, root = null, onBack = { detail = null },
            background = MiuixTheme.colorScheme.background,
            modifier = Modifier.fillMaxWidth().heightIn(max = Dimens.sheetEditorMaxHeight),
            wrapContentHeight = true,
        ) { key ->
            if (key == null) {
                val files = remember(state) { state.report.failures.keys.sortedBy { it in state.resolved } }
                val retry = state.retryable.size
                val count = state.remaining
                Column(Modifier.fillMaxWidth()) {
                    Box(Modifier.fillMaxWidth().heightIn(min = Dimens.touchTarget), contentAlignment = Alignment.Center) {
                        AppIconButton(
                            onClick = { dismiss() }, enabled = !busy, modifier = Modifier.align(Alignment.CenterStart),
                        ) { Icon(AppIcons.Close, "关闭") }
                        Text(
                            if (state.retried) "重试结果" else "导入失败明细",
                            style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = Dimens.touchTarget), textAlign = TextAlign.Center,
                        )
                    }
                    Text(
                        state.summary, style = MiuixTheme.textStyles.footnote1, textAlign = TextAlign.Center,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = cardMargin()).padding(bottom = Dimens.gapM),
                    )
                    CardViewport(Modifier.weight(1f, fill = false), clipBottom = true) {
                        LazyColumn(state = list, modifier = Modifier.pageScroll(), overscrollEffect = null) {
                            itemsIndexed(files, key = { _, id -> id }) { index, id ->
                                ImportFileRow(state, id, Modifier.groupedCardItem(index, files.size)) {
                                    if (!busy) detail = id
                                }
                            }
                        }
                    }
                    SettingFootnote(
                        state.error ?: when {
                            count == 0 && ImportOutcome.REVIEW in state.resolved.values -> "关闭后可对照并确认更新。"
                            count > retry -> "点开无法访问的文件，可在详情中重新选择。"
                            state.retried -> "已成功的文件不会重复导入。"
                            else -> "点按文件可查看原因和处理方法。"
                        },
                        modifier = Modifier.padding(top = Dimens.gapS),
                    )
                    PrimaryButton(
                        text = when {
                            count == 0 -> if (ImportOutcome.REVIEW in state.resolved.values) "确认更新" else "完成"
                            retry == 0 -> if (count == 1) "重新选择文件" else "逐个查看文件"
                            count > retry -> "重试可访问的 $retry 本"
                            state.retried -> "重试剩余 $retry 本"
                            else -> "重试失败的 $retry 本"
                        },
                        onClick = {
                            when {
                                count == 0 -> dismiss()
                                retry == 0 && count == 1 -> onReselect(files.first { it !in state.resolved })
                                retry == 0 -> detail = files.first { it !in state.resolved }
                                else -> onRetry(null)
                            }
                        },
                        loading = busy,
                        modifier = Modifier.importFooter().heightIn(min = Dimens.touchTarget),
                    )
                }
            } else {
                ImportDetail(
                    state, key, busy, onBack = { detail = null },
                    onAction = { if (state.problem(key).reselect) onReselect(key) else onRetry(key) },
                    onFeedback = { dismiss { onFeedback(state.report.failures.getValue(key).diagnostic) } },
                )
            }
        }
    }
}

@Composable
private fun Modifier.importFooter() = fillMaxWidth().padding(horizontal = cardMargin(), vertical = Dimens.gapL)

@Composable
private fun ImportFileRow(state: ImportReview, key: String, modifier: Modifier, open: () -> Unit) {
    val file = state.report.failures.getValue(key)
    val outcome = state.resolved[key]
    val label: @Composable () -> Unit = {
        Text(file.name, style = ContentListDefaults.titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    val info: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
            DirectoryLabel(state, file, compact = true)
            FileStatus(state, key, outcome)
        }
    }
    if (outcome == null) {
        ContentListItem(
            onClick = open, modifier = modifier, supportingContent = info,
            trailingContent = { Icon(AppIcons.ArrowRight, null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary) },
            content = label,
        )
    } else {
        ContentListItem(modifier = modifier, supportingContent = info, content = label)
    }
}

@Composable
private fun DirectoryLabel(state: ImportReview, file: FolderImportFailure, compact: Boolean = false) {
    val directory = FolderBooks.groupName(state.report.rootName, file.folder)
    val color = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS), verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.Folder, null, tint = color, modifier = Modifier.size(Dimens.iconSm))
        Text(
            directory.ifBlank { "手动选择文件" }, color = color, style = ContentListDefaults.overlineStyle,
            maxLines = if (compact) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FileStatus(state: ImportReview, key: String, outcome: ImportOutcome? = null) {
    val background = LocalPopupGlass.current?.hardestFloor ?: settingsCardColor()
    val tint = when (outcome) {
        null -> AppThemes.readableOn(MiuixTheme.colorScheme.error, background)
        ImportOutcome.REVIEW -> AppThemes.readableOn(MiuixTheme.colorScheme.primary, background)
        else -> AppThemes.successOn(background)
    }
    val problem = state.problem(key)
    val reason = if (problem == ImportProblem.UNKNOWN) state.report.failures[key]?.diagnostic?.reason else null
    Row(horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (outcome == null || outcome == ImportOutcome.REVIEW) AppIcons.Info else AppIcons.Ok,
            null, tint = tint, modifier = Modifier.size(Dimens.iconSm),
        )
        Text(outcome?.label ?: reason ?: problem.title, color = tint, style = ContentListDefaults.supportingStyle)
    }
}

@Composable
private fun ImportDetail(
    state: ImportReview, key: String, busy: Boolean,
    onBack: () -> Unit, onAction: () -> Unit, onFeedback: () -> Unit,
) {
    val file = state.report.failures.getValue(key)
    val diagnostic = file.diagnostic
    val problem = state.problem(key)
    val context = LocalContext.current
    val meta = buildList {
        add(diagnostic?.format ?: FolderBooks.formatOf(file.name) ?: "未知格式")
        if (file.size > 0) add(Formatter.formatShortFileSize(context, file.size))
        if (diagnostic != null) add("诊断编号 ${diagnostic.id}")
    }.joinToString(" · ")
    Column(Modifier.fillMaxWidth()) {
        SheetPageHeader("文件详情", onBack = onBack)
        CardViewport(Modifier.weight(1f, fill = false), clipBottom = true) {
            LazyColumn(modifier = Modifier.pageScroll(), overscrollEffect = null) {
                item {
                    SettingGroup {
                        SettingBlock {
                            Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
                                Text(file.name, style = ContentListDefaults.titleStyle)
                                DirectoryLabel(state, file)
                                Text(meta, style = ContentListDefaults.overlineStyle, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                            }
                        }
                    }
                }
                item {
                    SectionHeader("失败原因")
                    SettingGroup {
                        SettingBlock {
                            FileStatus(state, key)
                            Text(
                                problem.detail, style = ContentListDefaults.supportingStyle,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                            if (key in state.blocked && diagnostic != null && diagnostic.problem != problem) {
                                Text("上次导入时，${diagnostic.reason}", style = ContentListDefaults.supportingStyle)
                            }
                        }
                    }
                }
                item {
                    SectionHeader("处理方法")
                    SettingGroup {
                        SettingBlock { Text(problem.suggestion, style = ContentListDefaults.supportingStyle) }
                    }
                    state.error?.let { SettingFootnote(it, color = MiuixTheme.colorScheme.error) }
                }
            }
        }
        val action = if (problem.reselect) "重新选择文件" else "重试此文件"
        val target = Modifier.heightIn(min = Dimens.touchTarget)
        if (LocalDensity.current.fontScale > 1.2f) {
            Column(Modifier.importFooter(), verticalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
                PrimaryButton(action, onAction, modifier = target.fillMaxWidth(), loading = busy)
                SecondaryButton("反馈问题", onFeedback, modifier = target.fillMaxWidth(), enabled = !busy)
            }
        } else {
            Row(Modifier.importFooter(), horizontalArrangement = Arrangement.spacedBy(Dimens.gapM)) {
                SecondaryButton("反馈问题", onFeedback, modifier = target.weight(1f), enabled = !busy)
                PrimaryButton(action, onAction, modifier = target.weight(1f), loading = busy)
            }
        }
    }
}
