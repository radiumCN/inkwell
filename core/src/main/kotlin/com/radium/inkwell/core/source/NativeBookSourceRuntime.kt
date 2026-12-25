package com.radium.inkwell.core.source

import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.parser.html.HtmlToElements
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URLEncoder
import java.nio.charset.Charset

private const val MAX_TOC_PAGES = 200
private const val MAX_CONTENT_PAGES = 16
private val PORTABLE_LEGADO_ID = Regex("legado\\.[a-f0-9]{64}")

internal class NativeBookSourceRuntime(
    private val http: SourceHttpClient,
    private val projectSimplified: ((String) -> Purifier.TextProjection)?,
) {
    suspend fun search(source: BookSourceRule, keyword: String, page: Int): SearchPage {
        val rule = source.definition.search ?: throw SourceException("来源「${source.name}」未配置搜索规则")
        val catalog = rule.mode == "catalog"
        if (page < 1 || page > 1 && rule.pagination == null || catalog && keyword.isBlank()) {
            return SearchPage(emptyList(), false)
        }
        val pageNumber = (rule.pagination?.start ?: 1).toLong() + page - 1
        val variables = mapOf("keyword" to keyword, "page" to pageNumber.toString())
        val response = fetch(source, rule.request, source.baseUrl, variables, rule.response, rule.responseCharset)
        if (catalog && response.bodyText.toByteArray(Charsets.UTF_8).size > 2 * 1024 * 1024) {
            throw SourceException("公开书目响应超过 2 MiB")
        }
        val items = books(source, response, rule.response, rule.list, rule.fields)
        val filter = rule.filterFields ?: listOf("title")
        val result = if (catalog) {
            val term = keyword.trim().simpleLowercase()
            items.filter { item -> filter.any { field ->
                val text = when (field) {
                    "author" -> item.author
                    "kind" -> item.kind
                    else -> item.title
                }
                text?.trim()?.simpleLowercase()?.contains(term) == true
            } }.distinctBy { it.bookUrl }.take(100)
        } else items.distinctBy { it.bookUrl }
        return SearchPage(result, rule.pagination != null && result.isNotEmpty())
    }

    suspend fun explore(source: BookSourceRule, index: Int, page: Int): SearchPage {
        val definition = source.definition
        val rule = definition.discover ?: throw SourceException("来源「${source.name}」未配置发现规则")
        val category = rule.categories.getOrNull(index) ?: throw SourceException("发现分类不存在")
        val pageable = category.request.hasVariable("page")
        if (page > 1 && !pageable) return SearchPage(emptyList(), false)
        val inherited = definition.search.takeIf { rule.list == null }
        val responseType = rule.response ?: inherited?.response ?: "html"
        val response = fetch(source, category.request, source.baseUrl, mapOf("page" to page.toString()),
            responseType, rule.responseCharset ?: inherited?.responseCharset)
        val items = books(source, response, responseType, rule.list ?: checkNotNull(inherited?.list),
            rule.fields ?: checkNotNull(inherited?.fields)).distinctBy { it.bookUrl }
        return SearchPage(items, pageable && items.isNotEmpty())
    }

    data class DetailPage(val detail: RemoteBookDetail, val response: FetchedPage?)

    suspend fun detail(source: BookSourceRule, bookUrl: String): DetailPage {
        val url = requireNativeUrl(source.baseUrl, bookUrl)
        val rule = source.definition.detail ?: return DetailPage(RemoteBookDetail("", null, null, null, url), null)
        val response = fetch(source, rule.request, url, mapOf("book.url" to url), rule.response, rule.responseCharset)
        val root = response.root(rule.response)
        val parsed = RemoteBookDetail(
            rule.fields["title"]?.value(root).orEmpty(), rule.fields["author"]?.value(root),
            rule.fields["coverUrl"]?.url(root, response.finalUrl), rule.fields["intro"]?.value(root),
            rule.fields["tocUrl"]?.url(root, response.finalUrl) ?: url,
        )
        return DetailPage(parsed, response)
    }

    suspend fun tocForDetail(
        source: BookSourceRule,
        bookUrl: String,
        page: DetailPage,
        limits: SourceTocLimits? = null,
    ): List<RemoteChapter> {
        val detail = source.definition.detail
        val toc = source.definition.toc
        val tocUrl = page.detail.tocUrl
        val sharedPage = page.response?.takeIf { response ->
            detail != null && detail.request == null && toc.request == null &&
                toc.response == detail.response && toc.responseCharset == detail.responseCharset &&
                (tocUrl == nativeUrl(source.baseUrl, bookUrl) || tocUrl == nativeUrl(source.baseUrl, response.finalUrl))
        }
        return toc(source, tocUrl, bookUrl, sharedPage, limits)
    }

    suspend fun toc(
        source: BookSourceRule,
        tocUrl: String,
        bookUrl: String,
        sharedPage: FetchedPage? = null,
        limits: SourceTocLimits? = null,
    ): List<RemoteChapter> {
        val tocLimits = limits ?: SourceTocLimits(MAX_TOC_PAGES, Int.MAX_VALUE, 4)
        val maxPages = tocLimits.maxPages.coerceAtLeast(1)
        val maxChapters = tocLimits.maxChapters.coerceAtLeast(1)
        val maxConcurrency = tocLimits.maxConcurrency.coerceAtLeast(1)
        val definition = source.definition
        val rule = definition.toc
        // Older converters persisted link lists in the single-next field under a generated revision-one ID.
        val legacyPagination = rule.legacyNext || rule.response == "html" && definition.revision == 1L &&
            PORTABLE_LEGADO_ID.matches(definition.id) && rule.next?.isPortableTocLink() == true
        val initial = requireNativeUrl(source.baseUrl, tocUrl)
        val variables = mapOf("book.url" to bookUrl.ifBlank { initial }, "book.tocUrl" to initial)
        val visited = hashSetOf<String>()
        val pending = linkedSetOf(initial)
        val chapters = linkedMapOf<String, String>()
        val titleRule = rule.fields.getValue("title")
        val urlRule = rule.fields.getValue("url")
        var requested = 0
        while (pending.isNotEmpty() && requested < maxPages && chapters.size < maxChapters) {
            val candidates = pending.iterator()
            val wave = buildList {
                while (candidates.hasNext() && size < maxPages - requested) {
                    val candidate = candidates.next()
                    candidates.remove()
                    if (candidate !in visited) add(candidate)
                }
            }
            if (wave.isEmpty()) break
            val first = requested == 0
            requested += wave.size
            coroutineScope {
                val lanes = Semaphore(minOf(wave.size, maxConcurrency))
                val pages = wave.map { current ->
                    async { lanes.withPermit {
                        try {
                            sharedPage.takeIf { first }
                                ?: fetch(source, rule.request.takeIf { first }, current, variables, rule.response, rule.responseCharset)
                        } catch (e: SourceHttpClient.HttpStatusException) {
                            if (legacyPagination && !first && (e.code == 404 || e.code == 410)) null else throw e
                        }
                    } }
                }
                for ((current, page) in wave.zip(pages)) {
                    val response = page.await()
                    if (response == null) {
                        visited.add(current)
                        continue
                    }
                    val finalUrl = requireNativeUrl(source.baseUrl, response.finalUrl)
                    val unseen = visited.add(finalUrl)
                    visited.add(current)
                    if (first && sharedPage != null) nativeUrl(source.baseUrl, bookUrl)?.let(visited::add)
                    if (!unseen) continue
                    val pageBase = checkNotNull(finalUrl.toHttpUrlOrNull())
                    val root = response.root(rule.response)
                    for (row in rule.list.rows(root)) {
                        if (chapters.size >= maxChapters) break
                        val title = titleRule.value(row) ?: continue
                        val chapterUrl = urlRule.url(row, pageBase) ?: continue
                        chapters.putIfAbsent(chapterUrl, title)
                    }
                    rule.next?.let { next ->
                        if (legacyPagination && root is NativeNode.Html) {
                            next.legacyTocValues(root.element).mapNotNullTo(pending) { nativeUrl(pageBase, it) }
                        } else {
                            next.url(root, pageBase)?.let(pending::add)
                        }
                    }
                }
            }
        }
        val sampled = tocLimits.allowPartialToc && chapters.isNotEmpty()
        if (!sampled && chapters.size < maxChapters && pending.any { it !in visited }) {
            throw SourceException("目录分页超过 $maxPages 页，请检查下一页规则")
        }
        if (chapters.isEmpty()) {
            if (sharedPage != null) return toc(source, tocUrl, bookUrl, limits = tocLimits)
            throw SourceException("目录规则未匹配到章节: $tocUrl")
        }
        val entries = chapters.entries.take(maxChapters).toList()
        return (if (rule.order == "reverse") entries.asReversed() else entries).mapIndexed { index, (url, title) ->
            RemoteChapter(index, title, url)
        }
    }

    suspend fun content(
        source: BookSourceRule, chapterUrl: String, otherChapterUrls: Set<String>, userRules: List<PurifyRule>,
    ): RemoteChapterContent {
        val rule = source.definition.content
        var url: String? = requireNativeUrl(source.baseUrl, chapterUrl)
        val variables = mapOf("chapter.url" to url.orEmpty())
        val visited = hashSetOf<String>()
        val otherPages = otherChapterUrls.mapNotNullTo(hashSetOf()) { nativeUrl(source.baseUrl, it) }
        val elements = mutableListOf<ContentElement>()
        for (page in 0..MAX_CONTENT_PAGES) {
            val current = url ?: break
            if (current in visited || page > 0 && current in otherPages) break
            if (page == MAX_CONTENT_PAGES) {
                throw SourceException("本章正文分页超过 $MAX_CONTENT_PAGES 页，请检查下一页规则")
            }
            val response = fetch(source, rule.request.takeIf { page == 0 }, current, variables, rule.response, rule.responseCharset)
            val finalUrl = requireNativeUrl(source.baseUrl, response.finalUrl)
            if (page > 0 && finalUrl in otherPages || !visited.add(finalUrl)) break
            visited.add(current)
            val root = response.root(rule.response)
            val text = rule.body.value(root)
            if (text == null && rule.body.read != "htmlAll") throw SourceException("正文规则未匹配到内容: $chapterUrl")
            if (text == null) {
                url = rule.next?.url(root, response.finalUrl)
                continue
            }
            if (rule.body.read == "html" || rule.body.read == "htmlElements") {
                val body = Jsoup.parseBodyFragment(text, response.finalUrl).body()
                rule.remove.forEach { body.select(it).remove() }
                elements += HtmlToElements(
                    keepImages = true,
                    keepBlocks = false,
                    keepInlineImages = true,
                    preserveLineBreaks = true,
                ).convert(body)
            } else if (rule.body.read in setOf("textNodes", "textElements", "ownText", "htmlAll")) {
                val body = Jsoup.parseBodyFragment(asContentHtml(text), response.finalUrl).body()
                rule.remove.forEach { body.select(it).remove() }
                elements += HtmlToElements(keepImages = true, keepBlocks = false).convert(body)
            } else {
                elements += ContentElement.Paragraph(text.replace("\r\n", "\n").replace('\r', '\n'))
            }
            url = rule.next?.url(root, response.finalUrl)
        }
        val result = Purifier.lenient(userRules).apply(rule.purifier.apply(elements), projectSimplified)
        if (result.isEmpty()) throw SourceException("正文规则未匹配到内容: $chapterUrl")
        return RemoteChapterContent(result)
    }

    private fun books(
        source: BookSourceRule, page: FetchedPage, response: String, list: NativeList, fields: Map<String, NativeSelector>,
    ): List<SearchResult> {
        val base = checkNotNull(page.finalUrl.toHttpUrlOrNull())
        val rows = list.rows(page.root(response))
        val items = rows.mapNotNull { row ->
            val title = fields.getValue("title").value(row) ?: return@mapNotNull null
            val url = fields.getValue("url").url(row, base) ?: return@mapNotNull null
            SearchResult(title = title, bookUrl = url, author = fields["author"]?.value(row),
                coverUrl = fields["coverUrl"]?.url(row, base), intro = fields["intro"]?.value(row),
                latestChapter = fields["latestChapter"]?.value(row), wordCount = fields["wordCount"]?.value(row),
                updateTime = fields["updateTime"]?.value(row),
                kind = fields["kind"]?.value(row), sourceId = source.id, sourceName = source.name)
        }
        if (rows.isNotEmpty() && items.isEmpty()) throw SourceException("结果缺少书名或网址")
        return items
    }

    private suspend fun fetch(
        source: BookSourceRule, request: NativeRequest?, fallbackUrl: String, variables: Map<String, String>,
        response: String, responseCharset: String?,
    ): FetchedPage {
        val settings = request ?: NativeRequest(fallbackUrl)
        val charset = charset(settings.charset)
        val variable = NATIVE_VARIABLE.matchEntire(settings.url)?.groupValues?.get(1)
        val address = if (variable != null && '.' in variable) {
            variables[variable] ?: throw SourceException("请求地址变量缺失: $variable")
        } else {
            NATIVE_VARIABLE.replace(settings.url) { match ->
                val name = match.groupValues[1]
                val value = variables[name] ?: throw SourceException("请求变量缺失")
                val start = match.range.first
                val end = match.range.last + 1
                val path = settings.url.substringBefore('?').substringBefore('#')
                val schemeEnd = path.indexOf("://")
                val pathStart = if (schemeEnd < 0) 0 else path.indexOf('/', schemeEnd + 3).takeIf { it >= 0 } ?: path.length
                if (path.startsWith("//") || start < pathStart || end > path.length || value == "." || value == "..") {
                    throw SourceException("变量须占据完整路径段")
                }
                val wholeSegment = (start == 0 || path[start - 1] == '/') && (end == path.length || path[end] == '/')
                val numericPage = name == "page" && value.isNotEmpty() && value.all { it in '0'..'9' }
                if (!wholeSegment && !numericPage) throw SourceException("变量须占据完整路径段")
                encodePathSegment(value, charset)
            }
        }
        val url = requireNativeUrl(source.baseUrl, address).toHttpUrlOrNull()!!.newBuilder()
        settings.legacyHttp?.let { wire ->
            val legacyVars = variables.toMutableMap().apply {
                get("keyword")?.let { put("keyword", encodeUrlComponent(it, wire.responseCharset)) }
            }
            val target = wire.query?.let {
                encodeNonAsciiQuery(url.build().toString() + "?" + expand(it, legacyVars), wire.responseCharset)
            } ?: url.build().toString()
            val body = wire.body?.let { encodeFormBody(expand(it, legacyVars), wire.responseCharset) }
            return http.fetch(target, settings.method, body,
                source.headers + ("User-Agent" to source.defaultUserAgent),
                charsetOverride = wire.responseCharset, sourceId = source.id)
        }
        for ((name, value) in settings.query) {
            val key = encodeForm(name, charset)
            url.removeAllEncodedQueryParameters(key)
            url.addEncodedQueryParameter(key, encodeForm(expand(value, variables), charset))
        }
        val headers = source.headers.toMutableMap()
        headers["User-Agent"] = source.defaultUserAgent
        val body = when {
            settings.json != null -> {
                headers["Content-Type"] = "application/json"
                expandJson(settings.json, variables).toString()
            }
            settings.form != null -> {
                headers["Content-Type"] = "application/x-www-form-urlencoded"
                settings.form.entries.joinToString("&") { (key, value) ->
                    "${encodeForm(key, charset)}=${encodeForm(expand(value, variables), charset)}"
                }
            }
            else -> null
        }
        return http.fetch(url.build().toString(), settings.method, body, headers,
            charsetOverride = if (response == "json") "UTF-8" else responseCharset,
            sourceId = source.id, requestBodyCharset = "UTF-8")
    }
}

private val BookSourceRule.definition: NativeDefinition get() = checkNotNull(publicNative).rule

private fun String.simpleLowercase(): String = buildString {
    var index = 0
    while (index < this@simpleLowercase.length) {
        val codePoint = this@simpleLowercase.codePointAt(index)
        appendCodePoint(Character.toLowerCase(codePoint))
        index += Character.charCount(codePoint)
    }
}

private sealed interface NativeNode {
    data class Html(val element: Element) : NativeNode
    data class Data(val element: JsonElement) : NativeNode
}

private fun FetchedPage.root(response: String): NativeNode =
    if (response == "json") NativeNode.Data(Json.parseToJsonElement(bodyText.removePrefix("\uFEFF")))
    else NativeNode.Html(Jsoup.parse(bodyText, finalUrl).apply { outputSettings().prettyPrint(false) })

private fun List<NativeHtmlStep>.select(root: Element): List<Element> =
    fold(listOf(root)) { nodes, step ->
        nodes.flatMap { node ->
            val matches = when {
                step.children -> node.children()
                step.text != null -> node.getElementsContainingOwnText(step.text)
                step.css == ":scope" -> listOf(node)
                else -> node.select(checkNotNull(step.evaluator))
            }
            step.exclude?.let { indices ->
                val excluded = indices.mapTo(hashSetOf()) { if (it < 0) matches.size + it else it }
                return@flatMap matches.filterIndexed { index, _ -> index !in excluded }
            }
            val index = step.index ?: return@flatMap matches
            listOfNotNull(matches.getOrNull(if (index < 0) matches.size + index else index))
        }
    }

private fun NativeList.rows(root: NativeNode): List<NativeNode> {
    alternatives?.let { options ->
        return options.firstNotNullOfOrNull { it.rows(root).takeIf { rows -> rows.isNotEmpty() } }.orEmpty()
    }
    return when (root) {
        is NativeNode.Html -> if (css == ":scope") listOf(root)
            else (steps?.select(root.element) ?: root.element.select(checkNotNull(cssEvaluator))).map { NativeNode.Html(it) }
        is NativeNode.Data -> nativeJsonPath(checkNotNull(jsonPath), root.element).map { NativeNode.Data(it) }
    }
}

private fun NativeSelector.htmlMatches(root: Element): List<Element> = when {
    css == ":scope" -> listOf(root)
    steps != null -> steps.select(root)
    else -> root.select(checkNotNull(cssEvaluator))
}

private fun NativeSelector.isPortableTocLink(): Boolean =
    alternatives?.all { it.isPortableTocLink() } ?: (urlTemplate == null && (attr == "href" || attr == "content"))

private fun NativeSelector.legacyTocValues(root: Element): List<String> {
    alternatives?.let { options ->
        return options.firstNotNullOfOrNull { it.legacyTocValues(root).takeIf(List<String>::isNotEmpty) }.orEmpty()
    }
    val attribute = checkNotNull(attr)
    return htmlMatches(root).asSequence()
        .map { it.attr(attribute) }
        .filter(String::isNotBlank)
        .map { if (replace.isEmpty()) it else purifier.apply(it) }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .toList()
}

private fun NativeSelector.value(root: NativeNode): String? {
    alternatives?.let { options ->
        if (replace.isNotEmpty() && root is NativeNode.Html) {
            return options.asSequence().flatMap { it.htmlMatches(root.element).asSequence() }.map(Element::text)
                .filter(String::isNotEmpty).map { purifier.apply(it) }.filter(String::isNotEmpty)
                .joinToString("\n").takeIf(String::isNotBlank)
        }
        return if (join) options.mapNotNull { it.value(root) }.joinToString("\n").takeIf(String::isNotBlank)
        else options.firstNotNullOfOrNull { it.value(root) }
    }
    val firstMatch = replace.singleOrNull()?.takeIf { it.legacyFirstMatch }
    fun replaceValue(value: String): String = when {
        firstMatch != null -> runCatching {
            replaceLegadoFirstMatch(firstMatch.firstMatchRegex, value, firstMatch.replacement)
        }.getOrDefault("")
        replace.isEmpty() -> value
        else -> purifier.apply(value)
    }
    fun clean(value: String): String? =
        replaceValue(value).trim().takeIf(String::isNotEmpty)

    if (join && root is NativeNode.Html) {
        val attribute = checkNotNull(attr)
        return htmlMatches(root.element).asSequence().map { it.attr(attribute) }.filter(String::isNotBlank)
            .distinct().map(::replaceValue).filter(String::isNotEmpty).joinToString("\n").takeIf(String::isNotBlank)
    }

    fun read(element: Element): String? = clean(when {
        attr != null -> element.attr(attr)
        read == "html" -> element.html()
        else -> element.text()
    })

    return when (root) {
        is NativeNode.Html -> {
            if (css == ":scope" && read == null) return read(root.element)
            val matches = htmlMatches(root.element)
            when (read) {
                "htmlElements" -> clean(matches.joinToString("") { element ->
                    element.clone().apply { select("script, style").remove() }.outerHtml()
                })
                "htmlAll" -> matches.takeIf { it.isNotEmpty() }?.joinToString("", transform = Element::outerHtml)
                    ?.let(::replaceValue)?.takeIf(String::isNotEmpty)
                "textNodes", "textElements", "ownText" -> matches.mapNotNull { element ->
                    val text = when (read) {
                        "textNodes" -> element.textNodes().map { it.wholeText.trim { char -> char <= ' ' } }
                            .filter(String::isNotEmpty).joinToString("\n")
                        "ownText" -> element.ownText()
                        else -> element.text()
                    }
                    replaceValue(text).takeIf(String::isNotEmpty)
                }.joinToString("\n").takeIf(String::isNotBlank)
                else -> matches.firstNotNullOfOrNull(::read)
            }
        }
        is NativeNode.Data -> nativeJsonPath(checkNotNull(jsonPath), root.element).firstNotNullOfOrNull { value ->
            val primitive = value as? JsonPrimitive
            if (primitive == null || primitive is JsonNull || !primitive.isString && primitive.content.toDoubleOrNull() == null) {
                null
            } else clean(primitive.content)
        }
    }
}

private fun NativeSelector.url(root: NativeNode, base: String): String? =
    base.toHttpUrlOrNull()?.let { url(root, it) }

private fun NativeSelector.url(root: NativeNode, base: HttpUrl): String? {
    val template = urlTemplate ?: return value(root)?.let { nativeUrl(base, it) }
    val slots = parts ?: mapOf("value" to this)
    val values = slots.mapValues { (_, selector) ->
        val value = selector.value(root)?.takeUnless { it == "." || it == ".." } ?: return null
        encodePathSegment(value, Charsets.UTF_8)
    }
    return nativeUrl(base, expand(template, values))
}

private fun expand(value: String, vars: Map<String, String>): String =
    NATIVE_VARIABLE.replace(value) { vars[it.groupValues[1]] ?: throw SourceException("请求变量缺失: ${it.value}") }

private fun expandJson(value: JsonElement, vars: Map<String, String>): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.mapValues { (_, item) -> expandJson(item, vars) })
    is JsonArray -> JsonArray(value.map { expandJson(it, vars) })
    is JsonPrimitive -> when {
        !value.isString -> value
        value.content == "{{page}}" -> JsonPrimitive(vars["page"]?.toLong() ?: throw SourceException("页码变量缺失"))
        else -> JsonPrimitive(expand(value.content, vars))
    }
}

private fun nativeUrl(base: String, value: String): String? {
    return base.toHttpUrlOrNull()?.let { nativeUrl(it, value) }
}

private fun nativeUrl(base: HttpUrl, value: String): String? {
    if ('\\' in value || value.any(Char::isISOControl)) return null
    val url = base.resolve(value) ?: return null
    if (url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return if (url.fragment == null) url.toString() else url.newBuilder().fragment(null).build().toString()
}

private fun requireNativeUrl(base: String, value: String): String =
    nativeUrl(base, value) ?: throw SourceException("原生来源网址不受支持")

private fun encodeForm(value: String, charset: Charset): String {
    if (!charset.newEncoder().canEncode(value)) throw SourceException("参数无法用 ${charset.name()} 编码")
    return URLEncoder.encode(value, charset.name()).replace("*", "%2A").replace("%7E", "~")
}

private fun encodePathSegment(value: String, charset: Charset): String =
    encodeForm(value, charset).replace("+", "%20")
