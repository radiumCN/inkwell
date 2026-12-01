package com.radium.inkwell.core.source.detect

import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.NativeContent
import com.radium.inkwell.core.source.NativeDefinition
import com.radium.inkwell.core.source.NativeDetail
import com.radium.inkwell.core.source.NativeList
import com.radium.inkwell.core.source.NativePagination
import com.radium.inkwell.core.source.NativeRequest
import com.radium.inkwell.core.source.NativeSearch
import com.radium.inkwell.core.source.NativeSelector
import com.radium.inkwell.core.source.NativeToc
import com.radium.inkwell.core.source.splitUrlOptions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import java.net.URLDecoder
import java.util.UUID

/** The wizard records static selectors and a captured search form. Validate them through V1 before saving. */
object NativeWizardDraft {
    fun build(draft: BookSourceRule): BookSourceRule {
        val toc = requireNotNull(draft.ruleToc)
        val content = requireNotNull(draft.ruleContent)
        require(content.replaceRegex.isNullOrBlank()) { "自定义净化规则请保存为 Legado" }
        val detail = draft.ruleBookInfo?.let {
            require(it.init.isNullOrBlank()) { "详情初始化脚本需要 Legado 格式" }
            fields("title" to it.name, "author" to it.author, "intro" to it.intro, "coverUrl" to it.coverUrl,
                "tocUrl" to it.tocUrl).takeIf { fields -> fields.isNotEmpty() }?.let { fields -> NativeDetail(fields) }
        }
        val search = draft.search?.let { rule ->
            val address = requireNotNull(draft.searchUrl)
            val (target, options) = splitUrlOptions(address) ?: (address to null)
            require(options?.webView != true && options?.inkwellSearch == null &&
                options?.headers.orEmpty().keys.all { it.equals("Content-Type", ignoreCase = true) }) {
                "需要浏览器会话或专用请求头的搜索请保存为 Legado"
            }
            val request = NativeRequest(
                url = keyword(target.substringBefore('?')),
                method = options?.method ?: "GET",
                charset = options?.charset ?: "UTF-8",
                query = params(target.substringAfter('?', "")),
                form = options?.body?.let(::params),
            )
            NativeSearch(request, NativeList(css = list(rule.bookList)),
                fields("title" to rule.name, "url" to rule.bookUrl, "author" to rule.author,
                    "intro" to rule.intro, "coverUrl" to rule.coverUrl, "kind" to rule.kind),
                responseCharset = options?.charset,
                pagination = if (request.hasVariable("page")) NativePagination("page", 1) else null)
        }
        val chapters = requireNotNull(toc.chapterList).trim()
        val v1 = NativeDefinition(
            format = "inkwell.book-source", schemaVersion = JsonPrimitive(1), id = "local.${UUID.randomUUID()}",
            revision = 1, name = draft.name, baseUrl = draft.baseUrl.trimEnd('/') + "/", userAgent = draft.defaultUserAgent,
            search = search, detail = detail,
            toc = NativeToc(
                list = NativeList(css = list(chapters.removePrefix("-").removePrefix("+"))),
                fields = fields("title" to toc.chapterName, "url" to toc.chapterUrl),
                next = toc.nextTocUrl?.takeIf(String::isNotBlank)?.let(::field),
                order = if (chapters.startsWith('-')) "reverse" else "document",
            ),
            content = NativeContent(
                body = field(requireNotNull(content.content)),
                next = content.nextContentUrl?.takeIf(String::isNotBlank)?.let(::field),
            ),
        )
        return BookSourceRule.fromJson(Json.encodeToString(NativeDefinition.serializer(), v1))
            .copy(bookSourceGroup = draft.group)
    }

    private fun fields(vararg fields: Pair<String, String?>): Map<String, NativeSelector> =
        fields.mapNotNull { (name, rule) ->
            if (rule.isNullOrBlank()) return@mapNotNull null
            // The detector's author cleanup is optional metadata and uses Legado's field replacement syntax.
            if (name == "author" && rule.endsWith("##${BookInfoDetector.AUTHOR_STRIP.pattern}")) return@mapNotNull null
            name to field(rule)
        }.toMap()

    private fun list(rule: String?): String = requireNotNull(rule).trim().removePrefix("@css:").also {
        require(it.isNotBlank() && '@' !in it && "##" !in it) { "这个列表规则需要 Legado 格式" }
    }

    private fun field(rule: String): NativeSelector {
        val raw = rule.trim()
        if (raw == "text") return NativeSelector(css = ":scope")
        if (raw == "href" || raw == "src") return NativeSelector(css = ":scope", attr = raw)
        if (raw.startsWith("tag.td.") && raw.endsWith("@text")) {
            val column = raw.removePrefix("tag.td.").removeSuffix("@text").toIntOrNull()
            require(column != null && column in 0 until Int.MAX_VALUE) { "表格列号无效" }
            return NativeSelector(css = "td:nth-of-type(${column + 1})")
        }
        require(raw.startsWith("@css:")) { "这个字段规则需要 Legado 格式" }
        val selector = raw.removePrefix("@css:")
        val mode = selector.substringAfterLast('@', "text")
        val css = selector.substringBeforeLast('@', selector)
        require(css.isNotBlank() && '@' !in css && "##" !in css &&
            (mode in setOf("text", "html", "href", "src", "content") || mode.startsWith("data-"))) {
            "这个字段规则需要 Legado 格式"
        }
        return NativeSelector(css = css, attr = mode.takeUnless { it == "text" || it == "html" },
            read = "html".takeIf { mode == it })
    }

    private fun params(raw: String): Map<String, String> = raw.split('&').filter(String::isNotEmpty).associate {
        val key = URLDecoder.decode(it.substringBefore('='), "UTF-8")
        key to keyword(URLDecoder.decode(it.substringAfter('=', ""), "UTF-8"))
    }

    private fun keyword(raw: String): String = raw.replace("{{key}}", "{{keyword}}")
}
