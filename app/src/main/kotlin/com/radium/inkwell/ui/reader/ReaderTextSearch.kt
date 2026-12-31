package com.radium.inkwell.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.asParagraph
import com.radium.inkwell.core.model.charLength
import com.radium.inkwell.core.model.textOrNull
import com.radium.inkwell.reader.api.ReadPosition
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.SearchField
import com.radium.inkwell.ui.components.SegmentedChoice
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.settingsCardColor
import com.radium.inkwell.ui.components.sheetBottomInset
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal const val MAX_READER_TEXT_MATCHES = 500
internal const val MAX_READER_TEXT_QUERY = 120

data class ReaderTextMatch(
    val position: ReadPosition,
    val chapterTitle: String,
    val selection: TextSelection,
    val excerpt: String,
    val excerptMatchStart: Int,
)

data class ReaderTextSearchState(
    val total: Int = 0,
    val scanned: Int = 0,
    val missing: Int = 0,
    val failed: Int = 0,
    val matches: List<ReaderTextMatch> = emptyList(),
    val active: Boolean = false,
    val limited: Boolean = false,
    val invalidated: Boolean = false,
)

internal fun ReaderTextSearchState.summary(wholeBook: Boolean, isNetBook: Boolean): String = when {
    invalidated -> "正文或目录已变化，请重新查找"
    total == 0 -> when {
        !wholeBook -> "查找当前章节"
        isNetBook -> "仅查找已缓存的章节"
        else -> "查找整本书"
    }
    else -> buildString {
        if (active) append("查找中 · ")
        if (limited) append("显示前 $MAX_READER_TEXT_MATCHES 处")
        else append("${matches.size} 处命中")
        append(" · 已查 ${scanned - missing - failed} / $total 章")
        if (missing > 0) append(if (wholeBook) " · $missing 章未缓存" else " · 本章未缓存")
        if (failed > 0) append(" · $failed 章读取失败")
    }
}

internal data class ReaderTextSearchDestination(
    val match: ReaderTextMatch,
    val charOffset: Int,
    val matchNumber: Int,
    val totalMatches: Int,
) {
    fun isOnPage(page: PageSpec?): Boolean = page != null && page.chapterIndex == match.position.chapterIndex &&
        charOffset in page.startCharOffset until page.endCharOffset
}

/** 中文关键词直接使用平台字符串查找。只放行无大小写的字符，混合文本仍按原来的 Unicode 规则匹配。 */
internal fun String.readerNeedsCaseFolding(): Boolean =
    any { it !in '\u4e00'..'\u9fff' && it !in '\u3400'..'\u4dbf' && it !in '0'..'9' && it != ' ' }

internal fun readerTextMatches(
    content: ChapterContent,
    chapterIndex: Int,
    title: String,
    query: String,
    limit: Int,
    simplifiedQuery: String = query,
    simplify: ((String) -> String)? = null,
    checkActive: () -> Unit = {},
): List<ReaderTextMatch> {
    if (query.isEmpty() || limit <= 0) return emptyList()
    val matches = ArrayList<ReaderTextMatch>()
    val includeSimplified = simplifiedQuery.isNotEmpty() && !simplifiedQuery.equals(query, ignoreCase = true)
    val foldLiteral = query.readerNeedsCaseFolding()
    val foldSimplified = includeSimplified && simplifiedQuery.readerNeedsCaseFolding()
    // 搜索结果按显示文字定位。点开命中后才需要完整的排版、注音和旧进度映射。
    val displayTitle = simplify?.invoke(title) ?: title
    var offset = displayTitle.length
    content.elements.forEachIndexed { index, element ->
        checkActive()
        val paragraph = element.asParagraph()
        val raw = paragraph.textOrNull
        val text = if (raw != null && simplify != null) simplify(raw) else raw
        if (text != null) {
            var literalStart = text.indexOf(query, ignoreCase = foldLiteral)
            var simplifiedStart = if (includeSimplified) {
                text.indexOf(simplifiedQuery, ignoreCase = foldSimplified)
            } else -1
            while (literalStart >= 0 || simplifiedStart >= 0) {
                val literalFirst = simplifiedStart < 0 || literalStart in 0..simplifiedStart
                val start = if (literalFirst) literalStart else simplifiedStart
                val end = start + if (literalFirst) query.length else simplifiedQuery.length
                val left = (start - 24).coerceAtLeast(0)
                val right = (end + 40).coerceAtMost(text.length)
                val excerpt = (if (left > 0) "…" else "") + text.substring(left, right) +
                    if (right < text.length) "…" else ""
                matches += ReaderTextMatch(
                    ReadPosition(chapterIndex, offset + start),
                    displayTitle,
                    TextSelection(index + 1, start, end, text.substring(start, end)),
                    excerpt,
                    start - left + if (left > 0) 1 else 0,
                )
                if (matches.size == limit) return matches
                if (literalFirst) literalStart = text.indexOf(query, end, ignoreCase = foldLiteral)
                if (!literalFirst || (simplifiedStart == start && simplifiedQuery.length == end - start)) {
                    simplifiedStart = text.indexOf(simplifiedQuery, end, ignoreCase = foldSimplified)
                }
            }
        }
        offset += text?.length ?: paragraph.charLength
    }
    return matches
}

@Composable
internal fun ReaderTextSearchSheet(
    visible: Boolean,
    isNetBook: Boolean,
    viewModel: ReaderViewModel,
    onDismiss: () -> Unit,
    onOpenMatch: (ReaderTextMatch) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var wholeBook by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    if (!visible) return
    val result by viewModel.textSearch.collectAsStateWithLifecycle()
    val download by viewModel.textSearchDownload.collectAsStateWithLifecycle(null)
    LaunchedEffect(isNetBook) {
        if (isNetBook) viewModel.restoreTextSearchDownload()
    }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val submit: () -> Unit = {
        keyboard?.hide()
        focus.clearFocus()
        viewModel.findText(query, wholeBook)
        scope.launch { listState.scrollToItem(0) }
    }
    AppBottomSheet(onDismissRequest = onDismiss, title = "查找正文", padNavigationBar = false) {
        val sidePadding = Modifier.padding(horizontal = cardMargin())
        val navInset = sheetBottomInset()
        val task = download
        val hasFooter = isNetBook && wholeBook && (task?.running == true || (!result.active && !result.limited && result.missing > 0))
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = Dimens.gapS, bottom = if (hasFooter) Dimens.gapS + navInset else 0.dp),
            verticalArrangement = Arrangement.spacedBy(Dimens.gapS),
        ) {
            Row(Modifier.fillMaxWidth().then(sidePadding), verticalAlignment = Alignment.CenterVertically) {
                SearchField(
                    value = query,
                    onValueChange = {
                        query = it.take(MAX_READER_TEXT_QUERY)
                        viewModel.clearTextSearch()
                    },
                    placeholder = "输入要查找的文字",
                    containerColor = settingsCardColor(),
                    onSearch = submit,
                    modifier = Modifier.weight(1f),
                )
                AppTextButton("查找", onClick = submit, enabled = query.isNotBlank())
            }
            SegmentedChoice(
                modifier = sidePadding,
                options = listOf("本章", if (isNetBook) "已缓存" else "整书"),
                selectedIndex = if (wholeBook) 1 else 0,
                onSelect = {
                    if (wholeBook != (it == 1)) {
                        wholeBook = it == 1
                        viewModel.clearTextSearch()
                    }
                },
            )
            Text(
                result.summary(wholeBook, isNetBook),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = sidePadding.semantics { if (!result.active) liveRegion = LiveRegionMode.Polite },
            )
            val scheme = MiuixTheme.colorScheme
            val matches = result.matches
            val highlight = SpanStyle(color = scheme.onPrimaryContainer, background = scheme.primaryContainer)
            CardViewport(
                modifier = Modifier.weight(1f, fill = false).heightIn(max = Dimens.sheetListMaxHeight),
                clipBottom = hasFooter,
            ) {
                LazyColumn(
                    modifier = Modifier.pageScroll(),
                    state = listState,
                    contentPadding = PaddingValues(bottom = if (hasFooter) 0.dp else navInset + Dimens.gapS),
                    overscrollEffect = null,
                ) {
                    itemsIndexed(
                        matches,
                        key = { _, match -> "${match.position.chapterIndex}:${match.position.charOffset}" },
                    ) { index, match ->
                        val excerpt = remember(match, highlight) {
                            buildAnnotatedString {
                                val start = match.excerptMatchStart
                                val end = start + match.selection.text.length
                                append(match.excerpt.substring(0, start))
                                withStyle(highlight) { append(match.excerpt.substring(start, end)) }
                                append(match.excerpt.substring(end))
                            }
                        }
                        ContentListItem(
                            modifier = Modifier.groupedCardItem(index, matches.size),
                            onClick = { onOpenMatch(match) },
                        ) {
                            Column {
                                Text(match.chapterTitle, style = MiuixTheme.textStyles.footnote1, color = scheme.onSurfaceContainerVariant)
                                Text(excerpt, style = MiuixTheme.textStyles.body2, color = scheme.onSurfaceContainer)
                            }
                        }
                    }
                }
            }
            if (hasFooter) {
                if (task?.running == true) {
                    Row(Modifier.fillMaxWidth().then(sidePadding), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "正在缓存 ${task.done} / ${task.total} 章" +
                                if (task.failed > 0) " · ${task.failed} 章失败" else "",
                            Modifier.weight(1f),
                            style = MiuixTheme.textStyles.footnote1,
                            color = scheme.onSurfaceVariantSummary,
                        )
                        if (task.textOnly) AppTextButton("停止", onClick = viewModel::stopTextSearchDownload)
                    }
                } else if (!result.active && !result.limited && result.missing > 0) {
                    if (task?.textOnly == true) {
                        val status = task.stoppedBecause ?: if (task.failed > 0) "${task.failed} 章未缓存" else null
                        if (status != null) Text(status, modifier = sidePadding, style = MiuixTheme.textStyles.footnote1)
                    }
                    val resume = task?.textOnly == true && task.canResume
                    AppTextButton(
                        if (resume) "继续缓存正文" else "缓存剩余 ${result.missing} 章",
                        onClick = { viewModel.cacheTextSearchChapters(resume) },
                        modifier = Modifier.align(Alignment.CenterHorizontally).then(sidePadding),
                    )
                }
            }
        }
    }
}
