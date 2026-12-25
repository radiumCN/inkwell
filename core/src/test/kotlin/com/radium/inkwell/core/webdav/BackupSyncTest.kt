package com.radium.inkwell.core.webdav

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupSyncTest {
    private val server = MockWebServer().also { it.start() }
    private val path = "inkwell/backup.json.gz"
    private fun client() = WebDavClient(server.url("/dav").toString(), "user", "pass")
    private fun payload(id: String) = BackupPayload(
        deviceId = id, exportedAt = 1,
        books = listOf(BackupBook(id = id, type = 1, title = id, updatedAt = 1)),
    )
    private fun response(payload: BackupPayload, etag: String? = "\"v1\"") =
        MockResponse().setBody(Buffer().write(BackupCodec.encode(payload))).apply {
            etag?.let { setHeader("ETag", it) }
        }

    @AfterTest fun close() = server.shutdown()

    @Test fun `conditional write preserves legacy remote subscriptions without local entries`() = runBlocking {
        val legacy = listOf(
            BackupRssSource(id = "a", name = "旧源", json = "{}", sourceJson = "raw", groupName = "技术", updatedAt = 10),
            BackupRssSource(id = "b", name = "已删除", json = "{}", deleted = true, updatedAt = 20),
        )
        server.enqueue(response(payload("remote").copy(rssSources = legacy)))
        server.enqueue(MockResponse().setResponseCode(204))
        BackupSync(client()).run(path, { payload("local") }, {})

        assertEquals("GET", server.takeRequest().method)
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("\"v1\"", put.getHeader("If-Match"))
        val uploaded = BackupCodec.decode(put.body.readByteArray())
        assertEquals(legacy, uploaded.rssSources)
        assertEquals(setOf("remote", "local"), uploaded.books.map { it.id }.toSet())
    }

    @Test fun `two devices reading same version preserve both updates after conditional conflict`() = runBlocking {
        val firstReads = CountDownLatch(2)
        val reads = AtomicInteger()
        var remote = BackupPayload(deviceId = "remote", exportedAt = 1)
        var revision = 1
        val lock = Any()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "GET") {
                    val result = synchronized(lock) { response(remote, "\"v$revision\"") }
                    if (reads.incrementAndGet() <= 2) {
                        firstReads.countDown()
                        check(firstReads.await(5, TimeUnit.SECONDS))
                    }
                    return result
                }
                check(request.method == "PUT")
                return synchronized(lock) {
                    if (request.getHeader("If-Match") != "\"v$revision\"") {
                        MockResponse().setResponseCode(412)
                    } else {
                        remote = BackupCodec.decode(request.body.readByteArray())
                        revision++
                        MockResponse().setResponseCode(204).setHeader("ETag", "\"v$revision\"")
                    }
                }
            }
        }
        suspend fun sync(id: String) {
            var local = payload(id)
            BackupSync(client()).run(path, { local }) { merged ->
                local = local.copy(books = merged.books)
            }
        }
        val a = async(Dispatchers.IO) { sync("a") }
        val b = async(Dispatchers.IO) { sync("b") }
        a.await()
        b.await()
        assertEquals(setOf("a", "b"), remote.books.map { it.id }.toSet())
        assertEquals(3, revision)
        assertEquals(3, reads.get())
    }

    @Test fun `first creation uses create-only condition and retries a racing creation`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(412))
        server.enqueue(response(payload("b"), "\"b\""))
        server.enqueue(MockResponse().setResponseCode(204).setHeader("ETag", "\"merged\""))
        val result = BackupSync(client()).run(path, { payload("a") }, {})
        assertEquals("etag:\"merged\"", result.remoteVersion)
        assertEquals("GET", server.takeRequest().method)
        val create = server.takeRequest()
        assertEquals("*", create.getHeader("If-None-Match"))
        assertNull(create.getHeader("If-Match"))
        server.takeRequest()
        val retry = server.takeRequest()
        assertEquals("\"b\"", retry.getHeader("If-Match"))
        assertEquals(setOf("a", "b"), BackupCodec.decode(retry.body.readByteArray()).books.map { it.id }.toSet())
    }

    @Test fun `version mark comes from PUT response without a later HEAD`() = runBlocking {
        server.enqueue(response(payload("b")))
        server.enqueue(MockResponse().setResponseCode(204).setHeader("ETag", "\"mine\""))
        val result = BackupSync(client()).run(path, { payload("a") }, {})
        assertEquals("etag:\"mine\"", result.remoteVersion)
        assertEquals(2, server.requestCount)
    }

    @Test fun `lost put response can be confirmed by reading the committed backup`() = runBlocking {
        val newBackup = payload("a")
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(response(newBackup, "\"confirmed\""))
        val http = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
        val client = WebDavClient(server.url("/dav").toString(), "user", "pass", http)
        assertEquals("etag:\"confirmed\"", BackupSync(client).run(path, { newBackup }, {}).remoteVersion)
        assertEquals(listOf("GET", "PUT", "GET"), List(3) { server.takeRequest().method })
    }

    @Test fun `PUT without ETag does not claim a remote version`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(201))
        assertNull(BackupSync(client()).run(path, { payload("a") }, {}).remoteVersion)
        assertEquals(2, server.requestCount)
    }

    @Test fun `ordinary servers require a single strong ETag for overwrite`() = runBlocking {
        val invalidTags = listOf(null, "W/\"v1\"", "v1", "*", "\"v1\", \"v2\"")
        for (etag in invalidTags) {
            server.enqueue(response(payload("b"), etag))
            var applied = false
            val e = assertFailsWith<IOException> {
                BackupSync(client()).run(path, { payload("a") }, { applied = true })
            }
            assertTrue(e.message!!.contains("未覆盖上传"))
            assertTrue(applied)
            assertEquals("GET", server.takeRequest().method)
        }
        assertEquals(invalidTags.size, server.requestCount)
    }

    @Test fun `unchanged backup requires no PUT and uses the GET version`() = runBlocking {
        val same = payload("a")
        server.enqueue(response(same, "\"same\""))
        assertEquals("etag:\"same\"", BackupSync(client()).run(path, { same }, {}).remoteVersion)
        assertEquals(1, server.requestCount)
    }

    @Test fun `first sync after upgrade restores the missing term without replacing the remote backup`() = runBlocking {
        val rule = BackupReplaceRule(id = "r", name = "净化", pattern = "", simplifiedPattern = "广告", updatedAt = 100)
        val remote = payload("a").copy(replaceRules = listOf(rule))
        var local = remote.copy(replaceRules = listOf(rule.copy(simplifiedPattern = null)))
        server.enqueue(response(remote))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(201))
        BackupSync(client()).run(path, { local }) { merged ->
            local = local.copy(replaceRules = merged.changedReplaceRules)
        }
        assertEquals(listOf(rule), local.replaceRules)
        assertEquals(3, server.requestCount)
        assertEquals("/dav/$path", server.takeRequest().path)
        val termsPath = server.takeRequest().path
        val written = server.takeRequest()
        assertEquals(termsPath, written.path)
        assertTrue(written.path != "/dav/$path")
        assertEquals("*", written.getHeader("If-None-Match"))
        assertEquals(listOf(rule), BackupCodec.decode(written.body.readByteArray()).replaceRules)
    }

    @Test fun `new device restores simplified terms after an old device rewrites the shared file`() = runBlocking {
        val rule = BackupReplaceRule(id = "r", name = "净化", pattern = "", simplifiedPattern = "广告", updatedAt = 100)
        val first = payload("a").copy(replaceRules = listOf(rule, rule.copy(id = "deleted"), rule.copy(id = "edited")))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(201))
        server.enqueue(MockResponse().setResponseCode(201))
        BackupSync(client()).run(path, { first }, {})
        repeat(2) { server.takeRequest() }
        val termsPut = server.takeRequest()
        val terms = BackupCodec.decode(termsPut.body.readByteArray())
        val shared = BackupCodec.decode(server.takeRequest().body.readByteArray())

        // 0.6.4 的数据模型回写时丢弃 simplifiedPattern，并可能同时更新进度、启停、删除或匹配词。
        val legacy = shared.copy(
            books = shared.books.map { it.copy(readChapterIndex = 3, readAt = 200) },
            replaceRules = shared.replaceRules.map {
                it.copy(simplifiedPattern = null, enabled = false, deleted = it.id == "deleted",
                    pattern = if (it.id == "edited") "新匹配词" else "", updatedAt = 200)
            },
        )
        server.enqueue(response(legacy, "\"legacy\""))
        server.enqueue(response(terms))
        server.enqueue(MockResponse().setResponseCode(204))
        val fresh = BackupPayload(deviceId = "fresh", exportedAt = 300)
        var restored: BackupMerger.MergeResult? = null
        BackupSync(client()).run(path, { fresh }) { restored = it }
        assertEquals("/dav/$path", server.takeRequest().path)
        assertEquals(termsPut.path, server.takeRequest().path)
        val repaired = server.takeRequest()
        assertEquals("\"legacy\"", repaired.getHeader("If-Match"))
        val expected = legacy.replaceRules.map { if (it.id == "edited") it else it.copy(simplifiedPattern = "广告") }
        val applied = checkNotNull(restored)
        assertEquals(expected, applied.changedReplaceRules)
        assertEquals(3, applied.changedBooks.single().readChapterIndex)
        assertEquals(expected, BackupCodec.decode(repaired.body.readByteArray()).replaceRules)
    }

    @Test fun `corrupt and future backups remain untouched`() = runBlocking {
        server.enqueue(MockResponse().setBody("truncated gzip"))
        server.enqueue(response(payload("future").copy(version = 99)))
        repeat(2) {
            assertFailsWith<IOException> {
                BackupSync(client()).run(path, { error("must not read local") }, { error("must not apply") })
            }
            assertEquals("GET", server.takeRequest().method)
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun `repeated conflicts stop after three attempts`() = runBlocking {
        repeat(3) {
            server.enqueue(response(payload("b")))
            server.enqueue(MockResponse().setResponseCode(412))
        }
        assertFailsWith<IOException> { BackupSync(client()).run(path, { payload("a") }, {}) }
        assertEquals(6, server.requestCount)
    }
    @Test fun `conflict retry keeps remote deletion without resurrecting stale progress`() = runBlocking {
        val original = BackupBook(id = "shared", type = 3, title = "共享书", updatedAt = 100, readAt = 100)
        val first = payload("remote").copy(books = listOf(original))
        val changed = first.copy(books = listOf(original.copy(
            deleted = true, updatedAt = 300, readAt = 200, readChapterIndex = 42, readCharOffset = 128,
        )))
        server.enqueue(response(first))
        server.enqueue(MockResponse().setResponseCode(412))
        server.enqueue(response(changed, "\"new\""))
        server.enqueue(MockResponse().setResponseCode(204))
        var local = payload("local").copy(books = listOf(original, payload("local").books.single()))
        var snapshots = 0
        BackupSync(client()).run(path, { snapshots++; local }) { merged ->
            local = local.copy(books = merged.books)
            if (snapshots == 1) local = local.copy(books = local.books + payload("just-added").books.single())
        }
        repeat(3) { server.takeRequest() }
        val uploaded = BackupCodec.decode(server.takeRequest().body.readByteArray())
        assertEquals(2, snapshots)
        assertEquals(setOf("shared", "local", "just-added"), uploaded.books.map { it.id }.toSet())
        val shared = uploaded.books.single { it.id == "shared" }
        assertTrue(shared.deleted)
        assertEquals(0, shared.readChapterIndex)
        assertEquals(0, shared.readCharOffset)
        assertEquals(0L, shared.readAt)
    }

    @Test fun `persistent conflicts stop after three attempts`() = runBlocking {
        repeat(3) {
            server.enqueue(response(payload("b")))
            server.enqueue(MockResponse().setResponseCode(412))
        }
        val e = assertFailsWith<IOException> { BackupSync(client()).run(path, { payload("a") }, {}) }
        assertTrue(e.message!!.contains("稍后重试"))
        assertEquals(6, server.requestCount)
    }

    @Test fun `legacy decoder accepts exactly the decompressed limit`() {
        val compressed = gzip(jsonWithPadding(64 * 1024 * 1024))
        assertEquals("x", BackupCodec.decode(compressed).deviceId)
    }

    @Test fun `legacy decoder rejects oversized compressed and decompressed backups`() {
        assertFailsWith<IllegalArgumentException> {
            BackupCodec.decode(ByteArray(LEGACY_BACKUP_MAX_BYTES + 1))
        }
        val compressed = gzip(jsonWithPadding(64 * 1024 * 1024 + 1))
        assertFailsWith<IllegalArgumentException> { BackupCodec.decode(compressed) }
    }

    @Test fun `official sync rejects an oversized remote before reading local or writing`() = runBlocking {
        server.enqueue(MockResponse().setBody("small")
            .setHeader("Content-Length", (LEGACY_BACKUP_MAX_BYTES + 1).toString()))
        var readLocal = false
        var applied = false
        val error = assertFailsWith<IOException> {
            BackupSync(client()).run(path, {
                readLocal = true
                payload("local")
            }) { applied = true }
        }
        assertTrue(error.message.orEmpty().contains("远端文件超过允许的大小"))
        assertTrue(!readLocal && !applied)
        assertEquals(1, server.requestCount)
    }

    @Test fun `official sync rejects an oversized local before applying or writing`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        val hugeSource = BackupSource(
            id = "source", name = "source", json = "x".repeat(64 * 1024 * 1024),
        )
        var applied = false
        val error = assertFailsWith<IllegalArgumentException> {
            BackupSync(client()).run(path, { payload("local").copy(sources = listOf(hugeSource)) }) {
                applied = true
            }
        }
        assertTrue(error.message.orEmpty().contains("解压后超过 64 MiB"))
        assertTrue(!applied)
        assertEquals(1, server.requestCount)
    }

    @Test fun `device sync rejects an oversized local before applying or publishing`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(201)) // DeviceBackups.prepare() / MKCOL
        server.enqueue(MockResponse().setResponseCode(207).setBody("<d:multistatus xmlns:d=\"DAV:\"/>")) // empty PROPFIND
        val hugeSource = BackupSource(
            id = "source", name = "source", json = "x".repeat(64 * 1024 * 1024),
        )
        var applied = false
        val error = assertFailsWith<IllegalArgumentException> {
            BackupSync(client()).runDevices(path, "device", {
                payload("local").copy(sources = listOf(hugeSource))
            }) { applied = true }
        }
        assertTrue(error.message.orEmpty().contains("解压后超过 64 MiB"))
        assertTrue(!applied)
        val requests = List(3) { server.takeRequest() }
        assertEquals(listOf("GET", "MKCOL", "PROPFIND"), requests.map { it.method })
        assertEquals("/dav/$path", requests.first().path)
        assertTrue(requests.none { it.method == "PUT" })
    }

    private fun jsonWithPadding(size: Int): ByteArray {
        val prefix = "{\"deviceId\":\"x\",\"exportedAt\":0,\"padding\":\"".toByteArray()
        val suffix = "\"}".toByteArray()
        require(size >= prefix.size + suffix.size)
        return ByteArray(size).also { bytes ->
            prefix.copyInto(bytes)
            bytes.fill('x'.code.toByte(), prefix.size, size - suffix.size)
            suffix.copyInto(bytes, size - suffix.size)
        }
    }

    private fun gzip(raw: ByteArray): ByteArray = ByteArrayOutputStream().also { output ->
        GZIPOutputStream(output).use { it.write(raw) }
    }.toByteArray()

    @Test fun `official sync preserves decompressed limit error on oversized remote`() = runBlocking {
        val compressed = gzip(jsonWithPadding(64 * 1024 * 1024 + 1))
        server.enqueue(MockResponse().setBody(Buffer().write(compressed)).setHeader("ETag", "\"big\""))
        val error = assertFailsWith<BackupLimitExceededException> {
            BackupSync(client()).run(path, { error("must not read local") }, { error("must not apply") })
        }
        assertTrue(error.message.orEmpty().contains("解压后超过 64 MiB"))
        assertTrue(error.isBackupLimitExceeded())
    }

    @Test fun `official sync preserves memory failure message when validator throws OOM`() = runBlocking {
        server.enqueue(response(payload("remote")))
        val error = assertFailsWith<IOException> {
            BackupSync(client(), validateRemote = { throw IOException("备份解码时内存不足，本次同步已跳过", OutOfMemoryError("oom")) })
                .run(path, { error("must not read local") }, { error("must not apply") })
        }
        assertTrue(error.message.orEmpty().contains("内存不足"))
        assertTrue(error.containsOutOfMemoryError())
    }

    @Test fun `authentication error is not retried as a conflict`() = runBlocking {
        server.enqueue(response(payload("b")))
        server.enqueue(MockResponse().setResponseCode(401))
        val e = assertFailsWith<WebDavClient.WebDavException> {
            BackupSync(client()).run(path, { payload("a") }, {})
        }
        assertEquals(401, e.code)
        assertEquals(2, server.requestCount)
    }

}
