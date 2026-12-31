package com.radium.inkwell.ui.reader

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.db.entity.BookmarkEntity
import com.radium.inkwell.reader.flip.ScrollPageState
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.theme.AppTheme
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.SnackbarResult

internal data class ReaderBookmarksUi(
    val items: List<BookmarkEntity>,
    val hasBookmark: Boolean,
    val pageSaved: Boolean,
    val canAdd: Boolean,
    val onAdd: () -> Unit,
    val onOpen: (BookmarkEntity) -> Unit,
    val onDelete: (BookmarkEntity) -> Unit,
    val notice: BookmarkNotice?,
    val onUndo: (BookmarkNotice) -> Unit,
    val onNoticeDismiss: (BookmarkNotice) -> Unit,
)

@Composable
internal fun rememberReaderBookmarks(
    vm: ReaderViewModel,
    pageUi: ReaderPageUi,
    overlay: ReaderOverlayUi,
    scroll: ScrollPageState,
): ReaderBookmarksUi {
    val items by vm.bookmarks.items.collectAsStateWithLifecycle()
    val notice by vm.bookmarks.notice.collectAsStateWithLifecycle()
    // 正文、菜单、目录各有自己的浮条宿主。切换宿主或打开其他面板都不能让旧提示无限续期。
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(notice) {
        val active = notice ?: return@LaunchedEffect
        val timeout = accessibility?.calculateRecommendedTimeoutMillis(
            4_000L, containsText = true, containsControls = true,
        ) ?: 4_000L
        delay(timeout)
        vm.bookmarks.dismiss(active)
    }
    // 只有打开菜单时才读取滚动位移，避免拖动期间逐帧重组阅读树。
    val hiddenTop = if (overlay.menuVisible) scroll.hiddenTopPx else 0f
    return remember(vm, pageUi.page, pageUi.nextPage, pageUi.loading, overlay.menuVisible,
        overlay.changingSource, overlay.autoChanging, hiddenTop, items, notice) {
        val current = pageUi.page
        val firstVisible = if (hiddenTop > 0 && current != null) {
            vm.bookmarkLayout(current)?.firstVisibleDisplayOffset(current, hiddenTop)
        } else null
        val pastText = hiddenTop > 0 && firstVisible == null
        val page = if (pastText) pageUi.nextPage ?: current else current
        val layout = if (overlay.menuVisible && page != null) vm.bookmarkLayout(page) else null
        val enabled = layout != null && page != null && !pageUi.loading && !overlay.changingSource && !overlay.autoChanging
        ReaderBookmarksUi(
            items = items,
            hasBookmark = page != null &&
                layout?.hasPageBookmark(page, items, includeSelections = true, firstVisible = firstVisible) == true,
            pageSaved = page != null && layout?.hasPageBookmark(page, items, firstVisible = firstVisible) == true,
            canAdd = enabled,
            onAdd = { if (enabled && page != null) vm.addBookmark(page, hiddenTopPx = if (pastText) 0f else hiddenTop) },
            onOpen = vm::openBookmark,
            onDelete = vm.bookmarks::delete,
            notice = notice,
            onUndo = vm.bookmarks::undo,
            onNoticeDismiss = vm.bookmarks::dismiss,
        )
    }
}

@Composable
internal fun ReaderBookmarkSnackbar(bookmarks: ReaderBookmarksUi, modifier: Modifier = Modifier) {
    val host = rememberAppSnackbarHostState()
    val latest by rememberUpdatedState(bookmarks)
    val notice = bookmarks.notice
    LaunchedEffect(notice) {
        host.dismissCurrent()
        if (notice == null) return@LaunchedEffect
        val action = if (notice.added != null || notice.deleted != null) "撤销" else null
        when (host.showSnackbar(notice.message, action)) {
            SnackbarResult.ActionPerformed -> latest.onUndo(notice)
            SnackbarResult.Dismissed -> latest.onNoticeDismiss(notice)
        }
    }
    AppSnackbarHost(host, modifier)
}

/** 同页跳转也要让已滚出视口的原句重新可见。高亮不创建选字手柄，不阻塞翻页。 */
@Composable
internal fun bookmarkHighlight(
    vm: ReaderViewModel,
    page: PageSpec?,
    scroll: ScrollPageState,
    tint: Color,
    rightPage: PageSpec? = null,
): TextSelection? {
    val landing by vm.bookmarkLanding.collectAsStateWithLifecycle()
    val target = landing ?: return null
    val opacity = remember(target) { Animatable(.20f) }
    val fadeSpec = AppTheme.motionScheme.defaultEffectsSpec<Float>()
    val matched = page == target.page || (rightPage != null && rightPage == target.page)
    LaunchedEffect(target, matched) {
        if (matched) {
            scroll.resetOffset()
            delay(1_500)
            opacity.animateTo(0f, fadeSpec)
            vm.clearBookmarkLanding(target)
        }
    }
    return remember(target, matched, tint) {
        if (matched) target.selection?.copy(highlightTint = { tint.copy(alpha = opacity.value) }) else null
    }
}
