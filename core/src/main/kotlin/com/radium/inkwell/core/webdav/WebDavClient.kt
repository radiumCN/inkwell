package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.util.awaitResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID

/**
 * 覆盖备份和同步所需的 WebDAV 操作。
 * 不引第三方 sardine——年久失修且依赖重。
 */
class WebDavClient(
    baseUrl: String,
    private val username: String,
    private val password: String,
    http: OkHttpClient = OkHttpClient(),
    certificate: WebDavCertificatePin? = null,
) {
    /**
     * 备份体积可观（整个书架 + 全部书源的 JSON），慢网上传要时间，所以**不设 callTimeout**；
     * 但连接和逐段读写必须有限 —— 服务器半死不活时（NAS 休眠、坚果云限流）不能让同步永远挂着，
     * 那会把「自动同步」变成每次启动都卡一下的隐形负担。
     */
    private val http: OkHttpClient = http.newBuilder()
        .connectTimeout(java.time.Duration.ofSeconds(15))
        .readTimeout(java.time.Duration.ofSeconds(30))
        .writeTimeout(java.time.Duration.ofSeconds(30))
        .apply { certificate?.let { useWebDavCertificate(baseUrl, it) } }
        .build()

    private val base = baseUrl.trimEnd('/')

    class WebDavException(val code: Int, message: String) : IOException(message)

    /** 建目录；已存在（405）视为成功 */
    suspend fun mkcol(path: String) {
        val resp = execute(request(path).method("MKCOL", null).build())
        resp.use {
            if (!it.isSuccessful && it.code != 405) {
                throw WebDavException(it.code, "MKCOL 失败: ${it.code}")
            }
        }
    }

    suspend fun put(path: String, bytes: ByteArray, contentType: String = "application/octet-stream") {
        val resp = execute(
            request(path).put(bytes.toRequestBody(contentType.toMediaType())).build()
        )
        resp.use {
            if (!it.isSuccessful) throw WebDavException(it.code, "PUT 失败: ${it.code}")
        }
    }

    /** 文件名由调用方按内容生成。并发创建了同一份时，412 也算完成。 */
    suspend fun putFileIfAbsent(path: String, file: File) {
        val request = request(path)
            .header("If-None-Match", "*")
            .put(file.asRequestBody("application/octet-stream".toMediaType()))
            .build()
        execute(request).use { response ->
            if (!response.isSuccessful && response.code != 412) {
                throw WebDavException(response.code, "PUT 失败: ${response.code}")
            }
        }
    }

    /** 下载只写调用方的暂存文件，且限制为备份声明的字节数。 */
    suspend fun downloadFile(path: String, file: File, size: Long) = withContext(Dispatchers.IO) {
        val call = http.newCall(request(path).get().build())
        val download = coroutineContext.job
        // 一直监听到正文读完。仅在等待响应头时注册取消，无法打断响应体的阻塞读。
        val cancelCall = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (download.isCancelled) call.cancel()
            }
        }
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) throw WebDavException(response.code, "GET 失败: ${response.code}")
                val body = response.body
                val length = body.contentLength()
                if (length >= 0 && length != size) throw IOException("远端文件大小与备份记录不符")
                body.byteStream().use { input ->
                    file.outputStream().buffered().use { output ->
                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                        var remaining = size
                        while (remaining > 0) {
                            ensureActive()
                            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                            if (count < 0) throw IOException("远端文件下载不完整")
                            output.write(buffer, 0, count)
                            remaining -= count
                        }
                        if (input.read() != -1) throw IOException("远端文件大小与备份记录不符")
                    }
                }
            }
        } catch (e: IOException) {
            ensureActive()
            throw e
        } finally {
            cancelCall.cancel()
        }
    }

    /** 文件与版本必须来自同一次 GET，不能拿另一次 HEAD 的版本给这份正文作担保。 */
    data class Snapshot(val bytes: ByteArray, val etag: String?)

    /** A single GET whose body is consumed in bounded chunks while retaining its ETag. */
    data class StreamSnapshot<T>(val value: T, val etag: String?)

    suspend fun getSnapshot(path: String, limit: Int? = null): Snapshot? {
        execute(request(path).header("Accept-Encoding", "identity").get().build()).use { response ->
            return when {
                response.code == 404 || response.code == 409 -> null
                response.isSuccessful -> withContext(Dispatchers.IO) {
                    val body = response.body
                    val bytes = if (limit == null) body.bytes() else body.source().let { source ->
                        if (body.contentLength() > limit || source.request(limit.toLong() + 1)) {
                            throw IOException("远端文件超过允许的大小")
                        }
                        source.readByteArray()
                    }
                    Snapshot(bytes, response.conditionalEtag())
                }
                else -> throw WebDavException(response.code, "GET 失败: ${response.code}")
            }
        }
    }

    /**
     * Reads a snapshot without materializing its compressed body. The callback runs while the
     * response is open, so the returned ETag belongs to the exact bytes it consumed.
     */
    suspend fun <T> getSnapshot(
        path: String,
        limit: Int,
        consume: suspend (InputStream) -> T,
    ): StreamSnapshot<T>? {
        require(limit >= 0)
        execute(request(path).header("Accept-Encoding", "identity").get().build()).use { response ->
            when {
                response.code == 404 || response.code == 409 -> return null
                !response.isSuccessful -> throw WebDavException(response.code, "GET 失败: ${response.code}")
            }
            return withContext(Dispatchers.IO) {
                val body = response.body
                if (body.contentLength() > limit) throw BackupStreamLimitExceededException("远端文件超过允许的大小")
                val stream = LimitedBackupInputStream(
                    body.byteStream(), limit, "远端文件超过允许的大小",
                )
                val value = consume(stream)
                stream.drainBackupStream()
                StreamSnapshot(value, response.conditionalEtag())
            }
        }
    }

    /**
     * 条件更新使用同一次 GET 取得的 ETag，412 交给上层重读并合并。
     * 版本标记只认写入响应自身的 ETag，随后 HEAD 可能已经看到别的设备的上传。
     */
    suspend fun putConditional(path: String, bytes: ByteArray, etag: String?): String? {
        val builder = request(path).put(bytes.toRequestBody("application/gzip".toMediaType()))
        if (etag == null) builder.header("If-None-Match", "*") else builder.header("If-Match", etag)
        execute(builder.build()).use { response ->
            if (!response.isSuccessful) throw WebDavException(response.code, "PUT 失败: ${response.code}")
            return response.conditionalEtag()
        }
    }

    /** 在独立临时文件上实测创建和过期版本冲突，避免修改用户的备份。 */
    internal suspend fun verifyBackupConditions(path: String) {
        val probe = "$path.probe-${UUID.randomUUID()}"
        val initial = byteArrayOf(11)
        val updated = byteArrayOf(22)
        try {
            putConditional(probe, initial, null)
            expectConflict { putConditional(probe, updated, null) }
            val snapshot = getSnapshot(probe, 16) { input -> input.readBytes() }
            if (snapshot?.etag == null) throw IOException("服务器未提供可靠的备份版本标识，已停止上传")
            if (!snapshot.value.contentEquals(initial)) throw IOException("WebDAV 未保留检测文件，已停止上传")
            putConditional(probe, updated, snapshot.etag)
            expectConflict { putConditional(probe, initial, snapshot.etag) }
            if (getSnapshot(probe, 16) { input -> input.contentEquals(updated) }?.value != true) {
                throw IOException("WebDAV 忽略了条件写入，已停止上传")
            }
        } finally {
            deleteTemporary(probe)
        }
    }

    private suspend fun expectConflict(operation: suspend () -> Unit) {
        try {
            operation()
        } catch (e: WebDavException) {
            if (e.code == 412) return
            throw e
        }
        throw IOException("WebDAV 未拒绝冲突写入，已停止上传")
    }

    private suspend fun deleteTemporary(path: String) {
        try {
            execute(request(path).delete().build()).close()
        } catch (_: IOException) {
            // 临时文件名独立，清理失败不影响用户备份，也不掩盖原错误。
        }
    }

    private fun Response.conditionalEtag(): String? =
        headers("ETag").singleOrNull()?.trim()?.takeIf(STRONG_ETAG::matches)

    /**
     * 取文件；不存在返回 null。
     *
     * 409 也当作不存在：GET 本身没有「冲突」语义，服务端回 409 只可能是**父目录不存在**
     * （坚果云就是这么回的，而不是 404）。首次同步时 inkwell/ 目录还没建，
     * 于是「读远端备份」直接报 `GET 失败: 409`，同步一次都成功不了。
     */
    suspend fun get(path: String): ByteArray? {
        val resp = execute(request(path).get().build())
        resp.use {
            return when {
                it.code == 404 || it.code == 409 -> null
                it.isSuccessful -> withContext(Dispatchers.IO) { it.body.bytes() }
                else -> throw WebDavException(it.code, "GET 失败: ${it.code}")
            }
        }
    }

    /**
     * 文件的版本标记：ETag，没有就退回 Last-Modified + 长度。不存在、或服务器两样都不给，返回 null ——
     * 调用方据此判断「远端从上次同步以来动没动过」，拿不准（null）就当动过，照常完整同步。
     * 用 HEAD：只为一个响应头，别把几 MB 的备份下下来。
     */
    suspend fun version(path: String): String? {
        val resp = execute(request(path).head().build())
        resp.use {
            if (!it.isSuccessful) return null
            it.conditionalEtag()?.let { tag -> return "etag:$tag" }
            val modified = it.header("Last-Modified")?.takeIf { m -> m.isNotBlank() } ?: return null
            return "mtime:$modified:${it.header("Content-Length").orEmpty()}"
        }
    }

    /** PROPFIND Depth:1，返回子项名（不含自身） */
    suspend fun list(path: String): List<String> {
        val body = """<?xml version="1.0"?>
            <d:propfind xmlns:d="DAV:"><d:prop><d:displayname/></d:prop></d:propfind>"""
            .toRequestBody("application/xml".toMediaType())
        val resp = execute(
            request(path).method("PROPFIND", body).header("Depth", "1").build()
        )
        resp.use {
            if (it.code == 404) return emptyList()
            if (!it.isSuccessful && it.code != 207) {
                throw WebDavException(it.code, "PROPFIND 失败: ${it.code}")
            }
            val xml = withContext(Dispatchers.IO) { it.body.string() }
            return parseHrefs(xml, path)
        }
    }

    internal suspend fun deviceBackupNames(path: String): List<String> {
        val collection = request(path).build().url.newBuilder().addPathSegment("").build()
        val body = """<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/></d:prop></d:propfind>"""
            .toRequestBody("application/xml".toMediaType())
        val query = request(path).url(collection).method("PROPFIND", body).header("Depth", "1").build()
        return execute(query).use { response ->
            if (response.code != 207) throw WebDavException(response.code, "PROPFIND 失败: ${response.code}")
            withContext(Dispatchers.IO) {
                if (response.body.source().request(2L * 1024 * 1024 + 1)) throw IOException("设备备份目录过大")
                val root = davXmlRoot(response.body.string())
                if (root.namespaceURI != "DAV:" || root.localName != "multistatus") {
                    throw IOException("设备备份目录响应无效")
                }
                val actual = response.request.url
                val parent = actual.pathSegments.dropLast(if (actual.encodedPath.endsWith('/')) 1 else 0)
                root.davChildren("response").mapNotNull { entry ->
                    val href = entry.davChildren("href").singleOrNull()?.textContent?.trim() ?: return@mapNotNull null
                    val child = actual.resolve(href) ?: return@mapNotNull null
                    if (child.scheme != actual.scheme || child.host != actual.host || child.port != actual.port ||
                        child.pathSegments.dropLast(1) != parent
                    ) return@mapNotNull null
                    child.pathSegments.last()
                }.distinct().sorted()
            }
        }
    }

    internal suspend fun deleteDeviceBackup(path: String) = deleteTemporary(path)

    /** 读取账号根目录的 RFC 4331 配额。服务器未提供两项属性时返回 null。 */
    suspend fun quota(): WebDavQuota? = withContext(Dispatchers.IO) {
        val body = """<d:propfind xmlns:d="DAV:"><d:prop>
            <d:quota-used-bytes/><d:quota-available-bytes/>
            </d:prop></d:propfind>""".toRequestBody("application/xml; charset=utf-8".toMediaType())
        val request = request("").method("PROPFIND", body).header("Depth", "0").build()
        execute(request).use { response ->
            if (response.code != 207) {
                throw WebDavException(response.code, "PROPFIND 失败: ${response.code}")
            }
            val source = response.body.source()
            if (source.request(64L * 1024 + 1)) throw IOException("WebDAV 容量响应过大")
            parseWebDavQuota(response.body.string())
        }
    }

    /** 连接与认证探活 */
    suspend fun check(): Result<Unit> = try {
        list("")
        Result.success(Unit)
    } catch (e: CancellationException) {
        // 用户在测试连接转圈时退出页面：这是取消，别包成「连接失败」吞掉
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun request(path: String): Request.Builder {
        // 集合根必须带尾斜杠。官方盘 Nginx 对 /dav 会 301 到 /dav/，
        // 部分客户端跟着跳时会把 PROPFIND 收成 GET，再 405。子路径保持无斜杠。
        val trimmed = path.trim('/')
        val url = if (trimmed.isEmpty()) "$base/" else "$base/$trimmed"
        return Request.Builder()
            .url(url)
            // UTF-8 而非默认 ISO-8859-1：中文用户名/密码在默认编码下会被替换成 ?，恒 401
            .header("Authorization", Credentials.basic(username, password, Charsets.UTF_8))
    }

    private suspend fun execute(request: Request): Response = http.newCall(request).awaitResponse()

    /** 从 multistatus 里抽 href 的最后一段名；集合自身条目（以请求路径结尾）被剔除 */
    private fun parseHrefs(xml: String, selfPath: String): List<String> {
        val selfNorm = selfPath.trim('/').lowercase()
        return HREF_REGEX.findAll(xml)
            .map { java.net.URLDecoder.decode(it.groupValues[1].trim(), "UTF-8").trim('/') }
            .filter { it.isNotEmpty() }
            .filterNot { href -> href.lowercase().endsWith(selfNorm) && selfNorm.isNotEmpty() }
            .map { it.substringAfterLast('/') }
            .toList()
    }

    private companion object {
        val STRONG_ETAG = Regex("\"[!#-~\\x80-\\xff]*\"")
        val HREF_REGEX = Regex("<(?:[a-zA-Z0-9]+:)?href[^>]*>([^<]+)</(?:[a-zA-Z0-9]+:)?href>", RegexOption.IGNORE_CASE)
    }
}
