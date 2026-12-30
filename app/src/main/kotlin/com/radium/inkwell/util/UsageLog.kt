package com.radium.inkwell.util

import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Local diagnostics, independent of developer logcat recording. No network and no UI-thread file writes.
 * Callers supply fixed event/field names, numbers, enums and session-local references, never input/body text.
 */
internal object UsageLog {
    private const val MAX_FIELDS = 12
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val session = UUID.randomUUID().toString().take(8)
    private val referenceSalt = UUID.randomUUID().toString()
    private val started = System.nanoTime()
    private val sequence = AtomicLong()
    private val dropped = AtomicLong()
    private val fieldsDropped = AtomicLong()
    private val failures = AtomicLong()
    private val privateField = Regex("(?i)(?:^|_)(?:password|passwd|token|secret|authorization|cookie|query|text|content|title|url|uri|path|email|api[_-]?key)(?:_|$)")
    private val commands = Channel<Command>(512)
    @Volatile private var initialized = false
    @Volatile private var screen = "starting"

    private sealed interface Command {
        data class Append(val line: String) : Command
        data class Snapshot(val result: CompletableDeferred<String>) : Command
        data class Clear(val marker: String, val result: CompletableDeferred<Unit>) : Command
    }

    fun initialize(directory: File, version: String, build: Long? = null) = synchronized(lock) {
        if (initialized) return@synchronized
        val release = LogRelease(safeValue(version), build)
        val writer = UsageLogStore(directory, release = release)
        initialized = true
        scope.launch {
            for (command in commands) {
                when (command) {
                    is Command.Append -> runCatching { writer.append(command.line) }.onFailure { failures.incrementAndGet() }
                    is Command.Snapshot -> runCatching {
                        val footer = encode("log.snapshot", arrayOf(
                            "dropped" to dropped.get(), "write_failures" to failures.get(),
                            "fields_dropped" to fieldsDropped.get(), "window" to "recent_bounded_history",
                        ))
                        writer.snapshot(footer = footer)
                    }
                        .onSuccess { command.result.complete(it) }
                        .onFailure { command.result.completeExceptionally(it) }
                    is Command.Clear -> runCatching {
                        writer.clear()
                        // 清除标记按队列顺序写入。即使页面已关闭或等待超时，也保留实际完成的证据。
                        runCatching { writer.append(command.marker) }.onFailure { failures.incrementAndGet() }
                    }.onSuccess { command.result.complete(Unit) }
                        .onFailure { command.result.completeExceptionally(it) }
                }
            }
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // The async queue may not drain before Android kills the process. Persist one final safe event.
            runCatching {
                val frames = error.stackTrace.take(8).mapIndexed { index, frame -> "frame_$index" to frame.toString() }
                writer.append(encode("app.crash", arrayOf("thread" to thread.name, "error" to error.javaClass.simpleName, *frames.toTypedArray())))
            }
            previous?.uncaughtException(thread, error)
        }
        event("app.start", "version" to version, "build" to build)
    }

    fun event(name: String, vararg fields: Pair<String, Any?>) = synchronized(lock) {
        if (!initialized) return@synchronized
        if (!commands.trySend(Command.Append(encode(name, fields))).isSuccess) dropped.incrementAndGet()
    }

    /** Never persist raw book/source IDs; correlates events only within this app process. */
    fun reference(id: String): String = MessageDigest.getInstance("SHA-256")
        .digest((referenceSalt + id).toByteArray()).take(6).joinToString("") { "%02x".format(it) }

    /** 仅用于净化规则。可用同一条日志的 session 和用户提供的导出 JSON 数字 id 核对。 */
    fun ruleReference(exportId: Long): String = MessageDigest.getInstance("SHA-256")
        .digest("$session:rule:$exportId".toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    fun screenVisible(name: String, depth: Int, host: String = "main") {
        screen = name
        event("navigation.visible", "depth" to depth, "host" to host)
    }

    // 只转换快照自身的超时。页面退出或上层作业取消仍按协程语义向上传递。
    suspend fun snapshot(): String = withTimeoutOrNull(5_000) {
        check(initialized) { "操作日志尚未初始化" }
        val result = CompletableDeferred<String>()
        commands.send(Command.Snapshot(result))
        result.await()
    } ?: throw LogSnapshotTimeout()

    suspend fun clear() {
        check(initialized) { "操作日志尚未初始化" }
        withTimeoutOrNull(5_000) {
            val result = CompletableDeferred<Unit>()
            commands.send(Command.Clear(encode("log.cleared", emptyArray()), result))
            result.await()
        } ?: throw LogClearTimeout()
    }

    private fun safeValue(value: Any?) =
        FeedbackLogSanitizer.sanitize(value.toString()).replace('\n', ' ').replace('\r', ' ').take(96)

    private fun encode(name: String, fields: Array<out Pair<String, Any?>>): String = buildJsonObject {
        put("time", Instant.now().toString())
        put("session", session)
        put("seq", sequence.incrementAndGet())
        put("elapsed_ms", (System.nanoTime() - started) / 1_000_000)
        put("event", name.take(64))
        put("screen", screen)
        val encoded = buildJsonObject {
            for (index in 0 until minOf(fields.size, MAX_FIELDS)) {
                val (key, value) = fields[index]
                put(key.take(32), if (privateField.containsMatchIn(key)) "[未记录]" else safeValue(value))
            }
        }
        put("fields", encoded)
        // 计数放在业务字段外，满 12 项时仍能看到。重复键和截短后重名也会丢失字段。
        val omitted = fields.size - encoded.size
        if (omitted > 0) {
            put("fields_dropped", omitted)
            fieldsDropped.addAndGet(omitted.toLong())
        }
    }.toString()
}

internal class LogClearTimeout : IOException("操作日志清除超时")
internal class LogSnapshotTimeout : IOException("操作日志收集超时，请重试")
