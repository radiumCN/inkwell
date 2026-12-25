package com.radium.inkwell.ui.tags

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.radium.inkwell.core.model.BookTagFilter
import com.radium.inkwell.core.model.TagFilterState
import com.radium.inkwell.core.model.UNGROUPED_TAG_GROUP_ID
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookTagEntity
import com.radium.inkwell.data.db.entity.TagEntity
import com.radium.inkwell.data.db.entity.TagGroupEntity
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.InteractivePill
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.PopupGlassStyle
import com.radium.inkwell.ui.components.expandEnter
import com.radium.inkwell.ui.components.expandExit
import com.radium.inkwell.ui.components.isDarkTheme
import com.radium.inkwell.ui.components.squircleOverlayBorder
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme

const val UNGROUPED_TAG_GROUP_NAME = "未分组"

@Immutable
data class VisibleTagItem(
    val id: String,
    val groupId: String,
    val groupName: String,
    val name: String,
    val sortOrder: Int,
    val visibleBookCount: Int,
)

@Immutable
data class TagGroupSection(
    val id: String,
    val name: String,
    val isUngrouped: Boolean,
    val tags: List<VisibleTagItem>,
)

@Immutable
data class VisibleTagSnapshot(
    /** Includes empty explicit groups (for Tag Management & Tag Assignment). */
    val allSections: List<TagGroupSection> = emptyList(),
    /** Only sections containing >= 1 visible tag (for Filter Sheet). */
    val filterSections: List<TagGroupSection> = emptyList(),
    val allTags: List<VisibleTagItem> = emptyList(),
    val tagById: Map<String, VisibleTagItem> = emptyMap(),
    val groupNameById: Map<String, String> = emptyMap(),
    val tagToGroup: Map<String, String> = emptyMap(),
    val bookVisibleTags: Map<String, List<VisibleTagItem>> = emptyMap(),
    val bookTagIds: Map<String, Set<String>> = emptyMap(),
    val untaggedCount: Int = 0,
) {
    val visibleTagIds: Set<String> get() = tagById.keys
    val visibleGroupIds: Set<String> get() = filterSections.mapTo(HashSet()) { it.id }

    fun pruneFilter(filter: BookTagFilter): BookTagFilter =
        filter.prune(visibleTagIds = visibleTagIds, visibleGroupIds = visibleGroupIds)

    companion object {
        val EMPTY = VisibleTagSnapshot()
    }
}

/**
 * Projects live tag groups, tags, and book-tag edges into the visible UI snapshot while strictly
 * enforcing Inkwell's hidden-books privacy invariant:
 * - When [showHidden] is false, counts include ONLY visible (`!hidden`) books.
 * - Tags that have 0 visible books AND >= 1 hidden books are completely excluded so they never leak
 *   the existence of hidden books.
 * - Purely empty tags (0 visible AND 0 hidden books) remain visible so users can pre-create tags.
 * - Live tags whose `groupId` points to a deleted or missing group fall back to the implicit
 *   [UNGROUPED_TAG_GROUP_ID] bucket.
 */
fun buildVisibleTagSnapshot(
    allBooks: List<BookEntity>,
    groups: List<TagGroupEntity>,
    tags: List<TagEntity>,
    bookTags: List<BookTagEntity>,
    showHidden: Boolean,
): VisibleTagSnapshot {
    val liveGroups = groups.filterNot { it.deleted }
        .sortedWith(compareBy<TagGroupEntity> { it.sortOrder }.thenBy { it.name }.thenBy { it.id })
    val liveGroupById = liveGroups.associateBy { it.id }
    val liveTags = tags.filterNot { it.deleted }
        .sortedWith(compareBy<TagEntity> { it.sortOrder }.thenBy { it.name }.thenBy { it.id })

    val visibleBookIds = HashSet<String>(allBooks.size)
    val hiddenBookIds = HashSet<String>()
    for (book in allBooks) {
        if (book.deleted || !book.inShelf) continue
        if (showHidden || !book.hidden) visibleBookIds.add(book.id) else hiddenBookIds.add(book.id)
    }

    val visibleCountByTag = HashMap<String, Int>()
    val hiddenCountByTag = HashMap<String, Int>()
    val liveEdges = bookTags.filterNot { it.deleted }
    for (edge in liveEdges) {
        when (edge.bookId) {
            in visibleBookIds -> visibleCountByTag[edge.tagId] = (visibleCountByTag[edge.tagId] ?: 0) + 1
            in hiddenBookIds -> hiddenCountByTag[edge.tagId] = (hiddenCountByTag[edge.tagId] ?: 0) + 1
        }
    }

    val visibleItems = ArrayList<VisibleTagItem>(liveTags.size)
    val tagById = LinkedHashMap<String, VisibleTagItem>(liveTags.size)
    val tagToGroup = LinkedHashMap<String, String>(liveTags.size)
    val tagsByGroup = LinkedHashMap<String, MutableList<VisibleTagItem>>()

    for (tag in liveTags) {
        val visibleCount = visibleCountByTag[tag.id] ?: 0
        val hiddenCount = hiddenCountByTag[tag.id] ?: 0
        // Privacy rule: hide tags exclusively attached to hidden books while hidden shelf is collapsed.
        if (!showHidden && visibleCount == 0 && hiddenCount > 0) continue

        val group = liveGroupById[tag.groupId]
        val effectiveGroupId = group?.id ?: UNGROUPED_TAG_GROUP_ID
        val effectiveGroupName = group?.name ?: UNGROUPED_TAG_GROUP_NAME
        val item = VisibleTagItem(
            id = tag.id,
            groupId = effectiveGroupId,
            groupName = effectiveGroupName,
            name = tag.name,
            sortOrder = tag.sortOrder,
            visibleBookCount = visibleCount,
        )
        visibleItems += item
        tagById[item.id] = item
        tagToGroup[item.id] = effectiveGroupId
        tagsByGroup.getOrPut(effectiveGroupId) { ArrayList() }.add(item)
    }

    val groupNameById = LinkedHashMap<String, String>(liveGroups.size + 1)
    val allSections = ArrayList<TagGroupSection>(liveGroups.size + 1)
    for (group in liveGroups) {
        groupNameById[group.id] = group.name
        allSections += TagGroupSection(
            id = group.id,
            name = group.name,
            isUngrouped = false,
            tags = tagsByGroup[group.id].orEmpty(),
        )
    }
    val ungroupedTags = tagsByGroup[UNGROUPED_TAG_GROUP_ID].orEmpty()
    groupNameById[UNGROUPED_TAG_GROUP_ID] = UNGROUPED_TAG_GROUP_NAME
    if (ungroupedTags.isNotEmpty()) {
        allSections += TagGroupSection(
            id = UNGROUPED_TAG_GROUP_ID,
            name = UNGROUPED_TAG_GROUP_NAME,
            isUngrouped = true,
            tags = ungroupedTags,
        )
    }
    val filterSections = allSections.filter { it.tags.isNotEmpty() }

    val rawBookTags = HashMap<String, MutableList<VisibleTagItem>>()
    val bookTagIds = HashMap<String, MutableSet<String>>()
    for (edge in liveEdges) {
        if (edge.bookId !in visibleBookIds) continue
        val item = tagById[edge.tagId] ?: continue
        rawBookTags.getOrPut(edge.bookId) { ArrayList() }.add(item)
        bookTagIds.getOrPut(edge.bookId) { LinkedHashSet() }.add(item.id)
    }
    val groupOrderIndex = allSections.withIndex().associate { (idx, sec) -> sec.id to idx }
    val orderedBookTags = rawBookTags.mapValues { (_, list) ->
        list.sortedWith(
            compareBy<VisibleTagItem> { groupOrderIndex[it.groupId] ?: Int.MAX_VALUE }
                .thenBy { it.sortOrder }
                .thenBy { it.name },
        )
    }

    val untaggedCount = visibleBookIds.count { bookId -> bookTagIds[bookId].isNullOrEmpty() }

    return VisibleTagSnapshot(
        allSections = allSections,
        filterSections = filterSections,
        allTags = visibleItems,
        tagById = tagById,
        groupNameById = groupNameById,
        tagToGroup = tagToGroup,
        bookVisibleTags = orderedBookTags,
        bookTagIds = bookTagIds,
        untaggedCount = untaggedCount,
    )
}

@Immutable
internal data class TagChipPalette(
    val container: Color,
    val border: Color,
    val content: Color,
    val effectiveFloor: Color,
)

/**
 * Resolves accessible tag filter chip colors across all three PopupStyle modes:
 * - Soft Glass / Frosted Glass ([popupGlass] != null): uses translucent tinted fills over
 *   [PopupGlassStyle.hardestFloor] with crisp hairline squircle borders and WCAG >= 4.5:1 text.
 * - Solid Card ([popupGlass] == null): uses solid Miuix containers with >= 4.5:1 text.
 */
internal fun resolveTagChipPalette(
    scheme: Colors,
    dark: Boolean,
    popupGlass: PopupGlassStyle?,
    state: TagFilterState,
): TagChipPalette {
    val baseFloor = popupGlass?.hardestFloor ?: scheme.background
    return when (state) {
        TagFilterState.NONE -> {
            val container = popupGlass?.pillButtonColor ?: scheme.background
            val border = popupGlass?.pillButtonBorder ?: scheme.outline
            val floor = container.compositeOver(baseFloor)
            val content = AppThemes.readableOn(
                scheme.onSurface,
                floor,
                minRatio = 4.5f,
            )
            TagChipPalette(container, border, content, floor)
        }
        TagFilterState.INCLUDE -> {
            val container = if (popupGlass != null) {
                scheme.primary.copy(alpha = if (dark) 0.28f else 0.16f)
            } else {
                scheme.tertiaryContainer
            }
            val border = scheme.primary.copy(alpha = if (dark) 0.56f else 0.42f)
            val floor = container.compositeOver(baseFloor)
            val preferred = if (popupGlass != null) scheme.primary else scheme.onTertiaryContainer
            val content = AppThemes.readableOn(preferred, floor, minRatio = 4.5f)
            TagChipPalette(container, border, content, floor)
        }
        TagFilterState.EXCLUDE -> {
            // 玻璃弹层会把 scheme.error 推亮到近白以保正文对比度；胶囊底色与描边取 rawError 保留鲜明红调
            val baseError = popupGlass?.rawError ?: scheme.error
            val container = baseError.copy(alpha = if (dark) 0.28f else 0.14f)
            val border = baseError.copy(alpha = if (dark) 0.58f else 0.44f)
            val floor = container.compositeOver(baseFloor)
            val content = AppThemes.readableOn(baseError, floor, minRatio = 4.5f)
            TagChipPalette(container, border, content, floor)
        }
    }
}

/**
 * 统一的标签芯片配色记忆器：将 [MiuixTheme.colorScheme] 的具体槽位值作为 `remember` key，
 * 从源头避免 Miuix 原地修改单个 `Colors` 实例导致的日夜切换配色残留。
 */
@Composable
internal fun rememberTagChipPalette(
    state: TagFilterState,
    dark: Boolean = isDarkTheme(MiuixTheme.colorScheme),
    usePopupGlass: Boolean = true,
): TagChipPalette {
    val scheme = MiuixTheme.colorScheme
    val popupGlass = if (usePopupGlass) LocalPopupGlass.current else null
    return remember(
        scheme.primary,
        scheme.background,
        scheme.onSurface,
        scheme.error,
        scheme.tertiaryContainer,
        scheme.onTertiaryContainer,
        scheme.outline,
        dark,
        popupGlass,
        state,
    ) {
        resolveTagChipPalette(scheme, dark, popupGlass, state)
    }
}

/**
 * 标签管理、设置标签、标签筛选三处共用的分组卡片壳：
 * - 统一 squircle 轮廓与玻璃态细亮边；
 * - 支持可选折叠标题行（保底 48dp 触控区 + 按压圆角裁切 + 旋转箭头 + 统一展开/收起动效）；
 * - 标题行尾可通过 [trailing] 放置组内逻辑切换、排除整组或 `⋮` 菜单。
 */
@Composable
internal fun TagGroupCard(
    title: String,
    cardColor: Color,
    modifier: Modifier = Modifier,
    cardBorder: Color = Color.Transparent,
    cornerRadius: Dp = AppShapes.radiusMedium,
    subtitle: String? = null,
    collapsed: Boolean = false,
    onToggleCollapse: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .squircleSurface(cardColor, cornerRadius)
            .then(
                if (cardBorder.alpha > 0f) {
                    Modifier.squircleOverlayBorder(Dimens.strokeThin, cardBorder, cornerRadius)
                } else {
                    Modifier
                },
            )
            .padding(horizontal = Dimens.gapL, vertical = Dimens.gapS),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (onToggleCollapse != null) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = Dimens.touchTarget)
                        .squircleClip(AppShapes.radiusSmall)
                        .clickable(role = Role.Button, onClick = onToggleCollapse),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (trailing == null) {
                        Arrangement.SpaceBetween
                    } else {
                        Arrangement.spacedBy(Dimens.gapXS)
                    },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS),
                        modifier = if (trailing == null) Modifier.weight(1f) else Modifier.weight(1f, fill = false),
                    ) {
                        Text(
                            text = title,
                            style = MiuixTheme.textStyles.headline2,
                            color = scheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (subtitle != null) {
                            Text(
                                text = subtitle,
                                style = MiuixTheme.textStyles.footnote1,
                                color = scheme.onSurfaceVariantSummary,
                                maxLines = 1,
                            )
                        }
                    }
                    Icon(
                        AppIcons.ArrowRight,
                        contentDescription = if (collapsed) "展开$title" else "收起$title",
                        tint = scheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .size(Dimens.iconSm)
                            .rotate(if (collapsed) 90f else -90f),
                    )
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS),
                    modifier = Modifier.weight(1f, fill = false),
                ) {
                    Text(
                        text = title,
                        style = MiuixTheme.textStyles.headline2,
                        color = scheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MiuixTheme.textStyles.footnote1,
                            color = scheme.onSurfaceVariantSummary,
                            maxLines = 1,
                        )
                    }
                }
            }
            if (trailing != null) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS),
                    verticalAlignment = Alignment.CenterVertically,
                    content = trailing,
                )
            }
        }
        if (onToggleCollapse != null) {
            AnimatedVisibility(
                visible = !collapsed,
                enter = expandEnter(),
                exit = expandExit(),
            ) {
                Column(Modifier.fillMaxWidth(), content = content)
            }
        } else {
            content()
        }
    }
}

/**
 * Three-state interactive tag filter chip (`未选 → 包含 ✓ → 排除 ✕`) with 48dp touch target,
 * full Soft/Frosted/Solid PopupStyle adaptation, and WCAG AA contrast.
 */
@Composable
internal fun TagFilterChip(
    label: String,
    count: Int?,
    state: TagFilterState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dark: Boolean = isDarkTheme(MiuixTheme.colorScheme),
) {
    val palette = rememberTagChipPalette(state = state, dark = dark)
    val stateLabel = when (state) {
        TagFilterState.NONE -> "未选"
        TagFilterState.INCLUDE -> "已包含"
        TagFilterState.EXCLUDE -> "已排除"
    }
    val cornerRadius = Dimens.chipHeight / 2

    InteractivePill(
        onClick = onClick,
        containerColor = palette.container,
        borderColor = palette.border,
        cornerRadius = cornerRadius,
        minPillHeight = Dimens.chipHeight,
        contentPadding = PaddingValues(horizontal = Dimens.gapM, vertical = Dimens.gapXS),
        modifier = modifier.semantics {
            contentDescription = if (count != null) "$label，$count 本" else label
            stateDescription = stateLabel
        },
    ) {
        when (state) {
            TagFilterState.INCLUDE -> Icon(
                AppIcons.Ok,
                contentDescription = null,
                tint = palette.content,
                modifier = Modifier.size(14.dp),
            )
            TagFilterState.EXCLUDE -> Icon(
                AppIcons.Close,
                contentDescription = null,
                tint = palette.content,
                modifier = Modifier.size(14.dp),
            )
            TagFilterState.NONE -> Unit
        }
        Text(
            text = label,
            style = MiuixTheme.textStyles.body2,
            color = palette.content,
            fontWeight = if (state != TagFilterState.NONE) FontWeight.Medium else FontWeight.Normal,
            textDecoration = if (state == TagFilterState.EXCLUDE) TextDecoration.LineThrough else TextDecoration.None,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (count != null) {
            Text(
                text = count.toString(),
                style = MiuixTheme.textStyles.footnote2,
                color = palette.content.copy(alpha = 0.78f),
                maxLines = 1,
            )
        }
    }
}
