package com.radium.inkwell.ui.bookshelf

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.ShelfGroups
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.CompactTextField
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.pageScroll
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text

@Composable
internal fun ShelfGroupsSheet(
    books: List<BookEntity>,
    groups: List<String>,
    onDismiss: () -> Unit,
    onSave: (Map<String, Boolean>) -> Unit,
) {
    val counts = remember(books) { books.flatMap { ShelfGroups.names(it.groupName) }.groupingBy { it }.eachCount() }
    val changes = remember { mutableStateMapOf<String, Boolean>() }
    var input by remember { mutableStateOf("") }
    fun addGroup() {
        val name = input.trim()
        if (name.isNotEmpty()) changes[name] = true
        input = ""
    }
    val names = (changes.keys.filterNot { it in groups } + groups)
    AppBottomSheet(
        title = "设置分组",
        onDismissRequest = onDismiss,
        startAction = { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = cardMargin()), verticalAlignment = Alignment.CenterVertically) {
                CompactTextField(
                    input, { input = it.replace('\n', ' ').replace('\r', ' ') }, "新分组名",
                    modifier = Modifier.weight(1f), onDone = ::addGroup,
                )
                AppTextButton("添加", onClick = ::addGroup, enabled = input.isNotBlank())
            }
            SettingFootnote(if (books.size > 1) "已选 ${books.size} 本。只修改点过的分组，横线表示部分书已加入。" else "可以加入多个分组，取消全部勾选即可移出。")
            if (names.isNotEmpty()) {
                CardViewport(Modifier.weight(1f, fill = false).heightIn(max = Dimens.sheetListMaxHeight), clipBottom = true) {
                    LazyColumn(Modifier.pageScroll(), overscrollEffect = null) {
                        itemsIndexed(names, key = { _, name -> name }) { index, name ->
                            val count = counts[name] ?: 0
                            val mixed = name !in changes && count in 1 until books.size
                            val checked = changes[name] ?: (count == books.size)
                            ContentListItem(
                                checked = checked,
                                onCheckedChange = { changes[name] = it },
                                colors = ContentListDefaults.plainColors(),
                                modifier = Modifier.groupedCardItem(index, names.size),
                                trailingContent = {
                                    Checkbox(
                                        state = if (mixed) ToggleableState.Indeterminate else ToggleableState(checked),
                                        onClick = null, modifier = Modifier.clearAndSetSemantics {},
                                    )
                                },
                            ) {
                                Text(if (mixed) "$name（$count 本已加入）" else name, style = ContentListDefaults.titleStyle)
                            }
                        }
                    }
                }
            }
            PrimaryButton(
                text = "确定",
                enabled = books.isNotEmpty() && (changes.isNotEmpty() || input.isNotBlank()),
                onClick = {
                    addGroup()
                    val edits = changes.toMap()
                    dismiss { onSave(edits) }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = cardMargin(), vertical = Dimens.gapM),
            )
        }
    }
}
