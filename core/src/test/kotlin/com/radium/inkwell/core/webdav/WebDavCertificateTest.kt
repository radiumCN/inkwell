package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.util.toHex
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WebDavCertificateTest {
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val http = OkHttpClient.Builder().dns { listOf(loopback) }.build()
    private val password = "inkwell-test".toCharArray()
    private val testKeys = KeyStore.getInstance("PKCS12").apply {
        val fixture = WebDavCertificateTest::class.java.getResourceAsStream("/webdav-test-localhost.p12")
        requireNotNull(fixture).use { load(it, password) }
    }
    private val tls = SSLContext.getInstance("TLS").apply {
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        keys.init(testKeys, password)
        init(keys.keyManagers, null, null)
    }

    @Test
    fun `certificate inspection is unauthenticated and confirmed certificate allows WebDAV`() = runTest {
        tlsServer().use { server ->
            val url = server.davUrl()
            assertIs<SSLHandshakeException>(WebDavClient(url, "user", "pass", http).check().exceptionOrNull())
            val pin = inspectWebDavCertificate(url, http)
            val cert = testKeys.getCertificate("webdav-test-localhost")
            assertEquals(MessageDigest.getInstance("SHA-256").digest(cert.encoded).toHex(), pin.sha256)
            assertEquals(0, server.requestCount)

            server.enqueue(MockResponse().setResponseCode(207).setBody("<multistatus/>"))
            WebDavClient(url, "user", "pass", http, pin).check().getOrThrow()
            val request = assertNotNull(server.takeRequest(3, TimeUnit.SECONDS))
            assertEquals("PROPFIND", request.method)
            assertEquals("Basic dXNlcjpwYXNz", request.getHeader("Authorization"))
        }
    }

    @Test
    fun `certificate change stops requests and pin is bound to the HTTPS origin`() = runTest {
        tlsServer().use { server ->
            val url = server.davUrl()
            val pin = inspectWebDavCertificate(url, http)
            assertTrue(pin.matches(server.url("/other").newBuilder().host("localhost").toString()))
            assertFalse(pin.matches(url.replace("https://", "http://")))
            assertFalse(pin.matches("https://localhost:1/dav"))
            assertFalse(pin.matches(url.replace("localhost", "127.0.0.1")))
            val error = WebDavClient(url, "user", "pass", http, pin.copy(sha256 = "0".repeat(64)))
                .check().exceptionOrNull()
            assertIs<SSLHandshakeException>(error)
            assertTrue(generateSequence(error.cause) { it.cause }.any { it is WebDavCertificateChanged })
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `matching certificate fingerprint does not bypass hostname verification`() = runTest {
        tlsServer().use { server ->
            val url = server.url("/dav").newBuilder().host("127.0.0.1").toString()
            val pin = inspectWebDavCertificate(url, http)
            val error = WebDavClient(url, "user", "pass", http, pin).check().exceptionOrNull()
            assertIs<SSLPeerUnverifiedException>(error)
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `certificate trust follows same origin redirects but cannot travel to another port`() = runTest {
        tlsServer().use { server ->
            tlsServer().use { other ->
                val url = server.davUrl()
                val client = WebDavClient(url, "user", "pass", http, inspectWebDavCertificate(url, http))
                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/file"))
                server.enqueue(MockResponse().setBody("backup"))
                assertEquals("backup", client.getSnapshot("backup")?.bytes?.decodeToString())

                server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", other.davUrl()))
                assertFailsWith<IOException> { client.getSnapshot("backup") }
                assertEquals(0, other.requestCount)
            }
        }
    }

    private fun tlsServer() = MockWebServer().apply {
        useHttps(tls.socketFactory, false)
        start(loopback, 0)
    }

    private fun MockWebServer.davUrl() = url("/dav").newBuilder().host("localhost").toString()
}
