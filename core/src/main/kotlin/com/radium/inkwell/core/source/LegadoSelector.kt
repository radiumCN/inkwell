package com.radium.inkwell.core.source

import org.jsoup.nodes.Element
import org.jsoup.select.Evaluator
import org.jsoup.select.Selector

/**
 * Legado「默认规则」语法的求值器（按公开的规则语法独立实现）。
 *
 * 要害在于：**索引作用于「匹配集」** —— 某一段选择器在当前元素下选出的那个扁平结果列表 ——
 * 而不是 CSS 的兄弟序号（`:eq`/`:last-of-type` 是「在各自父节点里排第几」）。两者只在所有匹配
 * 恰好同父时才等价，且无法在转换期判定。这就是把规则译成 CSS 选择器补不完窟窿的根因，
 * 也是这里改为原样求值的原因。
 *
 * 语法：
 * - 组合：`A||B` 取首个非空、`A&&B` 依次拼接、`A%%B` 交错合并
 * - 层级：`段@段@段`，逐段在上一段的结果里继续选
 * - 选择：`class.名` / `id.名` / `tag.名` / `text.所含文字` / `children` / 其余按 CSS 选择器
 * - 索引：紧跟选择器之后，作用于匹配集
 *     - `.n`：取第 n 个（负数从末尾数）
 *     - `.a:b:c`：取第 a、b、c 个（此处 `:` 分隔的是多个索引，不是区间）
 *     - `!a:b`：排除第 a、b 个
 *     - `[n, a:b, a:b:step]`：方括号写法，此处 `:` 是区间；端点可省略、可为负
 *     - `[!...]`：方括号排除；`[-1:0]`：逆序
 * - 提取：取字符串时最后一段是提取器 `text` / `textNodes` / `ownText` / `html` / `all`，
 *   其余当作属性名
 * - 前缀：`@css:` 整条按 CSS 选择器处理，最后一个 `@` 之后是提取器
 */
object LegadoSelector {

    /** 列表规则：每一段都是选择器 */
    fun elements(root: Element, rule: String): List<Element> =
        combine(rule) { part -> selectPart(root, part) }

    /** 字符串规则：最后一段是提取器 */
    fun strings(root: Element, rule: String): List<String> =
        combine(rule) { part -> extractPart(root, part) }

    /** An already parsed HTML selection. Each step works on the previous step's match set. */
    internal class Selection(
        private val combine: Combine?,
        private val branches: List<Branch>,
    ) {
        fun elements(root: Element): List<Element> = combineResults(combine, branches) { it.select(root) }
        fun strings(root: Element): List<String> = combineResults(combine, branches) {
            extract(it.select(root), checkNotNull(it.extractor))
        }
    }

    internal class Branch(
        private val steps: List<(Element) -> List<Element>>,
        val extractor: String?,
    ) {
        fun select(root: Element): List<Element> =
            steps.fold(listOf(root)) { current, step -> current.flatMap(step) }
    }

    internal fun compile(rule: String, list: Boolean): Selection? {
        val op = firstTopLevelOp(rule)
        val parts = if (op == null) listOf(rule.trim()) else splitTopLevel(rule, op.token)
        val branches = parts.map { part ->
            if (isCss(part)) {
                val body = part.substring(5).trim()
                val at = if (list) -1 else body.lastIndexOf('@')
                val query = if (at < 0) body else body.substring(0, at).trim()
                if (query.isNotEmpty() && evaluatorOf(query) === NEVER) return null
                val extractor = if (list) null else if (at < 0) "text" else body.substring(at + 1)
                Branch(listOf({ root -> cssSelect(root, query) }), extractor)
            } else {
                val segments = splitTopLevel(part, "@")
                if (segments.isEmpty()) return null
                val selectors = if (list) segments else segments.dropLast(1)
                val steps = selectors.map { segment -> compileSegment(segment) ?: return null }
                Branch(steps, if (list) null else segments.last())
            }
        }
        return Selection(op, branches)
    }

    // ---------- 组合 ----------

    internal enum class Combine(val token: String) { OR("||"), AND("&&"), MIX("%%") }

    private fun <T> combine(rule: String, eval: (String) -> List<T>): List<T> {
        val op = firstTopLevelOp(rule) ?: return eval(rule.trim())
        return combineResults(op, splitTopLevel(rule, op.token), eval)
    }

    private fun <P, T> combineResults(op: Combine?, parts: List<P>, eval: (P) -> List<T>): List<T> {
        if (op == null) return parts.firstOrNull()?.let(eval).orEmpty()
        val results = mutableListOf<List<T>>()
        for (part in parts) {
            val r = eval(part)
            if (r.isEmpty()) continue
            results += r
            if (op == Combine.OR) break // 取首个非空
        }
        if (results.isEmpty()) return emptyList()
        // 交错合并以首个结果的长度为准
        if (op == Combine.MIX) {
            val out = mutableListOf<T>()
            for (i in results[0].indices) {
                for (r in results) r.getOrNull(i)?.let { out += it }
            }
            return out
        }
        return results.flatten()
    }

    /** 组合符与层级符都不该在 `[...]`/`(...)` 里被切开（属性选择器、伪类参数） */
    private fun firstTopLevelOp(s: String): Combine? {
        var depth = 0
        var i = 0
        while (i < s.length) {
            when {
                s[i] == '[' || s[i] == '(' -> depth++
                s[i] == ']' || s[i] == ')' -> if (depth > 0) depth--
                depth == 0 && s.startsWith("||", i) -> return Combine.OR
                depth == 0 && s.startsWith("&&", i) -> return Combine.AND
                depth == 0 && s.startsWith("%%", i) -> return Combine.MIX
            }
            i++
        }
        return null
    }

    private fun splitTopLevel(s: String, token: String): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        var start = 0
        var i = 0
        while (i < s.length) {
            when {
                s[i] == '[' || s[i] == '(' -> { depth++; i++ }
                s[i] == ']' || s[i] == ')' -> { if (depth > 0) depth--; i++ }
                depth == 0 && s.startsWith(token, i) -> {
                    out += s.substring(start, i)
                    i += token.length
                    start = i
                }
                else -> i++
            }
        }
        out += s.substring(start)
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    // ---------- 单条规则 ----------

    private fun isCss(part: String) = part.startsWith("@css:", ignoreCase = true)

    private fun selectPart(root: Element, part: String): List<Element> {
        if (isCss(part)) return cssSelect(root, part.substring(5).trim())
        var cur = listOf(root)
        for (seg in splitTopLevel(part, "@")) {
            cur = cur.flatMap { selectSegment(it, seg) }
            if (cur.isEmpty()) return emptyList()
        }
        return cur
    }

    private fun extractPart(root: Element, part: String): List<String> {
        if (isCss(part)) {
            val body = part.substring(5).trim()
            val at = body.lastIndexOf('@')
            // @css: 规则的提取器写在最后一个 @ 之后；没写就按 text
            return if (at < 0) extract(cssSelect(root, body), "text")
            else extract(cssSelect(root, body.substring(0, at).trim()), body.substring(at + 1))
        }
        val segs = splitTopLevel(part, "@")
        if (segs.isEmpty()) return emptyList()
        var cur = listOf(root)
        for (i in 0 until segs.size - 1) {
            cur = cur.flatMap { selectSegment(it, segs[i]) }
            if (cur.isEmpty()) return emptyList()
        }
        return extract(cur, segs.last())
    }

    private fun selectSegment(el: Element, segRaw: String): List<Element> {
        val seg = segRaw.trim()
        if (seg.isEmpty()) return listOf(el)
        val (selector, index) = splitIndex(seg)
        val base = baseElements(el, selector)
        return index?.apply(base) ?: base
    }

    private fun compileSegment(segment: String): ((Element) -> List<Element>)? {
        val (selector, index) = splitIndex(segment)
        val selection = elementSelection(selector)
        if (selection is Elements.Css && evaluatorOf(selection.query) === NEVER) return null
        return { root ->
            val all = baseElements(root, selection)
            index?.apply(all) ?: all
        }
    }

    /** 选择器无效时返回空集而不是抛错：书源里手写的 CSS 有的本就不合法，不该拖垮整条链路 */
    private fun cssSelect(el: Element, query: String): List<Element> =
        if (query.isEmpty()) listOf(el)
        else runCatching { el.select(evaluatorOf(query)).toList() }.getOrDefault(emptyList())

    /**
     * 解析好的 CSS 选择器。jsoup 1.23 的 `select(String)` 每次都现解析一遍，不缓存 ——
     * 目录每章两三个字段、每个字段一两段，三千章就是上万次解析；几百个源一起搜也一样。
     *
     * Evaluator 可以跨线程、跨文档复用：结构型求值器（`a > b`、`:has` 等）的备忘表是 ThreadLocal，
     * 每次 select 收尾都会 reset 清掉，不会攥着上一份 DOM 不放。
     * 不合法的选择器也记一笔（[NEVER]），否则每个条目都要再抛一次解析异常。
     */
    private val evaluators = object : LinkedHashMap<String, Evaluator>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Evaluator>?): Boolean =
            size > 512
    }

    private fun evaluatorOf(query: String): Evaluator {
        synchronized(evaluators) { evaluators[query] }?.let { return it }
        val parsed = runCatching { Selector.evaluatorOf(query) }.getOrDefault(NEVER)
        synchronized(evaluators) { evaluators[query] = parsed }
        return parsed
    }

    /** 选择器不合法时的占位：什么都不匹配，结果与从前「解析抛错 → 空集」一致 */
    private object NEVER : Evaluator() {
        override fun matches(root: Element, element: Element): Boolean = false
    }

    private sealed interface Elements {
        data object Children : Elements
        data class Css(val query: String) : Elements
        data class Tag(val name: String) : Elements
        data class OwnText(val text: String) : Elements
    }

    private fun elementSelection(selector: String): Elements {
        if (selector.isEmpty() || selector == "children") return Elements.Children
        val dot = selector.indexOf('.')
        val head = if (dot < 0) selector else selector.substring(0, dot)
        val name = if (dot < 0) "" else selector.substring(dot + 1).trim()
        return when {
            // class 名里的 `.` 与空格都表示「同时具有这些 class」
            head == "class" && name.isNotEmpty() ->
                Elements.Css(name.split(' ', '.').filter { it.isNotBlank() }.joinToString(".", prefix = "."))
            head == "id" && name.isNotEmpty() -> Elements.Css("#$name")
            // 标签名里不会有点：`tag.div.bg-light-secondary` 同 Legado 只认 `div`（它按 `.` 切开只取第二段，后面不是数字就不当索引）。
            // 从前整串当标签名，一个都选不到 —— 瀚海书阁的书链全空、一本书都搜不到
            head == "tag" && name.isNotEmpty() -> Elements.Tag(name.substringBefore('.'))
            head == "text" && name.isNotEmpty() -> Elements.OwnText(name)
            else -> Elements.Css(selector)
        }
    }

    private fun baseElements(el: Element, selector: String): List<Element> =
        baseElements(el, elementSelection(selector))

    private fun baseElements(el: Element, selection: Elements): List<Element> = when (selection) {
        Elements.Children -> el.children().toList()
        is Elements.Css -> cssSelect(el, selection.query)
        is Elements.Tag -> el.getElementsByTag(selection.name).toList()
        is Elements.OwnText -> el.getElementsContainingOwnText(selection.text).toList()
    }

    // ---------- 索引 ----------

    private class Span(val start: Int?, val end: Int?, val step: Int?)

    /** 索引筛选器；作用于匹配集。选取时按索引给出的顺序返回，故 `[-1:0]` 天然就是逆序 */
    private class IndexFilter(private val items: List<Any>, private val exclude: Boolean) {

        fun apply(base: List<Element>): List<Element> {
            val len = base.size
            if (len == 0) return base
            val picked = LinkedHashSet<Int>()
            for (item in items) {
                when (item) {
                    is Int -> normalize(item, len)?.let { picked += it }
                    is Span -> picked += expand(item, len)
                }
            }
            return if (exclude) base.filterIndexed { i, _ -> i !in picked }
            else picked.mapNotNull { base.getOrNull(it) }
        }

        /** 负数从末尾数；越界丢弃 */
        private fun normalize(i: Int, len: Int): Int? = when {
            i in 0 until len -> i
            i < 0 && -i <= len -> i + len
            else -> null
        }

        /** 区间：端点省略表示首/末，负数从末尾数，越界夹到边界；end < start 时逆序展开 */
        private fun expand(span: Span, len: Int): List<Int> {
            fun clamp(i: Int): Int = (if (i < 0) i + len else i).coerceIn(0, len - 1)
            val s = clamp(span.start ?: 0)
            val e = clamp(span.end ?: -1)
            val step = (span.step ?: 1).let { if (it == 0) 1 else kotlin.math.abs(it) }
            return if (e >= s) (s..e step step).toList() else (s downTo e step step).toList()
        }
    }

    private fun splitIndex(seg: String): Pair<String, IndexFilter?> {
        // 方括号写法：`选择器[1, 2:5:2]` / `选择器[!0,1]`
        if (seg.endsWith("]")) {
            val open = matchingOpen(seg)
            if (open >= 0) {
                val inner = seg.substring(open + 1, seg.length - 1).trim()
                val exclude = inner.startsWith("!")
                val items = parseIndexItems(if (exclude) inner.substring(1) else inner)
                // 解析不出索引说明这是 CSS 属性选择器（如 [href=x]），原样交给 CSS
                if (items != null) {
                    return seg.substring(0, open).trim() to IndexFilter(items, exclude)
                }
            }
        }
        // 阅读原写法：`选择器.-1` / `选择器!0:1:2`（此处 `:` 分隔的是多个索引，不是区间）
        var i = seg.length
        while (i > 0 && (seg[i - 1].isDigit() || seg[i - 1] == '-' || seg[i - 1] == ':')) i--
        if (i in 1 until seg.length && (seg[i - 1] == '.' || seg[i - 1] == '!')) {
            val nums = seg.substring(i).split(':').map { it.trim() }
            if (nums.all { it.toIntOrNull() != null }) {
                return seg.substring(0, i - 1).trim() to
                    IndexFilter(nums.map { it.toInt() as Any }, seg[i - 1] == '!')
            }
        }
        return seg to null
    }

    private fun matchingOpen(seg: String): Int {
        var depth = 0
        for (i in seg.length - 1 downTo 0) {
            when (seg[i]) {
                ']' -> depth++
                '[' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    /** 返回 null 表示这不是索引列表 */
    private fun parseIndexItems(body: String): List<Any>? {
        if (body.isBlank()) return null
        val items = mutableListOf<Any>()
        for (raw in body.split(',')) {
            val t = raw.trim()
            if (t.isEmpty()) return null
            if (t.contains(':')) {
                val parts = t.split(':')
                if (parts.size > 3) return null
                val nums = parts.map { p ->
                    val v = p.trim()
                    if (v.isEmpty()) null else (v.toIntOrNull() ?: return null)
                }
                items += Span(nums[0], nums.getOrNull(1), nums.getOrNull(2))
            } else {
                items += (t.toIntOrNull() ?: return null)
            }
        }
        return items
    }

    // ---------- 提取 ----------

    private fun extract(els: List<Element>, extractorRaw: String): List<String> =
        when (val name = extractorRaw.trim()) {
            "text" -> els.map { it.text() }.filter { it.isNotEmpty() }
            "ownText" -> els.map { it.ownText() }.filter { it.isNotEmpty() }
            // textNodes 的产物是**正文**，段落结构全靠换行与段首缩进承载，两者都不能碰：
            //
            // - 用 wholeText 而不是 text()：后者当场把换行归一化成空格。不少老站的正文既不用
            //   <p> 也不用 <br>，整章就是一个文本节点、靠原始换行分段 —— 换行一没，整章塌成一坨。
            // - trim 只剥 ASCII 空白（`it <= ' '`），**不能用 Kotlin 的 trim()**：后者按
            //   Character.isWhitespace 判断，而全角空格 U+3000 在 Java 里算空白，会被一起剥掉。
            //   段首那两个全角空格正是分段的唯一标记，剥了就再也认不出段落边界。
            //   Legado 原版用的也是 `trim { it <= ' ' }`，这里与它对齐。
            "textNodes" -> els.mapNotNull { el ->
                el.textNodes().map { node -> node.wholeText.trim { it <= ' ' } }
                    .filter { it.isNotEmpty() }
                    .takeIf { it.isNotEmpty() }
                    ?.joinToString("\n")
            }
            // html/all：整个匹配集合成一段 HTML（正文规则几乎都靠这个），html 还要去掉脚本与样式。
            // 克隆后再删，避免污染同一份文档 —— 后面的规则还要在上面求值。
            "html" -> els.map { it.clone() }
                .onEach { it.select("script, style").remove() }
                .joinToString("") { it.outerHtml() }
                .let { if (it.isEmpty()) emptyList() else listOf(it) }
            "all" -> els.joinToString("") { it.outerHtml() }
                .let { if (it.isEmpty()) emptyList() else listOf(it) }
            // 其余当属性名；属性常在上下两处导航里重复，去重。
            // （列表规则按条目逐项求值，每次 els 只含单个条目元素，去重不会跨条目丢合法重复值。）
            else -> els.map { it.attr(name) }.filter { it.isNotBlank() }.distinct()
        }
}
