package com.radium.inkwell.core.model

/**
 * Implicit bucket ID for tags that do not belong to any explicit [TagGroupMeta]
 * (or whose group was soft-deleted / missing after sync).
 */
const val UNGROUPED_TAG_GROUP_ID: String = ""

data class TagGroupMeta(
    val id: String,
    val name: String,
    val sortOrder: Int = 0,
)

data class TagMeta(
    val id: String,
    val groupId: String = UNGROUPED_TAG_GROUP_ID,
    val name: String,
    val sortOrder: Int = 0,
)

enum class TagFilterState {
    NONE,
    INCLUDE,
    EXCLUDE,
}

/**
 * Multi-dimensional tag filter with orthogonal semantics:
 * - Within the same tag group: OR (matching any included tag in that group satisfies the group).
 * - Across different tag groups: AND (must satisfy every group that has >= 1 included tag).
 * - Excluded tags & excluded groups (NOT): highest precedence; matching any excluded tag or any tag
 *   inside an excluded group immediately excludes the book.
 * - [untaggedOnly]: mutually exclusive mode that matches only books with zero visible tags.
 */
data class BookTagFilter(
    val includedTagIds: Set<String> = emptySet(),
    val excludedTagIds: Set<String> = emptySet(),
    val excludedGroupIds: Set<String> = emptySet(),
    val untaggedOnly: Boolean = false,
) {
    val isActive: Boolean
        get() = untaggedOnly ||
            includedTagIds.isNotEmpty() ||
            excludedTagIds.isNotEmpty() ||
            excludedGroupIds.isNotEmpty()

    val activeConditionCount: Int
        get() = includedTagIds.size +
            excludedTagIds.size +
            excludedGroupIds.size +
            if (untaggedOnly) 1 else 0

    fun stateOf(tagId: String): TagFilterState = when (tagId) {
        in includedTagIds -> TagFilterState.INCLUDE
        in excludedTagIds -> TagFilterState.EXCLUDE
        else -> TagFilterState.NONE
    }

    /**
     * Cycles a tag's filter state: NONE -> INCLUDE -> EXCLUDE -> NONE.
     * Selecting INCLUDE clears [untaggedOnly] and removes [groupId] from [excludedGroupIds]
     * so the user never ends up with a contradictory group exclusion.
     */
    fun cycleTag(tagId: String, groupId: String? = null): BookTagFilter = when (stateOf(tagId)) {
        TagFilterState.NONE -> copy(
            includedTagIds = includedTagIds + tagId,
            excludedTagIds = excludedTagIds - tagId,
            excludedGroupIds = if (groupId != null) excludedGroupIds - groupId else excludedGroupIds,
            untaggedOnly = false,
        )
        TagFilterState.INCLUDE -> copy(
            includedTagIds = includedTagIds - tagId,
            excludedTagIds = excludedTagIds + tagId,
            untaggedOnly = false,
        )
        TagFilterState.EXCLUDE -> copy(
            excludedTagIds = excludedTagIds - tagId,
        )
    }

    fun toggleIncludeTag(tagId: String, groupId: String? = null): BookTagFilter =
        if (tagId in includedTagIds) {
            copy(includedTagIds = includedTagIds - tagId)
        } else {
            copy(
                includedTagIds = includedTagIds + tagId,
                excludedTagIds = excludedTagIds - tagId,
                excludedGroupIds = if (groupId != null) excludedGroupIds - groupId else excludedGroupIds,
                untaggedOnly = false,
            )
        }

    fun toggleExcludeTag(tagId: String): BookTagFilter =
        if (tagId in excludedTagIds) {
            copy(excludedTagIds = excludedTagIds - tagId)
        } else {
            copy(
                includedTagIds = includedTagIds - tagId,
                excludedTagIds = excludedTagIds + tagId,
                untaggedOnly = false,
            )
        }

    /**
     * Toggles exclusion for an entire tag group. Enabling exclusion clears [untaggedOnly]
     * and drops any [includedTagIds] belonging to that group.
     */
    fun toggleExcludeGroup(groupId: String, groupTagIds: Set<String> = emptySet()): BookTagFilter =
        if (groupId in excludedGroupIds) {
            copy(excludedGroupIds = excludedGroupIds - groupId)
        } else {
            copy(
                includedTagIds = includedTagIds - groupTagIds,
                excludedGroupIds = excludedGroupIds + groupId,
                untaggedOnly = false,
            )
        }

    fun toggleUntaggedOnly(): BookTagFilter =
        if (untaggedOnly) {
            copy(untaggedOnly = false)
        } else {
            BookTagFilter(untaggedOnly = true)
        }

    fun removeIncludedTag(tagId: String): BookTagFilter = copy(includedTagIds = includedTagIds - tagId)

    fun removeExcludedTag(tagId: String): BookTagFilter = copy(excludedTagIds = excludedTagIds - tagId)

    fun removeExcludedGroup(groupId: String): BookTagFilter = copy(excludedGroupIds = excludedGroupIds - groupId)

    fun clear(): BookTagFilter = EMPTY

    /**
     * Drops any tag/group IDs that are no longer visible (e.g. deleted tags or hidden-only tags
     * after collapsing the hidden shelf).
     */
    fun prune(visibleTagIds: Set<String>, visibleGroupIds: Set<String>): BookTagFilter {
        if (!isActive) return this
        val nextIncluded = includedTagIds.filterTo(LinkedHashSet()) { it in visibleTagIds }
        val nextExcluded = excludedTagIds.filterTo(LinkedHashSet()) { it in visibleTagIds }
        val nextExcludedGroups = excludedGroupIds.filterTo(LinkedHashSet()) { it in visibleGroupIds }
        if (nextIncluded == includedTagIds &&
            nextExcluded == excludedTagIds &&
            nextExcludedGroups == excludedGroupIds
        ) {
            return this
        }
        return copy(
            includedTagIds = nextIncluded,
            excludedTagIds = nextExcluded,
            excludedGroupIds = nextExcludedGroups,
        )
    }

    fun compile(tagToGroup: Map<String, String>): BookTagFilterMatcher =
        BookTagFilterMatcher(this, tagToGroup)

    fun matches(bookTagIds: Set<String>, tagToGroup: Map<String, String>): Boolean =
        compile(tagToGroup).matches(bookTagIds)

    companion object {
        val EMPTY = BookTagFilter()
    }
}

/**
 * Precompiled matcher for evaluating [BookTagFilter] across an entire bookshelf without
 * repeatedly partitioning [BookTagFilter.includedTagIds] by group.
 */
class BookTagFilterMatcher(
    val filter: BookTagFilter,
    private val tagToGroup: Map<String, String>,
) {
    private val includedByGroup: List<Set<String>> =
        if (filter.includedTagIds.isEmpty()) {
            emptyList()
        } else {
            val grouped = LinkedHashMap<String, MutableSet<String>>()
            for (tagId in filter.includedTagIds) {
                if (tagId !in tagToGroup) continue
                val groupId = tagToGroup[tagId] ?: UNGROUPED_TAG_GROUP_ID
                grouped.getOrPut(groupId) { LinkedHashSet() }.add(tagId)
            }
            grouped.values.toList()
        }

    private val hasStaleIncludedTag: Boolean =
        filter.includedTagIds.any { it !in tagToGroup }

    fun matches(bookTagIds: Set<String>): Boolean {
        if (!filter.isActive) return true

        // Only evaluate against currently live/visible tags present in tagToGroup.
        val effectiveTags = if (bookTagIds.isEmpty()) {
            emptySet()
        } else {
            bookTagIds.filterTo(HashSet()) { it in tagToGroup }
        }

        if (filter.untaggedOnly) {
            return effectiveTags.isEmpty()
        }

        // 1. Exclude (NOT) takes highest precedence.
        if (filter.excludedTagIds.isNotEmpty()) {
            for (tagId in effectiveTags) {
                if (tagId in filter.excludedTagIds) return false
            }
        }
        if (filter.excludedGroupIds.isNotEmpty()) {
            for (tagId in effectiveTags) {
                val groupId = tagToGroup[tagId] ?: UNGROUPED_TAG_GROUP_ID
                if (groupId in filter.excludedGroupIds) return false
            }
        }

        // 2. Include: OR within each tag group, AND across tag groups.
        if (filter.includedTagIds.isEmpty()) return true
        // If every included tag was unknown/stale, no book can satisfy it unless pruned first.
        if (includedByGroup.isEmpty() && hasStaleIncludedTag) return false

        for (groupTags in includedByGroup) {
            var matchedGroup = false
            for (tagId in groupTags) {
                if (tagId in effectiveTags) {
                    matchedGroup = true
                    break
                }
            }
            if (!matchedGroup) return false
        }
        return true
    }
}
