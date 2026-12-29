package com.radium.inkwell.ui.sourcemanage

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.radium.inkwell.R
import com.radium.inkwell.data.db.entity.BookSourceListItem
import com.radium.inkwell.data.db.entity.CheckStatus
import com.radium.inkwell.data.repo.BookSourceRepository
import com.radium.inkwell.data.repo.BookSourceRepository.SearchKind
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.AppSlider
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.AppToolbar
import com.radium.inkwell.ui.components.SelectionToolbar
import com.radium.inkwell.ui.components.rememberSelectionMode
import com.radium.inkwell.ui.components.BackButton
import com.radium.inkwell.ui.components.BatchAction
import com.radium.inkwell.ui.components.BatchActionBar
import com.radium.inkwell.ui.components.CollectExportShares
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.CompactTextField
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.DeterminateProgressBar
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.GroupFilterChip
import com.radium.inkwell.ui.components.InlineTag
import com.radium.inkwell.ui.components.ListSearchHeader
import com.radium.inkwell.ui.components.LoadingState
import com.radium.inkwell.ui.components.LocalDialogConfirm
import com.radium.inkwell.ui.components.PickerOption
import com.radium.inkwell.ui.components.SegmentedChoice
import com.radium.inkwell.ui.components.SourceGroupDialog
import com.radium.inkwell.ui.components.SpinnerSettingRow
import com.radium.inkwell.ui.components.ToolbarTitle
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.highlightMatches
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.verticalPlus
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.util.isTrustedSourceImport
import com.radium.inkwell.util.parseSourceImportUrl
import com.radium.inkwell.util.sourceUrlFromDeepLink
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun SourceManageScreen(
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
    /** 新建书源（按网址识别），见 SourceWizardScreen */
    onCreate: () -> Unit,
    viewModel: SourceManageViewModel,
    sharedSource: Uri? = null,
    onSharedSourceHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    // 校验已启动。拒绝权限只影响通知栏展示，仍可回到此页停止。
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val sources by viewModel.sources.collectAsStateWithLifecycle()
    val sourcesLoaded by viewModel.sourcesLoaded.collectAsStateWithLifecycle()
    val visible by viewModel.visibleSources.collectAsStateWithLifecycle()
    val ruleInfo by viewModel.ruleInfo.collectAsStateWithLifecycle()
    val selected by viewModel.selected.collectAsStateWithLifecycle()
    val checkProgress by viewModel.checkProgress.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val sort by viewModel.sort.collectAsStateWithLifecycle()
    val groupFilter by viewModel.group.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val failedCount by viewModel.failedCount.collectAsStateWithLifecycle()
    val options by viewModel.options.collectAsStateWithLifecycle()
    val importing by viewModel.importing.collectAsStateWithLifecycle()
    val importPreview by viewModel.importPreview.collectAsStateWithLifecycle()
    val importError by viewModel.importError.collectAsStateWithLifecycle()

    var showCheckOptions by remember { mutableStateOf(false) }
    var showSortPicker by remember { mutableStateOf(false) }
    var showGroupAssign by remember { mutableStateOf(false) }

    // 导出：写到缓存目录后交给系统分享（存网盘、发给别人都行）
    CollectExportShares(viewModel.exportFile, chooserTitle = "导出来源")
    val selection = rememberSelectionMode(
        hasSelection = selected.isNotEmpty(),
        hasItems = visible.isNotEmpty(),
        clearSelection = viewModel::clearSelection,
    )
    val selectionMode = selection.active
    var confirmBatchDelete by remember { mutableStateOf(false) }
    var confirmDeleteInvalid by remember { mutableStateOf(false) }
    val snackbar = rememberAppSnackbarHostState()
    CollectMessages(viewModel.messages, snackbar)
    // 多选态底部操作条占掉的高度（BatchActionBar 量好报上来），垫到列表末尾
    var batchBarHeight by remember { mutableStateOf(0.dp) }
    var showUrlImport by rememberSaveable { mutableStateOf(false) }
    var showImportMenu by remember { mutableStateOf(false) }
    var importUrl by rememberSaveable { mutableStateOf("") }
    var scannedSourceUrl by rememberSaveable { mutableStateOf<String?>(null) }
    val sourceShareOrigin = stringResource(R.string.source_share_origin)
    LaunchedEffect(scannedSourceUrl, sharedSource, importing, importPreview, showUrlImport, sourceShareOrigin) {
        val source = scannedSourceUrl?.let(Uri::parse) ?: sharedSource ?: return@LaunchedEffect
        if (viewModel.importing.value || viewModel.importPreview.value != null || showUrlImport) return@LaunchedEffect
        if (source.scheme == "content") {
            viewModel.importFromFile(source)
        } else {
            val url = source.toString()
            if (isTrustedSourceImport(url, sourceShareOrigin)) {
                viewModel.importFromUrl(url)
            } else {
                importUrl = url
                showUrlImport = true
            }
        }
        if (scannedSourceUrl != null) scannedSourceUrl = null else onSharedSourceHandled()
    }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val content = result.contents?.trim() ?: return@rememberLauncherForActivityResult
        val url = if (content.startsWith("inkwell://")) {
            sourceUrlFromDeepLink(Uri.parse(content))
        } else {
            parseSourceImportUrl(content)?.toString()
        }
        if (url == null) viewModel.messages.emit("这个二维码没有有效的来源链接")
        else scannedSourceUrl = url
    }

    val fileImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { viewModel.importFromFile(it) } }

    val pageColor = settingsPageColor()
    // 有书源时列表上面压着的那一截（搜索、筛选、导入 / 校验进度、失效汇总）。放进顶栏的 bottomContent，
    // 而不是内容区顶上：列表才能从它下面滚过去、和顶栏一起被毛玻璃盖住。两条顶栏都带上它，进出多选高度不变
    val showList = sourcesLoaded && sources.isNotEmpty()
    val listHeader: @Composable () -> Unit = {
        if (showList) {
            SourceListHeader(
                query = query,
                onQueryChange = viewModel::setQuery,
                filter = filter,
                onFilterChange = viewModel::setFilter,
                groups = groups,
                groupFilter = groupFilter,
                onGroupFilterChange = viewModel::setGroupFilter,
                importing = importing,
                checkProgress = checkProgress,
                onCancelCheck = viewModel::cancelCheck,
                failedCount = failedCount,
                onDisableInvalid = viewModel::disableInvalid,
                onDeleteInvalid = { confirmDeleteInvalid = true },
            )
        }
    }
    AppScaffold(
        avoidIme = true,
        // 两条都用窄栏（AppToolbar），不换 AppTopBar 的大标题折叠栏：这页有多选态，
        // 上下文操作栏与常规栏来回切，两者高度不同就会让进出多选像跳了一下
        containerColor = pageColor,
        topBar = {
            if (selectionMode) {
                SelectionToolbar(
                    title = "已选 ${selected.size} 个",
                    containerColor = pageColor,
                    selection = selection,
                    allSelected = remember(visible, selected) {
                        selected.size == visible.size && visible.all { it.id in selected }
                    },
                    onSelectAll = viewModel::selectAll,
                    bottomContent = listHeader,
                )
            } else AppToolbar(
                navigationIcon = { BackButton(onClick = onBack) },
                containerColor = pageColor,
                actions = {
                    if (sources.isNotEmpty() && checkProgress == null) {
                        AppIconButton(onClick = { showCheckOptions = true }) {
                            Icon(AppIcons.Tasks, contentDescription = "校验来源")
                        }
                    }
                    Box {
                        AppIconButton(onClick = { showSortPicker = true }) {
                            Icon(AppIcons.Sort, contentDescription = "排序")
                        }
                        AppDropdownMenu(
                            expanded = showSortPicker,
                            onDismissRequest = { showSortPicker = false },
                            items = SourceSort.entries.map { option ->
                                AppMenuItem(
                                    option.label,
                                    onClick = {
                                        showSortPicker = false
                                        viewModel.setSort(option)
                                    },
                                    selected = option == sort,
                                )
                            },
                        )
                    }
                    Box {
                        AppIconButton(onClick = { showImportMenu = true }) {
                            Icon(AppIcons.Add, contentDescription = "添加来源")
                        }
                        AppDropdownMenu(
                            expanded = showImportMenu,
                            onDismissRequest = { showImportMenu = false },
                            items = listOf(
                                AppMenuItem("从文件导入", onClick = {
                                    showImportMenu = false
                                    fileImportLauncher.launch(
                                        arrayOf("application/json", "text/plain", "application/octet-stream")
                                    )
                                }),
                                AppMenuItem("从网络链接导入", onClick = {
                                    showImportMenu = false
                                    showUrlImport = true
                                }),
                                AppMenuItem("扫码导入", onClick = {
                                    showImportMenu = false
                                    scanLauncher.launch(ScanOptions().apply {
                                        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                        setPrompt("将来源二维码放入框内")
                                        setBeepEnabled(false)
                                        setOrientationLocked(false)
                                    })
                                }, enabled = !importing),
                                // 导入需要现成的来源文件，新建只需一本书的网址
                                AppMenuItem("按书的网址新建", onClick = {
                                    showImportMenu = false
                                    onCreate()
                                }),
                            ),
                        )
                    }
                },
                bottomContent = listHeader,
            ) {
                ToolbarTitle("来源管理")
            }
        },
        snackbarHost = { AppSnackbarHost(snackbar) },
        // 批量动作：高频的四个摆出来（图标在上、字在下），低频的收进「更多」。
        // 校验同普通状态：先挑选项（弹窗按「有选中就只校验选中的」写好了），校验进行中不给
        floatingToolbar = {
            BatchActionBar(
                visible = selection.hasSelection,
                actions = listOf(
                    BatchAction(AppIcons.Ok, "启用", onClick = { viewModel.setEnabledSelected(true) }),
                    BatchAction(AppIcons.Blocklist, "禁用", onClick = { viewModel.setEnabledSelected(false) }),
                    BatchAction(
                        AppIcons.Tasks,
                        "校验",
                        onClick = { showCheckOptions = true },
                        enabled = checkProgress == null,
                    ),
                    BatchAction(AppIcons.Delete, "删除", onClick = { confirmBatchDelete = true }, destructive = true),
                ),
                more = listOf(
                    AppMenuItem("置顶", onClick = viewModel::moveToTop),
                    AppMenuItem("置底", onClick = viewModel::moveToBottom),
                    AppMenuItem("设置分组", onClick = { showGroupAssign = true }),
                    AppMenuItem("导出选中", onClick = viewModel::exportSelected),
                ),
                onHeightChange = { batchBarHeight = it },
            )
        },
    ) { padding ->
        if (!sourcesLoaded) {
            // 库还没读回来：先空着，别闪一下「还没有书源」
        } else if (sources.isEmpty() && importing) {
            // 从空态点了导入：别还对着「还没有书源」干等，几 MB 的合集要解析好几秒
            LoadingState(Modifier.padding(padding), label = "正在导入来源…")
        } else if (sources.isEmpty()) {
            EmptyState(
                icon = AppIcons.Import,
                title = "还没有来源",
                hint = "支持导入 Inkwell 与 Legado（阅读）格式的来源；" +
                    "没有现成来源的网站，可以点右上角「＋」按书的网址新建",
                actionLabel = "从文件导入",
                onAction = {
                    fileImportLauncher.launch(
                        arrayOf("application/json", "text/plain", "application/octet-stream")
                    )
                },
                modifier = Modifier.padding(padding),
            )
        } else if (filter.needsRuleInfo && ruleInfo == null) {
            LoadingState(Modifier.padding(padding), label = "正在读取来源规则…")
        } else {
            // 搜不到 / 筛完是空的：从前就是一个空的列表，一片空白，也没有退出这个筛选的出口
            // （「失效」筛选下把失效源删完就是这样）。只在真的筛了的时候说 —— 没筛却是空的只可能是还没算完
            val narrowed = query.isNotBlank() || filter != SourceFilter.ALL || groupFilter != null
            if (visible.isEmpty() && narrowed) {
                EmptyState(
                    icon = AppIcons.Search,
                    title = "没有符合条件的来源",
                    hint = "换个关键词，或放宽筛选条件",
                    actionLabel = "清除筛选",
                    onAction = viewModel::clearFilters,
                    modifier = Modifier.padding(padding),
                )
            } else LazyColumn(
                // 只让开两侧：顶栏（连同压在下面的搜索、筛选）的高度垫在列表开头，列表滚到毛玻璃下面；
                // 导航栏高度垫在末尾，键盘弹出时由 AppScaffold 调整。
                Modifier
                    .fillMaxSize()
                    .padding(padding.horizontalOnly())
                    .pageScroll(),
                contentPadding = padding.verticalPlus(
                    top = Dimens.gapS,
                    // 多选时底部还压着操作条：最后几行要能滚到它上面
                    bottom = if (selection.hasSelection) batchBarHeight else 0.dp,
                ),
                overscrollEffect = null,
            ) {
                // 一张卡装下整个列表（HyperOS 的灰底白卡），行与行之间不留缝
                itemsIndexed(visible, key = { _, it -> it.id }) { index, source ->
                    val progress = checkProgress
                    val info = ruleInfo?.get(source.id)?.takeIf { it.updatedAt == source.updatedAt }
                    SourceListRow(
                        source = source,
                        origin = info?.origin ?: if (ruleInfo == null) "正在读取站点…" else "站点地址不可用",
                        tag = when (info?.searchKind) {
                            SearchKind.EXPLORE_ONLY -> "仅发现"
                            SearchKind.URL_ONLY -> "无搜索"
                            else -> null
                        },
                        usesNativeRules = info?.usesNativeRules,
                        checkState = when {
                            progress == null -> RowCheck.IDLE
                            source.id in progress.running -> RowCheck.RUNNING
                            progress.isQueued(source.id) -> RowCheck.QUEUED
                            else -> RowCheck.IDLE
                        },
                        selected = source.id in selected,
                        selectionMode = selectionMode,
                        query = query,
                        onClick = {
                            if (selectionMode) viewModel.toggleSelect(source.id)
                            else onOpen(source.id)
                        },
                        // 长按进多选（删除、启停、分组都在多选的底部操作条里）
                        onLongClick = { viewModel.toggleSelect(source.id) },
                        onToggleEnabled = { viewModel.setEnabled(source.id, it) },
                        modifier = Modifier.groupedCardItem(index, visible.size),
                    )
                }
            }
        }
    }

    // 校验前先让人挑选项：正文那步最慢也最容易被站点限流，
    // 只想快速筛一遍死源时关掉它能快好几倍
    if (showCheckOptions) {
        var draft by remember { mutableStateOf(options) }
        val target = if (selected.isEmpty()) sources.size else selected.size
        AppAlertDialog(
            onDismissRequest = { showCheckOptions = false },
            title = "校验 $target 个来源",
            confirmText = "开始校验",
            bodyMaxHeight = Dimens.sheetEditorMaxHeight,
            closeOnConfirm = true,
            onConfirm = {
                viewModel.setOptions(draft)
                showCheckOptions = false
                viewModel.validate(selected)
                if (Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    val prefs = context.getSharedPreferences("source_check", Context.MODE_PRIVATE)
                    if (!prefs.getBoolean("asked_notifications", false)) {
                        prefs.edit().putBoolean("asked_notifications", true).apply()
                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            },
            content = {
                CompactTextField(
                    value = draft.keyword,
                    onValueChange = { draft = draft.copy(keyword = it) },
                    placeholder = "搜索关键词",
                    onDone = LocalDialogConfirm.current,
                )
                Text(
                    "要一个几乎每个站都搜得出结果的常见词",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Text(
                    "校验速度 · 最多同时校验 ${draft.speed.workerLimit} 个来源",
                    style = MiuixTheme.textStyles.footnote1,
                )
                SegmentedChoice(
                    options = CheckSpeed.entries.map { "${it.multiplier} 倍速" },
                    selectedIndex = draft.speed.ordinal,
                    onSelect = { draft = draft.copy(speed = CheckSpeed.entries[it]) },
                )
                CheckItemRow("校验详情页", draft.checkDetail) { draft = draft.copy(checkDetail = it) }
                CheckItemRow("校验目录", draft.checkToc) { draft = draft.copy(checkToc = it) }
                CheckItemRow("校验正文", draft.checkContent) { draft = draft.copy(checkContent = it) }
                Text(
                    "单源超时 ${draft.timeoutMs / 1000} 秒",
                    style = MiuixTheme.textStyles.footnote1,
                )
                AppSlider(
                    value = (draft.timeoutMs / 1000).toFloat(),
                    onValueChange = { draft = draft.copy(timeoutMs = it.toLong() * 1000) },
                    valueRange = 15f..180f,
                    steps = 10,
                    label = "单源超时",
                )
            },
        )
    }

    if (showGroupAssign) {
        SourceGroupDialog(
            onDismiss = { showGroupAssign = false },
            onAssign = viewModel::setGroup,
        )
    }

    if (confirmBatchDelete) {
        AppAlertDialog(
            onDismissRequest = { confirmBatchDelete = false },
            title = "删除来源",
            text = "确定删除选中的 ${selected.size} 个来源吗？",
            confirmText = "删除",
            closeOnConfirm = true,
            onConfirm = {
                confirmBatchDelete = false
                viewModel.deleteSelected()
            },
        )
    }

    if (confirmDeleteInvalid) {
        AppAlertDialog(
            onDismissRequest = { confirmDeleteInvalid = false },
            title = "删除失效来源",
            text = "确定删除全部 $failedCount 个失效来源吗？此操作不可撤销。",
            confirmText = "删除",
            closeOnConfirm = true,
            onConfirm = {
                confirmDeleteInvalid = false
                viewModel.deleteInvalid()
            },
        )
    }

    if (showUrlImport) {
        // 关掉时顺手清空：否则下次再开还躺着上次的链接，像「改不动」
        fun dismissUrlImport() {
            showUrlImport = false
            importUrl = ""
        }
        AppAlertDialog(
            onDismissRequest = { dismissUrlImport() },
            title = "从 URL 导入来源",
            text = "支持 Inkwell 与 Legado（阅读）格式的来源 JSON 链接",
            confirmText = "预览",
            confirmEnabled = importUrl.isNotBlank(),
            closeOnConfirm = true,
            onConfirm = {
                viewModel.importFromUrl(importUrl)
                dismissUrlImport()
            },
            content = {
                CompactTextField(
                    value = importUrl,
                    onValueChange = { importUrl = it },
                    placeholder = "https://…/sources.json",
                    onDone = LocalDialogConfirm.current,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                )
            },
        )
    }

    importPreview?.let { preview ->
        SourceImportDialog(
            preview = preview,
            groups = groups,
            saving = importing,
            error = importError,
            onDismiss = viewModel::dismissImportPreview,
            onConfirm = viewModel::confirmImport,
        )
    }
}

@Composable
private fun SourceImportDialog(
    preview: BookSourceRepository.ImportPreview,
    groups: List<String>,
    saving: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (String?) -> Unit,
) {
    var selection by remember(preview) { mutableStateOf("original") }
    var newGroup by remember(preview) { mutableStateOf("") }
    val groupOptions = remember(groups) {
        listOf(PickerOption("original", "沿用来源自带分组")) +
            groups.map { PickerOption("group:$it", it) } +
            listOf(PickerOption("none", "不分组"), PickerOption("new", "新建分组…"))
    }
    val reasons = remember(preview) {
        preview.skipped.groupingBy { it.substringAfterLast(": ", it) }.eachCount()
    }
    AppAlertDialog(
        title = "确认导入来源",
        onDismissRequest = onDismiss,
        confirmText = if (preview.count > 0) "导入 ${preview.count} 个来源" else "知道了",
        dismissText = "取消".takeIf { preview.count > 0 },
        confirmEnabled = selection != "new" || newGroup.isNotBlank(),
        confirmLoading = saving,
        onConfirm = {
            val group = when (selection) {
                "original" -> null
                "none" -> ""
                "new" -> newGroup.trim()
                else -> selection.removePrefix("group:")
            }
            onConfirm(group)
        },
        content = {
            Text(
                "新增 ${preview.added}　更新 ${preview.updated}　跳过 ${preview.skipped.size}",
                style = MiuixTheme.textStyles.body2,
            )
            if (preview.added > 0) {
                SpinnerSettingRow(
                    title = "新增来源分组",
                    options = groupOptions,
                    selectedId = selection,
                    onSelect = { selection = it.id },
                    enabled = !saving,
                )
                if (selection == "new") {
                    CompactTextField(
                        value = newGroup,
                        onValueChange = { newGroup = it.take(40) },
                        placeholder = "输入分组名称",
                        onDone = LocalDialogConfirm.current,
                    )
                }
            }
            if (preview.updated > 0) {
                Text("同地址的来源会更新规则，沿用本机分组。", style = MiuixTheme.textStyles.footnote1)
            }
            for ((reason, count) in reasons) {
                Text("$count 条 · $reason", style = MiuixTheme.textStyles.footnote1)
            }
            error?.let {
                Text(
                    "导入失败：$it",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.error,
                )
            }
        },
    )
}

/**
 * 列表上面压着的那一截：搜索、筛选 chip、导入 / 校验进度、失效汇总。放在顶栏的 bottomContent 里（见调用处）。
 */
@Composable
private fun SourceListHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    filter: SourceFilter,
    onFilterChange: (SourceFilter) -> Unit,
    groups: List<String>,
    groupFilter: String?,
    onGroupFilterChange: (String?) -> Unit,
    importing: Boolean,
    checkProgress: CheckProgress?,
    onCancelCheck: () -> Unit,
    failedCount: Int,
    onDisableInvalid: () -> Unit,
    onDeleteInvalid: () -> Unit,
) {
    Column {
        // 几百个书源，没有搜索和筛选就只能一路滑
        ListSearchHeader(
            query = query,
            onQueryChange = onQueryChange,
            placeholder = "搜索来源名称或网址",
            filters = SourceFilter.entries.map { it.label },
            selectedFilter = SourceFilter.entries.indexOf(filter),
            onFilterChange = { onFilterChange(SourceFilter.entries[it]) },
            trailing = if (groups.isNotEmpty()) {
                { GroupFilterChip(groups, groupFilter, onGroupFilterChange) }
            } else {
                null
            },
        )
        // 导入进行中：几 MB 的合集要解析好几秒，没有这一行就像没点上
        if (importing) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Dimens.listHorizontal, vertical = Dimens.listVertical),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
            ) {
                AppLoadingIndicator(size = Dimens.buttonSpinner)
                Text("正在导入来源…", style = MiuixTheme.textStyles.footnote1)
            }
        }
        // 校验进度：一次几百个源，得让人看到还剩多少、这一轮已经坏了几个，并且能中断。
        // 文字和「停止」一行、下面一条通栏细进度条（同换源面板的概况行）；从前进度条夹在文字和「停止」之间，
        // 「停止」上下都对不齐
        checkProgress?.let { p ->
            Row(
                Modifier.fillMaxWidth().padding(start = Dimens.listHorizontal, end = TRAILING_BUTTON_END),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    buildAnnotatedString {
                        append("已校验 ${p.done} / ${p.total} · 进行中 ${p.running.size}")
                        if (p.failed > 0) {
                            append(" · ")
                            withStyle(SpanStyle(color = MiuixTheme.colorScheme.error)) { append("失效 ${p.failed}") }
                        }
                    },
                    style = MiuixTheme.textStyles.footnote1,
                    modifier = Modifier.weight(1f),
                )
                AppTextButton("停止", onClick = onCancelCheck)
            }
            DeterminateProgressBar(
                progress = if (p.total == 0) 0f else p.done.toFloat() / p.total,
                modifier = Modifier.padding(start = Dimens.listHorizontal, end = Dimens.listHorizontal, bottom = Dimens.gapXS),
            )
        }
        // 校验完最想干的事。禁用放在删除前面：删是不可逆的，而站点抽风、临时封 IP
        // 都会造成一次性的"失效"，禁用了还能改天再校验一次
        if (checkProgress == null && failedCount > 0) {
            Row(
                Modifier.fillMaxWidth().padding(start = Dimens.listHorizontal, end = TRAILING_BUTTON_END),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "失效 $failedCount 个",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                AppTextButton("只看失效", onClick = { onFilterChange(SourceFilter.FAILED) })
                AppTextButton("禁用", onClick = onDisableInvalid)
                AppTextButton(
                    text = "删除",
                    onClick = onDeleteInvalid,
                    contentColor = MiuixTheme.colorScheme.error,
                )
            }
        }
    }
}

/** 一行在这一轮校验里的位置。不在校验时都是 [IDLE] */
private enum class RowCheck {
    IDLE,
    /** 正在跑：就地转圈 */
    RUNNING,
    /** 排队还没轮到：行上是上一次的结果，变淡 */
    QUEUED,
}

@Composable
private fun SourceListRow(
    source: BookSourceListItem,
    origin: String,
    /** 没有搜索规则的源挂在标题后的标签：「仅发现」「无搜索」；能搜索的为 null */
    tag: String?,
    usesNativeRules: Boolean?,
    checkState: RowCheck,
    selected: Boolean,
    selectionMode: Boolean,
    /** 搜索词：名称、网址里命中的字标强调色（同净化替换） */
    query: String,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = MiuixTheme.colorScheme.primary
    // 行尾：平时是启用开关；多选时换成勾选框（HyperOS 编辑模式的勾在行尾，与书架列表一致）。
    // 从前平时行尾是「删除图标 + 开关」，48dp 的垃圾桶紧挨着开关，挤，也容易手滑点到 —— 删除走多选。
    // 勾选框纯展示：整行是一个复选语义目标（ContentListItem 的 checked 重载），框自己不可点，读屏不会多一个焦点
    val trailing: @Composable () -> Unit = if (selectionMode) {
        {
            Checkbox(
                state = ToggleableState(selected),
                onClick = null,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    } else {
        {
            Switch(
                checked = source.enabled,
                onCheckedChange = onToggleEnabled,
                // 行尾开关自己是一个焦点，得有名字：只念「开关，已开启」听不出开的是哪个源
                modifier = Modifier.semantics { contentDescription = "启用「${source.name}」" },
            )
        }
    }
    val supporting: @Composable () -> Unit = {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    remember(source.id, origin, query, accent) {
                        val showId = query.isNotBlank() && source.id.startsWith(com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX) &&
                            source.id.contains(query, true) && !origin.contains(query, true)
                        highlightMatches(if (showId) source.id else origin, query, accent)
                    },
                    style = ContentListDefaults.supportingStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (usesNativeRules != null) {
                    InlineTag(
                        text = when {
                            source.id.startsWith(com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX) -> "原生 V1"
                            usesNativeRules -> "本机转换"
                            else -> SourceFilter.LEGADO.label
                        },
                        neutral = true,
                    )
                }
            }
            // 没有搜索规则的源一步都没校验（库里只记了一句「不校验搜索」）：不写状态，标题后的标签已经说清了。
            // 从前它们和「可用」一样打蓝勾，十几个字每个这类源重复一遍
            CheckStatusLine(
                source = source,
                state = checkState,
                searchless = tag != null || CheckMessages.skippedSearch(source.checkMessage),
            )
        }
    }
    val headline: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                remember(source.name, query, accent) { highlightMatches(source.name, query, accent) },
                style = ContentListDefaults.titleStyle,
                maxLines = 1,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (tag != null) InlineTag(tag)
        }
    }

    if (selectionMode) {
        ContentListItem(
            checked = selected,
            onCheckedChange = { onClick() },
            onLongClick = onLongClick,
            modifier = modifier,
            // 勾没勾只看行尾的勾选框，行不变色（同书架列表）
            colors = ContentListDefaults.plainColors(),
            trailingContent = trailing,
            supportingContent = supporting,
            content = headline,
        )
    } else {
        ContentListItem(
            onClick = onClick,
            onLongClick = onLongClick,
            modifier = modifier,
            trailingContent = trailing,
            supportingContent = supporting,
            content = headline,
        )
    }
}

/**
 * 行上的校验状态。满屏扫下去只有两种颜色：失效红（✕ + 原因）、正在跑的蓝（就地转圈）；
 * 可用的灰字、不带勾 —— 从前每行一条蓝 ✓，几百个源满屏强调色，真正要处理的红字反倒不显眼。
 * 排队还没轮到的，上一次的结果变淡：分得清哪些是这一轮刚出的、哪些还是旧账。
 * 库里的文案经 [CheckMessages] 重写再显示，旧结果也是新说法。
 */
@Composable
private fun CheckStatusLine(source: BookSourceListItem, state: RowCheck, searchless: Boolean) {
    if (searchless) return
    if (state == RowCheck.RUNNING) {
        Row(
            Modifier.padding(top = Dimens.gapXS),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS),
        ) {
            AppLoadingIndicator(size = Dimens.buttonSpinner)
            Text(
                "正在校验…",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        return
    }
    if (source.checkStatus == CheckStatus.UNCHECKED) return
    val ok = source.checkStatus == CheckStatus.OK
    val color = if (ok) MiuixTheme.colorScheme.onSurfaceVariantSummary else MiuixTheme.colorScheme.error
    Row(
        Modifier
            .padding(top = Dimens.gapXS)
            .alpha(if (state == RowCheck.QUEUED) STALE_ALPHA else 1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS),
    ) {
        if (!ok) {
            Icon(AppIcons.Close, contentDescription = null, Modifier.size(Dimens.iconSm), tint = color)
        }
        Text(
            if (ok) {
                CheckMessages.okLine(source.respondTime, source.checkMessage)
            } else {
                CheckMessages.display(source.checkMessage)
            },
            style = MiuixTheme.textStyles.footnote1,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 对话框已提供外边距。整行承接点击并报告开关状态，行尾开关只做展示。 */
@Composable
private fun CheckItemRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    BasicComponent(
        modifier = Modifier
            .heightIn(min = Dimens.touchTarget)
            .semantics { toggleableState = ToggleableState(checked) },
        insideMargin = PaddingValues(0.dp),
        endActions = { Switch(checked = checked, onCheckedChange = null) },
        onClick = { onChange(!checked) },
        role = Role.Switch,
    ) {
        Text(label, style = MiuixTheme.textStyles.body2)
    }
}

/** 排队还没轮到的行：上一次的结果淡到这个程度（同禁用态的 0.38） */
private const val STALE_ALPHA = 0.38f

/**
 * 行尾是文字按钮的那一行（「停止」「删除」）右边只留这么多：按钮自带 gapM 的左右内边距，
 * 4 + 12 = 16，按钮的字和上面的搜索框、下面通栏进度条的右端对齐
 */
private val TRAILING_BUTTON_END = Dimens.gapXS
