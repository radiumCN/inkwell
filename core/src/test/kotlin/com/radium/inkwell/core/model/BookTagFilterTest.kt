package com.radium.inkwell.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BookTagFilterTest {

    private val tagToGroup = mapOf(
        "t_xuanhuan" to "g_genre",
        "t_kehuan" to "g_genre",
        "t_dushi" to "g_genre",
        "t_finished" to "g_status",
        "t_ongoing" to "g_status",
        "t_dark" to "g_tone",
        "t_light" to "g_tone",
        "t_misc1" to UNGROUPED_TAG_GROUP_ID,
        "t_misc2" to UNGROUPED_TAG_GROUP_ID,
    )

    @Test
    fun `empty filter matches every book including untagged`() {
        val matcher = BookTagFilter.EMPTY.compile(tagToGroup)
        assertFalse(BookTagFilter.EMPTY.isActive)
        assertTrue(matcher.matches(emptySet()))
        assertTrue(matcher.matches(setOf("t_xuanhuan")))
        assertTrue(matcher.matches(setOf("t_xuanhuan", "t_finished")))
    }

    @Test
    fun `within same group uses OR semantics`() {
        val filter = BookTagFilter(includedTagIds = setOf("t_xuanhuan", "t_kehuan"))
        val matcher = filter.compile(tagToGroup)

        assertTrue(matcher.matches(setOf("t_xuanhuan")))
        assertTrue(matcher.matches(setOf("t_kehuan")))
        assertTrue(matcher.matches(setOf("t_xuanhuan", "t_kehuan")))
        assertFalse(matcher.matches(setOf("t_dushi")))
        assertFalse(matcher.matches(emptySet()))
    }

    @Test
    fun `across different groups uses AND semantics`() {
        val filter = BookTagFilter(includedTagIds = setOf("t_xuanhuan", "t_kehuan", "t_finished"))
        val matcher = filter.compile(tagToGroup)

        assertTrue(matcher.matches(setOf("t_xuanhuan", "t_finished")))
        assertTrue(matcher.matches(setOf("t_kehuan", "t_finished", "t_light")))
        assertFalse(matcher.matches(setOf("t_xuanhuan", "t_ongoing")))
        assertFalse(matcher.matches(setOf("t_finished")))
        assertFalse(matcher.matches(setOf("t_dushi", "t_finished")))
    }

    @Test
    fun `exclude tag takes highest precedence over include`() {
        val filter = BookTagFilter(
            includedTagIds = setOf("t_xuanhuan", "t_finished"),
            excludedTagIds = setOf("t_dark"),
        )
        val matcher = filter.compile(tagToGroup)

        assertTrue(matcher.matches(setOf("t_xuanhuan", "t_finished")))
        assertTrue(matcher.matches(setOf("t_xuanhuan", "t_finished", "t_light")))
        assertFalse(matcher.matches(setOf("t_xuanhuan", "t_finished", "t_dark")))
    }

    @Test
    fun `exclude-only filter keeps untagged books and books without excluded tag`() {
        val filter = BookTagFilter(excludedTagIds = setOf("t_dark"))
        val matcher = filter.compile(tagToGroup)

        assertTrue(matcher.matches(emptySet()))
        assertTrue(matcher.matches(setOf("t_xuanhuan")))
        assertFalse(matcher.matches(setOf("t_dark")))
        assertFalse(matcher.matches(setOf("t_xuanhuan", "t_dark")))
    }

    @Test
    fun `exclude whole group rejects any book carrying any tag in that group`() {
        val filter = BookTagFilter(
            includedTagIds = setOf("t_finished"),
            excludedGroupIds = setOf("g_tone"),
        )
        val matcher = filter.compile(tagToGroup)

        assertTrue(matcher.matches(setOf("t_finished")))
        assertTrue(matcher.matches(setOf("t_finished", "t_xuanhuan")))
        assertFalse(matcher.matches(setOf("t_finished", "t_dark")))
        assertFalse(matcher.matches(setOf("t_finished", "t_light")))
    }

    @Test
    fun `ungrouped tags share implicit ungrouped bucket with OR inside and AND across explicit groups`() {
        val filter = BookTagFilter(includedTagIds = setOf("t_misc1", "t_misc2", "t_finished"))
        val matcher = filter.compile(tagToGroup)

        assertTrue(matcher.matches(setOf("t_misc1", "t_finished")))
        assertTrue(matcher.matches(setOf("t_misc2", "t_finished")))
        assertFalse(matcher.matches(setOf("t_misc1")))
        assertFalse(matcher.matches(setOf("t_finished")))
    }

    @Test
    fun `untagged only matches books with zero live visible tags`() {
        val filter = BookTagFilter(untaggedOnly = true)
        val matcher = filter.compile(tagToGroup)

        assertTrue(matcher.matches(emptySet()))
        // Deleted or hidden tag IDs not in tagToGroup do not count as visible tags
        assertTrue(matcher.matches(setOf("t_deleted_or_hidden")))
        assertFalse(matcher.matches(setOf("t_xuanhuan")))
    }

    @Test
    fun `cycleTag transitions NONE to INCLUDE to EXCLUDE to NONE and clears conflicting state`() {
        var f = BookTagFilter(excludedGroupIds = setOf("g_genre"))
        f = f.cycleTag("t_xuanhuan", "g_genre")
        assertEquals(TagFilterState.INCLUDE, f.stateOf("t_xuanhuan"))
        assertFalse("g_genre" in f.excludedGroupIds)

        f = f.cycleTag("t_xuanhuan", "g_genre")
        assertEquals(TagFilterState.EXCLUDE, f.stateOf("t_xuanhuan"))

        f = f.cycleTag("t_xuanhuan", "g_genre")
        assertEquals(TagFilterState.NONE, f.stateOf("t_xuanhuan"))
        assertFalse(f.isActive)
    }

    @Test
    fun `toggleExcludeGroup removes included tags in that group and clears untaggedOnly`() {
        val initial = BookTagFilter(
            includedTagIds = setOf("t_xuanhuan", "t_kehuan", "t_finished"),
        )
        val next = initial.toggleExcludeGroup("g_genre", setOf("t_xuanhuan", "t_kehuan", "t_dushi"))
        assertEquals(setOf("t_finished"), next.includedTagIds)
        assertEquals(setOf("g_genre"), next.excludedGroupIds)
        assertFalse(next.untaggedOnly)
    }

    @Test
    fun `toggleUntaggedOnly is mutually exclusive with tag and group conditions`() {
        val f = BookTagFilter(
            includedTagIds = setOf("t_xuanhuan"),
            excludedTagIds = setOf("t_dark"),
            excludedGroupIds = setOf("g_status"),
        ).toggleUntaggedOnly()

        assertTrue(f.untaggedOnly)
        assertTrue(f.includedTagIds.isEmpty())
        assertTrue(f.excludedTagIds.isEmpty())
        assertTrue(f.excludedGroupIds.isEmpty())
        assertEquals(1, f.activeConditionCount)
    }

    @Test
    fun `prune drops hidden or deleted tags and groups`() {
        val f = BookTagFilter(
            includedTagIds = setOf("t_xuanhuan", "t_hidden"),
            excludedTagIds = setOf("t_dark", "t_deleted"),
            excludedGroupIds = setOf("g_tone", "g_gone"),
        )
        val pruned = f.prune(
            visibleTagIds = setOf("t_xuanhuan", "t_dark"),
            visibleGroupIds = setOf("g_genre", "g_tone"),
        )
        assertEquals(setOf("t_xuanhuan"), pruned.includedTagIds)
        assertEquals(setOf("t_dark"), pruned.excludedTagIds)
        assertEquals(setOf("g_tone"), pruned.excludedGroupIds)
    }

    @Test
    fun `within same group supports ALL (AND) semantics when enabled per group`() {
        val filter = BookTagFilter(
            includedTagIds = setOf("t_xuanhuan", "t_kehuan", "t_finished", "t_ongoing"),
            andGroupIds = setOf("g_genre"),
        )
        val matcher = filter.compile(tagToGroup)

        assertEquals(TagGroupMatchMode.ALL, filter.matchModeOf("g_genre"))
        assertEquals(TagGroupMatchMode.ANY, filter.matchModeOf("g_status"))

        // g_genre requires BOTH t_xuanhuan AND t_kehuan; g_status stays OR (finished OR ongoing).
        assertTrue(matcher.matches(setOf("t_xuanhuan", "t_kehuan", "t_finished")))
        assertTrue(matcher.matches(setOf("t_xuanhuan", "t_kehuan", "t_ongoing")))
        assertFalse(matcher.matches(setOf("t_xuanhuan", "t_finished")))
        assertFalse(matcher.matches(setOf("t_kehuan", "t_finished")))
        assertFalse(matcher.matches(setOf("t_xuanhuan", "t_kehuan")))
    }

    @Test
    fun `toggleGroupMatchMode, toggleExcludeGroup, and prune keep andGroupIds consistent`() {
        var f = BookTagFilter(
            includedTagIds = setOf("t_xuanhuan", "t_kehuan"),
            excludedGroupIds = setOf("g_genre"),
        )
        f = f.toggleGroupMatchMode("g_genre")
        assertTrue("g_genre" in f.andGroupIds)
        assertFalse("g_genre" in f.excludedGroupIds)

        val excluded = f.toggleExcludeGroup("g_genre", setOf("t_xuanhuan", "t_kehuan"))
        assertFalse("g_genre" in excluded.andGroupIds)
        assertTrue("g_genre" in excluded.excludedGroupIds)

        val pruned = f.copy(andGroupIds = setOf("g_genre", "g_gone")).prune(
            visibleTagIds = setOf("t_xuanhuan", "t_kehuan"),
            visibleGroupIds = setOf("g_genre"),
        )
        assertEquals(setOf("g_genre"), pruned.andGroupIds)
    }
}
