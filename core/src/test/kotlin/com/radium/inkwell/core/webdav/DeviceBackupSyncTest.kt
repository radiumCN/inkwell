package com.radium.inkwell.core.webdav

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DeviceBackupSyncTest {
    @Test fun `devices publish concurrently on WebDAV without ETags or locks`() = runBlocking {
        val firstListings = CountDownLatch(2)
        val listings = AtomicInteger()
        withDav(beforeListing = {
            if (listings.incrementAndGet() <= 2) {
                firstListings.countDown()
                check(firstListings.await(5, TimeUnit.SECONDS))
            }
        }) { client, dav ->
            val old = BackupCodec.encode(payload("old"))
            dav.files["/dav/$LEGACY"] = old
            val android = async(Dispatchers.IO) { sync(client, "android:a", payload("a")) }
            val web = async(Dispatchers.IO) { sync(client, "web:b", payload("b")) }
            assertEquals(setOf("a", "old"), android.await().books.map { it.id }.toSet())
            assertEquals(setOf("b", "old"), web.await().books.map { it.id }.toSet())
            val fresh = sync(client, "android:restored", payload())
            assertEquals(setOf("a", "b", "old"), fresh.books.map { it.id }.toSet())
            assertContentEquals(old, dav.files["/dav/$LEGACY"])
            assertEquals(3, dav.files.keys.count { it.startsWith(DEVICE_DIR) })
            val puts = dav.puts.get()
            assertEquals(fresh, sync(client, "android:restored", fresh))
            assertEquals(puts, dav.puts.get())
        }
    }

    @Test fun `device upgrade preserves legacy subscriptions when replacing its own snapshot`() = runBlocking {
        withDav { client, dav ->
            val source = BackupRssSource(id = "a", name = "旧源", json = "{}", groupName = "技术", updatedAt = 1)
            val deleted = source.copy(id = "b", deleted = true, updatedAt = 2)
            sync(client, "android:a", payload("before").copy(rssSources = listOf(source, deleted)))
            val previous = dav.files.keys.single()
            val shared = BackupCodec.encode(payload("shared").copy(rssSources = listOf(source.copy(id = "b"))))
            dav.files["/dav/$LEGACY"] = shared

            val local = sync(client, "android:a", payload("after"))
            assertTrue(local.rssSources.isEmpty())
            assertEquals(setOf("before", "shared", "after"), local.books.map { it.id }.toSet())
            assertTrue(previous !in dav.files.keys)
            assertContentEquals(shared, dav.files["/dav/$LEGACY"])
            val published = dav.files.filterKeys { it.startsWith(DEVICE_DIR) }.values.single()
            assertEquals(setOf(source, deleted), BackupCodec.decode(published).rssSources.toSet())
        }
    }

    @Test fun `an incomplete upload leaves the previous verified backup usable`() = runBlocking {
        withDav { client, dav ->
            val before = sync(client, "android:a", payload("a"))
            val previousName = dav.files.keys.single()
            val updated = before.copy(books = before.books + payload("later").books)
            dav.truncateNext.set(true)
            assertFailsWith<IOException> { sync(client, "android:a", updated) }
            assertTrue(previousName in dav.files.keys)
            assertEquals(setOf("a"), sync(client, "web:new", payload()).books.map { it.id }.toSet())
            sync(client, "android:a", updated)
            assertTrue(previousName !in dav.files.keys)
            assertEquals(setOf("a", "later"), sync(client, "web:new", payload()).books.map { it.id }.toSet())
        }
    }

    @Test fun `device sync surfaces OOM error instead of skipping file on digest mismatch`() = runBlocking {
        withDav { client, dav ->
            val bytes = BackupCodec.encode(payload("a"))
            val wrongDigest = "0".repeat(64)
            val writer = "1".repeat(64)
            val gen = "2".repeat(32)
            dav.files["${DEVICE_DIR}backup-$writer-$wrongDigest-$gen.json.gz"] = bytes
            val sync = BackupSync(client, validateRemote = {
                throw IOException("备份解码时内存不足，本次同步已跳过", OutOfMemoryError("oom"))
            })
            val error = assertFailsWith<IOException> {
                sync.runDevices(LEGACY, "android:a", { payload() }, {})
            }
            assertTrue(error.message.orEmpty().contains("内存不足"))
            assertTrue(error.containsOutOfMemoryError())
        }
    }

    private suspend fun sync(client: WebDavClient, device: String, initial: BackupPayload): BackupPayload {
        var local = initial
        BackupSync(client).runDevices(LEGACY, device, { local }) { local = local.copy(books = it.books) }
        return local
    }

    private fun payload(vararg ids: String) = BackupPayload(
        deviceId = "test", exportedAt = 1,
        books = ids.map { BackupBook(id = it, title = it, type = 1, updatedAt = 1) },
    )

    private suspend fun withDav(
        beforeListing: () -> Unit = {},
        test: suspend (WebDavClient, DeviceDav) -> Unit,
    ) {
        MockWebServer().use { server ->
            val dav = DeviceDav(beforeListing)
            server.dispatcher = dav
            test(WebDavClient(server.url("/dav/").toString(), "user", "password"), dav)
        }
    }

    private class DeviceDav(private val beforeListing: () -> Unit) : Dispatcher() {
        val files = ConcurrentHashMap<String, ByteArray>()
        val truncateNext = AtomicBoolean()
        val puts = AtomicInteger()

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = checkNotNull(request.path)
            return when (request.method) {
                "MKCOL" -> MockResponse().setResponseCode(201)
                "PROPFIND" -> {
                    check(path == DEVICE_DIR && request.getHeader("Depth") == "1")
                    val hrefs = files.keys.filter { it.startsWith(DEVICE_DIR) }
                    beforeListing()
                    val entries = hrefs.joinToString("") { "<d:response><d:href>$it</d:href></d:response>" }
                    MockResponse().setResponseCode(207).setBody("<d:multistatus xmlns:d=\"DAV:\">$entries</d:multistatus>")
                }
                "GET" -> files[path]?.let { MockResponse().setBody(Buffer().write(it)) }
                    ?: MockResponse().setResponseCode(404)
                "PUT" -> {
                    check(path.startsWith(DEVICE_DIR))
                    check(request.getHeader("If-Match") == null && request.getHeader("If-None-Match") == null)
                    val bytes = request.body.readByteArray()
                    val truncated = truncateNext.getAndSet(false)
                    check(files.putIfAbsent(path, if (truncated) bytes.copyOf(10) else bytes) == null)
                    puts.incrementAndGet()
                    MockResponse().setResponseCode(if (truncated) 503 else 201)
                }
                "DELETE" -> {
                    check(path.startsWith(DEVICE_DIR))
                    files.remove(path)
                    MockResponse().setResponseCode(204)
                }
                else -> MockResponse().setResponseCode(405)
            }
        }
    }

    private companion object {
        const val LEGACY = "inkwell/backup.json.gz"
        const val DEVICE_DIR = "/dav/inkwell/devices-v1/"
    }
}
