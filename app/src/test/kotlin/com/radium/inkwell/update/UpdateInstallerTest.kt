package com.radium.inkwell.update

import com.radium.inkwell.core.util.toHex
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class UpdateInstallerTest {

    private lateinit var server: MockWebServer
    private lateinit var installer: UpdateInstaller

    @BeforeTest
    fun setUp() {
        server = MockWebServer().also { it.start() }
        // JVM 单测里没有 PackageManager：包名/签名核对另测 isTrustedUpdateSigner，这里一律放行
        installer = UpdateInstaller(OkHttpClient()) {}
    }

    @AfterTest
    fun tearDown() = server.shutdown()

    @Test
    fun `update download client forces h1 protocol`() {
        val shared = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1))
            .build()
        val download = shared.forUpdateDownload()
        try {
            assertEquals(listOf(Protocol.HTTP_1_1), download.protocols)
            assertEquals(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1), shared.protocols)
            assertTrue(download.dispatcher !== shared.dispatcher)
            assertTrue(download.connectionPool !== shared.connectionPool)
        } finally {
            download.connectionPool.evictAll()
            download.dispatcher.executorService.shutdown()
            shared.connectionPool.evictAll()
            shared.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `slow main stream switches range workers to h1 client`() = runBlocking {
        val payload = largePayload()
        val install = installFor(payload)
        val mainHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("X-Transport", "main").build())
            }
            .build()
        val rangeHttp = mainHttp.forUpdateDownload().newBuilder()
            .addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().header("X-Transport", "range-h1").build())
            }
            .build()
        val adaptive = UpdateInstaller(mainHttp, rangeHttp = rangeHttp, authenticity = {})
        val otherParts = CountDownLatch(2)
        replyWith { request ->
            if (request.getHeader("Range") == null) {
                rangedFullResponse(payload, install.sha256, delayMs = 750)
            } else {
                otherParts.countDown()
                if (!otherParts.await(5, TimeUnit.SECONDS)) MockResponse().setResponseCode(408)
                else rangeResponse(request, payload, install.sha256)
            }
        }
        val dir = Files.createTempDirectory("upd-adaptive").toFile()
        try {
            val out = adaptive.downloadAndVerify(install, dir, parallel = true) {}
            assertContentEquals(payload, out.readBytes())
            val requests = List(3) { assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            assertEquals("main", requests.first().getHeader("X-Transport"))
            assertTrue(requests.drop(1).all { it.getHeader("X-Transport") == "range-h1" })
            assertTrue(requests.drop(1).all { it.getHeader("Range") != null })
        } finally {
            dir.deleteRecursively()
            rangeHttp.connectionPool.evictAll()
            rangeHttp.dispatcher.executorService.shutdown()
            mainHttp.connectionPool.evictAll()
            mainHttp.dispatcher.executorService.shutdown()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    @Test
    fun `download verifies matching sha256 and writes the file`() = runBlocking {
        val text = "pretend-apk-bytes-content"
        server.enqueue(MockResponse().setBody(text))
        val dir = Files.createTempDirectory("upd").toFile()
        val previous = dir.resolve("updates").apply { mkdir() }.resolve("pending.apk").apply { writeText("pending") }
        val payload = text.toByteArray()
        val install = DirectInstall(
            url = server.url("/inkwell.apk").toString(),
            sha256 = sha256(payload),
            size = payload.size.toLong(),
            filename = "inkwell.apk",
        )
        var lastProgress = 0f
        val out = installer.downloadAndVerify(install, dir) { lastProgress = it }
        assertEquals(text, out.readText())
        assertEquals(1f, lastProgress)
        assertEquals("pending", previous.readText())
        assertTrue(dir.resolve("update-staging").listFiles().orEmpty().isEmpty())
    }

    /** 服务端给的文件名只取最后一段：带 `../` 的不能跳出 updates/ 去覆盖别的私有文件 */
    @Test
    fun `filename with path segments stays inside the updates dir`() = runBlocking {
        val text = "pretend-apk-bytes-content"
        server.enqueue(MockResponse().setBody(text))
        val dir = Files.createTempDirectory("upd").toFile()
        val victim = java.io.File(dir, "victim.db").apply { writeText("keep me") }
        val payload = text.toByteArray()
        val install = DirectInstall(
            url = server.url("/inkwell.apk").toString(),
            sha256 = sha256(payload),
            size = payload.size.toLong(),
            filename = "../victim.db",
        )
        val out = installer.downloadAndVerify(install, dir) {}
        assertEquals(java.io.File(dir, "updates").canonicalPath, out.parentFile.canonicalPath)
        assertEquals("keep me", victim.readText())
    }

    @Test
    fun `sha256 mismatch throws and does not leave the file`() = runBlocking {
        val text = "pretend-apk-bytes-content"
        server.enqueue(MockResponse().setBody(text))
        val dir = Files.createTempDirectory("upd").toFile()
        val install = DirectInstall(
            url = server.url("/inkwell.apk").toString(),
            sha256 = "deadbeef",
            size = text.toByteArray().size.toLong(),
            filename = "inkwell.apk",
        )
        assertFailsWith<IOException> { installer.downloadAndVerify(install, dir) {} }
        assertFalse(java.io.File(java.io.File(dir, "updates"), "inkwell.apk").exists())
    }

    /** sha256 对得上但包名/签名不对：同样删文件，绝不留给安装器 */
    @Test
    fun `authenticity failure throws and does not leave the file`() = runBlocking {
        val text = "pretend-apk-bytes-content"
        server.enqueue(MockResponse().setBody(text))
        val dir = Files.createTempDirectory("upd").toFile()
        val payload = text.toByteArray()
        val install = DirectInstall(
            url = server.url("/inkwell.apk").toString(),
            sha256 = sha256(payload),
            size = payload.size.toLong(),
            filename = "inkwell.apk",
        )
        val rejecting = UpdateInstaller(OkHttpClient()) { throw SecurityException("安装包签名与当前应用不一致") }
        assertFailsWith<SecurityException> { rejecting.downloadAndVerify(install, dir) {} }
        assertFalse(java.io.File(java.io.File(dir, "updates"), "inkwell.apk").exists())
    }

    /**
     * 离开页面（协程取消）要真的停下：从前阻塞读循环不看取消，整个包照样下完、留在 cache 里。
     * 服务端限速 64KB/100ms、共 2MB（全下完要 3 秒多），读到第一块就取消。
     */
    @Test
    fun `cancel stops the download and removes the partial file`() = runBlocking {
        val payload = ByteArray(2 * 1024 * 1024) { it.toByte() }
        server.enqueue(
            MockResponse()
                .setBody(okio.Buffer().write(payload))
                .throttleBody(64L * 1024, 100, TimeUnit.MILLISECONDS),
        )
        val dir = Files.createTempDirectory("upd").toFile()
        val install = DirectInstall(
            url = server.url("/inkwell.apk").toString(),
            sha256 = sha256(payload),
            size = payload.size.toLong(),
            filename = "inkwell.apk",
        )
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) {
            installer.downloadAndVerify(install, dir) { started.complete(Unit) }
        }
        started.await()
        // 模拟清理时钟已超过残片保留期，活跃下载的文件仍应受锁保护。
        val partial = dir.resolve("update-staging").listFiles().orEmpty().single()
        installer.pruneDownloads(dir, now = Long.MAX_VALUE) { error("Download is active") }
        assertTrue(partial.isFile)
        val t0 = System.nanoTime()
        job.cancelAndJoin()
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue(job.isCancelled)
        assertTrue(elapsedMs < 2_000, "取消后应在下一块就停下，实际等了 ${elapsedMs}ms")
        assertFalse(partial.exists())
        assertFalse(java.io.File(java.io.File(dir, "updates"), "inkwell.apk").exists())
    }

    @Test
    fun `downloads three concurrent ranges and verifies the assembled APK`() = runBlocking {
        val payload = largePayload()
        val install = installFor(payload)
        val otherParts = CountDownLatch(2)
        replyWith { request ->
            if (request.getHeader("Range") == null) return@replyWith rangedFullResponse(payload, install.sha256)
            otherParts.countDown()
            if (!otherParts.await(5, TimeUnit.SECONDS)) return@replyWith MockResponse().setResponseCode(408)
            rangeResponse(request, payload, install.sha256)
        }
        val dir = Files.createTempDirectory("upd-parallel").toFile()
        try {
            val progress = mutableListOf<Float>()
            val out = installer.downloadAndVerify(install, dir, parallel = true, onProgress = progress::add)
            assertContentEquals(payload, out.readBytes())
            assertTrue(dir.resolve("update-staging").listFiles().orEmpty().isEmpty())
            assertEquals(1f, progress.last())
            assertTrue(progress.zipWithNext().all { (previous, next) -> previous <= next })
            assertEquals(3, server.requestCount)
            val requests = List(3) { assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            val segment = payload.size / 3
            assertEquals(null, requests.first().getHeader("Range"))
            assertEquals(setOf(
                "bytes=$segment-${2 * segment - 1}", "bytes=${2 * segment}-${payload.lastIndex}",
            ), requests.drop(1).map { it.getHeader("Range") }.toSet())
            assertTrue(requests.drop(1).all {
                it.getHeader("If-Range") == "\"${install.sha256}\"" && it.getHeader("Accept-Encoding") == "identity"
            })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `restart while last range leads middle range resumes only the contiguous prefix`() = runBlocking {
        val payload = largePayload()
        val install = installFor(payload)
        val segment = payload.size / 3
        val middle = "bytes=$segment-${2 * segment - 1}"
        val snapshotTaken = CountDownLatch(1)
        replyWith { request ->
            val range = request.getHeader("Range")
            if (range == null) return@replyWith rangedFullResponse(payload, install.sha256)
            if (range == middle && !snapshotTaken.await(5, TimeUnit.SECONDS)) {
                return@replyWith MockResponse().setResponseCode(408)
            }
            rangeResponse(request, payload, install.sha256)
        }
        val dir = Files.createTempDirectory("upd-range-restart").toFile()
        val restart = dir.resolve("restart")
        try {
            installer.downloadAndVerify(install, dir, parallel = true) { progress ->
                // 中段一直阻塞。总进度超过 60% 时尾段已落盘，复制当时的暂存区模拟杀进程。
                if (progress >= 0.6f && snapshotTaken.count > 0) {
                    dir.resolve("update-staging").copyRecursively(restart.resolve("update-staging"))
                    snapshotTaken.countDown()
                }
            }
            val prefix = restart.resolve("update-staging").listFiles().orEmpty().single { it.extension == "part" }
            val saved = prefix.length().toInt()
            assertTrue(saved in 1..segment)
            assertContentEquals(payload.copyOf(saved), prefix.readBytes())
            val next = UpdateInstaller(OkHttpClient()) {}
            assertEquals((saved.toDouble() / payload.size).toFloat(), next.resumableProgress(install, restart))
            val apk = next.downloadAndVerify(install, restart, parallel = true) {}
            assertContentEquals(payload, apk.readBytes())
            repeat(3) { assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            assertEquals("bytes=$saved-", assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Range"))
            assertEquals(4, server.requestCount)
        } finally {
            snapshotTaken.countDown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a full length legacy part with a hole is redownloaded once on restart`() = runBlocking {
        val payload = largePayload()
        val install = installFor(payload)
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        val dir = Files.createTempDirectory("upd-range-legacy").toFile()
        try {
            val staging = dir.resolve("update-staging").apply { mkdirs() }
            val oldPart = staging.resolve("update-${install.sha256}.part")
            oldPart.writeBytes(payload.copyOf().apply { fill(0, size / 3, 2 * (size / 3)) })
            val apk = installer.downloadAndVerify(install, dir, parallel = true) {}
            assertContentEquals(payload, apk.readBytes())
            assertEquals(1, server.requestCount)
            assertEquals(null, assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Range"))
            assertFalse(oldPart.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `keeps one request when the full response does not advertise Range`() = runBlocking {
        val payload = largePayload()
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        val dir = Files.createTempDirectory("upd-range-ignored").toFile()
        try {
            val out = installer.downloadAndVerify(installFor(payload), dir, parallel = true) {}
            assertContentEquals(payload, out.readBytes())
            assertEquals(1, server.requestCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `fast supported download stays on its original request`() = runBlocking {
        val payload = largePayload()
        val install = installFor(payload)
        server.enqueue(rangedFullResponse(payload, install.sha256, delayMs = 0))
        val dir = Files.createTempDirectory("upd-fast").toFile()
        try {
            val out = installer.downloadAndVerify(install, dir, parallel = true) {}
            assertContentEquals(payload, out.readBytes())
            assertEquals(1, server.requestCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `mismatched range resumes the original full download`() = runBlocking {
        val payload = largePayload()
        val install = installFor(payload)
        replyWith { request ->
            if (request.getHeader("Range") != null) {
                rangeResponse(request, payload, install.sha256).setHeader("ETag", "\"different-release\"")
            } else {
                rangedFullResponse(payload, install.sha256)
            }
        }
        val dir = Files.createTempDirectory("upd-range-fallback").toFile()
        try {
            val start = System.nanoTime()
            val out = installer.downloadAndVerify(install, dir, parallel = true) {}
            assertContentEquals(payload, out.readBytes())
            assertTrue((System.nanoTime() - start) / 1_000_000 < 4_000)
            val requests = List(server.requestCount) { assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            assertEquals(1, requests.count { it.getHeader("Range") == null })
            assertTrue(requests.any { it.getHeader("Range") != null })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `parallel download still checks the whole file digest`() = runBlocking {
        val payload = largePayload()
        val install = installFor(payload)
        payload[payload.lastIndex] = (payload.last() + 1).toByte()
        replyWith { request ->
            if (request.getHeader("Range") == null) rangedFullResponse(payload, install.sha256)
            else rangeResponse(request, payload, install.sha256)
        }
        val dir = Files.createTempDirectory("upd-range-sha").toFile()
        try {
            var authenticating = false
            val verifying = UpdateInstaller(OkHttpClient()) { authenticating = true }
            val error = assertFailsWith<IOException> { verifying.downloadAndVerify(install, dir, parallel = true) {} }
            assertTrue(error.message.orEmpty().contains("sha256"))
            assertFalse(authenticating)
            assertTrue(dir.resolve("updates").listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `cancel closes all range requests and removes the temporary APK`() = runBlocking {
        val payload = largePayload()
        val install = installFor(payload)
        replyWith { request ->
            if (request.getHeader("Range") == null) {
                rangedFullResponse(payload, install.sha256).throttleBody(512L * 1024, 5, TimeUnit.SECONDS)
            } else rangeResponse(request, payload, install.sha256).setBodyDelay(5, TimeUnit.SECONDS)
        }
        val dir = Files.createTempDirectory("upd-range-cancel").toFile()
        try {
            val job = launch(Dispatchers.Default) { installer.downloadAndVerify(install, dir, parallel = true) {} }
            try {
                repeat(3) { assertNotNull(server.takeRequest(3, TimeUnit.SECONDS)) }
            } finally {
                val start = System.nanoTime()
                job.cancelAndJoin()
                assertTrue((System.nanoTime() - start) / 1_000_000 < 2_000)
            }
            assertEquals(3, server.requestCount)
            assertTrue(dir.resolve("updates").listFiles().orEmpty().isEmpty())
            assertTrue(dir.resolve("update-staging").listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `reuses already verified APK without issuing another network request`() = runBlocking {
        val payload = ByteArray(256 * 1024) { (it * 31).toByte() }
        val install = installFor(payload)
        server.enqueue(MockResponse().setBody(Buffer().write(payload)))
        val dir = Files.createTempDirectory("upd-reuse").toFile()
        try {
            val first = installer.downloadAndVerify(install, dir, parallel = true) {}
            assertEquals(1, server.requestCount)
            var progress = 0f
            val second = installer.downloadAndVerify(install, dir, parallel = true) { progress = it }
            assertEquals(first.canonicalPath, second.canonicalPath)
            assertEquals(1f, progress)
            assertEquals(1, server.requestCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `mid-stream disconnect resumes via Range without resetting progress to zero`() = runBlocking {
        val payload = ByteArray(512 * 1024) { ((it * 17) % 251).toByte() }
        val install = installFor(payload)
        val cut = payload.size / 2
        val etag = "\"${install.sha256}\""
        // 首次响应只发前半段后断链，第二次响应按 Range 补发剩余字节。
        server.enqueue(
            MockResponse()
                .setHeader("ETag", etag)
                .setHeader("Accept-Ranges", "bytes")
                .setHeader("Content-Length", payload.size.toLong())
                .setBody(Buffer().write(payload, 0, cut))
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("ETag", etag)
                .setHeader("Content-Range", "bytes $cut-${payload.lastIndex}/${payload.size}")
                .setBody(Buffer().write(payload, cut, payload.size - cut)),
        )
        val dir = Files.createTempDirectory("upd-resume-auto").toFile()
        try {
            val progress = mutableListOf<Float>()
            val out = installer.downloadAndVerify(install, dir, parallel = false, onProgress = progress::add)
            assertContentEquals(payload, out.readBytes())
            assertEquals(1f, progress.last())
            assertTrue(progress.zipWithNext().all { (a, b) -> a <= b }, "续传期间进度不能回退：$progress")
            val firstReq = assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            val secondReq = assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals(null, firstReq.getHeader("Range"))
            assertEquals("bytes=$cut-", secondReq.getHeader("Range"))
            assertEquals(etag, secondReq.getHeader("If-Range"))
            assertTrue(dir.resolve("update-staging").listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `keeps partial file after transient failure and resumes on next retry`() = runBlocking {
        val payload = ByteArray(512 * 1024) { ((it * 13) % 241).toByte() }
        val install = installFor(payload)
        val cut = payload.size / 2
        val etag = "\"${install.sha256}\""
        // 第一次请求写完一半断链，随后两次自动重试均遇 503 临时失败；用户再次点击重试时从断点继续。
        server.enqueue(
            MockResponse()
                .setHeader("ETag", etag)
                .setHeader("Accept-Ranges", "bytes")
                .setHeader("Content-Length", payload.size.toLong())
                .setBody(Buffer().write(payload, 0, cut))
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END),
        )
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("ETag", etag)
                .setHeader("Content-Range", "bytes $cut-${payload.lastIndex}/${payload.size}")
                .setBody(Buffer().write(payload, cut, payload.size - cut)),
        )
        val dir = Files.createTempDirectory("upd-resume-manual").toFile()
        try {
            assertFailsWith<IOException> { installer.downloadAndVerify(install, dir, parallel = false) {} }
            assertEquals(0.5f, installer.resumableProgress(install, dir), 0.01f)
            val retryProgress = mutableListOf<Float>()
            val out = installer.downloadAndVerify(install, dir, parallel = false, onProgress = retryProgress::add)
            assertContentEquals(payload, out.readBytes())
            assertTrue(retryProgress.first() >= 0.49f, "重试应直接从已下进度开始，实际首帧=${retryProgress.first()}")
            assertEquals(1f, retryProgress.last())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `mismatched suffix response starts over instead of treating the suffix as a new prefix`() = runBlocking {
        val payload = "verified-package".toByteArray()
        val install = installFor(payload)
        val dir = Files.createTempDirectory("upd-range-invalid").toFile()
        try {
            val staging = dir.resolve("update-staging").apply { mkdirs() }
            staging.resolve("update-${install.sha256}.part").writeBytes(payload.copyOf(4))
            server.enqueue(MockResponse().setResponseCode(206)
                .setHeader("Content-Range", "bytes 4-${payload.lastIndex}/${payload.size}")
                .setHeader("ETag", "\"different-release\"")
                .setBody("wrong-suffix"))
            server.enqueue(MockResponse().setBody(Buffer().write(payload)))
            val apk = installer.downloadAndVerify(install, dir) {}
            assertContentEquals(payload, apk.readBytes())
            assertEquals("bytes=4-", assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Range"))
            assertEquals(null, assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)).getHeader("Range"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `4xx http failure cleans up staging partial file`() = runBlocking {
        val payload = ByteArray(128 * 1024) { it.toByte() }
        val install = installFor(payload)
        server.enqueue(MockResponse().setResponseCode(404))
        val dir = Files.createTempDirectory("upd-404").toFile()
        try {
            assertFailsWith<IOException> { installer.downloadAndVerify(install, dir, parallel = false) {} }
            assertEquals(0f, installer.resumableProgress(install, dir))
            assertTrue(dir.resolve("update-staging").listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `server switched to newer sha256 etag aborts early and clears staging`() = runBlocking {
        val oldPayload = "old-beta-3-apk".toByteArray()
        val newPayload = "new-beta-5-apk".toByteArray()
        val install = installFor(oldPayload)
        val dir = Files.createTempDirectory("upd-drift").toFile()
        try {
            val staging = dir.resolve("update-staging").apply { mkdirs() }
            staging.resolve("update-${install.sha256}.part").writeBytes(oldPayload.copyOf(4))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("ETag", "\"${sha256(newPayload)}\"")
                    .setBody(Buffer().write(newPayload))
            )
            val err = assertFailsWith<IOException> {
                installer.downloadAndVerify(install, dir, parallel = false) {}
            }
            assertTrue(err.message.orEmpty().contains("重新检查更新"), "unexpected error: ${err.message}")
            assertTrue(staging.listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun largePayload() = ByteArray(8 * 1024 * 1024 + 31) { ((it + it / 8192) % 251).toByte() }

    private fun installFor(payload: ByteArray) = DirectInstall(
        server.url("/inkwell.apk").toString(), sha256(payload), payload.size.toLong(), "inkwell.apk",
    )

    private fun replyWith(response: (RecordedRequest) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = response(request)
        }
    }

    private fun rangedFullResponse(bytes: ByteArray, sha: String, delayMs: Long = 750) = MockResponse()
        .setHeader("ETag", "\"$sha\"")
        .setHeader("Accept-Ranges", "bytes")
        .setBody(Buffer().write(bytes))
        .setBodyDelay(delayMs, TimeUnit.MILLISECONDS)

    private fun rangeResponse(request: RecordedRequest, bytes: ByteArray, sha: String): MockResponse {
        val range = checkNotNull(request.getHeader("Range")).removePrefix("bytes=")
        val start = range.substringBefore('-').toInt()
        val end = range.substringAfter('-').ifEmpty { bytes.lastIndex.toString() }.toInt()
        return MockResponse().setResponseCode(206)
            .setHeader("ETag", "\"$sha\"")
            .setHeader("Content-Range", "bytes $start-$end/${bytes.size}")
            .setBody(Buffer().write(bytes, start, end - start + 1))
    }

    // ---------- 签名核对 ----------

    @Test
    fun `same signer is trusted`() {
        assertTrue(isTrustedUpdateSigner(setOf("aa"), setOf("aa"), setOf("aa")) { false })
    }

    @Test
    fun `different signer is rejected`() {
        assertFalse(isTrustedUpdateSigner(setOf("bb"), setOf("bb"), setOf("aa")) { false })
    }

    /** 新版本轮换了密钥（aa → bb）：证明链里有已装的 aa 就认 */
    @Test
    fun `rotated key with installed cert in lineage is trusted`() {
        assertTrue(isTrustedUpdateSigner(setOf("bb"), setOf("aa", "bb"), setOf("aa")) { false })
    }

    /** 新包用的是已装应用轮换链里的旧钥匙：交给已装那份的证明链判断 */
    @Test
    fun `past signer of the installed app is trusted`() {
        assertTrue(isTrustedUpdateSigner(setOf("aa"), setOf("aa"), setOf("bb")) { it == "aa" })
    }

    @Test
    fun `multiple signers must match exactly`() {
        assertTrue(isTrustedUpdateSigner(setOf("aa", "bb"), emptySet(), setOf("bb", "aa")) { false })
        assertFalse(isTrustedUpdateSigner(setOf("aa", "cc"), emptySet(), setOf("aa", "bb")) { true })
    }

    @Test
    fun `missing signatures are rejected`() {
        assertFalse(isTrustedUpdateSigner(emptySet(), emptySet(), setOf("aa")) { true })
    }
}
