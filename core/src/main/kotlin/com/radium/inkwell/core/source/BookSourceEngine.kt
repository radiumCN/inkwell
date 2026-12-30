package com.radium.inkwell.core.source

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.parser.html.HtmlToElements
import com.radium.inkwell.core.source.js.StrResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.TimeSource

/** 书源业务错误（规则未配置/规则不匹配等） */
open class SourceException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 区分正文提取为空和其他规则错误，不依赖含有章节地址的异常文案。 */
class EmptyChapterException(chapterUrl: String) : SourceException("正文规则未匹配到内容: $chapterUrl")

enum class PurifyStage { FETCH, RENDER }

/** step 从 1 开始，只计算实际编译成功、参与本章净化的规则。 */
data class PurifyDeletion(val step: Int, val origin: PurifyRuleOrigin?, val before: Long, val after: Long)

/** 原文仅供用户主动查看。不能把被过滤的广告或提示页作为成功结果写入缓存。 */
class ChapterPurifiedException(
    val original: RemoteChapterContent,
    val stage: PurifyStage,
    val ruleCount: Int,
    val firstDeletion: PurifyDeletion?,
    val lastDeletion: PurifyDeletion?,
) : SourceException("通用净化规则移除了本章全部文字")

// ---- 结果模型 ----

/** 可序列化：预览页需要整条带过去，详情页解析不出的字段（书名/作者/封面）由它回落 */
@kotlinx.serialization.Serializable
data class SearchResult(
    val title: String,
    val bookUrl: String,
    val author: String? = null,
    val coverUrl: String? = null,
    val intro: String? = null,
    val latestChapter: String? = null,
    /** 字数原文（「12万字」之类）；多数书源有，没有则为 null */
    val wordCount: String? = null,
    /**
     * 分类/状态原文。Legado 搜索规则没有独立「更新时间」字段，
     * 不少源会把日期写进 kind（如「连载 · 2024-01-15」），排序「更新日期」就靠从这里抠。
     */
    val kind: String? = null,
    val sourceId: String,
    /** 书源名称。只有 id（其实是书源网址）的话，换源列表里满屏都是域名，没人认得出哪个是哪个 */
    val sourceName: String = "",
    /**
     * 搜索这一步 `java.put` / `@put` 存下的变量（Legado 的 searchBook.variable）：进详情时经
     * [BookSourceEngine.getDetail] 的 `variables` 交回去，之后随书存、目录正文都读得到。
     * 接口源常在搜索地址的脚本里把签名用的请求头 put 下来，详情、目录地址再 `java.get` 拼上 ——
     * 不交回去，后面每一步都少了请求头（七猫的接口源就是这样 401 的）。
     */
    val variables: Map<String, String> = emptyMap(),
    val updateTime: String? = null,
)

data class SearchPage(
    val items: List<SearchResult>,
    val hasMore: Boolean,
    val rewrittenKeyword: String? = null,
)

/** 只收集一次搜索中的耗时。尚未进入的阶段为 null。 */
class SearchPageTiming {
    internal enum class Stage { REQUEST_SETUP, FETCH, PARSE }

    private var stage: Stage? = null
    private var started = TimeSource.Monotonic.markNow()
    var requestSetupMs: Long? = null
        private set
    var fetchMs: Long? = null
        private set
    var parseMs: Long? = null
        private set

    internal fun enter(next: Stage?) {
        val elapsed = started.elapsedNow().inWholeMilliseconds
        when (stage) {
            Stage.REQUEST_SETUP -> requestSetupMs = elapsed
            Stage.FETCH -> fetchMs = elapsed
            Stage.PARSE -> parseMs = elapsed
            null -> Unit
        }
        stage = next
        started = TimeSource.Monotonic.markNow()
    }
}

data class RemoteBookDetail(
    val title: String,
    val author: String?,
    val coverUrl: String?,
    val intro: String?,
    val tocUrl: String,
    /**
     * 详情页规则用 `@put` / `java.put` 存下的**书级**变量。Legado 把它们挂在 Book 上，目录、正文规则的
     * `@get:{k}` / `java.get(k)` 都取得到（典型：详情页抠出书号，目录接口地址要拼它）。
     * 调用方随书保存，取目录/正文时经 [BookSourceEngine.getToc] / [BookSourceEngine.getContent] 的
     * `variables` 交回来；不传这条链路就是断的。
     */
    val variables: Map<String, String> = emptyMap(),
    /** 书源允许详情页改书名、作者（[BookInfoRuleSet.canReName]），见 [bookNameAndAuthor] */
    val canReName: Boolean = false,
)

data class RemoteChapter(
    val index: Int,
    val title: String,
    val url: String,
    /**
     * 本章的变量（JSON）：目录规则用 @put/java.put 存下的，含 chapterList 那一级存的目录级变量；
     * 正文规则会用 @get 取。从 `getToc(variables = …)` 传进来、目录阶段没改过的书级变量不在这里重复 ——
     * 它们随书存一份就够了。
     */
    val variable: String = "",
)

/** 正文；图片元素的 resourceId 为绝对 URL */
data class RemoteChapterContent(
    val elements: List<ContentElement>,
    /** 只描述本次抓取的降级，不随正文缓存。 */
    val timedOutPurifier: TimedOutPurifier? = null,
)

enum class TimedOutPurifier { SOURCE, USER }

/** 两种书源共用：只在通用规则删光文字时提供恢复入口，原文仍遵守书源自己的移除和替换规则。 */
internal fun Purifier.applyUserRules(
    sourceElements: List<ContentElement>,
    projectSimplified: ((String) -> Purifier.TextProjection)?,
): List<ContentElement> {
    if (isEmpty) return sourceElements
    return applyChecked(ChapterContent(sourceElements), PurifyStage.FETCH, projectSimplified).elements
}

// ---- 调试插桩 ----

data class FetchTrace(
    val requestUrl: String,
    val method: String,
    val statusCode: Int,
    val finalUrl: String,
    val detectedCharset: String,
    val bodyPreview: String,
)

data class RuleTrace(
    val stage: String,
    val fieldName: String,
    val rule: String,
    val output: String?,
    val error: String? = null,
)

interface RuleTraceCollector {
    fun onFetch(trace: FetchTrace)
    fun onRule(trace: RuleTrace)
}

// ---- 引擎 ----

class BookSourceEngine(
    private val http: SourceHttpClient,
    /**
     * 用户自定义的全局净化规则。取的是**函数**不是列表：引擎是单例，规则随时可改，
     * 拿一份构造期的快照就永远读不到用户新加的规则。入参是当前书源和书名，供按作用范围筛选
     * （阅读的规则常在作用范围里写书名，见 [PurifyScope]）。
     */
    private val globalPurify: (source: BookSourceRule, bookTitle: String) -> List<PurifyRule> = { _, _ -> emptyList() },
    private val trace: RuleTraceCollector? = null,
    scriptRuntime: com.radium.inkwell.core.source.js.ScriptRuntime? = null,
    /** JS 渲染回退；未注入时行为与从前完全一致 */
    private val renderer: PageRenderer? = null,
    private val sessionStore: SourceSessionStore? = null,
    private val projectSimplified: ((String) -> Purifier.TextProjection)? = null,
    private val onLoginRenewal: ((String, String, Long) -> Unit)? = null,
) {

    private val jsHttp = com.radium.inkwell.core.source.js.EngineJsHttp(http)
    private val publicNative = NativeBookSourceRuntime(http, projectSimplified)
    private val evaluator = RuleEvaluator(
        scriptRuntime,
        jsHttp = jsHttp,
        sessionStore = sessionStore,
    )

    /**
     * 已确认需要 JS 渲染的「书源 + 阶段」；后续同一级请求先走渲染器，省掉每次先静态空跑一遍。
     * 按阶段记：正文要渲染的站，目录往往是静态的，不该被连累成每页都等 WebView（见 [withRenderFallback]）。
     */
    private val needsRender = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * 公开入口一律在 IO 线程自我确权。并把当前 Job 绑到 [jsHttp]，好让脚本里的
     * runBlocking 网络在外层协程取消时把 OkHttp Call 掐掉。
     *
     * 绑定走协程上下文元素而不是 set/remove：block 里第一次挂起后恢复到哪根 IO 线程
     * 不由我们定，裸 ThreadLocal 会在换线程后失联（详见 [EngineJsHttp.bindingTo]）。
     */
    private suspend fun <T> engineIo(
        source: BookSourceRule, loginRequest: Boolean = false, block: suspend () -> T,
    ): T =
        withContext(Dispatchers.IO) {
            val sessionId = source.loginSessionId
            // 脚本请求没写 UA 时发的：和页面请求同一个（请求头是脚本的也跑一遍 —— 晋江这类 `java.getWebViewUA()` 要的是手机页，
            // 页面发手机 UA、脚本请求发桌面 UA，站点给两套东西）。第一次脚本请求时才算，不发请求的不白跑请求头脚本
            val scriptUa = lazy(LazyThreadSafetyMode.PUBLICATION) { effectiveUserAgent(source) }
            // 请求头脚本自己也可能发请求（先取 token 再拼头）：那些请求要 UA 时，正在算的就是它。给默认的，
            // 别回头再跑请求头脚本 —— 从前就这样一层套一层，套到栈溢出，退栈时每一层各发一次请求
            val computingUa = java.util.concurrent.atomic.AtomicBoolean()
            val binding = jsHttp.bindingTo(
                job = coroutineContext[Job],
                sourceId = sessionId,
                loginHeaderNames = { evaluator.loginHeaders(source.id, sessionId).keys },
                // 没有登录入口的来源，存下的头页面请求是处处带的（见 sourceRequestHeaders），脚本请求也一样
                allowsLoginOrigin = { url -> sessionId == null || allowsLoginOrigin(source, url, sessionId) },
                // 登录动作里的 ajax 依赖来源的 Origin、Referer 和随 Cookie 变化的请求头。
                // 只给来源自身的同源请求，且与 UA 共用重入保护，避免 header 内的请求递归求值。
                loginDefaults = if (!loginRequest) null else { url ->
                    val origin = source.baseUrl.toHttpUrlOrNull()?.sourceOrigin()
                    if (origin == null || url.toHttpUrlOrNull()?.sourceOrigin() != origin ||
                        !computingUa.compareAndSet(false, true)
                    ) emptyMap() else try {
                        requestHeaders(source, url, emptyMap(), urlContext(source, varsOf(source))).all
                    } finally {
                        computingUa.set(false)
                    }
                },
                userAgent = {
                    when {
                        scriptUa.isInitialized() -> scriptUa.value
                        !computingUa.compareAndSet(false, true) -> source.defaultUserAgent
                        else -> try { scriptUa.value } finally { computingUa.set(false) }
                    }
                },
            )
            withContext(binding) {
                try {
                    block()
                } catch (e: Exception) {
                    // 脚本里的 java.ajax 是同步桥：外层被取消时它只能交回空串，脚本随之「正常」跑完，
                    // 规则抽不到东西 → SourceException("正文规则未匹配到内容")。这一路冒到阅读页，
                    // 「翻页取消了上一次加载」就成了「章节读不出来」，进而误触发自动换源、清缓存 ——
                    // 正是本项目「catch 前先 rethrow 取消」要防的那件事。外层已在取消，就还原成取消。
                    if (e !is CancellationException) currentCoroutineContext().ensureActive()
                    throw e
                }
            }
        }
    suspend fun getLoginForm(
        source: BookSourceRule,
        edits: Map<String, String> = emptyMap(),
        updates: Map<String, String> = emptyMap(),
    ): SourceLoginForm = engineIo(source) {
        evaluator.loginForm(source, urlContext(source, varsOf(source)), edits, updates)
    }

    /**
     * 打开这个来源的登录网页该用的 UA：和抓取发的同一个（来源请求头里写的，脚本写的也跑一遍；没写就是 [BookSourceRule.defaultUserAgent]）。
     * 同阅读的登录页。有的站把会话和 UA 绑在一起：网页里用手机 UA 登进去，抓取时换成桌面 UA，又被当成没登录
     */
    suspend fun userAgentOf(source: BookSourceRule): String = engineIo(source) { effectiveUserAgent(source) }

    /** 来源请求头里写的 UA（脚本写的也跑一遍，跑坏了当没写）；没写就是它的默认 UA */
    private fun effectiveUserAgent(source: BookSourceRule): String =
        runCatching { baseSourceHeaders(source, jsContextOf(source)).userAgent() }
            .getOrElse { if (it is CancellationException) throw it else null }
            ?: source.defaultUserAgent

    /** 直接打开的网页被取消时返回 false，表单保留原来的线路。 */
    suspend fun submitLogin(
        source: BookSourceRule,
        values: Map<String, String>,
        action: String? = null,
        interaction: SourceLoginInteraction? = null,
        changedOption: String? = null,
        longClick: Boolean = false,
    ): Boolean = engineIo(source, loginRequest = true) {
        // 不加锁：网页登录是等人操作，可能几分钟，锁着的话这个来源的抓取全排在后面。登录本身的串行在 runLogin 里
        val context = urlContext(source, varsOf(source))
        val url = action?.toHttpUrlOrNull()
        if (url != null && interaction != null) {
            if (interaction.openBrowser(url.toString(), source.name) == null) return@engineIo false
            if (changedOption != null) {
                evaluator.runLogin(source, context, values, null, interaction, changedOption)
            }
        } else {
            evaluator.runLogin(source, context, values, action, interaction, changedOption, longClick)
        }
        invalidateLoginPages(source)
        true
    }

    fun invalidateLoginPages(source: BookSourceRule) {
        synchronized(recentPages) { recentPages.keys.removeAll { it.sourceId == source.id } }
    }

    private val searchConnectionWarmed = AtomicBoolean()

    suspend fun warmSearchConnection(source: BookSourceRule) = withContext(Dispatchers.IO) {
        if (source.rateLimit != null || source.search == null || searchConnectionWarmed.get()) return@withContext
        val origin = source.loginSessionId?.let { sessionStore?.read(it, SourceSessionKey.SEARCH_ORIGIN) }
            ?.toHttpUrlOrNull() ?: return@withContext
        if (searchConnectionWarmed.compareAndSet(false, true)) http.warmSearchConnection(origin)
    }

    suspend fun search(
        source: BookSourceRule,
        keyword: String,
        page: Int = 1,
        timing: SearchPageTiming? = null,
        rememberOrigin: Boolean = false,
    ): SearchPage {
        timing?.enter(SearchPageTiming.Stage.REQUEST_SETUP)
        return try {
            engineIo(source) {
                if (source.publicNative != null) return@engineIo publicNative.search(source, keyword, page)
                val searchUrl = source.searchUrl?.takeIf { it.isNotBlank() }
                    ?: throw SourceException("来源「${source.name}」未配置搜索规则")
                val rule = source.ruleSearch ?: throw SourceException("来源「${source.name}」未配置搜索规则")
                val vars = varsOf(source, "key" to keyword, "keyword" to keyword, "page" to page.toString())
                // 地址脚本和列表规则共用变量表，列表可以读取搜索地址里用 java.put 存下的值。
                val js = jsContextOf(source)
                var rewrittenKeyword: String? = null
                val response = fetchByRequest(
                    source, searchUrl, vars, "search", js, timing,
                    onKey = { key -> if (key != keyword && key.isNotBlank()) rewrittenKeyword = key },
                )
                timing?.enter(SearchPageTiming.Stage.PARSE)
                val result = parseListPage(
                    source, "search", response, vars, rule.bookList.orEmpty(), listFieldMap(rule), nextPageRule = null,
                    pageable = pageable(searchUrl), js = js, searchKeyword = rewrittenKeyword ?: keyword,
                )
                if (rememberOrigin && result.items.isNotEmpty()) rememberSearchOrigin(source, response.page)
                rewrittenKeyword?.let { result.copy(rewrittenKeyword = it) } ?: result
            }
        } finally {
            timing?.enter(null)
        }
    }

    private fun rememberSearchOrigin(source: BookSourceRule, page: FetchedPage) {
        if (source.rateLimit != null) return
        val store = sessionStore ?: return
        val id = source.loginSessionId ?: return
        val url = page.finalUrl.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: return
        searchConnectionWarmed.set(true)
        try {
            store.write(id, SourceSessionKey.SEARCH_ORIGIN, url.sourceOrigin().toString())
        } catch (_: Exception) {
            // 提示可丢弃。缓存写入失败时仍交付本次结果。
        }
    }

    /**
     * 按书源的 searchUrl 抓搜索结果页、不解析。「新建书源」要在结果页上认列表：认的必须是**引擎**
     * 发出去的那个请求拿回来的页面（方法、body、编码、请求头都照 searchUrl 的选项走），
     * 拿 WebView 里看到的页面去认，规则可能套不上引擎抓到的静态页。只要求有 searchUrl，不要求有 ruleSearch。
     */
    suspend fun fetchSearchPage(source: BookSourceRule, keyword: String, page: Int = 1): FetchedPage =
        engineIo(source) {
            val searchUrl = source.searchUrl?.takeIf { it.isNotBlank() }
                ?: throw SourceException("来源「${source.name}」未配置搜索地址")
            val vars = varsOf(source, "key" to keyword, "keyword" to keyword, "page" to page.toString())
            fetchByRequest(source, searchUrl, vars, "search").page
        }

    /**
     * 地址模板里有 page 变量才谈得上翻页 —— 没有它，请求「第 2 页」拿回来的还是第 1 页。
     * Legado 的搜索/发现没有独立的 nextPage 规则，全靠 searchUrl/exploreUrl 里的 {{page}} 重发请求。
     */
    private fun pageable(vararg templates: String?): Boolean =
        templates.any { it != null && PAGE_VAR.containsMatchIn(it) }

    suspend fun explore(source: BookSourceRule, exploreIndex: Int, page: Int = 1): SearchPage =
        engineIo(source) {
            if (source.publicNative != null) return@engineIo publicNative.explore(source, exploreIndex, page)
            val item = source.explore.getOrNull(exploreIndex)
                ?: throw SourceException("来源「${source.name}」发现页下标越界: $exploreIndex")
            val rule = source.exploreRules
                ?: throw SourceException("来源「${source.name}」未配置发现规则")
            val vars = varsOf(source, "key" to "", "keyword" to "", "page" to page.toString())
            val js = jsContextOf(source)
            val response = fetchByRequest(source, item.url, vars, "explore", js)
            parseListPage(
                source, "explore", response, vars, rule.bookList.orEmpty(), listFieldMap(rule), nextPageRule = null,
                pageable = pageable(item.url), js = js,
            )
        }

    /** 搜索/发现列表项的字段规则 → 引擎内部字段名 */
    private fun listFieldMap(r: SearchRuleSet): Map<String, String> = buildMap {
        r.name?.let { put("title", it) }
        r.bookUrl?.let { put("bookUrl", it) }
        r.author?.let { put("author", it) }
        r.coverUrl?.let { put("coverUrl", it) }
        r.intro?.let { put("intro", it) }
        r.lastChapter?.let { put("latestChapter", it) }
        r.wordCount?.let { put("wordCount", it) }
        r.kind?.let { put("kind", it) }
        r.updateTime?.let { put("updateTime", it) }
    }

    /**
     * @param variables 搜索结果带来的变量（[SearchResult.variables]）。详情规则的 `java.get` 先能读到它们，
     *   返回的 [RemoteBookDetail.variables] 里也含着，随书存下（Legado：book.variable 取自 searchBook.variable）
     */
    suspend fun getDetail(
        source: BookSourceRule,
        bookUrl: String,
        variables: Map<String, String> = emptyMap(),
    ): RemoteBookDetail =
        engineIo(source) {
            if (source.publicNative != null) return@engineIo publicNative.detail(source, bookUrl).detail
            val url = resolveUrl(source.relativeBaseUrl, bookUrl)
            // 详情页解析不出来也不判死：书名/作者在搜索结果里早就拿到了，详情页只是「有就覆盖」。
            // 真正决定这本书能不能读的是目录 —— 让下一步去报错，那才是有信息量的错误。
            // Legado 里 ruleBookInfo 可缺省（详情页即目录页），缺省时直接用详情页地址当目录地址。
            withRenderFallback(source, "detail") { render -> parseDetail(source, url, render, variables) }
                ?: RemoteBookDetail(
                    title = "", author = null, coverUrl = null, intro = null, tocUrl = url, variables = variables,
                )
        }

    /** 原生详情和目录使用同一默认请求时，共用该次响应。 */
    suspend fun getNativeDetailAndToc(
        source: BookSourceRule,
        bookUrl: String,
        onDetailFetched: () -> Unit = {},
        tocLimits: SourceTocLimits? = null,
    ): Pair<RemoteBookDetail, List<RemoteChapter>> {
        val detail = engineIo(source) { publicNative.detail(source, bookUrl) }
        onDetailFetched()
        return detail.detail to engineIo(source) { publicNative.tocForDetail(source, bookUrl, detail, tocLimits) }
    }

    private suspend fun parseDetail(
        source: BookSourceRule,
        url: String,
        render: Boolean,
        variables: Map<String, String>,
    ): RemoteBookDetail? {
        val info = source.ruleBookInfo
        if (info == null) {
            // 无详情规则：详情页即目录页，不抓取，直接把地址透传给目录阶段（搜索带来的变量照样往下交）
            return RemoteBookDetail(
                title = "", author = null, coverUrl = null, intro = null, tocUrl = url, variables = variables,
            )
        }
        val fetched = fetchPage(source, url, "detail", render)
        val scriptBookUrl = if (splitUrlOptions(url)?.second?.inkwellSearch != null) fetched.finalUrl else url
        val js = jsContextOf(source, bookUrl = scriptBookUrl)
        js.scriptVars.putAll(variables)
        return parseDetailFields(info, url, fetched, pageContext(source, fetched, varsOf(source), js))
    }

    private fun parseDetailFields(
        info: BookInfoRuleSet,
        url: String,
        fetched: FetchedPage,
        pageCtx: EvalContext,
        requireTitle: Boolean = false,
    ): RemoteBookDetail? {
        val js = pageCtx.js
        // Legado 先跑 init，再在它**选中的那块内容**上求后面的字段（setContent(getElement(init))）。
        // 常见两种写法：@put:{n,a,k} 存变量给后面 @get:{n}；`$.data` / `class.info` 切换求值内容。
        // 从前只为副作用跑一遍，后一种的 `"init":"$.data"` 配 `"name":"$.book_name"` 会全部取空，
        // 目录地址回落成 bookUrl，最后报「目录规则未匹配到章节」—— 书打不开。
        val ctx = info.init?.takeIf { it.isNotBlank() }
            ?.let { initContentOf(it, pageCtx) }
            ?: pageCtx
        val title = evalField("detail", "title", info.name, ctx)
        if (requireTitle && title.isNullOrBlank()) return null
        val author = evalField("detail", "author", info.author, ctx)
        js.book.name = title.orEmpty()
        js.book.author = author.orEmpty()
        val cover = evalUrlField("detail", "coverUrl", info.coverUrl, ctx)
        val intro = evalField("detail", "intro", info.intro, ctx)
        js.book.coverUrl = cover.orEmpty()
        js.book.intro = intro.orEmpty()
        val tocRule = evalUrlField("detail", "tocUrl", info.tocUrl, ctx)?.takeIf { it.isNotBlank() }

        // 一个字段都没匹配上 → 这一页大概率是 JS 渲染的，返回 null 交给渲染兜底重试。
        //
        // 判据不能是「书名没匹配到」。书名在搜索结果里早就拿到了，详情页的书名规则
        // 只是「有就覆盖」—— Legado 从不因此判错。我们从前拿它当「页面没解析出来」的信号，
        // 于是站点改版、或书名规则只对 PC 版页面有效这类小事，都会让整个书源被判死。
        // 校验里那一大片「详情页未匹配到书名」就是这么来的，而它们在阅读 APP 里好好的。
        val nothingMatched = title.isNullOrBlank() && author.isNullOrBlank() &&
            cover.isNullOrBlank() && intro.isNullOrBlank() && tocRule == null
        val anyRuleConfigured = listOf(info.name, info.author, info.coverUrl, info.intro, info.tocUrl)
            .any { !it.isNullOrBlank() }
        if (nothingMatched && anyRuleConfigured) return null

        // 缺省：详情页即目录页。书的地址带着请求选项（`,{"method":"POST",…}`）的照原样用：
        // 跳转后的 finalUrl 把选项丢了，接口源的目录变成一次不带参数的 GET（画涯爱子：详情规则是空的，目录一章都没有）
        val resolvedToc = tocRule?.let { resolveUrl(fetched.finalUrl, it) }
        val urlOptions = splitUrlOptions(url)?.second
        val tocUrl = resolvedToc?.takeUnless { urlOptions?.inkwellSearch != null && it == fetched.finalUrl }
            ?: url.takeIf { urlOptions != null }
            ?: fetched.finalUrl
        return RemoteBookDetail(
            title = title.orEmpty(), // 可能为空 → 调用方回落到搜索结果的书名
            author = author,
            coverUrl = cover?.let { resolveUrl(fetched.finalUrl, it) },
            intro = intro,
            tocUrl = tocUrl,
            // init 的 @put、各字段脚本里的 java.put 都写在这张表上（init 切换内容时 js 是同一个）
            variables = js.scriptVars.toMap(),
            canReName = !info.canReName.isNullOrBlank(),
        )
    }

    /**
     * @param variables 书级变量（[RemoteBookDetail.variables]）。目录规则的 `@get:{k}` / `java.get(k)`
     * 先查它；chapterList 那一级 java.put 的值也写进同一张表、跨目录分页保留。
     */
    suspend fun getToc(
        source: BookSourceRule,
        tocUrl: String,
        bookUrl: String = "",
        bookTitle: String = "",
        bookAuthor: String = "",
        variables: Map<String, String> = emptyMap(),
        tocLimits: SourceTocLimits? = null,
    ): List<RemoteChapter> =
        engineIo(source) {
            if (source.publicNative != null) return@engineIo publicNative.toc(source, tocUrl, bookUrl, limits = tocLimits)
            val limits = tocLimits ?: SourceTocLimits(MAX_TOC_PAGES, Int.MAX_VALUE, TOC_CONCURRENCY)
            val rule = source.ruleToc ?: throw SourceException("来源「${source.name}」未配置目录规则")
            // 有书名、全都没地址的目录（见 collectToc）静态、渲染两回都是这样才用：链接是脚本填进去的站，渲染后才有地址
            var unlinked: List<RemoteChapter>? = null
            withRenderFallback(source, "toc") { render ->
                collectToc(source, rule, tocUrl, render, bookUrl, bookTitle, bookAuthor, variables, limits) { unlinked = unlinked ?: it }
            } ?: unlinked ?: throw SourceException("目录规则未匹配到章节: $tocUrl")
        }

    private suspend fun collectToc(
        source: BookSourceRule,
        rule: TocRuleSet,
        tocUrl: String,
        render: Boolean,
        bookUrl: String,
        bookTitle: String,
        bookAuthor: String,
        variables: Map<String, String>,
        limits: SourceTocLimits,
        onUnlinked: (List<RemoteChapter>) -> Unit,
    ): List<RemoteChapter>? {
        // Legado：chapterList 前导 `-` 表示整体倒序；`+` 是写明「正序」，同样去掉（Legado 先认 `-` 再认 `+`）。
        // 从前只认 `-`：`+@js:…` 整条当规则求值，一个节点都没有 —— 蓝海搜书、雁北堂这一类目录全空
        val listRaw = rule.chapterList.orEmpty().trim()
        val reverse = listRaw.startsWith("-")
        val listRule = tocListExpression(listRaw)
        val collected = mutableListOf<Triple<String, String, String>>()
        // 有书名、没取到地址的目录项（地址记成那一页本身），只在整份目录一个带地址的都没有时才用，见 collectTocPage
        val urlless = mutableListOf<Triple<String, String, String>>()
        val seenChap = HashSet<String>()
        val pending = ArrayDeque<String>()
        resolveUrl(source.relativeBaseUrl, tocUrl).takeIf { it.isNotBlank() }?.let { pending.add(it) }
        val visited = HashSet<String>()
        var pages = 0
        // 目录级变量表：书级变量打底，chapterList / nextTocUrl 上的 java.put、@put 也写在这里。
        // 整个目录阶段一张、跨分页保留 —— Legado 把这一级的变量存在 Book 上，翻到第二页照样取得到。
        val tocVars = java.util.concurrent.ConcurrentHashMap(variables)
        // nextTocUrl 在 Legado 里可以一次吐出全部页码（.pages a@href / option@value / JS 数组）。
        // 从前只取第一个：第一个常是「当前页」，visited 一撞就停，目录只剩第一页。
        //
        // 按「波」抓：每一波把队列里还没访问过的页一次取出，**并发抓、按原顺序解析**。
        // 从前严格一页一页地等：手机站一页 20 章、四十页的目录要二十多秒，预览（15s）、加书架（20s）
        // 的超时稳定撞上，报「书源响应超时」再去试下一个源。只给一个「下一页」的链式分页每波只有一页，
        // 照旧串行；全部页码一次给出的，第二波就是剩下的全部页。解析仍是串行的：目录级变量表
        // （java.put / @put）要按页序写，结果也要按页序拼。限速仍由 http 层按书源的令牌桶管。
        // 要走 WebView 渲染的不并发：WebView 只能在主线程跑，同时开几个只会一起慢。
        val maxPages = limits.maxPages.coerceAtLeast(1)
        val maxChapters = limits.maxChapters.coerceAtLeast(1)
        val maxConcurrency = limits.maxConcurrency.coerceAtLeast(1)
        while (pending.isNotEmpty() && pages < maxPages && collected.size < maxChapters) {
            val wave = ArrayList<String>()
            while (pending.isNotEmpty() && pages + wave.size < maxPages) {
                val url = pending.removeFirst()
                if (visited.add(pageKey(url))) wave += url
            }
            if (wave.isEmpty()) break
            val followUp = pages > 0
            pages += wave.size
            coroutineScope {
                val lanes = Semaphore(if (render || wave.size == 1) 1 else maxConcurrency)
                val fetches = wave.map { url ->
                    async { lanes.withPermit { fetchTocPage(source, url, render, followUp) } }
                }
                for ((url, page) in wave.zip(fetches)) {
                    val fetched = page.await() ?: continue
                    collectTocPage(
                        source, rule, fetched, url, listRule, tocUrl, bookUrl, bookTitle, bookAuthor,
                        tocVars, variables, collected, urlless, seenChap, maxChapters,
                    ) { resolved -> if (pageKey(resolved) !in visited) pending.add(resolved) }
                }
            }
        }
        fun numbered(list: List<Triple<String, String, String>>) =
            (if (reverse) list.asReversed() else list).mapIndexed { i, (title, u, vars) -> RemoteChapter(i, title, u, vars) }
        if (collected.isEmpty()) {
            // 全都没地址：先当没取到，好让 withRenderFallback 换个方式再抓一回；那一回也这样，调用方才用它
            if (urlless.isNotEmpty()) onUnlinked(numbered(urlless.distinctBy { it.second }))
            return null
        }
        return numbered(collected.take(maxChapters))
    }

    /**
     * 目录的一页。第二波起（[followUp]）的页回 404 / 410 算「没有这一页了」：翻页到此为止，已拿到的章节照用。
     * Legado 根本不看状态码（错误页照样解析，解析出 0 章、没有下一页就停），来源作者也就照这个写：
     * 书海阁按「这一页满 100 章就还有下一页」猜页码，正好 200 章的书去要第 3 页，回 404。
     * 从前这一下把整份目录打成失败，书打不开。第一页、别的状态码照旧报错（「目录被拒（HTTP 403）」才说得清）。
     */
    private suspend fun fetchTocPage(source: BookSourceRule, url: String, render: Boolean, followUp: Boolean): FetchedPage? =
        try {
            fetchPage(source, url, "toc", render)
        } catch (e: SourceHttpClient.HttpStatusException) {
            if (followUp && (e.code == 404 || e.code == 410)) null else throw e
        }

    /**
     * 解析目录的一页：章节追加进 [collected]，下一页地址交给 [onNext]。
     *
     * 有书名、地址却取空了的目录项记进 [urlless]，地址就是这一页（[pageUrl]，带着请求选项）：Legado 遇到空地址
     * 用目录页地址顶上（`bookChapter.url = baseUrl`），单章的书（克苏鲁公社：目录页就是正文页、章节地址规则取不到东西）
     * 就是这么读的。我们只在整份目录一个带地址的章节都没有时才用它（[collectToc]）：正常目录里混着几个没链接的
     * 「第一卷」这种分卷行，Legado 会多出一章指向目录页的废章节，我们照旧丢掉。
     */
    private fun collectTocPage(
        source: BookSourceRule,
        rule: TocRuleSet,
        fetched: FetchedPage,
        pageUrl: String,
        listRule: String,
        tocUrl: String,
        bookUrl: String,
        bookTitle: String,
        bookAuthor: String,
        tocVars: java.util.concurrent.ConcurrentHashMap<String, String>,
        variables: Map<String, String>,
        collected: MutableList<Triple<String, String, String>>,
        urlless: MutableList<Triple<String, String, String>>,
        seenChap: MutableSet<String>,
        maxChapters: Int,
        onNext: (String) -> Unit,
    ) {
        val ctx = pageContext(
            source, fetched, varsOf(source),
            jsContextOf(source, bookUrl = bookUrl, tocUrl = tocUrl, bookName = bookTitle, bookAuthor = bookAuthor)
                .copy(scriptVars = tocVars),
        )
        // 同一页的相对章节链接与分页链接共用重定向后的基准地址。全是绝对地址时无需解析。
        val pageBase by lazy(LazyThreadSafetyMode.NONE) { fetched.finalUrl.toHttpUrlOrNull() }
        val items = evalList("toc", listRule, ctx)
        // 只存目录新增或改动的变量，书级变量已经随书保存。
        fun encodeChapterVariables(values: Map<String, String>): String =
            encodeVars(values.filter { (k, v) -> variables[k] != v })

        // 只读项可直接沿用列表节点的上下文，变量差异在同一页只算一次。
        val sharedVariables = if (ctx.nativeRules?.isReadOnly == true) encodeChapterVariables(tocVars) else null
        for (item in items) {
            if (collected.size >= maxChapters) break
            val itemCtx = if (sharedVariables != null) item else {
                // 每章从目录变量表独立起步，@put / java.put 的结果只随当前章节保存。
                item.copy(js = item.js.copy(scriptVars = java.util.concurrent.ConcurrentHashMap(tocVars)))
            }
            val title = evalField("toc", "title", rule.chapterName, itemCtx)
            if (title.isNullOrBlank()) continue
            val chapUrl = evalUrlField("toc", "url", rule.chapterUrl, itemCtx)
                ?.takeIf { it.isNotBlank() }
                ?.let { resolveUrl(it) { pageBase } }
            if (chapUrl != null && !seenChap.add(chapUrl)) continue
            val own = sharedVariables ?: encodeChapterVariables(itemCtx.js.scriptVars)
            if (chapUrl != null) collected += Triple(title, chapUrl, own)
            else if (urlless.size < maxChapters) urlless += Triple(title, pageUrl, own)
        }
        val nexts = rule.nextTocUrl
            ?.let { evalUrlFields("toc", "nextPage", it, ctx) }
            .orEmpty()
        for (n in nexts) {
            val resolved = resolveUrl(n) { pageBase }
            if (isFetchable(resolved)) onNext(resolved)
        }
    }

    /**
     * @param otherChapterUrls 本书其余章节的地址。正文分页会跟着 nextPage 一直翻，而不少站点把
     * 分页按钮也标成「下一章」（如仓库看书网 874007_2.html → 874007_3.html → 874008.html），
     * 一路跟下去会把后面十几章吞进当前章。撞上目录里的其他章节即停。
     */
    /**
     * @param chapterVariable 目录阶段存下的变量（[RemoteChapter.variable]）。正文规则里的
     * `@get:{k}` / `java.get(k)` 要取得到它 —— 不传这条链路就是断的。
     * @param variables 书级变量（[RemoteBookDetail.variables]）；与本章变量同名时本章的优先
     * （Legado 的 get 也是先查章节、再查书）。
     */
    suspend fun getContent(
        source: BookSourceRule,
        chapterUrl: String,
        otherChapterUrls: Set<String> = emptySet(),
        chapterVariable: String = "",
        allowJsRender: Boolean = true,
        chapterTitle: String = "",
        chapterIndex: Int = 0,
        bookUrl: String = "",
        bookTitle: String = "",
        variables: Map<String, String> = emptyMap(),
    ): RemoteChapterContent = engineIo(source) {
        if (source.publicNative != null) {
            return@engineIo publicNative.content(source, chapterUrl, otherChapterUrls, globalPurify(source, bookTitle))
        }
        val rule = source.ruleContent ?: throw SourceException("来源「${source.name}」未配置正文规则")
        // 静态页可能只有被净化掉的广告，渲染后才能拿到正文。让另一种模式照常尝试，
        // 两次都没有可读结果时再区分「通用净化删光了文字」和「正文规则没取到内容」。
        var filtered: ChapterPurifiedException? = null
        suspend fun attempt(render: Boolean) = try {
            collectContent(
                source, rule, chapterUrl, otherChapterUrls, chapterVariable, render,
                chapterTitle, chapterIndex, bookUrl, bookTitle, variables,
            )
        } catch (e: ChapterPurifiedException) {
            filtered = e
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 回退请求本身失败时，保留上一次已经取得的原文供读者选择。
            throw (filtered ?: e)
        }
        val result = if (allowJsRender) withRenderFallback(source, "content", ::attempt) else attempt(false)
        result ?: throw (filtered ?: EmptyChapterException(chapterUrl))
    }

    /**
     * 正文里一张插图的字节（[ContentElement.Image.resourceId] 就是这里的 [imageUrl]）。
     *
     * 带上来源的请求头（UA、Referer、Cookie 这些防盗链要看的）；地址自带 `,{"headers":…}` 的（阅读的写法）照它的来。
     * 来源没写 Referer、图床又拒了的，带上来源站点再取一次 —— 浏览器里看得见的图，是因为浏览器带着网页的来源。
     * 不一上来就带：有的图床反过来，带了别的站就回一张「禁止外链」的占位图（正常返回，没有机会重试）。
     */
    suspend fun getImage(source: BookSourceRule, imageUrl: String): ByteArray = engineIo(source) {
        val split = splitUrlOptions(imageUrl)
        val url = resolveUrl(source.relativeBaseUrl, split?.first ?: imageUrl)
        val headers = requestHeaders(source, url, split?.second?.headers.orEmpty(), urlContext(source, varsOf(source)))
        try {
            http.fetchBytes(url, headers.all, sourceId = source.loginSessionId, credentialHeaders = headers.credentials.keys)
        } catch (e: SourceHttpClient.HttpStatusException) {
            val referer = siteOrigin(source.baseUrl)
            if (referer == null || headers.all.keys.any { it.equals("Referer", ignoreCase = true) }) throw e
            http.fetchBytes(url, headers.all + ("Referer" to referer), sourceId = source.loginSessionId,
                credentialHeaders = headers.credentials.keys)
        }
    }

    /** 变量表 ↔ JSON（随章节一起落库，见 ChapterEntity.variable） */
    private fun encodeVars(vars: Map<String, String>): String = SourceVariables.encode(vars)

    private fun decodeVars(json: String): MutableMap<String, String> =
        java.util.concurrent.ConcurrentHashMap(SourceVariables.decode(json))

    private suspend fun collectContent(
        source: BookSourceRule,
        rule: ContentRuleSet,
        chapterUrl: String,
        otherChapterUrls: Set<String>,
        chapterVariable: String,
        render: Boolean,
        chapterTitle: String,
        chapterIndex: Int,
        bookUrl: String,
        bookTitle: String,
        variables: Map<String, String>,
    ): RemoteChapterContent? {
        // 净化：源级(replaceRegex) 在前、用户的通用规则在后；正则预编译。
        // 源级规则按 Legado 的容错来：一条写坏的正则退回字面替换，而不是让每一章都打不开（见 [Purifier.legado]）
        val sourcePurifier = source.nativeRules?.contentPurifier
            ?: Purifier.legado(parseReplaceRegex(rule.replaceRegex))
        val userPurifier = Purifier.lenient(globalPurify(source, bookTitle))
        val elements = mutableListOf<ContentElement>()
        val firstUrl = resolveUrl(source.relativeBaseUrl, chapterUrl)
        // 用到才建：绝大多数章节只有一页，根本走不到「下一页是不是别的章」那一步。从前每章（含每次预取）
        // 都把整本几千章的地址过一遍 pageKey，pageKey(firstUrl) 还在循环里重算
        val stopAt by lazy(LazyThreadSafetyMode.NONE) {
            val self = pageKey(firstUrl)
            otherChapterUrls.mapNotNullTo(HashSet()) { u -> pageKey(u).takeIf { it != self } }
        }
        var url: String? = firstUrl
        val visited = HashSet<String>()
        var pages = 0
        // 目录阶段存下的变量在这里喂回脚本：正文规则的 @get:{k} / java.get(k) 靠它。
        // 书级变量打底、本章变量覆盖；整章一张表，第一页 java.put 的值翻到下一页还在
        val contentVars = java.util.concurrent.ConcurrentHashMap(variables).apply { putAll(decodeVars(chapterVariable)) }
        while (url != null && pages < MAX_CONTENT_PAGES && visited.add(pageKey(url))) {
            pages++
            var refused: SourceHttpClient.HttpStatusException? = null
            // 章节地址 404 / 410、正文规则又是脚本打头的：照 Legado 把规则跑完（它不看状态码，错误页照样交给规则）。
            // 这种脚本常常不看抓到的页，拿章节号自己签名、自己发请求 —— 茄子免费小说的章节地址只是个 id，
            // 拼到目录接口下面必然 404，正文全靠脚本；从前抓页这一步就抛了，一章都读不了。只看第一页，页面给空。
            // 别的 4xx 不放：403 是被拒、429 是限流，得照原样报出去（换源、退避都看它），不能让脚本的兜底文字顶成正文
            val fetched = try {
                fetchPage(source, url, "content", render)
            } catch (e: SourceHttpClient.HttpStatusException) {
                if (pages > 1 || (e.code != 404 && e.code != 410) || !scriptLed(rule.content)) throw e
                refused = e
                FetchedPage(splitUrlOptions(url)?.first ?: url, e.code, "", "UTF-8")
            }
            val js = jsContextOf(
                source,
                bookUrl = bookUrl,
                bookName = bookTitle,
                chapterUrl = url,
                chapterTitle = chapterTitle,
                chapterIndex = chapterIndex,
            ).copy(scriptVars = contentVars)
            val ctx = pageContext(source, fetched, varsOf(source), js)
            val scriptRequests = jsHttp.requestCount()
            val html = evalField("content", "content", rule.content, ctx)
            // 章节地址本身抓不到：脚本得自己另发过请求、拿到了东西才算正文。没发请求的脚本手里只有一张空页，
            // 吐出来的是它自己的兜底文字（`catch(e){'加载失败'}`），当正文存进缓存就再也换不掉了。
            // 照旧报那个 HTTP 错误（「正文被拒（HTTP 404）」比「正文为空」说得清）
            if (refused != null && (html.isNullOrBlank() || jsHttp.requestCount() == scriptRequests)) throw refused
            if (html != null) {
                val body = Jsoup.parseBodyFragment(asContentHtml(html), fetched.finalUrl).body()
                // 插图照收（相对地址按这一页的地址补全）；阅读页显示不显示是阅读设置的事，见 HtmlToElements
                elements += HtmlToElements(keepImages = true, keepBlocks = false).convert(body)
            }
            val currentPageKey = pageKey(fetched.finalUrl)
            url = evalUrlFields("content", "nextPage", rule.nextContentUrl, ctx)
                .asSequence()
                .map { resolveUrl(fetched.finalUrl, it) }
                .filter(::isFetchable)
                .firstOrNull {
                    // 顶部和底部的导航可能同时命中，先跳过占位、自链与其他章节，再选后续页。
                    val key = pageKey(it)
                    key != currentPageKey && key !in visited && key !in stopAt
                }
        }
        // 超时时只跳过尚未完成的净化，通用规则超时不能把书源已经删掉的广告带回来。
        var sourceElements: List<ContentElement> = elements
        var timeout: TimedOutPurifier? = null
        var sourceFinished = false
        val purified = try {
            sourceElements = sourcePurifier.apply(elements)
            sourceFinished = true
            userPurifier.applyUserRules(sourceElements, projectSimplified)
        } catch (_: PurifyTimeoutException) {
            timeout = if (sourceFinished) TimedOutPurifier.USER else TimedOutPurifier.SOURCE
            sourceElements
        }
        return purified.takeIf { it.isNotEmpty() }?.let { RemoteChapterContent(it, timeout) }
    }

    // ---- JS 渲染回退 ----

    /**
     * 先按已知模式抓一次；解析为空且注入了渲染器时，换另一种模式再试一次。
     * 某一级确认需要渲染就记住（按「书源 + 阶段」），后续同一级先走渲染器，不再每次先静态空跑。
     *
     * 记住的只是「先试哪种」，不是「以后只许渲染」。从前一旦记住就只走渲染器、失败即判空：
     * 站点改版不再需要渲染、或渲染器这次超时，这一级就再也读不出来；而且某一级要渲染，
     * 详情/目录/正文三级就全被拖进 WebView。现在先试的那种对不上规则，就回头用另一种再抓一遍，
     * 并按实际成功的那种更新记录 —— 多一次抓取只发生在本来就要失败的路径上。
     *
     * 只用于 detail/toc/content —— 这三级都是用户点开某一本书触发的，慢一点可以接受。
     * 搜索/发现会向上百个书源并发扇出，其中大量是已死站点，逐个渲染会把整次搜索拖垮。
     */
    private suspend fun <T : Any> withRenderFallback(
        source: BookSourceRule,
        stage: String,
        attempt: suspend (render: Boolean) -> T?,
    ): T? {
        if (renderer == null) return attempt(false)
        val key = "${source.id}\n$stage"
        val known = key in needsRender
        attempt(known)?.let { return it }
        val other = attempt(!known) ?: return null
        if (known) needsRender -= key else needsRender += key
        return other
    }

    /**
     * render=true 时走 JS 渲染；渲染器缺席或渲染失败时静默退回静态抓取。
     *
     * 渲染器只会 GET 一个地址：`,{method/body}` 交给它，POST 与 body 全丢，拿回来的是另一张页面，
     * 规则自然对不上。所以带 POST/body 的请求一律静态抓（选项照常由 [fetchUrl] 解析），
     * 交给渲染器的地址也先剥掉 `,{…}` 后缀 —— 留着它，WebView 打开的就是一个必然 404 的废地址。
     */
    private suspend fun fetchPage(
        source: BookSourceRule,
        url: String,
        stage: String,
        render: Boolean,
    ): FetchedPage {
        val key = recentKey(source, url, render)
        if (stage == "toc" && key != null) takeRecent(key)?.let { return it }
        val page = fetchPageUncached(source, url, stage, render)
        if (stage == "detail" && key != null) {
            keepRecent(key, page)
            // 目录地址缺省取的是详情页的 finalUrl（跳转之后的地址），两个都记上
            recentKey(source, page.finalUrl, render)?.let { keepRecent(it, page) }
        }
        return page
    }

    /**
     * 刚抓过的详情页，短暂留一会儿给紧接着的目录阶段。
     *
     * 「详情页即目录页」（没写 tocUrl，目录地址就是详情页本身）的书源，预览、加书架、换源都是
     * 先 getDetail 再 getToc —— 同一个地址前后脚抓两遍：多一个完整往返、多排一次限速令牌，
     * 第二次还更容易吃 403，而预览 15 秒、加书架 20 秒的超时就那么点预算。
     * 只为接住紧挨着的下一步：**取一次就作废**（之后的追更、刷新目录照常现抓，不会拿到旧页），
     * 条数、存活时间也压得很小，写入时顺手清掉过期的，别让几页响应体一直攥在单例里。只缓存不带 body 的 GET。
     * 调试书源时（[trace]）不走缓存：每次抓取都得出现在调试输出里。
     */
    private data class RecentPageKey(val sourceId: String, val sessionId: String?, val render: Boolean, val url: String)

    private val recentPages = object : LinkedHashMap<RecentPageKey, Pair<Long, FetchedPage>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<RecentPageKey, Pair<Long, FetchedPage>>?): Boolean =
            size > RECENT_PAGES
    }

    private fun recentKey(source: BookSourceRule, url: String, render: Boolean): RecentPageKey? {
        if (trace != null) return null
        val opt = splitUrlOptions(url)?.second
        if (opt != null && (opt.inkwellSearch != null || opt.body != null || !(opt.method ?: "GET").equals("GET", ignoreCase = true))) return null
        return RecentPageKey(source.id, source.loginSessionId, render, pageKey(url))
    }

    private fun keepRecent(key: RecentPageKey, page: FetchedPage) = synchronized(recentPages) {
        val now = System.nanoTime()
        recentPages.values.removeAll { (at, _) -> now - at > RECENT_PAGE_TTL_NS }
        recentPages[key] = now to page
    }

    private fun takeRecent(key: RecentPageKey): FetchedPage? = synchronized(recentPages) {
        val (at, page) = recentPages.remove(key) ?: return null
        // 同一页可能记在两个键下（请求地址与跳转后的 finalUrl），一起作废
        recentPages.values.removeAll { (_, p) -> p === page }
        page.takeIf { System.nanoTime() - at <= RECENT_PAGE_TTL_NS }
    }

    private suspend fun fetchPageUncached(
        source: BookSourceRule,
        url: String,
        stage: String,
        render: Boolean,
    ): FetchedPage = fetchUrl(source, url, stage, render)

    // ---- 内部 ----

    private fun varsOf(source: BookSourceRule, vararg extra: Pair<String, String>): Map<String, String> =
        mapOf("baseUrl" to source.baseUrl, *extra)

    private class ListResponse(val page: FetchedPage, val publicRedirect: Boolean) {
        fun detailUrl(source: BookSourceRule, search: SearchPageRef): String {
            val final = page.finalUrl.toHttpUrlOrNull()
            if (publicRedirect && final != null && final.username.isEmpty() && final.password.isEmpty() &&
                final.query == null && final.fragment == null) return page.finalUrl
            // 这条地址会进书架和备份。只保存用户的搜索输入；脚本产生的地址、头和请求体随会话重新求值。
            val origin = source.baseUrl.toHttpUrlOrNull()?.sourceOrigin() ?: final?.sourceOrigin()
            return (origin?.toString() ?: "https://inkwell.invalid/") + "," +
                VARS_JSON.encodeToString(UrlOptions(inkwellSearch = search))
        }
    }

    private suspend fun fetchByRequest(
        source: BookSourceRule,
        urlTemplate: String,
        vars: Map<String, String>,
        stage: String,
        js: JsContext = jsContextOf(source),
        timing: SearchPageTiming? = null,
        forceRender: Boolean = false,
        onKey: ((String) -> Unit)? = null,
    ): ListResponse {
        // 地址里的 {{}} 同样按 Legado 语义展开（JS 表达式 / 嵌套规则），不只是变量替换
        val urlCtx = urlContext(source, vars, js)
        val keyword = vars["keyword"].orEmpty()

        // 地址整串可能是 JS（<js>…</js> / @js:…），脚本的返回值才是真地址；
        // 而且地址常自带 ,{method/body/charset/headers} —— 拿到最终地址后才谈得上解析。
        val rawUrl = evaluator.evalUrlJs(urlTemplate, urlCtx, onKey) ?: urlTemplate

        // 与 Legado 同序：先展开模板、再解析选项。选项块在展开前常常不是合法 JSON ——
        // `,{"method":"POST","body":{"page":{{page}}}}` 里的 {{page}} 没有引号。从前先拿 JSON 校验去找选项，
        // 找不到就整串当 GET 发出去，`,{…}` 原样留在地址里。所以先按花括号配平在结构上切开（[optionsIndex]），
        // 地址与选项块各自展开：关键词在两边要的转义不一样。
        val optAt = optionsIndex(rawUrl)
        val urlPart = if (optAt >= 0) rawUrl.substring(0, optAt) else rawUrl
        // 选项块里的关键词先换成占位符再展开、解析：原样代入的话，关键词里一个 ' 或 " 就能把 JSON 弄坏。
        // 解析不出来（展开出的值把 JSON 弄坏了）就当没有选项 —— 无论如何不能让 `,{…}` 进地址
        val opt = if (optAt >= 0) {
            parseUrlOptions(evaluator.expandTemplate(markKeyword(rawUrl.substring(optAt + 1)), urlCtx))
                ?: UrlOptions()
        } else {
            UrlOptions()
        }
        val method = opt.method ?: "GET"
        val charset = opt.charset ?: source.charset
        val body = opt.body?.let { fillKeywordInBody(it, keyword, method, charset) }
        val headers = opt.headers.mapValues { (_, v) -> v.replace(KEYWORD_MARK, keyword) }

        // 地址里的关键词按站点编码百分号转义，且转成路径、查询串里都安全的形式（见 [encodeUrlComponent]）。
        // 从前原样代入：`C#` 把后面的 `&page=2` 截成片段，`C++` 到服务端成了空格，`A&B` 被拆成两个字段，
        // `100%` 是个坏转义；非 UTF-8 站还只认字面的 {{key}}，{{keyword}} 照样按 UTF-8 发。
        val expanded = evaluator.expandTemplate(markKeyword(urlPart), urlCtx)
            .replace(KEYWORD_MARK, encodeUrlComponent(keyword, charset))
        val url = resolveUrl(source.relativeBaseUrl, encodeNonAsciiQuery(expanded, charset))
        timing?.enter(SearchPageTiming.Stage.FETCH)
        if (stage == "search") http.awaitSearchConnection(url)
        val page = doFetch(source, stage, url, method, body, headers, charset, urlCtx, opt.webView || forceRender)
        // 公开的 GET 详情落地页可直接打开，常见的 GBK 搜索也无需重跑一遍。依赖请求选项的则重放。
        val publicRedirect = page.requestMethod == "GET" && page.finalUrl != url && opt.headers.isEmpty() &&
            !opt.webView && rawUrl == urlTemplate && source.loginSessionId == null
        return ListResponse(page, publicRedirect)
    }

    private suspend fun render(source: BookSourceRule, target: String, headers: RequestHeaders): FetchedPage? {
        val r = renderer ?: return null
        val sessionId = source.loginSessionId
        val loginUa = if (sessionId != null) {
            target.toHttpUrlOrNull()?.let { sessionStore.webLoginUserAgent(sessionId, it) }
        } else null
        val ua = loginUa ?: headers.all.userAgent() ?: source.defaultUserAgent
        val regular = headers.regular.withoutLegadoOnlyHeaders()
        val credentials = headers.credentials.withoutLegadoOnlyHeaders().let {
            if (loginUa == null) it else it.filterKeys { name -> !name.equals("User-Agent", ignoreCase = true) }
        }
        val rendered = if (sessionId != null || credentials.isNotEmpty()) {
            r.renderForSource(sessionId, target, regular, ua, credentials)
        } else {
            r.render(target, regular, ua)
        }
        return rendered?.also { page ->
            trace?.onFetch(
                FetchTrace(target, "RENDER", page.statusCode, page.finalUrl, page.detectedCharset, page.bodyText.take(500))
            )
        }
    }

    /** 详情、目录与正文的地址也允许声明方法、请求头和 WebView。 */
    private suspend fun fetchUrl(source: BookSourceRule, url: String, stage: String, render: Boolean): FetchedPage {
        val (target, options) = splitUrlOptions(url) ?: (url to UrlOptions())
        options.inkwellSearch?.let { search ->
            val template = source.searchUrl?.takeIf { it.isNotBlank() } ?: throw SourceException("来源未配置搜索地址")
            val vars = varsOf(source, "key" to search.key, "keyword" to search.key, "page" to search.page.toString())
            // 从原入口走同一条 HTTP 跳转链，307/308 保留 POST，302/303 按客户端语义转为 GET。
            return fetchByRequest(source, template, vars, stage, forceRender = render).page
        }
        val method = options.method ?: "GET"
        val charset = options.charset ?: source.charset
        val vars = varsOf(source)
        val body = options.body?.let { raw ->
            val templated = if (method.equals("POST", ignoreCase = true)) encodeKeyInFormTemplate(raw, charset) else raw
            expandTemplate(templated, vars)
        }
        return doFetch(source, stage, target, method, body, options.headers, charset,
            urlContext(source, vars), render || options.webView)
    }

    private suspend fun doFetch(
        source: BookSourceRule,
        stage: String,
        url: String,
        method: String,
        body: String?,
        optionsHeaders: Map<String, String>,
        charset: String?,
        context: EvalContext,
        shouldRender: Boolean,
    ): FetchedPage {
        val checkRule = source.loginCheckJs?.trim()?.takeIf { it.isNotEmpty() && !url.startsWith("data:", true) }
        suspend fun fetch(): FetchedPage {
            val headers = requestHeaders(source, url, optionsHeaders, context)
            if (shouldRender && body == null && method.equals("GET", ignoreCase = true)) {
                render(source, url, headers)?.let { return it }
            }
            // 向导做的来源，表单体在生成时就逐字段编好了（隐藏字段的空格是 `+`）：再编一遍 `+` 就成了 %2B
            val sent = if (!source.isNativeDraft && needsFormEncoding(method, body, headers.all)) {
                encodeFormBody(body!!, charset)
            } else {
                body
            }
            return http.fetch(url, method, sent, headers.all, charset, source.rateLimit,
                throwOnHttpError = checkRule == null, sourceId = source.loginSessionId,
                credentialHeaders = headers.credentials.keys)
        }
        fun asResponse(page: FetchedPage): StrResponse =
            StrResponse(page.bodyText, page.statusCode, page.finalUrl, page.headers,
                http.cookieOf(page.finalUrl, source.loginSessionId))

        val rawPage = try {
            fetch()
        } catch (e: SourceHttpClient.HttpStatusException) {
            if (e.code == 401 && source.hasLogin) throw SourceLoginException(SourceLoginDiagnostic.AUTH_REQUIRED)
            throw e
        }
        // 服务端的限流结果直接交给搜索调度，避免校验脚本立即重试。
        val page = if (checkRule == null || rawPage.statusCode == 429) rawPage else {
            val response = asResponse(rawPage)
            var retriedPage: FetchedPage? = null
            var retriedResponse: StrResponse? = null
            // 校验脚本并发跑，不排队：它多半只看一眼响应。要重新登录（source.login()）时才串行，锁在 runLogin 里
            val checked = try {
                evaluator.checkLogin(source, context, response, headerScriptOf(checkRule) ?: checkRule, onLoginRenewal) {
                    retriedResponse ?: jsHttp.blockingUnderParent {
                        val page = fetch()
                        retriedPage = page
                        asResponse(page).also { retriedResponse = it }
                    } ?: StrResponse.empty()
                }
            } catch (_: SourceException) {
                throw SourceLoginException(SourceLoginDiagnostic.VERIFICATION_FAILED)
            }
            when {
                checked == null || checked === response -> rawPage
                checked === retriedResponse -> checkNotNull(retriedPage)
                else -> FetchedPage(checked.url(), checked.code(), checked.body(), rawPage.detectedCharset, checked.headerMap)
            }
        }
        if (checkRule != null && page.statusCode !in 200..299) {
            if (page.statusCode == 401) throw SourceLoginException(SourceLoginDiagnostic.AUTH_REQUIRED)
            val retryAfter = page.headers.entries.firstOrNull { it.key.equals("Retry-After", true) }?.value?.firstOrNull()
            throw SourceHttpClient.HttpStatusException(page.statusCode, page.finalUrl, retryAfter)
        }
        trace?.onFetch(
            FetchTrace(
                requestUrl = url,
                method = method.uppercase(),
                statusCode = page.statusCode,
                finalUrl = page.finalUrl,
                detectedCharset = page.detectedCharset,
                bodyPreview = page.bodyText.take(500),
            )
        )
        return page
    }

    private data class RequestHeaders(val regular: Map<String, String>, val credentials: Map<String, String>) {
        val all get() = regular + credentials
    }

    private fun requestHeaders(
        source: BookSourceRule,
        url: String,
        requestHeaders: Map<String, String>,
        context: EvalContext,
    ): RequestHeaders {
        val headers = sourceRequestHeaders(source, url, requestHeaders, context)
        // 来源、地址选项都没写 UA：补上这个来源该发的（阅读导入的发桌面 Chrome，见 BookSourceRule.defaultUserAgent）。
        // 在这里补而不是交给 SourceHttpClient 的兜底：那个兜底是我们的手机 UA，渲染、插图也要拿同一个
        if (headers.all.userAgent() != null) return headers
        return headers.copy(regular = headers.regular + ("User-Agent" to source.defaultUserAgent))
    }

    private fun sourceRequestHeaders(
        source: BookSourceRule,
        url: String,
        requestHeaders: Map<String, String>,
        context: EvalContext,
    ): RequestHeaders {
        val sessionId = source.loginSessionId
        val baseHeaders = baseSourceHeaders(source, context.js)
        if (sessionId == null) {
            // 没有登录入口的旧规则也可能用 putLoginHeader 存防盗链挑战的临时请求头。
            val regular = (baseHeaders + evaluator.loginHeaders(source.id) + requestHeaders)
                .mapValues { (_, value) -> expandTemplate(value, context.vars) }
            return RequestHeaders(regular, emptyMap())
        }
        val authorized = allowsLoginOrigin(source, url, sessionId)
        val credentials = if (authorized) {
            evaluator.loginHeaders(source.id, sessionId).filterKeys { name ->
                requestHeaders.keys.none { it.equals(name, ignoreCase = true) }
            }.mapValues { (_, value) -> expandTemplate(value, context.vars) }
        } else emptyMap()
        val regular = (baseHeaders + requestHeaders).filterKeys { name ->
            credentials.keys.none { it.equals(name, ignoreCase = true) }
        }.mapValues { (_, value) -> expandTemplate(value, context.vars) }
        return RequestHeaders(regular, credentials)
    }

    private fun allowsLoginOrigin(source: BookSourceRule, url: String, sessionId: String?): Boolean {
        val target = url.toHttpUrlOrNull() ?: return false
        return source.baseUrl.toHttpUrlOrNull()?.sharesSiteWith(target) == true ||
            (sessionId != null && target.sourceOrigin().toString() in sessionStore.webLoginOrigins(sessionId))
    }

    private fun baseSourceHeaders(source: BookSourceRule, js: JsContext): Map<String, String> {
        val script = source.headerScript ?: return source.headers
        val ctx = urlContext(
            source,
            varsOf(source),
            js.copy(scriptVars = java.util.concurrent.ConcurrentHashMap(js.scriptVars)),
        )
        val out = evaluator.evalSourceScript(script, ctx)
        val headers = parseHeaderJson(out)
        trace?.onRule(
            RuleTrace("header", "header", script, out, error = if (headers.isEmpty()) "header 脚本没有返回请求头" else null),
        )
        return headers
    }

    /**
     * 页面上下文：文档（`<?xml` 开头的按 XML 解析，见 [parsePage]）与原始文本（JSON 规则懒解析）同时可用。
     * 文档用到才解析（[EvalContext.page]）：JSON 接口的页面走 JSONPath，不必先整页 Jsoup 一遍
     */
    private fun pageContext(
        source: BookSourceRule,
        fetched: FetchedPage,
        vars: Map<String, String>,
        js: JsContext = JsContext(),
    ): EvalContext = EvalContext.page(fetched.bodyText, fetched.finalUrl, vars, js).withNativeRules(source.nativeRules)

    /** 脚本上下文：书源标识 + 当前书/章节。scriptVars 每条抓取链路一份，供 java.put/get 传值 */
    /** 展开地址模板用的上下文：没有页面，只有变量与脚本桥 */
    private fun urlContext(source: BookSourceRule, vars: Map<String, String>, js: JsContext = jsContextOf(source)) =
        EvalContext(
            element = null,
            json = null,
            baseUrl = source.baseUrl,
            vars = vars,
            js = js,
        )

    private fun jsContextOf(
        source: BookSourceRule,
        bookUrl: String = "",
        tocUrl: String = "",
        chapterUrl: String = "",
        bookName: String = "",
        bookAuthor: String = "",
        chapterTitle: String = "",
        chapterIndex: Int = 0,
    ) = JsContext(
        sourceKey = source.id,
        loginSessionId = source.loginSessionId,
        sourceFacts = source.scriptFacts,
        jsLib = source.jsLib,
        book = com.radium.inkwell.core.source.js.BookBridge(
            name = bookName,
            author = bookAuthor,
            bookUrl = bookUrl,
            tocUrl = tocUrl,
            origin = source.id,
            originName = source.bookSourceName,
        ),
        chapter = com.radium.inkwell.core.source.js.ChapterBridge(
            title = chapterTitle,
            url = chapterUrl,
            index = chapterIndex,
        ),
    )

    private fun parseListPage(
        source: BookSourceRule,
        stage: String,
        response: ListResponse,
        vars: Map<String, String>,
        listRule: String,
        fields: Map<String, String>,
        nextPageRule: String?,
        pageable: Boolean = false,
        js: JsContext = jsContextOf(source),
        searchKeyword: String? = null,
    ): SearchPage {
        val fetched = response.page
        val ctx = pageContext(source, fetched, vars, js)
        val nodes = evalList(stage, listRule, ctx)
        if (searchKeyword != null && nodes.isEmpty()) {
            val item = searchDetailResult(source, response, ctx, searchKeyword)
            return SearchPage(listOfNotNull(item), hasMore = false)
        }
        val items = nodes.mapNotNull { node ->
            // 每条结果拷一份页面的变量表（同 Legado：每个 searchBook 拷一份 ruleData 的变量）：
            // 一条结果的规则里 put 的，不串到下一条
            val itemCtx = node.copy(
                js = node.js.copy(scriptVars = java.util.concurrent.ConcurrentHashMap(js.scriptVars)),
            )
            val title = evalField(stage, "title", fields["title"], itemCtx)
            val bookUrl = evalUrlField(stage, "bookUrl", fields["bookUrl"], itemCtx)
                ?.takeIf { it.isNotBlank() }
                ?.let { resolveUrl(fetched.finalUrl, it) }
            if (title.isNullOrBlank() || bookUrl.isNullOrBlank()) return@mapNotNull null
            SearchResult(
                title = title,
                bookUrl = bookUrl,
                author = evalField(stage, "author", fields["author"], itemCtx),
                coverUrl = evalUrlField(stage, "coverUrl", fields["coverUrl"], itemCtx)
                    ?.let { resolveUrl(fetched.finalUrl, it) },
                intro = evalField(stage, "intro", fields["intro"], itemCtx),
                latestChapter = evalField(stage, "latestChapter", fields["latestChapter"], itemCtx),
                wordCount = evalField(stage, "wordCount", fields["wordCount"], itemCtx),
                kind = evalField(stage, "kind", fields["kind"], itemCtx),
                sourceId = source.id,
                sourceName = source.name,
                variables = itemCtx.js.scriptVars.toMap(),
                updateTime = evalField(stage, "updateTime", fields["updateTime"], itemCtx),
            )
        }
        // nextPage 规则命中即可继续；书源没有该规则时，只要地址模板带 page 且这一页有结果，
        // 就还能往下翻（Legado 的搜索/发现正是这样分页的）
        val hasNextRule = nextPageRule != null &&
            !evalUrlField(stage, "nextPage", nextPageRule, ctx).isNullOrBlank()
        return SearchPage(items, hasNextRule || (pageable && items.isNotEmpty()))
    }

    private fun searchDetailResult(
        source: BookSourceRule, response: ListResponse, ctx: EvalContext, keyword: String,
    ): SearchResult? {
        val info = source.ruleBookInfo ?: return null
        if (info.name.isNullOrBlank()) return null
        val url = response.detailUrl(source, SearchPageRef(ctx.vars.getValue("key"), ctx.vars.getValue("page").toInt()))
        ctx.js.book.bookUrl = response.page.finalUrl
        val detail = parseDetailFields(info, url, response.page, ctx, requireTitle = true) ?: return null
        // 有的站把未命中的查询跳到推荐书。缺少作者时，只凭通用 h1 也可能把搜索提示当成书名。
        val query = keyword.trim().removeSurrounding("《", "》")
        val title = detail.title.trim().removeSurrounding("《", "》")
        val author = detail.author
        val matches = title.equals(query, ignoreCase = true) || (!author.isNullOrBlank() &&
            (title.contains(query, ignoreCase = true) || author.contains(query, ignoreCase = true)))
        if (query.isEmpty() || !matches) return null
        return SearchResult(
            title = detail.title, author = detail.author, coverUrl = detail.coverUrl, intro = detail.intro,
            bookUrl = url, sourceId = source.id, sourceName = source.name, variables = detail.variables,
        )
    }

    private fun evalList(
        stage: String,
        rule: String,
        ctx: EvalContext,
        name: String = "list",
    ): List<EvalContext> =
        try {
            val nodes = evaluator.evalToNodes(ctx.nativeRules?.list(rule) ?: LegadoRuleAnalyzer.analyze(rule), ctx)
            trace?.onRule(RuleTrace(stage, name, rule, "${nodes.size} 个节点"))
            nodes
        } catch (e: Exception) {
            trace?.onRule(RuleTrace(stage, name, rule, null, e.message))
            throw e
        }

    /**
     * 详情 init 选出的内容；纯 `@put`（没有选出东西）或选出的只是个标量时返回 null，保持整页。
     * 标量不切：脚本 init 常顺手返回个值（如 `java.put` 的返回值），在一个字符串上什么字段都取不出来。
     */
    private fun initContentOf(rule: String, ctx: EvalContext): EvalContext? =
        evalList("detail", rule, ctx, name = "init").firstOrNull()?.takeIf { node ->
            val json = node.json
            node.element != null || when (json) {
                null -> false
                is String -> json.trimStart().let { it.startsWith("{") || it.startsWith("[") }
                else -> true
            }
        }

    /**
     * URL 字段求值：只取首个非空匹配。
     * 文本字段多匹配时换行拼接是合理的（如多段简介），但地址字段绝不能拼 ——
     * 页面上下两处导航常各有一个「下一章」，拼起来会得到一个必然 404 的废地址。
     *
     * 目录翻页 [evalUrlFields] 例外：Legado 的 nextTocUrl 就是「全部页码」，必须全收。
     */
    private fun evalUrlField(stage: String, name: String, rule: String?, ctx: EvalContext): String? =
        evalUrlFields(stage, name, rule, ctx).firstOrNull()

    /** nextTocUrl：全部非空地址。JS 返回 JSON 数组时拆开，避免整段当一个废 URL。 */
    private fun evalUrlFields(stage: String, name: String, rule: String?, ctx: EvalContext): List<String> {
        if (rule.isNullOrBlank()) return emptyList()
        return try {
            val node = ctx.nativeRules?.field(rule) ?: LegadoRuleAnalyzer.analyze(rule)
            val values = flattenUrlResults(evaluator.evalToStrings(node, ctx))
            trace?.onRule(RuleTrace(stage, name, rule, values.joinToString(" | ").take(200)))
            values
        } catch (e: Exception) {
            trace?.onRule(RuleTrace(stage, name, rule, null, e.message))
            throw e
        }
    }

    /** 单字段求值；规则缺失返回 null，求值异常上报 trace 后原样抛出 */
    private fun evalField(stage: String, name: String, rule: String?, ctx: EvalContext): String? {
        if (rule.isNullOrBlank()) return null
        return try {
            val value = evaluator.evalToString(ctx.nativeRules?.field(rule) ?: LegadoRuleAnalyzer.analyze(rule), ctx)
            trace?.onRule(RuleTrace(stage, name, rule, value?.take(200)))
            value
        } catch (e: Exception) {
            trace?.onRule(RuleTrace(stage, name, rule, null, e.message))
            throw e
        }
    }

    private companion object {
        val VARS_JSON = kotlinx.serialization.json.Json
        val PAGE_VAR = Regex("\\{\\{[^}]*page[^}]*\\}\\}")
        const val MAX_TOC_PAGES = 200
        /** 目录分页的并发抓取数。再多就是对着同一个站点群发，限流、封 IP 的风险比省下的时间大 */
        const val TOC_CONCURRENCY = 4
        /** 见 [recentPages]：只接「详情 → 目录」紧挨着的那一步 */
        const val RECENT_PAGES = 8
        const val RECENT_PAGE_TTL_NS = 30_000_000_000L
        /** 单章分页抓取上限。50 会让失控的 nextPage 空转近一分钟；正经分页站很少超过十几页 */
        const val MAX_CONTENT_PAGES = 16

        /**
         * JS 的 `list.push` 经 Rhino 会 stringify 成 `["/p2","/p3"]`，evalToStrings 只拿到这一段。
         * 换行分隔的多地址同样拆开 —— 但「一个地址 + 跨行的 `,{…}` 选项块」是**一个**地址：
         * 凤凰网书城的目录地址是脚本拼的 `…/directory,{` 换行 `"body": …,` 换行 `"method": "POST"` 换行 `}`，
         * 从前按行拆成四段，取第一段 `…/directory,{` 去抓，必然 404。
         */
        fun flattenUrlResults(values: List<String>): List<String> {
            val out = ArrayList<String>()
            for (v in values) {
                val t = v.trim()
                if (t.isEmpty()) continue
                if (t.startsWith("[") && t.endsWith("]")) {
                    val arr = runCatching { VARS_JSON.parseToJsonElement(t) }.getOrNull()
                        as? kotlinx.serialization.json.JsonArray
                    if (arr != null) {
                        var any = false
                        for (el in arr) {
                            val s = (el as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                            if (s.isNotEmpty()) {
                                out += s
                                any = true
                            }
                        }
                        // 空数组就是「没有」：传奇中文的下一页脚本只有一页时返回 `[]`，从前当成地址去抓 `…/1882/[]`
                        if (any || arr.isEmpty()) continue
                    }
                }
                val optAt = if ('\n' in t) optionsIndex(t) else -1
                if ('\n' in t && !(optAt > 0 && '\n' !in t.substring(0, optAt))) {
                    t.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.forEach { out += it }
                } else {
                    out += t
                }
            }
            return out
        }
    }
}

/**
 * Legado replaceRegex：多行 `##正则##替换`（或 `正则##替换`），逐行解析为净化规则。
 * 含 JS 的整块忽略（我们的净化不跑脚本）。非法正则由 [Purifier.legado] 退回字面替换。
 */
internal fun parseReplaceRegex(raw: String?): List<PurifyRule> {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty() || text.contains("<js>", ignoreCase = true) || text.contains("@js:", ignoreCase = true)) {
        return emptyList()
    }
    return text.lines().mapNotNull { line ->
        val t = line.trim().removePrefix("##")
        if (t.isEmpty()) return@mapNotNull null
        val sep = t.indexOf("##")
        val pattern = if (sep < 0) t else t.substring(0, sep)
        val replacement = if (sep < 0) "" else t.substring(sep + 2).removeSuffix("###")
        if (pattern.isBlank()) null else PurifyRule(pattern = pattern, replacement = replacement, isRegex = true)
    }
}

/**
 * 正文规则的结果不一定是 HTML：多元素 `@text`（每个元素一段，求值器用 `\n` 拼起来）、`@textNodes`、
 * JSON 接口的正文、JS 解密出的纯文本，段落结构全靠换行承载。而 [HtmlToElements] 只把
 * 「换行 + 全角缩进」当段界 —— 对 HTML 这是对的（源码里为可读性折的行不是段落），但对上面这些
 * 结果，段首没有缩进就会整章挤成一段。Legado 按换行分段，同一个书源在它那里是正常的。
 *
 * 所以：结果里没有任何块级标签或 `<br>` 时，它的换行就是段落边界，换成 `<br>` 再交给转换器。
 * 只有行内标签（`<span>`/`<font>` 之类的广告包裹）不算 HTML 结构，照样按换行分段。
 */
internal fun asContentHtml(raw: String): String =
    if (CONTENT_BLOCK_TAG.containsMatchIn(raw)) raw else raw.replace(CONTENT_LINE_BREAK, "<br>")

private val CONTENT_BLOCK_TAG = Regex(
    "<(?:br|p|div|h[1-6]|li|hr|blockquote|section|article|dd|dt|td|tr|table|pre)\\b",
    RegexOption.IGNORE_CASE,
)
private val CONTENT_LINE_BREAK = Regex("\\r\\n?|\\n")

/** 规则以脚本打头（`<js>…` / `@js:…`）：页面只是脚本的输入之一，见 collectContent 里抓页失败的那段 */
private fun scriptLed(rule: String?): Boolean {
    val t = rule?.trimStart() ?: return false
    return t.startsWith("<js>", ignoreCase = true) || t.startsWith("@js:", ignoreCase = true)
}

/**
 * 把 POST 表单模板里尚未带管道的 `{{key}}` / `{{keyword}}` 改成 `{{key|encode}}`。
 * 必须在展开之前做：展开后再按 `&` 切，关键词里的 `&` 已经变成字段分隔符了。
 */
internal fun encodeKeyInFormTemplate(body: String, charsetName: String?): String {
    val t = body.trim()
    if (t.startsWith("{") || t.startsWith("[")) return body
    val cs = charsetName?.lowercase()
    val pipe = if (cs.isNullOrBlank() || cs == "utf-8" || cs == "utf8") "encode" else "encode:$cs"
    return body
        .replace("{{key}}", "{{key|$pipe}}")
        .replace("{{keyword}}", "{{keyword|$pipe}}")
}

/**
 * 相对 → 绝对 URL 解析；base 非法或无法解析时原样返回。
 *
 * 地址尾部的 `,{…}` 选项后缀（method/body/charset/headers）**原样保留**：这里只解析地址主体，
 * 解析完把后缀接回去，留到 detail/toc/content 抓取时才由 [splitUrlOptions] 解析。从前在这里直接
 * 剥掉，于是这三级拿不到 POST/body/charset，用 JS 拼目录地址、POST 目录接口的书源全默默降级成 GET。
 */
internal fun resolveUrl(base: String, ref: String): String = resolveUrl(ref) { base.toHttpUrlOrNull() }

private inline fun resolveUrl(ref: String, base: () -> HttpUrl?): String {
    val trimmed = ref.trim()
    if (trimmed.isEmpty()) return trimmed
    val optAt = optionsIndex(trimmed)
    val bare = (if (optAt >= 0) trimmed.substring(0, optAt) else trimmed).trim()
    val suffix = if (optAt >= 0) trimmed.substring(optAt) else ""
    val resolved = when {
        bare.isEmpty() -> bare
        bare.startsWith("http://") || bare.startsWith("https://") -> bare
        else -> base()?.resolve(bare)?.toString() ?: bare
    }
    return resolved + suffix
}

/** 去掉 `,{…}` 选项后的地址本体 */
private fun bareUrl(url: String): String {
    val optAt = optionsIndex(url)
    return if (optAt >= 0) url.substring(0, optAt) else url
}

/**
 * 站点的来源（`https://www.example.com/`）：取图被拒时当 Referer 带上（见 [BookSourceEngine.getImage]）。
 * 浏览器跨站取图默认也只带来源，图床认的就是它。不是 http(s) 地址返回 null。
 */
internal fun siteOrigin(url: String): String? {
    val u = bareUrl(url).trim().toHttpUrlOrNull() ?: return null
    val port = if (u.port != okhttp3.HttpUrl.defaultPort(u.scheme)) ":${u.port}" else ""
    return "${u.scheme}://${u.host}$port/"
}

/** 能拿去抓的地址：http(s)。`javascript:void(0)`、空串、未能解析成绝对地址的相对路径都不算 */
internal fun isFetchable(url: String): Boolean {
    val bare = bareUrl(url).trim()
    return bare.startsWith("http://", ignoreCase = true) || bare.startsWith("https://", ignoreCase = true)
}

/**
 * 翻页时判「这一页去过没有」用的键：去掉 `#` 片段（片段不发给服务器，是同一页）。
 *
 * 末页的「下一页」常写成 `href="#"`，解析出来是当前页地址加个 `#`；按原字符串比会被当成新的一页
 * 再抓一遍，正文就重复了一整页。只在这里去，不改 [resolveUrl] —— 用 hash 路由的单页站点
 * （`/#/book/1`）走 WebView 渲染时，片段是有意义的。
 */
internal fun pageKey(url: String): String {
    val optAt = optionsIndex(url)
    val bare = if (optAt >= 0) url.substring(0, optAt) else url
    val suffix = if (optAt >= 0) url.substring(optAt) else ""
    return bare.substringBefore('#') + suffix
}

/** Legado 的地址选项后缀：`url,{"method":"POST","body":"…"}`（常用单引号） */
@kotlinx.serialization.Serializable
internal data class UrlOptions(
    val method: String? = null,
    val body: String? = null,
    val charset: String? = null,
    val headers: Map<String, String> = emptyMap(),
    /**
     * 书源声明这个地址要用 WebView 打开、等页面脚本跑完再取 HTML（Legado 的 `webView`）：
     * 结果是页面加载后再由脚本拉回来的站（七猫的网页版搜索），静态抓到的只是一个空壳。
     */
    val webView: Boolean = false,
    val inkwellSearch: SearchPageRef? = null,
)

@kotlinx.serialization.Serializable
internal data class SearchPageRef(val key: String, val page: Int)

/**
 * 找到地址里真正开启 `,{…}` 选项块的下标，找不到返回 -1。
 *
 * 不能见到第一个 `,{` 就认 —— 那个 `,{` 可能在 JS 字符串**里面**：
 * `@js:url="https://m.wcxsw.org/search.php,{'body':'…'}"`。所以逐个候选位置试着把 `{…}` 解析成
 * JSON（单引号也认），能解析出来的才是真选项。从前 stripUrlOptions 用裸 `indexOf(",{")`
 * 不验证，把地址从中间截断成 `@js:url="https://m.wcxsw.o`，请求直接 403。
 *
 * 都解析不出来时再按结构认一次（[structuralOptionsIndex]）：模板还没展开的选项块不是合法 JSON。
 */
private fun optionsIndex(url: String): Int {
    var i = url.indexOf(",{")
    while (i > 0) {
        if (parseLenientJsonObject(url.substring(i + 1)) != null) return i
        i = url.indexOf(",{", i + 1)
    }
    return structuralOptionsIndex(url)
}

/**
 * 结构判据：顶层（不在任何花括号里）的 `,{`，且从它起花括号恰好在串尾配平。不要求是合法 JSON ——
 * 展开前的 `{"body":{"page":{{page}}}}` 就不是，展开后的值也可能把引号弄坏。
 *
 * 真实地址里不会出现裸花括号，能在串尾配平的 `,{…}` 只可能是选项块；JS 字符串里的 `,{…}`（见上）
 * 后面还跟着脚本，配不到串尾。`,{{page}}` 是模板不是选项块（Legado 的选项恒以单个 `{` 开头）。
 */
private fun structuralOptionsIndex(url: String): Int {
    val s = url.trimEnd()
    if (!s.endsWith('}')) return -1
    var depth = 0
    for (i in s.indices) {
        when (s[i]) {
            '{' -> {
                if (depth == 0 && i > 1 && s[i - 1] == ',' && s.getOrNull(i + 1) != '{' && closesAtEnd(s, i)) {
                    return i - 1
                }
                depth++
            }
            '}' -> if (depth > 0) depth--
        }
    }
    return -1
}

/** 从 open 处的 `{` 起计数，配平的那个 `}` 是否恰好是串尾 */
private fun closesAtEnd(s: String, open: Int): Boolean {
    var depth = 0
    for (j in open until s.length) {
        when (s[j]) {
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) return j == s.length - 1
            }
        }
    }
    return false
}

/**
 * 切出地址尾部的 `,{…}` 选项；地址里没有选项块返回 null。
 *
 * 有选项块却解析不出来（展开出的值把 JSON 弄坏之类）时选项作废、照样把地址切出来：
 * 带着 `,{…}` 去抓只会是一个必然 404 的废地址。
 */
internal fun splitUrlOptions(url: String): Pair<String, UrlOptions>? {
    val i = optionsIndex(url)
    if (i < 0) return null
    return url.substring(0, i).trim() to (parseUrlOptions(url.substring(i + 1)) ?: UrlOptions())
}

/** 解析选项块 `{…}`（单引号、不加引号的键都认，见 [parseLenientJsonObject]）；不是 JSON 对象返回 null */
private fun parseUrlOptions(text: String): UrlOptions? {
    val obj = parseLenientJsonObject(text) ?: return null
    fun str(k: String) = (obj[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
    // 阅读也认 JSON 字符串形式的 headers，例如地址脚本用 JSON.stringify(headers) 组装选项。
    val headerObject = obj["headers"] as? kotlinx.serialization.json.JsonObject
        ?: str("headers")?.let(::parseLenientJsonObject)
    // 值为空的头照样发（同 Legado）：接口源常把一组头（含 `AUTHORIZATION: ""` 这类空值）连同键名一起算签名，
    // 少发一个，服务端按收到的头验签就对不上 —— 七猫的接口源因此整个 401。从前这里把空值滤掉了。
    // 只丢 JSON 的 null（没有值，不是空串）
    val hdr = headerObject
        ?.mapNotNull { (k, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.let { k to it } }
        ?.toMap()
        .orEmpty()
    // Legado 的 body 可以直接写成 JSON 对象/数组，发送时序列化成 JSON 文本（UrlOption.getBody 里的 toJson）。
    // 从前只认字符串，`"body":{"page":1}` 整个被丢掉，POST 发出去的是空 body
    val body = when (val b = obj["body"]) {
        null -> null
        is kotlinx.serialization.json.JsonPrimitive -> b.contentOrNull // 含 JsonNull → null
        else -> b.toString()
    }
    return UrlOptions(
        inkwellSearch = obj["inkwellSearch"]?.let {
            runCatching { kotlinx.serialization.json.Json.decodeFromJsonElement(SearchPageRef.serializer(), it) }.getOrNull()
        },
        method = str("method")?.uppercase(),
        body = body,
        charset = str("charset"),
        headers = hdr,
        // 同 Legado 的 useWebView()：没有、空串、false / "false" 是不用，其余（true、"1"、任何字）都算要
        webView = when (val w = obj["webView"]) {
            null, is kotlinx.serialization.json.JsonNull -> false
            is kotlinx.serialization.json.JsonPrimitive -> w.content.isNotBlank() && !w.content.equals("false", true)
            else -> true
        },
    )
}

// ---- 搜索关键词代入请求 ----

/**
 * 请求模板里 `{{key}}` / `{{keyword}}` 的占位符。展开前先换成它、展开后再按所在位置换成转义好的关键词：
 * 地址里要百分号转义，表单里要表单编码，JSON 体里要 JSON 转义 —— 同一个值，三种写法。
 * 私用区字符：不会出现在真实地址/书源里，也不需要 JSON 转义。
 *
 * 只换字面的变量模板；`{{java.encodeURI(key)}}` 这类 JS 表达式拿到的 `key` 仍是原文（与 Legado 一致），
 * 否则自己转义过的书源会被转两遍。
 */
internal val KEYWORD_MARK = Char(0xE000) + "inkwell-keyword" + Char(0xE000)

private val KEYWORD_TEMPLATE = Regex("\\{\\{\\s*(?:key|keyword)\\s*\\}\\}")

internal fun markKeyword(template: String): String =
    if (!template.contains("{{")) template else KEYWORD_TEMPLATE.replace(template) { KEYWORD_MARK }

private fun charsetOrUtf8(name: String?): java.nio.charset.Charset =
    name?.takeIf { it.isNotBlank() }?.let { runCatching { charsetOf(it) }.getOrNull() } ?: Charsets.UTF_8

/**
 * 关键词在地址里的形式：按站点编码百分号转义，路径与查询串里都安全。
 * URLEncoder 把空格写成 `+`，那只在表单/查询里成立，放进路径就是字面加号，所以换成 `%20`；
 * 原文里的 `+` 已经先被转成 `%2B`，替换不会误伤。`# & % ? /` 一律转义。
 */
internal fun encodeUrlComponent(value: String, charsetName: String?): String =
    java.net.URLEncoder.encode(value, charsetOrUtf8(charsetName).name()).replace("+", "%20")

/**
 * 非 UTF-8 站点：查询串里还没转义的非 ASCII 字符按站点编码转义。
 *
 * 字面 {{key}} 已在占位符那一步转好了；这一步兜的是 JS 拼出来的地址（`@js:` 地址、`{{'…'+key}}`）——
 * 原文关键词直接进了地址，交给 OkHttp 会按 UTF-8 编码，GBK 站搜出来全是乱码或空。Legado 也是按
 * charset 转义查询字段的。只动非 ASCII：已有的 `%XX` 与 ASCII 原样保留，不会转两遍。
 */
internal fun encodeNonAsciiQuery(url: String, charsetName: String?): String {
    val cs = charsetOrUtf8(charsetName)
    if (cs == Charsets.UTF_8) return url
    val q = url.indexOf('?')
    if (q < 0) return url
    val query = url.substring(q + 1)
    if (query.all { it.code < 0x80 }) return url
    return url.substring(0, q + 1) + NON_ASCII_RUN.replace(query) { java.net.URLEncoder.encode(it.value, cs.name()) }
}

private val NON_ASCII_RUN = Regex("[^\\x00-\\x7F]+")

/**
 * 请求体里的关键词占位符换成编码好的关键词。
 * - JSON 体：JSON 字符串转义（关键词里的 `"` `\` 不该把整个请求体弄坏）
 * - POST 表单：表单编码。必须在拼进表单时做 —— 展开后再按 `&` 切，「A&B」就成了两个字段。
 *   空格写成 `%20` 而不是 `+`：发送前还要按字段过一遍 [encodeFormBody]，`+` 不算「已编码」，会被再转成 `%2B`
 */
internal fun fillKeywordInBody(body: String, keyword: String, method: String, charsetName: String?): String {
    if (!body.contains(KEYWORD_MARK)) return body
    val t = body.trim()
    val value = when {
        t.startsWith("{") || t.startsWith("[") ->
            kotlinx.serialization.json.JsonPrimitive(keyword).toString().let { it.substring(1, it.length - 1) }
        method.equals("POST", ignoreCase = true) -> encodeUrlComponent(keyword, charsetName)
        else -> keyword
    }
    return body.replace(KEYWORD_MARK, value)
}

/**
 * POST 表单体按字段编码，同 Legado 的 AnalyzeUrl.encodeParams：按 `&` 切字段、每段按第一个 `=` 分开键和值，
 * 只由 `a-zA-Z0-9*-._` 和合法 `%XX` 组成的原样留着（已经编码过的），其余整段按站点编码 URL 编码。
 * 只在 [needsFormEncoding] 时做 —— Legado 也是只对「不是 JSON / XML、请求头里没写 Content-Type」的 POST 体这么做。
 *
 * 从前原样发出去：脚本拼的体里常有 Base64（书耽的 `secret_content=`、各家签名），`+` 到服务端成了空格、`/` `=` 也可能被拆坏，
 * 解不开就回一段加密的错误，搜索一本都没有；写在体里的中文（`submit=搜索`）也是裸 UTF-8 字节。
 * 和 Legado 的差别：给了站点编码时 Legado 一律重新编码，已经编码过的会编两遍；我们照样先看是不是已编码 ——
 * 关键词在 [fillKeywordInBody] 里已经按站点编码转好了。字段里除了编好的关键词还有别的要编的字符
 * （`params={"key":"{{key}}"}`）时，只编那些字符、`%XX` 原样留着（[encodeFormPart]），不再整段重编把关键词的 `%` 编成 `%25`。
 */
internal fun encodeFormBody(body: String, charsetName: String?): String {
    val cs = charsetOrUtf8(charsetName).name()
    fun part(s: String) = if (isFormEncoded(s)) s else encodeFormPart(s, cs)
    return body.split('&').joinToString("&") { field ->
        val eq = field.indexOf('=')
        if (eq < 0) part(field) else part(field.substring(0, eq)) + "=" + part(field.substring(eq + 1))
    }
}

/**
 * 没编完的字段：合法的 `%XX` 和 `a-zA-Z0-9*-._` 原样留着，其余一段段按站点编码 URL 编码。没有 `%XX` 的字段结果和整段
 * URLEncoder 一样；`+` 照 [isFormEncoded] 的规矩 —— 字段里有 `%XX` 才当它是编过的空格
 */
private fun encodeFormPart(s: String, charset: String): String {
    val escaped = FORM_ESCAPE.containsMatchIn(s)
    val out = StringBuilder()
    val raw = StringBuilder()
    fun flush() {
        if (raw.isNotEmpty()) out.append(java.net.URLEncoder.encode(raw.toString(), charset)).also { raw.clear() }
    }
    var i = 0
    while (i < s.length) {
        val c = s[i]
        val keep = when {
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "*-._" -> 1
            c == '+' && escaped -> 1
            c == '%' && i + 2 < s.length && s[i + 1].isHexDigit() && s[i + 2].isHexDigit() -> 3
            else -> 0
        }
        if (keep == 0) raw.append(c) else { flush(); out.append(s, i, i + keep) }
        i += maxOf(keep, 1)
    }
    flush()
    return out.toString()
}

private val FORM_ESCAPE = Regex("%[0-9A-Fa-f]{2}")

/** 见 [encodeFormBody]：POST、体不是 JSON / XML、请求头里没写 Content-Type（同 Legado，只认这个大小写） */
internal fun needsFormEncoding(method: String, body: String?, headers: Map<String, String>): Boolean {
    if (body.isNullOrEmpty() || !method.equals("POST", ignoreCase = true) || headers.containsKey("Content-Type")) return false
    val t = body.trim()
    val json = (t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"))
    val xml = t.startsWith("<") && t.endsWith(">")
    return !json && !xml
}

/**
 * 已经编码过的（只有 `a-zA-Z0-9*-._` 和合法的 `%XX`），同阅读的 NetworkUtils.encodedForm。
 * 比阅读多认一样：带着 `%XX` 的值里的 `+` 也算编过的 —— 那是 URLEncoder 编出来的空格（`java.encodeURI("斗 破")`
 * 是 `%E6%96%97+%E7%A0%B4`），再编一遍 `%` 成了 `%25`，服务端拿到的是一串百分号。
 * 没有 `%XX` 的 `+` 照旧编：Base64（`a+b/c==`）、签名里的 `+` 是字面的，原样发出去会被解成空格
 */
private fun isFormEncoded(s: String): Boolean {
    var escaped = false
    var plus = false
    var i = 0
    while (i < s.length) {
        val c = s[i]
        when {
            c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "*-._" -> i++
            c == '+' -> { plus = true; i++ }
            c == '%' && i + 2 < s.length && s[i + 1].isHexDigit() && s[i + 2].isHexDigit() -> { escaped = true; i += 3 }
            else -> return false
        }
    }
    return !plus || escaped
}

private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
