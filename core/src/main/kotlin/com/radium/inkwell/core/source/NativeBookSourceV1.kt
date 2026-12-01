package com.radium.inkwell.core.source

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.select.Selector

private const val NATIVE_SOURCE_FORMAT = "inkwell.book-source"
const val NATIVE_SOURCE_ID_PREFIX = "inkwell-v1:"

/** 公共格式的定义随来源记录保存，运行对象只在当前进程使用。 */
class NativeBookSourceV1 internal constructor(internal val definition: JsonObject, internal val rule: NativeDefinition) {
    internal val searchMarker = SearchRuleSet(checkKeyWord = rule.search?.checkKeyword)
    val baseUrl: String get() = rule.baseUrl
    val revision: Long get() = rule.revision
    val explore: List<ExploreItem> get() = rule.discover?.categories.orEmpty().map { ExploreItem(it.title, it.request.url) }

    internal companion object {
        fun parse(definition: JsonObject): NativeBookSourceV1 {
            require(definition["format"] == JsonPrimitive(NATIVE_SOURCE_FORMAT)) { "不支持的来源格式: format" }
            val version = definition["schemaVersion"] as? JsonPrimitive
            require(version != null && !version.isString && version.content.toDoubleOrNull() == 1.0) {
                "不支持的原生来源版本: schemaVersion"
            }
            val stages = listOf("search", "detail", "toc", "content").mapNotNull { definition[it] as? JsonObject }
            val categories = (definition["discover"] as? JsonObject)?.get("categories") as? JsonArray
            for (stage in stages + categories.orEmpty().filterIsInstance<JsonObject>()) {
                val request = stage["request"] as? JsonObject ?: continue
                require(request["method"] == JsonPrimitive("POST") || "form" !in request && "json" !in request) {
                    "GET 请求不能包含请求体: request"
                }
                require("form" !in request || "json" !in request) { "POST 请只配置一种请求体: request" }
                require(request["form"] != JsonNull) { "请求表单须为对象: request.form" }
            }
            val rule = Json.decodeFromJsonElement(NativeDefinition.serializer(), definition)
            rule.validate()
            return NativeBookSourceV1(definition, rule)
        }
    }
}

@Serializable
internal data class NativeDefinition(
    val format: String,
    val schemaVersion: JsonPrimitive,
    val id: String,
    val name: String,
    val revision: Long,
    val baseUrl: String,
    val userAgent: String? = null,
    val legacyUserAgent: Boolean = false,
    val headers: Map<String, String>? = null,
    val description: String? = null,
    val search: NativeSearch? = null,
    val discover: NativeDiscover? = null,
    val detail: NativeDetail? = null,
    val toc: NativeToc,
    val content: NativeContent,
) {
    fun validate() {
        require(id.isNotBlank() && id == id.trim() && id.none { it.isISOControl() || it == '|' }) { "原生来源 ID 无效: id" }
        require(name.isNotBlank()) { "来源名称为空: name" }
        require(revision > 0) { "修订号须大于零: revision" }
        val base = baseUrl.toHttpUrlOrNull()
        require(base != null && baseUrl.endsWith('/') && base.query == null && base.fragment == null &&
            base.username.isEmpty() && base.password.isEmpty() && '\\' !in baseUrl) { "基准地址无效: baseUrl" }
        require(userAgent == null || userAgent.isNotBlank() && userAgent.none(Char::isISOControl)) { "请求标识无效: userAgent" }
        require(!legacyUserAgent || userAgent == null) { "请求标识只能选择一种方式" }
        require(headers.orEmpty().all { (name, value) ->
            name in setOf("accept", "accept-language", "referer") && value.isNotBlank() && value.all { it in ' '..'~' } &&
                (name != "referer" || value.toHttpUrlOrNull()?.let {
                    it.scheme == base.scheme && it.host == base.host && it.port == base.port &&
                        it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null
                } == true)
        }) { "来源请求头无效" }
        search?.let {
            it.request.validate("search.request")
            require(it.mode == "request" || it.mode == "catalog") { "搜索模式无效: search.mode" }
            if (it.mode == "catalog") {
                require(it.response == "json" && it.request.method == "GET" && it.pagination == null &&
                    !it.request.hasVariable()) { "公开书目须使用固定 JSON 地址: search.request" }
                require(it.filterFields == null || it.filterFields.isNotEmpty() &&
                    it.filterFields.distinct() == it.filterFields &&
                    it.filterFields.all { field -> field in setOf("title", "author", "kind") && field in it.fields }) {
                    "书目筛选字段无效: search.filterFields"
                }
            } else {
                require(it.filterFields == null) { "搜索模式不支持筛选字段: search.filterFields" }
                it.pagination?.let { page ->
                    require(page.mode == "page" && page.start >= 0 && it.request.hasVariable("page")) {
                        "分页须配置页码变量: search.pagination"
                    }
                }
            }
            validateList("search", it.response, it.list, it.fields, BOOK_FIELDS)
        }
        discover?.let {
            require(it.categories.isNotEmpty() && it.categories.all { category -> category.title.isNotBlank() }) {
                "发现分类为空: discover.categories"
            }
            it.categories.forEach { category -> category.request.validate("discover.categories.request") }
            val list = it.list ?: search?.list
            val fields = it.fields ?: search?.fields
            require((it.list == null) == (it.fields == null) && list != null && fields != null) {
                "发现规则缺少提取字段: discover"
            }
            validateList("discover", it.response ?: if (it.list == null) search?.response ?: "html" else "html",
                list, fields, BOOK_FIELDS)
        }
        detail?.let {
            it.request?.validate("detail.request")
            require(it.fields.isNotEmpty() && it.fields.keys.all { field -> field in DETAIL_FIELDS }) { "详情字段无效: detail.fields" }
            it.fields.forEach { (field, selector) ->
                selector.validate("detail.fields.$field", it.response, field in URL_FIELDS)
            }
        }
        toc.request?.validate("toc.request")
        validateList("toc", toc.response, toc.list, toc.fields, setOf("title", "url"))
        require(toc.order in setOf("document", "reverse")) { "目录顺序无效: toc.order" }
        toc.next?.validate("toc.next", toc.response, allowUrl = true)
        require(!toc.legacyNext || toc.response == "html" && toc.next?.isLegacyOptionLink() == true) { "目录分页选项无效: toc.next" }
        content.request?.validate("content.request")
        content.body.validate("content.body", content.response)
        content.next?.validate("content.next", content.response, allowUrl = true)
        content.remove.forEach { checkCss(it, "content.remove") }
        require(content.purify.none { it.legacyFirstMatch }) { "正文净化不支持首个匹配抽取" }
        content.purifier
    }
}

private val BOOK_FIELDS = setOf("title", "url", "author", "kind", "coverUrl", "intro", "latestChapter", "wordCount", "updateTime")
private val DETAIL_FIELDS = setOf("title", "author", "coverUrl", "intro", "tocUrl")
private val URL_FIELDS = setOf("url", "coverUrl", "tocUrl")
internal val NATIVE_VARIABLE = Regex("""\{\{([A-Za-z_][A-Za-z0-9_.]*)\}\}""")
private val JSON_STEP = Regex("""\.([A-Za-z_][A-Za-z0-9_]*)|\[(\d+|\*)]""")
private val PART_NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")

private fun validateList(
    stage: String, response: String, list: NativeList, fields: Map<String, NativeSelector>, allowed: Set<String>,
) {
    require("title" in fields && "url" in fields && allowed.containsAll(fields.keys)) { "列表缺少必填字段: $stage.fields" }
    list.validate("$stage.list", response)
    fields.forEach { (field, selector) -> selector.validate("$stage.fields.$field", response, field in URL_FIELDS) }
}

private fun checkCss(css: String, path: String, compile: () -> Unit = { Selector.evaluatorOf(css) }) {
    if (css == ":scope") return
    try {
        require(css.isNotBlank())
        compile()
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("CSS 选择器无效: $path")
    } catch (_: Selector.SelectorParseException) {
        throw IllegalArgumentException("CSS 选择器无效: $path")
    }
}

private fun validateSelection(css: String?, jsonPath: String?, steps: List<NativeHtmlStep>?, response: String, path: String, compile: () -> Unit) {
    require((response == "html" && jsonPath == null && ((css == null) != (steps == null))) ||
        (response == "json" && jsonPath != null && css == null && steps == null)) { "选择器与响应类型不匹配: $path" }
    css?.let { checkCss(it, path, compile) }
    steps?.let {
        require(it.size in 1..8) { "选择器层数无效: $path" }
        it.forEachIndexed { index, step ->
            require(listOf(step.css != null, step.children, step.text != null).count { selected -> selected } == 1 &&
                (step.index == null || step.index in -10000..10000)) {
                "选择器步骤无效: $path.steps[$index]"
            }
            require(step.text == null || portableTextSelector.matches(step.text)) { "文本选择器无效: $path.steps[$index]" }
            require(step.exclude == null || step.index == null && step.exclude.size in 1..32 &&
                step.exclude.all { value -> value in -10000..10000 }) { "选择器排除下标无效: $path.steps[$index]" }
            step.css?.let { value -> checkCss(value, "$path.steps[$index]") { step.evaluator } }
        }
    }
    jsonPath?.let {
        var cursor = 1
        require(it.startsWith('$')) { "JSONPath 无效: $path" }
        for (step in JSON_STEP.findAll(it, 1)) {
            require(step.range.first == cursor) { "JSONPath 超出 V1 子集: $path" }
            cursor = step.range.last + 1
        }
        require(cursor == it.length) { "JSONPath 超出 V1 子集: $path" }
    }
}

@Serializable internal data class NativeHtmlStep(
    val css: String? = null, val children: Boolean = false, val index: Int? = null,
    val exclude: List<Int>? = null, val text: String? = null,
) {
    val evaluator by lazy { css?.takeUnless { it == ":scope" }?.let(Selector::evaluatorOf) }
}

internal val portableTextSelector = Regex("""[^@\\\r\n\t"{}|&%\[\]()]{1,48}""")

@Serializable internal data class NativeList(
    val css: String? = null, val jsonPath: String? = null, val steps: List<NativeHtmlStep>? = null,
    val alternatives: List<NativeList>? = null,
) {
    val cssEvaluator by lazy { css?.takeUnless { it == ":scope" }?.let(Selector::evaluatorOf) }

    fun validate(path: String, response: String) {
        if (alternatives == null) {
            validateSelection(css, jsonPath, steps, response, path) { cssEvaluator }
        } else {
            require(css == null && jsonPath == null && steps == null && alternatives.size in 2..6 &&
                alternatives.all { it.alternatives == null }) { "候选列表无效: $path" }
            alternatives.forEach { it.validate(path, response) }
        }
    }
}

@Serializable
internal data class NativeSelector(
    val css: String? = null, val jsonPath: String? = null, val steps: List<NativeHtmlStep>? = null,
    val attr: String? = null, val read: String? = null,
    val replace: List<NativeReplacement> = emptyList(),
    val urlTemplate: String? = null, val parts: Map<String, NativeSelector>? = null,
    val alternatives: List<NativeSelector>? = null, val join: Boolean = false, val legacyAttr: Boolean = false,
) {
    val cssEvaluator by lazy { css?.takeUnless { it == ":scope" }?.let(Selector::evaluatorOf) }
    val purifier by lazy { nativePurifier(replace) }

    fun isLegacyOptionLink(): Boolean = attr == "value" && replace.isEmpty() && urlTemplate == null &&
        (css == "option" || steps?.lastOrNull()?.css == "option")

    fun validate(path: String, response: String, allowUrl: Boolean = false) {
        require(replace.none { it.legacyUnicodeEscapes }) { "旧标点转义只用于正文净化: $path" }
        require(replace.none { it.legacyFirstMatch } ||
            replace.size == 1 && path.endsWith(".fields.coverUrl") && attr != null && legacyAttr) {
            "首个匹配抽取只用于封面属性: $path"
        }
        require(!legacyAttr || allowUrl && attr != null && urlTemplate == null && replace.isNotEmpty()) {
            "旧属性替换配置无效: $path"
        }
        alternatives?.let { options ->
            require(css == null && jsonPath == null && steps == null && attr == null && read == null &&
                urlTemplate == null && parts == null && options.size in 2..6 && options.all {
                    it.alternatives == null && it.urlTemplate == null && it.parts == null && it.replace.isEmpty()
                } && path != "content.body" && (!join || path.endsWith(".fields.kind") || path.endsWith(".fields.intro"))) {
                "候选字段无效: $path"
            }
            require(replace.isEmpty() || join && response == "html" && path.endsWith(".fields.kind") &&
                options.all { it.attr == null && it.read == null }) { "候选分类文本替换无效: $path" }
            purifier
            options.forEach { it.validate(path, response, allowUrl) }
            return
        }
        require(!join || attr == "title" && response == "html" && path.endsWith(".fields.intro")) {
            "字段合并配置无效: $path"
        }
        require(allowUrl || urlTemplate == null && parts == null) { "此字段不支持地址模板: $path" }
        if (parts != null) {
            require(urlTemplate != null && parts.isNotEmpty() && parts.keys.all(PART_NAME::matches) &&
                css == null && jsonPath == null && steps == null && attr == null && read == null && replace.isEmpty()) {
                "命名地址模板无效: $path"
            }
            parts.forEach { (name, selector) -> selector.validate("$path.parts.$name", response) }
        } else {
            validateSelection(css, jsonPath, steps, response, path) { cssEvaluator }
            require(attr == null || response == "html" && attr.isNotBlank() && read == null) { "属性选择器无效: $path" }
            val readingBody = path == "content.body"
            val readingIntro = path.endsWith(".fields.intro")
            require(read == null || read == "html" || response == "html" && when (read) {
                "htmlElements" -> readingBody || readingIntro
                "htmlAll" -> readingBody
                "textNodes" -> readingBody || !allowUrl && ".fields." in path
                "textElements" -> readingBody
                "ownText" -> true
                else -> false
            }) {
                "读取方式无效: $path"
            }
            purifier
        }
        urlTemplate?.let { template ->
            val slots = template.substringBefore('?').substringBefore('#').split('/').mapNotNull { NATIVE_VARIABLE.matchEntire(it) }
            val names = slots.map { it.groupValues[1] }.toSet()
            require(names == (parts?.keys ?: setOf("value")) && slots.size == NATIVE_VARIABLE.findAll(template).count() &&
                template.startsWith('/') && !template.startsWith("//")) { "地址模板变量须占据完整路径段: $path" }
        }
    }
}

@Serializable
internal data class NativeReplacement(
    val pattern: String, val replacement: String = "",
    val legacyFirstMatch: Boolean = false, val legacyUnicodeEscapes: Boolean = false,
) {
    val firstMatchRegex by lazy { Regex(pattern) }
}

private fun nativePurifier(rules: List<NativeReplacement>): Purifier =
    Purifier.strict(rules.map {
        require(it.pattern.isNotEmpty() && !it.pattern.contains("(?") &&
            !Regex("""\\[1-9]""").containsMatchIn(it.pattern)) { "正则超出 V1 共同子集" }
        require(!it.legacyUnicodeEscapes || normalizeLegacyUnicodeEscapes(it.pattern) != it.pattern) { "旧标点转义无效" }
        PurifyRule(pattern = it.pattern, replacement = it.replacement, isRegex = true)
    })

@Serializable
internal data class NativeRequest(
    val url: String, val method: String = "GET", val charset: String = "UTF-8",
    val query: Map<String, String> = emptyMap(), val form: Map<String, String>? = null, val json: JsonElement? = null,
    val legacyHttp: NativeLegacyHttp? = null,
) {
    fun validate(path: String) {
        require(url.isNotBlank() && '\\' !in url && method in setOf("GET", "POST") &&
            (method == "POST" || form == null && json == null) && (form == null || json == null)) { "请求无效: $path" }
        require(runCatching { charset(charset) }.isSuccess) { "字符集无效: $path.charset" }
        legacyHttp?.let { wire ->
            require('?' !in url && '#' !in url && query.isEmpty() && form == null && json == null &&
                (method == "POST") == (wire.body != null) &&
                (wire.query == null || validLegacyParameters(wire.query)) &&
                (wire.body == null || validLegacyParameters(wire.body, form = true)) &&
                listOfNotNull(wire.responseCharset, wire.inputCharset).all { it in portableLegacyCharsets }) {
                "Legado 请求模板超出公共子集: $path.legacyHttp"
            }
        }
    }

    fun hasVariable(name: String? = null): Boolean =
        sequenceOf(url, json?.toString().orEmpty(), legacyHttp?.query.orEmpty(), legacyHttp?.body.orEmpty())
            .plus(query.values.asSequence()).plus(form.orEmpty().values.asSequence())
            .any { value -> NATIVE_VARIABLE.findAll(value).any { name == null || it.groupValues[1] == name } }
}

@Serializable
internal data class NativeLegacyHttp(
    val query: String? = null, val body: String? = null,
    val responseCharset: String? = null, val inputCharset: String? = null,
)

internal val portableLegacyCharsets = setOf("utf-8", "gbk", "gb2312", "gb18030")
private val legacyParameterName = Regex("[A-Za-z_][A-Za-z0-9_.-]*")
private val legacyParameterValue = Regex("""(?:[A-Za-z0-9_.~*+,-]|%[0-9A-Fa-f]{2}|[\u3400-\u9fff]|\{\{(?:keyword|page)\}\})*""")

internal fun validLegacyParameters(value: String, form: Boolean = false): Boolean = value.length in 1..1500 &&
    (form || ',' !in value) &&
    value.split('&').all { pair ->
        '=' in pair && legacyParameterName.matches(pair.substringBefore('=')) &&
            legacyParameterValue.matches(pair.substringAfter('='))
    }

@Serializable internal data class NativePagination(val mode: String, val start: Int)
@Serializable internal data class NativeCategory(val title: String, val request: NativeRequest)

@Serializable
internal data class NativeSearch(
    val request: NativeRequest, val list: NativeList, val fields: Map<String, NativeSelector>, val mode: String = "request",
    val response: String = "html", val responseCharset: String? = null,
    val pagination: NativePagination? = null, val filterFields: List<String>? = null,
    val checkKeyword: String? = null,
)

@Serializable
internal data class NativeDiscover(
    val categories: List<NativeCategory>, val list: NativeList? = null, val fields: Map<String, NativeSelector>? = null,
    val response: String? = null, val responseCharset: String? = null,
)

@Serializable
internal data class NativeDetail(
    val fields: Map<String, NativeSelector>, val request: NativeRequest? = null,
    val response: String = "html", val responseCharset: String? = null,
)

@Serializable
internal data class NativeToc(
    val list: NativeList, val fields: Map<String, NativeSelector>, val request: NativeRequest? = null,
    val response: String = "html", val responseCharset: String? = null, val next: NativeSelector? = null,
    val order: String = "document", val legacyNext: Boolean = false,
)

@Serializable
internal data class NativeContent(
    val body: NativeSelector, val request: NativeRequest? = null,
    val response: String = "html", val responseCharset: String? = null, val next: NativeSelector? = null,
    val remove: List<String> = emptyList(), val purify: List<NativeReplacement> = emptyList(),
) {
    val purifier by lazy { nativePurifier(purify) }
}

internal fun nativeJsonPath(path: String, root: JsonElement): List<JsonElement> {
    var nodes = listOf(root)
    for (match in JSON_STEP.findAll(path, 1)) {
        val (field, index) = match.destructured
        nodes = if (field.isNotEmpty()) nodes.mapNotNull { (it as? JsonObject)?.get(field) }
        else if (index == "*") nodes.flatMap { (it as? JsonArray).orEmpty() }
        else nodes.mapNotNull { node ->
            index.toIntOrNull()?.let { (node as? JsonArray)?.getOrNull(it) }
        }
    }
    return nodes
}
