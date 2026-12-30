package com.radium.inkwell.data.repo

import com.radium.inkwell.core.webdav.WebDavCertificateChanged
import com.radium.inkwell.core.webdav.WebDavClient
import com.radium.inkwell.data.prefs.WebDavConfig
import com.radium.inkwell.data.prefs.WebDavPrefs
import com.radium.inkwell.util.LocalNetworkPermissionMissing
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.Koin
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException

/** 自动同步两次触发之间的最短间隔。切前后台时不重复上传同一份快照。 */
internal const val AUTO_SYNC_MIN_INTERVAL_MS = 60_000L
/** 备份编码/解析触发内存不足或超限时，自动同步暂停一天，等待用户手动处理或升级应用。 */
internal const val AUTO_SYNC_OOM_BACKOFF_MS = 24 * 60 * 60 * 1000L

private val autoSyncMutex = Mutex()

private fun autoSyncSkip(config: WebDavConfig, now: Long): String? = when {
    !config.isConfigured -> "unconfigured"
    !config.autoSync -> "disabled"
    config.autoSyncBackoffUntil > now -> "backoff"
    now - config.lastSyncAt < AUTO_SYNC_MIN_INTERVAL_MS -> "interval"
    else -> null
}

internal fun shouldRunAutoWebDavSync(config: WebDavConfig, now: Long): Boolean = autoSyncSkip(config, now) == null

// 在 autoSyncMutex 内更新。频繁切前后台时同一原因每分钟最多记录一次。
private var lastSkip: String? = null
private var lastSkipAt = 0L

/** 执行一次静默 WebDAV 同步，返回失败异常给系统调度器判断是否重试。 */
internal suspend fun runAutoWebDavSync(
    koin: Koin, trigger: String, syncId: Int = DiagnosticTrace.nextId(),
): Throwable? {
    var stage = "lock"
    fun logFailure(error: String) {
        UsageLog.event("webdav.auto.failed", "trigger" to trigger, "sync_id" to syncId,
            "stage" to stage, "error" to error)
    }
    var prefs: WebDavPrefs? = null
    return try {
        autoSyncMutex.withLock {
            stage = "config"
            val currentPrefs = koin.get<WebDavPrefs>()
            prefs = currentPrefs
            val config = currentPrefs.config.first()
            val now = System.currentTimeMillis()
            val reason = autoSyncSkip(config, now)
            if (reason != null) {
                if (trigger == "job" || lastSkip != reason || now - lastSkipAt !in 0 until AUTO_SYNC_MIN_INTERVAL_MS) {
                    UsageLog.event("webdav.auto.skip", "reason" to reason, "trigger" to trigger, "sync_id" to syncId)
                    lastSkip = reason
                    lastSkipAt = now
                }
                return@withLock null
            }
            lastSkip = null
            stage = "repository"
            val repo = koin.get<WebDavRepository>()
            stage = "sync"
            UsageLog.event("webdav.auto.start", "trigger" to trigger, "sync_id" to syncId)
            repo.syncAuto(syncId).exceptionOrNull()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        // 配置读取、Koin 获取或同步返回边界仍可能在 Repository 之外分配内存。
        // 这里不能让后台协程把 Error 交给应用未捕获异常处理器。
        val failedAt = System.currentTimeMillis()
        val failure = IOException("自动 WebDAV 同步时内存不足，本次同步已跳过", e)
        try {
            prefs?.markAutoSyncFailed(
                describeSyncError(failure), failedAt, failedAt + AUTO_SYNC_OOM_BACKOFF_MS,
            )
        } catch (_: Throwable) {
            // OOM 后记录退避也可能因内存不足失败，不能让记录失败再次逃逸。
        }
        try {
            logFailure("oom")
        } catch (_: Throwable) {
            // 内存不足时也允许放弃诊断。
        }
        failure
    } catch (e: Exception) {
        logFailure(DiagnosticTrace.category(e))
        e
    }
}

/** 网络切换、临时不可达和服务端繁忙交给 JobScheduler 再试一次。 */
internal fun shouldRetryAutoWebDavSync(error: Throwable): Boolean {
    var current: Throwable? = error
    repeat(6) {
        val cause = current ?: return false
        when (cause) {
            is WebDavClient.WebDavException -> return cause.code == 408 || cause.code == 425 ||
                cause.code == 429 || (cause.code in 500..599 && cause.code != 507)
            is WebDavCertificateChanged, is CertificateException, is SSLException,
            is LocalNetworkPermissionMissing -> return false
            is InterruptedIOException, is SocketException, is UnknownHostException,
            is NoRouteToHostException, is ConnectException -> return true
            is IOException -> return false
        }
        current = cause.cause?.takeUnless { it === cause }
    }
    return false
}
