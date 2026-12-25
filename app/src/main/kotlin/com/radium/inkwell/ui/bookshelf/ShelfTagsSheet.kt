package com.radium.inkwell.ui.bookshelf

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radium.inkwell.core.model.TagFilterState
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
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.InteractivePill
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.isDarkTheme
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.settingsCardColor
import com.radium.inkwell.ui.tags.TagGroupCard
import com.radium.inkwell.ui.tags.TagGroupSection
import com.radium.inkwell.ui.tags.UNGROUPED_TAG_GROUP_NAME
import com.radium.inkwell.ui.tags.VisibleTagSnapshot
import com.radium.inkwell.ui.tags.rememberTagChipPalette
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Grouped tag assignment bottom sheet for one book or a batch of books.
 * - Uses compact grouped cards + FlowRow [InteractivePill] chips (matching [ShelfTagFilterSheet])
 *   so dozens of tags fit in one viewport with minimal vertical scrolling.
 * - Supports tri-state selection (checked / mixed-indeterminate / unchecked) and collapsible groups.
 * - Only writes touched tags so partial assignments on unselected tags stay untouched during batch edits.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    val collapsedGroups = remember { mutableStateMapOf<String, Boolean>() }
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
        val dark = isDarkTheme(scheme)
        val innerCardColor = popupGlass?.innerCardColor ?: settingsCardColor()
        val innerCardBorder = popupGlass?.innerCardBorder ?: Color.Transparent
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
                    val pillBorder = popupGlass?.pillButtonBorder ?: Color.Transparent
                    InteractivePill(
                        onClick = { showGroupPicker = true },
                        containerColor = pillColor,
                        borderColor = pillBorder,
                        cornerRadius = AppShapes.radiusSmall,
                        minPillHeight = Dimens.chipHeight,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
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
                    "已选 ${books.size} 本。只保存改动的标签，「−」表示部分书已贴，点按切全选。"
                } else {
                    "按分组点选标签；在上方输入可直接新建并归入右侧所选标签组。"
                },
            )

            if (filteredSections.isNotEmpty()) {
                CardViewport(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .heightIn(max = Dimens.sheetListMaxHeight),
                    clipBottom = true,
                ) {
                    LazyColumn(
                        modifier = Modifier.pageScroll(),
                        contentPadding = PaddingValues(
                            horizontal = cardMargin(),
                            vertical = Dimens.gapS,
                        ),
                        verticalArrangement = Arrangement.spacedBy(Dimens.gapM),
                        overscrollEffect = null,
                    ) {
                        items(filteredSections, key = { it.id }) { section ->
                            val collapsed = query.isEmpty() && collapsedGroups[section.id] == true
                            TagAssignGroupCard(
                                section = section,
                                totalBooks = books.size,
                                selectedCounts = selectedCounts,
                                changes = changes,
                                collapsed = collapsed,
                                cardColor = innerCardColor,
                                cardBorder = innerCardBorder,
                                dark = dark,
                                onToggleCollapse = {
                                    collapsedGroups[section.id] = !collapsed
                                },
                                onToggleTag = { tagId, nextChecked ->
                                    changes[tagId] = nextChecked
                                },
                            )
                        }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagAssignGroupCard(
    section: TagGroupSection,
    totalBooks: Int,
    selectedCounts: Map<String, Int>,
    changes: Map<String, Boolean>,
    collapsed: Boolean,
    cardColor: Color,
    cardBorder: Color,
    dark: Boolean,
    onToggleCollapse: () -> Unit,
    onToggleTag: (tagId: String, nextChecked: Boolean) -> Unit,
) {
    val uncheckedPalette = rememberTagChipPalette(TagFilterState.NONE, dark = dark)
    val checkedPalette = rememberTagChipPalette(TagFilterState.INCLUDE, dark = dark)
    val cornerRadius = Dimens.chipHeight / 2

    TagGroupCard(
        title = section.name,
        subtitle = if (collapsed) "${section.tags.size} 个 · 已折叠" else "${section.tags.size}",
        cardColor = cardColor,
        cardBorder = cardBorder,
        collapsed = collapsed,
        onToggleCollapse = onToggleCollapse,
    ) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Dimens.gapXS),
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            for (tag in section.tags) {
                val count = selectedCounts[tag.id] ?: 0
                val mixed = tag.id !in changes && count in 1 until totalBooks
                val checked = changes[tag.id] ?: (totalBooks > 0 && count == totalBooks)
                val palette = if (checked || mixed) checkedPalette else uncheckedPalette
                val container = if (mixed) {
                    palette.container.copy(alpha = (palette.container.alpha * 0.65f).coerceAtLeast(0.12f))
                } else {
                    palette.container
                }
                val stateLabel = when {
                    mixed -> "部分已添加，$count/$totalBooks 本"
                    checked -> "已选中"
                    else -> "未选中"
                }
                InteractivePill(
                    onClick = {
                        // Clicking a mixed tag promotes it to checked for all selected books;
                        // clicking checked unchecks, clicking unchecked checks.
                        onToggleTag(tag.id, if (mixed) true else !checked)
                    },
                    containerColor = container,
                    borderColor = palette.border,
                    cornerRadius = cornerRadius,
                    minPillHeight = Dimens.chipHeight,
                    contentPadding = PaddingValues(horizontal = Dimens.gapM, vertical = Dimens.gapXS),
                    role = Role.Checkbox,
                    modifier = Modifier.semantics {
                        contentDescription = tag.name
                        stateDescription = stateLabel
                    },
                ) {
                    if (checked) {
                        Icon(
                            AppIcons.Ok,
                            contentDescription = null,
                            tint = palette.content,
                            modifier = Modifier.size(14.dp),
                        )
                    } else if (mixed) {
                        Text(
                            text = "−",
                            style = MiuixTheme.textStyles.body2,
                            color = palette.content,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        text = tag.name,
                        style = MiuixTheme.textStyles.body2,
                        color = palette.content,
                        fontWeight = if (checked || mixed) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (mixed) {
                        Text(
                            text = "$count/$totalBooks",
                            style = MiuixTheme.textStyles.footnote2,
                            color = palette.content.copy(alpha = 0.8f),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
