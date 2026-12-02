package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.util.awaitResponse
import com.radium.inkwell.core.util.toHex
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.X509TrustManager

data class WebDavCertificatePin(val origin: String, val sha256: String) {
    fun matches(url: String): Boolean = url.trim().toHttpUrlOrNull()?.httpsOrigin() == origin
}

/** 只取叶证书的指纹。握手在信任检查处停止，探测请求不会发出。 */
suspend fun inspectWebDavCertificate(url: String, http: OkHttpClient): WebDavCertificatePin {
    val endpoint = requireNotNull(url.trim().toHttpUrlOrNull()) { "请输入有效的 HTTPS 服务器地址" }
    val origin = requireNotNull(endpoint.httpsOrigin()) { "请填写不含账号和密码的 HTTPS 服务器地址" }
    val observed = AtomicReference<WebDavCertificatePin>()
    val trust = WebDavTrustManager { certificate ->
        certificate.checkValidity()
        observed.set(WebDavCertificatePin(origin, certificate.sha256()))
        throw CertificateException("WebDAV certificate inspection")
    }
    val probe = http.newBuilder()
        .callTimeout(Duration.ofSeconds(15))
        .cache(null)
        .followRedirects(false)
        .useWebDavTrust(trust)
        .build()
    try {
        probe.newCall(Request.Builder().url(endpoint).head().build()).awaitResponse().use {
            throw IOException("未能读取服务器证书")
        }
    } catch (e: SSLHandshakeException) {
        return observed.get() ?: throw e
    }
}

internal fun OkHttpClient.Builder.useWebDavCertificate(
    baseUrl: String,
    pin: WebDavCertificatePin,
): OkHttpClient.Builder {
    require(pin.matches(baseUrl)) { "受信任的证书与当前 WebDAV 地址不匹配" }
    val trust = WebDavTrustManager { certificate ->
        if (certificate.sha256() != pin.sha256) throw WebDavCertificateChanged()
        certificate.checkValidity()
    }
    return useWebDavTrust(trust)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            if (chain.request().url.httpsOrigin() != pin.origin) {
                throw IOException("WebDAV 服务器跳转到了其他地址，请填写最终的 HTTPS 地址")
            }
            chain.proceed(chain.request())
        }
}

class WebDavCertificateChanged : CertificateException("WebDAV 服务器证书已变更，请核对新证书后重新测试并保存")

private fun HttpUrl.httpsOrigin(): String? =
    takeIf { isHttps && username.isEmpty() && password.isEmpty() }
        ?.let { "https://${if (':' in host) "[$host]" else host}:$port" }

private fun X509Certificate.sha256(): String = MessageDigest.getInstance("SHA-256").digest(encoded).toHex()

private fun OkHttpClient.Builder.useWebDavTrust(trust: X509TrustManager): OkHttpClient.Builder {
    val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
    return sslSocketFactory(tls.socketFactory, trust)
}

private class WebDavTrustManager(private val verify: (X509Certificate) -> Unit) : X509TrustManager {
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) =
        verify(chain.firstOrNull() ?: throw CertificateException("Missing WebDAV server certificate"))

    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) {
        throw CertificateException("Unexpected client certificate")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
