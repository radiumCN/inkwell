package com.radium.inkwell.core.source

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Before
import java.io.IOException
import java.net.SocketException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SourceHttpClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    // MockWebServer 跑在 127.0.0.1 上，正是 SSRF 防护要拦的地址段，测试里必须放行
    private fun client() =
        SourceHttpClient(OkHttpClient(), retryBaseDelayMs = 1, allowPrivateNetwork = true)

    @Test
    fun `only searches to the warming origin wait and a failed warmup releases them`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val transport = OkHttpClient.Builder().addInterceptor {
            started.complete(Unit)
            release.await(3, TimeUnit.SECONDS)
            throw IOException("warmup unavailable")
        }.build()
        val http = SourceHttpClient(transport)
        val warm = launch { http.warmSearchConnection("https://one.example/".toHttpUrl()) }
        try {
            withTimeout(3_000) { started.await() }
            val same = async { http.awaitSearchConnection("https://one.example/search?q=book") }
            yield()
            withTimeout(300) { http.awaitSearchConnection("https://two.example/search") }
            assertTrue(!same.isCompleted)
            release.countDown()
            withTimeout(500) { same.await() }
        } finally {
            release.countDown()
            warm.join()
        }
    }

    private fun gbkBody(html: String): Buffer =
        Buffer().write(html.toByteArray(charset("GBK")))

    @Test
    fun `charset from content type header, gbk decoded as gb18030`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setBody(gbkBody("<html><body>你好世界</body></html>"))
                .setHeader("Content-Type", "text/html; charset=gbk")
        )
        val page = client().fetch(server.url("/").toString())
        assertEquals("GB18030", page.detectedCharset)
        assertTrue(page.bodyText.contains("你好世界"))
    }

    @Test
    fun `charset sniffed from meta when header has no charset`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setBody(gbkBody("<html><head><meta charset=\"gbk\"></head><body>中文嗅探测试</body></html>"))
                .setHeader("Content-Type", "text/html")
        )
        val page = client().fetch(server.url("/").toString())
        assertEquals("GB18030", page.detectedCharset)
        assertTrue(page.bodyText.contains("中文嗅探测试"))
    }

    @Test
    fun `source declared charset wins over wrong header`() = runBlocking {
        server.enqueue(
            MockResponse()
                .setBody(gbkBody("<html><body>声明优先</body></html>"))
                .setHeader("Content-Type", "text/html; charset=utf-8")
        )
        val page = client().fetch(server.url("/").toString(), charsetOverride = "gbk")
        assertTrue(page.bodyText.contains("声明优先"))
    }

    @Test
    fun `defaults to utf8 when nothing declared`() = runBlocking {
        server.enqueue(MockResponse().setBody("<html><body>默认utf8</body></html>"))
        val page = client().fetch(server.url("/").toString())
        assertEquals("UTF-8", page.detectedCharset)
        assertTrue(page.bodyText.contains("默认utf8"))
    }

    @Test
    fun `operation budget bounds response body independently of default limit`() = runBlocking {
        server.enqueue(MockResponse().setBody("123456"))
        val error = assertFailsWith<IOException> {
            withSourceFetchBudget(SourceFetchBudget(maxBodyBytes = 5)) {
                client().fetch(server.url("/").toString())
            }
        }
        assertTrue(error.message.orEmpty().contains("响应过大"))
    }

    @Test
    fun `retries on 429 then succeeds`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setBody("ok"))
        val page = client().fetch(server.url("/").toString())
        assertEquals(200, page.statusCode)
        assertEquals("ok", page.bodyText)
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `honors retry-after on a rate limit without immediate retry`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "60"))
        val error = assertFailsWith<SourceHttpClient.HttpStatusException> { client().fetch(server.url("/").toString()) }
        assertEquals(429, error.code)
        assertEquals("60", error.retryAfter)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `gives up after two retries on 403`() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(403)) }
        assertFailsWith<IOException> { client().fetch(server.url("/").toString()) }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun `default mobile UA is added when absent`() = runBlocking {
        server.enqueue(MockResponse().setBody("ok"))
        server.enqueue(MockResponse().setBody("ok"))
        val c = client()
        c.fetch(server.url("/").toString())
        val ua = server.takeRequest().getHeader("User-Agent")!!
        assertTrue(ua.contains("Mobile"))
        // 显式 UA 不被覆盖
        c.fetch(server.url("/").toString(), headers = mapOf("User-Agent" to "custom-ua"))
        assertEquals("custom-ua", server.takeRequest().getHeader("User-Agent"))
    }

    @Test
    fun `cookies persist across requests to same host`() = runBlocking {
        server.enqueue(MockResponse().setBody("ok").addHeader("Set-Cookie", "sid=abc123; Path=/"))
        server.enqueue(MockResponse().setBody("ok"))
        val c = client()
        c.fetch(server.url("/login").toString())
        c.fetch(server.url("/next").toString())
        server.takeRequest()
        val cookie = server.takeRequest().getHeader("Cookie")
        assertTrue(cookie != null && cookie.contains("sid=abc123"))
    }

    @Test
    fun `http error is returned when throwOnHttpError is false`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(404).setBody("gone")
                .setHeader("Content-Type", "text/plain"),
        )
        val page = client().fetch(server.url("/x").toString(), throwOnHttpError = false)
        assertEquals(404, page.statusCode)
        assertEquals("gone", page.bodyText)
        assertTrue(page.headers.keys.any { it.equals("Content-Type", ignoreCase = true) })
    }

    @Test
    fun `post sends body with content type`() = runBlocking {
        server.enqueue(MockResponse().setBody("ok"))
        client().fetch(
            server.url("/api").toString(),
            method = "POST",
            body = "q=测试",
            headers = mapOf("Content-Type" to "application/x-www-form-urlencoded"),
        )
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("q=测试", req.body.readUtf8())
    }

    /** 没写 Content-Type 的 JSON body 按 JSON 发（与 Legado 一致），而不是当成表单 */
    @Test
    fun `post json body without content type is sent as json`() = runBlocking {
        server.enqueue(MockResponse().setBody("ok"))
        server.enqueue(MockResponse().setBody("ok"))
        val c = client()
        c.fetch(server.url("/api").toString(), method = "POST", body = "{\"key\":\"剑\"}")
        assertTrue(server.takeRequest().getHeader("Content-Type")!!.startsWith("application/json"))
        // 表单照旧
        c.fetch(server.url("/api").toString(), method = "POST", body = "key=剑&page=1")
        assertTrue(server.takeRequest().getHeader("Content-Type")!!.startsWith("application/x-www-form-urlencoded"))
    }

    @Test
    fun `rate limit spaces out requests`() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setBody("ok")) }
        val c = client()
        val limit = RateLimitRule(intervalMs = 60, burst = 1)
        val start = System.currentTimeMillis()
        repeat(3) { c.fetch(server.url("/").toString(), rateLimit = limit) }
        // burst=1：第 2、3 次各需等待约 60ms
        assertTrue(System.currentTimeMillis() - start >= 100)
    }

    @Test
    fun `final url reflects redirect`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(302)
                .setHeader("Location", server.url("/target").toString())
        )
        server.enqueue(MockResponse().setBody("landed"))
        val page = client().fetch(server.url("/from").toString())
        assertTrue(page.finalUrl.endsWith("/target"))
        assertEquals("landed", page.bodyText)
    }

    /** 前 [times] 次请求在拦截器里直接抛 RST，模拟被对端/中间设备掐断 */
    private fun resettingClient(times: Int, logs: MutableList<Pair<Boolean, String>>, calls: AtomicInteger) =
        SourceHttpClient(
            OkHttpClient.Builder()
                .addInterceptor { chain ->
                    if (calls.incrementAndGet() <= times) throw SocketException("Connection reset")
                    chain.proceed(chain.request())
                }
                .build(),
            retryBaseDelayMs = 1,
            allowPrivateNetwork = true,
            logger = { warn, msg, _ -> synchronized(logs) { logs += warn to msg } },
        )

    @Test
    fun `get reset once is retried and logged`() = runBlocking {
        server.enqueue(MockResponse().setBody("ok"))
        val logs = mutableListOf<Pair<Boolean, String>>()
        val calls = AtomicInteger()
        val page = resettingClient(1, logs, calls).fetch(server.url("/").toString())
        assertEquals("ok", page.bodyText)
        assertEquals(2, calls.get())
        assertTrue(logs.any { it.first && it.second.contains("Connection reset") })
        // 成功那条是 debug 级，带状态码
        assertTrue(logs.any { !it.first && it.second.contains("HTTP 200") })
    }

    @Test
    fun `get reset twice gives up after one retry`() = runBlocking {
        val logs = mutableListOf<Pair<Boolean, String>>()
        val calls = AtomicInteger()
        assertFailsWith<SocketException> {
            resettingClient(5, logs, calls).fetch(server.url("/").toString())
        }
        assertEquals(2, calls.get())
        assertTrue(logs.last().first && logs.last().second.contains("请求失败"))
    }

    @Test
    fun `post reset is not replayed`() = runBlocking {
        val logs = mutableListOf<Pair<Boolean, String>>()
        val calls = AtomicInteger()
        assertFailsWith<SocketException> {
            resettingClient(1, logs, calls).fetch(server.url("/").toString(), method = "POST", body = "a=1")
        }
        assertEquals(1, calls.get())
    }
}
