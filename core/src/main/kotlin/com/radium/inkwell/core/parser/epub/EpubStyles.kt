package com.radium.inkwell.core.parser.epub

import com.radium.inkwell.core.model.BookParagraphStyle
import com.radium.inkwell.core.parser.html.BookLayout
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.select.Evaluator
import org.jsoup.select.Selector

/**
 * EPUB 正文只保留相对排版关系，由阅读器决定基准字号和主题。支持常用标签、类、ID、
 * 后代和子代选择器，不执行脚本、加载字体或跟随 @import。样式的生命周期只到本章转换结束。
 */
internal class EpubStyles(sheets: Sequence<MatchResult>) : BookLayout {
    private data class Declaration(
        val name: String,
        val number: Float,
        val unit: String,
        val rank: Long,
        val colorArgb: Int? = null,
    )

    private data class Rule(val target: String, val selector: Evaluator, val values: List<Declaration>)

    // 用最右端的标签、类或 ID 筛选候选。尤其 rt 数量常比段落多一个量级，不能逐字遍历整份样式表。
    private val rules = buildList {
        for (match in sheets) {
            val values = declarations(match.groupValues[2])
            if (values.isEmpty()) continue
            for (part in match.groupValues[1].splitToSequence(',')) {
                val selector = part.trim()
                if (selector.length !in 1..160 || !SIMPLE.matches(selector)) continue
                val tags = selector.split(COMBINATORS)
                if (tags.size > 8) continue
                val evaluator = runCatching { Selector.evaluatorOf(selector) }.getOrNull() ?: continue
                val specificity = selector.count { it == '#' } * 65_536 + selector.count { it == '.' } * 256 +
                    tags.count { it.firstOrNull()?.isLetter() == true }
                val last = tags.last()
                val target = last.substring(maxOf(0, last.lastIndexOf('.'), last.lastIndexOf('#'))).lowercase()
                val weight = specificity.toLong() * MAX_RULES + size
                add(Rule(target, evaluator, values.map { it.copy(rank = it.rank + weight) }))
                if (size >= MAX_RULES) return@buildList
            }
        }
    }.groupBy(Rule::target)

    private val computed = mutableMapOf<Element, BookParagraphStyle>()
    private val computedColors = mutableMapOf<Element, Int>()
    private val hasColorRules = rules.values.any { list -> list.any { r -> r.values.any { it.name == "color" } } }
    private val hasDisplayNoneRules = rules.values.any { list -> list.any { r -> r.values.any { it.name == "display" } } }
    private var group = 0

    override fun paragraphStyle(node: Element): BookParagraphStyle? = resolve(node).takeUnless { it == DEFAULT }

    override fun rubyFontScale(rt: Element): Float {
        val size = winners(rt)["font-size"] ?: return 0.42f
        return size.number.coerceIn(0.3f, 0.75f)
    }

    override fun textColor(node: Element): Int? {
        val resolved = resolveColor(node)
        return if (resolved == NO_COLOR) null else resolved
    }

    override fun isHidden(node: Element): Boolean {
        if (!hasDisplayNoneRules && !node.hasAttr("style")) return false
        return winners(node)["display"]?.unit == "none"
    }

    private fun resolveColor(node: Element?): Int {
        if (node == null || node is Document) return NO_COLOR
        val tag = node.normalName()
        // body / html 上的基础字色按文档默认墨色处理，不覆盖阅读器纸张主题。
        if (tag == "body" || tag == "html") return NO_COLOR
        return computedColors.getOrPut(node) {
            val own = ownColor(node)
            if (own != UNSET_COLOR) own else resolveColor(node.parent())
        }
    }

    private fun ownColor(node: Element): Int {
        val fontAttr = if (node.normalName() == "font" && node.hasAttr("color")) CssColor.parse(node.attr("color")) else null
        val cssDecl = if (hasColorRules || node.hasAttr("style")) winners(node)["color"] else null
        val raw = when {
            cssDecl != null -> cssDecl.colorArgb
            fontAttr != null -> fontAttr
            else -> return UNSET_COLOR
        } ?: return NO_COLOR
        // 过滤普通黑字（如 #000/#333），避免出版社默认黑字盖掉暖纸/深色主题墨色。
        return if (CssColor.isDefaultDocumentBlack(raw)) NO_COLOR else raw
    }

    private fun resolve(node: Element?): BookParagraphStyle {
        if (node == null || node is Document) return DEFAULT
        return computed.getOrPut(node) {
            val parent = resolve(node.parent())
            val values = winners(node)
            // 外边距不继承，父块的边距只在输出时作用于首尾段。
            if (values.isEmpty()) {
                return@getOrPut if (parent.marginTopEm == null && parent.marginBottomEm == null) parent
                else parent.copy(marginTopEm = null, marginBottomEm = null)
            }
            val scale = values["font-size"]?.let { (parent.fontScale * it.number).coerceIn(0.7f, 2f) }
                ?: parent.fontScale
            val lineHeight = values["line-height"]
            val spacing = values["letter-spacing"]
            BookParagraphStyle(
                fontScale = scale,
                lineHeightEm = when {
                    lineHeight == null -> parent.lineHeightEm
                    lineHeight.unit == "normal" -> null
                    else -> lineHeight.number.coerceIn(1f, 3f)
                },
                letterSpacingEm = when {
                    spacing == null -> parent.letterSpacingEm?.let { it * parent.fontScale / scale }?.coerceAtMost(0.5f)
                    spacing.unit == "normal" -> null
                    else -> spacing.number.coerceIn(0f, 0.5f)
                },
                marginTopEm = values["margin-top"]?.let { (it.number * scale).coerceIn(0f, 4f) },
                marginBottomEm = values["margin-bottom"]?.let { (it.number * scale).coerceIn(0f, 4f) },
                keepGroup = parent.keepGroup ?: if (values["break-inside"]?.number == 1f) ++group else null,
            )
        }
    }

    /** 先比较 !important，再比较选择器权重，同权重后写的覆盖先写的。 */
    private fun winners(node: Element): Map<String, Declaration> {
        val inline = node.hasAttr("style")
        if (rules.isEmpty() && !inline) return emptyMap()
        val result = mutableMapOf<String, Declaration>()
        fun match(target: String) {
            for (rule in rules[target] ?: return) {
                if (node.`is`(rule.selector)) rule.values.forEach { result.consider(it) }
            }
        }
        match("*")
        match(node.normalName())
        if (node.hasAttr("id")) match("#" + node.id().lowercase())
        if (node.hasAttr("class")) for (name in node.classNames()) match("." + name.lowercase())
        if (inline) declarations(node.attr("style")).forEach { result.consider(it.copy(rank = it.rank + INLINE_WEIGHT)) }
        return result
    }

    private fun MutableMap<String, Declaration>.consider(value: Declaration) {
        if (value.rank >= (get(value.name)?.rank ?: 0L)) put(value.name, value)
    }

    private fun declarations(style: String): Collection<Declaration> {
        // 在匹配元素前合并同名声明，避免超长重复声明给每段带来同样的解析成本。
        val result = mutableMapOf<String, Declaration>()
        for (part in style.splitToSequence(';')) {
            val key = part.substringBefore(':').trim().lowercase()
            if (key !in ACCEPTED) continue
            val text = part.substringAfter(':', "").trim().lowercase()
            val important = IMPORTANT.containsMatchIn(text)
            val rank = if (important) IMPORTANT_WEIGHT else 0L
            val value = if (important) text.substringBefore('!').trim() else text
            when (key) {
                "color" -> {
                    val parsed = CssColor.parse(value)
                    if (parsed != null) {
                        result.consider(Declaration("color", 0f, "", rank, colorArgb = parsed))
                    } else if (value == "initial" || value == "unset" || value == "currentcolor") {
                        result.consider(Declaration("color", 0f, "reset", rank, colorArgb = null))
                    }
                }
                "display" -> if (value == "none") {
                    result.consider(Declaration("display", 0f, "none", rank))
                } else {
                    result.consider(Declaration("display", 0f, value, rank))
                }
                "page-break-inside", "break-inside" -> when (value) {
                    "avoid", "avoid-page" -> result.consider(Declaration("break-inside", 1f, "", rank))
                    "auto" -> result.consider(Declaration("break-inside", 0f, "", rank))
                }
                "margin" -> {
                    val sides = value.split(SPACE, limit = 5)
                    if (sides.size > 4) continue
                    length("margin-top", sides[0], rank)?.let { result.consider(it) }
                    length("margin-bottom", sides.getOrElse(2) { sides[0] }, rank)?.let { result.consider(it) }
                }
                else -> length(key, value, rank)?.let { result.consider(it) }
            }
        }
        return result.values
    }

    private fun length(key: String, text: String, rank: Long): Declaration? {
        if (text == "normal" && (key == "letter-spacing" || key == "line-height")) {
            return Declaration(key, 0f, "normal", rank)
        }
        val match = LENGTH.matchEntire(text) ?: return null
        val number = match.groupValues[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        val unit = match.groupValues[2]
        when (key) {
            "font-size" -> if (unit.isEmpty() || number <= 0f) return null
            "line-height" -> if (number <= 0f) return null
            // 百分比外边距相对容器宽度，不能当成相对字号。
            else -> if (unit != "em" && number != 0f) return null
        }
        return Declaration(key, if (unit == "%") number / 100f else number, unit, rank)
    }

    private companion object {
        val DEFAULT = BookParagraphStyle()
        const val NO_COLOR = 0
        const val UNSET_COLOR = 1
        val ACCEPTED = setOf(
            "font-size", "line-height", "letter-spacing", "margin", "margin-top", "margin-bottom",
            "break-inside", "page-break-inside", "color", "display",
        )
        val IMPORTANT = Regex("""!\s*important$""")
        val LENGTH = Regex("""(\d+(?:\.\d*)?|\.\d+)(em|%)?""")
        val SIMPLE = Regex("""[\p{L}\p{N}_#.*>\s-]+""")
        val COMBINATORS = Regex("""[\s>]+""")
        val SPACE = Regex("""\s+""")
        const val MAX_RULES = 512
        const val INLINE_WEIGHT = 1L shl 34
        const val IMPORTANT_WEIGHT = 1L shl 35
    }
}
