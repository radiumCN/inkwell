package com.radium.inkwell.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TagPortableCodecTest {

    @Test
    fun `encode and decode round trip normalizes whitespace and deduplicates`() {
        val original = PortableTagBundle(
            exportedAt = 1_735_000_000_000L,
            groups = listOf(
                PortableTagGroup(name = " 题材 ", sortOrder = 1, tags = listOf("玄幻", " 玄幻 ", "科幻", "")),
                PortableTagGroup(name = "进度", sortOrder = 0, tags = listOf("完结", "连载中")),
            ),
            ungroupedTags = listOf("群像", " 群像 ", " "),
            bookAssignments = listOf(
                PortableBookAssignment(
                    title = " 山间来信 ",
                    author = " 周往 ",
                    tags = listOf(
                        PortableBookTagRef(group = "题材", name = "科幻"),
                        PortableBookTagRef(group = "题材", name = "科幻"),
                        PortableBookTagRef(group = "", name = "群像"),
                    ),
                ),
            ),
        )

        val encoded = TagPortableCodec.encode(original)
        val decoded = TagPortableCodec.decode(encoded)

        assertEquals(TAG_PORTABLE_FORMAT, decoded.format)
        assertEquals(TAG_PORTABLE_VERSION, decoded.version)
        assertEquals(listOf("进度", "题材"), decoded.groups.map { it.name })
        assertEquals(listOf("完结", "连载中"), decoded.groups[0].tags)
        assertEquals(listOf("玄幻", "科幻"), decoded.groups[1].tags)
        assertEquals(listOf("群像"), decoded.ungroupedTags)
        assertEquals(1, decoded.bookAssignments.size)
        assertEquals("山间来信", decoded.bookAssignments[0].title)
        assertEquals("周往", decoded.bookAssignments[0].author)
        assertEquals(2, decoded.bookAssignments[0].tags.size)
    }

    @Test
    fun `decode rejects empty, unknown format, unsupported version, and empty bundle`() {
        assertFailsWith<TagPortableFormatException> { TagPortableCodec.decode("   ") }
        assertFailsWith<TagPortableFormatException> { TagPortableCodec.decode("""{"format":"other","version":1}""") }
        assertFailsWith<TagPortableFormatException> { TagPortableCodec.decode("""{"format":"inkwell.tags","version":99}""") }
        assertFailsWith<TagPortableFormatException> { TagPortableCodec.decode("""{"format":"inkwell.tags","version":1}""") }
    }
}
