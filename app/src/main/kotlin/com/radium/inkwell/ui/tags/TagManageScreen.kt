package com.radium.inkwell.ui.tags

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.radium.inkwell.core.model.TagFilterState
import com.radium.inkwell.core.model.UNGROUPED_TAG_GROUP_ID
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.AppToolbar
import com.radium.inkwell.ui.components.BackButton
import com.radium.inkwell.ui.components.BatchAction
import com.radium.inkwell.ui.components.BatchActionBar
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.CollectExportShares
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.CompactTextField
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.InteractivePill
import com.radium.inkwell.ui.components.LocalDialogConfirm
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SearchField
import com.radium.inkwell.ui.components.SecondaryButton
import com.radium.inkwell.ui.components.SelectionToolbar
import com.radium.inkwell.ui.components.rememberSelectionMode
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.components.ToolbarTitle
import com.radium.inkwell.ui.components.animationsEnabled
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.isDarkTheme
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.rememberBarBlurDeferral
import com.radium.inkwell.ui.components.settingsCardColor
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.sheetBottomInset
import com.radium.inkwell.ui.components.verticalPlus
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.Collator
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagManageScreen(
    onBack: () -> Unit,
    viewModel: TagManageViewModel,
) {
    val snapshot by viewModel.snapshot.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val importPreview by viewModel.importPreview.collectAsStateWithLifecycle()
    val snackbar = rememberAppSnackbarHostState()
    CollectMessages(viewModel.messages, snackbar)
    CollectExportShares(viewModel.exportFile, chooserTitle = "导出标签")
    val fileImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let { viewModel.importFromFile(it) } }
    fun launchFileImport() =
        fileImportLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
    val haptic = LocalHapticFeedback.current
    val listState = rememberLazyListState()
    var floatingToolbarHeight by remember { mutableStateOf(0.dp) }
    val collapsedGroups = remember { mutableStateMapOf<String, Boolean>() }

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
    val selection = rememberSelectionMode(
        hasSelection = selected.isNotEmpty(),
        hasItems = visibleTagIds.isNotEmpty(),
        clearSelection = viewModel::clearSelection,
    )
    val selectionMode = selection.active
    val explicitGroups = remember(snapshot) { snapshot.allSections.filterNot { it.isUngrouped } }

    var showAddMenu by remember { mutableStateOf(false) }
    var showTransferMenu by remember { mutableStateOf(false) }
    var showExportDialog by remember { mutableStateOf(false) }
    var showCreateGroup by remember { mutableStateOf(false) }
    var createTagInitialGroup by remember { mutableStateOf<String?>(null) }
    var renameGroupTarget by remember { mutableStateOf<TagGroupSection?>(null) }
    var deleteGroupTarget by remember { mutableStateOf<TagGroupSection?>(null) }
    var reorderGroupTarget by remember { mutableStateOf<TagGroupSection?>(null) }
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
                    selection = selection,
                    // 搜索时可能仍选着其他标签。只有选中集合与搜索结果一致，按钮才切到取消全选。
                    allSelected = selected.size == visibleTagIds.size && selected.containsAll(visibleTagIds),
                    onSelectAll = { viewModel.selectAll(visibleTagIds) },
                    bottomContent = searchHeader,
                )
            } else {
                AppToolbar(
                    containerColor = pageColor,
                    navigationIcon = { BackButton(onClick = onBack) },
                    title = { ToolbarTitle("标签管理") },
                    actions = {
                        Box {
                            AppIconButton(onClick = { showTransferMenu = true }) {
                                Icon(AppIcons.Import, contentDescription = "导入与导出")
                            }
                            AppDropdownMenu(
                                expanded = showTransferMenu,
                                onDismissRequest = { showTransferMenu = false },
                                items = buildList {
                                    if (snapshot.allSections.isNotEmpty()) {
                                        add(
                                            AppMenuItem(
                                                text = "导出标签",
                                                summary = "导出明文 JSON，可选附带书籍关联",
                                                onClick = { showExportDialog = true },
                                            ),
                                        )
                                    }
                                    add(
                                        AppMenuItem(
                                            text = "从文件导入",
                                            summary = ".json / .txt，增量合并，不覆盖已有标签",
                                            onClick = ::launchFileImport,
                                        ),
                                    )
                                    add(
                                        AppMenuItem(
                                            text = "从剪贴板导入",
                                            summary = "粘贴已复制的标签 JSON",
                                            onClick = viewModel::importFromClipboard,
                                        ),
                                    )
                                },
                            )
                        }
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
                visible = selection.hasSelection,
                onHeightChange = { floatingToolbarHeight = it },
                actions = buildList {
                    add(
                        BatchAction(AppIcons.Folder, "移至组", shortLabel = "移组", onClick = {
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
                hint = "按维度建好标签组（如题材、状态、节奏），筛选书架时组内可切任一/且、跨组且，支持多选批量管理",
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
            val scheme = MiuixTheme.colorScheme
            val dark = isDarkTheme(scheme)
            val cardColor = settingsCardColor()
            val normalPalette = rememberTagChipPalette(TagFilterState.NONE, dark = dark, usePopupGlass = false)
            val selectedPalette = rememberTagChipPalette(TagFilterState.INCLUDE, dark = dark, usePopupGlass = false)

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding.horizontalOnly())
                    .pageScroll(),
                state = listState,
                contentPadding = padding.verticalPlus(
                    top = Dimens.gapM,
                    bottom = Dimens.gapL + if (selection.hasSelection) floatingToolbarHeight else 0.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(Dimens.gapM),
                overscrollEffect = null,
            ) {
                items(displayedSections, key = { it.id }) { section ->
                    val explicitIndex = explicitGroups.indexOfFirst { it.id == section.id }
                    val collapsed = trimmedQuery.isEmpty() && collapsedGroups[section.id] == true
                    val canShowGroupMenu = !selectionMode && (!section.isUngrouped || section.tags.size >= 2)
                    TagGroupCard(
                        title = section.name,
                        subtitle = if (collapsed) "· ${section.tags.size} · 已折叠" else "· ${section.tags.size}",
                        cardColor = cardColor,
                        cornerRadius = AppShapes.radiusLarge,
                        collapsed = collapsed,
                        onToggleCollapse = { collapsedGroups[section.id] = !collapsed },
                        modifier = Modifier.padding(horizontal = Dimens.listHorizontal),
                        trailing = if (canShowGroupMenu) {
                            {
                                Box {
                                    AppIconButton(onClick = { groupMenuId = section.id }) {
                                        Icon(AppIcons.More, contentDescription = "${section.name} 更多操作")
                                    }
                                    AppDropdownMenu(
                                        expanded = groupMenuId == section.id,
                                        onDismissRequest = { if (groupMenuId == section.id) groupMenuId = null },
                                        items = buildList {
                                            if (!section.isUngrouped) {
                                                add(
                                                    AppMenuItem("新建标签到此组", onClick = {
                                                        createTagInitialGroup = section.id
                                                    }),
                                                )
                                            }
                                            if (section.tags.size >= 2) {
                                                add(
                                                    AppMenuItem(
                                                        "调整组内顺序",
                                                        summary = "支持手动挪动或一键按名称、书本数重排",
                                                        onClick = { reorderGroupTarget = section },
                                                    ),
                                                )
                                            }
                                            if (!section.isUngrouped) {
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
                                            }
                                        },
                                    )
                                }
                            }
                        } else {
                            null
                        },
                    ) {
                        if (section.tags.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = Dimens.touchTarget)
                                    .squircleClip(AppShapes.radiusSmall)
                                    .clickable(role = Role.Button) { createTagInitialGroup = section.id }
                                    .padding(vertical = Dimens.gapXS),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text(
                                    "暂无标签，点击新建",
                                    style = ContentListDefaults.supportingStyle,
                                    color = scheme.onSurfaceVariantSummary,
                                )
                            }
                        } else {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(bottom = Dimens.gapXS),
                                horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                                verticalArrangement = Arrangement.spacedBy(0.dp),
                            ) {
                                for (tag in section.tags) {
                                    val isSelected = tag.id in selected
                                    val palette = if (isSelected) selectedPalette else normalPalette
                                    Box {
                                        InteractivePill(
                                            onClick = {
                                                if (selectionMode) {
                                                    viewModel.toggleSelect(tag.id)
                                                } else {
                                                    tagMenuId = tag.id
                                                }
                                            },
                                            onLongClick = {
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                if (selectionMode) {
                                                    viewModel.toggleSelect(tag.id)
                                                } else {
                                                    viewModel.startSelection(tag.id)
                                                }
                                            },
                                            containerColor = palette.container,
                                            borderColor = palette.border,
                                            cornerRadius = Dimens.chipHeight / 2,
                                            minPillHeight = Dimens.chipHeight,
                                            contentPadding = PaddingValues(horizontal = Dimens.gapM, vertical = Dimens.gapXS),
                                            role = if (selectionMode) Role.Checkbox else Role.Button,
                                            modifier = Modifier.semantics {
                                                contentDescription = "${tag.name}，${tag.visibleBookCount} 本"
                                                if (selectionMode) {
                                                    stateDescription = if (isSelected) "已选中" else "未选中"
                                                }
                                            },
                                        ) {
                                            if (selectionMode && isSelected) {
                                                Icon(
                                                    AppIcons.Ok,
                                                    contentDescription = null,
                                                    tint = palette.content,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                            Text(
                                                text = tag.name,
                                                style = MiuixTheme.textStyles.body2,
                                                color = palette.content,
                                                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = tag.visibleBookCount.toString(),
                                                style = MiuixTheme.textStyles.footnote2,
                                                color = palette.content.copy(alpha = 0.78f),
                                                maxLines = 1,
                                            )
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
        }
    }

    reorderGroupTarget?.let { section ->
        ReorderTagsSheet(
            section = section,
            onDismiss = { reorderGroupTarget = null },
            onSave = { orderedIds ->
                viewModel.reorderTags(section.id, orderedIds)
            },
        )
    }

    if (showExportDialog) {
        var includeBooks by remember { mutableStateOf(false) }
        AppAlertDialog(
            title = "导出标签",
            text = "导出为可读 JSON 文件，便于分享分类结构或迁移书架标签。隐藏书籍及专属标签不会包含在内。",
            confirmText = "导出",
            dismissText = "取消",
            closeOnConfirm = true,
            onDismissRequest = { showExportDialog = false },
            onConfirm = {
                showExportDialog = false
                viewModel.exportTags(includeBookAssignments = includeBooks)
            },
        ) {
            SettingGroup {
                SwitchRow(
                    title = "包含书籍关联",
                    subtitle = "附带可见书架的书名、作者与标签对应关系",
                    checked = includeBooks,
                    onCheckedChange = { includeBooks = it },
                    position = SettingGroupPosition.Alone,
                    compact = true,
                )
            }
        }
    }

    importPreview?.let { preview ->
        val summary = buildString {
            append("将增量导入，不删除、不覆盖已有标签：\n")
            append("· 新增分组：${preview.newGroupCount} 个\n")
            append("· 新增标签：${preview.newTagCount} 个（已有复用 ${preview.existingTagCount} 个）")
            if (preview.bundle.bookAssignments.isNotEmpty()) {
                append("\n· 书籍关联：命中当前书架 ${preview.matchedBookCount} 本")
                if (preview.unmatchedBookCount > 0) {
                    append("（未找到 ${preview.unmatchedBookCount} 本）")
                }
            }
        }
        AppAlertDialog(
            title = "导入标签",
            text = summary,
            confirmText = "导入",
            dismissText = "取消",
            closeOnConfirm = true,
            onDismissRequest = viewModel::dismissImportPreview,
            onConfirm = viewModel::confirmImport,
        )
    }

    if (showCreateGroup) {
        TextInputDialog(
            title = "新建标签组",
            placeholder = "例如：题材、进度、节奏",
            initialValue = "",
            confirmText = "创建",
            onDismiss = { showCreateGroup = false },
            onConfirm = viewModel::createGroup,
        )
    }

    renameGroupTarget?.let { group ->
        TextInputDialog(
            title = "重命名标签组",
            placeholder = "输入标签组名称",
            initialValue = group.name,
            confirmText = "保存",
            onDismiss = { renameGroupTarget = null },
            onConfirm = { name, result -> viewModel.renameGroup(group.id, name, result) },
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
            onConfirm = { name, result -> viewModel.renameTag(tag.id, name, result) },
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
                        "删除后，组内标签将移至未分组。"
                    } else {
                        "当前列表中有 ${group.tags.size} 个该组标签。可选择一并删除，其他标签将移至未分组。"
                    },
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                PrimaryButton(
                    text = if (group.tags.isEmpty()) "删除标签组" else "仅删分组（标签移至未分组）",
                    onClick = { dismiss { viewModel.deleteGroup(group.id) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (group.tags.isNotEmpty()) {
                    SecondaryButton(
                        text = "连同这 ${group.tags.size} 个标签一起删除",
                        onClick = {
                            val confirmedIds = group.tags.mapTo(mutableSetOf()) { it.id }
                            dismiss { viewModel.deleteGroup(group.id, confirmedIds) }
                        },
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
private fun ReorderTagsSheet(
    section: TagGroupSection,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    val initialIds = remember(section.id, section.tags) { section.tags.map { it.id } }
    val items = remember(section.id) {
        mutableStateListOf<VisibleTagItem>().apply { addAll(section.tags) }
    }
    var askDiscard by remember(section.id) { mutableStateOf(false) }
    var discarding by remember(section.id) { mutableStateOf(false) }
    var draggingId by remember(section.id) { mutableStateOf<String?>(null) }
    var dragOffsetY by remember(section.id) { mutableFloatStateOf(0f) }
    val listState = rememberLazyListState()
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var autoScrollJob by remember(section.id) { mutableStateOf<Job?>(null) }

    val dirty = items.map { it.id } != initialIds
    val guarded = dirty && !discarding
    val motionOn = animationsEnabled()
    val motion = AppTheme.motionScheme

    fun stopDrag() {
        autoScrollJob?.cancel()
        autoScrollJob = null
        draggingId = null
        dragOffsetY = 0f
    }

    fun stepSwapIfNeeded(activeId: String) {
        val currentIdx = items.indexOfFirst { it.id == activeId }
        if (currentIdx < 0) return
        val visible = listState.layoutInfo.visibleItemsInfo
        val currentInfo = visible.firstOrNull { it.key == activeId } ?: return
        val draggedCenter = currentInfo.offset + currentInfo.size / 2f + dragOffsetY

        // 向下越过下一行中线 -> 交换并补偿偏移，让行紧贴手指不跳动
        if (dragOffsetY > 0f && currentIdx < items.lastIndex) {
            val nextInfo = visible.firstOrNull { it.index == currentIdx + 1 }
            if (nextInfo != null && draggedCenter > nextInfo.offset + nextInfo.size / 2f) {
                val moved = items.removeAt(currentIdx)
                items.add(currentIdx + 1, moved)
                dragOffsetY -= (nextInfo.offset - currentInfo.offset).toFloat()
                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                return
            }
        }
        // 向上越过上一行中线 -> 交换并补偿偏移
        if (dragOffsetY < 0f && currentIdx > 0) {
            val prevInfo = visible.firstOrNull { it.index == currentIdx - 1 }
            if (prevInfo != null && draggedCenter < prevInfo.offset + prevInfo.size / 2f) {
                val moved = items.removeAt(currentIdx)
                items.add(currentIdx - 1, moved)
                dragOffsetY -= (prevInfo.offset - currentInfo.offset).toFloat()
                haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
            }
        }
    }

    fun updateAutoScroll(activeId: String) {
        val layout = listState.layoutInfo
        val info = layout.visibleItemsInfo.firstOrNull { it.key == activeId } ?: return
        val top = info.offset + dragOffsetY
        val bottom = top + info.size
        val edgeZone = 96f
        val velocity = when {
            top < layout.viewportStartOffset + edgeZone && listState.canScrollBackward -> -14f
            bottom > layout.viewportEndOffset - edgeZone && listState.canScrollForward -> 14f
            else -> 0f
        }
        if (velocity == 0f) {
            autoScrollJob?.cancel()
            autoScrollJob = null
        } else if (autoScrollJob?.isActive != true) {
            autoScrollJob = scope.launch {
                while (draggingId == activeId) {
                    val consumed = listState.scrollBy(velocity)
                    if (consumed == 0f) break
                    dragOffsetY += consumed
                    stepSwapIfNeeded(activeId)
                    delay(16L)
                }
            }
        }
    }

    AppBottomSheet(
        title = "调整「${section.name}」顺序",
        padNavigationBar = false,
        // 拖动期间临时禁掉面板下滑关闭，避免拖动标签时把整个面板拽下去
        allowDismiss = !guarded && draggingId == null,
        onDismissRequest = onDismiss,
        startAction = {
            AppIconButton(onClick = { if (guarded) askDiscard = true else dismiss() }) {
                Icon(AppIcons.Close, contentDescription = "关闭")
            }
        },
        endAction = {
            AppIconButton(
                onClick = {
                    val ordered = items.map { it.id }
                    dismiss {
                        if (ordered != initialIds) onSave(ordered)
                    }
                },
            ) {
                Icon(AppIcons.Ok, contentDescription = "保存顺序")
            }
        },
    ) {
        val backState = rememberNavigationEventState(currentInfo = NavigationEventInfo.None)
        NavigationBackHandler(
            state = backState,
            isBackEnabled = guarded,
            onBackCompleted = { askDiscard = true },
        )
        val scheme = MiuixTheme.colorScheme
        val popupGlass = LocalPopupGlass.current
        val pillBg = popupGlass?.pillButtonColor ?: scheme.secondaryVariant
        val pillBorder = popupGlass?.pillButtonBorder ?: scheme.outline.copy(alpha = 0.2f)

        Column(Modifier.fillMaxWidth()) {
            SettingFootnote("按住右侧手柄上下拖动排序，也可点行微调或使用一键重排；点右上角 ✓ 保存。")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = cardMargin(), vertical = Dimens.gapXS),
                horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InteractivePill(
                    onClick = {
                        val sorted = items.sortedWith(
                            compareByDescending<VisibleTagItem> { it.visibleBookCount }.thenBy { it.name },
                        )
                        items.clear()
                        items.addAll(sorted)
                    },
                    containerColor = pillBg,
                    borderColor = pillBorder,
                    cornerRadius = Dimens.chipHeight / 2,
                    minPillHeight = Dimens.chipHeight,
                    contentPadding = PaddingValues(horizontal = Dimens.gapM, vertical = Dimens.gapXS),
                ) {
                    Text("按书本数", style = MiuixTheme.textStyles.footnote1, color = scheme.onSurface)
                }
                InteractivePill(
                    onClick = {
                        val collator = Collator.getInstance(Locale.CHINA)
                        val sorted = items.sortedWith { a, b -> collator.compare(a.name, b.name) }
                        items.clear()
                        items.addAll(sorted)
                    },
                    containerColor = pillBg,
                    borderColor = pillBorder,
                    cornerRadius = Dimens.chipHeight / 2,
                    minPillHeight = Dimens.chipHeight,
                    contentPadding = PaddingValues(horizontal = Dimens.gapM, vertical = Dimens.gapXS),
                ) {
                    Text("按名称 A–Z", style = MiuixTheme.textStyles.footnote1, color = scheme.onSurface)
                }
            }
            CardViewport(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(max = Dimens.sheetListMaxHeight),
                clipBottom = false,
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.pageScroll(),
                    contentPadding = PaddingValues(bottom = sheetBottomInset() + Dimens.gapM),
                    overscrollEffect = null,
                    userScrollEnabled = draggingId == null,
                ) {
                    itemsIndexed(items, key = { _, tag -> tag.id }) { index, tag ->
                        var rowMenuOpen by remember(tag.id) { mutableStateOf(false) }
                        val isDragging = draggingId == tag.id
                        Box(
                            modifier = Modifier
                                .zIndex(if (isDragging) 1f else 0f)
                                .graphicsLayer {
                                    if (isDragging) {
                                        translationY = dragOffsetY
                                        scaleX = 1.015f
                                        scaleY = 1.015f
                                    }
                                }
                                .animateItem(
                                    fadeInSpec = if (motionOn) motion.defaultEffectsSpec() else null,
                                    // 正在被手指拖着的那一行直接跟手位移，不叠加布局插值，避免拖动手感发飘
                                    placementSpec = if (motionOn && !isDragging) motion.defaultSpatialSpec() else null,
                                    fadeOutSpec = if (motionOn) motion.fastEffectsSpec() else null,
                                )
                                .groupedCardItem(index, items.size),
                        ) {
                            ContentListItem(
                                onClick = { if (draggingId == null) rowMenuOpen = true },
                                selected = isDragging,
                                contentPadding = ContentListDefaults.MediaPadding,
                                colors = if (isDragging) ContentListDefaults.colors() else ContentListDefaults.plainColors(),
                                leadingContent = {
                                    Text(
                                        text = "${index + 1}",
                                        style = MiuixTheme.textStyles.footnote1,
                                        color = scheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                },
                                supportingContent = {
                                    Text("${tag.visibleBookCount} 本", style = ContentListDefaults.supportingStyle)
                                },
                                trailingContent = {
                                    DragGripHandle(
                                        color = if (isDragging) scheme.primary else scheme.onSurfaceVariantSummary,
                                        contentDescription = "拖动调整「${tag.name}」顺序",
                                        modifier = Modifier.pointerInput(tag.id) {
                                            detectDragGestures(
                                                onDragStart = {
                                                    draggingId = tag.id
                                                    dragOffsetY = 0f
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                },
                                                onDragEnd = { stopDrag() },
                                                onDragCancel = { stopDrag() },
                                                onDrag = { change, dragAmount ->
                                                    change.consume()
                                                    dragOffsetY += dragAmount.y
                                                    stepSwapIfNeeded(tag.id)
                                                    updateAutoScroll(tag.id)
                                                },
                                            )
                                        },
                                    )
                                },
                            ) {
                                Text(tag.name, style = ContentListDefaults.titleStyle)
                            }
                            AppDropdownMenu(
                                expanded = rowMenuOpen,
                                onDismissRequest = { rowMenuOpen = false },
                                items = buildList {
                                    if (index > 0) {
                                        add(
                                            AppMenuItem("上移一位", onClick = {
                                                val moved = items.removeAt(index)
                                                items.add(index - 1, moved)
                                            }),
                                        )
                                        add(
                                            AppMenuItem("移至最前", onClick = {
                                                val moved = items.removeAt(index)
                                                items.add(0, moved)
                                            }),
                                        )
                                    }
                                    if (index < items.lastIndex) {
                                        add(
                                            AppMenuItem("下移一位", onClick = {
                                                val moved = items.removeAt(index)
                                                items.add(index + 1, moved)
                                            }),
                                        )
                                        add(
                                            AppMenuItem("移至最后", onClick = {
                                                val moved = items.removeAt(index)
                                                items.add(moved)
                                            }),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
            if (askDiscard) {
                AppAlertDialog(
                    onDismissRequest = { askDiscard = false },
                    title = "放弃排序调整？",
                    text = "组内顺序改动尚未保存。",
                    confirmText = "放弃",
                    dismissText = "继续调整",
                    closeOnConfirm = true,
                    onConfirm = {
                        askDiscard = false
                        discarding = true
                        dismiss()
                    },
                )
            }
        }
    }
}

/** 48dp 触控区的三横线拖动手柄，供组内标签排序直接按住拖动。 */
@Composable
private fun DragGripHandle(
    color: Color,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(Dimens.touchTarget)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(width = Dimens.iconSm, height = Dimens.gapM + Dimens.strokeThick)) {
            val stroke = Dimens.strokeThick.toPx()
            val ys = floatArrayOf(stroke / 2f, size.height / 2f, size.height - stroke / 2f)
            for (y in ys) {
                drawLine(
                    color = color,
                    start = Offset(stroke / 2f, y),
                    end = Offset(size.width - stroke / 2f, y),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                )
            }
        }
    }
}

@Composable
private fun TextInputDialog(
    title: String,
    placeholder: String,
    initialValue: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: (String, (String?) -> Unit) -> Unit,
) {
    var text by remember(initialValue) { mutableStateOf(initialValue) }
    var saving by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    AppAlertDialog(
        title = title,
        confirmText = confirmText,
        dismissText = "取消",
        confirmEnabled = text.isNotBlank() && !saved,
        confirmLoading = saving,
        dismissEnabled = !saving && !saved,
        dismissRequested = saved,
        onDismissRequest = onDismiss,
        onConfirm = {
            if (!saving && !saved) {
                saving = true
                error = null
                onConfirm(text.trim()) { failure ->
                    saving = false
                    error = failure
                    saved = failure == null
                }
            }
        },
    ) {
        CompactTextField(
            value = text,
            onValueChange = {
                text = it.replace('\n', ' ').replace('\r', ' ')
                error = null
            },
            placeholder = placeholder,
            modifier = Modifier.fillMaxWidth(),
            readOnly = saving || saved,
            onDone = LocalDialogConfirm.current,
            isError = error != null,
        )
        error?.let { Text(it, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.error) }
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
