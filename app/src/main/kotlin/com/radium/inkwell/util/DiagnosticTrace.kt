package com.radium.inkwell.util

import com.radium.inkwell.core.source.SourceHttpClient.HttpStatusException
import com.radium.inkwell.core.source.SourceLoginException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException

/** 单次操作的结束记录。只传固定分类、计数和匿名引用，异常原文和业务输入不进入字段。 */
internal class DiagnosticTrace(
    private val event: String,
    var stage: String,
    val id: Int = nextId(),
) {
    private val started = TimeSource.Monotonic.markNow()
    private val fields = linkedMapOf<String, Any?>()
    var outcome = "ok"
    private var error: String? = null

    operator fun set(name: String, value: Any?) {
        fields[name] = value
    }

    fun fail(reason: String) {
        outcome = "failed"
        error = reason
    }

    fun fail(cause: Throwable) = fail(category(cause))

    inline fun <T> record(action: () -> T): T = try {
        action()
    } catch (e: CancellationException) {
        outcome = "cancelled"
        throw e
    } catch (e: Exception) {
        fail(e)
        throw e
    } finally {
        finish()
    }

    fun finish() {
        UsageLog.event(event, "trace_id" to id, "stage" to stage, "outcome" to outcome,
            "error" to error, "duration_ms" to started.elapsedNow().inWholeMilliseconds,
            *fields.toList().toTypedArray())
    }

    companion object {
        private val sequence = AtomicInteger()
        fun nextId() = sequence.incrementAndGet()

        fun category(error: Throwable): String = when (error) {
            is SourceLoginException -> error.diagnostic.name.lowercase()
            is HttpStatusException -> "http_${error.code}"
            is SocketTimeoutException, is TimeoutCancellationException -> "timeout"
            is SecurityException -> "permission"
            is android.database.sqlite.SQLiteFullException -> "storage_full"
            is android.database.sqlite.SQLiteDatabaseLockedException -> "db_locked"
            is android.database.sqlite.SQLiteConstraintException -> "db_constraint"
            is android.database.sqlite.SQLiteDiskIOException -> "db_io"
            is android.database.sqlite.SQLiteException -> "database"
            is IOException -> "io"
            is IllegalArgumentException -> "invalid"
            is IllegalStateException -> "state"
            is LinkageError -> "linkage"
            else -> "other"
        }
    }
}
