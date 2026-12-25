package com.radium.inkwell.core.webdav

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TagBackupTest {

    @Test
    fun `codec roundtrip preserves groups tags and bookTags in canonical order`() {
        val payload = TagBackup(
            groups = listOf(
                BackupTagGroup(id = "g2", name = "状态", sortOrder = 2, updatedAt = 200L),
                BackupTagGroup(id = "g1", name = "题材", sortOrder = 1, updatedAt = 100L),
            ),
            tags = listOf(
                BackupTag(id = "t2", groupId = "g1", name = "科幻", sortOrder = 2, updatedAt = 210L),
                BackupTag(id = "t1", groupId = "g1", name = "玄幻", sortOrder = 1, updatedAt = 110L, deleted = true),
            ),
            bookTags = listOf(
                BackupBookTag(bookId = "b2", tagId = "t2", deleted = false, updatedAt = 300L),
                BackupBookTag(bookId = "b1", tagId = "t2", deleted = true, updatedAt = 350L),
            ),
        )

        val encoded = TagBackupCodec.encode(payload)
        val decoded = TagBackupCodec.decode(encoded)
        assertEquals(payload.canonical(), decoded)
    }

    @Test
    fun `codec rejects duplicate IDs and invalid format`() {
        assertFailsWith<IllegalArgumentException> {
            TagBackupCodec.encode(
                TagBackup(
                    groups = listOf(
                        BackupTagGroup(id = "g1", name = "A"),
                        BackupTagGroup(id = "g1", name = "B"),
                    ),
                ),
            )
        }
        assertFailsWith<IllegalArgumentException> {
            TagBackupCodec.encode(TagBackup(version = 99))
        }
    }

    @Test
    fun `merge applies per-record LWW and per-edge book tag LWW deterministically`() {
        val local = TagBackup(
            groups = listOf(
                BackupTagGroup(id = "g1", name = "题材", sortOrder = 0, updatedAt = 100L),
                BackupTagGroup(id = "g2", name = "旧组", sortOrder = 1, updatedAt = 100L),
            ),
            tags = listOf(
                BackupTag(id = "t1", groupId = "g1", name = "玄幻", sortOrder = 0, updatedAt = 100L),
                BackupTag(id = "t2", groupId = "g1", name = "都市", sortOrder = 1, updatedAt = 200L, deleted = true),
            ),
            bookTags = listOf(
                // Device A added t1 to b1 at t=100, removed t2 from b1 at t=300
                BackupBookTag(bookId = "b1", tagId = "t1", deleted = false, updatedAt = 100L),
                BackupBookTag(bookId = "b1", tagId = "t2", deleted = true, updatedAt = 300L),
            ),
        )
        val remote = TagBackup(
            groups = listOf(
                BackupTagGroup(id = "g1", name = "类型", sortOrder = 0, updatedAt = 150L),
                BackupTagGroup(id = "g2", name = "旧组", sortOrder = 1, updatedAt = 100L, deleted = true),
            ),
            tags = listOf(
                BackupTag(id = "t1", groupId = "g1", name = "仙侠", sortOrder = 0, updatedAt = 90L),
                BackupTag(id = "t2", groupId = "g1", name = "都市", sortOrder = 1, updatedAt = 150L, deleted = false),
                BackupTag(id = "t3", groupId = "", name = "神作", sortOrder = 0, updatedAt = 250L),
            ),
            bookTags = listOf(
                // Device B kept t1, still had t2 at older t=120, and added t3 at t=260
                BackupBookTag(bookId = "b1", tagId = "t1", deleted = false, updatedAt = 100L),
                BackupBookTag(bookId = "b1", tagId = "t2", deleted = false, updatedAt = 120L),
                BackupBookTag(bookId = "b1", tagId = "t3", deleted = false, updatedAt = 260L),
            ),
        )

        val mergedLR = TagBackupMerge.merge(local, remote)
        val mergedRL = TagBackupMerge.merge(remote, local)
        // Commutativity check
        assertEquals(mergedLR, mergedRL)

        // Group g1 updated by remote (150 > 100); g2 tie broken by deleted=true
        assertEquals("类型", mergedLR.groups.first { it.id == "g1" }.name)
        assertTrue(mergedLR.groups.first { it.id == "g2" }.deleted)

        // Tag t1 stays local (100 > 90); t2 stays deleted (200 > 150); t3 added from remote
        assertEquals("玄幻", mergedLR.tags.first { it.id == "t1" }.name)
        assertTrue(mergedLR.tags.first { it.id == "t2" }.deleted)
        assertEquals("神作", mergedLR.tags.first { it.id == "t3" }.name)

        // Per-edge LWW: b1+t1 live, b1+t2 deleted (300 > 120), b1+t3 live
        assertFalse(mergedLR.bookTags.first { it.bookId == "b1" && it.tagId == "t1" }.deleted)
        assertTrue(mergedLR.bookTags.first { it.bookId == "b1" && it.tagId == "t2" }.deleted)
        assertFalse(mergedLR.bookTags.first { it.bookId == "b1" && it.tagId == "t3" }.deleted)
    }

    @Test
    fun `official sync skips upload when empty and merges across two devices with ETag`() = runBlocking {
        val store = ConcurrentHashMap<String, Pair<ByteArray, String>>()
        val etagSeq = AtomicInteger(1)
        val puts = AtomicInteger(0)

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when (request.method) {
                    "MKCOL" -> MockResponse().setResponseCode(201)
                    "GET" -> {
                        val entry = store[path] ?: return MockResponse().setResponseCode(404)
                        MockResponse()
                            .setResponseCode(200)
                            .addHeader("ETag", entry.second)
                            .setBody(Buffer().write(entry.first))
                    }
                    "PUT" -> {
                        val existing = store[path]
                        val ifNoneMatch = request.getHeader("If-None-Match")
                        val ifMatch = request.getHeader("If-Match")
                        if (ifNoneMatch == "*" && existing != null) {
                            return MockResponse().setResponseCode(412)
                        }
                        if (ifMatch != null && existing?.second != ifMatch) {
                            return MockResponse().setResponseCode(412)
                        }
                        val newEtag = "\"v${etagSeq.getAndIncrement()}\""
                        store[path] = request.body.readByteArray() to newEtag
                        puts.incrementAndGet()
                        MockResponse().setResponseCode(201).addHeader("ETag", newEtag)
                    }
                    "DELETE" -> {
                        store.remove(path)
                        MockResponse().setResponseCode(204)
                    }
                    else -> MockResponse().setResponseCode(405)
                }
            }
        }
        server.start()
        try {
            val client = WebDavClient(server.url("/dav").toString(), "u", "p")
            val sync = TagBackupSync(client)

            // Both local and remote empty -> does not upload anything
            val emptyResult = sync.run(
                verified = true,
                local = { TagBackup() },
                apply = { _, _ -> true },
            )
            assertFalse(emptyResult.synced)
            assertEquals(0, puts.get())

            // Device A pushes group + tag
            var devA = TagBackup(
                groups = listOf(BackupTagGroup("g1", "题材", 0, 100L)),
                tags = listOf(BackupTag("t1", "g1", "玄幻", 0, 100L)),
                bookTags = listOf(BackupBookTag("b1", "t1", false, 100L)),
            )
            val resA = sync.run(
                verified = true,
                local = { devA },
                apply = { _, merged -> devA = merged; true },
            )
            assertTrue(resA.synced)
            assertEquals(1, puts.get())

            // Device B has its own tag t2 and syncs -> merges both and uploads once
            var devB = TagBackup(
                groups = listOf(BackupTagGroup("g1", "题材", 0, 100L)),
                tags = listOf(BackupTag("t2", "g1", "科幻", 1, 200L)),
                bookTags = listOf(BackupBookTag("b1", "t2", false, 200L)),
            )
            val resB = sync.run(
                verified = true,
                local = { devB },
                apply = { _, merged -> devB = merged; true },
            )
            assertTrue(resB.synced)
            assertEquals(setOf("t1", "t2"), devB.tags.map { it.id }.toSet())
            assertEquals(2, puts.get())

            // Device A syncs again -> pulls t2, no upload needed because remote == merged
            val resA2 = sync.run(
                verified = true,
                local = { devA },
                apply = { _, merged -> devA = merged; true },
            )
            assertTrue(resA2.synced)
            assertEquals(devB, devA)
            assertEquals(2, puts.get())
        } finally {
            server.shutdown()
        }
    }
}
