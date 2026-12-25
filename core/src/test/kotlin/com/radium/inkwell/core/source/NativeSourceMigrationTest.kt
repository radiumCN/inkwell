package com.radium.inkwell.core.source

import com.radium.inkwell.core.util.toHex
import com.radium.inkwell.core.webdav.BackupBook
import com.radium.inkwell.core.webdav.BackupCodec
import com.radium.inkwell.core.webdav.BackupMerger
import com.radium.inkwell.core.webdav.BackupPayload
import com.radium.inkwell.core.webdav.BackupSource
import com.radium.inkwell.core.webdav.clearDeletedJson
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.jsonArray
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class NativeSourceMigrationTest {
    private val onlineBookType = 3

    @Test
    fun `fixture conversion preserves downloaded rules and backup wire data`() {
        val path = System.getenv("INKWELL_LEGADO_MIGRATION_SAMPLE")
        assumeTrue(!path.isNullOrBlank())
        val entries = BookSourceJson.parseToJsonElement(File(checkNotNull(path)).readText()).jsonArray
        val rules = entries.map { BookSourceRule.fromJson(it.toString()) }
        val sources = rules.zip(entries).map { (rule, entry) ->
            BackupSource(rule.id, rule.name, rule.enabled, entry.toString(), updatedAt = 10)
        }
        val original = BackupPayload(
            deviceId = "legacy-android", exportedAt = 10,
            sources = sources,
            books = sources.map { source ->
                val url = "https://sample.invalid/book"
                val id = MessageDigest.getInstance("MD5")
                    .digest("${source.id}|$url".toByteArray()).toHex()
                BackupBook(
                    id, onlineBookType, "样书", sourceId = source.id, bookUrl = url,
                    totalChapters = 12, readChapterIndex = 3, readCharOffset = 17, readAt = 10, updatedAt = 10,
                )
            },
        )
        val before = BackupCodec.encode(original)
        var ready = 0
        var readyDiscover = 0
        var readyPurification = 0
        val fallback = mutableMapOf<NativeSourcePreparation.Legacy, Int>()
        for (rule in rules) {
            val serialized = rule.toJson()
            when (val result = NativeSourceCompiler.prepare(rule)) {
                is NativeSourcePreparation.Ready -> {
                    ready++
                    if (result.rules.discover.isNotEmpty()) readyDiscover++
                    if (!result.rules.contentPurifier.isEmpty) readyPurification++
                }
                is NativeSourcePreparation.Legacy -> fallback.merge(result, 1, Int::plus)
            }
            rule.prepareNativeRules()
            assertEquals(serialized, rule.toJson(), "Preparation changed the source JSON")
        }
        assertEquals(ready, rules.count { it.nativeRules != null })
        assertEquals(entries.size, ready + fallback.values.sum())
        assertEquals(entries.size, rules.map { it.id }.distinct().size)
        val after = BackupCodec.encode(original)
        assertContentEquals(before, after)
        assertEquals(original, BackupCodec.decode(after))
        System.getenv("INKWELL_LEGADO_MIGRATION_BACKUP")?.let { File(it).writeBytes(after) }
        System.getenv("INKWELL_LEGADO_MIGRATION_WEB_BACKUP")?.let { webPath ->
            val web = BackupCodec.decode(File(webPath).readBytes())
            assertEquals(original.sources.associateBy { it.id }, web.sources.associateBy { it.id })
            assertEquals(original.books.associateBy { it.id }, web.books.associateBy { it.id })
        }
        println(
            "Migration sample: total=${entries.size}, ready=$ready, " +
                "readyWithDiscover=$readyDiscover, readyWithPurification=$readyPurification, fallback=$fallback",
        )
    }

    @Test
    fun `backup merge preserves bindings and rebuilds only from the winning source revision`() {
        val source = BookSourceRule(
            "https://example.invalid#my-source",
            ruleToc = TocRuleSet("a.chapter", "text", "href"),
            ruleContent = ContentRuleSet("main@html"),
        )
        source.prepareNativeRules()
        assertNotNull(source.nativeRules)
        val original = BackupSource(source.id, "测试站", json = source.toJson(), updatedAt = 1)
        val book = BackupBook(
            "stable-book", onlineBookType, "样书", sourceId = source.id, bookUrl = "https://example.invalid/book",
            readChapterIndex = 7, readCharOffset = 73, readAt = 4,
        )
        val android = BackupPayload(deviceId = "android", exportedAt = 5, sources = listOf(original), books = listOf(book))
        val changed = original.copy(
            json = source.copy(ruleContent = ContentRuleSet("@js:result")).toJson(),
            enabled = false, groupName = "保留分组", updatedAt = 6,
        )
        val old = BackupCodec.decode(BackupCodec.encode(android.copy(
            deviceId = "older-client", sources = listOf(changed), books = listOf(book.copy(readAt = 2)),
        )))
        val merged = BackupMerger.merge(android, old)
        assertEquals(changed, merged.changedSources.single())
        assertEquals(book, merged.books.single())
        val restored = BookSourceRule.fromJson(merged.changedSources.single().json)
        restored.prepareNativeRules()
        assertEquals(source.id, restored.id)
        assertNull(restored.nativeRules)
        val deleted = changed.copy(deleted = true, updatedAt = 7)
        assertEquals(
            deleted.clearDeletedJson(),
            BackupMerger.merge(android, old.copy(sources = listOf(deleted))).changedSources.single(),
        )
    }
}
