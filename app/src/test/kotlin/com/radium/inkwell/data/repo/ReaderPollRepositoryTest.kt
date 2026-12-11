package com.radium.inkwell.data.repo

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.core.okio.OkioStorage
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Duration
import kotlin.test.*

class ReaderPollRepositoryTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var scope: CoroutineScope
    private lateinit var prefs: DataStore<Preferences>
    private val server = MockWebServer()
    private var elapsed = 100L
    private var wallTime = 1_800_000_000_000L

    @BeforeTest fun start() = server.start()
    @AfterTest fun finish() = runBlocking {
        if (::scope.isInitialized) scope.coroutineContext[Job]?.cancelAndJoin()
        server.shutdown()
    }

    private suspend fun restart(): ReaderPollRepository {
        if (::scope.isInitialized) scope.coroutineContext[Job]?.cancelAndJoin()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val path = File(folder.root, "poll.preferences_pb").toOkioPath()
        val storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer) { path }
        prefs = PreferenceDataStoreFactory.create(storage = storage, scope = scope)
        return ReaderPollRepository(prefs, OkHttpClient(), server.url("/").toString().trimEnd('/'),
            { PollAudience("beta", 5) }, { elapsed }, { wallTime })
    }

    private fun campaign(id: Long) = MockResponse().setBody(
        """{"id":$id,"question":"想保留吗？","options":[{"id":1,"label":"想"},{"id":2,"label":"不确定"}],
            "allow_note":true,"ends_at":"2026-12-04T00:00:00Z","server_now":"2026-12-03T00:00:00Z"}"""
    )

    @Test fun `only skipped or voted IDs stay hidden across campaigns and restarts`() = runBlocking {
        var repo = restart()
        server.enqueue(campaign(1))
        repo.refresh()
        assertEquals(1L, repo.invitation.first().poll?.id)
        repo.markOpened(1)
        assertTrue(repo.invitation.first().opened)
        repo.finish(1)
        repo = restart()
        server.enqueue(campaign(1))
        repo.refresh()
        assertNull(repo.invitation.first().poll)
        server.enqueue(campaign(2))
        repo.refresh(true)
        assertEquals(2L, repo.invitation.first().poll?.id)
        assertFalse(repo.invitation.first().opened)
        server.enqueue(MockResponse().setResponseCode(201))
        assertEquals(201, repo.submit(2, 1, ""))
        repo = restart()
        for (completed in listOf(1L, 2L)) {
            server.enqueue(campaign(completed))
            repo.refresh(true)
            assertNull(repo.invitation.first().poll)
        }
        server.enqueue(campaign(3))
        repo.refresh(true)
        assertEquals(3L, repo.invitation.first().poll?.id)
    }

    @Test fun `upgrade keeps last finished ID and ignores the old exposure timestamp`() = runBlocking {
        var repo = restart()
        prefs.edit {
            it[longPreferencesKey("last_shown_id")] = 7
            it[longPreferencesKey("last_shown_at")] = wallTime
            it[longPreferencesKey("last_finished_id")] = 7
        }
        server.enqueue(campaign(7))
        repo.refresh()
        assertNull(repo.invitation.first().poll)
        server.enqueue(campaign(8))
        repo.refresh(true)
        assertEquals(8L, repo.invitation.first().poll?.id)
        repo.finish(8)
        repo = restart()
        server.enqueue(campaign(7))
        repo.refresh()
        assertNull(repo.invitation.first().poll)
    }

    @Test fun `disabled invitations make no request and expired invites disappear`() = runBlocking {
        val repo = restart()
        repo.setEnabled(false)
        repo.refresh(true)
        assertEquals(0, server.requestCount)
        repo.setEnabled(true)
        server.enqueue(campaign(3))
        repo.refresh()
        assertEquals("/api/v1/polls/current?channel=beta&version_code=5", server.takeRequest().path)
        elapsed += Duration.ofDays(1).toMillis()
        assertNull(repo.invitation.first().poll)
    }

    @Test fun `no campaign is cached across cold starts and a new campaign is fetched after six hours`() = runBlocking {
        var repo = restart()
        server.enqueue(MockResponse().setResponseCode(204))
        repo.refresh()
        repo = restart()
        repo.refresh()
        assertEquals(1, server.requestCount)
        wallTime += Duration.ofHours(6).toMillis()
        elapsed += Duration.ofHours(6).toMillis()
        server.enqueue(campaign(8))
        repo.refresh()
        assertEquals(8L, repo.invitation.first().poll?.id)
    }

    @Test fun `retry after process restart replays identical token option and note`() = runBlocking {
        var repo = restart()
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(503, repo.submit(4, 1, "原始答案"))
        val first = server.takeRequest()
        repo = restart()
        server.enqueue(campaign(4))
        repo.refresh()
        server.takeRequest()
        assertEquals("原始答案", repo.invitation.first().pending?.note)
        server.enqueue(MockResponse().setResponseCode(200))
        assertEquals(200, repo.submit(4, 2, ""))
        val retry = server.takeRequest()
        assertEquals("/api/v1/polls/4/ballot", retry.path)
        assertEquals(first.body.readUtf8(), retry.body.readUtf8())
        assertNull(repo.invitation.first().poll)
    }

    @Test fun `closing an unconfirmed poll queues one notice across restarts`() = runBlocking {
        var repo = restart()
        server.enqueue(MockResponse().setResponseCode(503))
        assertEquals(503, repo.submit(7, 1, ""))
        assertFalse(repo.invitation.first().unconfirmedNotice)

        server.enqueue(MockResponse().setResponseCode(503))
        assertFailsWith<java.io.IOException> { repo.refresh(force = true) }
        assertFalse(repo.invitation.first().unconfirmedNotice)

        server.enqueue(MockResponse().setResponseCode(204))
        repo.refresh(force = true)
        repo = restart()
        assertTrue(repo.invitation.first().unconfirmedNotice)
        assertTrue(repo.consumeUnconfirmedNotice())
        assertFalse(repo.consumeUnconfirmedNotice())

        repo = restart()
        server.enqueue(MockResponse().setResponseCode(204))
        repo.refresh(force = true)
        assertFalse(repo.invitation.first().unconfirmedNotice)
        assertFalse(repo.consumeUnconfirmedNotice())
        assertEquals(listOf("PUT", "GET", "GET", "GET"), List(4) { server.takeRequest().method })
        assertEquals(4, server.requestCount)
    }
}
