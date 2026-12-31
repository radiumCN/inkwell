package com.radium.inkwell.ui.reader

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import com.radium.inkwell.MainActivity
import com.radium.inkwell.R
import com.radium.inkwell.util.AppIcon
import com.radium.inkwell.util.AppIconManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

internal class ReaderSpeechService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var media: MediaSession
    private lateinit var audio: AudioManager
    private lateinit var notifications: NotificationManager
    private lateinit var focus: AudioFocusRequest
    private var wakeLock: PowerManager.WakeLock? = null
    private val preferences by lazy { getSharedPreferences(CHANNEL, MODE_PRIVATE) }
    private var owner: ReaderSpeech? = null
    private var preparingAt = 0L
    private var firstSpokenChapter: Int? = null
    private var resumeSequence = 0
    private var resumeStartedAt = 0L
    private var resumeTimeout: Job? = null

    // 同章恢复不会再触发 first_start。只等待当前引擎且仍在队列中的第一个 onStart。
    private fun beginResume(reason: String, state: SpeechState) {
        endResume("replaced")
        val id = ++resumeSequence
        resumeStartedAt = SystemClock.elapsedRealtime()
        trace("resume", "resume_id" to id, "reason" to reason, "status" to state.status.name.lowercase())
        resumeTimeout = scope.launch {
            delay(UTTERANCE_START_TIMEOUT_NET_MS)
            if (id == resumeSequence) endResume("timeout")
        }
    }

    private fun endResume(outcome: String, reason: String? = null) {
        val timeout = resumeTimeout ?: return
        resumeTimeout = null
        timeout.cancel()
        trace("resume.end", "resume_id" to resumeSequence, "outcome" to outcome, "reason" to reason,
            "chapter" to owner?.targetChapter, "duration_ms" to SystemClock.elapsedRealtime() - resumeStartedAt)
    }

    private fun traceStop(reason: String, save: Boolean) {
        val current = owner ?: return
        endResume("stopped", reason)
        trace("stop", "reason" to reason, "status" to current.state.value.status.name.lowercase(), "save" to save)
    }

    private fun trace(event: String, vararg fields: Pair<String, Any?>) {
        owner?.book?.trace(event, "connection" to engineSequence, *fields)
    }

    private var notificationIcon = AppIcon.DEFAULT.shape.notificationIcon
    private var notificationArt: Bitmap? = null
    private var publishedMetadata: Pair<String, Long?>? = null
    private var tts: ReaderSpeechEngine? = null
    private var offlinePreferenceKey: String? = null
    private var rememberKey: String? = null
    private var engineOperation: Job? = null
    private var engineTimeout: Job? = null
    private var speechSubmission: Job? = null
    private var utteranceWatchdog: Job? = null
    private var loadJob: Job? = null
    private var timerJob: Job? = null
    /** 暂停太久就收场（见 [pause]） */
    private var pausedJob: Job? = null
    private var bookObserver: Job? = null
    private var mediaProgressJob: Job? = null
    private var utteranceStartedAt: Long? = null
    private var playWhenReady = true
    private var engineSequence = 0L
    private var utteranceSequence = 0L
    private var utterance: String? = null
    private var chunkStart = 0
    private var spokenOffset = 0
    private var nextChunk = 0
    /** 章内预入队窗口（2–3 句），避免 4×–6× 倍速卡顿与锁屏句间 CPU 休眠窗。 */
    private val queue = SpeechQueue()
    private var queuedParagraphIndex = 0
    private var queuedSpokenOffset = 0
    private var lastRecordedParagraph = -1
    private var lastRecordedAtMs = 0L
    private var foreground = false
    private var hasFocus = false
    private var resumeOnFocusGain = false

    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) pause("noisy")
        }
    }

    override fun onCreate() {
        super.onCreate()
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "阅读朗读", NotificationManager.IMPORTANCE_LOW),
        )
        audio = getSystemService(AudioManager::class.java)
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "inkwell:reader_speech")
            ?.apply { setReferenceCounted(false) }
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            // 通知等短暂提示音可以压低朗读音量。由应用主动暂停会丢失句内连续播放位置。
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(::onAudioFocusChange, handler)
            .build()
        ContextCompat.registerReceiver(
            this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        media = MediaSession(this, CHANNEL).apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = play("media")
                override fun onPause() = pause("media")
                override fun onStop() = finishPlayback(reason = "media")
                override fun onSkipToPrevious() = step(-1)
                override fun onSkipToNext() = step(1)
            }, handler)
            setSessionActivity(openReader())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> {
                val current = pending
                pending = null
                if (current == null) {
                    if (owner == null) stopSelf(startId)
                    return START_NOT_STICKY
                }
                traceStop("replaced", save = true)
                savePlaybackCheckpoint()
                resetEngine()
                owner?.let {
                    it.service = null
                    it.update(SpeechState())
                    it.releaseBook(notifyReader = true)
                }
                owner = current
                firstSpokenChapter = null
                trace("start", "chapter" to current.targetChapter)
                val icon = AppIconManager.current(this)
                notificationIcon = icon.shape.notificationIcon
                notificationArt = AppIconManager.drawable(this, icon).toBitmap(ART_SIZE_PX, ART_SIZE_PX, Bitmap.Config.ARGB_8888)
                publishedMetadata = null
                current.service = this
                val savedRate = preferences.getFloat("rate", 1f)
                // 旧版的两个四分位档保留到用户主动调整语速。
                val rate = savedRate.takeIf { it in speechRates || it == 0.75f || it == 1.25f } ?: 1f
                val timer = preferences.getInt("timer", -1).takeIf { it in sleepTimers }
                current.update(current.state.value.copy(rate = rate, timer = timer, savedTimer = timer))
                mutableActiveSession.value = current
                media.isActive = true
                if (enterForeground()) {
                    startTimer(timer)
                    initializeEngine()
                    val book = checkNotNull(current.book)
                    bookObserver = scope.launch {
                        book.observeBook().collect { latest ->
                            val wasHidden = book.hidden
                            val previousTitle = book.title
                            if (!book.updateBook(latest)) finishPlayback(savePosition = false, reason = "book_changed")
                            else if (wasHidden != book.hidden || previousTitle != book.title) publish(current.state.value)
                        }
                    }
                }
            }
            PREVIOUS -> step(-1)
            NEXT -> step(1)
            TOGGLE -> if (owner?.state?.value?.let(::isPlayingOrPreparing) == true) pause("notification") else play("notification")
            STOP -> finishPlayback(reason = "notification")
        }
        // 进程被杀后点了、划掉残留的通知：新起的实例没有朗读在跟，上面几样都无事可做，别留一个空服务挂着
        if (intent?.action != START && owner == null) stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun selectEngine(packageName: String?) {
        val state = owner?.state?.value ?: return
        if (packageName == state.enginePackage) return
        if (packageName != null && state.engines.none { it.packageName == packageName }) return
        preferences.edit().putString("engine", packageName).apply()
        retryVoice()
    }

    fun retryVoice() {
        queue.resetRecovery()
        reconnectVoice()
    }

    private fun reconnectVoice() {
        val current = owner ?: return
        val state = checkpoint(current)
        loadJob?.cancel()
        stopUtterance(sendStop = false)
        retireEngine()
        releaseFocus()
        if (!enterForeground()) return
        initializeEngine(state)
    }

    private fun initializeEngine(previous: SpeechState? = null) {
        val current = owner ?: return
        val preferred = preferences.getString("engine", null)
        preparingAt = System.nanoTime()
        firstSpokenChapter = null
        val engine = ReaderSpeechEngine(applicationContext)
        tts = engine
        publish((previous ?: current.state.value).copy(
            status = SpeechStatus.LOADING, enginePackage = preferred, systemEngine = null, voice = null,
            engineConnection = ++engineSequence,
            voices = emptyList(), hasDefaultVoice = false, rememberVoice = false,
            pendingVoice = null, error = null, voiceError = null,
        ))
        runEngineOperation(engine, "语音引擎准备超时，请切换引擎或重试。") {
            val connection = engine.connect(
                preferredPackage = preferred,
                offlinePreference = { key ->
                    preferences.getString(key, null)
                        ?: preferences.getString("voice", null).takeIf { preferred == null }
                },
                rememberedChoice = { key ->
                    // 未设置和明确选了引擎默认音色要区分，后者用空串。
                    preferences.getString(key, null)?.let { SpeechVoiceChoice(it.ifEmpty { null }) }
                },
                attributes = attributes,
                listener = speechListener(engine),
                onCatalog = { catalog ->
                    if (tts === engine && owner === current) {
                        if (preferred != null && catalog.preferredPackage == null) {
                            preferences.edit().remove("engine").apply()
                        }
                        publish(current.state.value.copy(engines = catalog.engines, enginePackage = catalog.preferredPackage))
                    }
                },
            )
            if (!finishEngineOperation(engine)) return@runEngineOperation
            val state = current.state.value.copy(systemEngine = connection.systemEngine)
            trace("engine", "outcome" to when {
                !connection.connected -> "unavailable"
                connection.voice == null -> "no_voice"
                else -> "ready"
            }, "duration_ms" to (System.nanoTime() - preparingAt) / 1_000_000,
                "engines" to state.engines.size, "voices" to connection.voices.size)
            if (!connection.connected) {
                retireEngine()
                val message = if (state.engines.isEmpty()) null else "无法连接语音引擎，请重试或切换引擎。"
                unavailableVoice(state, message)
                return@runEngineOperation
            }
            offlinePreferenceKey = connection.offlinePreferenceKey
            rememberKey = connection.rememberKey
            val ready = state.copy(
                voices = connection.voices,
                hasDefaultVoice = connection.hasDefaultVoice,
                rememberVoice = connection.rememberVoice,
                voice = connection.voice,
            )
            if (ready.voice == null) unavailableVoice(ready)
            else resumeAtTarget(current, ready)
        }
    }

    private fun runEngineOperation(engine: ReaderSpeechEngine, timeoutMessage: String, action: suspend () -> Unit) {
        // The timer stays on the service thread while the engine may be waiting in Binder.
        engineTimeout = scope.launch {
            delay(ENGINE_INIT_TIMEOUT_MS)
            if (tts === engine) engineUnavailable(timeoutMessage, "operation_timeout")
        }
        engineOperation = scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (tts === engine) engineUnavailable("无法使用语音引擎，请重试或切换引擎。")
            }
        }
    }

    private fun finishEngineOperation(engine: ReaderSpeechEngine): Boolean {
        if (tts !== engine) return false
        engineTimeout?.cancel()
        engineTimeout = null
        engineOperation = null
        return true
    }

    private fun retireEngine() {
        engineTimeout?.cancel()
        engineTimeout = null
        engineOperation?.cancel()
        engineOperation = null
        val engine = tts
        tts = null
        offlinePreferenceKey = null
        rememberKey = null
        engine?.close()
    }

    private fun engineUnavailable(message: String, reason: String = "engine_error") {
        trace("engine", "outcome" to reason)
        val current = owner ?: return
        val state = checkpoint(current)
        loadJob?.cancel()
        stopUtterance(sendStop = false)
        retireEngine()
        unavailableVoice(state.copy(voice = null, voices = emptyList(), hasDefaultVoice = false), message)
        if (state.status == SpeechStatus.PLAYING) recordPosition()
    }

    private fun unavailableVoice(state: SpeechState, message: String? = null) {
        endResume("failed", "voice")
        releaseFocus()
        publish(state.copy(status = SpeechStatus.NO_VOICE, pendingVoice = null, voiceError = message))
        leaveForeground()
    }

    private fun resumeAtTarget(current: ReaderSpeech, ready: SpeechState) {
        publish(ready)
        seek(current.targetChapter, current.targetOffset, playWhenReady)
    }

    private fun speechListener(engine: ReaderSpeechEngine): UtteranceProgressListener = object : UtteranceProgressListener() {
        override fun onStart(id: String) {
            handler.post {
                if (tts !== engine) return@post
                val active = activateChunk(id) ?: return@post
                endResume("started")
                val current = owner
                val chapter = current?.state?.value?.chapter?.index
                if (chapter != null && firstSpokenChapter != chapter) {
                    firstSpokenChapter = chapter
                    val book = current.book
                    trace("first_start", "chapter" to chapter,
                        "part" to if (current.state.value.paragraph?.elementIndex == 0) "title" else "body",
                        "since_start_ms" to book?.let { (System.nanoTime() - it.started) / 1_000_000 },
                        "network_voice" to isNetworkVoice(current.state.value))
                }
                utteranceStartedAt = SystemClock.elapsedRealtime()
                refreshWakeLock(true)
                scheduleDoneWatchdog(engine, active)
                mediaProgressJob?.cancel()
                mediaProgressJob = scope.launch {
                    while (utterance == id) {
                        val state = owner?.state?.value ?: break
                        publishMediaState(state)
                        delay(MEDIA_PROGRESS_INTERVAL_MS)
                    }
                }
            }
        }

        override fun onRangeStart(id: String, start: Int, end: Int, frame: Int) {
            handler.post {
                if (tts === engine && utterance == id && start in 0 until nextChunk - chunkStart) {
                    val paragraph = owner?.state?.value?.paragraph ?: return@post
                    spokenOffset = maxOf(spokenOffset, paragraph.toOriginalOffset(chunkStart + start))
                }
            }
        }

        override fun onDone(id: String) {
            handler.post {
                if (tts !== engine) return@post
                if (queue[id] == null) return@post
                // 若个别引擎跳过 onStart 直接回调 onDone，先同步一次当前句状态，再移除已完成项。
                if (utterance != id) activateChunk(id)
                queue.complete(id)
                utteranceWatchdog?.cancel()
                utteranceWatchdog = null
                stopMediaProgress()
                utterance = null

                val nextQueued = queue.first
                if (nextQueued != null) {
                    // 下一句已在引擎队列中；先切到它的状态并开启 onStart 看门狗，同时把队列补满。
                    activateChunk(nextQueued.id)
                    scheduleStartWatchdog(engine, nextQueued)
                    fillPipeline()
                } else {
                    val state = owner?.state?.value ?: return@post
                    val chapter = state.chapter ?: return@post
                    if (queuedParagraphIndex < chapter.paragraphs.size) {
                        fillPipeline()
                    } else {
                        nextChapter(chapter, autoplay = true, reachedEnd = true)
                    }
                }
            }
        }

        @Deprecated("Android may still dispatch this callback from a TTS engine")
        override fun onError(id: String) = onError(id, TextToSpeech.ERROR)

        override fun onError(id: String, errorCode: Int) {
            handler.post {
                if (tts !== engine || queue[id] == null) return@post
                trace("error", "stage" to "utterance", "code" to errorCode)
                if (errorCode == TextToSpeech.ERROR_SERVICE) {
                    engineUnavailable("语音引擎连接已断开，请重试或切换引擎。")
                    return@post
                }
                fail(when (errorCode) {
                    TextToSpeech.ERROR_NETWORK, TextToSpeech.ERROR_NETWORK_TIMEOUT -> "联网音色暂不可用，请检查网络或切换音色"
                    TextToSpeech.ERROR_NOT_INSTALLED_YET -> "音色数据待下载，请在系统设置中检查或切换音色"
                    else -> "朗读失败，请重试或切换语音引擎"
                })
            }
        }
    }

    fun setRememberVoice(enabled: Boolean, connection: Long) {
        val state = owner?.state?.value ?: return
        val key = rememberKey ?: return
        if (state.engineConnection != connection || state.pendingVoice != null) return
        val choice = state.voice
        if (!enabled) preferences.edit().remove(key).apply()
        else if (choice != null) preferences.edit().putString(key, choice.name.orEmpty()).apply()
        publish(state.copy(rememberVoice = enabled))
    }

    fun selectVoice(name: String?, connection: Long) {
        val current = owner ?: return
        val engine = tts ?: return
        val state = current.state.value
        val choice = SpeechVoiceChoice(name)
        if (engineTimeout != null || !state.canRequestVoiceChange(choice) || !state.offersVoice(choice, connection)) return
        queue.resetRecovery()
        val option = state.voices.firstOrNull { it.name == name }

        val checkpoint = checkpoint(current)
        loadJob?.cancel()
        stopUtterance()
        if (!enterForeground()) return
        publish(checkpoint.copy(status = SpeechStatus.LOADING, pendingVoice = choice, voiceError = null, error = null))
        runEngineOperation(engine, "切换音色超时，请重试或切换引擎。") {
            val selected = engine.selectVoice(choice)
            if (!finishEngineOperation(engine)) return@runEngineOperation
            val latest = current.state.value
            if (!selected) {
                engineUnavailable("无法切换到所选音色，请重试或切换引擎。")
                return@runEngineOperation
            }
            if (option != null && !option.requiresNetwork) {
                offlinePreferenceKey?.let { key ->
                    preferences.edit().putString(key, option.name).apply()
                }
            }
            if (latest.rememberVoice) {
                rememberKey?.let { key -> preferences.edit().putString(key, choice.name.orEmpty()).apply() }
            }
            resumeAtTarget(current, latest.copy(voice = choice, pendingVoice = null))
        }
    }

    fun setRate(rate: Float) {
        val state = owner?.state?.value ?: return
        if (rate == state.rate || rate !in speechRates) return
        preferences.edit().putFloat("rate", rate).apply()
        publish(state.copy(rate = rate))
        val paragraph = state.paragraph
        if (state.status == SpeechStatus.PLAYING && utterance != null && paragraph != null) {
            // 没有字词回调时 spokenOffset 仍是当前句开头。新播报用 QUEUE_FLUSH 清空旧预入队并按新语速续播。
            val restart = paragraph.startWithin(paragraph.offset + spokenOffset)
            stopUtterance(sendStop = false)
            queuedParagraphIndex = state.paragraphIndex
            queuedSpokenOffset = paragraph.toSpokenOffset(restart)
            fillPipeline(flushFirst = true)
        }
    }

    fun setTimer(minutes: Int?) {
        val state = owner?.state?.value ?: return
        if (minutes !in sleepTimers) return
        val saved = if (state.savedTimer != null) minutes else null
        if (saved != state.savedTimer) saveTimer(saved)
        publish(state.copy(timer = minutes, savedTimer = saved))
        startTimer(minutes)
    }

    fun setRememberTimer(enabled: Boolean) {
        val state = owner?.state?.value ?: return
        val saved = if (enabled) state.timer ?: return else null
        saveTimer(saved)
        publish(state.copy(savedTimer = saved))
    }

    private fun saveTimer(minutes: Int?) {
        if (minutes == null) preferences.edit().remove("timer").apply()
        else preferences.edit().putInt("timer", minutes).apply()
    }

    private fun startTimer(minutes: Int?) {
        timerJob?.cancel()
        if (minutes != null && minutes > 0) {
            timerJob = scope.launch {
                delay(minutes * 60_000L)
                owner?.state?.value?.let { publish(it.copy(timer = null)) }
                pause("timer")
            }
        }
    }

    private fun onAudioFocusChange(change: Int) {
        if (!hasFocus) return
        val event = classifyAudioFocusChange(change)
        trace("focus", "change" to event.name.lowercase(), "resume_pending" to resumeOnFocusGain)
        when (event) {
            ReaderAudioFocusChange.GAIN -> if (resumeOnFocusGain) {
                resumeOnFocusGain = false
                play("focus_gain")
            }
            ReaderAudioFocusChange.LOSS -> pause("focus_loss")
            ReaderAudioFocusChange.LOSS_TRANSIENT -> {
                if (playWhenReady) {
                    resumeOnFocusGain = true
                    pause("focus_transient", keepFocusRequest = true)
                }
            }
            // setWillPauseWhenDucked(false) lets the system duck TTS while the notification plays.
            ReaderAudioFocusChange.LOSS_TRANSIENT_CAN_DUCK,
            ReaderAudioFocusChange.UNKNOWN,
            -> Unit
        }
    }

    fun play() = play("reader")

    private fun play(reason: String) {
        val current = owner ?: return
        if (resumeOnFocusGain) return
        val state = current.state.value
        when (state.status) {
            SpeechStatus.PLAYING, SpeechStatus.IDLE, SpeechStatus.COMPLETE -> return
            else -> Unit
        }
        val alreadyRequested = playWhenReady
        if (!alreadyRequested) beginResume(reason, state)
        if (state.status == SpeechStatus.ERROR) queue.resetRecovery()
        playWhenReady = true
        pausedJob?.cancel()
        when {
            state.status == SpeechStatus.LOADING -> if (!alreadyRequested) publish(state)
            state.voice != null && tts != null -> if (enterForeground()) seek(current.targetChapter, current.targetOffset, autoplay = true)
            tts != null && state.hasVoiceOptions -> publish(state)
            else -> retryVoice()
        }
    }

    fun pause() = pause("reader")

    private fun pause(reason: String, keepFocusRequest: Boolean = false) {
        val current = owner ?: return
        if (!keepFocusRequest) releaseFocus()
        if (!playWhenReady) return
        endResume("paused", reason)
        trace("pause", "reason" to reason, "status" to current.state.value.status.name.lowercase())
        playWhenReady = false
        val state = checkpoint(current)
        if (state.status == SpeechStatus.PLAYING || state.status == SpeechStatus.LOADING && engineTimeout == null) {
            loadJob?.cancel()
            stopUtterance()
            publish(state.copy(status = SpeechStatus.PAUSED))
            if (state.status == SpeechStatus.PLAYING) recordPosition()
        } else {
            publish(state)
        }
        // 暂停时留在前台，同媒体 App：出了前台就是个普通后台服务，App 退到后台一分钟左右就被系统收掉 ——
        // onDestroy 清掉朗读状态，通知、锁屏控件一起没了，回来想继续都没处点。继续时也不用再从后台进前台（Android 12 起会被拒）。
        // 也不一直挂着：暂停超过 PAUSED_TIMEOUT_MS 就当是不听了，记下位置、收掉通知
        schedulePausedStop()
    }

    fun step(direction: Int) {
        val state = owner?.state?.value ?: return
        val chapter = state.chapter ?: return
        if (state.voice == null || state.status == SpeechStatus.LOADING || state.status == SpeechStatus.COMPLETE) return
        val target = state.paragraphIndex + direction
        val playing = state.status == SpeechStatus.PLAYING
        playWhenReady = playing
        when {
            target in chapter.paragraphs.indices -> {
                if (playing) startParagraph(target)
                else {
                    selectParagraph(target)
                    recordPosition()
                    publish(owner?.state?.value?.copy(status = SpeechStatus.PAUSED) ?: return)
                    schedulePausedStop()
                }
            }
            target >= chapter.paragraphs.size -> nextChapter(chapter, playing, reachedEnd = false)
            chapter.index > 0 -> seek(chapter.index - 1, Int.MAX_VALUE, playing)
        }
    }

    fun seek(chapter: Int, offset: Int) {
        val current = owner ?: return
        if (current.state.value.status == SpeechStatus.ERROR) {
            if (chapter in 0 until (current.book?.chapterCount ?: 0)) current.setTarget(chapter, offset)
            return
        }
        seek(chapter, offset, playWhenReady)
    }

    private fun seek(
        chapter: Int,
        offset: Int,
        autoplay: Boolean,
    ) {
        val current = owner ?: return
        val book = current.book ?: return
        if (chapter !in 0 until book.chapterCount) return
        playWhenReady = autoplay
        current.setTarget(chapter, offset)
        val state = current.state.value
        if (state.voice == null || state.pendingVoice != null) return
        loadJob?.cancel()
        stopUtterance()
        val previous = current.state.value
        publish(previous.copy(status = SpeechStatus.LOADING, error = null))
        loadJob = scope.launch {
            // 下一章无文本时再次 seek，让新任务接手，避免在纯图片章节链上递归。
            yield()
            try {
                val loaded = if (previous.chapter?.index == chapter) previous.chapter
                    else book.load(chapter, CHAPTER_LOAD_TIMEOUT_MS)
                val index = loaded.paragraphIndexAt(offset)
                if (index < 0) {
                    if (offset == Int.MAX_VALUE) {
                        if (loaded.index > 0) {
                            seek(loaded.index - 1, Int.MAX_VALUE, autoplay)
                        } else {
                            val previousOffset = previous.chapterOffset
                            if (previous.chapter != null && previousOffset != null) {
                                current.setTarget(previous.chapter.index, previousOffset)
                            }
                            endResume("paused", "boundary")
                            playWhenReady = false
                            releaseFocus()
                            publish(previous.copy(status = SpeechStatus.PAUSED))
                            schedulePausedStop()
                        }
                    } else {
                        nextChapter(loaded, autoplay, reachedEnd = false)
                    }
                    return@launch
                }
                val paragraph = loaded.paragraphs[index]
                val start = paragraph.startWithin(offset)
                current.setTarget(chapter, paragraph.offset + start)
                publish(current.state.value.copy(chapter = loaded, paragraphIndex = index, paragraphStart = start))
                if (playWhenReady) startParagraph(index, start) else {
                    recordPosition()
                    publish(current.state.value.copy(status = SpeechStatus.PAUSED))
                    schedulePausedStop()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail("章节加载失败，请重试", "chapter")
            }
        }
    }

    private fun selectParagraph(index: Int, start: Int = 0) {
        val current = owner ?: return
        val state = current.state.value
        val chapter = state.chapter ?: return
        val paragraph = chapter.paragraphs.getOrNull(index) ?: return
        current.setTarget(chapter.index, paragraph.offset + start)
        stopUtterance()
        queuedParagraphIndex = index
        queuedSpokenOffset = paragraph.toSpokenOffset(start)
        nextChunk = queuedSpokenOffset
        publish(state.copy(paragraphIndex = index, paragraphStart = start, chunkStart = 0, chunkEnd = 0, error = null))
    }

    private fun startParagraph(index: Int, start: Int = 0) {
        if (!enterForeground()) return
        if (!hasFocus) {
            hasFocus = audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!hasFocus) {
                fail("音频输出暂不可用，请重试", "audio_focus")
                return
            }
        }
        selectParagraph(index, start)
        val state = owner?.state?.value ?: return
        publish(state.copy(status = SpeechStatus.PLAYING))
        refreshWakeLock(true)
        fillPipeline(flushFirst = true)
    }

    /**
     * 按句号等标点把长段拆成 ≤240 字的短句，并在本章内保持最多 [PIPELINE_DEPTH] 句预入队。
     * 首句用 QUEUE_FLUSH 立即起播，后续句用 QUEUE_ADD 衔接，既消除 4×–6× 倍速停顿也避免锁屏句间休眠。
     */
    private fun fillPipeline(flushFirst: Boolean = false) {
        val current = owner ?: return
        val state = current.state.value
        if (state.status != SpeechStatus.PLAYING) return
        val chapter = state.chapter ?: return
        val engine = tts ?: return
        val maxLen = minOf(SPEECH_MAX_SENTENCE_CHARS, TextToSpeech.getMaxSpeechInputLength())
        var needFlush = flushFirst && queue.size == 0

        while (queue.size < PIPELINE_DEPTH && queuedParagraphIndex < chapter.paragraphs.size) {
            val paragraphIdx = queuedParagraphIndex
            val paragraph = chapter.paragraphs[paragraphIdx]
            val text = paragraph.spokenText
            if (queuedSpokenOffset >= text.length) {
                queuedParagraphIndex++
                queuedSpokenOffset = 0
                continue
            }
            val start = queuedSpokenOffset
            val end = speechSentenceEnd(text, start, maxLen)
            queuedSpokenOffset = end
            if (queuedSpokenOffset >= text.length) {
                queuedParagraphIndex++
                queuedSpokenOffset = 0
            }
            val slice = text.substring(start, end)
            // 纯标点/符号片断跳过，避免某些系统 TTS 引擎接收后永远不回调 onDone 导致卡死。
            if (!hasSpeakableContent(slice)) continue

            val origStart = paragraph.toOriginalOffset(start)
            val origEnd = paragraph.toOriginalOffset(end).coerceIn(origStart, paragraph.text.length)
            val chunk = QueuedChunk(
                id = (++utteranceSequence).toString(),
                paragraphIndex = paragraphIdx,
                spokenStart = start,
                spokenEnd = end,
                originalStart = origStart,
                originalEnd = origEnd,
                text = slice,
                flush = needFlush,
            )
            needFlush = false
            queue.add(chunk)
            if (utterance == null) {
                activateChunk(chunk.id)
                scheduleStartWatchdog(engine, chunk)
            }
        }

        if (queue.size == 0 && queuedParagraphIndex >= chapter.paragraphs.size) {
            nextChapter(chapter, autoplay = true, reachedEnd = true)
            return
        }
        drainSubmissions(engine)
    }

    private fun drainSubmissions(engine: ReaderSpeechEngine) {
        if (speechSubmission?.isActive == true || !queue.hasUnsubmitted) return
        speechSubmission = scope.launch {
            while (tts === engine && queue.hasUnsubmitted) {
                val chunk = queue.nextSubmission()
                val rate = owner?.state?.value?.rate ?: 1f
                val accepted = try {
                    withTimeoutOrNull(UTTERANCE_SUBMIT_TIMEOUT_MS) {
                        engine.speak(chunk.text, rate, chunk.id, flush = chunk.flush)
                    } ?: false
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                if (tts !== engine) return@launch
                if (queue[chunk.id] == null) continue
                if (!accepted) {
                    handleStalledUtterance(engine, "submit", "语音引擎未接收朗读请求，请重试或切换引擎。")
                    return@launch
                }
            }
        }
    }

    private fun activateChunk(id: String): QueuedChunk? {
        val current = owner ?: return null
        val state = current.state.value
        val chapter = state.chapter ?: return null
        val chunk = queue[id] ?: return null
        val paragraph = chapter.paragraphs.getOrNull(chunk.paragraphIndex) ?: return null
        utterance = chunk.id
        chunkStart = chunk.spokenStart
        nextChunk = chunk.spokenEnd
        spokenOffset = chunk.originalStart

        val chapterOffset = paragraph.offset + chunk.originalStart
        current.setTarget(chapter.index, chapterOffset)
        val paragraphChanged = state.paragraphIndex != chunk.paragraphIndex
        val updated = state.copy(
            paragraphIndex = chunk.paragraphIndex,
            paragraphStart = chunk.originalStart,
            chunkStart = chunk.originalStart,
            chunkEnd = chunk.originalEnd,
            error = null,
        )
        if (paragraphChanged) {
            publish(updated)
        } else {
            current.update(updated)
            publishMediaState(updated)
        }

        val originalChapterOffset = chapter.textOffsets.toOriginal(chapterOffset)
        val now = SystemClock.elapsedRealtime()
        if (paragraphChanged || lastRecordedParagraph != chunk.paragraphIndex || now - lastRecordedAtMs >= RECORD_POSITION_INTERVAL_MS) {
            lastRecordedParagraph = chunk.paragraphIndex
            lastRecordedAtMs = now
            current.recordPosition(chapter.index, originalChapterOffset, chapter.sourceChapter)
        } else {
            // 长段落内切句时立即通知阅读页跟随翻页，但节流 Room 落盘。
            current.updateLivePosition(chapter.index, originalChapterOffset)
        }
        return chunk
    }

    private fun isNetworkVoice(state: SpeechState): Boolean {
        val chosen = state.voice?.name ?: return false
        return state.voices.firstOrNull { it.name == chosen }?.requiresNetwork == true
    }

    private fun scheduleStartWatchdog(engine: ReaderSpeechEngine, chunk: QueuedChunk) {
        utteranceWatchdog?.cancel()
        val state = owner?.state?.value ?: return
        val timeoutMs = if (isNetworkVoice(state)) UTTERANCE_START_TIMEOUT_NET_MS else UTTERANCE_START_TIMEOUT_MS
        utteranceWatchdog = scope.launch {
            delay(timeoutMs)
            if (tts === engine && utterance == chunk.id && utteranceStartedAt == null) {
                handleStalledUtterance(engine, "start", "朗读响应超时，请重试或切换语音引擎。")
            }
        }
    }

    private fun scheduleDoneWatchdog(engine: ReaderSpeechEngine, chunk: QueuedChunk) {
        utteranceWatchdog?.cancel()
        val state = owner?.state?.value ?: return
        val estimatedMs = (chunk.text.length * 200.0 / state.rate.coerceAtLeast(0.5f)).toLong()
        val extra = if (isNetworkVoice(state)) 20_000L else 12_000L
        val timeoutMs = maxOf(UTTERANCE_DONE_MIN_TIMEOUT_MS, (estimatedMs * 3.5).toLong() + extra)
        utteranceWatchdog = scope.launch {
            delay(timeoutMs)
            if (tts === engine && utterance == chunk.id) {
                handleStalledUtterance(engine, "done", "朗读停滞超时，请重试或切换语音引擎。")
            }
        }
    }

    private fun handleStalledUtterance(engine: ReaderSpeechEngine, stage: String, message: String) {
        if (tts !== engine) return
        val recover = playWhenReady && queue.tryRecover()
        trace("stalled", "stage" to stage, "recover" to recover, "chapter" to owner?.targetChapter)
        if (recover) {
            // 闭屏或引擎偶发假死时自动退掉旧引擎并从当前句重连一次，不直接中断用户听书。
            reconnectVoice()
        } else {
            engineUnavailable(message)
        }
    }

    private fun refreshWakeLock(hold: Boolean) {
        val lock = wakeLock ?: return
        if (hold) {
            runCatching { lock.acquire(WAKE_LOCK_TIMEOUT_MS) }
        } else if (lock.isHeld) {
            runCatching { lock.release() }
        }
    }

    private fun recordPosition() {
        val current = owner ?: return
        val state = current.state.value
        val chapter = state.chapter ?: return
        val offset = state.chapterOffset ?: return
        current.recordPosition(chapter.index, chapter.textOffsets.toOriginal(offset), chapter.sourceChapter)
    }

    fun savePlaybackCheckpoint() {
        val current = owner ?: return
        if (current.state.value.status != SpeechStatus.PLAYING) return
        val state = checkpoint(current)
        val chapter = state.chapter ?: return
        val offset = state.chapterOffset ?: return
        current.recordPosition(chapter.index, chapter.textOffsets.toOriginal(offset), chapter.sourceChapter)
    }

    private fun nextChapter(chapter: SpeechChapter, autoplay: Boolean, reachedEnd: Boolean) {
        val current = owner ?: return
        val book = current.book ?: return
        val next = chapter.index + 1
        if (next < book.chapterCount || current.readerAttached || book.networkSource == null) {
            advanceChapter(next, autoplay, reachedEnd)
            return
        }
        // 离开阅读页后没有目录监听。到旧目录末尾时查一次本地库，接上书架追更写入的章节。
        loadJob?.cancel()
        stopUtterance()
        val previousStatus = current.state.value.status
        publish(current.state.value.copy(status = SpeechStatus.LOADING))
        loadJob = scope.launch {
            yield()
            try {
                val toc = withTimeout(CHAPTER_LOAD_TIMEOUT_MS) { book.readToc() }
                if (toc == null) {
                    finishPlayback(savePosition = false, reason = "book_changed")
                    return@launch
                }
                val refreshedNext = current.refreshTocAtEnd(chapter, toc) ?: next
                current.update(current.state.value.copy(status = previousStatus))
                advanceChapter(refreshedNext, playWhenReady, reachedEnd)
            } catch (e: TimeoutCancellationException) {
                fail("目录读取超时，请重试", "toc_timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                fail("目录读取失败，请重试", "toc")
            }
        }
    }

    private fun advanceChapter(next: Int, autoplay: Boolean, reachedEnd: Boolean) {
        val current = owner ?: return
        val book = current.book ?: return
        trace("advance", "next" to next, "reached_end" to reachedEnd, "outcome" to when {
            next >= book.chapterCount -> "complete"
            reachedEnd && current.state.value.timer == 0 -> "timer"
            else -> "seek"
        })
        if (next >= book.chapterCount) {
            endResume("complete")
            resetEngine()
            publish(current.state.value.copy(status = SpeechStatus.COMPLETE, timer = null))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else if (reachedEnd && current.state.value.timer == 0) {
            publish(current.state.value.copy(timer = null))
            // 章末定时后继续时从下一章起播。
            pause("chapter_timer")
            current.setTarget(next, 0)
        } else {
            seek(next, 0, autoplay)
        }
    }

    private fun fail(message: String, stage: String = "utterance") {
        endResume("failed", stage)
        if (stage != "utterance") trace("error", "stage" to stage)
        val current = owner ?: return
        val state = checkpoint(current)
        // onError 只结束出错的那一句，后续的 QUEUE_ADD 仍可能在引擎内等待播放。
        stopUtterance()
        releaseFocus()
        publish(state.copy(status = SpeechStatus.ERROR, error = message))
        if (state.status == SpeechStatus.PLAYING) recordPosition()
        leaveForeground()
    }

    private fun checkpoint(current: ReaderSpeech): SpeechState = current.checkpoint(spokenOffset.takeIf { utterance != null })

    private fun schedulePausedStop() {
        if (pausedJob?.isActive == true) return
        pausedJob = scope.launch {
            delay(PAUSED_TIMEOUT_MS)
            finishPlayback(reason = "paused_timeout")
        }
    }

    fun finishPlayback(notifyReader: Boolean = true, savePosition: Boolean = true, reason: String = "reader") {
        val current = owner ?: return
        traceStop(reason, savePosition)
        if (savePosition) savePlaybackCheckpoint()
        owner = null
        if (activeSession.value === current) mutableActiveSession.value = null
        current.service = null
        resetEngine()
        current.update(SpeechState())
        current.releaseBook(notifyReader, preservePosition = savePosition)
        media.isActive = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        notifications.cancel(NOTIFICATION)
        stopSelf()
    }

    private fun stopUtterance(sendStop: Boolean = true) {
        speechSubmission?.cancel()
        speechSubmission = null
        utteranceWatchdog?.cancel()
        utteranceWatchdog = null
        utterance = null
        stopMediaProgress()
        chunkStart = 0
        spokenOffset = 0
        nextChunk = 0
        queuedSpokenOffset = 0
        refreshWakeLock(false)
        queue.clear { if (sendStop) stopEngineQueue() }
    }

    private fun stopEngineQueue() {
        val engine = tts ?: return
        scope.launch {
            val stopped = try {
                engine.stop()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!stopped && tts === engine) engineUnavailable("语音引擎连接已断开，请重试或切换引擎。")
        }
    }

    private fun releaseFocus() {
        resumeOnFocusGain = false
        if (hasFocus) audio.abandonAudioFocusRequest(focus)
        hasFocus = false
    }

    private fun resetEngine() {
        bookObserver?.cancel()
        bookObserver = null
        loadJob?.cancel()
        timerJob?.cancel()
        pausedJob?.cancel()
        playWhenReady = true
        queue.resetRecovery()
        stopUtterance(sendStop = false)
        releaseFocus()
        retireEngine()
    }

    private fun stopMediaProgress() {
        mediaProgressJob?.cancel()
        mediaProgressJob = null
        utteranceStartedAt = null
    }

    // 不要 POST_NOTIFICATIONS：这条是带 MediaSession 的 MediaStyle 通知（见 notification()），Android 13 起媒体会话通知
    // 豁免通知权限，没授权也照常显示锁屏、通知栏控件。声明权限也不会自动授予，还得为它另做运行时申请
    @SuppressLint("NotificationPermission")
    private fun publish(state: SpeechState) {
        val current = owner ?: return
        current.update(state)
        val title = displayTitle(current, state)
        val duration = state.chapter?.estimatedDurationMs(state.rate)
        val metadataKey = title to duration
        if (publishedMetadata != metadataKey) {
            val metadata = MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, getString(R.string.app_name))
            if (duration != null) metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, duration)
            notificationArt?.let { metadata.putBitmap(MediaMetadata.METADATA_KEY_ART, it) }
            media.setMetadata(metadata.build())
            publishedMetadata = metadataKey
        }
        publishMediaState(state)
        refreshWakeLock(isPlayingOrPreparing(state))
        if (foreground || state.chapter != null) notifications.notify(NOTIFICATION, notification(current, state))
    }

    private fun publishMediaState(state: SpeechState) {
        val position = mediaPosition(state)
        val duration = state.chapter?.estimatedDurationMs(state.rate)
        owner?.updateChapterProgress(duration?.takeIf { it > 0 && position >= 0 }?.let {
            (position.toFloat() / it).coerceIn(0f, 1f)
        })
        val status = when (state.status) {
            SpeechStatus.PLAYING -> PlaybackState.STATE_PLAYING
            SpeechStatus.LOADING -> if (playWhenReady) PlaybackState.STATE_BUFFERING else PlaybackState.STATE_PAUSED
            SpeechStatus.COMPLETE, SpeechStatus.IDLE -> PlaybackState.STATE_STOPPED
            else -> PlaybackState.STATE_PAUSED
        }
        media.setPlaybackState(
            PlaybackState.Builder()
                // 引擎实时合成，时轴按正文估算。由应用更新位置，避免系统在合成、停顿或段尾自行走表。
                .setState(status, position, 0f)
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_STOP,
                )
                .build(),
        )
    }

    private fun mediaPosition(state: SpeechState): Long {
        val chapter = state.chapter ?: return PlaybackState.PLAYBACK_POSITION_UNKNOWN
        val paragraph = state.paragraph ?: return PlaybackState.PLAYBACK_POSITION_UNKNOWN
        if (state.status == SpeechStatus.COMPLETE) return chapter.estimatedDurationMs(state.rate)
        val index = state.paragraphIndex
        val startedAt = utteranceStartedAt
        if (state.status != SpeechStatus.PLAYING || utterance == null || startedAt == null) {
            val start = if (utterance == null) state.paragraphStart else spokenOffset
            return chapter.estimatedTimeMs(index, paragraph.toSpokenOffset(start), state.rate)
        }
        val chunkStartMs = chapter.estimatedTimeMs(index, chunkStart, state.rate)
        val chunkEndMs = chapter.estimatedTimeMs(index, nextChunk, state.rate)
        val elapsedMs = SystemClock.elapsedRealtime() - startedAt
        val callbackMs = chapter.estimatedTimeMs(index, paragraph.toSpokenOffset(spokenOffset), state.rate)
        return maxOf(callbackMs, chunkStartMs + elapsedMs).coerceAtMost(chunkEndMs)
    }

    private fun enterForeground(): Boolean {
        if (foreground) return true
        val current = owner ?: return false
        return try {
            startForeground(NOTIFICATION, notification(current, current.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            foreground = true
            true
        } catch (_: SecurityException) {
            endResume("failed", "foreground")
            trace("error", "stage" to "foreground", "error" to "permission")
            current.update(current.state.value.copy(status = SpeechStatus.ERROR, error = "无法启动后台朗读"))
            false
        } catch (_: IllegalStateException) {
            endResume("failed", "foreground")
            trace("error", "stage" to "foreground", "error" to "state")
            current.update(current.state.value.copy(status = SpeechStatus.ERROR, error = "无法启动后台朗读"))
            false
        }
    }

    private fun leaveForeground() {
        if (!foreground) return
        val hasChapter = owner?.state?.value?.chapter != null
        stopForeground(if (hasChapter) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        foreground = false
    }

    private fun displayTitle(current: ReaderSpeech, state: SpeechState): String =
        if (current.book?.hidden != false) "正在朗读"
        else state.chapter?.title?.takeIf { it.isNotBlank() } ?: current.book?.title.orEmpty()

    private fun notification(current: ReaderSpeech, state: SpeechState): Notification {
        val playing = isPlayingOrPreparing(state)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(notificationIcon)
            .setLargeIcon(notificationArt)
            .setContentTitle(displayTitle(current, state))
            .setContentText(buildString {
                append(if (playing) "朗读中" else "朗读已暂停")
                state.chapter?.let { append(" · 第 ${state.paragraphIndex + 1}/${it.paragraphs.size} 段 · 时长为估算") }
            })
            .setContentIntent(openReader())
            .setVisibility(if (current.book?.hidden != false) Notification.VISIBILITY_PRIVATE else Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .addAction(notificationAction(android.R.drawable.ic_media_previous, "上一段", PREVIOUS))
            .addAction(notificationAction(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "暂停" else "继续", TOGGLE))
            .addAction(notificationAction(android.R.drawable.ic_media_next, "下一段", NEXT))
            .setDeleteIntent(serviceAction(STOP))
            .setStyle(Notification.MediaStyle().setMediaSession(media.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()
    }

    private fun isPlayingOrPreparing(state: SpeechState): Boolean =
        state.status == SpeechStatus.PLAYING || state.status == SpeechStatus.LOADING && playWhenReady

    private fun notificationAction(icon: Int, label: String, action: String): Notification.Action =
        Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), label, serviceAction(action)).build()

    private fun serviceAction(action: String) = PendingIntent.getService(
        this, 0, Intent(this, ReaderSpeechService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openReader() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java)
            .setAction(OPEN_PLAYING_BOOK)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    override fun onTaskRemoved(rootIntent: Intent?) {
        finishPlayback(reason = "task_removed")
    }

    override fun onDestroy() {
        traceStop(if (owner?.state?.value?.status == SpeechStatus.COMPLETE) "complete" else "destroyed", save = true)
        savePlaybackCheckpoint()
        owner?.let {
            it.service = null
            val state = it.state.value
            val interrupted = state.status != SpeechStatus.COMPLETE && state.status != SpeechStatus.ERROR
            if (interrupted) it.update(SpeechState())
            it.releaseBook(notifyReader = interrupted)
            if (activeSession.value === it) mutableActiveSession.value = null
        }
        owner = null
        resetEngine()
        refreshWakeLock(false)
        scope.cancel()
        unregisterReceiver(noisy)
        media.release()
        notifications.cancel(NOTIFICATION)
        super.onDestroy()
    }

    companion object {
        private const val ART_SIZE_PX = 128
        private const val ENGINE_INIT_TIMEOUT_MS = 15_000L
        private const val CHAPTER_LOAD_TIMEOUT_MS = 15_000L
        private const val MEDIA_PROGRESS_INTERVAL_MS = 1_000L
        private const val PIPELINE_DEPTH = 3
        private const val UTTERANCE_SUBMIT_TIMEOUT_MS = 12_000L
        private const val UTTERANCE_START_TIMEOUT_MS = 15_000L
        private const val UTTERANCE_START_TIMEOUT_NET_MS = 25_000L
        private const val UTTERANCE_DONE_MIN_TIMEOUT_MS = 20_000L
        private const val WAKE_LOCK_TIMEOUT_MS = 5 * 60 * 1000L
        private const val RECORD_POSITION_INTERVAL_MS = 2_000L
        /** 暂停多久算不听了：够接个电话、吃顿饭 */
        private const val PAUSED_TIMEOUT_MS = 30 * 60 * 1000L
        private const val CHANNEL = "reader_read_aloud"
        private const val NOTIFICATION = 20261120
        private const val START = "reader.tts.START"
        private const val STOP = "reader.tts.STOP"
        private const val TOGGLE = "reader.tts.TOGGLE"
        private const val NEXT = "reader.tts.NEXT"
        private const val PREVIOUS = "reader.tts.PREVIOUS"
        const val OPEN_PLAYING_BOOK = "reader.tts.OPEN_PLAYING_BOOK"
        private var pending: ReaderSpeech? = null
        private val mutableActiveSession = MutableStateFlow<ReaderSpeech?>(null)
        val activeSession = mutableActiveSession.asStateFlow()

        fun sessionFor(bookId: String): ReaderSpeech? =
            pending?.takeIf { it.bookId == bookId } ?: activeSession.value?.takeIf { it.bookId == bookId }

        fun playingBookId(): String? = activeSession.value?.takeIf { it.book?.hidden == false }?.bookId

        fun start(context: Context, owner: ReaderSpeech): Boolean {
            if (pending !== owner) pending?.let {
                it.update(SpeechState())
                it.releaseBook(notifyReader = true)
            }
            pending = owner
            return try {
                // 入口只在前台阅读页，服务收到请求后立即升为 mediaPlayback 前台服务。
                // 用户在交付前退出时可取消请求，避免留下一个必须升为前台的空服务。
                context.startService(Intent(context, ReaderSpeechService::class.java).setAction(START))
                true
            } catch (_: IllegalStateException) {
                cancelPending(owner)
                false
            } catch (_: SecurityException) {
                cancelPending(owner)
                false
            }
        }

        fun cancelPending(owner: ReaderSpeech) {
            if (pending === owner) pending = null
        }
    }
}
