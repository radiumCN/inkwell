package com.radium.inkwell.data.repo

import com.radium.inkwell.core.webdav.WebDavCertificateChanged
import com.radium.inkwell.core.webdav.WebDavClient
import com.radium.inkwell.data.prefs.WebDavPrefs
import com.radium.inkwell.util.LocalNetworkPermissionMissing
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

private val autoSyncMutex = Mutex()

/** 执行一次静默 WebDAV 同步，返回失败异常给系统调度器判断是否重试。 */
internal suspend fun runAutoWebDavSync(koin: Koin): Throwable? {
    return autoSyncMutex.withLock {
        try {
            val prefs = koin.get<WebDavPrefs>()
            val config = prefs.config.first()
            if (!config.isConfigured || !config.autoSync) return@withLock null
            if (System.currentTimeMillis() - config.lastSyncAt < AUTO_SYNC_MIN_INTERVAL_MS) return@withLock null
            koin.get<WebDavRepository>().sync(auto = true).exceptionOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e
        }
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
