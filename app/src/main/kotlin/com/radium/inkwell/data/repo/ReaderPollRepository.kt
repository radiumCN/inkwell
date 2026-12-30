package com.radium.inkwell.data.repo

import com.radium.inkwell.util.DiagnosticTrace
import android.content.Context
import android.os.SystemClock
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.radium.inkwell.data.net.InkwellServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant

private val Context.pollStore by preferencesDataStore(name = "reader_poll")
private val enabledKey = booleanPreferencesKey("enabled")
private val emptyUntil = longPreferencesKey("empty_until")
private val emptyVersion = longPreferencesKey("empty_version")
private val openedId = longPreferencesKey("last_opened_id")
private val legacyFinishedId = longPreferencesKey("last_finished_id")
private val finishedIds = stringSetPreferencesKey("finished_ids")
private val pendingId = longPreferencesKey("pending_id")
private val pendingBody = stringPreferencesKey("pending_ballot")
private val pendingNoticeShown = booleanPreferencesKey("pending_notice_shown")

@Serializable
internal data class PollOption(val id: Int, val label: String)

@Serializable
internal data class ReaderPoll(
    val id: Long, val question: String, val options: List<PollOption>,
    @SerialName("allow_note") val allowNote: Boolean,
    @SerialName("ends_at") val endsAt: String,
    @SerialName("server_now") val serverNow: String,
)

@Serializable
internal data class PollBallot(
    val token: String,
    @SerialName("option_id") val option: Int,
    val note: String,
    val channel: String,
    @SerialName("version_code") val version: Long,
)

internal data class PollInvitation(
    val enabled: Boolean = false, val poll: ReaderPoll? = null,
    val opened: Boolean = false, val pending: PollBallot? = null,
    val unconfirmedNotice: Boolean = false,
)

internal data class PollAudience(val channel: String, val version: Long)

internal class ReaderPollRepository(
    private val store: DataStore<Preferences>,
    client: OkHttpClient,
    private val baseUrl: String,
    installedBuild: () -> PollAudience,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val wallTime: () -> Long = System::currentTimeMillis,
) {
    constructor(context: Context, client: OkHttpClient) : this(context.pollStore, client, InkwellServer.BASE, {
        val build = context.packageManager.getPackageInfo(context.packageName, 0)
        PollAudience(if (build.versionName.orEmpty().contains('-')) "beta" else "stable", build.longVersionCode)
    })

    private data class Available(val poll: ReaderPoll, val expiresAt: Long)
    private val build by lazy(installedBuild)
    private val json = Json { ignoreUnknownKeys = true }
    private val http = client.newBuilder().callTimeout(Duration.ofSeconds(8)).followRedirects(false).build()
    private val fetchLock = Mutex()
    private val available = MutableStateFlow<Available?>(null)
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val poll = available.transformLatest { window ->
        if (window != null) {
            val remaining = window.expiresAt - elapsed()
            if (remaining > 0) {
                emit(window.poll)
                delay(remaining)
            }
        }
        emit(null)
    }
    private var nextFetch = 0L

    val invitation = combine(store.data, poll) { prefs, active ->
        val enabled = prefs[enabledKey] != false
        val visible = active?.takeIf {
            enabled && prefs[legacyFinishedId] != it.id && it.id.toString() !in prefs[finishedIds].orEmpty()
        }
        val pending = if (visible != null && prefs[pendingId] == visible.id) {
            prefs[pendingBody]?.let { json.decodeFromString<PollBallot>(it) }
        } else null
        PollInvitation(
            enabled, visible, visible != null && prefs[openedId] == visible.id, pending,
            unconfirmedNotice = enabled && prefs[pendingNoticeShown] == false,
        )
    }.catch { failure ->
        if (failure !is IOException) throw failure
        emit(PollInvitation())
    }

    suspend fun setEnabled(value: Boolean) {
        store.edit { it[enabledKey] = value }
        if (!value) fetchLock.withLock {
            available.value = null
            nextFetch = 0
        }
    }

    suspend fun markOpened(id: Long) { store.edit { it[openedId] = id } }

    suspend fun consumeUnconfirmedNotice(): Boolean {
        var show = false
        store.edit {
            show = it[enabledKey] != false && it[pendingNoticeShown] == false
            if (show) it[pendingNoticeShown] = true
        }
        return show
    }

    suspend fun finish(id: Long) {
        store.edit { prefs ->
            // 旧版只记最后完成的一期；首次写新记录时一起并入。
            prefs[finishedIds] = buildSet {
                addAll(prefs[finishedIds].orEmpty())
                prefs[legacyFinishedId]?.let { add(it.toString()) }
                add(id.toString())
            }
            prefs.remove(legacyFinishedId)
            if (prefs[pendingId] == id) {
                prefs.remove(pendingBody)
                prefs.remove(pendingId)
                prefs.remove(pendingNoticeShown)
            }
        }
    }

    // Return the next eligibility check on the monotonic clock. Only resumed screens run this loop.
    suspend fun refresh(force: Boolean = false): Long = withContext(Dispatchers.IO) {
        fetchLock.withLock {
            val now = elapsed()
            if (!force && nextFetch > now) return@withLock nextFetch - now
            val prefs = store.data.first()
            if (prefs[enabledKey] == false) {
                available.value = null
                return@withLock Duration.ofHours(6).toMillis()
            }
            // An empty campaign should not generate a network request at every cold start.
            val emptyRemaining = ((prefs[emptyUntil] ?: 0L) - wallTime()).coerceAtMost(Duration.ofHours(6).toMillis())
            if (!force && prefs[emptyVersion] == build.version && emptyRemaining > 0) {
                nextFetch = now + emptyRemaining
                return@withLock emptyRemaining
            }
            val req = Request.Builder()
                .url("$baseUrl/api/v1/polls/current?channel=${build.channel}&version_code=${build.version}")
                .build()
            try {
                val (status, current) = http.newCall(req).execute().use {
                    val campaign = when (it.code) {
                        204, 404 -> null
                        200 -> json.decodeFromString<ReaderPoll>(it.body.string())
                        else -> throw IOException("投票服务暂不可用")
                    }
                    it.code to campaign
                }
                val window = current?.let {
                    require(it.id > 0 && it.options.size in 2..5 && it.options.distinctBy { o -> o.id }.size == it.options.size)
                    val remaining = Duration.between(Instant.parse(it.serverNow), Instant.parse(it.endsAt)).toMillis()
                    Available(it, now + remaining)
                }
                val valid = window?.takeIf { it.expiresAt > elapsed() }
                available.value = valid
                // 只有查询确认本期入口已消失才提示。断网或旧服务的 404 保留待确认状态。
                val unconfirmedId = prefs[pendingId]?.takeIf { it != valid?.poll?.id }
                if (status != 404 && unconfirmedId != null && prefs[pendingNoticeShown] == null) {
                    store.edit {
                        if (it[pendingId] == unconfirmedId && it[pendingNoticeShown] == null) {
                            it[pendingNoticeShown] = false
                        }
                    }
                }
                nextFetch = if (valid == null) {
                    val ttl = Duration.ofHours(6).toMillis()
                    store.edit {
                        it[emptyUntil] = wallTime() + ttl
                        it[emptyVersion] = build.version
                    }
                    now + ttl
                } else {
                    if (prefs.contains(emptyUntil)) store.edit { it.remove(emptyUntil); it.remove(emptyVersion) }
                    minOf(valid.expiresAt, now + Duration.ofMinutes(15).toMillis())
                }
                (nextFetch - elapsed()).coerceAtLeast(1)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!force) available.value = null
                nextFetch = now + Duration.ofMinutes(1).toMillis()
                throw IOException("暂时无法获取投票，请稍后重试", e)
            }
        }
    }

    suspend fun submit(id: Long, option: Int, note: String): Int {
        val trace = DiagnosticTrace("reader.poll.submit", "pending")
        return trace.record { sendBallot(id, option, note, trace) }
    }

    private suspend fun sendBallot(id: Long, option: Int, note: String, trace: DiagnosticTrace): Int = withContext(Dispatchers.IO) {
        // Persist the exact payload before sending so a lost receipt can be recovered after process death.
        val prefs = store.edit {
            check(it[enabledKey] != false)
            if (it[pendingId] != id || it[pendingBody] == null) {
                val token = ByteArray(16).also { bytes -> SecureRandom().nextBytes(bytes) }.toHexString()
                it[pendingBody] = json.encodeToString(PollBallot(token, option, note, build.channel, build.version))
                it[pendingId] = id
                it.remove(pendingNoticeShown)
            }
        }
        trace.stage = "request"
        val body = requireNotNull(prefs[pendingBody]).toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("$baseUrl/api/v1/polls/$id/ballot").put(body).build()
        val code = http.newCall(req).execute().use { it.code }
        trace["http_status"] = code
        trace.stage = "receipt"
        when (code) {
            200, 201, 409, 410 -> finish(id)
            422 -> store.edit {
                if (it[pendingId] == id) {
                    it.remove(pendingId)
                    it.remove(pendingBody)
                    it.remove(pendingNoticeShown)
                }
            }
        }
        when (code) {
            200, 201 -> Unit
            409 -> trace.outcome = "duplicate"
            410 -> trace.outcome = "closed"
            422 -> trace.fail("invalid")
            429 -> trace.fail("rate_limited")
            else -> trace.fail("http")
        }
        code
    }
}
