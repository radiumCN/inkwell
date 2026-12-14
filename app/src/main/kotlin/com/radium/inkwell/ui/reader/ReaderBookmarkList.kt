package com.radium.inkwell.ui.reader

import android.content.ClipData
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.LocalBarBackdrop
import com.radium.inkwell.ui.components.SearchField
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.formatRelativeTime
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.highlightMatches
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.recordGlassBackdrop
import com.radium.inkwell.ui.components.rememberGlassBackdrop
import com.radium.inkwell.ui.components.settingsCardColor
import com.radium.inkwell.ui.components.sheetBottomInset
import com.radium.inkwell.ui.theme.AppThemes
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.verticalScrollBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 和目录的查询、排序、列表位置分开保存。切换页签会卸下当前页。 */
internal class BookmarkListState {
    val list = LazyListState()
    var query by mutableStateOf("")
    var readingOrder by mutableStateOf(false)
}

/** 数据库按添加时间倒序提供书签。失效的章节保留摘录，按阅读顺序排列时放在末尾。 */
internal fun shownBookmarks(
    items: List<BookmarkEntity>,
    query: String,
    readingOrder: Boolean,
): List<BookmarkEntity> {
    val term = query.trim()
    val filtered = if (term.isEmpty()) items else items.filter {
        it.chapterTitle.contains(term, ignoreCase = true) || it.excerpt.contains(term, ignoreCase = true)
    }
    if (!readingOrder) return filtered
    return filtered.sortedWith(
        compareBy({ if (it.chapterIndex < 0) Int.MAX_VALUE else it.chapterIndex }, { it.charOffset }, { it.endOffset }),
    )
}

@Composable
internal fun BookmarkAddAction(bookmarks: ReaderBookmarksUi, accent: Color, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val onAdd = {
        focus.clearFocus()
        keyboard?.hide()
        bookmarks.onAdd()
    }
    val saved = bookmarks.pageSaved
    val label = if (saved) "本页已添加" else "添加书签"
    BoxWithConstraints(modifier, contentAlignment = Alignment.CenterEnd) {
        val style = MiuixTheme.textStyles.body2
        val textWidth = with(LocalDensity.current) { style.fontSize.toDp() * label.length }
        val compact = maxWidth < textWidth + Dimens.iconSm + Dimens.gapXS + Dimens.gapS * 2
        if (saved) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
                Icon(AppIcons.Ok, if (compact) label else null, Modifier.size(Dimens.iconSm), tint = accent)
                if (!compact) Text(label, style = style, color = accent, fontWeight = FontWeight.Medium)
            }
        } else if (compact) {
            AppIconButton(onClick = onAdd, enabled = bookmarks.canAdd, contentColor = accent) {
                Icon(AppIcons.AddBookmark, contentDescription = label)
            }
        } else {
            AppTextButton(
                onClick = onAdd,
                enabled = bookmarks.canAdd,
                contentPadding = PaddingValues(horizontal = Dimens.gapS),
                contentColor = accent,
            ) {
                Icon(AppIcons.Add, contentDescription = null, modifier = Modifier.size(Dimens.iconSm))
                Text(label, Modifier.padding(start = Dimens.gapXS), style = style, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
internal fun ReaderBookmarkList(bookmarks: ReaderBookmarksUi, state: BookmarkListState, glass: Boolean, summary: Color) {
    val query = state.query.trim()
    val shown = remember(bookmarks.items, query, state.readingOrder) {
        shownBookmarks(bookmarks.items, query, state.readingOrder)
    }
    // Room 的列表和操作提示可能先后到达。只在新书签入列时定位一次，之后用户仍可自由搜索、滚动。
    val added = bookmarks.notice?.added?.id
    LaunchedEffect(added, added != null && bookmarks.items.any { it.id == added }) {
        if (added == null) return@LaunchedEffect
        val target = shown.indexOfFirst { it.id == added }
        if (target >= 0) {
            state.list.requestScrollToItem(target)
        } else if (bookmarks.items.any { it.id == added }) {
            state.query = ""
            state.list.requestScrollToItem(shownBookmarks(bookmarks.items, "", state.readingOrder).indexOfFirst { it.id == added })
        }
    }

    val density = LocalDensity.current
    val inset = sheetBottomInset()
    var noticeHeight by remember { mutableStateOf(0.dp) }
    val noticeVisible = bookmarks.notice != null || noticeHeight > Dimens.gapS
    val bottom = if (noticeVisible) inset + noticeHeight + Dimens.gapS else inset
    // 提示在列表上方，只录下面一层。退场动画结束、提示高度归零后再停止取样。
    val backdrop = if (glass && noticeVisible) rememberGlassBackdrop(readerOverlayColor()) else null
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().recordGlassBackdrop(backdrop)) {
            if (bookmarks.items.isNotEmpty()) {
                SearchField(
                    value = state.query,
                    onValueChange = {
                        state.query = it
                        state.list.requestScrollToItem(0)
                    },
                    placeholder = "搜索章节或摘录",
                    containerColor = settingsCardColor(),
                    modifier = Modifier.padding(horizontal = cardMargin(), vertical = Dimens.gapXS),
                )
                BookmarkSummary(shown.size, query.isNotEmpty(), state, summary)
            }
            if (shown.isEmpty()) {
                EmptyState(
                    icon = AppIcons.Bookmark,
                    title = if (bookmarks.items.isEmpty()) "还没有书签" else "没有匹配的书签",
                    hint = if (bookmarks.items.isEmpty()) "点上方添加书签，或长按正文选中一句话" else "试试其他关键词，或清空搜索",
                    modifier = Modifier.fillMaxSize().pageScroll()
                        .verticalScroll(rememberScrollState(), overscrollEffect = null)
                        .padding(bottom = bottom),
                )
            } else {
                CardViewport {
                    LazyColumn(
                        state = state.list,
                        contentPadding = PaddingValues(bottom = bottom),
                        // 只提示滚动位置，避免右侧滑轨与书签菜单争抢触摸。
                        modifier = Modifier.pageScroll().verticalScrollBar(
                            state = state.list,
                            trackPadding = PaddingValues(bottom = bottom),
                            interactive = false,
                        ),
                        overscrollEffect = null,
                    ) {
                        itemsIndexed(shown, key = { _, item -> item.id }) { index, item ->
                            Column(Modifier.groupedCardItem(index, shown.size)) {
                                BookmarkItem(item, query, bookmarks)
                                if (index != shown.lastIndex) HorizontalDivider(Modifier.padding(horizontal = Dimens.listHorizontal))
                            }
                        }
                    }
                }
            }
        }
        CompositionLocalProvider(LocalBarBackdrop provides backdrop) {
            ReaderBookmarkSnackbar(
                bookmarks,
                Modifier.align(Alignment.BottomCenter).padding(bottom = inset)
                    .onSizeChanged { noticeHeight = with(density) { it.height.toDp() } },
            )
        }
    }
}

@Composable
private fun BookmarkSummary(count: Int, searching: Boolean, state: BookmarkListState, color: Color) {
    var showOrder by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(start = cardMargin() + Dimens.listHorizontal, end = cardMargin()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (searching) "找到 $count 个书签" else "$count 个书签",
            modifier = Modifier.weight(1f),
            style = MiuixTheme.textStyles.footnote1,
            color = color,
        )
        Box {
            val orders = listOf("按添加时间", "按阅读顺序")
            val current = if (state.readingOrder) 1 else 0
            AppTextButton(onClick = { showOrder = true }, contentColor = color) {
                Text(orders[current], style = MiuixTheme.textStyles.footnote1, modifier = Modifier.padding(end = Dimens.gapXS))
                Icon(AppIcons.Sort, contentDescription = null, modifier = Modifier.size(Dimens.iconSm))
            }
            AppDropdownMenu(
                expanded = showOrder,
                onDismissRequest = { showOrder = false },
                items = orders.mapIndexed { index, label ->
                    AppMenuItem(label, selected = current == index, onClick = {
                        if (current != index) {
                            state.readingOrder = index == 1
                            state.list.requestScrollToItem(0)
                        }
                    })
                },
            )
        }
    }
}

@Composable
private fun BookmarkItem(item: BookmarkEntity, query: String, bookmarks: ReaderBookmarksUi) {
    val colors = MiuixTheme.colorScheme
    val accent = AppThemes.readableOn(colors.primary, settingsCardColor())
    val available = item.chapterIndex >= 0
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var showMore by remember { mutableStateOf(false) }
    ContentListItem(
        onClick = { bookmarks.onOpen(item) },
        enabled = available,
        contentPadding = PaddingValues(start = Dimens.listHorizontal, top = Dimens.gapL, bottom = Dimens.gapL),
        leadingContent = { Icon(AppIcons.BookmarkSelected, null, Modifier.size(Dimens.iconSm), tint = accent) },
        trailingContent = {
            Box {
                AppIconButton(onClick = { showMore = true }, contentColor = colors.onSurfaceContainerVariant) {
                    Icon(AppIcons.More, contentDescription = "更多书签操作")
                }
                AppDropdownMenu(
                    expanded = showMore,
                    onDismissRequest = { showMore = false },
                    items = listOf(
                        AppMenuItem("复制摘录", onClick = {
                            scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("书签", item.excerpt))) }
                        }),
                        AppMenuItem("删除书签", onClick = { bookmarks.onDelete(item) }),
                    ),
                )
            }
        },
        supportingContent = {
            val chapter = if (available) item.chapterTitle else "章节已失效 · ${item.chapterTitle}"
            val summary = "$chapter · ${formatRelativeTime(item.createdAt)}"
            Text(
                remember(summary, query, accent) { highlightMatches(summary, query, accent) },
                modifier = Modifier.padding(top = Dimens.gapXS),
                style = ContentListDefaults.overlineStyle,
                color = colors.onSurfaceContainerVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
    ) {
        Text(
            remember(item.excerpt, query, accent) { highlightMatches(item.excerpt, query, accent) },
            style = ContentListDefaults.titleStyle,
            color = colors.onSurfaceContainer,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
