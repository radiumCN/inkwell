package com.radium.inkwell.core.source

import com.jayway.jsonpath.Configuration
import com.jayway.jsonpath.JsonPath
import com.jayway.jsonpath.Option
import com.radium.inkwell.core.source.js.LOGIN_SCOPE_BINDING
import com.radium.inkwell.core.source.js.EngineJsHttp
import com.radium.inkwell.core.source.js.ScriptJson
import com.radium.inkwell.core.source.js.SourceBridge
import com.radium.inkwell.core.source.js.StrResponse
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

/**
 * 规则求值上下文。
 * @param element HTML 上下文（页面 Document 或 list 规则选中的子元素）
 * @param json JSON 上下文（原始字符串或已解析对象）；regex/text 中间结果也放这里
 * @param baseUrl 页面最终 URL（重定向后），相对链接解析基准
 * @param vars 模板变量（keyword/page/baseUrl 等）
 * @param js 脚本桥（book/chapter/source/变量表）；书源脚本靠它拿上下文与传值
 *
 * **整页**的上下文（[page] / [asPage]）同时带着原文和文档，文档**用到才解析**。
 * 从前抓回来就先整页 Jsoup 一遍，JSON 接口也不例外 —— 而规则走 JSONPath 时根本不碰文档：
 * 搜索几百个接口源，每个源白解析一页；详情接口常把整本目录一起返回（0.5–2MB），打开一本书时
 * 详情、目录两级各白解析一遍，手机上就是几百毫秒。原文要拿来当文档用的照旧解析，结果完全一样。
 *
 * 不再是 data class：[copy] 要能「元素不变」而不去碰（因而不去解析）那份文档。没有地方比较、解构它。
 */
class EvalContext private constructor(
    private val elementRef: Lazy<Element?>,
    /** 是整页（原文 + 文档）：脚本的 result、`:regex` 据此给原文而不是 outerHtml，且不必为了判断去解析文档 */
    val isPage: Boolean,
    val json: Any?,
    val baseUrl: String,
    val vars: Map<String, String>,
    val js: JsContext,
    internal val nativeRules: NativeSourceRules? = null,
) {
    constructor(
        element: Element?,
        json: Any?,
        baseUrl: String,
        vars: Map<String, String> = emptyMap(),
        js: JsContext = JsContext(),
    ) : this(lazyOf(element), element is Document, json, baseUrl, vars, js)

    val element: Element? get() = elementRef.value

    /** 文档解析过没有（单测钉「JSON 页一直不解析」用：判断顺序一颠倒，按需解析就悄悄失效了） */
    internal val documentParsed: Boolean get() = elementRef.isInitialized()

    /** [element] 不传就沿用原来的（还没解析的照旧不解析）；传了（包括 null）就换成它 */
    fun copy(
        element: Element? = KEEP,
        json: Any? = this.json,
        baseUrl: String = this.baseUrl,
        vars: Map<String, String> = this.vars,
        js: JsContext = this.js,
    ): EvalContext =
        if (element === KEEP) EvalContext(elementRef, isPage, json, baseUrl, vars, js, nativeRules)
        else EvalContext(lazyOf(element), element is Document, json, baseUrl, vars, js, nativeRules)

    internal fun withNativeRules(rules: NativeSourceRules?): EvalContext =
        if (rules == null) this else EvalContext(elementRef, isPage, json, baseUrl, vars, js, rules)

    /** 把 [text]（上一步的产物、脚本拼出的页面）当一份新的整页内容，其余照旧 */
    fun asPage(text: String): EvalContext = page(text, baseUrl, vars, js)

    override fun toString(): String = "EvalContext(baseUrl=$baseUrl, page=$isPage)"

    companion object {
        /** [copy] 里「元素不变」的记号；只比引用，永远不会被当成真元素用 */
        private val KEEP = Element("keep")

        /**
         * 整页内容：原文进 [json]，文档用到才按原文解析（`<?xml` 开头的按 XML，见 [parsePage]）。
         * PUBLICATION：同一个上下文偶尔被两根线程同时碰到，最多各解析一遍，不会拿到半截
         */
        fun page(
            text: String,
            baseUrl: String,
            vars: Map<String, String> = emptyMap(),
            js: JsContext = JsContext(),
        ): EvalContext = EvalContext(
            lazy(LazyThreadSafetyMode.PUBLICATION) { parsePage(text, baseUrl) }, true, text, baseUrl, vars, js,
        )
    }
}

/**
 * 一次抓取链路里的脚本上下文。book/chapter 让脚本读到当前书与章节，
 * scriptVars 是 java.put/java.get 的变量表（Legado 里目录→正文传参极常用）。
 */
data class JsContext(
    /** 书源标识，脚本里的 source.getKey() / source.bookSourceUrl */
    val sourceKey: String = "",
    /** 脚本里 `source.…` 读得到的来源字段（名字、说明、登录脚本、规则集…）：不少来源把公用函数写在说明、登录脚本里，规则开头 eval 它 */
    val sourceFacts: com.radium.inkwell.core.source.js.SourceFacts = com.radium.inkwell.core.source.js.SourceFacts(),
    val book: com.radium.inkwell.core.source.js.BookBridge =
        com.radium.inkwell.core.source.js.BookBridge(),
    val chapter: com.radium.inkwell.core.source.js.ChapterBridge =
        com.radium.inkwell.core.source.js.ChapterBridge(),
    /** java.put / java.get 的变量表 */
    val scriptVars: MutableMap<String, String> = ConcurrentHashMap(),
    /** 源的公共脚本库（阅读的 jsLib）：规则、模板、地址里的脚本都能调它定义的函数 */
    val jsLib: String? = null,
    val loginSessionId: String? = null,
)

/** 规则求值器；正则按 pattern 缓存预编译；scriptRuntime 为空时 js 规则报不支持 */
class RuleEvaluator(
    private val scriptRuntime: com.radium.inkwell.core.source.js.ScriptRuntime? = null,
    /** 书源脚本的 HTTP 出口（java.ajax/get/post、cookie 读写）；不注入则这些方法返回空 */
    private val jsHttp: com.radium.inkwell.core.source.js.JsHttp? = null,
    private val sessionStore: SourceSessionStore? = null,
) {

    private val jsCache = com.radium.inkwell.core.source.js.JsCache()
    private val loginCaches = ConcurrentHashMap<String, com.radium.inkwell.core.source.js.JsCache>()

    /** 书源级 KV（source.put/get），按书源留存，跨抓取链路可见 */
    private val sourceStores =
        ConcurrentHashMap<Pair<String, String?>, MutableMap<String, String>>()

    /** 每个来源一把，见 [runLogin] */
    private val loginLocks = ConcurrentHashMap<String, Any>()

    private val regexCache = object : LinkedHashMap<String, Regex>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Regex>?): Boolean =
            size > 256
    }
    private fun regexOf(pattern: String): Regex = synchronized(regexCache) {
        regexCache.getOrPut(pattern) { Regex(pattern) }
    }

    /**
     * 给书源正则套上和净化同一道预算关卡。
     *
     * 规则里的正则（`##广告##`、`:regex`）和净化规则一样来自用户导入的第三方书源，
     * 一样能写出灾难性回溯。而回溯既不抛异常也不理会线程中断，`withTimeout` 对它无效 ——
     * 唯一的出口是在取字符时检查预算（见 [GuardedText]）。净化侧已经这么做了，这里从前没有：
     * 一条病态正则碰上长正文就把 IO 线程永久钉死，退出页面也停不下来。
     */
    private fun guarded(text: String): CharSequence = GuardedText(text, Budget())

    /** 正则超预算 = 这条规则没匹配上。降级交由调用方，超时本身不该外泄成"书源坏了" */
    private fun <T> withRegexBudget(pattern: String, fallback: T, block: () -> T): T =
        try {
            guardedRegex(pattern, block)
        } catch (_: RegexBudgetExceeded) {
            fallback
        }

    /**
     * 一次正则操作交给 [RegexWatchdog]：真机（ICU）上 [GuardedText] 拦不住回溯，
     * 只能让调用方别陪着卡死。本进程内超时过的 pattern 直接按超时处理，不再钉死新线程。
     */
    private fun <T> guardedRegex(pattern: String, block: () -> T): T {
        if (RegexWatchdog.isPoisoned(pattern)) throw RegexBudgetExceeded()
        return RegexWatchdog.run(current = { pattern }, block = block)
    }

    private val jsonConf: Configuration =
        Configuration.builder().options(Option.SUPPRESS_EXCEPTIONS).build()

    /** 求值为节点列表（list 规则用）；每个节点携带原上下文的 baseUrl/vars */
    fun evalToNodes(node: RuleNode, ctx: EvalContext): List<EvalContext> = when (node) {
        is HtmlSelection ->
            ctx.element?.let(node.selection::elements).orEmpty().map { ctx.copy(element = it, json = null) }
        is InferredSelection -> evalToNodes(if (isJsonContext(ctx)) node.json else node.html, ctx)
        is JsonInterpolation -> evalToNodes(node.path, ctx)
        is TemplateValue -> evalNativeTemplate(node.template, ctx, keepMissing = false)
            ?.takeIf { it.isNotBlank() }
            ?.let { listOf(ctx.copy(element = null, json = it)) }.orEmpty()
        // A bare @get in a list can become a dynamic selector. Only string extraction compiles it.
        is StoredSourceVariable -> error("A stored variable requires string extraction")
        is RuleNode.Legado -> bareJsonPath(node.rule, ctx)
            ?.let { path -> evalToNodes(LegadoRuleAnalyzer.analyzeAsJson(node.rule) ?: RuleNode.JsonPath(path), ctx) }
            ?: implicitXPath(node.rule, ctx)
                ?.let { path -> xpathNodes(withGetVars(path, ctx), ctx).map { ctx.copy(element = it, json = null) } }
            ?: ctx.element
                ?.let { LegadoSelector.elements(it, withGetVars(node.rule, ctx)) }
                ?.map { ctx.copy(element = it, json = null) }
                .orEmpty()
        is RuleNode.XPath -> xpathNodes(node.path, ctx).map { ctx.copy(element = it, json = null) }
        is RuleNode.JsonPath -> when (val r = readJsonPath(node.path, ctx)) {
            null -> emptyList()
            is List<*> -> r.filterNotNull().map { ctx.copy(element = null, json = it) }
            else -> listOf(ctx.copy(element = null, json = r))
        }
        is RuleNode.RegexRule ->
            regexMatches(node.pattern, ctx).map { ctx.copy(element = null, json = RegexGroups(it)) }
        is RuleNode.Literal ->
            expandTemplate(node.template, ctx)
                .takeIf { it.isNotBlank() }
                ?.let { listOf(ctx.copy(element = null, json = it)) }
                ?: emptyList()
        is RuleNode.Js -> evalJsList(node.script, ctx)
        is RuleNode.Fallback ->
            node.options.firstNotNullOfOrNull { o ->
                evalToNodes(o, ctx).takeIf { it.isNotEmpty() }
            } ?: emptyList()
        is RuleNode.Concat -> node.parts.flatMap { evalToNodes(it, ctx) }
        is RuleNode.Interleave -> interleave(node.parts.map { evalToNodes(it, ctx) })
        // 列表规则也可能带管道：`div@html<js>过滤</js>`（Js 段）、`<js>…</js>尾规则`（Rule 段）、
        // `##广告##`（正则替换）。从前这里直接 evalToNodes(source) 把 ops 全丢了 —— bookList/
        // chapterList 写成这类形态就得空列表。改为先走字符串管道求值（ops 在里面执行），
        // 再把每个产物按 Js 分支同样的逻辑转回节点（HTML→子元素 / JSON→条目 / 其余→标量）。
        is RuleNode.Pipe -> wholeListPipe(node, ctx)
            ?: tailRuleNodes(node, ctx)
            ?: evalToStrings(node, ctx).flatMap { stringToNodes(it, ctx) }
    }

    /**
     * 列表规则以一条规则收尾的管道（`<js>…</js>\n.list li`、`<js>…</js>\n//item`）：照 Legado 的 getElements，
     * 前面各段的产物当一份**新内容**，最后那条规则在它上面取**节点**。
     *
     * 从前整条管道先求成字符串、再把字符串转回节点：尾规则是 CSS 的，不带 `@text` 的选择器求不出字符串，列表直接为空；
     * 是 XPath 的，取到的是各项的文字，后面的书名、链接规则落在纯文本上，一个也取不到。
     * 搜索和目录规则中常见这种写法。
     * JSON 收尾的（`<js>…</js>$.data.list`）原来那条路是对的，走这里结果一样，只是少序列化一遍。
     */
    private fun tailRuleNodes(node: RuleNode.Pipe, ctx: EvalContext): List<EvalContext>? {
        val last = node.ops.lastOrNull() as? PipeOp.Rule ?: return null
        val tail = runCatching { LegadoRuleAnalyzer.analyze(last.rule) }.getOrNull() ?: return null
        val contents = node.ops.dropLast(1)
            .fold(evalToStrings(node.source, ctx)) { acc, op -> applyOp(op, acc, ctx) }
            .filter { it.isNotEmpty() }
        return contents.flatMap { s ->
            runCatching { evalToNodes(tail, contentContext(s, ctx)) }.getOrDefault(emptyList())
        }
    }

    /** 上一步的产物（一段 HTML / XML / JSON）当新内容：文档与原文同时带着，同页面上下文（文档用到才解析） */
    private fun contentContext(text: String, ctx: EvalContext): EvalContext = ctx.asPage(text)

    /**
     * 列表规则接脚本：照 Legado 的 getElements，脚本拿到的是前面选出的**整组**（JSON 见 [wholeJsonPipe]，元素见 [wholeElementPipe]）。
     * 不是这种形态（没有脚本段、一条都没取到、JSON 和元素混着）返回 null，照旧逐条
     */
    private fun wholeListPipe(node: RuleNode.Pipe, ctx: EvalContext): List<EvalContext>? {
        if (node.ops.none { it is PipeOp.Js }) return null
        val items = evalToNodes(node.source, ctx)
        return when {
            items.isEmpty() -> null
            items.all { it.element == null } -> wholeJsonPipe(node, items, ctx)
            items.all { it.element != null } -> wholeElementPipe(node, items, ctx)
            else -> null
        }
    }

    /**
     * JSON 列表后面接脚本的管道（`$.data.list[*]<js>…</js>$.[*]`）：照 Legado 的 getElements，
     * 脚本拿到的是**整组**结果（这里是一段 JSON 数组），后面的段也作用在脚本的返回值上。
     *
     * 从前逐条喂：每一条单独过脚本、再单独跑 `$.[*]`，一个对象的十来个字段各成一条 —— 晋江书单 100 个书单
     * 变成 1049 条全是空标题的「文章」。
     */
    private fun wholeJsonPipe(node: RuleNode.Pipe, items: List<EvalContext>, ctx: EvalContext): List<EvalContext> {
        val whole = jsonText(items.map { it.json })
        return node.ops.fold(listOf(whole)) { acc, op -> applyOp(op, acc, ctx) }
            .filter { it.isNotEmpty() }
            .flatMap { stringToNodes(it, ctx) }
    }

    /**
     * 元素列表接脚本（`class.tr3 tac` 换行接 `@js:list=result.toArray()…`、`.grid tr!0` 换行接 `<js>result.toArray().slice(0, 3).map(el => …)</js>`）：
     * 照 Legado 的 getElements，脚本拿到的 `result` 是选择器选出的**整组元素**（阅读那边是 Java 的 List），
     * 交回元素、元素数组、JSON 或一段 HTML，都按列表展开；脚本后面还有一条规则的，在脚本的产物上取节点。
     *
     * 从前一个个元素转成字符串逐条喂进去：`result.toArray()` 是 undefined，这类搜索、目录全空
     * （656 个来源里 23 个这么写，饭饭论坛、八一中文、冷冷文学、海棠书屋……）。
     * 只在紧跟选择器的就是脚本（后面至多再接一条规则）时走这里；别的形态返回 null 照旧逐条。
     * 选择器一个都没选到的（`class.book@html` 这种把提取器写进列表规则的）到不了这里，见 [wholeListPipe]
     */
    private fun wholeElementPipe(node: RuleNode.Pipe, items: List<EvalContext>, ctx: EvalContext): List<EvalContext>? {
        val js = node.ops.firstOrNull() as? PipeOp.Js ?: return null
        val tail = when (node.ops.size) {
            1 -> null
            2 -> (node.ops[1] as? PipeOp.Rule)?.let { runCatching { LegadoRuleAnalyzer.analyze(it.rule) }.getOrNull() } ?: return null
            else -> return null
        }
        val elements = com.radium.inkwell.core.source.js.JsElements(items.map { it.element!! })
        val value = runScript(ctx, elements) { runtime, bindings ->
            runtime.evalForList(scriptOf(js.script, ctx), bindings, ctx.js.jsLib)
        }
        val nodes = when (value) {
            null -> emptyList()
            is com.radium.inkwell.core.source.js.ScriptValue.Nodes -> value.elements.map { ctx.copy(element = it, json = null) }
            is com.radium.inkwell.core.source.js.ScriptValue.Text -> {
                val text = value.text?.takeIf { it.isNotEmpty() } ?: return emptyList()
                if (tail != null) return runCatching { evalToNodes(tail, contentContext(text, ctx)) }.getOrDefault(emptyList())
                stringToNodes(text, ctx)
            }
        }
        // 脚本交回元素、后面又接一条规则（脚本之后换行写 `@css:a`）：规则落在每个元素上
        return if (tail == null) nodes else nodes.flatMap { runCatching { evalToNodes(tail, it) }.getOrDefault(emptyList()) }
    }

    /**
     * 把一段字符串产物（JS/管道输出）转成节点列表：
     * - `<…` 当 HTML 解析，取顶层子元素（列表规则常靠 JS 生成一段 HTML 再逐项抽取）
     * - `[…` 当 JSON 数组，**展开成逐条目节点**（Legado 对 NativeArray 同样展开；否则 `$.name`
     *   之类字段规则会落在整个数组上而非各条目）
     * - `{…` 当 JSON 对象整体进 json 上下文
     * - 其余当标量文本
     */
    private fun stringToNodes(out: String, ctx: EvalContext): List<EvalContext> {
        val t = out.trim()
        return when {
            t.isEmpty() -> emptyList()
            t.startsWith("[") -> expandJsonArray(t, ctx)
            t.startsWith("{") -> listOf(ctx.copy(element = null, json = t))
            // 整份 XML（脚本原样交回一份 feed）没有 body，取根下的元素
            isXmlText(t) -> parsePage(t, ctx.baseUrl).children().map { ctx.copy(element = it, json = null) }
            t.startsWith("<") -> htmlFragment(t).map { ctx.copy(element = it, json = null) }
            else -> listOf(ctx.copy(element = null, json = t))
        }
    }

    /**
     * 脚本拼出来的一段 HTML → 顶层元素。表格的行、格（`<tr>…`、`<td>…`）放进 body 里解析，会被 HTML 解析器整个拆掉，
     * 只剩格子里的字和链接，`td:nth-of-type(1) a@text` 这种列规则一个也取不到；按它们该在的位置（表体、行）解析才留得住
     */
    private fun htmlFragment(html: String): List<Element> {
        val context = when (FIRST_TAG.find(html)?.groupValues?.get(1)?.lowercase()) {
            "tr" -> "tbody"
            "td", "th" -> "tr"
            "tbody", "thead", "tfoot", "caption", "colgroup" -> "table"
            "option", "optgroup" -> "select"
            else -> return Jsoup.parse(html).body().children()
        }
        return org.jsoup.parser.Parser.parseFragment(html, Element(context), "").filterIsInstance<Element>()
    }

    /** 把 JSON 数组文本解析后展开成逐条目节点；解析失败则整段作单个 json 上下文兜底。 */
    private fun expandJsonArray(jsonArrayText: String, ctx: EvalContext): List<EvalContext> =
        when (val parsed = runCatching { jsonConf.jsonProvider().parse(jsonArrayText) }.getOrNull()) {
            is List<*> -> parsed.filterNotNull().map { ctx.copy(element = null, json = it) }
            else -> listOf(ctx.copy(element = null, json = jsonArrayText))
        }

    /** 求值为字符串列表；空串结果被丢弃 */
    fun evalToStrings(node: RuleNode, ctx: EvalContext): List<String> = when (node) {
        is HtmlSelection -> ctx.element?.let(node.selection::strings).orEmpty()
        is InferredSelection -> evalToStrings(if (isJsonContext(ctx)) node.json else node.html, ctx)
        is JsonInterpolation -> evalNativeTemplate(node.template, ctx, keepMissing = true)?.let(::listOf)
            ?: when (val path = node.path) {
                is RuleNode.JsonPath -> jsonToStrings(readJsonPath(path.path, ctx))
                else -> evalToStrings(path, ctx)
            }
        is TemplateValue -> evalNativeTemplate(node.template, ctx, keepMissing = false)
            ?.takeIf { it.isNotEmpty() }?.let(::listOf).orEmpty()
        is StoredSourceVariable -> ctx.js.scriptVars[node.name]?.takeIf { it.isNotEmpty() }?.let(::listOf).orEmpty()
        is RuleNode.Legado -> regexGroupRule(node.rule, ctx) ?: run {
            val resolved = withGetVars(node.rule, ctx)
            // `@get:{n}` 整段就是取值（init 里 @put 之后的 name/author 常这么写）。
            // 代入后再当选择器会去找名为「魔道修真」的标签，必然空。
            if (isBareGetRule(node.rule)) {
                if (resolved.isEmpty()) emptyList() else listOf(resolved)
            } else {
                bareJsonPath(node.rule, ctx)?.let { path ->
                    expandInnerJson(node.rule, ctx)?.let { listOf(it) }
                        ?: LegadoRuleAnalyzer.analyzeAsJson(node.rule)?.let { evalToStrings(it, ctx) }
                        ?: jsonToStrings(readJsonPath(path, ctx))
                }
                    ?: implicitXPath(node.rule, ctx)?.let { xpathStrings(resolved, ctx) }
                    ?: ctx.element?.let { LegadoSelector.strings(it, resolved) }.orEmpty()
            }
        }
        is RuleNode.XPath -> xpathStrings(node.path, ctx)
        is RuleNode.JsonPath -> expandInnerJson(node.path, ctx)?.let { listOf(it) }
            ?: jsonToStrings(readJsonPath(node.path, ctx))
        is RuleNode.RegexRule -> regexExtract(node.pattern, ctx)
        is RuleNode.Literal ->
            expandTemplate(node.template, ctx).let { if (it.isEmpty()) emptyList() else listOf(it) }
        is RuleNode.Js ->
            evalJs(node.script, ctx)?.takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
        is RuleNode.Fallback ->
            node.options.firstNotNullOfOrNull { o ->
                evalToStrings(o, ctx).takeIf { list -> list.any { it.isNotBlank() } }
            } ?: emptyList()
        is RuleNode.Concat -> node.parts.flatMap { evalToStrings(it, ctx) }
        is RuleNode.Interleave -> interleave(node.parts.map { evalToStrings(it, ctx) })
        is RuleNode.Pipe ->
            node.ops.fold(evalToStrings(node.source, ctx)) { acc, op -> applyOp(op, acc, ctx) }
                .filter { it.isNotEmpty() }
    }

    /**
     * JSON 内容上的单花括号内嵌规则 `{$.x}`：`/books?bookId={$.bookId}`、
     * `https://…/{$.bookId}_{$.chapterId}.txt?md5={$.content_md5}`、`@json:{$.classname}`。
     * 同 Legado 的 AnalyzeByJSonPath.getString：先把每处 `{$.…}` 换成它的值，值为空的那处原样留着；
     * 一处都没换成功返回 null，调用方再把整条规则当 JSONPath 读。
     *
     * 从前只认双花括号 `{{$.x}}`：这种写法被当成 Jsoup 选择器拿去选 JSON，书的地址、章节地址全空 ——
     * 悦读、红薯、米读看书这几个接口源一本书都搜不到、目录一章都没有。只在 JSON 上下文里展开，同 Legado（HTML 页面上不认）。
     */
    private fun expandInnerJson(rule: String, ctx: EvalContext): String? {
        var at = rule.indexOf("{$.")
        if (at < 0) return null
        val out = StringBuilder()
        var from = 0
        while (at >= 0) {
            val close = jsonBraceClose(rule, at)
            if (close < 0) break
            val value = nestedJsonRule(rule.substring(at + 1, close), ctx)
            if (value.isNotEmpty()) {
                out.append(rule, from, at).append(value)
                from = close + 1
            }
            at = rule.indexOf("{$.", if (value.isNotEmpty()) from else at + 3)
        }
        if (from == 0) return null
        return out.append(rule, from, rule.length).toString()
    }

    /**
     * 不带前缀、以单个 `/` 开头的规则是 XPath（`/a/p[1]/text()`、`/a/@href`，相对当前条目），同 Legado 的判定顺序：
     * 内容是 JSON 的先走 JSONPath（[bareJsonPath] 在前面），其次 `/` 开头的走 XPath，剩下的才是 Jsoup。
     * `//` 开头的分析阶段就认成了 [RuleNode.XPath]，到不了这里。
     *
     * 从前只认 `//`：单斜杠的整条交给 Jsoup，选择器没有以 `/` 开头的写法，一律空 —— 飘天文学搜到十本、书名书链全空。
     */
    private fun implicitXPath(rule: String, ctx: EvalContext): String? =
        rule.takeIf { ctx.element != null && it.startsWith("/") }

    /**
     * 模板里的 JSONPath 规则（`{{$.recommend_count||$.booknum}}`、`{{$.tags[*]##\n##•}}`）：照 Legado 的 getString
     * 当一条完整规则求值 —— `||` / `&&` / `%%` / `##` 都认；多条结果先用换行连起来，`##` 替换作用在连好的整串上
     * （所以 `##\n##•` 能把标签连成「言情•古代」）。
     *
     * 从前把整段当一条裸 JSONPath：`$.recommend_count||$.booknum` 匹配不到任何东西，晋江书单的「12 本 345 收藏」
     * 成了「本 收藏」；多条结果也只取第一条。
     */
    private fun nestedJsonRule(body: String, ctx: EvalContext): String =
        nestedJsonValue(LegadoRuleAnalyzer.analyze(body), ctx)

    private fun nestedJsonValue(node: RuleNode, ctx: EvalContext): String {
        if (node is RuleNode.Pipe && node.ops.all { it is PipeOp.RegexReplace || it is PipeOp.RegexReplaceFirst }) {
            val joined = evalToStrings(node.source, ctx).joinToString("\n")
            if (joined.isEmpty()) return ""
            return node.ops.fold(listOf(joined)) { acc, op -> applyOp(op, acc, ctx) }.firstOrNull().orEmpty()
        }
        return evalToStrings(node, ctx).joinToString("\n")
    }

    private fun evalNativeTemplate(template: NativeTemplate, ctx: EvalContext, keepMissing: Boolean): String? {
        val out = StringBuilder()
        var from = 0
        for ((start, end, expression) in template.bindings) {
            val value = when (expression) {
                NativeTemplate.Expression.BaseUrl -> ctx.baseUrl
                is NativeTemplate.Expression.Json -> nestedJsonValue(expression.node, ctx)
                is NativeTemplate.Expression.Html -> evalToStrings(expression.node, ctx).firstOrNull().orEmpty()
            }
            if (keepMissing && value.isEmpty()) continue
            out.append(template.text, from, start).append(value)
            from = end
        }
        if (keepMissing && from == 0) return null
        return out.append(template.text, from, template.text.length).toString()
    }

    /** `%%`：各段结果轮流取一条（a1、b1、a2、b2…），短的取完就跳过（同 Legado） */
    private fun <T> interleave(lists: List<List<T>>): List<T> {
        val out = ArrayList<T>(lists.sumOf { it.size })
        val longest = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) lists.forEach { l -> l.getOrNull(i)?.let(out::add) }
        return out
    }

    /** 求值为单个字符串；多条结果用换行拼接，空结果返回 null */
    fun evalToString(node: RuleNode, ctx: EvalContext): String? =
        evalToStrings(node, ctx).takeIf { it.isNotEmpty() }?.joinToString("\n")

    // ---- xpath ----

    /**
     * XPath 由 JsoupXpath 求值。Legado 的 @XPath 规则直接用它，语义一致。
     * 选择器非法或不匹配时返回空 —— 书源里手写的 XPath 质量参差，不该拖垮整条链路。
     *
     * 从已有 Element 建 JXNode，不要 `outerHtml()` 再整页重解析：那是把同一棵 DOM
     * 再序列化+解析一遍，长正文上既吃内存又吃 CPU。
     */
    private fun xpathNodes(path: String, ctx: EvalContext): List<Element> {
        val el = ctx.element ?: return emptyList()
        return runCatching {
            xpathSel(el, path).mapNotNull { if (it.isElement) it.asElement() else null }
        }.getOrDefault(emptyList())
    }

    private fun xpathStrings(path: String, ctx: EvalContext): List<String> {
        val el = ctx.element ?: return emptyList()
        return runCatching {
            xpathSel(el, path)
                .map { if (it.isElement) it.asElement().text() else it.asString() }
                .filter { it.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    private fun xpathSel(el: Element, path: String): List<org.seimicrawler.xpath.JXNode> =
        org.seimicrawler.xpath.JXNode.create(el).sel(path)

    // ---- json ----

    /**
     * 纯 JSON 上下文（列表里的一条 JSON、脚本吐出来的对象）上的裸字段名：`title`、`data.list[*]`。
     * Legado 对 JSON 内容默认按 JSONPath 求值，jayway 自己会补上 `$.`；我们默认交给 Jsoup，上下文里又没有元素，
     * 直接交给 Jsoup 会丢掉标题和链接。
     * 有元素的上下文（HTML 页面）、`@` 开头的、带模板的不动。
     */
    private fun bareJsonPath(rule: String, ctx: EvalContext): String? {
        // 页面一级的上下文同时带着 Jsoup 文档和原文（BookSourceEngine.pageContext）：原文本身是 JSON 才按 JSONPath 走，
        // 同 Legado 的 isJSON —— 内容是 JSON 时，不带前缀的规则一律是 JSONPath（Jayway 自己补 `$.`）。
        // 从前这一级只认 `$.` 开头的：接口源把列表写成 `data.books`、详情 init 写成 `data.book`，
        // 被当成 CSS 选择器去 HTML 里找，一个节点都没有（七猫的接口源搜索、详情全空）
        // 先看原文：原文是 JSON 就用不着文档，别为了这句判断把整页解析一遍（见 EvalContext.page）
        if (!isJsonContext(ctx)) return null
        if (rule.isBlank() || rule.startsWith("@") || rule.contains("{{")) return null
        return "$." + rule.trim()
    }

    private fun isJsonContext(ctx: EvalContext): Boolean {
        val json = ctx.json ?: return false
        return (json is String && looksLikeJson(json)) || ctx.element == null
    }

    /** 同 Legado 的 `String.isJson()`：去掉首尾空白后由 `{…}` 或 `[…]` 包住。只看两头，不为判断复制几 MB 的响应体 */
    private fun looksLikeJson(text: String): Boolean {
        val first = text.indexOfFirst { !it.isWhitespace() }
        if (first < 0) return false
        val last = text.indexOfLast { !it.isWhitespace() }
        return (text[first] == '{' && text[last] == '}') || (text[first] == '[' && text[last] == ']')
    }

    private fun readJsonPath(path: String, ctx: EvalContext): Any? {
        val doc = ctx.json ?: return null
        val parsed: Any = if (doc is String) {
            parseJsonCached(doc) ?: return null // 非 JSON 内容视为不匹配
        } else {
            doc
        }
        return try {
            JsonPath.using(jsonConf).parse(parsed).read<Any?>(path)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 最近解析过的 JSON 文本 → 解析结果，按**同一个 String 实例**认。
     *
     * 一页的上下文里 json 就是响应体那一个串（[BookSourceEngine] 的 pageContext）。详情接口常把整本目录
     * 一起返回（0.5–2MB），书名、作者、简介、目录地址……从前每个字段都把整份 JSON 重新解析一遍；
     * 目录页、正文页也至少两遍（列表规则 + 下一页规则）。按实例认而不是按内容：比内容就得再扫一遍全文，
     * 而不同页面的串不会是同一个实例。解析失败的也记下（[NOT_JSON]），免得每个字段再失败一次。
     *
     * 键是弱引用（WeakHashMap，命中时先比的是 ==）：页面上下文一丢，响应体那个串没人引用了，
     * 这条连同解析树一起被回收 —— 求值器是单例，从前封顶 [PARSED_JSON_KEEP] 条的强引用会把最后几页的
     * 解析树（原文的好几倍大）一直攥到进程结束。解析树里没有指回原文的引用，拴不住键。
     * 条数照样封顶，防一条抓取链路里同时活着太多页。跨线程共享：解析结果只读，没人改它。
     */
    private val parsedJson = java.util.WeakHashMap<String, Any>()

    private fun parseJsonCached(text: String): Any? {
        // 小串（列表项、正则抠出来的片段）每次都是新实例，进缓存只会把整页那份挤出去；它们解析起来也快
        if (text.length < PARSED_JSON_MIN_CHARS) {
            return runCatching { jsonConf.jsonProvider().parse(text) }.getOrNull()
        }
        val hit = synchronized(parsedJson) { parsedJson[text] }
        val parsed = hit ?: (runCatching { jsonConf.jsonProvider().parse(text) }.getOrNull() ?: NOT_JSON).also {
            synchronized(parsedJson) {
                if (parsedJson.size >= PARSED_JSON_KEEP) parsedJson.clear()
                parsedJson[text] = it
            }
        }
        return parsed.takeIf { it !== NOT_JSON }
    }

    private fun jsonToStrings(value: Any?): List<String> = when (value) {
        null -> emptyList()
        is List<*> -> value.filterNotNull().map { scalarString(it) }.filter { it.isNotEmpty() }
        else -> listOf(scalarString(value)).filter { it.isNotEmpty() }
    }

    /**
     * jayway 读出来的对象/数组是 LinkedHashMap / List，`toString()` 得到的是 `{id=1, name=x}` ——
     * 不是 JSON。`$.data.list[*]` 的条目交给 `<js>JSON.parse(result).title</js>`、`:regex`、`$.obj`
     * 取整个对象，拿到的都是这种半截东西。对象/数组一律序列化成真正的 JSON 文本。
     */
    private fun scalarString(v: Any): String = when (v) {
        is String -> v
        is Map<*, *>, is List<*> -> jsonText(v)
        else -> v.toString()
    }

    // ---- regex ----

    /**
     * 列表规则是整体正则（`:href="(/book/[^"]+)"[^>]*>([^<]+)`，阅读的 AllInOne）：每个匹配一项，**全部分组**都留着，
     * 字段规则用 `$1` `$2` 取（[regexGroupRule]）。从前每项只留第 1 组的文字，`$2` 一律取空 ——
     * 爱丽丝书屋、978 小说的目录有上千项，书名全是空的，一章都没有。
     */
    private fun regexMatches(pattern: String, ctx: EvalContext): List<List<String>> {
        val target = contextText(ctx)
        if (target.isEmpty()) return emptyList()
        val regex = runCatching { regexOf(pattern) }.getOrElse { return emptyList() }
        return withRegexBudget(pattern, emptyList()) {
            regex.findAll(guarded(target)).map { it.groupValues }.toList()
        }
    }

    /**
     * 整体正则列表里的一项（[regexMatches]）上，带 `$1` `$2`（一到两位数字）的字段规则：同阅读的 makeUpRule，
     * 每处换成那一组的文字，其余照抄 —— `$2$3`、`https://…/content/$1`、`$5,$7,$10`。没有那一组的换成空。
     * 当前项不是正则分组、规则里也没有 `$n` 的返回 null，照常求值。
     */
    private fun regexGroupRule(rule: String, ctx: EvalContext): List<String>? {
        val groups = (ctx.json as? RegexGroups)?.values ?: return null
        if (!GROUP_REF.containsMatchIn(rule)) return null
        val filled = GROUP_REF.replace(rule) { m -> groups.getOrNull(m.groupValues[1].toInt()).orEmpty() }
        return if (filled.isEmpty()) emptyList() else listOf(filled)
    }

    private fun regexExtract(pattern: String, ctx: EvalContext): List<String> {
        val target = contextText(ctx)
        if (target.isEmpty()) return emptyList()
        // 书源里写坏的正则（Legado 认 ICU 语法，JVM 不一定认）编译会抛 PatternSyntaxException。
        // 下面的预算关卡只接 RegexBudgetExceeded，不兜这一种 —— 于是它会绕过分析器
        // 「永不抛错、降级为空」的承诺，直接把整章正文打成加载失败。按「未匹配」处理。
        val regex = runCatching { regexOf(pattern) }.getOrElse { return emptyList() }
        return withRegexBudget(pattern, emptyList()) {
            regex.findAll(guarded(target))
                .map { m -> if (m.groupValues.size > 1) m.groupValues[1] else m.value }
                .filter { it.isNotEmpty() }
                .toList()
        }
    }

    /**
     * 规则里的字面量模板。与 Legado 对齐两点：
     * - {{$.x}} 在当前页的 JSON 上求值（JSON API 型书源常这样拼目录地址）
     * - {{baseUrl}} 是当前页地址，不是站点根 —— 例如 {{baseUrl}}/catalog/ 依赖前者
     */
    /**
     * 展开规则/地址里的 `{{}}`。
     *
     * Legado 的语义（AnalyzeRule.makeUpRule）：内容以 `@` / `$.` / `$[` / `//` 开头 →
     * 当**嵌套规则**递归求值；否则 → 当 **JS 表达式**跑。我们从前只认 baseUrl 和 JSONPath，
     * 其余一律报「不支持」，光这一条就卡掉了 58 个书源。
     *
     * 用括号配对扫描而非正则：JS 表达式里会出现 `}` 与 `|`，正则切不干净。
     */
    /**
     * 地址本身就是 JS：`<js>…</js>` 或 `@js:…`，脚本的返回值才是真正的地址。
     * 26 个书源里有 10 个这么写（起点、69书吧、思路客…），从前我们把整串当字面路径发出去，
     * 于是请求打到 `站点/@js:url=%22https://…`，一律 404/403 —— 换源「找不到这本书」多半死在这。
     *
     * 与 Legado 的 analyzeJs 一致：多段 js 依次求值，上一段的结果作为下一段的 `result` 输入。
     * 返回 null 表示这条地址不含 JS。
     */
    fun evalUrlJs(url: String, ctx: EvalContext, onKey: ((String) -> Unit)? = null): String? {
        // 入口判据用 contains("@js:") 而非仅 trimStart().startsWith：`头@js:脚本` 的中缀写法
        // （如 `https://a.com/s@js:result+'&p=1'`）同样是 JS 地址，Legado 里 @js: 可出现在任意位置。
        if (!url.contains("<js>", ignoreCase = true) && !url.contains("@js:", ignoreCase = true)) {
            return null
        }
        var result = url
        var start = 0
        var found = false
        for (m in URL_JS.findAll(url)) {
            found = true
            if (m.range.first > start) {
                // 头片段（两段 JS 之间或首段 JS 之前的文本）：把其中的 @result 替换成当前结果后，
                // 整体**取代** result，作为下一段脚本的输入 —— 这是 Legado analyzeJs 的语义。
                // 从前这里是 `result += 头片段`，等于把整条原始 URL 连同头一起喂给脚本再拼接，
                // 于是 `https://a.com/s<js>result</js>` 会把整串塞回去，得到一堆垃圾地址。
                val head = url.substring(start, m.range.first).trim()
                if (head.isNotEmpty()) result = head.replace("@result", result)
            }
            val script = m.groupValues[1].ifEmpty { m.groupValues[2] }
            val evaluated = runScript(ctx, result) { runtime, bindings ->
                val value = if (onKey == null) runtime.eval(script, bindings, ctx.js.jsLib)
                    else runtime.evalSearchUrl(script, bindings, ctx.js.jsLib, onKey)
                // 有些地址以仅在第一页清空变量的脚本开头。翻页时脚本正常返回 undefined，
                // 后面的独立地址仍然生效。脚本抛错或地址依赖 @result 时不能当成成功。
                value ?: "".takeIf {
                    val tail = url.substring(m.range.last + 1).trim()
                    m.range.first == 0 && tail.isNotEmpty() && !tail.startsWith(',') &&
                        "@result" !in tail && !URL_JS.containsMatchIn(tail)
                }
            }
            result = evaluated ?: throw SourceException("地址脚本执行失败")
            start = m.range.last + 1
        }
        if (!found) return null
        if (url.length > start) {
            val tail = url.substring(start).trim()
            if (tail.isNotEmpty()) result = tail.replace("@result", result)
        }
        return result
    }

    fun expandTemplate(templateRaw: String, ctx: EvalContext): String {
        // @get:{k} 与 {{}} 都可能出现在同一条规则/地址里，先取变量再展开模板
        val template = withGetVars(templateRaw, ctx)
        if (!template.contains("{{")) return template
        val out = StringBuilder()
        var i = 0
        while (i < template.length) {
            val start = template.indexOf("{{", i)
            if (start < 0) {
                out.append(template, i, template.length)
                break
            }
            out.append(template, i, start)
            val end = LegadoRuleAnalyzer.templateEnd(template, start)
            if (end < 0) { // 没配对上，原样留着
                out.append(template, start, template.length)
                break
            }
            out.append(evalTemplateExpr(template.substring(start + 2, end - 2).trim(), ctx))
            i = end
        }
        return out.toString()
    }

    private fun evalTemplateExpr(body: String, ctx: EvalContext): String {
        // 我们自己产出的编码模板：{{keyword|encode:gbk}}（搜索地址要按站点编码转关键词）
        val pipeAt = body.indexOf('|')
        if (pipeAt > 0) {
            val name = body.substring(0, pipeAt).trim()
            val pipe = body.substring(pipeAt + 1).trim()
            if (pipe == "encode" || pipe.startsWith("encode:")) {
                val v = varValue(name, ctx)
                val cs = if (pipe == "encode") Charsets.UTF_8 else charsetOf(pipe.removePrefix("encode:"))
                // 空格写成 %20：查询串、路径、表单里都是空格；`+` 在表单体里还会被发送前的按字段编码当成没编码的字再转一遍
                return URLEncoder.encode(v, cs.name()).replace("+", "%20")
            }
        }
        // 嵌套规则（Legado：@ / $. / $[ / // 开头）
        if (body.startsWith("$.") || body.startsWith("$[")) return nestedJsonRule(body, ctx)
        if (body.startsWith("//")) return "" // XPath，暂不支持
        if (body.startsWith("@")) {
            return evalToStrings(RuleNode.Legado(body), ctx).firstOrNull().orEmpty()
        }
        // baseUrl 先于 vars 查：vars 里那份是引擎在 varsOf 塞进来的**站点根**，而 Legado
        // （与本文件 KDoc）的 {{baseUrl}} 是**当前页地址**（重定向后的 finalUrl）。从前 vars 先命中，
        // 详情/目录/正文阶段一律解成站点根 —— 与同一条规则 JS 侧拿到的 baseUrl 都对不上。
        // 搜索/发现的 URL 阶段两者本就相同（urlContext 的 baseUrl 就是 source.baseUrl），不受影响。
        if (body == "baseUrl") return ctx.baseUrl
        // 已知变量 / 整数算术（{{(page-1)*20}}）
        ctx.vars[body]?.let { return it }
        evalArithmetic(body, ctx.vars)?.let { return it }
        // 其余按 JS 表达式求值 —— 这是 Legado 的默认分支。
        // 没有注入 JS 引擎时按空串处理：模板里的未知变量不该打死整条规则
        // （js: 原子规则仍会明确报不支持，那才是真的非它不可）。
        if (scriptRuntime == null) return ""
        return runJs(body, ctx, contextText(ctx)).orEmpty()
    }

    /**
     * `@get:{变量名}` 在求值期替换成变量值（Legado 在规则串组装期做同样的事）。
     * 变量由 `@put:{}` / `java.put()` 写入。
     */
    private fun withGetVars(rule: String, ctx: EvalContext): String =
        if (!rule.contains("@get:")) rule
        else GET_VAR.replace(rule) { m -> ctx.js.scriptVars[m.groupValues[1].trim()].orEmpty() }

    private fun isBareGetRule(rule: String): Boolean =
        storedVariableName(rule) != null

    /**
     * `@put:{"k":"规则"}`：每条规则在当前内容上求值，结果存进变量表。
     *
     * spec 按宽松 JSON 解析（键不加引号、单引号都认，见 [parseLenientJsonObject]）：Legado 文档里的写法就是
     * `@put:{bid:"//book/@bid"}`，书源里单引号也常见。
     * 从前按严格 JSON 解析，这两种都解析失败、被静默丢掉，后面的 `@get:{bid}` 永远取空。
     */
    private fun applyPut(spec: String, ctx: EvalContext) {
        val obj = parseLenientJsonObject(spec) ?: return
        for ((key, value) in obj) {
            val ruleText = (value as? kotlinx.serialization.json.JsonPrimitive)?.content ?: continue
            val v = runCatching {
                evalToStrings(LegadoRuleAnalyzer.analyze(ruleText), ctx).firstOrNull()
            }.getOrNull().orEmpty()
            ctx.js.scriptVars[key] = v
        }
    }

    private fun varValue(name: String, ctx: EvalContext): String =
        if (name == "baseUrl") ctx.baseUrl else ctx.vars[name].orEmpty()

    /**
     * 规则当前作用对象的文本形式：`:regex` 匹配它，页面级 `<js>` / `@js:` 的 `result` 也是它。
     *
     * **整页**（以及把上一步产物重新当页面解析的子上下文）同时带着 Jsoup 文档和**原文**，
     * 这时必须给原文 —— Legado 的 `result` 就是响应体字符串本身。从前给的是 `outerHtml()`，
     * 拿到的是 Jsoup 重新序列化过的东西：JSON 接口被包进 `<html><body>`，`JSON.parse(result)`
     * 直接失败、目录为空；文本里的 `& < >` 变成实体，正则抠出来的书名和链接带着 `&amp;`；
     * 引号被规范化、标签被重新缩进，照着网页源码写的正则也对不上。
     *
     * 元素上下文（列表项、选择器结果）没有原文可给，取 outerHtml（可匹配属性与脚本内容）；
     * 其余取 JSON/文本值 —— JSON 对象/数组给序列化后的 JSON 文本，不是 Map 的 toString（见 [scalarString]）。
     */
    private fun contextText(ctx: EvalContext): String {
        val raw = ctx.json as? String
        if (raw != null && ctx.isPage) return raw
        return ctx.element?.outerHtml() ?: raw ?: ctx.json?.let { scalarString(it) } ?: ""
    }

    // ---- 管道 ----

    private fun applyOp(op: PipeOp, list: List<String>, ctx: EvalContext): List<String> = when (op) {
        is PipeOp.RegexReplace -> list.map {
            // 替换串里的 `$` 可能是非法组引用（Legado 书源里屡见），别让它打死整条链路。
            // 超预算（灾难性回溯）一并落在这里：保留原文，等同于这条替换没生效
            runCatching {
                guardedRegex(op.pattern) { regexOf(op.pattern).replace(guarded(it), op.replacement) }
            }.getOrDefault(it)
        }
        is PipeOp.RegexReplaceFirst -> list.map { s ->
            // Legado replaceFirst：取首个匹配、在其匹配区间内替换；未命中则清空（抽取语义）
            // 编译也放进 runCatching：坏正则同样按「未命中」清空，别抛出去
            runCatching {
                replaceLegadoFirstMatch(regexOf(op.pattern), s, op.replacement)
            }.getOrDefault("")
        }
        is PipeOp.Put -> {
            applyPut(op.spec, ctx)
            list // 只有副作用
        }
        is BindSourceVariables -> {
            for ((key, node) in op.rules) {
                ctx.js.scriptVars[key] = runCatching { evalToStrings(node, ctx).firstOrNull() }.getOrNull().orEmpty()
            }
            list
        }
        is PipeOp.Rule -> {
            // 上一步的产物是一段新内容（HTML 或 JSON），在它上面重新求值
            val node = runCatching { LegadoRuleAnalyzer.analyze(op.rule) }.getOrNull()
            if (node == null) list
            else list.flatMap { s ->
                runCatching { evalToStrings(node, contentContext(s, ctx)) }.getOrDefault(emptyList())
            }
        }
        is PipeOp.Js -> scriptOf(op.script, ctx).let { script -> list.mapNotNull { s -> runJs(script, ctx, input = scriptInput(script, s)) } }
    }

    /**
     * 脚本里的 `{{…}}` 先在当前内容上展开，再跑脚本（Legado 的 SourceRule 对脚本段一样拆 `{{}}`）：
     * `<js>"…/getDetail?listid={{$.listid}}"+token</js>` 的 `{{$.listid}}` 是这一条的值。
     * 从前原样留着，链接里就是一串字面的 `{{$.listid}}`，点开必然打不开。
     */
    private fun scriptOf(script: String, ctx: EvalContext): String =
        if (script.contains("{{")) expandTemplate(script, ctx) else script

    // ---- js ----

    /** 原子 js：result = 上下文文本（页面/元素/JSON） */
    private fun evalJs(script: String, ctx: EvalContext): String? {
        val expanded = scriptOf(script, ctx)
        return runJs(expanded, ctx, input = scriptInput(expanded, contextText(ctx)))
    }

    /**
     * 交给脚本的 `result`：是 JSON、脚本又读它的字段（`result.book_id`、`result.toArray()`）时包成 ScriptJson ——
     * 阅读交给脚本的是解析好的对象（Java 的 Map / List），我们从前一律给文本，`result.book_id` 是 undefined：
     * 光遇聚合的目录地址拼成 `{"tab":"","url":""}`、晋江的搜索列表 `result.toArray()` 找不到函数（656 个来源里二十几个这么写）。
     * 只用字符串方法的（`JSON.parse(result)`、`result.match(…)`）照旧给文本，不白解析一遍
     */
    private fun scriptInput(script: String, text: String): Any =
        if (looksLikeJson(text) && readsResultFields(script)) com.radium.inkwell.core.source.js.ScriptJson(text) else text

    /** 脚本里有没有 `result.字段`（字符串自己的方法、属性不算）；每段脚本算一次 */
    private fun readsResultFields(script: String): Boolean {
        if (!script.contains("result")) return false
        synchronized(resultFieldScripts) { resultFieldScripts[script] }?.let { return it }
        val reads = RESULT_MEMBER.findAll(script).any { it.groupValues[1] !in STRING_MEMBERS }
        synchronized(resultFieldScripts) { resultFieldScripts[script] = reads }
        return reads
    }

    private val resultFieldScripts = object : LinkedHashMap<String, Boolean>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 128
    }

    /**
     * 列表规则整条是脚本：交回的是元素（`doc.select('tr')`）就直接当节点，同 Legado 的 getElements；
     * 交回文本再按 [stringToNodes] 拆。见 ScriptRuntime.evalForList
     */
    private fun evalJsList(script: String, ctx: EvalContext): List<EvalContext> {
        val expanded = scriptOf(script, ctx)
        val value = runScript(ctx, scriptInput(expanded, contextText(ctx))) { runtime, bindings ->
            runtime.evalForList(expanded, bindings, ctx.js.jsLib)
        }
        return when (value) {
            null -> emptyList()
            is com.radium.inkwell.core.source.js.ScriptValue.Nodes -> value.elements.map { ctx.copy(element = it, json = null) }
            is com.radium.inkwell.core.source.js.ScriptValue.Text -> value.text?.let { stringToNodes(it, ctx) }.orEmpty()
        }
    }

    /**
     * 来源级的脚本（源级 header 的 `@js:` / `<js>`）：同阅读的 BaseSource.evalJS，不在哪一页上跑，
     * 没有 `result`，脚本原样跑、不先展开 `{{}}`。没有 JS 引擎、脚本报错都返回 null，由调用方当「没有」处理
     */
    fun evalSourceScript(script: String, ctx: EvalContext): String? {
        if (scriptRuntime == null) return null
        return runJs(script, ctx, input = "")
    }

    internal fun loginForm(
        source: BookSourceRule,
        ctx: EvalContext,
        edits: Map<String, String>,
        updates: Map<String, String>,
    ): SourceLoginForm {
        val json = source.loginUi?.trim().orEmpty()
        val dynamic = headerScriptOf(json)
        val stored = loginInfoObject(sourceBridge(ctx).getLoginInfo()).orEmpty().mapNotNull { (key, value) ->
            (value as? JsonPrimitive)?.contentOrNull?.let { key to it }
        }.toMap()
        // 动态表单也会用 result.get("线路") 决定下一组控件。按钮的显示名不混进登录参数。
        val formData = stored + edits + updates.filterKeys { it in stored || it in edits }
        val fields = when {
            dynamic != null -> parseSourceLoginFields(
                evalLoginScript(source, ctx, dynamic, formData) ?: "[]",
            )
            json.isBlank() -> emptyList()
            else -> parseSourceLoginFields(json)
        }
        val values = fields.filterNot { it.isButton || it.isLabel }.associate { field ->
            field.name to field.valueOf(updates[field.name] ?: formData[field.name])
        }
        val displayed = fields.map { field ->
            val label = if (field.isButton || field.isLabel) updates[field.name] else null
            val view = field.viewName?.trim()?.takeIf(String::isNotEmpty)
            val resolved = when {
                !label.isNullOrBlank() -> label
                view == null -> null
                view.length >= 2 && view.first() in "'\"" && view.last() == view.first() &&
                    view.substring(1, view.lastIndex).none { it == view.first() || it == '\\' } ->
                    view.substring(1, view.lastIndex)
                else -> try {
                    evalLoginScript(source, ctx, headerScriptOf(view) ?: view, values)
                } catch (_: SourceLoginException) {
                    // 单个控件的显示脚本失败仍可用原名操作。
                    null
                }
            }
            field.copy(viewName = resolved)
        }
        // 自带提交按钮的菜单不再追加一个调用 login() 的「确认」，尤其不能用注册表单去执行登录。
        return SourceLoginForm(
            displayed, values, canSubmit = source.loginScript != null && displayed.none { it.submitsForm },
            webLogin = source.webLoginUrl != null,
        )
    }

    private class LoginAction(val longClick: Boolean) {
        val changes = mutableMapOf<SourceSessionKey, String?>()
        val menuEdits = mutableMapOf<String, String>()
    }

    internal fun runLogin(
        source: BookSourceRule,
        ctx: EvalContext,
        values: Map<String, String>,
        action: String?,
        interaction: SourceLoginInteraction? = null,
        changedOption: String? = null,
        longClick: Boolean = false,
    ) = synchronized(loginLocks.computeIfAbsent(source.id) { Any() }) {
        // 同一个来源的登录一个一个来：会话过期时几路抓取的校验脚本同时 source.login()，别同时写会话。
        // 只锁登录本身：校验脚本、网页登录（等人操作）都不在锁里，免得这个来源的抓取全排在后面
        val pending = LoginAction(longClick)
        val changes = pending.changes
        if (action != null || changedOption == null) {
            evalLoginScript(source, ctx, headerScriptOf(action) ?: action ?: "login.call(this)", values, interaction, pending)
        }
        com.radium.inkwell.core.source.js.EngineJsHttp.currentJob()?.ensureActive()
        if (SourceSessionKey.INFO !in changes) {
            if (changedOption != null && changedOption in values) {
                // 只记本次选择。切线路不等于确认登录，未提交的账号密码不能顺带落盘。
                val previous = loginInfoObject(sourceBridge(ctx).getLoginInfo())
                // 有些来源把自定义的令牌串存在 INFO。只合并表单对象，其他格式交给它自己的动作处理。
                if (previous != null) {
                    val selected = changedOption to JsonPrimitive(values.getValue(changedOption))
                    changes[SourceSessionKey.INFO] = JsonObject(previous + selected).toString()
                }
            } else if (action == null && values.isNotEmpty()) {
                changes[SourceSessionKey.INFO] = Json.encodeToString(values)
            }
        }
        // 登录脚本有时先写表单、再发登录请求。脚本失败时保留原有会话。
        val sessionId = ctx.js.loginSessionId
        if (sessionStore != null && sessionId != null) {
            // 仅合并按钮脚本明确写入的键。不能把抓取时的临时 source.put 或未提交的输入一起保存。
            if (pending.menuEdits.isNotEmpty()) {
                val saved = loginValues(sessionStore.read(sessionId, SourceSessionKey.MENU_VALUES))
                changes[SourceSessionKey.MENU_VALUES] = Json.encodeToString(saved + pending.menuEdits)
            }
            sessionStore.writeAll(sessionId, changes)
        } else {
            val bridge = sourceBridge(ctx)
            for ((key, value) in changes) {
                when (key) {
                    SourceSessionKey.INFO -> bridge.putLoginInfo(value)
                    SourceSessionKey.HEADERS -> bridge.putLoginHeader(value)
                    SourceSessionKey.VARIABLE -> bridge.setVariable(value)
                    else -> Unit
                }
            }
        }
        if (pending.menuEdits.isNotEmpty()) sourceStore(ctx).putAll(pending.menuEdits)
    }

    private fun evalLoginScript(
        source: BookSourceRule,
        ctx: EvalContext,
        action: String,
        values: Map<String, String>,
        interaction: SourceLoginInteraction? = null,
        pending: LoginAction? = null,
    ): String? {
        val formJson = Json.encodeToString(values)
        return runScript(
            ctx, ScriptJson(formJson, asLoginForm = true), strict = true, interaction = interaction,
            // 表单布局、标题脚本通过 result 看输入，getLoginInfo 仍需读到原始类型和嵌套数据。
            submittedInfo = formJson.takeIf { pending != null && values.isNotEmpty() },
            pendingLogin = pending,
        ) { runtime, bindings ->
            runtime.eval(listOfNotNull(source.loginScript, action).joinToString("\n"), bindings, ctx.js.jsLib)
        }
    }

    internal fun checkLogin(
        source: BookSourceRule,
        ctx: EvalContext,
        response: StrResponse,
        script: String,
        onRenewal: ((String, String, Long) -> Unit)? = null,
        retry: () -> StrResponse,
    ): StrResponse? = runScript(
        ctx, response, strict = true, loginRetry = retry,
        loginAction = {
            // 只观察校验脚本实际发起的登录，不把普通请求或脚本执行完成视为认证成功。
            val start = System.nanoTime()
            var outcome = "failed"
            try {
                runLogin(source, ctx, loginValues(sourceBridge(ctx).getLoginInfo()), action = null)
                outcome = "completed"
            } catch (e: java.util.concurrent.CancellationException) {
                outcome = "cancelled"
                throw e
            } finally {
                onRenewal?.invoke(source.id, outcome, (System.nanoTime() - start) / 1_000_000)
            }
        },
    ) { runtime, bindings -> runtime.evalForResponse(script, bindings, ctx.js.jsLib) }

    private fun sourceStore(ctx: EvalContext): MutableMap<String, String> {
        val id = ctx.js.loginSessionId
        return sourceStores.getOrPut(ctx.js.sourceKey to id) {
            val persisted = id?.let { sessionStore?.read(it, SourceSessionKey.MENU_VALUES) }
            ConcurrentHashMap(loginValues(persisted))
        }
    }

    private fun sourceBridge(
        ctx: EvalContext,
        loginAction: (() -> Unit)? = null,
        submittedInfo: String? = null,
        pendingLogin: LoginAction? = null,
    ): SourceBridge =
        SourceBridge(
            ctx.js.sourceKey,
            sourceStore(ctx),
            ctx.js.sourceFacts,
            sessionStore,
            loginAction,
            submittedInfo,
            pendingLogin?.changes,
            ctx.js.loginSessionId,
            observeLoginHeaders = { (jsHttp as? EngineJsHttp)?.rememberLoginHeaders(it) },
            menuEdits = pendingLogin?.menuEdits,
        )

    /**
     * 绑定书源脚本可见的全部上下文：变量（result/src/baseUrl/key/page）+ 桥对象
     * （java/cookie/cache/source/book/chapter）。Rhino 会把这些 Kotlin 对象反射成 JS 对象。
     *
     * 脚本异常按「不匹配」降级为空结果 —— 书源里的脚本质量参差，一处报错不该打死整条链路；
     * 未注入引擎则明确报不支持。
     *
     * `key` / `page` 只给拼地址的脚本（地址脚本、地址里的 `{{…}}`：没有页面，元素和 JSON 都是空的），同 Legado ——
     * 它只在 AnalyzeUrl 里绑这两个，规则脚本里没有。从前处处都绑，光遇聚合的列表脚本 `const {key, tab, page} = res`
     * 撞上已有的同名变量，Rhino 报「变量 page 被重新声明」，整个搜索一本都没有。
     * [input] 是脚本的 `result`：多数时候是文字；是 JSON、脚本又读它的字段时是 ScriptJson（[scriptInput]）；
     * 元素列表接脚本时是那组元素（[wholeElementPipe]）。
     *
     * `src` 同 Legado 是**这一次求值的内容本身**（`bindings["src"] = content`）：页面一级是整页原文，列表里是那一条
     * （元素给 outerHtml、JSON 给 JSON 文本），和 `result`（上一步的结果）无关。从前文字结果直接当 `src`：
     * `@href<js>…String(src).match(…)</js>` 拿到的是链接本身，不是那一条目录项 —— 废纸文学这一类站把真地址
     * base64 藏在目录项的属性里，章节地址全空；`text.下一页@text @js:src.match(…)` 要的是整页，拿到的是「下一页」三个字。
     * 拼地址的脚本（`inUrl`：没有页面）照旧给 `result`，Legado 在那里根本不绑 src。
     * 算 src 要序列化一遍当前内容（列表里每一项一次 outerHtml），所以是**读到才算**（[LazyBinding]）。
     * 不按「脚本里有没有 src 这几个字」判断：公用函数常常是运行时才 eval 进来的（`eval(String(source.loginUrl))`、
     * `eval(java.ajax(库地址))`），扫脚本原文看不见，函数里读 src 拿到的就成了空串。
     */
    private fun runJs(script: String, ctx: EvalContext, input: Any): String? =
        runScript(ctx, input) { runtime, bindings -> runtime.eval(script, bindings, ctx.js.jsLib) }

    private inline fun <T : Any> runScript(
        ctx: EvalContext,
        input: Any,
        strict: Boolean = false,
        interaction: SourceLoginInteraction? = null,
        noinline loginAction: (() -> Unit)? = null,
        noinline loginRetry: (() -> StrResponse)? = null,
        submittedInfo: String? = null,
        pendingLogin: LoginAction? = null,
        run: (com.radium.inkwell.core.source.js.ScriptRuntime, Map<String, Any?>) -> T?,
    ): T? {
        val runtime = scriptRuntime
            ?: throw UnsupportedRuleException("该来源需要 JS 引擎，当前版本不支持")
        val cache = ctx.js.loginSessionId?.let { id ->
            loginCaches.computeIfAbsent(id) { com.radium.inkwell.core.source.js.JsCache() }
        } ?: jsCache
        val source = sourceBridge(ctx, loginAction, submittedInfo, pendingLogin)
        val loginForm = input is ScriptJson && input.asLoginForm
        val java = com.radium.inkwell.core.source.js.JavaBridge(
            jsHttp, cache, ctx.js.scriptVars, query = ruleQuery(ctx), chinese = runtime.chineseConverter,
            deviceId = { runtime.androidId }, loginInteraction = interaction, loginRetry = loginRetry,
            loginSource = if (loginForm) source else null,
        )
        return try {
            val inUrl = ctx.json == null && ctx.element == null
            run(
                runtime,
                buildMap {
                    ctx.js.loginSessionId?.let { put(LOGIN_SCOPE_BINDING, it) }
                    put("result", input)
                    if (loginForm) put("isLongClick", pendingLogin?.longClick == true)
                    put(
                        "src",
                        when {
                            !inUrl -> com.radium.inkwell.core.source.js.LazyBinding { contextText(ctx) }
                            input is String -> input
                            input is com.radium.inkwell.core.source.js.ScriptJson -> input.text
                            else -> contextText(ctx)
                        },
                    )
                    put("baseUrl", ctx.baseUrl)
                    if (inUrl) {
                        put("key", ctx.vars["keyword"] ?: "")
                        put("page", ctx.vars["page"]?.toIntOrNull() ?: 1)
                    }
                    put("title", ctx.js.chapter.title)
                    put("java", java)
                    put("cookie", com.radium.inkwell.core.source.js.CookieBridge(jsHttp))
                    put("cache", cache)
                    put("source", source)
                    put("book", ctx.js.book)
                    put("chapter", ctx.js.chapter)
                },
            )
        } catch (e: Exception) {
            // 取消不是「脚本报错」：吞掉的话，被取消的那次调用还会带着空结果把剩下的条目一个个求值完
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (strict) throw SourceLoginException(SourceLoginDiagnostic.SCRIPT_FAILED)
            null
        }
    }

    /**
     * 来源脚本 `source.putLoginHeader(…)` 存下的请求头（同 Legado：之后这个来源的每个请求都带上）。
     * 没存过、存的不是 JSON 对象为空
     */
    fun loginHeaders(sourceKey: String, sessionId: String? = null): Map<String, String> =
        (if (sessionId != null && sessionStore != null) sessionStore.read(sessionId, SourceSessionKey.HEADERS)
        else sourceStores[sourceKey to sessionId]?.get(SourceBridge.LOGIN_HEADER))
            ?.let { parseHeaderJson(it) }
            .orEmpty()

    /** `java.getString(rule)`：在当前页上下文上再跑一条规则。 */
    private fun ruleQuery(ctx: EvalContext): com.radium.inkwell.core.source.js.JsRuleQuery = object : com.radium.inkwell.core.source.js.JsRuleQuery {
        override fun getString(rule: String): String =
            runCatching { evalToString(LegadoRuleAnalyzer.analyze(rule), ctx) }.getOrNull().orEmpty()

        override fun getStringList(rule: String): Array<String> =
            runCatching { evalToStrings(LegadoRuleAnalyzer.analyze(rule), ctx).toTypedArray() }
                .getOrDefault(emptyArray())

        override fun getElements(rule: String): com.radium.inkwell.core.source.js.JsElements =
            com.radium.inkwell.core.source.js.JsElements(
                runCatching { evalToNodes(LegadoRuleAnalyzer.analyze(rule), ctx).mapNotNull { it.element } }
                    .getOrDefault(emptyList()),
            )

        override fun absoluteUrl(url: String): String = resolveUrl(ctx.baseUrl, url)

        // 字符串当一份新页面（HTML / XML / JSON 都认，同 [contentContext]），getElements 拿到的元素就落在那个元素上
        override fun withContent(content: Any?, baseUrl: String?): com.radium.inkwell.core.source.js.JsRuleQuery {
            val base = ctx.copy(baseUrl = baseUrl?.takeIf { it.isNotBlank() } ?: ctx.baseUrl)
            return ruleQuery(
                when (content) {
                    null -> base.copy(element = null, json = null)
                    // 元素：后面的规则落在它上面；文字节点没有可选的东西，当它的文字
                    is com.radium.inkwell.core.source.js.JsElement ->
                        content.element?.let { base.copy(element = it, json = null) }
                            ?: base.copy(element = null, json = content.text())
                    else -> contentContext(content.toString(), base)
                },
            )
        }
    }
}

internal fun replaceLegadoFirstMatch(regex: Regex, value: String, replacement: String): String {
    val pattern = regex.pattern
    if (RegexWatchdog.isPoisoned(pattern)) throw RegexBudgetExceeded()
    return RegexWatchdog.run(current = { pattern }) {
        regex.find(GuardedText(value, Budget()))?.let { regex.replaceFirst(it.value, replacement) }.orEmpty()
    }
}

// ---- 页面解析 ----

/**
 * 书源规则处理整页或脚本产物时，XML 文档要保留 `<link>` 内的文本。
 * HTML 解析器会把它当成空元素，导致 `link@text` 和 `//link/text()` 取不到地址。
 */
internal fun parsePage(text: String, baseUrl: String): Document =
    if (isXmlText(text)) Jsoup.parse(text, baseUrl, org.jsoup.parser.Parser.xmlParser())
    else Jsoup.parse(text, baseUrl)

private fun isXmlText(text: String): Boolean {
    if (text.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("<?xml", ignoreCase = true)) return true
    // 部分 XML 接口省略声明，仅检查根标签，避免把包含同名元素的 HTML 当成 XML。
    var start = if (text.startsWith('\uFEFF')) 1 else 0
    while (start < text.length) {
        while (start < text.length && text[start].isWhitespace()) start++
        val end = when {
            text.startsWith("<?", start) -> "?>"
            text.startsWith("<!--", start) -> "-->"
            text.startsWith("<!DOCTYPE", start, ignoreCase = true) -> {
                var name = start + "<!DOCTYPE".length
                while (name < text.length && text[name].isWhitespace()) name++
                var endName = name
                while (endName < text.length && text[endName] !in " \t\r\n>[") endName++
                if (text.substring(name, endName).lowercase() !in XML_ROOT_NAMES) return false
                // 交给 XML 解析器跳过 DTD；声明里可能含有内嵌的标签和引号。
                val root = Jsoup.parse(text, "", org.jsoup.parser.Parser.xmlParser()).children().firstOrNull()
                return root?.tagName()?.lowercase() in XML_ROOT_NAMES
            }
            else -> return XML_ROOT.matchesAt(text, start)
        }
        val close = text.indexOf(end, start)
        if (close < 0) return false
        start = close + end.length
    }
    return false
}

private val XML_ROOT_NAMES = setOf("rss", "feed", "rdf:rdf")
private val XML_ROOT = Regex("<(?:rss|feed|rdf:RDF)(?=[\\s/>])", RegexOption.IGNORE_CASE)

// ---- JSON 工具 ----

/** `@put` spec、地址选项用：宽松模式接受不加引号的键（Legado 文档写法） */
private val LENIENT_JSON = kotlinx.serialization.json.Json { isLenient = true }

/** [RuleEvaluator] 的 JSON 解析缓存里「这串不是 JSON」的占位 */
private val NOT_JSON = Any()

/** 同时留几页的解析结果：一条抓取链路里交替求值的通常就是列表页和它的子上下文 */
private const val PARSED_JSON_KEEP = 4

/** 多长的 JSON 文本才进解析缓存 */
private const val PARSED_JSON_MIN_CHARS = 4_096

/**
 * 书源里手写的 JSON 对象（`@put:{…}`、地址的 `,{…}` 选项）：键可以不加引号，字符串可以用单引号 ——
 * Legado 用 GSON 的 lenient 模式解析，这些都认。解析不成对象返回 null。
 *
 * 不能「先按原文解析、失败再把单引号换成双引号」：kotlinx 的 lenient 模式会把 `'bid'` 当成
 * **连引号一起**的裸字符串照单全收，解析「成功」了，键却是 `'bid'`，后面按 `bid` 取永远是空 ——
 * `,{'charset':'gbk'}` 的编码、`@put:{'bid':'…'}` 的变量就是这么无声无息丢掉的。所以先规整引号再解析。
 */
internal fun parseLenientJsonObject(text: String): kotlinx.serialization.json.JsonObject? =
    runCatching { LENIENT_JSON.parseToJsonElement(singleToDoubleQuotes(text)) as? kotlinx.serialization.json.JsonObject }
        .getOrNull()
        ?: runCatching { LENIENT_JSON.parseToJsonElement(text) as? kotlinx.serialization.json.JsonObject }.getOrNull()

/**
 * 单引号字符串 → JSON 双引号字符串。双引号串原样保留（里面的 `'` 是内容）；单引号串里的 `"` 转义、
 * `\'` 还原成 `'`。比裸 `replace('\'', '"')` 多认一种常见写法：`{'body':'{"a":1}'}` 这种单引号包着 JSON 的。
 */
private fun singleToDoubleQuotes(text: String): String {
    if ('\'' !in text) return text
    val sb = StringBuilder(text.length + 8)
    var i = 0
    while (i < text.length) {
        when (text[i]) {
            '"' -> {
                val start = i++
                while (i < text.length && text[i] != '"') i += if (text[i] == '\\') 2 else 1
                i = minOf(i + 1, text.length)
                sb.append(text, start, i)
            }
            '\'' -> {
                sb.append('"')
                i++
                while (i < text.length && text[i] != '\'') {
                    val c = text[i]
                    when {
                        c == '\\' && i + 1 < text.length -> {
                            if (text[i + 1] == '\'') sb.append('\'') else sb.append(c).append(text[i + 1])
                            i += 2
                            continue
                        }
                        c == '"' -> sb.append("\\\"")
                        else -> sb.append(c)
                    }
                    i++
                }
                sb.append('"')
                i++
            }
            else -> sb.append(text[i++])
        }
    }
    return sb.toString()
}

/** jayway 解析出的 Map/List/标量 → JSON 文本（键序保持；数字、布尔原样，其余按字符串） */
private fun jsonText(v: Any): String = toJsonElement(v).toString()

private fun toJsonElement(v: Any?): kotlinx.serialization.json.JsonElement = when (v) {
    null -> kotlinx.serialization.json.JsonNull
    is Map<*, *> -> kotlinx.serialization.json.JsonObject(
        v.entries.associate { (k, x) -> k.toString() to toJsonElement(x) }
    )
    is List<*> -> kotlinx.serialization.json.JsonArray(v.map { toJsonElement(it) })
    is Number -> kotlinx.serialization.json.JsonPrimitive(v)
    is Boolean -> kotlinx.serialization.json.JsonPrimitive(v)
    else -> kotlinx.serialization.json.JsonPrimitive(v.toString())
}

// ---- 模板与编码工具（引擎/HTTP 层共用） ----

// 变量名段允许内部空格（算术表达式如 {{page - 1}}）
// 花括号一律转义：Android 的 ICU 正则引擎不接受裸 { }，桌面 JVM 却当字面量放行
private val TEMPLATE_VAR = Regex("\\{\\{\\s*([^}|]+?)\\s*(?:\\|\\s*([^}]+?)\\s*)?\\}\\}")

/** 模板变量是否为 JSONPath（{{$.book_id}}），需在当前页 JSON 上求值而非查 vars */
/** Find the closing brace, including any braces in a JSONPath filter. */
internal fun jsonBraceClose(text: String, start: Int): Int {
    var depth = 0
    for (index in start until text.length) {
        when (text[index]) {
            '{' -> depth++
            '}' -> if (--depth == 0) return index
        }
    }
    return -1
}

private val GET_VAR = Regex("@get:\\{([^}]+)\\}")
internal fun storedVariableName(rule: String): String? =
    GET_VAR.matchEntire(rule.trim())?.groupValues?.get(1)?.trim()

internal fun isJsonPathVar(name: String): Boolean = name.startsWith("$.") || name.startsWith("$[")

/**
 * 展开 {{var}} 与 {{var|encode[:charset]}}；未知变量替换为空串。
 *
 * @param jsonPath {{$.x}} 的求值器。HTTP 层拼请求地址时没有页面上下文，传 null 即可；
 *   规则求值时由 RuleEvaluator 接到当前页的 JSON 上（详情页是 JSON API 的书源常这么写目录地址）。
 */
private val URL_JS = Regex("<js>([\\s\\S]*?)</js>|@js:([\\s\\S]*)", RegexOption.IGNORE_CASE)

internal fun expandTemplate(
    template: String,
    vars: Map<String, String>,
    jsonPath: ((String) -> String)? = null,
): String =
    TEMPLATE_VAR.replace(template) { m ->
        val name = m.groupValues[1]
        // JSONPath > 变量直取 > 算术表达式（如 {{(page-1)*50}}）
        val value = when {
            jsonPath != null && isJsonPathVar(name) -> jsonPath(name)
            else -> vars[name] ?: evalArithmetic(name, vars) ?: ""
        }
        val pipe = m.groupValues[2]
        when {
            pipe.isEmpty() -> value
            pipe == "encode" -> URLEncoder.encode(value, Charsets.UTF_8.name())
            pipe.startsWith("encode:") ->
                URLEncoder.encode(value, charsetOf(pipe.removePrefix("encode:")).name())
            else -> value
        }
    }

/**
 * 整数算术表达式求值（+ - * / 与括号），变量先按 vars 替换。
 * 任一变量未知或语法非法返回 null（模板处按空串处理）。
 */
internal fun evalArithmetic(expr: String, vars: Map<String, String>): String? {
    var unknownVar = false
    val substituted = ARITH_IDENT.replace(expr) { m ->
        vars[m.value] ?: run { unknownVar = true; "" }
    }
    if (unknownVar || !substituted.matches(ARITH_EXPR)) return null
    return try {
        ArithmeticParser(substituted).parse()?.toString()
    } catch (_: Exception) {
        null
    }
}

// 每个非变量的 {{…}} 都要走一遍 evalArithmetic（常是每个条目一次），别在函数里现编
private val ARITH_IDENT = Regex("[a-zA-Z_][a-zA-Z0-9_]*")
private val ARITH_EXPR = Regex("[0-9+\\-*/()\\s]+")

/** 递归下降：expr = term (±term)* ; term = factor (乘除 factor)* ; factor = num | (expr) | -factor */
private class ArithmeticParser(private val text: String) {
    private var pos = 0

    fun parse(): Long? {
        val v = expr() ?: return null
        skipSpace()
        return if (pos == text.length) v else null
    }

    private fun expr(): Long? {
        var v = term() ?: return null
        while (true) {
            skipSpace()
            when (peek()) {
                '+' -> { pos++; v += term() ?: return null }
                '-' -> { pos++; v -= term() ?: return null }
                else -> return v
            }
        }
    }

    private fun term(): Long? {
        var v = factor() ?: return null
        while (true) {
            skipSpace()
            when (peek()) {
                '*' -> { pos++; v *= factor() ?: return null }
                '/' -> {
                    pos++
                    val d = factor() ?: return null
                    if (d == 0L) return null
                    v /= d
                }
                else -> return v
            }
        }
    }

    private fun factor(): Long? {
        skipSpace()
        return when {
            peek() == '(' -> {
                pos++
                val v = expr()
                skipSpace()
                if (peek() != ')') return null
                pos++
                v
            }
            peek() == '-' -> { pos++; factor()?.let { -it } }
            else -> {
                val start = pos
                while (pos < text.length && text[pos].isDigit()) pos++
                if (pos == start) null else text.substring(start, pos).toLongOrNull()
            }
        }
    }

    private fun peek(): Char? = text.getOrNull(pos)

    private fun skipSpace() {
        while (pos < text.length && text[pos] == ' ') pos++
    }
}

/** 脚本里的 `result.成员`，见 RuleEvaluator.readsResultFields */
private val RESULT_MEMBER = Regex("\\bresult\\s*\\.\\s*([A-Za-z_][A-Za-z0-9_]*)")

/** 字符串自己的成员：脚本读这些是把 `result` 当字符串用 */
private val STRING_MEMBERS = setOf(
    "length", "constructor", "at", "charAt", "charCodeAt", "codePointAt", "concat", "endsWith", "equals", "equalsIgnoreCase",
    "includes", "indexOf", "isWellFormed", "lastIndexOf", "localeCompare", "match", "matchAll", "normalize", "padEnd",
    "padStart", "repeat", "replace", "replaceAll", "search", "slice", "split", "startsWith", "substr", "substring",
    "toLocaleLowerCase", "toLocaleUpperCase", "toLowerCase", "toString", "toUpperCase", "toWellFormed", "trim",
    "trimEnd", "trimLeft", "trimRight", "trimStart", "valueOf",
)

/** 一段 HTML 开头的标签名（`<tr class=…>` → tr），见 RuleEvaluator.htmlFragment */
private val FIRST_TAG = Regex("^<([a-zA-Z][a-zA-Z0-9]*)")

/** 字段规则里的正则分组引用 `$1`、`$10`（同阅读的 `\$\d{1,2}`），见 RuleEvaluator.regexGroupRule */
private val GROUP_REF = Regex("\\$(\\d{1,2})")

/**
 * 整体正则列表里的一项：一次匹配的全部分组（[0] 是整个匹配），见 RuleEvaluator.regexMatches。
 * 包一层是为了和 JSON 数组的条目分开：只有它上面的 `$n` 是分组引用。
 * 当文字用（脚本的 result、再套一层 `:正则`）时是第 1 组（没有分组时是整个匹配）—— 从前每项就是这个，不用 `$n` 的写法照旧
 */
internal class RegexGroups(val values: List<String>) {
    override fun toString(): String = values.getOrNull(1) ?: values.firstOrNull().orEmpty()
}

/** 字符集解析；GBK/GB2312 一律按 GB18030 处理 */
internal fun charsetOf(name: String): Charset = when (name.trim().lowercase()) {
    "gbk", "gb2312", "gb-2312", "gb_2312" -> Charset.forName("GB18030")
    else -> Charset.forName(name.trim())
}
