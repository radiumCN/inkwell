package com.radium.inkwell.data.repo

import android.content.Context
import android.content.pm.PackageManager
import com.radium.inkwell.update.DirectInstall
import com.radium.inkwell.update.UpdateChecker
import com.radium.inkwell.update.UpdateInstaller
import com.radium.inkwell.util.DiagnosticTrace
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request

internal class TranslationEngineInstaller(private val app: Context, private val http: OkHttpClient) {
    private val engine = TranslationEnginePackage(app)
    private val installer = UpdateInstaller(http, authenticity = engine::verify)
    private val cache = File(app.cacheDir, "translation-engine")
    private val cachedApk = File(cache, "updates/inkwell-translation-engine.apk")
    private val downloadLock = Mutex()

    @Suppress("DEPRECATION")
    suspend fun download(traceId: Int = DiagnosticTrace.nextId(), onProgress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        downloadLock.withLock {
            if (cachedApk.isFile) {
                if (runCatching { engine.verify(cachedApk) }.isSuccess) return@withLock cachedApk
                cachedApk.delete()
            }
            val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
            val tag = "v$version"
            val filename = "inkwell-translation-engine-$tag.apk.bin"
            val request = Request.Builder()
                .url("https://api.github.com/repos/${UpdateChecker.REPO}/releases/tags/$tag")
                .build()
            val asset = http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("暂时无法获取翻译引擎（HTTP ${response.code}）")
                json.decodeFromString<Release>(response.body.string()).assets.firstOrNull { it.name == filename }
            } ?: throw IOException("当前版本尚未提供翻译引擎")
            val sha = asset.digest?.removePrefix("sha256:")
            if (sha == null || !SHA256.matches(sha) || asset.size !in 1..MAX_APK_SIZE) {
                throw IOException("翻译引擎的下载信息无法校验")
            }
            installer.downloadAndVerify(
                DirectInstall("${UpdateChecker.REPO_URL}/releases/download/$tag/$filename", sha, asset.size, cachedApk.name),
                cache, maxBytes = MAX_APK_SIZE, traceId = traceId, translationEngine = true, onProgress = onProgress,
            )
        }
    }

    fun install(context: Context, apk: File, traceId: Int) =
        installer.install(context, apk, traceId = traceId, translationEngine = true)

    suspend fun clearInstalledDownload() = pruneInstalledDownloads()

    suspend fun pruneInstalledDownloads() {
        if (!downloadLock.tryLock()) return
        try {
            installer.pruneInstalledDownloads(app, cache, engine.name)
        } finally {
            downloadLock.unlock()
        }
    }

    @Serializable
    private data class Release(val assets: List<Asset> = emptyList())

    @Serializable
    private data class Asset(val name: String, val size: Long, val digest: String? = null)

    private companion object {
        const val MAX_APK_SIZE = 24L * 1024 * 1024
        val SHA256 = Regex("[0-9a-fA-F]{64}")
        val json = Json { ignoreUnknownKeys = true }
    }
}
