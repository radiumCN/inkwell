package com.radium.inkwell.ui.bookshelf

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.radium.inkwell.core.model.BookTagFilter
import com.radium.inkwell.core.model.TagFilterState
import com.radium.inkwell.core.model.TagGroupMatchMode
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.InteractivePill
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SecondaryButton
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.isDarkTheme
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.settingsCardColor
import com.radium.inkwell.ui.tags.TagFilterChip
import com.radium.inkwell.ui.tags.TagGroupCard
import com.radium.inkwell.ui.tags.TagGroupSection
import com.radium.inkwell.ui.tags.VisibleTagSnapshot
import com.radium.inkwell.ui.tags.rememberTagChipPalette
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Multi-dimensional tag filter bottom sheet supporting Soft Glass, Frosted Glass, and Solid Card.
 * - Within the same tag group: OR
 * - Across different tag groups: AND
 * - Excluded tags & excluded groups: NOT (highest precedence)
 * - Live match count preview against [booksInGroup] (orthogonal to bookshelf group).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShelfTagFilterSheet(
    currentFilter: BookTagFilter,
    snapshot: VisibleTagSnapshot,
    booksInGroup: List<BookEntity>,
    activeGroupLabel: String?,
    onDismiss: () -> Unit,
    onApply: (BookTagFilter) -> Unit,
    onOpenTagManage: () -> Unit,
) {
    var draft by remember(currentFilter) { mutableStateOf(currentFilter) }
    val matchCount = remember(draft, booksInGroup, snapshot) {
        if (!draft.isActive) {
            booksInGroup.size
        } else {
            val matcher = draft.compile(snapshot.tagToGroup)
            booksInGroup.count { book -> matcher.matches(snapshot.bookTagIds[book.id].orEmpty()) }
        }
    }
    val untaggedInGroup = remember(booksInGroup, snapshot) {
        booksInGroup.count { book -> snapshot.bookTagIds[book.id].isNullOrEmpty() }
    }
    val sections = snapshot.filterSections

    AppBottomSheet(
        title = "标签筛选",
        onDismissRequest = onDismiss,
        startAction = { AppIconButton(onClick = { dismiss() }) { Icon(AppIcons.Close, "关闭") } },
        endAction = {
            AppTextButton("管理", onClick = { dismiss { onOpenTagManage() } })
        },
    ) {
        val popupGlass = LocalPopupGlass.current
        val scheme = MiuixTheme.colorScheme
        val dark = isDarkTheme(scheme)
        val innerCardColor = popupGlass?.innerCardColor ?: settingsCardColor()
        val innerCardBorder = popupGlass?.innerCardBorder ?: Color.Transparent
        Column(Modifier.fillMaxWidth()) {
            if (sections.isEmpty()) {
                EmptyState(
                    icon = AppIcons.Bookmark,
                    title = "还没有可用标签",
                    hint = "长按书封「设置标签」，或前往标签管理创建标签分组与标签",
                    actionLabel = "前往管理标签",
                    onAction = { dismiss { onOpenTagManage() } },
                    modifier = Modifier.fillMaxWidth().padding(vertical = Dimens.gapL),
                )
            } else {
                val scopeHint = if (activeGroupLabel != null) "当前在「$activeGroupLabel」分组内筛选 · " else ""
                SettingFootnote("${scopeHint}点按循环：包含 ✓ → 排除 ✕ → 取消（组内可切任一/且，跨组且，排除优先）")

                // Quick untagged-only toggle pill
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = cardMargin(), vertical = Dimens.gapXS),
                    horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TagFilterChip(
                        label = "仅看无标签",
                        count = untaggedInGroup,
                        state = if (draft.untaggedOnly) TagFilterState.INCLUDE else TagFilterState.NONE,
                        onClick = { draft = draft.toggleUntaggedOnly() },
                        dark = dark,
                    )
                }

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
                        items(sections, key = { it.id }) { section ->
                            TagFilterGroupCard(
                                section = section,
                                draft = draft,
                                cardColor = innerCardColor,
                                cardBorder = innerCardBorder,
                                dark = dark,
                                onCycleTag = { tagId -> draft = draft.cycleTag(tagId, section.id) },
                                onToggleMatchMode = { draft = draft.toggleGroupMatchMode(section.id) },
                                onToggleExcludeGroup = {
                                    val ids = section.tags.mapTo(HashSet()) { it.id }
                                    draft = draft.toggleExcludeGroup(section.id, ids)
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.height(Dimens.gapS))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = cardMargin(), vertical = Dimens.gapM),
                    horizontalArrangement = Arrangement.spacedBy(Dimens.gapM),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SecondaryButton(
                        text = "重置",
                        onClick = { draft = BookTagFilter.EMPTY },
                        enabled = draft.isActive,
                        modifier = Modifier.weight(0.38f),
                    )
                    PrimaryButton(
                        text = if (draft.isActive) "查看 $matchCount 本书" else "显示全部 ($matchCount)",
                        onClick = { dismiss { onApply(draft) } },
                        modifier = Modifier.weight(0.62f),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagFilterGroupCard(
    section: TagGroupSection,
    draft: BookTagFilter,
    cardColor: Color,
    cardBorder: Color,
    dark: Boolean,
    onCycleTag: (String) -> Unit,
    onToggleMatchMode: () -> Unit,
    onToggleExcludeGroup: () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val groupExcluded = section.id in draft.excludedGroupIds
    val matchAll = draft.matchModeOf(section.id) == TagGroupMatchMode.ALL
    val modePalette = rememberTagChipPalette(
        state = if (matchAll) TagFilterState.INCLUDE else TagFilterState.NONE,
        dark = dark,
    )
    val excludePalette = rememberTagChipPalette(
        state = if (groupExcluded) TagFilterState.EXCLUDE else TagFilterState.NONE,
        dark = dark,
    )

    TagGroupCard(
        title = section.name,
        cardColor = cardColor,
        cardBorder = cardBorder,
        trailing = {
            if (!groupExcluded && section.tags.size >= 2) {
                InteractivePill(
                    onClick = onToggleMatchMode,
                    containerColor = if (matchAll) modePalette.container else Color.Transparent,
                    borderColor = if (matchAll) modePalette.border else scheme.outline.copy(alpha = 0.5f),
                    cornerRadius = Dimens.chipHeight / 2,
                    minPillHeight = Dimens.compactChoiceHeight,
                ) {
                    Text(
                        text = if (matchAll) "组内·且" else "组内·任一",
                        style = MiuixTheme.textStyles.footnote1,
                        color = if (matchAll) modePalette.content else scheme.onSurfaceVariantSummary,
                        fontWeight = if (matchAll) FontWeight.Medium else FontWeight.Normal,
                    )
                }
            }
            InteractivePill(
                onClick = onToggleExcludeGroup,
                containerColor = if (groupExcluded) excludePalette.container else Color.Transparent,
                borderColor = if (groupExcluded) excludePalette.border else Color.Transparent,
                cornerRadius = Dimens.chipHeight / 2,
                minPillHeight = Dimens.compactChoiceHeight,
            ) {
                Text(
                    text = if (groupExcluded) "已排除整组 ✕" else "排除整组",
                    style = MiuixTheme.textStyles.footnote1,
                    color = if (groupExcluded) excludePalette.content else scheme.onSurfaceVariantSummary,
                    fontWeight = if (groupExcluded) FontWeight.Medium else FontWeight.Normal,
                    textDecoration = if (groupExcluded) TextDecoration.LineThrough else TextDecoration.None,
                )
            }
        },
    ) {
        FlowRow(
            modifier = Modifier.padding(bottom = Dimens.gapXS),
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            for (tag in section.tags) {
                TagFilterChip(
                    label = tag.name,
                    count = tag.visibleBookCount,
                    state = draft.stateOf(tag.id),
                    onClick = { onCycleTag(tag.id) },
                    dark = dark,
                )
            }
        }
    }
}
