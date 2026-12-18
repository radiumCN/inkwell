package com.radium.inkwell.ui.bookshelf

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.groupedCardItem
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 单本与多选共用：默认仅移出；勾选删除本地文件或彻底删除（含阅读记录）必须二次确认。 */
@Composable
internal fun RemoveFromShelfDialog(
    books: List<BookEntity>,
    onDismiss: () -> Unit,
    onRemove: (clearFiles: Boolean, deleteCompletely: Boolean) -> Unit,
) {
    if (books.isEmpty()) return
    val ids = books.map { it.id }
    var clearFiles by remember(ids) { mutableStateOf(false) }
    var deleteCompletely by remember(ids) { mutableStateOf(false) }
    var confirmStep by remember(ids) { mutableStateOf(false) }
    val hasLocal = books.any { it.type != BookType.NET }
    val hasNet = books.any { it.type == BookType.NET }
    val target = if (books.size == 1) "《${books.first().displayTitle}》" else "选中的 ${books.size} 本书"

    if (confirmStep) {
        if (deleteCompletely) {
            AppAlertDialog(
                onDismissRequest = onDismiss,
                title = "彻底删除$target？",
                text = "将删除${if (hasLocal) "应用内的本地书籍文件、" else ""}${if (hasNet) "章节缓存、" else ""}目录、书签与阅读进度，操作无法恢复。\n历史阅读时长统计会保留；云端同步也会一并删除，后续可随时导入同名修订版。",
                confirmText = "彻底删除",
                dismissText = "返回",
                onDismiss = { confirmStep = false },
                closeOnConfirm = true,
                onConfirm = { onRemove(true, true) },
            )
        } else {
            AppAlertDialog(
                onDismissRequest = onDismiss,
                title = "删除本地文件？",
                text = "将移出$target，并删除应用内的本地书籍文件${if (hasNet) "、清除网络章节缓存" else ""}。文件删除后无法恢复，阅读记录会保留。",
                confirmText = "删除文件并移出",
                dismissText = "返回",
                onDismiss = { confirmStep = false },
                closeOnConfirm = true,
                onConfirm = { onRemove(true, false) },
            )
        }
    } else {
        val needsSecondConfirm = deleteCompletely || (clearFiles && hasLocal)
        AppAlertDialog(
            onDismissRequest = onDismiss,
            title = "移出书架",
            text = "将$target 移出书架？\n" + if (hasLocal) {
                "默认保留本地文件与阅读记录，可按需清理。"
            } else {
                "默认保留阅读记录，重新加入后可继续阅读。移出后不再追更。"
            },
            confirmText = if (needsSecondConfirm) "下一步" else "移出",
            closeOnConfirm = !needsSecondConfirm,
            onConfirm = {
                if (needsSecondConfirm) confirmStep = true else onRemove(clearFiles, false)
            },
        ) {
            Column {
                ContentListItem(
                    modifier = Modifier.groupedCardItem(0, 2),
                    checked = clearFiles,
                    onCheckedChange = { checked ->
                        clearFiles = checked
                        if (!checked) deleteCompletely = false
                    },
                    colors = ContentListDefaults.plainColors(),
                    supportingContent = {
                        Text(
                            when {
                                hasLocal && hasNet -> "删除应用内复制的电子书并清除章节缓存"
                                hasLocal -> "删除应用内复制的电子书与缓存章节"
                                else -> "清除本机已下载的正文缓存"
                            },
                            style = ContentListDefaults.supportingStyle,
                        )
                    },
                    trailingContent = {
                        Checkbox(
                            state = ToggleableState(clearFiles),
                            onClick = null,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    },
                ) {
                    Text(
                        when {
                            hasLocal && hasNet -> "同时删除本地文件并清除章节缓存"
                            hasLocal -> "同时删除本地文件"
                            else -> "同时清除已缓存章节"
                        },
                        style = ContentListDefaults.titleStyle,
                    )
                }
                ContentListItem(
                    modifier = Modifier.groupedCardItem(1, 2),
                    checked = deleteCompletely,
                    onCheckedChange = { checked ->
                        deleteCompletely = checked
                        if (checked) clearFiles = true
                    },
                    colors = ContentListDefaults.plainColors(),
                    supportingContent = {
                        Text(
                            "一并清除阅读进度、目录与书签，阅读时长统计保留",
                            style = ContentListDefaults.supportingStyle,
                        )
                    },
                    trailingContent = {
                        Checkbox(
                            state = ToggleableState(deleteCompletely),
                            onClick = null,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    },
                ) {
                    Text(
                        "同时清除阅读记录（彻底删除）",
                        style = ContentListDefaults.titleStyle,
                        color = if (deleteCompletely) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceContainer,
                    )
                }
            }
        }
    }
}
