package com.radium.inkwell.ui.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.radium.inkwell.data.repo.CoverCandidate
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.BookCover
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.CompactTextField
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.sheetBottomInset
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun BookCoverEditorSheet(
    state: CoverEditorState,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    onStop: () -> Unit,
    onSelect: (CoverCandidate) -> Unit,
    onPickLocal: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    var askDiscard by remember { mutableStateOf(false) }
    val hasSelection = state.selected != null
    AppBottomSheet(
        title = "更换封面",
        padNavigationBar = false,
        allowDismiss = !state.busy && !hasSelection,
        onDismissRequest = onDismiss,
        startAction = {
            AppIconButton(
                onClick = { if (hasSelection) askDiscard = true else dismiss() },
                enabled = !state.busy,
            ) {
                Icon(AppIcons.Close, contentDescription = "关闭")
            }
        },
        endAction = {
            AppIconButton(onClick = onSave, enabled = hasSelection && !state.busy) {
                if (state.saving) AppLoadingIndicator(size = Dimens.buttonSpinner)
                else Icon(AppIcons.Ok, contentDescription = "保存封面")
            }
        },
    ) {
        LaunchedEffect(state.saved) {
            if (state.saved) dismiss()
        }
        NavigationBackHandler(
            state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
            isBackEnabled = hasSelection && !state.busy,
            onBackCompleted = { askDiscard = true },
        )
        CoverEditorContent(state, onQuery, onSearch, onStop, onSelect, onPickLocal)
        if (askDiscard) {
            AppAlertDialog(
                onDismissRequest = { askDiscard = false },
                title = "放弃更换封面？",
                text = "所选封面尚未保存。",
                confirmText = "放弃",
                dismissText = "继续编辑",
                closeOnConfirm = true,
                onConfirm = {
                    askDiscard = false
                    dismiss()
                },
            )
        }
    }
}

@Composable
private fun CoverEditorContent(
    state: CoverEditorState,
    onQuery: (String) -> Unit,
    onSearch: () -> Unit,
    onStop: () -> Unit,
    onSelect: (CoverCandidate) -> Unit,
    onPickLocal: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val search = {
        keyboard?.hide()
        onSearch()
    }
    val status = state.error ?: when {
        state.searching -> if (state.sourceCount == 0) "正在读取来源…"
            else "正在搜索 ${state.sourcesDone} / ${state.sourceCount} 个来源"
        !state.searched -> "从其他已启用的来源搜索封面"
        state.sourceCount == 0 -> "没有其他启用且支持搜索的来源"
        state.results.isEmpty() -> "暂无可选封面，可修改书名后重试"
        else -> "找到 ${state.results.size} 张封面"
    }
    val selectedSource = (state.selected as? CoverSelection.Source)?.candidate
    Column(Modifier.fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Dimens.gapM),
        ) {
            LocalCoverRow(
                cover = state.selected as? CoverSelection.Local,
                enabled = !state.busy,
                onPick = {
                    keyboard?.hide()
                    onPickLocal()
                },
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = cardMargin()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
            ) {
                CompactTextField(
                    value = state.query,
                    onValueChange = onQuery,
                    placeholder = "输入书名",
                    modifier = Modifier.weight(1f),
                    onDone = search,
                    readOnly = state.searching || state.busy,
                )
                AppTextButton(
                    text = if (state.searching) "停止" else "搜索",
                    onClick = if (state.searching) onStop else search,
                    enabled = !state.busy && state.query.isNotBlank(),
                )
            }
            Text(
                status,
                Modifier.padding(
                    start = cardMargin(),
                    end = cardMargin(),
                    bottom = if (state.results.isNotEmpty()) Dimens.gapM else 0.dp,
                ),
                style = MiuixTheme.textStyles.footnote1,
                color = if (state.error == null) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.error,
            )
        }
        if (state.results.isEmpty()) {
            Spacer(Modifier.height(sheetBottomInset() + Dimens.gapM))
        } else {
            CardViewport(Modifier.weight(1f, fill = false)) {
                LazyColumn(
                    Modifier.fillMaxWidth().heightIn(max = Dimens.sheetListMaxHeight).pageScroll(),
                    contentPadding = PaddingValues(bottom = sheetBottomInset() + Dimens.gapM),
                    overscrollEffect = null,
                ) {
                    itemsIndexed(state.results, key = { _, candidate -> candidate.url }) { index, candidate ->
                        ContentListItem(
                            selected = selectedSource == candidate,
                            onClick = { onSelect(candidate) },
                            enabled = !state.busy,
                            modifier = Modifier.groupedCardItem(index, state.results.size),
                            leadingContent = {
                                BookCover(
                                    title = candidate.title,
                                    coverModel = candidate.url,
                                    modifier = Modifier.size(Dimens.coverThumbWidth, Dimens.coverThumbHeight),
                                    contentDescription = null,
                                )
                            },
                            supportingContent = {
                                Text(
                                    listOfNotNull(candidate.sourceName, candidate.author?.takeIf { it.isNotBlank() }).joinToString(" · "),
                                    style = ContentListDefaults.supportingStyle,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                        ) {
                            Text(candidate.title, style = ContentListDefaults.titleStyle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalCoverRow(cover: CoverSelection.Local?, enabled: Boolean, onPick: () -> Unit) {
    val supportingContent: (@Composable () -> Unit)? = if (cover != null) {
        { Text("重新选择", style = ContentListDefaults.supportingStyle) }
    } else null
    ContentListItem(
        onClick = onPick,
        enabled = enabled,
        modifier = Modifier.groupedCardItem(0, 1),
        contentPadding = if (cover == null) ContentListDefaults.DefaultPadding else ContentListDefaults.MediaPadding,
        leadingContent = {
            if (cover == null) {
                Icon(AppIcons.Folder, contentDescription = null, modifier = Modifier.size(Dimens.iconMd))
            } else {
                BookCover(
                    title = cover.displayName,
                    coverModel = cover.uri,
                    modifier = Modifier.size(Dimens.coverThumbWidth, Dimens.coverThumbHeight),
                    contentDescription = null,
                )
            }
        },
        supportingContent = supportingContent,
        trailingContent = { Icon(AppIcons.ArrowRight, contentDescription = null) },
    ) {
        Text(
            cover?.displayName ?: "选择本地图片",
            style = ContentListDefaults.titleStyle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
