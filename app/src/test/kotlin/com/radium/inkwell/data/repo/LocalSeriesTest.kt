package com.radium.inkwell.data.repo

import com.radium.inkwell.core.model.BookHandle
import com.radium.inkwell.core.model.BookMetadata
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ChapterRef
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.FootnoteBody
import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.ImageBlob
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.core.model.LinkTarget
import com.radium.inkwell.core.model.TextLink
import com.radium.inkwell.core.model.TocEntry
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import kotlinx.serialization.json.Json
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalSeriesTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun oldAndNewManifestsSurviveRestoringOnlyBackedUpFiles() {
        val source = temporary.newFolder("source")
        val cache = temporary.newFolder("cache")
        val files = LocalSeriesFiles(source, cache)
        val volumes = listOf(LocalSeriesVolume("a", "一", 1, null), LocalSeriesVolume("b", "二", 1, null))
        val legacy = source.resolve("books/old.series")
        checkNotNull(legacy.parentFile).mkdirs()
        legacy.writeText(Json.encodeToString(volumes))
        assertEquals(volumes, files.read(legacy.path))
        files.migrateLegacy()
        val newManifest = files.newManifest().also { it.writeText(Json.encodeToString(volumes.reversed())) }
        assertFalse(legacy.exists())
        val restored = temporary.newFolder("restored")
        source.resolve("series").copyRecursively(restored.resolve("series"))
        val restoredFiles = LocalSeriesFiles(restored, temporary.newFolder("empty-cache"))
        assertEquals(volumes, restoredFiles.read(legacy.path))
        assertEquals(volumes.reversed(), restoredFiles.read(newManifest.path))
        restoredFiles.delete(legacy.path)
        assertFailsWith<IllegalStateException> { restoredFiles.read(legacy.path) }
        assertEquals(volumes.reversed(), restoredFiles.read(newManifest.path))
    }

    @Test fun cachedDirectoryAndImageRoutingUseAtMostOneOpenVolume() {
        val volumes = listOf(LocalSeriesVolume("a", "一", 1, null), LocalSeriesVolume("b", "二", 1, null))
        val catalogs = volumes.map { VolumeCatalog(listOf(it.title), listOf(TocEntry(it.title, 0, anchor = "part"))) }
        val series = BookEntity("s", BookType.LOCAL_SERIES, "合订本", addedAt = 0, updatedAt = 0)
        val opened = mutableListOf<Int>()
        var live = 0
        val handle = LocalSeriesHandle(series, volumes, catalogs) { volume ->
            assertEquals(0, live++)
            opened += volume
            object : BookHandle {
                override val metadata = BookMetadata(volumes[volume].title)
                override val chapters = listOf(ChapterRef(0, metadata.title))
                override val toc = catalogs[volume].toc
                override fun loadChapter(index: Int) = ChapterContent(
                    listOf(
                        ContentElement.Image("image"),
                        ContentElement.Paragraph(
                            "正文", listOf(InlineImage(1, ContentElement.Image("images/formula.png"), spaceAfter = true)),
                        ),
                        ContentElement.Heading(2, "标题", links = listOf(TextLink(0, 2, LinkTarget.Internal(0, "part")))),
                        ContentElement.Paragraph(
                            "跳转外链①②",
                            links = listOf(TextLink(0, 2, LinkTarget.Internal(0)), TextLink(2, 4, LinkTarget.External("https://example.com"))),
                            footnotes = listOf(
                                FootnoteRef(4, 5, "fn"),
                                FootnoteRef(5, 6, "notes.xhtml#fn", fallbackTarget = LinkTarget.Internal(0, "fn")),
                            ),
                        ),
                    ),
                    footnotes = mapOf("fn" to FootnoteBody(paragraphs = listOf("本地注释"))),
                )
                override fun resolveFootnote(noteId: String) = if (noteId == "notes.xhtml#fn") {
                    FootnoteBody(paragraphs = listOf("卷$volume"))
                } else null
                override fun loadResource(resourceId: String): ImageBlob {
                    assertTrue(resourceId in listOf("image", "images/formula.png"))
                    return ImageBlob(byteArrayOf(volume.toByte()))
                }
                override fun close() { live-- }
            }
        }
        handle.use {
            assertEquals(listOf("一", "二"), it.chapters.map { ref -> ref.title })
            assertEquals(TocEntry("二", 1, "part", 1), it.toc.last())
            assertTrue(opened.isEmpty())
            val chapter = it.loadChapter(1)
            val elements = chapter.elements
            assertEquals(ContentElement.Image("1:image"), elements[0])
            val inline = (elements[1] as ContentElement.Paragraph).inlineImages.single()
            assertEquals(InlineImage(1, ContentElement.Image("1:images/formula.png"), spaceAfter = true), inline)
            assertEquals(1.toByte(), it.loadResource(inline.image.resourceId)?.data?.single())
            assertEquals(1.toByte(), it.loadResource("1:image")?.data?.single())
            assertEquals(0.toByte(), it.loadResource("0:image")?.data?.single())
            assertEquals(LinkTarget.Internal(1, "part"), (elements[2] as ContentElement.Heading).links.single().target)
            val paragraph = elements[3] as ContentElement.Paragraph
            assertEquals(LinkTarget.Internal(1), paragraph.links.first().target)
            assertEquals(LinkTarget.External("https://example.com"), paragraph.links.last().target)
            assertEquals(listOf("本地注释"), chapter.footnotes[paragraph.footnotes.first().noteId]?.paragraphs)
            val cross = paragraph.footnotes.last()
            assertEquals(LinkTarget.Internal(1, "fn"), cross.fallbackTarget)
            assertEquals(listOf("卷1"), it.resolveFootnote(cross.noteId)?.paragraphs)
            assertEquals(listOf(1, 0, 1), opened)
        }
        assertEquals(0, live)
        assertFailsWith<IllegalStateException> { handle.loadChapter(0) }
    }

    @Test fun `progress follows the volume when reordered`() {
        val first = LocalSeriesVolume("a", "卷一", 12, null)
        val second = LocalSeriesVolume("b", "卷二", 8, null)
        val third = LocalSeriesVolume("c", "卷三", 3, null)
        val current = seriesPosition(listOf(first, second, third), 14)!!

        assertEquals("b" to 2, current)
        assertEquals(2, seriesIndex(listOf(second, third, first), current))
        assertNull(seriesIndex(listOf(first, third), current))
    }
}
