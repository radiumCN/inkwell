package com.radium.inkwell.ui.detail

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.ui.components.AppFormField
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalDialogConfirm
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.cardAccentColor
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.highlightMatches
import com.radium.inkwell.ui.components.settingsCardColor
import kotlinx.coroutines.flow.Flow
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun BookAuthorField(
    book: BookEntity,
    value: String,
    onValueChange: (String) -> Unit,
    suggestAuthors: (Flow<String>) -> Flow<AuthorSuggestions>,
    onRemoveRecent: (String) -> Unit,
) {
    // 首次聚焦时保留书里的名字，但不拿它筛选，这样可以直接用最近的作者替换错误的名字。
    var query by rememberSaveable(book.id) { mutableStateOf("") }
    var active by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val confirm = LocalDialogConfirm.current
    val fill: (String) -> Unit = { name ->
        onValueChange(name)
        query = ""
        focusManager.clearFocus()
    }
    Column(Modifier.onFocusChanged { active = it.hasFocus }.focusGroup()) {
        AppFormField(
            modifier = Modifier.focusRequester(focus),
            value = value,
            onValueChange = {
                onValueChange(it)
                query = it.trim()
            },
            label = "作者名称",
            placeholder = "输入作者名（可选）",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { confirm() }),
            trailingIcon = {
                if (value.isNotEmpty()) AppIconButton(onClick = {
                    onValueChange("")
                    query = ""
                    focus.requestFocus()
                }) {
                    Icon(AppIcons.Clear, contentDescription = "清空作者")
                }
            },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (book.author.isNotBlank()) "原作者　${book.author}" else "仅修改显示名称与作者，不影响查重与换源",
                modifier = Modifier.weight(1f).padding(start = Dimens.gapM),
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (book.author.isNotBlank()) {
                AppTextButton("恢复原值", onClick = { fill(book.author) }, enabled = value != book.author)
            }
        }
        if (active) {
            val results by remember(book.id, suggestAuthors) {
                suggestAuthors(snapshotFlow { query })
            }.collectAsStateWithLifecycle(initialValue = null)
            // 输入法同步出字，异步返回的上一批候选不能被误点。
            results?.takeIf { it.query == query }?.let {
                AuthorList(it.authors, query, fill, onRemoveRecent)
            }
        }
    }
}

@Composable
private fun AuthorList(
    authors: List<ShelfAuthor>,
    query: String,
    onFill: (String) -> Unit,
    onRemoveRecent: (String) -> Unit,
) {
    val recent = query.isEmpty()
    val scheme = MiuixTheme.colorScheme
    val accent = cardAccentColor(scheme.primary, settingsCardColor(), LocalPopupGlass.current)
    val requester = remember { BringIntoViewRequester() }
    LaunchedEffect(recent) {
        withFrameNanos { }
        requester.bringIntoView()
    }
    SectionHeader(if (recent) "最近使用" else "书架作者")
    if (authors.isEmpty()) {
        Text(
            if (recent) "暂无最近使用的作者" else "没有匹配的作者，可直接保存",
            modifier = Modifier.bringIntoViewRequester(requester).padding(horizontal = Dimens.gapM, vertical = Dimens.gapS),
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceVariantSummary,
        )
        return
    }
    // 对话框正文需要给键盘和保存按钮让位。候选区明确限高，超过三条时在卡片内滚动。
    CardViewport(Modifier.bringIntoViewRequester(requester), clipBottom = true) {
        LazyColumn(
            modifier = Modifier.heightIn(max = Dimens.touchTarget * 3),
            state = key(query) { rememberLazyListState() },
            overscrollEffect = null,
        ) {
            itemsIndexed(authors, key = { _, author -> author.name }) { index, author ->
                Box(Modifier.groupedCardItem(index, authors.size)) {
                    ContentListItem(
                        onClick = { onFill(author.name) },
                        minHeight = Dimens.touchTarget,
                        contentPadding = if (recent) PaddingValues(start = Dimens.gapM) else PaddingValues(horizontal = Dimens.gapM),
                        trailingContent = {
                            if (recent) {
                                AppIconButton(onClick = { onRemoveRecent(author.name) }) {
                                    Icon(AppIcons.Close, "从最近使用中移除「${author.name}」", Modifier.size(Dimens.iconSm))
                                }
                            } else {
                                Text("${author.books} 本", style = MiuixTheme.textStyles.footnote1)
                            }
                        },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (recent) {
                                Icon(
                                    AppIcons.Recent, null,
                                    Modifier.padding(end = Dimens.gapM).size(Dimens.iconSm),
                                    tint = scheme.onSurfaceVariantSummary,
                                )
                            }
                            Text(
                                highlightMatches(author.name, query, accent),
                                style = MiuixTheme.textStyles.body2,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (index < authors.lastIndex) {
                        HorizontalDivider(Modifier.align(Alignment.BottomCenter).padding(horizontal = Dimens.gapM))
                    }
                }
            }
        }
    }
}
