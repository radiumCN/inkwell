package com.radium.inkwell.core.source

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.radium.inkwell.core.util.toHex
import java.security.MessageDigest
import java.util.regex.Pattern

/** The common Legado subset which can be represented as a portable V1 file without dropping rules. */
object PortableSourceImport {
    /** 书架迁移时也要认出由同一网址转换的本机来源。 */
    fun sourceId(originalId: String): String = NATIVE_SOURCE_ID_PREFIX + "legado." + originHash(originalId)

    private fun originHash(originalId: String): String =
        MessageDigest.getInstance("SHA-256").digest(originalId.toByteArray()).toHex()

    private val sourceUrl = Regex("""https?://[A-Za-z0-9.-]+(?::[0-9]+)?(?:/[A-Za-z0-9/_.-]*)?(?:#[^\s]*)?""")
    private const val NAME = "[A-Za-z_][A-Za-z0-9_-]*"
    private const val ATTRIBUTE = """\[$NAME(?:[~|^$*]?=(?:[A-Za-z0-9_.:-]+|"[A-Za-z0-9_.:;#% -]+"|'[A-Za-z0-9_.:;#% -]+'))?]"""
    private const val QUALIFIER = """(?:[.#]$NAME|$ATTRIBUTE|:(?:first-child|last-child|nth-child\(\d{1,3}\)))"""
    private const val COMPOUND = "(?:$NAME$QUALIFIER*|$QUALIFIER+)"
    private val css = Regex("$COMPOUND(?:(?: *> *| +)$COMPOUND)*")
    private val contentContainer = Regex("(?:div|article|section)#$NAME")
    private val index = Regex("""(?:\.(-?\d{1,4})|\[(-?\d{1,4})])$""")
    private val exclusion = Regex("""!(-?\d{1,4}(?::-?\d{1,4})*)$""")
    private val requestPath = Regex("""(?!//)[A-Za-z0-9/_.-]+""")
    private val queryName = Regex(NAME)
    private val literal = Regex("[A-Za-z0-9_.~-]*")
    private val portableRegex = Regex("""(?:[^\\\r\n]|\\[dDsSwWnrt\\_.+?*()\[\]{}^$|/ <>:=!#%&~,;@'"-])+""")
    private val unsupportedRegex = Regex("""\(\?|&&|[+*?}]\+""")
    private val groupReference = Regex("""\$(\d)(?!\d)""")
    private val urlReplacement = Regex("""(?:[A-Za-z0-9:/._-]|\$[0-9])*""")
    private val searchFields = mapOf(
        "name" to "title", "bookUrl" to "url", "author" to "author", "kind" to "kind", "intro" to "intro", "coverUrl" to "coverUrl",
        "lastChapter" to "latestChapter", "wordCount" to "wordCount", "updateTime" to "updateTime",
    )
    private val detailFields = mapOf(
        "name" to "title", "author" to "author", "intro" to "intro", "coverUrl" to "coverUrl", "tocUrl" to "tocUrl",
    )

    fun convert(raw: JsonObject, legacy: BookSourceRule): BookSourceRule? = runCatching {
        require(!legacy.hasLogin && legacy.loginCheckJs.isNullOrBlank() && legacy.jsLib.isNullOrBlank())
        raw.requireKnown(setOf(
            "bookSourceUrl", "bookSourceName", "bookSourceGroup", "bookSourceType", "enabled", "enabledExplore",
            "customOrder", "lastUpdateTime", "respondTime", "weight", "header", "searchUrl", "ruleSearch",
            "ruleBookInfo", "ruleToc", "ruleContent", "ruleExplore", "exploreUrl", "bookSourceComment",
            "enabledCookieJar", "bookUrlPattern", "sourceUrl", "sourceVersion", "updatedAt",
        ))
        val originalId = raw.text("bookSourceUrl")
        require(originalId == legacy.id && sourceUrl.matches(originalId))
        val base = legacy.baseUrl
        val origin = base.substringBefore("://") + "://" + base.substringAfter("://").substringBefore('/')
        val baseDirectory = if (base == origin) "$origin/" else base.substringBeforeLast('/') + "/"
        val header = raw["header"]?.takeUnless(::empty)?.let {
            if (it is JsonObject) it else Json.parseToJsonElement(raw.text("header")) as JsonObject
        }
        val headers = linkedMapOf<String, String>()
        header.orEmpty().forEach { (name, entry) ->
            val key = name.lowercase()
            require(key !in headers && key in setOf("user-agent", "accept", "accept-language", "referer"))
            val value = (entry as JsonPrimitive).takeIf { it.isString }?.content.orEmpty()
                .let { if (key == "referer") it.replace("{{baseUrl}}", base) else it }
            require(value.isNotBlank() && value.all { char -> char in ' '..'~' } && "{{" !in value)
            headers[key] = value
        }
        val userAgent = headers.remove("user-agent")
        require(userAgent != null || !legacy.isNativeDraft)

        val toc = raw.stage("ruleToc", setOf("chapterList", "chapterName", "chapterUrl", "nextTocUrl", "updateTime", "isVip", "isVolume", "isPay"))
        val tocList = toc.text("chapterList")
        val tocNext = toc.text("nextTocUrl").takeIf(String::isNotBlank)?.let { selector(it, "tocNext") }
        // Legado follows every URL. V1 follows one, except for its option list compatibility mode.
        require(tocNext == null || tocNext.attr == "value" || tocNext.replace.isEmpty() &&
            (tocNext.css == ":scope" || tocNext.steps?.all { it.index != null } == true))
        val content = raw.stage("ruleContent", setOf("content", "nextContentUrl", "replaceRegex", "imageStyle", "title"))
        val detail = raw.stage("ruleBookInfo", detailFields.keys + setOf("kind", "lastChapter", "wordCount", "updateTime", "status", "downloadUrls"))
            .fields(detailFields).takeIf { it.isNotEmpty() }
        val search = raw.stage("ruleSearch", searchFields.keys + setOf("bookList", "checkKeyWord"))
        val address = raw.text("searchUrl")
        val nativeSearch = if (address.isBlank()) {
            require(search.values.all(::empty))
            null
        } else {
            val request = request(address, base, origin, keywordRequired = true)
            NativeSearch(
                request, list(search.text("bookList")),
                search.fields(searchFields),
                pagination = if (request.hasVariable("page")) NativePagination("page", 1) else null,
                checkKeyword = search.text("checkKeyWord").takeIf(String::isNotBlank),
            )
        }
        val categories = if (legacy.enabledExplore) categories(legacy.exploreUrl?.trim().orEmpty(), base, origin) else emptyList()
        val explore = if (categories.isNotEmpty()) {
            val rules = raw.stage("ruleExplore", searchFields.keys + setOf("bookList", "checkKeyWord"))
            if (rules.text("bookList").isBlank()) {
                // Web's Legado reader falls back to search only when ruleExplore is absent.
                require(legacy.ruleExplore == null && nativeSearch != null)
                NativeDiscover(categories)
            } else NativeDiscover(categories, list(rules.text("bookList")), rules.fields(searchFields))
        } else null
        val id = originHash(originalId)
        val definition = NativeDefinition(
            format = "inkwell.book-source", schemaVersion = JsonPrimitive(1), id = "legado.$id",
            name = raw.text("bookSourceName").ifBlank { originalId }, revision = 1,
            baseUrl = baseDirectory, userAgent = userAgent, legacyUserAgent = userAgent == null,
            headers = headers.takeIf { it.isNotEmpty() },
            description = raw.text("bookSourceComment").takeIf(String::isNotBlank),
            search = nativeSearch, discover = explore, detail = detail?.let { NativeDetail(it) },
            toc = NativeToc(
                list = list(tocListExpression(tocList)),
                fields = mapOf("title" to selector(toc.text("chapterName"), "title"), "url" to selector(toc.text("chapterUrl"), "url")),
                next = tocNext,
                legacyNext = tocNext?.attr == "value",
                order = if (tocList.startsWith("-")) "reverse" else "document",
            ),
            content = NativeContent(
                body = selector(content.text("content"), "body"),
                next = content.text("nextContentUrl").takeIf(String::isNotBlank)?.let { selector(it, "url") },
                purify = content.text("replaceRegex").takeIf(String::isNotBlank)?.let {
                    require(!it.contains("@js", true) && !it.contains("<js>", true))
                    parseReplaceRegex(it).also { rules -> require(rules.isNotEmpty()) }
                        .map { rule -> replacement(rule.pattern, rule.replacement, contentPurify = true) }
                }.orEmpty(),
            ),
        )
        BookSourceRule.fromJson(Json.encodeToString(NativeDefinition.serializer(), definition))
            .copy(enabled = legacy.enabled, bookSourceGroup = legacy.group)
    }.getOrNull()

    private fun JsonObject.stage(key: String, fields: Set<String>): JsonObject {
        val value = this[key]
        if (value == null || empty(value)) return JsonObject(emptyMap())
        val stage = if (value is JsonObject) value else Json.parseToJsonElement(text(key)) as JsonObject
        return stage.also { it.requireKnown(fields) }
    }

    private fun JsonObject.requireKnown(keys: Set<String>) {
        require(all { (key, value) ->
            key in keys || empty(value) || key in setOf("customButton", "eventListener", "enabledReview") && value == JsonPrimitive(false)
        })
    }

    private fun empty(value: JsonElement): Boolean = when (value) {
        JsonNull -> true
        is JsonPrimitive -> value.isString && value.content.trim() in setOf("", "[]", "{}")
        is JsonObject -> value.isEmpty()
        is JsonArray -> value.isEmpty()
    }

    private fun JsonObject.text(key: String): String {
        val value = this[key] ?: return ""
        if (value == JsonNull) return ""
        require(value is JsonPrimitive && value.isString)
        return value.content.trim()
    }

    private fun JsonObject.fields(mapping: Map<String, String>): Map<String, NativeSelector> =
        mapping.mapNotNull { (from, to) -> text(from).takeIf(String::isNotBlank)?.let { to to selector(it, to) } }.toMap()

    private fun request(raw: String, base: String, origin: String, keywordRequired: Boolean): NativeRequest {
        val address = raw.trim().replace("{{baseUrl}}", base)
        val hasOptions = ",{" in address
        val target = if (hasOptions) address.substringBefore(",{").trimEnd() else address
        val path = target.substringBefore('?').let {
            when {
                it == origin -> "/"
                it.startsWith("$origin/") -> it.removePrefix(origin)
                else -> it
            }
        }
        require(requestPath.matches(path.replace("{{page}}", "1")))
        if (hasOptions) {
            require(!target.endsWith('?'))
            val optionText = "{" + address.substringAfter(",{")
            val options = runCatching { Json.parseToJsonElement(optionText) }
                .getOrElse { Json.parseToJsonElement(optionText.replace('\'', '"')) } as JsonObject
            require(options.keys.all { it in setOf("method", "body", "charset", "inputCharset", "webView") })
            require(options["webView"] == null || options["webView"] == JsonPrimitive(false))
            require(options.filterKeys { it != "webView" }.values.all {
                it is JsonNull || it is JsonPrimitive && it.isString && it.content == it.content.trim()
            })
            val method = options.text("method").ifBlank { "GET" }.uppercase()
            require(method in setOf("GET", "POST"))
            fun template(text: String, form: Boolean = false) = text.replace("{{key}}", "{{keyword}}")
                .also { require(validLegacyParameters(it, form)) }
            fun codec(key: String) = options.text(key).lowercase().takeIf(String::isNotBlank)?.also {
                require(it in portableLegacyCharsets)
            }
            val wire = NativeLegacyHttp(
                query = target.substringAfter('?', "").takeIf(String::isNotEmpty)?.let { template(it) },
                body = options.text("body").takeIf(String::isNotBlank)?.let { template(it, form = true) },
                responseCharset = codec("charset"), inputCharset = codec("inputCharset"),
            )
            require((method == "POST") == (wire.body != null))
            val result = NativeRequest(path, method = method, legacyHttp = wire)
            require(result.hasVariable("keyword") == keywordRequired)
            return result
        }
        val query = linkedMapOf<String, String>()
        if ('?' in address) for (item in address.substringAfter('?').split('&')) {
            val name = item.substringBefore('=')
            val value = item.substringAfter('=', "")
            require('=' in item && queryName.matches(name) && name !in query)
            query[name] = when {
                value in setOf("{{key}}", "{{keyword}}") && keywordRequired -> "{{keyword}}"
                value == "{{page}}" -> "{{page}}"
                literal.matches(value) -> value
                else -> error("不支持的请求参数")
            }
        }
        require(!keywordRequired || "{{keyword}}" in query.values)
        return NativeRequest(path, query = query)
    }

    private fun categories(raw: String, base: String, origin: String): List<NativeCategory> {
        if (raw.isBlank()) return emptyList()
        require(!raw.startsWith("@js", ignoreCase = true) && !raw.contains("<js>", ignoreCase = true))
        val entries = if (raw.startsWith("[")) {
            (Json.parseToJsonElement(raw) as JsonArray).mapNotNull {
                val entry = it as JsonObject
                entry.requireKnown(setOf("title", "url", "style"))
                val title = entry.text("title")
                val url = entry.text("url")
                if (title.isEmpty() || url.isEmpty()) null else title to url
            }
        } else {
            val lines = raw.replace("\r\n", "\n")
            require('\r' !in lines)
            lines.split('\n').map { it.trim().trimEnd('&') }.filter(String::isNotBlank).map { line ->
                require("::" in line && "&&" !in line)
                line.substringBefore("::").trim() to line.substringAfter("::").trim()
            }
        }
        return entries.map { (title, url) ->
            require(title.isNotBlank() && url.isNotBlank())
            NativeCategory(title, request(url, base, origin, keywordRequired = false))
        }
    }

    private fun list(value: String): NativeList {
        if ("||" in value) {
            val branches = value.split("||")
            require(branches.size in 2..6 && "&&" !in value && "%%" !in value)
            return NativeList(alternatives = branches.map { list(it.trim()) })
        }
        require(value.isNotBlank() && value.length <= 400)
        if (value.startsWith("@css:")) return NativeList(css = checkedCss(value.removePrefix("@css:").trim()))
        val steps = value.split('@').map { segment ->
            val step = segment.trim()
            val excluded = exclusion.find(step)
            val pick = if (excluded == null) index.find(step) else null
            val selected = step.substring(0, (excluded ?: pick)?.range?.first ?: step.length)
            val position = pick?.groupValues?.drop(1)?.first(String::isNotBlank)?.toInt()
            val excludedIndices = excluded?.groupValues?.get(1)?.split(':')?.map(String::toInt)?.distinct()
            if (selected == "children") NativeHtmlStep(children = true, index = position, exclude = excludedIndices)
            else if (selected.startsWith("text.")) {
                val text = selected.removePrefix("text.").trim()
                require(portableTextSelector.matches(text))
                NativeHtmlStep(text = text, index = position, exclude = excludedIndices)
            }
            else {
                val translated = when {
                    selected.startsWith("class.") -> selected.removePrefix("class.").split(Regex("[ .]+"))
                        .also { require(it.all(queryName::matches)) }.joinToString(".", prefix = ".")
                    selected.startsWith("id.") -> "#" + selected.removePrefix("id.").also { require(queryName.matches(it)) }
                    selected.startsWith("tag.") -> selected.removePrefix("tag.").also { require(queryName.matches(it)) }
                    else -> selected
                }
                NativeHtmlStep(checkedCss(translated), index = position, exclude = excludedIndices)
            }
        }
        require(steps.size <= 8)
        val single = steps.singleOrNull()
        return if (single?.css != null && single.index == null && single.exclude == null) NativeList(css = single.css) else NativeList(steps = steps)
    }

    private fun checkedCss(value: String): String = value.also { require(it.length <= 200 && css.matches(it)) }

    private fun replacement(pattern: String, value: String, contentPurify: Boolean = false): NativeReplacement {
        val normalized = if (contentPurify) normalizeLegacyUnicodeEscapes(pattern) else pattern
        require(pattern.length in 1..240 && portableRegex.matches(normalized) && !unsupportedRegex.containsMatchIn(normalized) &&
            "{{" !in pattern && "}}" !in pattern && "{{" !in value && "}}" !in value &&
            '\\' !in value && '$' !in groupReference.replace(value, ""))
        if ('$' in value) {
            val groups = Pattern.compile(pattern).matcher("").groupCount()
            require(groupReference.findAll(value).all { it.groupValues[1].toInt() <= groups })
        }
        return NativeReplacement(pattern, value, legacyUnicodeEscapes = normalized != pattern)
    }

    private fun selector(value: String, field: String): NativeSelector {
        val bits = value.split("##", limit = 5)
        val firstMatch = field == "coverUrl" && bits.size == 4 && bits[3] == "#" && !bits[2].endsWith('#')
        require(bits.size <= 3 || firstMatch)
        val raw = bits[0].trim()
        val append = "&&" in raw
        if ("||" in raw || append) {
            val replace = if (bits.size == 1) emptyList() else {
                require(append && field == "kind")
                listOf(replacement(bits[1], bits.getOrElse(2) { "" }))
            }
            require(field != "body" && "%%" !in raw && !(append && "||" in raw))
            require(!append || field in setOf("kind", "intro"))
            val branches = raw.split(if (append) "&&" else "||")
            require(branches.size in 2..6)
            val alternatives = branches.map { selector(it.trim(), field) }
            require(field != "tocNext" || alternatives.none { it.attr == "value" })
            return NativeSelector(alternatives = alternatives, join = append, replace = replace)
        }
        val expression = if (raw.startsWith("@css:")) raw else raw.removePrefix("@")
        val rules = if (bits.size == 1) emptyList()
            else listOf(replacement(bits[1], bits.getOrElse(2) { "" }).copy(legacyFirstMatch = firstMatch))
        val urlCapture = field in setOf("tocUrl", "coverUrl") && rules.any { '$' in it.replacement }
        if (field in setOf("url", "tocUrl", "tocNext", "coverUrl")) require(
            rules.all { urlReplacement.matches(it.replacement) && ('$' !in it.replacement || urlCapture) },
        )
        val cssWithoutExtractor = expression.startsWith("@css:") && expression.count { it == '@' } == 1
        val mode = if (cssWithoutExtractor) "text" else expression.substringAfterLast('@').trim()
        val selected = when {
            cssWithoutExtractor -> list(expression)
            '@' in expression -> list(expression.substringBeforeLast('@'))
            else -> NativeList(css = ":scope")
        }
        require(when (field) {
            "body" -> mode in setOf("html", "all", "text", "textNodes", "ownText") && selected.css != ":scope"
            "url", "tocUrl" -> mode in setOf("href", "content")
            "tocNext" -> mode in setOf("href", "content") || mode == "value" && rules.isEmpty() &&
                (selected.css == "option" || selected.steps?.lastOrNull()?.css == "option")
            "coverUrl" -> mode in setOf("src", "_src", "data-src", "data-original", "content", "href")
            "intro" -> mode in setOf("text", "content", "html", "textNodes", "ownText", "title")
            else -> mode in setOf("text", "content", "ownText", "textNodes")
        })
        return when (mode) {
            "text" -> NativeSelector(css = selected.css, steps = selected.steps, replace = rules,
                read = if (field == "body") "textElements" else null)
            "html" -> NativeSelector(css = selected.css, steps = selected.steps, replace = rules, read =
                if (field == "body" && rules.isEmpty() && selected.css?.let(contentContainer::matches) == true) "html"
                else "htmlElements")
            "all" -> NativeSelector(css = selected.css, steps = selected.steps, read = "htmlAll", replace = rules)
            "title" -> NativeSelector(css = selected.css, steps = selected.steps, attr = mode, join = true, replace = rules)
            "textNodes", "ownText" -> NativeSelector(css = selected.css, steps = selected.steps, read = mode, replace = rules)
            else -> NativeSelector(css = selected.css, steps = selected.steps, attr = mode, replace = rules,
                legacyAttr = urlCapture || firstMatch)
        }
    }
}

private val legacyEscapedUnit = Regex("""\\.""")
private const val LEGACY_ESCAPED_PUNCTUATION = "（）《》【】〔〕「」『』［］〈〉。，、：；！？…“”‘’"

internal fun normalizeLegacyUnicodeEscapes(pattern: String): String =
    legacyEscapedUnit.replace(pattern) { match ->
        if (match.value[1] in LEGACY_ESCAPED_PUNCTUATION) match.value.substring(1) else match.value
    }
