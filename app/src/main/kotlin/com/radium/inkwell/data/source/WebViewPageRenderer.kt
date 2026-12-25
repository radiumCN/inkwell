package com.radium.inkwell.data.source

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import androidx.webkit.CustomHeader
import androidx.webkit.Profile
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.core.net.toUri
import com.radium.inkwell.core.source.FetchedPage
import com.radium.inkwell.core.source.PageRenderer
import com.radium.inkwell.core.source.sourceOrigin
import com.radium.inkwell.core.source.isPrivateNetworkHost
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONTokener

/**
 * 用 WebView 执行页面 JS 后再取 HTML。
 *
 * WebView 只能在主线程上操作，且一个实例同时只能加载一个页面，故全局串行化（Mutex）。
 * 这也是引擎不在搜索阶段回退到渲染的原因：并发扇出会在这里排成长队。
 */
class WebViewPageRenderer internal constructor(
    private val context: Context,
    /** 单页渲染总超时；含加载与 JS 执行 */
    private val timeoutMs: Long = 25_000,
    private val sessions: SourceLoginSessions? = null,
) : PageRenderer {

    private val mutex = Mutex()

    override suspend fun render(
        url: String,
        headers: Map<String, String>,
        userAgent: String?,
    ): FetchedPage? = renderWithProfile(url, headers, userAgent, null, emptyMap())

    override suspend fun renderForSource(
        sessionId: String?,
        url: String,
        headers: Map<String, String>,
        userAgent: String?,
        credentialHeaders: Map<String, String>,
    ): FetchedPage? {
        // A session without WebView profiles would fall back to the global
        // CookieManager and could mix cookies between sources. Use the static
        // renderer's safe fallback instead of loading a shared WebView.
        if (!canRenderWithSession(sessionId, WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))) return null
        val target = url.sourceLoginHttpUrl()
        if (credentialHeaders.isNotEmpty() && (target == null || sessionId == null)) return null
        val profile = if (sessionId != null && target != null &&
            (credentialHeaders.isNotEmpty() || sessions?.hasWebLogin(sessionId, target) == true)
        ) loginProfileName(sessionId) else null
        return renderWithProfile(url, headers, userAgent, profile, credentialHeaders)
    }

    private suspend fun renderWithProfile(
        url: String,
        headers: Map<String, String>,
        userAgent: String?,
        profile: String?,
        credentialHeaders: Map<String, String>,
    ): FetchedPage? {
        // 书源给的地址先过一道内网判定（要解析 DNS，不能在主线程）。拦下来就返回 null：
        // 引擎退回静态抓取，那条路上的 OkHttp 会以「拒绝访问内网地址」报出来
        val host = url.toUri().host ?: return null
        if (withContext(Dispatchers.IO) { isPrivateNetworkHost(host) }) return null
        return renderLocked(url, headers, userAgent, profile, credentialHeaders)
    }

    private suspend fun renderLocked(
        url: String,
        headers: Map<String, String>,
        userAgent: String?,
        profile: String?,
        credentialHeaders: Map<String, String>,
    ): FetchedPage? = mutex.withLock {
        withContext(Dispatchers.Main) {
            if (credentialHeaders.isNotEmpty() &&
                (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) ||
                    !WebViewFeature.isFeatureSupported(WebViewFeature.CUSTOM_REQUEST_HEADERS))
            ) return@withContext null
            var view: WebView? = null
            var configuredProfile: Profile? = null
            val registered = mutableListOf<CustomHeader>()
            try {
                withTimeout(timeoutMs) {
                    val wv = createWebView(userAgent, profile)
                    view = wv
                    if (credentialHeaders.isNotEmpty()) {
                        val origin = requireNotNull(url.sourceLoginHttpUrl()).sourceOrigin().toString().removeSuffix("/")
                        val current = WebViewCompat.getProfile(wv)
                        configuredProfile = current
                        credentialHeaders.forEach { (name, value) ->
                            val header = CustomHeader(name, value, setOf(origin))
                            current.addCustomHeader(header)
                            registered += header
                        }
                    }
                    // 加载完成后还要轮询 DOM；进程退出时一并取消这两段等待。
                    val renderJob = coroutineContext.job
                    loadPage(wv, url, headers) { renderJob.cancel(RendererGone()) }
                    val html = awaitSettledHtml(wv)
                    FetchedPage(
                        finalUrl = wv.url ?: url,
                        statusCode = 200, // WebView 不暴露状态码；加载失败already走 null 分支
                        bodyText = html,
                        detectedCharset = "utf-8",
                    )
                }
            } catch (e: TimeoutCancellationException) {
                null // 超时 → 调用方沿用静态抓取的结果
            } catch (_: RendererGone) {
                null
            } catch (e: RenderFailed) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } finally {
                view?.destroy()
                configuredProfile?.let { current ->
                    registered.forEach { current.clearCustomHeader(it.name, it.value) }
                }
            }
        }
    }

    private class RendererGone : CancellationException(WEB_RENDERER_ERROR)

    private class RenderFailed(message: String) : Exception(message)

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(userAgent: String?, profile: String?): WebView = WebView(context).apply {
        if (profile != null && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            WebViewCompat.setProfile(this, profile)
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        // 正文只需要 DOM，图片按书源规则里的 URL 另行下载，这里不必真的拉图
        settings.loadsImagesAutomatically = false
        settings.blockNetworkImage = true
        // 第三方页面不该摸到本机文件和其它应用的 content://（allowContentAccess 默认是开的）
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        userAgent?.takeIf { it.isNotBlank() }?.let { settings.userAgentString = it }
    }

    /** 加载页面，等 onPageFinished；主文档加载失败直接放弃 */
    private suspend fun loadPage(
        wv: WebView,
        url: String,
        headers: Map<String, String>,
        onRendererGone: (WebView) -> Unit,
    ) = suspendCancellableCoroutine { cont ->
        wv.webViewClient = object : GuardedWebViewClient(onRendererGone) {
            override fun onPageFinished(view: WebView, finishedUrl: String) {
                if (cont.isActive) cont.resume(Unit)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                // 只有主文档失败才算失败：子资源（图片/统计脚本）报错很常见，忽略
                if (request.isForMainFrame && cont.isActive) {
                    cont.cancel(RenderFailed("加载失败: ${error.description}"))
                }
            }
        }
        // Referer 等源级头随首次请求带上；WebView 不会把它们带到后续 XHR，够用
        wv.loadUrl(url, headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) })
    }

    /**
     * onPageFinished 只代表主文档就绪，正文往往还在 XHR 途中。
     * 轮询 DOM，直到页面连续两次不再变化（视为渲染稳定）或超时。
     *
     * 轮询只取一个**签名**（长度 + 整串哈希，在页面里算好），稳定了再取一次全文。从前每 350ms 把整页
     * outerHTML（几百 KB）经 JSON 字面量传回来，在主线程上 JSONTokener 解一遍、再整串比较，最多 24 次 ——
     * 阅读页翻到要渲染的章节时，翻页动画正好跟它抢主线程。只比长度又不够：定长的占位（补齐的「加载中…」、
     * 倒计时）换成正文前长度可能不变，会被当成已经渲染完。哈希在渲染进程里算，几十万字符一遍是几毫秒。
     */
    private suspend fun awaitSettledHtml(wv: WebView): String {
        var last = ""
        var stable = 0
        repeat(MAX_POLLS) {
            delay(POLL_INTERVAL_MS)
            val signature = readHtmlSignature(wv)
            if (signature.isNotEmpty() && !signature.startsWith("0:") && signature == last) {
                if (++stable >= 2) return readHtml(wv).ifEmpty { throw RenderFailed("渲染后页面为空") }
            } else {
                stable = 0
                last = signature
            }
        }
        return readHtml(wv).ifEmpty { throw RenderFailed("渲染后页面为空") }
    }

    /** 「长度:哈希」；evaluateJavascript 回传的是 JSON 字面量（带引号的短串），解开即可 */
    private suspend fun readHtmlSignature(wv: WebView): String = suspendCancellableCoroutine { cont ->
        wv.evaluateJavascript(SIGNATURE_JS) { value ->
            val signature = runCatching { JSONTokener(value).nextValue() as? String }.getOrNull().orEmpty()
            if (cont.isActive) cont.resume(signature)
        }
    }

    private suspend fun readHtml(wv: WebView): String {
        val literal = suspendCancellableCoroutine<String?> { cont ->
            wv.evaluateJavascript("document.documentElement.outerHTML") { value ->
                if (cont.isActive) cont.resume(value)
            }
        }
        // evaluateJavascript 回传的是 JSON 字面量，需解成原始字符串。几百 KB 的串，解码放到后台
        return withContext(Dispatchers.Default) {
            runCatching { JSONTokener(literal).nextValue() as? String }.getOrNull().orEmpty()
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 350L
        /** 页面签名：长度 + 整串的 31 进制滚动哈希（|0 截成 32 位整数） */
        const val SIGNATURE_JS = "(function(){var s=document.documentElement.outerHTML,h=0;" +
            "for(var i=0;i<s.length;i++){h=(h*31+s.charCodeAt(i))|0}return s.length+':'+h})()"
        const val MAX_POLLS = 24 // 与 timeoutMs 共同兜底；连续两次稳定就提前返回
    }
}

/** A session-bearing page must never fall back to the global WebView cookie jar. */
internal fun canRenderWithSession(sessionId: String?, multiProfileSupported: Boolean): Boolean =
    sessionId == null || multiProfileSupported
