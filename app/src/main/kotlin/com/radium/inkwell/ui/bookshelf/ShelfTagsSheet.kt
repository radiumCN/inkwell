package com.radium.inkwell.ui.bookshelf

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radium.inkwell.core.model.UNGROUPED_TAG_GROUP_ID
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.CompactTextField
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.squircleOverlayBorder
import com.radium.inkwell.ui.tags.UNGROUPED_TAG_GROUP_NAME
import com.radium.inkwell.ui.tags.VisibleTagSnapshot
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Grouped tag assignment bottom sheet for one book or a batch of books.
 * - Displays tags organized by tag group with tri-state checkboxes (checked / indeterminate / unchecked).
 * - Only writes touched tags so partial assignments on unselected tags stay untouched during batch edits.
 * - Supports quick search and quick-add directly into a chosen tag group.
 */
@Composable
internal fun ShelfTagsSheet(
    books: List<BookEntity>,
    snapshot: VisibleTagSnapshot,
    onDismiss: () -> Unit,
    onSave: (Map<String, Boolean>) -> Unit,
    onQuickAddTag: (name: String, groupId: String, onCreated: (String) -> Unit) -> Unit,
    onOpenTagManage: (() -> Unit)? = null,
) {
    val bookIds = remember(books) { books.map { it.id } }
    val selectedCounts = remember(bookIds, snapshot) {
        val counts = HashMap<String, Int>()
        for (bookId in bookIds) {
            for (tagId in snapshot.bookTagIds[bookId].orEmpty()) {
                counts[tagId] = (counts[tagId] ?: 0) + 1
            }
        }
        counts
    }
    val changes = remember { mutableStateMapOf<String, Boolean>() }
    var input by remember { mutableStateOf("") }
    val explicitGroups = remember(snapshot) { snapshot.allSections.filterNot { it.isUngrouped } }
    var targetGroupId by remember(explicitGroups) {
        mutableStateOf(
            explicitGroups.firstOrNull()?.id ?: UNGROUPED_TAG_GROUP_ID,
        )
    }
    if (targetGroupId != UNGROUPED_TAG_GROUP_ID && explicitGroups.none { it.id == targetGroupId }) {
        targetGroupId = UNGROUPED_TAG_GROUP_ID
    }
    var showGroupPicker by remember { mutableStateOf(false) }

    fun quickAdd() {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return
        onQuickAddTag(trimmed, targetGroupId) { createdId ->
            changes[createdId] = true
        }
        input = ""
    }

    val query = input.trim()
    val filteredSections = remember(snapshot, query) {
        val sections = snapshot.filterSections
        if (query.isEmpty()) sections
        else sections.mapNotNull { sec ->
            val matched = sec.tags.filter { it.name.contains(query, ignoreCase = true) }
            if (matched.isEmpty()) null else sec.copy(tags = matched)
        }
    }

    val targetGroupName = remember(targetGroupId, explicitGroups) {
        explicitGroups.firstOrNull { it.id == targetGroupId }?.name ?: UNGROUPED_TAG_GROUP_NAME
    }

    AppBottomSheet(
        title = if (books.size > 1) "设置标签（${books.size} 本）" else "设置标签",
        onDismissRequest = onDismiss,
        startAction = { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } },
        endAction = onOpenTagManage?.let { openManage ->
            { AppTextButton("管理", onClick = { dismiss { openManage() } }) }
        },
    ) {
        val popupGlass = LocalPopupGlass.current
        val scheme = MiuixTheme.colorScheme
        Column(Modifier.fillMaxWidth()) {
            // Quick search & create into chosen tag group
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = cardMargin()),
                horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompactTextField(
                    value = input,
                    onValueChange = { input = it.replace('\n', ' ').replace('\r', ' ') },
                    placeholder = "搜索或新建标签",
                    modifier = Modifier.weight(1f),
                    onDone = ::quickAdd,
                )
                Box {
                    val pillColor = popupGlass?.pillButtonColor ?: scheme.secondaryVariant
                    val pillBorder = popupGlass?.pillButtonBorder ?: androidx.compose.ui.graphics.Color.Transparent
                    Row(
                        modifier = Modifier
                            .defaultMinSize(minHeight = Dimens.touchTarget)
                            .clickable(role = Role.Button, onClick = { showGroupPicker = true }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = Dimens.chipHeight)
                                .squircleSurface(pillColor, AppShapes.radiusSmall)
                                .then(
                                    if (pillBorder.alpha > 0f) {
                                        Modifier.squircleOverlayBorder(Dimens.strokeThin, pillBorder, AppShapes.radiusSmall)
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(horizontal = Dimens.gapS, vertical = Dimens.gapXS),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = targetGroupName,
                                style = MiuixTheme.textStyles.footnote1,
                                color = scheme.onSurface,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Icon(
                                AppIcons.ArrowUpDown,
                                contentDescription = "选择目标标签组",
                                tint = scheme.onSurfaceVariantSummary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                    AppDropdownMenu(
                        expanded = showGroupPicker,
                        onDismissRequest = { showGroupPicker = false },
                        items = buildList {
                            for (g in explicitGroups) {
                                add(
                                    AppMenuItem(
                                        text = g.name,
                                        selected = g.id == targetGroupId,
                                        onClick = { targetGroupId = g.id },
                                    ),
                                )
                            }
                            add(
                                AppMenuItem(
                                    text = UNGROUPED_TAG_GROUP_NAME,
                                    selected = targetGroupId == UNGROUPED_TAG_GROUP_ID,
                                    onClick = { targetGroupId = UNGROUPED_TAG_GROUP_ID },
                                ),
                            )
                        },
                    )
                }
                AppTextButton("添加", onClick = ::quickAdd, enabled = query.isNotEmpty())
            }

            SettingFootnote(
                if (books.size > 1) {
                    "已选 ${books.size} 本。只保存修改过的标签，横线表示部分书已添加。"
                } else {
                    "按分组勾选标签；在上方输入可直接新建并归入右侧所选标签组。"
                },
            )

            if (filteredSections.isNotEmpty()) {
                CardViewport(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(max = Dimens.sheetListMaxHeight),
                    clipBottom = true,
                ) {
                    LazyColumn(Modifier.pageScroll(), overscrollEffect = null) {
                        for (section in filteredSections) {
                            item(key = "hdr_${section.id}") {
                                SectionHeader(section.name)
                            }
                            itemsIndexed(section.tags, key = { _, tag -> tag.id }) { index, tag ->
                                val count = selectedCounts[tag.id] ?: 0
                                val mixed = tag.id !in changes && count in 1 until books.size
                                val checked = changes[tag.id] ?: (books.isNotEmpty() && count == books.size)
                                ContentListItem(
                                    checked = checked,
                                    onCheckedChange = { changes[tag.id] = it },
                                    colors = ContentListDefaults.plainColors(),
                                    modifier = Modifier.groupedCardItem(index, section.tags.size),
                                    trailingContent = {
                                        Checkbox(
                                            state = if (mixed) ToggleableState.Indeterminate else ToggleableState(checked),
                                            onClick = null,
                                            modifier = Modifier.clearAndSetSemantics {},
                                        )
                                    },
                                ) {
                                    Text(
                                        text = if (mixed) "${tag.name}（$count 本已添加）" else tag.name,
                                        style = ContentListDefaults.titleStyle,
                                    )
                                }
                            }
                        }
                        item(key = "spacer_bottom") { Spacer(Modifier.height(Dimens.gapS)) }
                    }
                }
            } else if (query.isNotEmpty()) {
                SettingFootnote("没有匹配「$query」的标签，点击上方「添加」可立即新建并归入「$targetGroupName」。")
            }

            PrimaryButton(
                text = "确定",
                enabled = books.isNotEmpty() && (changes.isNotEmpty() || query.isNotEmpty()),
                onClick = {
                    val pendingName = query
                    val edits = changes.toMap()
                    if (pendingName.isNotEmpty()) {
                        onQuickAddTag(pendingName, targetGroupId) { createdId ->
                            onSave(edits + (createdId to true))
                        }
                        dismiss()
                    } else {
                        dismiss { onSave(edits) }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = cardMargin(), vertical = Dimens.gapM),
            )
        }
    }
}
