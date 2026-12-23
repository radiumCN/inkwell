package com.radium.inkwell.core.webdav

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NativeBackupTest {
    private val fixture = ByteArrayOutputStream().also { output ->
        GZIPOutputStream(output).use { it.write(File("../docs/book-source-v1/fixtures/native-sync.json").readBytes()) }
    }.toByteArray()

    @Test
    fun `解码内存不足会转成可恢复的 IO 异常`() {
        val error = assertFailsWith<IOException> {
            withNativeBackupDecodeMemoryGuard { throw OutOfMemoryError("test") }
        }
        assertEquals("原生备份太大，本机内存不足以解析，本次同步已跳过", error.message)
        assertTrue(error.cause is OutOfMemoryError)
    }

    @Test
    fun `编码内存不足会转成可恢复的 IO 异常`() {
        val error = assertFailsWith<IOException> {
            withBackupEncodeMemoryGuard { throw OutOfMemoryError("test") }
        }
        assertEquals("备份编码时内存不足，本次同步已跳过", error.message)
        assertTrue(error.cause is OutOfMemoryError)
    }

    @Test
    fun `流式编码在原始载荷超过上限时停止`() {
        assertFailsWith<BackupLimitExceededException> {
            encodeBackupGzip(
                rawLimit = 3,
                rawLimitMessage = "raw limit",
                compressedLimit = 1024,
                compressedLimitMessage = "compressed limit",
            ) { it.write(byteArrayOf(1, 2, 3, 4)) }
        }
    }

    @Test
    fun `流式编码跨多块压缩并完整还原`() {
        val original = NativeBackupCodec.decode(fixture)
        val rng = java.util.Random(42)
        val alphabet = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ-_"
        val manyBooks = List(600) { index ->
            val id = "book-%04d".format(index)
            val noise = CharArray(256) { alphabet[rng.nextInt(alphabet.length)] }.concatToString()
            val base = original.books.single()
            base.copy(book = base.book.copy(id = id, title = "长书名-$id-$noise"))
        }
        val large = original.copy(books = manyBooks)
        val encoded = NativeBackupCodec.encode(large)
        assertTrue(encoded.size > 64 * 1024, "应跨越多个 64 KiB 压缩分块，实际=${encoded.size}")
        assertEquals(large, NativeBackupCodec.decode(encoded.inputStream()))
    }

    @Test
    fun `流式解码拒绝非法 UTF-8 序列并接受跨分片多字节字符`() {
        fun gzipBytes(raw: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(raw) }
        }.toByteArray()

        val validUtf8 = "[{\"format\":\"inkwell.native-backup\",\"version\":1,\"sources\":[],\"books\":[]}]"
            .toByteArray(Charsets.UTF_8)
        val oneByteAtATime = object : InputStream() {
            private val inner = gzipBytes(validUtf8).inputStream()
            override fun read(): Int = inner.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, minOf(len, 1))
        }
        assertEquals(NativeBackup(), NativeBackupCodec.decode(oneByteAtATime))

        val invalidSamples = listOf(
            // 孤立 0xFF 字节
            validUtf8.copyOf(validUtf8.size - 2) + byteArrayOf(0xFF.toByte(), '}'.code.toByte(), ']'.code.toByte()),
            // 过长编码 0xC0 0xAF
            byteArrayOf('['.code.toByte(), 0xC0.toByte(), 0xAF.toByte(), ']'.code.toByte()),
            // UTF-16 代理项 U+D800 (0xED 0xA0 0x80)
            byteArrayOf('['.code.toByte(), 0xED.toByte(), 0xA0.toByte(), 0x80.toByte(), ']'.code.toByte()),
            // 截断的 3 字节 UTF-8 序列
            byteArrayOf('['.code.toByte(), 0xE4.toByte(), 0xB8.toByte()),
        )
        for (sample in invalidSamples) {
            val compressed = gzipBytes(sample)
            assertFailsWith<CharacterCodingException> { NativeBackupCodec.decode(compressed.inputStream()) }
            assertFailsWith<CharacterCodingException> { NativeBackupCodec.decode(compressed) }
        }
    }

    @Test fun firstResolvedMigrationAnchorWinsOverHigherUnresolvedIndexAtSameTime() {
        val old = NativeBackupBook(BackupBook(
            id = "b", type = 3, title = "来信", sourceId = "inkwell-v1:a", bookUrl = "https://a/book",
            readChapterIndex = 5, readCharOffset = 12, readAt = 100, pendingChapterTitle = "归途",
        ))
        val aligned = NativeBackupBook(
            old.book.copy(readChapterIndex = 4, pendingChapterTitle = null), NativeReadingAnchor("https://a/return"),
        )
        fun snapshot(entry: NativeBackupBook) = NativeBackup(books = listOf(entry))
        val before = snapshot(old)
        val after = snapshot(aligned)
        assertEquals(after, NativeBackupMerge.merge(after, before, before))
        assertEquals(after, NativeBackupMerge.merge(before, after, before))
        assertEquals(after, mergeNativeDevices(after, listOf(before), before, null))
        assertEquals(after, mergeNativeDevices(before, listOf(after), before, null))
        val newer = snapshot(old.copy(book = old.book.copy(readAt = 101)))
        assertEquals(newer, NativeBackupMerge.merge(after, newer, before))
    }

    @Test fun nativeTombstonesNeverRestoreProgressOrAnchors() {
        val old = NativeBackupBook(BackupBook(
            id = "b", type = 3, title = "来信", updatedAt = 10, readAt = 20, readChapterIndex = 5, readCharOffset = 12,
        ), NativeReadingAnchor("https://a/return"))
        val stale = old.copy(book = old.book.copy(deleted = true, updatedAt = 30))
        val cleared = NativeBackupBook(stale.book.copy(readAt = 0, readChapterIndex = 0, readCharOffset = 0))
        val fresh = NativeBackupBook(cleared.book.copy(deleted = false, updatedAt = 40))
        fun snapshot(entry: NativeBackupBook) = NativeBackup(books = listOf(entry))
        assertEquals(snapshot(cleared), NativeBackupMerge.merge(NativeBackup(), snapshot(stale)))
        assertEquals(snapshot(cleared), NativeBackupMerge.merge(snapshot(old), snapshot(stale)))
        assertEquals(snapshot(cleared), mergeNativeDevices(snapshot(cleared), listOf(snapshot(old)), null, null))
        assertEquals(snapshot(fresh), NativeBackupMerge.merge(snapshot(fresh), snapshot(stale), snapshot(stale)))
        assertEquals(snapshot(fresh), mergeNativeDevices(snapshot(stale), listOf(snapshot(fresh)), null, null))
    }

    @Test fun sharedEnvelopeAndRuleConflict() {
        val base = NativeBackupCodec.decode(fixture)
        assertEquals(base, NativeBackupCodec.decode(NativeBackupCodec.encode(base)))
        assertFails { BackupCodec.decode(fixture) }
        val original = base.sources.single()
        fun edit(revision: Long, marker: String) = original.copy(
            json = kotlinx.serialization.json.JsonObject(
                NativeBackupCodec.json.parseToJsonElement(original.json).jsonObject +
                    mapOf("revision" to JsonPrimitive(revision), "name" to JsonPrimitive(marker)),
            ).toString(),
        )
        val local = base.copy(sources = listOf(edit(2, "local")))
        val remote = base.copy(sources = listOf(edit(3, "remote").copy(groupName = "远端分组")))
        assertEquals(local, NativeBackupMerge.merge(local, base, base))
        val conflict = assertFailsWith<NativeBackupConflict> { NativeBackupMerge.merge(local, remote, base) }
        val choice = NativeResolution(NativeConflictChoice.LOCAL, conflict.token)
        val newer = remote.copy(sources = listOf(edit(4, "remote changed")))
        assertFailsWith<NativeBackupConflict> { NativeBackupMerge.merge(local, newer, base, choice) }
        val merged = NativeBackupMerge.merge(local, remote, base, choice)
        val rule = NativeBackupCodec.json.parseToJsonElement(merged.sources.single().json).jsonObject
        assertEquals("4", rule.getValue("revision").jsonPrimitive.content)
        assertEquals("local", rule.getValue("name").jsonPrimitive.content)
        assertEquals("远端分组", merged.sources.single().groupName)
        val entry = base.books.single()
        val deleted = base.copy(books = listOf(entry.copy(book = entry.book.copy(deleted = true))))
        assertTrue(NativeBackupMerge.merge(deleted, base).books.single().book.deleted)
        assertEquals(base, NativeBackupMerge.merge(deleted, base, deleted))
    }

    @Test fun deviceRulesResolveAgainstOlderCopiesAndOtherBranches() {
        val base = NativeBackupCodec.decode(fixture)
        val original = base.sources.single()
        fun edit(revision: Int, name: String): NativeBackup {
            val rule = nativeRule(original)
            val changed = JsonObject(rule + mapOf("revision" to JsonPrimitive(revision), "name" to JsonPrimitive(name)))
            return base.copy(sources = listOf(original.copy(json = changed.toString(), updatedAt = revision.toLong())))
        }
        val a = mergeNativeDevices(edit(2, "安卓"), listOf(base), base, null)
        val b = mergeNativeDevices(edit(3, "网页"), listOf(base), base, null)
        assertEquals(a, mergeNativeDevices(NativeBackup(), listOf(base, a), null, null))
        assertEquals(
            listOf("626b486c8ff8eb42cd03b9007a00aa695d18ba145f0f24b391e60790c8021500"),
            a.ruleHistory.getValue(original.id),
        )
        val conflict = assertFailsWith<NativeBackupConflict> { mergeNativeDevices(a, listOf(base, b), a, null) }
        val resolved = mergeNativeDevices(a, listOf(base, b), a, NativeResolution(NativeConflictChoice.REMOTE, conflict.token))
        val rule = nativeRule(resolved.sources.single())
        assertEquals("4", rule.getValue("revision").jsonPrimitive.content)
        assertEquals("网页", rule.getValue("name").jsonPrimitive.content)
        val decoded = NativeBackupCodec.decode(NativeBackupCodec.encode(resolved))
        assertEquals(resolved, mergeNativeDevices(NativeBackup(), listOf(a, b, base, decoded), null, null))
    }

    @Test fun invalidNativeRulesStopSyncBeforeLocalApplyOrRemoteWrite() = runBlocking {
        val valid = NativeBackupCodec.decode(fixture)
        val source = valid.sources.single()
        val rule = NativeBackupCodec.json.parseToJsonElement(source.json).jsonObject
        for ((field, value) in listOf(
            "schemaVersion" to JsonPrimitive(2),
            "revision" to JsonPrimitive("1"),
            "content" to JsonObject(mapOf("body" to JsonObject(mapOf("css" to JsonPrimitive("["))))),
        )) {
            val badRule = JsonObject(rule + (field to value))
            val invalid = valid.copy(sources = listOf(source.copy(json = badRule.toString())))
            assertFailsWith<IllegalArgumentException> { NativeBackupCodec.encode(invalid) }
            val raw = NativeBackupCodec.json.encodeToString(ListSerializer(NativeBackup.serializer()), listOf(invalid))
            val bytes = ByteArrayOutputStream().also { output ->
                GZIPOutputStream(output).use { it.write(raw.toByteArray()) }
            }.toByteArray()

            MockWebServer().use { server ->
                server.enqueue(MockResponse().setHeader("ETag", "\"invalid\"").setBody(Buffer().write(bytes)))
                val sync = NativeBackupSync(WebDavClient(server.url("/").toString(), "user", "pass"))
                val error = assertFailsWith<IllegalArgumentException> {
                    sync.run(null, true, null, local = { valid },
                        apply = { _, _ -> error("不得写入本机数据") }, saveBase = { _, _ -> error("不得写入同步基线") })
                }
                assertTrue(error.message.orEmpty().contains(source.name))
                assertEquals(1, server.requestCount)
                assertEquals("GET", server.takeRequest().method)
            }
        }
    }

    @Test fun missingRemoteRequiresExplicitRecreationAndStillUsesPreconditions() = runBlocking {
        MockWebServer().use { server ->
            val files = mutableMapOf<String, Pair<String, ByteArray>>()
            var revision = 0
            server.dispatcher = object : Dispatcher() {
                @Synchronized override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    val previous = files[path]
                    return when (request.method) {
                        "GET" -> previous?.let {
                            MockResponse().setHeader("ETag", it.first).setBody(Buffer().write(it.second))
                        } ?: MockResponse().setResponseCode(404)
                        "PUT" -> {
                            val create = previous == null && request.getHeader("If-None-Match") == "*"
                            val replace = previous != null && previous.first == request.getHeader("If-Match")
                            if (!create && !replace) return MockResponse().setResponseCode(412)
                            val tag = "\"v${++revision}\""
                            files[path] = tag to request.body.readByteArray()
                            MockResponse().setResponseCode(201).setHeader("ETag", tag)
                        }
                        "DELETE" -> {
                            files.remove(path)
                            MockResponse().setResponseCode(204)
                        }
                        else -> MockResponse().setResponseCode(405)
                    }
                }
            }
            val sync = NativeBackupSync(WebDavClient(server.url("/").toString(), "user", "pass"))
            val original = NativeBackupCodec.decode(fixture)
            var local = NativeBackup()
            var base: NativeBackup? = original
            var verified = false
            suspend fun run(recreate: Boolean) = sync.run(
                base, verified, null, recreate, { local },
                { _, merged -> local = merged; true },
                { saved, checked -> base = saved; verified = checked },
            )
            assertFailsWith<NativeBackupMissing> { run(false) }
            assertTrue(run(true))
            assertTrue(verified)
            assertEquals(original, local)
            assertTrue(run(false))
        }
    }
}
