package com.radium.inkwell.ui.tags

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.core.model.UNGROUPED_TAG_GROUP_ID
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.AppToolbar
import com.radium.inkwell.ui.components.BackButton
import com.radium.inkwell.ui.components.BatchAction
import com.radium.inkwell.ui.components.BatchActionBar
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.CompactTextField
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SearchField
import com.radium.inkwell.ui.components.SecondaryButton
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SelectionToolbar
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.ToolbarTitle
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupPosition
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.verticalPlus
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.rememberBarBlurDeferral
import com.radium.inkwell.ui.components.settingGroupItemCorners
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.sheetBottomInset
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun TagManageScreen(
    onBack: () -> Unit,
    viewModel: TagManageViewModel,
) {
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val selectionMode = selected.isNotEmpty()
    val snackbar = rememberAppSnackbarHostState()
    CollectMessages(viewModel.messages, snackbar)
    val haptic = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    var floatingToolbarHeight by remember { mutableStateOf(0.dp) }

    BackHandler(selectionMode) { viewModel.clearSelection() }

    val trimmedQuery = query.trim()
    val displayedSections = remember(snapshot, trimmedQuery) {
        if (trimmedQuery.isEmpty()) {
            snapshot.allSections
        } else {
            snapshot.allSections.mapNotNull { sec ->
                val matched = sec.tags.filter {
                    it.name.contains(trimmedQuery, ignoreCase = true) ||
                        sec.name.contains(trimmedQuery, ignoreCase = true)
                }
                if (matched.isEmpty()) null else sec.copy(tags = matched)
            }
        }
    }
    val visibleTagIds = remember(displayedSections) {
        displayedSections.flatMap { sec -> sec.tags.map { it.id } }
    }
    val explicitGroups = remember(snapshot) { snapshot.allSections.filterNot { it.isUngrouped } }

    var showAddMenu by remember { mutableStateOf(false) }
    var showCreateGroup by remember { mutableStateOf(false) }
    var createTagInitialGroup by remember { mutableStateOf<String?>(null) }
    var renameGroupTarget by remember { mutableStateOf<TagGroupSection?>(null) }
    var deleteGroupTarget by remember { mutableStateOf<TagGroupSection?>(null) }
    var groupMenuId by remember { mutableStateOf<String?>(null) }

    var tagMenuId by remember { mutableStateOf<String?>(null) }
    var renameTagTarget by remember { mutableStateOf<VisibleTagItem?>(null) }
    var moveTagIds by remember { mutableStateOf<List<String>?>(null) }
    var moveFromBatch by remember { mutableStateOf(false) }
    var mergeTagIds by remember { mutableStateOf<List<String>?>(null) }
    var mergeFromBatch by remember { mutableStateOf(false) }
    var deleteTagIds by remember { mutableStateOf<List<String>?>(null) }
    var deleteFromBatch by remember { mutableStateOf(false) }

    val pageColor = settingsPageColor()
    val showSearch = snapshot.allTags.isNotEmpty() || snapshot.allSections.isNotEmpty()

    val searchHeader: @Composable () -> Unit = {
        if (showSearch) {
            SearchField(
                value = query,
                onValueChange = viewModel::setQuery,
                placeholder = "搜索标签或分组",
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimens.listHorizontal, vertical = Dimens.gapXS),
            )
        }
    }

    AppScaffold(
        containerColor = pageColor,
        avoidIme = true,
        deferBarBlur = rememberBarBlurDeferral(listState),
        topBar = {
            if (selectionMode) {
                SelectionToolbar(
                    title = "已选 ${selected.size} 个标签",
                    containerColor = pageColor,
                    onExit = viewModel::clearSelection,
                    onSelectAll = { viewModel.selectAll(visibleTagIds) },
                    bottomContent = searchHeader,
                )
            } else {
                AppToolbar(
                    containerColor = pageColor,
                    navigationIcon = { BackButton(onClick = onBack) },
                    title = { ToolbarTitle("标签管理") },
                    actions = {
                        if (visibleTagIds.isNotEmpty()) {
                            AppIconButton(onClick = { viewModel.startSelection(visibleTagIds.first()) }) {
                                Icon(AppIcons.SelectAll, contentDescription = "多选管理")
                            }
                        }
                        Box {
                            AppIconButton(onClick = { showAddMenu = true }) {
                                Icon(AppIcons.Add, contentDescription = "新建")
                            }
                            AppDropdownMenu(
                                expanded = showAddMenu,
                                onDismissRequest = { showAddMenu = false },
                                items = listOf(
                                    AppMenuItem(
                                        text = "新建标签",
                                        summary = "添加到指定标签组或未分组",
                                        onClick = {
                                            createTagInitialGroup = explicitGroups.firstOrNull()?.id ?: UNGROUPED_TAG_GROUP_ID
                                        },
                                    ),
                                    AppMenuItem(
                                        text = "新建标签组",
                                        summary = "如「题材」「进度」「节奏」等维度",
                                        onClick = { showCreateGroup = true },
                                    ),
                                ),
                            )
                        }
                    },
                    bottomContent = searchHeader,
                )
            }
        },
        snackbarHost = { AppSnackbarHost(snackbar) },
        floatingToolbar = {
            BatchActionBar(
                visible = selectionMode,
                onHeightChange = { floatingToolbarHeight = it },
                actions = buildList {
                    add(
                        BatchAction(AppIcons.Folder, "移至组", onClick = {
                            moveTagIds = selected.toList()
                            moveFromBatch = true
                        }),
                    )
                    if (selected.size >= 2) {
                        add(
                            BatchAction(AppIcons.Merge, "合并", onClick = {
                                mergeTagIds = selected.toList()
                                mergeFromBatch = true
                            }),
                        )
                    }
                    add(
                        BatchAction(
                            icon = AppIcons.Delete,
                            label = "删除",
                            destructive = true,
                            onClick = {
                                deleteTagIds = selected.toList()
                                deleteFromBatch = true
                            },
                        ),
                    )
                },
            )
        },
    ) { padding ->
        if (snapshot.allSections.isEmpty()) {
            EmptyState(
                icon = AppIcons.Bookmark,
                title = "还没有标签",
                hint = "按维度建好标签组（如题材、状态、节奏），筛选书架时组内任一、跨组且，支持多选批量管理",
                actionLabel = "新建标签组",
                onAction = { showCreateGroup = true },
                modifier = Modifier.padding(padding),
            )
        } else if (displayedSections.isEmpty()) {
            EmptyState(
                icon = AppIcons.Search,
                title = "没有匹配的标签",
                hint = "换个关键词试试，或清空搜索框",
                actionLabel = "清空搜索",
                onAction = { viewModel.setQuery("") },
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding.horizontalOnly())
                    .pageScroll(),
                state = listState,
                contentPadding = padding.verticalPlus(
                    top = Dimens.gapS,
                    bottom = Dimens.gapL + if (selectionMode) floatingToolbarHeight else 0.dp,
                ),
                overscrollEffect = null,
            ) {
                for (section in displayedSections) {
                    val explicitIndex = explicitGroups.indexOfFirst { it.id == section.id }
                    item(key = "header_${section.id}") {
                        SectionHeader(
                            text = "${section.name} · ${section.tags.size}",
                            trailing = if (!selectionMode && !section.isUngrouped) {
                                {
                                    Box {
                                        AppIconButton(onClick = { groupMenuId = section.id }) {
                                            Icon(AppIcons.More, contentDescription = "${section.name} 更多操作")
                                        }
                                        AppDropdownMenu(
                                            expanded = groupMenuId == section.id,
                                            onDismissRequest = { if (groupMenuId == section.id) groupMenuId = null },
                                            items = buildList {
                                                add(
                                                    AppMenuItem("新建标签到此组", onClick = {
                                                        createTagInitialGroup = section.id
                                                    }),
                                                )
                                                add(
                                                    AppMenuItem("重命名标签组", onClick = {
                                                        renameGroupTarget = section
                                                    }),
                                                )
                                                if (explicitIndex > 0) {
                                                    add(
                                                        AppMenuItem("上移分组", onClick = {
                                                            viewModel.moveGroup(section.id, -1)
                                                        }),
                                                    )
                                                }
                                                if (explicitIndex in 0 until explicitGroups.lastIndex) {
                                                    add(
                                                        AppMenuItem("下移分组", onClick = {
                                                            viewModel.moveGroup(section.id, 1)
                                                        }),
                                                    )
                                                }
                                                add(
                                                    AppMenuItem(
                                                        "删除标签组",
                                                        summary = "可选保留标签或一并删除",
                                                        onClick = { deleteGroupTarget = section },
                                                    ),
                                                )
                                            },
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                        )
                    }
                    if (section.tags.isEmpty()) {
                        item(key = "empty_${section.id}") {
                            ContentListItem(
                                onClick = { createTagInitialGroup = section.id },
                                modifier = Modifier.groupedCardItem(0, 1),
                                colors = ContentListDefaults.plainColors(),
                                corners = settingGroupItemCorners(groupPosition(0, 1)),
                            ) {
                                Text(
                                    "暂无标签，点击新建",
                                    style = ContentListDefaults.supportingStyle,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    } else {
                        itemsIndexed(section.tags, key = { _, tag -> tag.id }) { index, tag ->
                            val isSelected = tag.id in selected
                            val position = groupPosition(index, section.tags.size)
                            val corners = settingGroupItemCorners(position)
                            Box(Modifier.groupedCardItem(index, section.tags.size)) {
                                if (selectionMode) {
                                    ContentListItem(
                                        checked = isSelected,
                                        onCheckedChange = { viewModel.toggleSelect(tag.id) },
                                        colors = ContentListDefaults.plainColors(),
                                        corners = corners,
                                        supportingContent = {
                                            Text("${tag.visibleBookCount} 本书", style = ContentListDefaults.supportingStyle)
                                        },
                                        trailingContent = {
                                            Checkbox(
                                                state = ToggleableState(isSelected),
                                                onClick = null,
                                                modifier = Modifier.clearAndSetSemantics {},
                                            )
                                        },
                                    ) {
                                        Text(tag.name, style = ContentListDefaults.titleStyle)
                                    }
                                } else {
                                    ContentListItem(
                                        onClick = { tagMenuId = tag.id },
                                        onLongClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            viewModel.startSelection(tag.id)
                                        },
                                        colors = ContentListDefaults.plainColors(),
                                        corners = corners,
                                        trailingContent = {
                                            Text(
                                                "${tag.visibleBookCount} 本",
                                                style = MiuixTheme.textStyles.footnote1,
                                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            )
                                        },
                                    ) {
                                        Text(tag.name, style = ContentListDefaults.titleStyle)
                                    }
                                }
                                AppDropdownMenu(
                                    expanded = tagMenuId == tag.id && !selectionMode,
                                    onDismissRequest = { if (tagMenuId == tag.id) tagMenuId = null },
                                    items = buildList {
                                        add(AppMenuItem("重命名", onClick = { renameTagTarget = tag }))
                                        add(
                                            AppMenuItem("移至标签组", onClick = {
                                                moveTagIds = listOf(tag.id)
                                                moveFromBatch = false
                                            }),
                                        )
                                        if (snapshot.allTags.size >= 2) {
                                            add(
                                                AppMenuItem("合并到其他标签", onClick = {
                                                    mergeTagIds = listOf(tag.id)
                                                    mergeFromBatch = false
                                                }),
                                            )
                                        }
                                        add(AppMenuItem("多选", onClick = { viewModel.startSelection(tag.id) }))
                                        add(
                                            AppMenuItem("删除标签", onClick = {
                                                deleteTagIds = listOf(tag.id)
                                                deleteFromBatch = false
                                            }),
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateGroup) {
        TextInputDialog(
            title = "新建标签组",
            placeholder = "例如：题材、进度、节奏",
            initialValue = "",
            confirmText = "创建",
            onDismiss = { showCreateGroup = false },
            onConfirm = { name -> viewModel.createGroup(name) { showCreateGroup = false } },
        )
    }

    renameGroupTarget?.let { group ->
        TextInputDialog(
            title = "重命名标签组",
            placeholder = "输入标签组名称",
            initialValue = group.name,
            confirmText = "保存",
            onDismiss = { renameGroupTarget = null },
            onConfirm = { name -> viewModel.renameGroup(group.id, name) { renameGroupTarget = null } },
        )
    }

    createTagInitialGroup?.let { initialGroup ->
        CreateTagSheet(
            initialGroupId = initialGroup,
            explicitGroups = explicitGroups,
            onDismiss = { createTagInitialGroup = null },
            onCreate = { name, groupId -> viewModel.createTag(name, groupId) },
        )
    }

    renameTagTarget?.let { tag ->
        TextInputDialog(
            title = "重命名标签",
            placeholder = "输入标签名称",
            initialValue = tag.name,
            confirmText = "保存",
            onDismiss = { renameTagTarget = null },
            onConfirm = { name -> viewModel.renameTag(tag.id, name) { renameTagTarget = null } },
        )
    }

    deleteGroupTarget?.let { group ->
        AppBottomSheet(
            title = "删除「${group.name}」",
            onDismissRequest = { deleteGroupTarget = null },
            startAction = { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = cardMargin(), vertical = Dimens.gapS),
                verticalArrangement = Arrangement.spacedBy(Dimens.gapM),
            ) {
                Text(
                    if (group.tags.isEmpty()) {
                        "该标签组目前没有标签，删除后不可撤销。"
                    } else {
                        "该标签组内有 ${group.tags.size} 个标签。请选择如何处理这些标签："
                    },
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                PrimaryButton(
                    text = if (group.tags.isEmpty()) "删除标签组" else "仅删分组（标签移至未分组）",
                    onClick = { dismiss { viewModel.deleteGroup(group.id, deleteTags = false) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (group.tags.isNotEmpty()) {
                    SecondaryButton(
                        text = "连同 ${group.tags.size} 个标签一起删除",
                        onClick = { dismiss { viewModel.deleteGroup(group.id, deleteTags = true) } },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(Dimens.gapXS))
            }
        }
    }

    moveTagIds?.let { ids ->
        MoveTagsSheet(
            count = ids.size,
            explicitGroups = explicitGroups,
            onDismiss = { moveTagIds = null },
            onSelectGroup = { targetGroupId ->
                viewModel.moveTags(ids, targetGroupId, clearSelectionAfter = moveFromBatch)
                moveTagIds = null
            },
        )
    }

    mergeTagIds?.let { ids ->
        // When batch-merging >= 2 tags, pick which selected tag to keep; when merging 1 tag, pick any other tag.
        val candidates = if (ids.size >= 2) {
            ids.mapNotNull { snapshot.tagById[it] }
        } else {
            val single = ids.firstOrNull()
            snapshot.allTags.filter { it.id != single }
        }
        MergeTagsSheet(
            sourceCount = ids.size,
            candidates = candidates,
            onDismiss = { mergeTagIds = null },
            onSelectTarget = { target ->
                viewModel.mergeTags(
                    sourceTagIds = ids,
                    targetTagId = target.id,
                    targetTagName = target.name,
                    clearSelectionAfter = mergeFromBatch,
                )
                mergeTagIds = null
            },
        )
    }

    deleteTagIds?.let { ids ->
        val title = if (ids.size == 1) {
            val name = snapshot.tagById[ids.first()]?.name.orEmpty()
            "删除标签「$name」？"
        } else {
            "删除选中的 ${ids.size} 个标签？"
        }
        AppAlertDialog(
            title = title,
            text = "删除后会同时从所有书籍上移除这些标签，但不会删除书籍本身。",
            confirmText = "删除",
            dismissText = "取消",
            closeOnConfirm = true,
            onDismissRequest = { deleteTagIds = null },
            onConfirm = {
                viewModel.deleteTags(ids, clearSelectionAfter = deleteFromBatch)
                deleteTagIds = null
            },
        )
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    placeholder: String,
    initialValue: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember(initialValue) { mutableStateOf(initialValue) }
    AppAlertDialog(
        title = title,
        confirmText = confirmText,
        dismissText = "取消",
        confirmEnabled = text.trim().isNotEmpty(),
        closeOnConfirm = true,
        onDismissRequest = onDismiss,
        onConfirm = { onConfirm(text.trim()) },
    ) {
        CompactTextField(
            value = text,
            onValueChange = { text = it.replace('\n', ' ').replace('\r', ' ') },
            placeholder = placeholder,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun CreateTagSheet(
    initialGroupId: String,
    explicitGroups: List<TagGroupSection>,
    onDismiss: () -> Unit,
    onCreate: (name: String, groupId: String) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var selectedGroupId by remember(initialGroupId) { mutableStateOf(initialGroupId) }
    var submitted by remember { mutableStateOf(false) }
    val groupChoices = remember(explicitGroups) {
        explicitGroups.map { it.id to it.name } + (UNGROUPED_TAG_GROUP_ID to UNGROUPED_TAG_GROUP_NAME)
    }
    AppBottomSheet(
        title = "新建标签",
        onDismissRequest = onDismiss,
        startAction = { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } },
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.padding(horizontal = cardMargin()), verticalAlignment = Alignment.CenterVertically) {
                CompactTextField(
                    value = name,
                    onValueChange = { name = it.replace('\n', ' ').replace('\r', ' ') },
                    placeholder = "标签名称",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SettingFootnote("选择所属标签组")
            CardViewport(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = Dimens.sheetListMaxHeight),
                clipBottom = true,
            ) {
                LazyColumn(Modifier.pageScroll(), overscrollEffect = null) {
                    itemsIndexed(groupChoices, key = { _, pair -> pair.first }) { index, (id, label) ->
                        val checked = id == selectedGroupId
                        ContentListItem(
                            checked = checked,
                            onCheckedChange = { selectedGroupId = id },
                            colors = ContentListDefaults.plainColors(),
                            modifier = Modifier.groupedCardItem(index, groupChoices.size),
                            trailingContent = {
                                Checkbox(
                                    state = ToggleableState(checked),
                                    onClick = null,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            },
                        ) {
                            Text(label, style = ContentListDefaults.titleStyle)
                        }
                    }
                }
            }
            PrimaryButton(
                text = "创建",
                // 收起中的重复点击只吞掉、不把按钮置灰，避免退场动画里闪一下禁用色
                enabled = name.trim().isNotEmpty(),
                onClick = {
                    if (submitted) return@PrimaryButton
                    submitted = true
                    val trimmed = name.trim()
                    onCreate(trimmed, selectedGroupId)
                    dismiss()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = cardMargin(), vertical = Dimens.gapM),
            )
        }
    }
}

@Composable
private fun MoveTagsSheet(
    count: Int,
    explicitGroups: List<TagGroupSection>,
    onDismiss: () -> Unit,
    onSelectGroup: (String) -> Unit,
) {
    val choices = remember(explicitGroups) {
        explicitGroups.map { it.id to it.name } + (UNGROUPED_TAG_GROUP_ID to UNGROUPED_TAG_GROUP_NAME)
    }
    AppBottomSheet(
        title = if (count > 1) "将 $count 个标签移至" else "移至标签组",
        padNavigationBar = false,
        onDismissRequest = onDismiss,
        startAction = { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } },
    ) {
        CardViewport(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = Dimens.sheetListMaxHeight),
            clipBottom = false,
        ) {
            LazyColumn(
                modifier = Modifier.pageScroll(),
                contentPadding = PaddingValues(bottom = sheetBottomInset() + Dimens.gapM),
                overscrollEffect = null,
            ) {
                itemsIndexed(choices, key = { _, pair -> pair.first }) { index, (id, label) ->
                    ContentListItem(
                        onClick = { dismiss { onSelectGroup(id) } },
                        colors = ContentListDefaults.plainColors(),
                        modifier = Modifier.groupedCardItem(index, choices.size),
                    ) {
                        Text(label, style = ContentListDefaults.titleStyle)
                    }
                }
            }
        }
    }
}

@Composable
private fun MergeTagsSheet(
    sourceCount: Int,
    candidates: List<VisibleTagItem>,
    onDismiss: () -> Unit,
    onSelectTarget: (VisibleTagItem) -> Unit,
) {
    AppBottomSheet(
        title = "选择要保留的目标标签",
        padNavigationBar = false,
        onDismissRequest = onDismiss,
        startAction = { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } },
    ) {
        Column(Modifier.fillMaxWidth()) {
            SettingFootnote(
                if (sourceCount >= 2) {
                    "其余 ${sourceCount - 1} 个标签关联的书籍将合并到所选目标标签中，原标签会被删除。"
                } else {
                    "该标签关联的所有书籍将合并到所选目标标签中，原标签会被删除。"
                },
            )
            CardViewport(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = Dimens.sheetListMaxHeight),
                clipBottom = false,
            ) {
                LazyColumn(
                    modifier = Modifier.pageScroll(),
                    contentPadding = PaddingValues(bottom = sheetBottomInset() + Dimens.gapM),
                    overscrollEffect = null,
                ) {
                    itemsIndexed(candidates, key = { _, tag -> tag.id }) { index, tag ->
                        ContentListItem(
                            onClick = { dismiss { onSelectTarget(tag) } },
                            colors = ContentListDefaults.plainColors(),
                            modifier = Modifier.groupedCardItem(index, candidates.size),
                            supportingContent = {
                                Text(
                                    "${tag.groupName} · ${tag.visibleBookCount} 本书",
                                    style = ContentListDefaults.supportingStyle,
                                )
                            },
                        ) {
                            Text(tag.name, style = ContentListDefaults.titleStyle)
                        }
                    }
                }
            }
        }
    }
}
