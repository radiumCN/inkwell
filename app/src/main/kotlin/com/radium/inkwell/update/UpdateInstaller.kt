package com.radium.inkwell.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.radium.inkwell.core.util.toHex
import com.radium.inkwell.data.repo.sha256
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import kotlin.time.TimeSource

/**
 * 中转服务器更新的下载 + 校验 + 安装。
 *
 * 下载完成后核对整包 SHA-256，与服务端给的对不上就删文件报错。
 * 但 sha256 只证明「下到的就是服务端说的那个文件」—— 它和下载地址出自同一份元数据，中转服务器或
 * 那份元数据一旦被人改了，两样一起改就过了。所以校验通过之后还要过 [authenticity]：包名与签名证书
 * 必须和本机已装的这一份对得上，才轮得到系统安装器。
 * 安装走系统安装器（ACTION_VIEW + FileProvider），需要「安装未知应用」权限。
 */
class UpdateInstaller(
    private val http: OkHttpClient,
    private val authenticity: ApkAuthenticity,
) {
    private val downloadLock = Mutex()

    /** 只清理当前安装包的副本。主应用和独立引擎分别使用自己的安装身份、缓存根与下载锁。 */
    @Suppress("DEPRECATION")
    internal suspend fun pruneInstalledDownloads(
        context: Context,
        cacheDir: File = context.cacheDir,
        packageName: String = context.packageName,
    ) = pruneDownloads(cacheDir) {
        val info = try {
            context.packageManager.getPackageInfo(packageName, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            return@pruneDownloads null
        }
        info.applicationInfo?.sourceDir?.let { InstalledApk(File(it), info.lastUpdateTime) }
    }

    internal class InstalledApk(val file: File, val installedAt: Long)

    internal suspend fun pruneDownloads(
        cacheDir: File,
        now: Long = System.currentTimeMillis(),
        installed: () -> InstalledApk?,
    ) = withContext(Dispatchers.IO) {
        if (!downloadLock.tryLock()) return@withContext
        try {
            if (Files.isSymbolicLink(cacheDir.toPath())) return@withContext
            // 临时目录不在 FileProvider 暴露范围内。旧版的临时包与成品混放，不能仅凭文件名删。
            val staging = File(cacheDir, STAGING)
            if (Files.isDirectory(staging.toPath(), NOFOLLOW_LINKS)) {
                staging.listFiles()?.forEach { file ->
                    if (PARTIAL_NAME.matches(file.name) &&
                        Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) &&
                        file.lastModified() in 1..(now - STALE_PARTIAL_MS)
                    ) file.delete()
                }
            }
            val dir = File(cacheDir, "updates")
            if (!Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS)) return@withContext
            val files = dir.listFiles()?.filter {
                it.extension.equals("apk", ignoreCase = true) && Files.isRegularFile(it.toPath(), NOFOLLOW_LINKS)
            }.orEmpty()
            if (files.isEmpty()) return@withContext
            val current = installed() ?: return@withContext
            val size = current.file.length()
            if (size == 0L) return@withContext
            var installedHash: String? = null
            for (file in files) {
                // 安装后下载的可能还在等待授权、安装或重试。不同构建即使包名和版本相同也保留。
                if (file.length() != size || file.lastModified() !in 1..current.installedAt) continue
                try {
                    authenticity.verify(file)
                    if (installedHash == null) installedHash = current.file.sha256()
                    if (file.sha256() == installedHash) {
                        ensureActive()
                        file.delete()
                    }
                } catch (_: IOException) {
                    // 系统可能已回收缓存，或安装位置暂时无法读取。
                } catch (_: SecurityException) {
                    // 身份不明，保留文件。
                }
            }
        } finally {
            downloadLock.unlock()
        }
    }

    /**
     * 下载并校验 sha256、包名与签名，返回落地的 APK 文件。失败或取消时清理本次的临时文件。
     * [onProgress] 回调 0f..1f（Compose State 可跨线程写，这里在 IO 线程回调）。
     */
    suspend fun downloadAndVerify(
        install: DirectInstall,
        cacheDir: File,
        maxBytes: Long = Long.MAX_VALUE,
        parallel: Boolean = false,
        onProgress: (Float) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        downloadLock.withLock {
            val dir = File(cacheDir, "updates").apply { mkdirs() }
            // 服务端文件名只取最后一段。临时 APK 在同一缓存分区，验证后原子移入可安装目录。
            val name = File(install.filename).name.takeIf { it.isNotBlank() && it != "." && it != ".." }
            val out = File(dir, name ?: "inkwell-update.apk")
            val partial = File.createTempFile("update-", ".apk", File(cacheDir, STAGING).apply { mkdirs() })
            try {
                val request = Request.Builder().url(install.url).build()
                val actual = if (parallel && install.size in MIN_PARALLEL_SIZE..maxBytes && SHA256.matches(install.sha256)) {
                    downloadWithRanges(request, install, partial, maxBytes, onProgress)
                } else {
                    withResponse(http.newCall(request)) { writeWhole(it, install, partial, maxBytes, onProgress) }
                }
                if (!actual.equals(install.sha256, ignoreCase = true)) {
                    throw IOException("文件校验失败（sha256 不一致）")
                }
                authenticity.verify(partial)
                ensureActive()
                Files.move(partial.toPath(), out.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                out
            } finally {
                partial.delete()
            }
        }
    }

    private suspend fun downloadWithRanges(
        request: Request,
        install: DirectInstall,
        out: File,
        maxBytes: Long,
        onProgress: (Float) -> Unit,
    ): String {
        // 官方中转以 APK 的 SHA-256 作为强 ETag。频道地址会切换版本，每段都必须属于同一份包。
        val etag = "\"${install.sha256.lowercase()}\""
        val total = install.size
        val firstPartSize = total / DOWNLOAD_PARTS
        fun rangeRequest(range: LongRange) = request.newBuilder()
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=${range.first}-${range.last}")
            .header("If-Range", etag)
            .build()

        val progressLock = Any()
        var written = 0L
        fun reportProgress(n: Int) {
            synchronized(progressLock) {
                written += n
                onProgress((written.toDouble() / total).toFloat().coerceIn(0f, 1f))
            }
        }
        fun checkRange(response: Response, range: LongRange) {
            if (response.code != 206 || response.header("ETag") != etag ||
                response.header("Content-Range") != "bytes ${range.first}-${range.last}/$total" ||
                response.header("Content-Encoding")?.equals("identity", ignoreCase = true) == false
            ) {
                throw IOException("分段下载响应与请求不一致")
            }
        }
        suspend fun writeRange(response: Response, range: LongRange) {
            val length = range.last - range.first + 1
            RandomAccessFile(out, "rw").use { file ->
                file.seek(range.first)
                val copied = copyBytes(response.body.byteStream(), length) { buffer, n ->
                    file.write(buffer, 0, n)
                    reportProgress(n)
                }
                if (copied != length) throw IOException("分段下载长度不一致")
            }
        }
        suspend fun writeRemainingRanges(): Boolean = try {
            coroutineScope {
                listOf(firstPartSize until firstPartSize * 2, firstPartSize * 2 until total).map { range ->
                    async {
                        withResponse(http.newCall(rangeRequest(range))) {
                            checkRange(it, range)
                            writeRange(it, range)
                        }
                    }
                }.awaitAll()
            }
            true
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            false
        }

        var startedRanges = false
        return try {
            val firstCall = http.newCall(request)
            withResponse(firstCall) { response ->
                if (response.code != 200 || response.body.contentLength() != total ||
                    response.header("ETag") != etag || !"bytes".equals(response.header("Accept-Ranges"), ignoreCase = true) ||
                    response.header("Content-Encoding")?.equals("identity", ignoreCase = true) == false
                ) {
                    return@withResponse writeWhole(response, install, out, maxBytes, onProgress)
                }
                val input = response.body.byteStream()
                val digest = MessageDigest.getInstance("SHA-256")
                out.outputStream().use { output ->
                    fun writeFirstStream(buffer: ByteArray, n: Int) {
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        reportProgress(n)
                    }
                    val start = TimeSource.Monotonic.markNow()
                    val sampled = copyBytes(input, SAMPLE_BYTES, expectEnd = false, write = ::writeFirstStream)
                    if (sampled != SAMPLE_BYTES || start.elapsedNow().inWholeMilliseconds < SLOW_SAMPLE_MS) {
                        copyBytes(input, maxBytes - sampled, write = ::writeFirstStream)
                        return@withResponse digest.digest().toHex()
                    }

                    // 沿用已读到的开头，只给尚未读取的后两段发新请求。
                    startedRanges = true
                    val completed = supervisorScope {
                        val remaining = async { writeRemainingRanges() }
                        val rest = firstPartSize - sampled
                        if (copyBytes(input, rest, expectEnd = false, write = ::writeFirstStream) != rest) {
                            throw IOException("安装包下载不完整")
                        }
                        remaining.await()
                    }
                    if (!completed) {
                        // 分段失败后，主请求仍可继续。其余写者已退出，主请求覆盖它们写过的区间。
                        written = firstPartSize
                        onProgress((written.toDouble() / total).toFloat())
                        copyBytes(input, maxBytes - firstPartSize, write = ::writeFirstStream)
                        return@withResponse digest.digest().toHex()
                    }
                    response.close()
                }
                digest.reset()
                out.inputStream().use { file ->
                    copyBytes(file, total) { buffer, n -> digest.update(buffer, 0, n) }
                }
                digest.digest().toHex()
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            if (!startedRanges) throw e
            onProgress(0f)
            withResponse(http.newCall(request)) { writeWhole(it, install, out, maxBytes, onProgress) }
        }
    }

    private suspend fun writeWhole(
        response: Response, install: DirectInstall, out: File, maxBytes: Long, onProgress: (Float) -> Unit,
    ): String {
        if (!response.isSuccessful) throw IOException("下载失败: HTTP ${response.code}")
        val total = install.size.takeIf { it > 0 } ?: response.body.contentLength()
        val digest = MessageDigest.getInstance("SHA-256")
        var written = 0L
        out.outputStream().use { output ->
            copyBytes(response.body.byteStream(), maxBytes) { buffer, n ->
                output.write(buffer, 0, n)
                digest.update(buffer, 0, n)
                written += n
                if (total > 0) onProgress((written.toDouble() / total).toFloat().coerceIn(0f, 1f))
            }
        }
        return digest.digest().toHex()
    }

    private suspend fun copyBytes(
        input: InputStream, maxBytes: Long, expectEnd: Boolean = true, write: (ByteArray, Int) -> Unit,
    ): Long {
        if (maxBytes < 0) throw IOException("安装包超过大小限制")
        val buffer = ByteArray(64 * 1024)
        val context = currentCoroutineContext()
        var copied = 0L
        while (copied < maxBytes) {
            context.ensureActive()
            val n = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes - copied).toInt())
            if (n < 0) return copied
            write(buffer, n)
            copied += n
        }
        context.ensureActive()
        if (expectEnd && input.read() != -1) throw IOException("安装包超过大小限制")
        return copied
    }

    private suspend fun <T> withResponse(call: Call, block: suspend (Response) -> T): T = coroutineScope {
        // 取消时关闭连接，阻塞的读取可以立即退出。作用域会等写盘结束后再清理临时文件。
        val cancelCall = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { block(it) }
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            cancelCall.cancel()
        }
    }

    private companion object {
        const val STAGING = "update-staging"
        val PARTIAL_NAME = Regex("update-[0-9]{1,20}[.]apk")
        const val STALE_PARTIAL_MS = 24L * 60 * 60 * 1_000
        const val MIN_PARALLEL_SIZE = 8L * 1024 * 1024
        const val SAMPLE_BYTES = 512L * 1024
        const val SLOW_SAMPLE_MS = 600
        const val DOWNLOAD_PARTS = 3
        val SHA256 = Regex("[0-9a-fA-F]{64}")
    }

    /**
     * 拉起系统安装器。
     * @return true 已拉起安装；false 没有「安装未知应用」权限（已跳去授权页，需用户授权后重试）。
     */
    fun install(context: Context, apk: File): Boolean {
        if (!context.packageManager.canRequestPackageInstalls()) {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${context.packageName}".toUri(),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return false
        }
        // 复用书源导出用的同一个 FileProvider（authority = ${applicationId}.fileprovider）
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
        return true
    }
}

/** 下载回来的安装包是不是 Inkwell 自己的新版本。不是就抛异常（消息直接给用户看），删文件由调用方负责 */
fun interface ApkAuthenticity {
    fun verify(apk: File)
}

/**
 * 按**本机已装的这一份**核对：包名一致、签名证书对得上。
 *
 * 包名是主要防线：同包名、不同签名的包系统安装器自己就会拒（「与已安装的应用冲突」）；
 * 换个包名的包却会被当成一个**全新的应用**装上 —— 用户以为在升级，实际装了别人的东西。
 * 签名在这里再核一遍，是为了在拉起安装器之前就给一句看得懂的话，而不是让用户在系统界面上撞墙。
 *
 * 解析签名块需要读整个 APK，下载与清理都在 IO 线程里调。
 */
class InstalledAppAuthenticity(private val context: Context) : ApkAuthenticity {
    @Suppress("DEPRECATION") // Int flags 保持 Android 12 上读取同一份签名与轮换历史。
    override fun verify(apk: File) {
        val pm = context.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val archive = pm.getPackageArchiveInfo(apk.path, flags)
            ?: throw SecurityException("安装包无法解析，已删除")
        if (archive.packageName != context.packageName) {
            throw SecurityException("安装包不是 Inkwell（${archive.packageName}），已删除、未安装")
        }
        val apkSigning = archive.signingInfo
            ?: throw SecurityException("安装包没有签名，已删除、未安装")
        val installed = pm.getPackageInfo(context.packageName, flags).signingInfo
            ?: throw SecurityException("读不到当前应用的签名，已删除、未安装")
        val trusted = isTrustedUpdateSigner(
            apkSigners = apkSigning.apkContentsSigners.orEmpty().toCharsSet(),
            // 多签名的包没有轮换历史（系统也不支持），只按签名集合比
            apkLineage = if (apkSigning.hasMultipleSigners()) {
                emptySet()
            } else {
                apkSigning.signingCertificateHistory.orEmpty().toCharsSet()
            },
            installedSigners = installed.apkContentsSigners.orEmpty().toCharsSet(),
            installedTrusts = { cert ->
                pm.hasSigningCertificate(
                    context.packageName, Signature(cert).toByteArray(), PackageManager.CERT_INPUT_RAW_X509,
                )
            },
        )
        if (!trusted) throw SecurityException("安装包签名与当前应用不一致，已删除、未安装")
    }

    private fun Array<out Signature>.toCharsSet(): Set<String> = mapTo(HashSet()) { it.toCharsString() }
}

/**
 * 新包的签名能不能当成「同一个开发者的新版本」。证书一律用十六进制串表示（Signature.toCharsString），
 * 抽成纯函数是为了脱离 PackageManager 单测。
 *
 * @param apkSigners 新包当前的签名证书
 * @param apkLineage 新包的密钥轮换证明链（含当前证书；多签名时为空）
 * @param installedSigners 已装应用当前的签名证书
 * @param installedTrusts 已装应用认不认这张证书（含它自己轮换链里的旧证书）
 */
internal fun isTrustedUpdateSigner(
    apkSigners: Set<String>,
    apkLineage: Set<String>,
    installedSigners: Set<String>,
    installedTrusts: (String) -> Boolean,
): Boolean {
    if (apkSigners.isEmpty() || installedSigners.isEmpty()) return false
    // 同一把（或同一组）钥匙签的：绝大多数情况
    if (apkSigners == installedSigners) return true
    // 多签名不支持密钥轮换，集合不一致就是不一致
    if (apkSigners.size > 1 || installedSigners.size > 1) return false
    // 新版本轮换了签名密钥：新包的证明链里必须有已装的这把 —— 系统安装器认的也正是这条链
    if (installedSigners.single() in apkLineage) return true
    // 新包用的是已装应用自己轮换链里的旧钥匙：已装的那份证明过这张证书归它所有
    return installedTrusts(apkSigners.single())
}
