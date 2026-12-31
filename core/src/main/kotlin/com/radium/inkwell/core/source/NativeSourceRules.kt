package com.radium.inkwell.core.source

import com.radium.inkwell.core.source.NativeTemplate.Expression
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Android 的本地原生规则。与书源记录同生命周期，由当前规则生成，不写入来源 JSON 或备份。
 * 请求、结果组装、正文分段和地址解析仍经过同一条链路，以保留旧书的地址、章节顺序和正文偏移。
 */
internal class NativeSourceRules(
    val discover: List<ExploreItem>,
    val contentPurifier: Purifier,
    private val lists: Map<String, RuleNode>,
    private val fields: Map<String, RuleNode>,
) {
    val isReadOnly: Boolean = lists.values.all { it.isReadOnly() } && fields.values.all { it.isReadOnly() }

    fun list(rule: String): RuleNode? = lists[rule]
    fun field(rule: String): RuleNode? = fields[rule]
}

/** 只允许已确认没有变量写入的规则共享上下文。兼容节点可能在求值时解释新的规则。 */
private fun RuleNode.isReadOnly(): Boolean = when (this) {
    is HtmlSelection, is StoredSourceVariable, is RuleNode.XPath -> true
    is RuleNode.JsonPath -> "{$." !in path
    is InferredSelection -> html.isReadOnly() && json.isReadOnly()
    is TemplateValue -> template.isReadOnly()
    // JsonPath 兜底在这里直接读路径，不再执行内嵌表达式。
    is JsonInterpolation -> template.isReadOnly() && (path is RuleNode.JsonPath || path.isReadOnly())
    is RuleNode.Pipe -> source.isReadOnly() && ops.all {
        it is PipeOp.RegexReplace || it is PipeOp.RegexReplaceFirst
    }
    is RuleNode.Fallback -> options.all { it.isReadOnly() }
    is RuleNode.Concat -> parts.all { it.isReadOnly() }
    is RuleNode.Interleave -> parts.all { it.isReadOnly() }
    is RuleNode.Legado, is RuleNode.Literal, is RuleNode.Js, is RuleNode.RegexRule -> false
}

private fun NativeTemplate.isReadOnly(): Boolean = bindings.all { binding ->
    when (val expression = binding.expression) {
        Expression.BaseUrl -> true
        is Expression.Html -> expression.node.isReadOnly()
        is Expression.Json -> expression.node.isReadOnly()
    }
}

internal sealed interface NativeSourcePreparation {
    data class Ready(val rules: NativeSourceRules) : NativeSourcePreparation
    enum class Legacy : NativeSourcePreparation {
        UNSUPPORTED_SOURCE, INCOMPLETE_READING, REQUEST, DISCOVER, SELECTOR, PURIFICATION, INVALID
    }
}

/**
 * 全源检查。每个选择步骤、提取器和净化操作必须有等价实现，才返回可执行的原生规则。
 * HTML 按旧选择器的层级、匹配集索引、分组合并和取值构建；JSON 和正则复用相同操作。
 * 转换只分析声明，不运行脚本，不访问站点。
 */
internal object NativeSourceCompiler {
    // The request context always supplies an Int page. These additions and subtractions
    // are handled by evalArithmetic without falling through to a script.
    private val requestPlaceholder =
        Regex("\\{\\{\\s*(?:key|keyword|page(?:\\s*[+-]\\s*[0-9]{1,9})?|baseUrl)\\s*\\}\\}")

    fun prepare(source: BookSourceRule): NativeSourcePreparation = try {
        compile(source)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        NativeSourcePreparation.Legacy.INVALID
    } catch (_: StackOverflowError) {
        // 选择器和正则解析器会递归。病态规则不该让后台扫描中止。
        NativeSourcePreparation.Legacy.INVALID
    }

    private fun compile(source: BookSourceRule): NativeSourcePreparation {
        if (!BookSourceTypes.isTextNovel(source.bookSourceType) || source.baseUrl.toHttpUrlOrNull() == null ||
            source.hasLogin || !source.loginCheckJs.isNullOrBlank() ||
            source.headerScript != null || !source.jsLib.isNullOrBlank()
        ) return NativeSourcePreparation.Legacy.UNSUPPORTED_SOURCE

        val toc = source.ruleToc ?: return NativeSourcePreparation.Legacy.INCOMPLETE_READING
        val content = source.ruleContent ?: return NativeSourcePreparation.Legacy.INCOMPLETE_READING
        val tocList = tocListExpression(toc.chapterList.orEmpty())
        if (tocList.isBlank() || toc.chapterName.isNullOrBlank() ||
            toc.chapterUrl.isNullOrBlank() || content.content.isNullOrBlank()
        ) return NativeSourcePreparation.Legacy.INCOMPLETE_READING
        if (!content.webJs.isNullOrBlank() || !content.sourceRegex.isNullOrBlank()) {
            return NativeSourcePreparation.Legacy.UNSUPPORTED_SOURCE
        }

        val search = source.search
        if (!source.searchUrl.isNullOrBlank() && (search == null || !declarativeRequest(source, source.searchUrl))) {
            return NativeSourcePreparation.Legacy.REQUEST
        }

        val discover = source.legacyExplore
        val explore = source.exploreRules.takeIf { discover.isNotEmpty() }
        if (source.enabledExplore && !source.exploreUrl.isNullOrBlank() &&
            (explore?.bookList.isNullOrBlank() ||
                discover.any { it.name.isBlank() || (it.url.isNotEmpty() && !declarativeRequest(source, it.url)) })
        ) return NativeSourcePreparation.Legacy.DISCOVER

        val detail = source.ruleBookInfo
        val lists = compileRules(listOf(search?.bookList, explore?.bookList, detail?.init, tocList), list = true)
            ?: return NativeSourcePreparation.Legacy.SELECTOR
        val fields = compileRules(
            listOfNotNull(search, explore).flatMap { rules ->
                listOf(
                    rules.name, rules.author, rules.kind, rules.wordCount, rules.lastChapter,
                    rules.intro, rules.coverUrl, rules.bookUrl, rules.updateTime,
                )
            } + listOf(
                detail?.name, detail?.author, detail?.intro, detail?.coverUrl, detail?.tocUrl,
                toc.chapterName, toc.chapterUrl, toc.nextTocUrl, content.content, content.nextContentUrl,
            ),
            list = false,
        ) ?: return NativeSourcePreparation.Legacy.SELECTOR

        val purification = parseReplaceRegex(content.replaceRegex)
        if (!content.replaceRegex.isNullOrBlank() &&
            (purification.isEmpty() || purification.any { !validRegex(it.pattern) })
        ) return NativeSourcePreparation.Legacy.PURIFICATION

        return NativeSourcePreparation.Ready(NativeSourceRules(discover, Purifier.legado(purification), lists, fields))
    }

    private fun declarativeRequest(source: BookSourceRule, url: String): Boolean {
        if (containsScript(url) || containsVariables(url)) return false
        val static = requestPlaceholder.replace(url, "1")
        if ("{{" in static) return false
        val parts = splitUrlOptions(static)
        if (parts?.second?.let { it.webView || it.inkwellSearch != null || it.method !in setOf(null, "GET", "POST") } == true) {
            return false
        }
        return resolveUrl(source.relativeBaseUrl, parts?.first ?: static).toHttpUrlOrNull() != null
    }

    private fun compileRules(raw: List<String?>, list: Boolean): Map<String, RuleNode>? = buildMap {
        for (rule in raw.filterNotNull().filter(String::isNotBlank).distinct()) {
            put(rule, compileRule(rule, list) ?: return null)
        }
    }

    private fun compileRule(rule: String, list: Boolean): RuleNode? =
        if (rule.length > 4096 || containsScript(rule)) null
        else compileNode(LegadoRuleAnalyzer.analyze(rule), list)

    private fun compileNode(node: RuleNode, list: Boolean): RuleNode? = when (node) {
        is RuleNode.Legado -> compileBareSelection(node.rule, list)
        is RuleNode.JsonPath -> compileJsonSelection(node.path, node)
        is RuleNode.XPath -> node.takeIf { it.path.isNotBlank() && "{{" !in it.path }
        is RuleNode.Literal -> compileTemplate(node.template, inlineJson = false)?.let(::TemplateValue)
        is RuleNode.Pipe -> compilePipeline(node)
        is RuleNode.Fallback -> compileNodes(node.options, list)?.let { RuleNode.Fallback(it) }
        is RuleNode.Concat -> compileNodes(node.parts, list)?.let { RuleNode.Concat(it) }
        is RuleNode.Interleave -> compileNodes(node.parts, list)?.let { RuleNode.Interleave(it) }
        else -> null
    }

    private fun compileNodes(nodes: List<RuleNode>, list: Boolean): List<RuleNode>? =
        nodes.map { compileNode(it, list) ?: return null }

    private fun compileBareSelection(rule: String, list: Boolean): RuleNode? {
        if (!list) storedVariableName(rule)?.let { return StoredSourceVariable(it) }
        if (containsVariables(rule)) return null
        if ("{{" in rule) return null
        val html = if (rule.startsWith("/")) RuleNode.XPath(rule)
        else LegadoSelector.compile(rule, list)?.let(::HtmlSelection) ?: return null
        if (rule.startsWith("@")) return html
        val jsonPath = LegadoRuleAnalyzer.analyzeAsJson(rule) ?: RuleNode.JsonPath("$." + rule)
        val json = compileJsonSelection(rule, jsonPath) ?: return null
        return InferredSelection(html, json)
    }

    private fun compileJsonSelection(text: String, path: RuleNode): RuleNode? {
        if ("{{" in text || containsVariables(text)) return null
        if ("{$." !in text) return path
        return compileTemplate(text, inlineJson = true)?.let { JsonInterpolation(it, path) }
    }

    private fun compileTemplate(text: String, inlineJson: Boolean): NativeTemplate? {
        if (containsVariables(text)) return null
        val bindings = mutableListOf<NativeTemplate.Binding>()
        val prefix = if (inlineJson) "{$." else "{{"
        var from = 0
        while (true) {
            val start = text.indexOf(prefix, from)
            if (start < 0) break
            val expressionStart = start + if (inlineJson) 1 else 2
            val end = if (inlineJson) {
                val close = jsonBraceClose(text, start)
                if (close < 0) return null
                close + 1
            } else {
                LegadoRuleAnalyzer.templateEnd(text, start).takeIf { it >= 0 } ?: return null
            }
            val expressionEnd = end - if (inlineJson) 1 else 2
            val expression = text.substring(expressionStart, expressionEnd).let {
                if (inlineJson) it else it.trim()
            }
            val compiled = compileTemplateExpression(expression, inlineJson) ?: return null
            bindings += NativeTemplate.Binding(start, end, compiled)
            from = end
        }
        return NativeTemplate(text, bindings)
    }

    private fun compileTemplateExpression(text: String, inlineJson: Boolean): Expression? {
        if ("{{" in text || "{$." in text) return null
        // The URL-encoding suffix takes precedence over the selector in a double-brace expression.
        val suffix = text.substringAfter('|', "").trim()
        if (!inlineJson && (suffix == "encode" || suffix.startsWith("encode:"))) return null
        return when {
            text.startsWith("$.") || text.startsWith("$[") ->
                compileNode(LegadoRuleAnalyzer.analyze(text), list = false)?.let { Expression.Json(it) }
            !inlineJson && text == "baseUrl" -> Expression.BaseUrl
            // Legado extracts the first result of this literal selector. It does not run
            // the outer rule analyzer on an @ selector inside a template.
            !inlineJson && text.startsWith("@") ->
                compileBareSelection(text, list = false)?.let { Expression.Html(it) }
            else -> null
        }
    }

    private fun compilePipeline(node: RuleNode.Pipe): RuleNode.Pipe? {
        // A pipeline with replacements or bindings evaluates strings first, even in a list.
        val source = compileNode(node.source, list = false) ?: return null
        val ops = node.ops.map { op ->
            when (op) {
                is PipeOp.RegexReplace -> op.takeIf { validRegex(it.pattern) }
                is PipeOp.RegexReplaceFirst -> op.takeIf { validRegex(it.pattern) }
                is PipeOp.Put -> compileBindings(op.spec)
                else -> null
            } ?: return null
        }
        return RuleNode.Pipe(source, ops)
    }

    private fun compileBindings(spec: String): BindSourceVariables? {
        val fields = parseLenientJsonObject(spec) ?: return null
        val rules = fields.entries.map { (key, value) ->
            val expression = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            key to (compileRule(expression, list = false) ?: return null)
        }
        return BindSourceVariables(rules)
    }

    private fun validRegex(pattern: String): Boolean =
        pattern.length <= 4096 && runCatching { Regex(pattern) }.isSuccess

    private fun containsScript(text: String): Boolean =
        text.contains("<js>", ignoreCase = true) || text.contains("@js:", ignoreCase = true)

    private fun containsVariables(text: String): Boolean =
        text.contains("@get:", ignoreCase = true) || text.contains("@put:", ignoreCase = true)
}
