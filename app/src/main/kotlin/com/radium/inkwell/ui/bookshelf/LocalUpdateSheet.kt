package com.radium.inkwell.ui.bookshelf

import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.repo.LocalBookUpdate
import com.radium.inkwell.data.repo.WatchedFolder
import com.radium.inkwell.ui.components.AppAlertDialog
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
import com.radium.inkwell.ui.components.SearchField
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.SheetPageHeader
import com.radium.inkwell.ui.components.SheetPages
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.sheetBottomInset
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 手动检查只找书架上的书，选一次目录不会改变自动扫描配置。 */
@Composable
internal fun LocalUpdateSourcesSheet(
    folders: List<WatchedFolder>,
    onPickFiles: () -> Unit,
    onPickFolder: () -> Unit,
    onCheckFolder: (Uri) -> Unit,
    onDismiss: () -> Unit,
) {
    AppBottomSheet(
        title = "检查本地更新",
        onDismissRequest = onDismiss,
        padNavigationBar = false,
        startAction = { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } },
    ) {
        CardViewport(Modifier.heightIn(max = Dimens.sheetListMaxHeight)) {
            LazyColumn(
                modifier = Modifier.pageScroll(),
                contentPadding = PaddingValues(bottom = sheetBottomInset() + Dimens.gapM),
                overscrollEffect = null,
            ) {
                item {
                    SettingFootnote("只检查书架上的同名、同格式本地书。不会导入新书，也不会改动所选文件。")
                    SettingGroup {
                        SettingRow(
                            title = "选择文件", subtitle = "可多选",
                            onClick = { dismiss(onPickFiles) }, position = SettingGroupPosition.First,
                        )
                        SettingRow(
                            title = "选择文件夹", subtitle = "包含子文件夹",
                            onClick = { dismiss(onPickFolder) }, position = SettingGroupPosition.Last,
                        )
                    }
                }
                if (folders.isNotEmpty()) item { SectionHeader("已授权目录") }
                itemsIndexed(folders, key = { _, folder -> folder.uri }) { i, folder ->
                    ContentListItem(
                        onClick = { dismiss { onCheckFolder(Uri.parse(folder.uri)) } },
                        modifier = Modifier.groupedCardItem(i, folders.size),
                        supportingContent = {
                            if (!folder.enabled) Text("仅检查这一次，自动扫描仍暂停", style = ContentListDefaults.supportingStyle)
                        },
                    ) { Text(folder.name, style = ContentListDefaults.titleStyle) }
                }
            }
        }
    }
}

/** 书架、详情和外部打开共用。检查可以取消，提交过程中锁住退出和重复提交。 */
@Composable
internal fun LocalUpdateSheet(controller: LocalUpdateController) {
    // 窗口退到后台时也要及时撤下变成隐藏书的摘录，避免恢复时先闪一帧旧对照。
    val current by controller.state.collectAsState()
    val state = current ?: return
    val running = state.busy || state.applying
    val preview = !running && state.items.isNotEmpty()
    AppBottomSheet(
        onDismissRequest = controller::dismiss,
        allowDismiss = !state.applying,
        padNavigationBar = !preview,
        title = when {
            preview -> null
            state.applying -> "正在替换"
            else -> "检查本地更新"
        },
        startAction = if (state.applying || preview) null else {
            { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } }
        },
    ) {
        when {
            running -> LoadingState(Modifier.heightIn(max = Dimens.sheetListMaxHeight), label = state.status)
            // SheetPages 退场会保留上一个详情到动画结束；候选失效时一并销毁详情和确认框。
            preview -> key(state.items) { UpdateReview(state, onClose = { dismiss() }, onApply = controller::apply) }
            else -> {
                SettingFootnote(state.status.ifBlank { "没有发现可替换的本地书。" })
                PrimaryButton(
                    "完成", onClick = { dismiss() },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = cardMargin(), vertical = Dimens.gapM),
                )
            }
        }
    }
}

/** 选择的是「原书、文件」这一对。目录可能同时有同一本的两个版本，反过来同名书也可能有多本。 */
private class UpdateChoices(items: List<LocalBookUpdate>) {
    private val byKey = items.associateBy { it.key }
    private val books = items.groupingBy { it.book.id }.eachCount()
    private val files = items.groupingBy { it.uri }.eachCount()
    val selected = mutableStateMapOf<String, Int>()
    val chapters = mutableStateMapOf<String, Int>()

    fun conflict(item: LocalBookUpdate): String? = when {
        books.getValue(item.book.id) > 1 -> "同一本书只能选一个文件"
        files.getValue(item.uri) > 1 -> "同一个文件只能替换一本书"
        else -> null
    }

    fun select(item: LocalBookUpdate, chapter: Int) {
        // 先留出位置再写入。单选只影响与本行共享原书或文件的选择。
        selected.keys.filter { key ->
            val other = byKey.getValue(key)
            item.book.id == other.book.id || item.uri == other.uri
        }.forEach { selected.remove(it) }
        selected[item.key] = chapter
    }

    fun plan(): Map<LocalBookUpdate, Int> = selected.mapKeys { (key, _) -> byKey.getValue(key) }
}

@Composable
private fun UpdateReview(
    state: LocalUpdateState,
    onClose: () -> Unit,
    onApply: (Map<LocalBookUpdate, Int>) -> Unit,
) {
    val items = state.items
    val single = items.singleOrNull()
    val choices = remember(items) { UpdateChoices(items) }
    val list = rememberLazyListState()
    var detail by remember(items) { mutableStateOf(single) }
    var confirm by remember(items) { mutableStateOf<Map<LocalBookUpdate, Int>?>(null) }
    SheetPages(
        page = detail, root = single,
        onBack = { detail = null },
        background = MiuixTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth().heightIn(max = Dimens.sheetEditorMaxHeight),
        wrapContentHeight = true,
    ) { item ->
        if (item == null) {
            UpdateList(
                state, choices, list, onClose, onCompare = { detail = it },
                onConfirm = { confirm = choices.plan() },
            )
        } else {
            UpdateComparison(
                item, status = if (single != null) state.status else choices.conflict(item).orEmpty(),
                single = single != null,
                initialPosition = choices.chapters[item.key] ?: item.mappedChapter,
                onBack = { if (single == null) detail = null else onClose() },
                onChoose = { index ->
                    if (single != null) {
                        confirm = mapOf(item to index)
                    } else {
                        if (item.mappedChapter == null) choices.chapters[item.key] = index
                        choices.select(item, index)
                        detail = null
                    }
                },
            )
        }
    }
    confirm?.let { plan ->
        AppAlertDialog(
            title = "替换 ${plan.size} 本书？",
            text = buildString {
                plan.keys.singleOrNull()?.let { append("将用「${it.fileName}」替换「${it.book.displayTitle}」。\n") }
                append("只更新应用内的副本，保留标签、替换规则和书签。")
                if (plan.keys.any { it.identityDiffers() }) append("\n所选文件的书名或作者与原书不同，请确认是同一本书。")
                val shorter = plan.keys.count { it.chapters.size < it.oldCount }
                if (shorter > 0) append("\n其中 ${shorter} 本的章节数会减少。")
                val manual = plan.keys.count { it.mappedChapter == null }
                if (manual > 0) append("\n${manual} 本将从手选章节的开头继续阅读。")
                val unresolved = plan.keys.sumOf { it.unresolved }
                if (unresolved > 0) append("\n${unresolved} 个书签只能保留摘录，无法跳转。")
            },
            confirmText = "确认替换",
            closeOnConfirm = true,
            onDismissRequest = { confirm = null },
            onConfirm = { confirm = null; onApply(plan) },
        )
    }
}

@Composable
private fun Modifier.updateFooter() = fillMaxWidth().padding(horizontal = cardMargin())
    .padding(top = Dimens.gapM, bottom = sheetBottomInset() + Dimens.gapM)

@Composable
private fun UpdateList(
    state: LocalUpdateState,
    choices: UpdateChoices,
    list: LazyListState,
    onClose: () -> Unit,
    onCompare: (LocalBookUpdate) -> Unit,
    onConfirm: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        SheetPageHeader("本地更新", onBack = onClose)
        CardViewport(modifier = Modifier.weight(1f, fill = false), clipBottom = true) {
            LazyColumn(state = list, modifier = Modifier.pageScroll(), overscrollEffect = null) {
                item {
                    if (state.status.isNotBlank()) SettingFootnote(state.status)
                    SettingFootnote("文件有变化，未必是新版。请先对照，再勾选需要替换的书。", Modifier.padding(bottom = Dimens.gapS))
                }
                itemsIndexed(state.items, key = { _, item -> item.key }) { i, item ->
                    val checked = item.key in choices.selected
                    val position = choices.chapters[item.key] ?: item.mappedChapter
                    val conflict = choices.conflict(item)
                    ContentListItem(
                        checked = checked,
                        onCheckedChange = { on ->
                            when {
                                !on -> choices.selected.remove(item.key)
                                position == null || conflict != null -> onCompare(item)
                                else -> choices.select(item, position)
                            }
                        },
                        modifier = Modifier.groupedCardItem(i, state.items.size),
                        colors = ContentListDefaults.plainColors(),
                        contentPadding = ContentListDefaults.MediaPadding,
                        leadingContent = {
                            Checkbox(
                                state = ToggleableState(checked), onClick = null,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        },
                        supportingContent = {
                            Text(
                                item.fileLabel(), style = ContentListDefaults.supportingStyle,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                buildString {
                                    append("${item.oldCount} 章 → ${item.chapters.size} 章")
                                    if (position == null) append(" · 需选续读章节")
                                    else if (checked && item.mappedChapter == null) append("\n从第 ${position + 1} 项续读")
                                    if (item.unresolved > 0) append(" · ${item.unresolved} 个书签无法定位")
                                    if (conflict != null) {
                                        append("\n原位置 · 目录第 ${item.book.readChapterIndex + 1} 项")
                                        append("\n$conflict")
                                    }
                                },
                                style = ContentListDefaults.supportingStyle,
                            )
                        },
                        trailingContent = { AppTextButton("对照", onClick = { onCompare(item) }) },
                    ) {
                        Text(
                            item.book.displayTitle, style = ContentListDefaults.titleStyle,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        val count = choices.selected.size
        PrimaryButton(
            if (count == 0) "替换所选" else "替换所选（$count）",
            enabled = count > 0, onClick = onConfirm, modifier = Modifier.updateFooter(),
        )
    }
}

private fun LocalBookUpdate.fileLabel() = if (folder.isBlank()) fileName else "$folder / $fileName"

/** 详情页允许手动选择改过名的文件，仍以入库原名核对，避免自定义显示名触发误报。 */
private fun LocalBookUpdate.identityDiffers() = book.title.trim() != fileTitle.trim() ||
    (book.author.isNotBlank() && fileAuthor.isNotBlank() && book.author.trim() != fileAuthor.trim())

@Composable
private fun UpdateComparison(
    item: LocalBookUpdate,
    status: String,
    single: Boolean,
    initialPosition: Int?,
    onBack: () -> Unit,
    onChoose: (Int) -> Unit,
) {
    var picking by remember(item.key) { mutableStateOf(false) }
    var position by remember(item.key) { mutableStateOf(initialPosition) }
    val list = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val finishPicking = {
        keyboard?.hide()
        focus.clearFocus(force = true)
        picking = false
    }
    SheetPages(
        page = picking, root = false, onBack = finishPicking,
        background = MiuixTheme.colorScheme.background,
        modifier = Modifier.fillMaxWidth(),
        wrapContentHeight = true,
    ) { chooseChapter ->
        if (chooseChapter) {
            ChooseUpdateChapter(
                item, selected = position, onBack = finishPicking,
                onChoose = { position = it; finishPicking() },
            )
        } else {
            Column(Modifier.fillMaxWidth()) {
                SheetPageHeader("版本对照", onBack = onBack)
                CardViewport(modifier = Modifier.weight(1f, fill = false), clipBottom = true) {
                    LazyColumn(state = list, modifier = Modifier.pageScroll(), overscrollEffect = null) {
                        item {
                            if (status.isNotBlank()) SettingFootnote(status)
                            if (item.identityDiffers()) SettingFootnote("书名或作者有变化。请确认这是同一本书，替换后仍使用原书架信息。")
                            UpdateVersions(item)
                            SettingFootnote(item.directoryChange())
                            if (item.book.type == BookType.LOCAL_EPUB) {
                                SettingFootnote("EPUB 按正文分节对照，章节数可能与书内目录不同。")
                            }
                        }
                        item {
                            val target = position
                            val mapped = item.mappedChapter != null
                            SettingGroup {
                                SettingRow(
                                    title = if (item.unread) "原书开头" else "原阅读位置",
                                    subtitle = listOf(item.oldChapter, item.oldExcerpt).filter { it.isNotBlank() }.joinToString("\n"),
                                    position = SettingGroupPosition.First,
                                )
                                SettingRow(
                                    title = when {
                                        target == null -> "选择续读章节"
                                        item.unread -> "新书开头"
                                        else -> "替换后继续阅读"
                                    },
                                    subtitle = when {
                                        target == null -> "无法自动定位，需在新目录中选择章节"
                                        mapped -> listOf(item.chapters[target], item.newExcerpt).filter { it.isNotBlank() }.joinToString("\n")
                                        else -> "${item.chapters[target]} · 从章首开始"
                                    },
                                    onClick = if (mapped) null else ({ picking = true }),
                                    position = SettingGroupPosition.Last,
                                )
                            }
                            if (item.bookmarkCount > 0) UpdateBookmarkNote(item)
                        }
                    }
                }
                val target = position
                PrimaryButton(
                    text = when {
                        target == null -> "选择续读章节"
                        single -> "替换本地书"
                        else -> "选中此版本"
                    },
                    onClick = { if (target == null) picking = true else onChoose(target) },
                    modifier = Modifier.updateFooter(),
                )
            }
        }
    }
}

private val LocalBookUpdate.unread: Boolean
    get() = book.readAt == 0L && book.readChapterIndex == 0 && book.readCharOffset == 0

/** 摘录可能跨多个段落，预览只展示前三条的章名和开头，保存时仍保留完整内容。 */
@Composable
private fun UpdateBookmarkNote(item: LocalBookUpdate) {
    if (item.unresolved == 0) {
        SettingFootnote("已定位 ${item.bookmarkCount} 个书签")
        return
    }
    val examples = remember(item) {
        item.mapping.bookmarks.asSequence().filter { it.chapterIndex < 0 }.take(3).toList()
    }
    SettingFootnote(
        "${item.bookmarkCount} 个书签中有 ${item.unresolved} 个无法定位。摘录会保留，但不能跳转。" +
            if (item.unresolved > examples.size) "下方只显示前 ${examples.size} 个。" else "",
    )
    SettingGroup {
        examples.forEach { mark ->
            ContentListItem(
                supportingContent = {
                    Text(
                        mark.excerpt, style = ContentListDefaults.supportingStyle,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                },
            ) {
                Text(
                    mark.chapterTitle.ifBlank { "无章节名" }, style = ContentListDefaults.titleStyle,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun UpdateVersions(item: LocalBookUpdate) {
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    SettingGroup {
        SettingRow(
            title = "书架版本",
            subtitle = buildString {
                append(item.book.displayTitle)
                if (item.book.displayAuthor.isNotBlank()) append(" · ${item.book.displayAuthor}")
                if (item.book.displayTitle != item.book.title) append("\n原书名 · ${item.book.title}")
                append("\n${size(item.oldSize)} · ${item.oldCount} 章")
                if (item.oldLast.isNotBlank()) append("\n末章 · ${item.oldLast}")
            },
            position = SettingGroupPosition.First,
        )
        SettingRow(
            title = "待替换文件",
            subtitle = buildString {
                append(item.fileTitle)
                if (item.fileAuthor.isNotBlank()) append(" · ${item.fileAuthor}")
                append("\n${item.fileLabel()}")
                append("\n${size(item.newSize)} · ${item.chapters.size} 章")
                item.chapters.lastOrNull()?.let { append("\n末章 · $it") }
            },
            position = SettingGroupPosition.Last,
        )
    }
}

/** 标题相同仍可能修改过正文，只描述目录本身。 */
private fun LocalBookUpdate.directoryChange(): String {
    val first = firstDifference ?: return "目录标题一致，文件内容有变化。"
    return when {
        first == oldCount -> "目录末尾增加了 ${chapters.size - oldCount} 章。"
        first == chapters.size -> "目录末尾减少了 ${oldCount - chapters.size} 章，请核对文件是否完整。"
        else -> "从目录第 ${first + 1} 项起有变化。" +
            if (chapters.size < oldCount) "共减少 ${oldCount - chapters.size} 章，请核对文件是否完整。" else ""
    }
}

@Composable
private fun ChooseUpdateChapter(
    item: LocalBookUpdate,
    selected: Int?,
    onBack: () -> Unit,
    onChoose: (Int) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val indices = remember(item, query) {
        val term = query.trim()
        item.chapters.indices.filter { i ->
            term.isEmpty() || (i + 1).toString() == term || item.chapters[i].contains(term, ignoreCase = true)
        }
    }
    val initial = (selected ?: item.book.readChapterIndex).coerceIn(0, item.chapters.lastIndex.coerceAtLeast(0))
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    Column(Modifier.fillMaxWidth()) {
        SheetPageHeader("续读章节", onBack = onBack)
        SearchField(
            value = query, onValueChange = { query = it; list.requestScrollToItem(0) },
            placeholder = "搜索章节名或目录序号",
            modifier = Modifier.padding(horizontal = cardMargin(), vertical = Dimens.gapS),
        )
        CardViewport(Modifier.weight(1f, fill = false)) {
            LazyColumn(
                state = list, modifier = Modifier.pageScroll(), overscrollEffect = null,
                contentPadding = PaddingValues(bottom = sheetBottomInset() + Dimens.gapM),
            ) {
                if (indices.isEmpty()) item { SettingFootnote("没有匹配的章节") }
                itemsIndexed(indices, key = { _, i -> i }) { row, index ->
                    ContentListItem(
                        selected = selected == index,
                        onClick = { onChoose(index) },
                        modifier = Modifier.groupedCardItem(row, indices.size),
                        minHeight = Dimens.touchTarget, contentPadding = ContentListDefaults.CompactPadding,
                    ) {
                        Text("${index + 1} · ${item.chapters[index]}", style = ContentListDefaults.titleStyle)
                    }
                }
            }
        }
    }
}
