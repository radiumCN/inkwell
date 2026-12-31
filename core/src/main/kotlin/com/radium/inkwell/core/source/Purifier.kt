package com.radium.inkwell.core.source

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.RubyAnnotation
import com.radium.inkwell.core.model.TextColorSpan
import com.radium.inkwell.core.model.TextLink
import com.radium.inkwell.core.model.textOrNull
import java.util.IdentityHashMap
import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * 净化规则的执行。
 *
 * 抽出来是因为净化发生在**两个**时机：书源自带的与通用的规则在抓取时应用（结果进缓存），
 * 用户挂在某本书上的规则在渲染时应用（对已缓存的章节也立刻生效）。两条路径必须是
 * 同一套语义 —— 各写一份迟早会跑偏，届时"为什么规则页试算是对的、书里却没生效"这种问题
 * 根本无从查起。
 */
class Purifier private constructor(
    private val compiled: List<Compiled>,
    /** 宽松模式：运行期某条规则抛错（非法组引用/灾难回溯）时吞掉、保留原文；严格模式转 SourceException */
    private val lenient: Boolean,
    /** Legado 模式：运行期某条正则抛错时退回按字面替换（先于 [lenient] 判断） */
    private val literalFallback: Boolean = false,
) {

    /** 用转换后的整段文字查找范围，再把命中的边界换回原文。 */
    data class TextProjection(val text: String, val toOriginal: (Int) -> Int)

    val isEmpty: Boolean get() = compiled.isEmpty()

    /** 逐段落应用；替换后整段变空则丢弃该段 */
    fun apply(elements: List<ContentElement>, projectSimplified: ((String) -> TextProjection)? = null): List<ContentElement> {
        if (compiled.isEmpty()) return elements
        // 预算覆盖**整章**，而不是每段各发一份：否则一条病态规则会在每个段落上各烧满一次预算，
        // 总耗时 = 预算 × 段数，等于没有上限。
        return guarded(projectSimplified) { apply(elements, it) }
    }

    fun apply(text: String, projectSimplified: ((String) -> TextProjection)? = null): String =
        guarded(projectSimplified) { apply(text, it) }

    fun apply(content: ChapterContent, projectSimplified: ((String) -> TextProjection)? = null): ChapterContent =
        applyContent(content, projectSimplified, null)

    /** 在线章只在用户规则确实删光原有文字时报告。原本只有插图的章仍按图片章处理。 */
    fun applyChecked(
        content: ChapterContent,
        stage: PurifyStage,
        projectSimplified: ((String) -> TextProjection)? = null,
    ): ChapterContent = applyObserved(content, stage, projectSimplified) { throw it }

    /** 朗读等调用方可以观察删空原因，同时保留原来的空章处理和锚点。 */
    fun applyObserved(
        content: ChapterContent,
        stage: PurifyStage,
        projectSimplified: ((String) -> TextProjection)?,
        onDeletion: (ChapterPurifiedException) -> Unit,
    ): ChapterContent {
        if (isEmpty) return content
        val deltas = LongArray(compiled.size)
        val cleaned = applyContent(content, projectSimplified, deltas)
        if (cleaned.elements.any { !it.textOrNull.isNullOrBlank() }) return cleaned
        var remaining = content.elements.sumOf { it.textOrNull.orEmpty().nonBlankCount().toLong() }
        if (remaining == 0L) return cleaned

        // 引擎按块走完一整组规则才处理下一块。按规则汇总所有块的增减，才能定位整章首次
        // 变空的位置。后面的规则仍可给空串加字再删空，同时保留最终一次。无需重跑正则。
        var first: PurifyDeletion? = null
        var last: PurifyDeletion? = null
        for (index in deltas.indices) {
            val before = remaining
            remaining += deltas[index]
            if (before > 0 && remaining == 0L) {
                last = PurifyDeletion(index + 1, compiled[index].origin, before, remaining)
                if (first == null) first = last
            }
        }
        onDeletion(ChapterPurifiedException(RemoteChapterContent(content.elements), stage, compiled.size, first, last))
        return cleaned
    }

    private fun String.nonBlankCount() = count { !it.isWhitespace() }

    private fun applyContent(
        content: ChapterContent,
        projectSimplified: ((String) -> TextProjection)?,
        deltas: LongArray?,
    ): ChapterContent {
        if (compiled.isEmpty()) return content
        val cleanedContent = guarded(projectSimplified) { run ->
            run.deltas = deltas
            if (content.anchors.isEmpty()) return@guarded content.copy(elements = apply(content.elements, run))
            val elements = content.elements
            run.anchors = content.anchors.entries.groupBy({ it.value }) { (id, _) ->
                val position = content.anchorOffsets[id] ?: 0
                TextMark(position..position, Mark.Anchor(id))
            }
            val indices = IntArray(elements.size + 1)
            val cleaned = if (compiled.any { it.multiline }) applyCrossParagraph(elements, run, indices) else buildList {
                elements.forEachIndexed { index, element ->
                    indices[index] = size
                    cleanElement(element, run, index, size)?.let(::add)
                }
                indices[elements.size] = size
            }
            content.copy(
                elements = cleaned,
                anchors = content.anchors.mapValues { (id, index) -> run.mappedAnchors[id] ?: indices[index] },
                anchorOffsets = run.mappedOffsets,
            )
        }
        val legacy = content.legacyElements ?: return cleanedContent
        // 旧版净化超时时按原文记进度。旧字符流单独计时，避免消耗新版正文的净化预算。
        val cleanedLegacy = try {
            guarded(projectSimplified) { apply(legacy, it) }
        } catch (_: PurifyTimeoutException) {
            legacy
        }
        return cleanedContent.copy(legacyElements = cleanedLegacy)
    }

    /**
     * 整章一次交给 [RegexWatchdog]：真机上 [GuardedText] 拦不住 ICU 的回溯，只能靠看门狗
     * 让调用方别陪着卡死（阅读器是在互斥锁里净化的，卡住就是此后每一章都转圈）。
     * 整章一次而不是每段每条规则一次：一章几百段 × 几十条规则，逐次换线程的开销就不可忽略了。
     *
     * 本进程内超时过的规则还在列表里，就不再跑 —— 再跑一次只会再钉死一条停不下来的线程。
     */
    private fun <T> guarded(projectSimplified: ((String) -> TextProjection)?, block: (Run) -> T): T {
        if (compiled.none { it.isRegex }) return block(Run(Budget(), projectSimplified))
        if (compiled.any { it.isRegex && RegexWatchdog.isPoisoned(it.pattern) }) throw PurifyTimeoutException()
        val run = Run(Budget(), projectSimplified)
        return try {
            RegexWatchdog.run(current = { run.pattern }) { block(run) }
        } catch (_: RegexBudgetExceeded) {
            throw PurifyTimeoutException()
        }
    }

    /** 一次净化的现场：共享的时间预算，以及此刻正在跑哪条规则（超时时据此拉黑元凶） */
    private class Run(val budget: Budget, convert: ((String) -> TextProjection)?) {
        // 同一段常常要跑多条简体匹配规则。只保留当前输入，任一规则改写后立即重新转换。
        private var lastInput: String? = null
        private var lastProjection: TextProjection? = null
        val projectSimplified: ((String) -> TextProjection)? = convert?.let { project ->
            { input ->
                if (lastInput === input) checkNotNull(lastProjection)
                else project(input).also { lastInput = input; lastProjection = it }
            }
        }
        @Volatile var pattern: String? = null
        // 仅当前正文，旧版进度用的 legacyElements 另起 Run，不计入正文。
        var deltas: LongArray? = null
        var anchors: Map<Int, List<TextMark>> = emptyMap()
        val mappedAnchors = mutableMapOf<String, Int>()
        val mappedOffsets = mutableMapOf<String, Int>()
    }

    private fun apply(elements: List<ContentElement>, run: Run): List<ContentElement> {
        // 含 `\n` 或 `(?s)`（DOTALL）的规则是**跨段**的：要匹配的文本横跨多个段落，
        // 逐段各自 apply 永远匹配不到（这正是「规则页试算对、书里不生效」的一类成因）。
        // 有这类规则时退回「整章文本 join → apply → 按换行重新拆段」路径。
        if (compiled.any { it.multiline }) return applyCrossParagraph(elements, run)
        return elements.mapNotNull { cleanElement(it, run) }
    }

    private fun cleanElement(element: ContentElement, run: Run, input: Int = 0, output: Int = 0): ContentElement? = when (element) {
        is ContentElement.Paragraph -> {
            val anchors = run.anchors[input].orEmpty()
            if (element.inlineImages.isEmpty() && !element.hasMarks() && anchors.isEmpty()) {
                clean(element.text, run)?.let { if (it == element.text) element else element.copy(text = it) }
            } else {
                val images = element.inlineImages
                val offsets = images.map { it.offset }.toIntArray()
                val spans = element.marks(anchors).takeIf { it.isNotEmpty() }?.let(::TrackedMarks)
                val replaced = apply(element.text, run, offsets, marks = spans)
                val leading = replaced.length - replaced.trimStart().length
                val text = replaced.trim()
                if (text.isEmpty() && images.isEmpty()) null else element.copy(
                    text = text,
                    inlineImages = images.mapIndexed { index, image ->
                        image.copy(offset = (offsets[index] - leading).coerceIn(0, text.length))
                    },
                ).withMarks(spans?.ranges.orEmpty().mapNotNull { it.inTextSlice(leading, leading + text.length) }, run, output)
            }
        }
        is ContentElement.Heading -> {
            val paragraph = ContentElement.Paragraph(
                element.text, ruby = element.ruby, legacyRubyRanges = element.legacyRubyRanges,
                colorSpans = element.colorSpans, links = element.links,
            )
            (cleanElement(paragraph, run, input, output) as? ContentElement.Paragraph)?.let {
                element.copy(
                    text = it.text, ruby = it.ruby, legacyRubyRanges = it.legacyRubyRanges,
                    colorSpans = it.colorSpans, links = it.links,
                )
            }
        }
        is ContentElement.Code -> element.copy(text = apply(element.text, run))
        is ContentElement.TableCell -> element.copy(
            text = element.text.lineSequence().filter(String::isNotBlank)
                .mapNotNull { clean(it, run) }.joinToString("\n"),
        )
        else -> element
    }

    private fun ContentElement.Paragraph.withMarks(marks: List<TextMark>, run: Run, output: Int): ContentElement.Paragraph {
        if (!hasMarks() && marks.isEmpty()) return this
        val numbers = mutableListOf<IntRange>()
        val legacy = mutableListOf<IntRange>()
        val readings = mutableListOf<RubyAnnotation>()
        val colors = mutableListOf<TextColorSpan>()
        val targets = mutableListOf<TextLink>()
        val notes = mutableListOf<FootnoteRef>()
        for ((range, mark) in marks) {
            val start = range.first
            val end = range.last + 1
            when (mark) {
                Mark.LegacyNumber -> numbers += range
                Mark.LegacyRuby -> legacy += range
                is Mark.Reading -> readings += mark.value.copy(start = start, endExclusive = end)
                is Mark.Color -> colors += mark.value.copy(start = start, endExclusive = end)
                is Mark.Link -> targets += mark.value.copy(start = start, endExclusive = end)
                is Mark.Note -> notes += mark.value.copy(start = start, endExclusive = end)
                is Mark.Anchor -> if (mark.id !in run.mappedAnchors) {
                    run.mappedAnchors[mark.id] = output
                    if (start > 0) run.mappedOffsets[mark.id] = start
                }
            }
        }
        // 无字图标没有可追踪的字符，按净化后的图片位置恢复注标。
        for (note in footnotes) {
            val image = inlineImages.getOrNull(note.inlineImageIndex ?: continue) ?: continue
            notes += note.copy(start = image.offset, endExclusive = image.offset)
        }
        return copy(
            legacyLineNumbers = numbers, legacyRubyRanges = legacy, ruby = readings,
            colorSpans = colors, links = targets, footnotes = notes,
        )
    }

    /**
     * 把连续的文本段合并成整块跑净化（跨段规则才匹配得到），再按换行重新拆回段落。
     * 单元格中的各段参与同一个连续文本块，替换后恢复原来的列布局。图片和标题等是文本块的边界。
     */
    private fun applyCrossParagraph(
        elements: List<ContentElement>,
        run: Run,
        indices: IntArray? = null,
    ): List<ContentElement> {
        val out = mutableListOf<ContentElement>()
        val buffer = mutableListOf<ContentElement>()
        fun flush(endIndex: Int) {
            if (buffer.isEmpty()) return
            val firstIndex = endIndex - buffer.size
            if (buffer.any { it is ContentElement.TableCell || it is ContentElement.Code }) {
                val cleaned = cleanStructuredBlock(buffer, run, firstIndex)
                for ((index, element) in buffer.withIndex()) {
                    indices?.set(firstIndex + index, out.size)
                    when (element) {
                        is ContentElement.TableCell -> out += element.copy(text = cleaned[index].text)
                        is ContentElement.Code -> out += element.copy(text = cleaned[index].text)
                        is ContentElement.Paragraph -> {
                            val part = cleaned[index]
                            var start = 0
                            for (line in part.text.splitToSequence('\n')) {
                                val text = line.trim()
                                if (text.isNotEmpty()) {
                                    val from = start + line.indexOfFirst { !it.isWhitespace() }
                                    val spans = part.marks.mapNotNull { it.inTextSlice(from, from + text.length) }
                                    out += element.copy(text = text).withMarks(spans, run, out.size)
                                }
                                start += line.length + 1
                            }
                        }
                        else -> error("Unexpected element in a text block")
                    }
                }
                buffer.clear()
                return
            }
            val styled = buffer.any { it is ContentElement.Paragraph && (it.bookStyle != null || it.isTableCaption) }
            val starts = if (indices != null || styled) IntArray(buffer.size) else null
            val spans = mutableListOf<TextMark>()
            val joined = buildString {
                for ((index, element) in buffer.withIndex()) {
                    val paragraph = element as ContentElement.Paragraph
                    if (index > 0) append('\n')
                    val start = length
                    starts?.set(index, start)
                    paragraph.marks(run.anchors[firstIndex + index].orEmpty()).mapTo(spans) { it.shift(start) }
                    append(paragraph.text)
                }
            }
            val tracked = spans.takeIf { it.isNotEmpty() }?.let(::TrackedMarks)
            val cleaned = apply(joined, run, starts, marks = tracked)
            var styleIndex = 0
            var lineStart = 0
            var boundary = 0
            for (line in cleaned.splitToSequence('\n')) {
                val lineEnd = lineStart + line.length
                if (indices != null && starts != null) {
                    while (boundary < starts.size && starts[boundary] < lineEnd) {
                        indices[firstIndex + boundary++] = out.size
                    }
                }
                val trimmed = line.trim()
                if (trimmed.isNotEmpty()) {
                    val marksInLine = if (tracked == null) emptyList() else {
                        val start = lineStart + line.indexOfFirst { !it.isWhitespace() }
                        tracked.marksIn(start, start + trimmed.length).toList()
                    }
                    // 按净化后的段首找所属样式。跨段合并沿用首段，新增换行继承来源段。
                    val source = if (styled && starts != null) {
                        while (styleIndex < starts.lastIndex && starts[styleIndex + 1] <= lineStart) styleIndex++
                        buffer[styleIndex] as ContentElement.Paragraph
                    } else null
                    out += ContentElement.Paragraph(
                        trimmed, bookStyle = source?.bookStyle, isTableCaption = source?.isTableCaption == true,
                    ).withMarks(marksInLine, run, out.size)
                }
                lineStart = lineEnd + 1
            }
            // 删除到块尾的段落，定位到下一块（或章末）。
            if (indices != null) while (boundary < buffer.size) indices[firstIndex + boundary++] = out.size
            buffer.clear()
        }
        for ((index, el) in elements.withIndex()) {
            if (el is ContentElement.TableCell || el is ContentElement.Code ||
                (el is ContentElement.Paragraph && el.inlineImages.isEmpty())
            ) {
                buffer += el
            } else {
                flush(index)
                indices?.set(index, out.size)
                // 标题仍隔开前后两个文本块，但自身也要应用规则，不能因另有跨段规则就漏掉。
                cleanElement(el, run, index, out.size)?.let(out::add)
            }
        }
        flush(elements.size)
        indices?.set(elements.size, out.size)
        return out
    }

    private data class CleanBlock(val text: String, val marks: List<TextMark>)

    private fun cleanStructuredBlock(elements: List<ContentElement>, run: Run, firstIndex: Int): List<CleanBlock> {
        data class Part(val elementIndex: Int, var text: String, var hasSeparator: Boolean = false)
        val parts = buildList {
            for ((index, element) in elements.withIndex()) {
                when (element) {
                    is ContentElement.Paragraph -> add(Part(index, element.text))
                    is ContentElement.Code -> add(Part(index, element.text))
                    is ContentElement.TableCell -> element.text.lineSequence().filter(String::isNotBlank)
                        .forEach { add(Part(index, it)) }
                    else -> error("Unexpected element in a text block")
                }
            }
        }
        // 空单元格和排版补位格没有旧段落。保留真正的段间换行，使下一条规则能看到上一次替换的结果。
        for (index in 0 until parts.lastIndex) {
            parts[index].text += '\n'
            parts[index].hasSeparator = true
        }
        // 混排代码和表格时，注音仍相对于整块追踪。每轮分割保留连接换行，下一轮坐标不变。
        val initialMarks = mutableListOf<TextMark>()
        var cursor = 0
        for (part in parts) {
            val paragraph = elements[part.elementIndex] as? ContentElement.Paragraph
            paragraph?.marks(run.anchors[firstIndex + part.elementIndex].orEmpty())?.mapTo(initialMarks) { it.shift(cursor) }
            cursor += part.text.length
        }
        val tracked = initialMarks.takeIf { it.isNotEmpty() }?.let(::TrackedMarks)
        for ((step, rule) in compiled.withIndex()) {
            if (parts.isEmpty()) break
            // 单独跟踪拼接用的换行，以便恢复代码块自带的空行和缩进。
            val boundaries = IntArray(parts.size * 2)
            val cells = mutableListOf<CellPart>()
            val joined = buildString {
                for ((index, part) in parts.withIndex()) {
                    val start = length
                    append(part.text)
                    val end = length - if (part.hasSeparator) 1 else 0
                    boundaries[index * 2] = start
                    boundaries[index * 2 + 1] = end
                    if (!rule.multiline && elements[part.elementIndex] is ContentElement.TableCell) {
                        cells += CellPart(index, start, end)
                    }
                }
            }
            val cleaned = applyRule(joined, run, step, rule, boundaries, mapInsideToEnd = true, marks = tracked, cells = cells)
            for ((index, part) in parts.withIndex()) {
                val start = boundaries[index * 2]
                val end = boundaries.getOrElse(index * 2 + 2) { cleaned.length }
                part.text = cleaned.substring(start, end)
                part.hasSeparator = part.hasSeparator && part.text.endsWith('\n') && boundaries[index * 2 + 1] == end - 1
            }
        }
        val texts = List(elements.size) { StringBuilder() }
        val kept = mutableMapOf<Int, List<TextMark>>()
        cursor = 0
        for (part in parts) {
            val from = cursor
            cursor += part.text.length
            val text = if (elements[part.elementIndex] is ContentElement.Code) {
                if (part.hasSeparator) part.text.dropLast(1) else part.text
            } else part.text.trim()
            if (text.isEmpty()) continue
            if (tracked != null && elements[part.elementIndex] is ContentElement.Paragraph) {
                val start = from + part.text.indexOfFirst { !it.isWhitespace() }
                kept[part.elementIndex] = tracked.marksIn(start, start + text.length).toList()
            }
            val output = texts[part.elementIndex]
            if (output.isNotEmpty()) output.append('\n')
            output.append(text)
        }
        return texts.mapIndexed { index, text -> CleanBlock(text.toString(), kept[index].orEmpty()) }
    }

    private fun apply(
        text: String,
        run: Run,
        offsets: IntArray? = null,
        marks: TrackedMarks? = null,
    ): String = compiled.foldIndexed(text) { step, acc, rule ->
        applyRule(acc, run, step, rule, offsets, mapInsideToEnd = marks != null, marks = marks)
    }

    private fun applyRule(
        text: String,
        run: Run,
        step: Int,
        rule: Compiled,
        offsets: IntArray? = null,
        mapInsideToEnd: Boolean = false,
        marks: TrackedMarks? = null,
        cells: List<CellPart> = emptyList(),
    ): String {
        run.pattern = rule.pattern
        // apply 期兜底：替换串里的 `$`（Illegal group reference）、灾难性回溯的 StackOverflowError
        // 都会在这里炸。runCatching 捕获 Throwable，宽松模式保原文、严格模式抛 SourceException。
        val result = runCatching { rule.apply(text, run, offsets, mapInsideToEnd, marks, cells) }.getOrElse { e ->
            // 超时是**整章级别的降级信号**，不能被"跳过这条坏规则"的宽松逻辑吞掉：吞了的话
            // 后面每条规则都会立刻再超时一次，最后静默返回原文 —— 用户只会看到"我的净化规则
            // 怎么不生效了"，永远查不到原因。与本项目「catch 前先 rethrow 取消」同一个道理。
            if (e is RegexBudgetExceeded) throw PurifyTimeoutException()
            if (literalFallback) rule.apply(text, run, offsets, mapInsideToEnd, marks, cells, forceLiteral = true)
            else if (lenient) text
            else throw SourceException("净化规则执行失败: ${rule.pattern}", e)
        }
        val deltas = run.deltas
        if (deltas != null && result != text) {
            deltas[step] += result.nonBlankCount() - text.nonBlankCount()
        }
        return result
    }

    private fun clean(text: String, run: Run): String? =
        apply(text, run).trim().takeIf { it.isNotEmpty() }

    private class Compiled(rule: PurifyRule) {
        val origin = rule.origin
        private val regex: Regex? = if (rule.isRegex) Regex(rule.pattern) else null
        private val matchSimplified = rule.matchSimplified
        private val literal: String = rule.pattern
        private val replacement: String = rule.replacement
        private val literalPattern by lazy(LazyThreadSafetyMode.PUBLICATION) { Pattern.compile(literal, Pattern.LITERAL) }
        private val literalTemplate by lazy(LazyThreadSafetyMode.PUBLICATION) { Matcher.quoteReplacement(replacement) }
        val pattern: String = rule.pattern
        val isRegex: Boolean get() = regex != null
        /** 跨段规则：正则含换行（字面 `\n` 或真换行）或 DOTALL 标志，需在整章文本上匹配 */
        val multiline: Boolean = rule.isRegex &&
            (rule.pattern.contains("\\n") || rule.pattern.contains('\n') || rule.pattern.contains("(?s)"))
        fun apply(
            text: String,
            run: Run,
            offsets: IntArray?,
            mapInsideToEnd: Boolean,
            marks: TrackedMarks?,
            cells: List<CellPart>,
            forceLiteral: Boolean = false,
        ): String {
            val project = if (matchSimplified && !forceLiteral) run.projectSimplified ?: return text else null
            val projected = project?.invoke(text)?.takeIf { it.text != text }
            val activeRegex = regex.takeUnless { forceLiteral }
            if (offsets == null && marks == null && cells.isEmpty() && projected == null) {
                return activeRegex?.replace(GuardedText(text, run.budget), replacement) ?: text.replace(literal, replacement)
            }

            if (activeRegex == null && (project == null || cells.isEmpty()) &&
                literal !in (projected?.text ?: text)
            ) return text
            val pattern = activeRegex?.toPattern() ?: literalPattern
            val template = if (activeRegex == null) literalTemplate else replacement
            fun matcher(input: String): Matcher = pattern.matcher(
                if (activeRegex == null) input else GuardedText(input, run.budget),
            )

            val cellScopes = contiguousCellScopes(cells)
            val global = findReplacements(matcher(projected?.text ?: text), template, projected, marks) { start, end ->
                val i = cellScopes.binarySearchBy(start) { it.first }.let { if (it < 0) -it - 2 else it }
                i < 0 || end > cellScopes[i].last + 1
            }
            // 普通正文仍按整块匹配。单元格自己的逐段匹配只补充整块替换未覆盖的范围。
            val edits = if (cells.isEmpty()) global else {
                val local = cells.asSequence().flatMap { cell ->
                    val input = text.substring(cell.start, cell.end)
                    val projection = project?.invoke(input)?.takeIf { it.text != input }
                    findReplacements(matcher(projection?.text ?: input), template, projection, null).map {
                        it.copy(start = it.start + cell.start, end = it.end + cell.start, owner = cell.index * 2)
                    }
                }
                mergeReplacements(global, local)
            }
            return replaceTrackingOffsets(text, edits, offsets, mapInsideToEnd, marks)
        }
    }

    companion object {
        /**
         * 编译不过就是硬错。给替换规则编辑器做校验用：用户正在写的规则写错了，得当场让他看见。
         * 抓正文时的书源规则别用它，见 [legado]。
         */
        fun strict(rules: List<PurifyRule>): Purifier = Purifier(
            rules.map {
                try {
                    Compiled(it)
                } catch (e: Exception) {
                    throw SourceException("净化规则正则错误: ${it.pattern}", e)
                }
            },
            lenient = false,
        )

        /**
         * 书源 `ruleContent.replaceRegex` 的语义，与 Legado 的 AnalyzeRule.replaceRegex 一致：
         * 正则编译不过（`##(广告`、`##*广告*`），或替换串里的 `$` 是非法组引用，就退回**按字面替换**。
         *
         * 从前这里用 [strict]：一条写坏的正则抛成 SourceException，整本书**每一章**都打不开，
         * 还会触发自动换源 —— 而同一个书源在阅读 APP 里只是那条广告没删掉。超时不在退回之列：
         * 病态正则照样撞预算、整章按未净化返回，看门狗与预算一点不放松。
         */
        fun legado(rules: List<PurifyRule>): Purifier = cached(Mode.LEGADO, rules) {
            Purifier(
                rules.map { rule ->
                    try {
                        Compiled(rule)
                    } catch (_: Exception) {
                        Compiled(rule.copy(isRegex = false))
                    }
                },
                lenient = true,
                literalFallback = true,
            )
        }

        /**
         * 用户自己写的规则：一条正则写错，跳过它就是，不该让整章正文加载失败 ——
         * 那在阅读页只会显示"正文规则未匹配到内容"，用户根本猜不到是自己的净化规则干的。
         */
        fun lenient(rules: List<PurifyRule>): Purifier = cached(Mode.LENIENT, rules) {
            Purifier(
                rules.mapNotNull { runCatching { Compiled(it) }.getOrNull() },
                lenient = true,
            )
        }

        private enum class Mode { LEGADO, LENIENT }

        /**
         * 按「模式 + 规则表」缓存编好的净化器。
         *
         * 抓正文时每章都要按书源的 replaceRegex 与通用规则各建一个，阅读页渲染时再按书内规则建一个 ——
         * 从前每次都把每条正则现编一遍。导入过几百条的 Legado 替换规则包，读一章、预取一章都要重编几百条。
         * 规则是 data class，按值比较；净化器本身不可变（每次 apply 的预算与现场都是现建的），跨线程共享安全。
         * 拉黑走的是 [RegexWatchdog] 的全局表，不随实例走，缓存不会让坏规则漏网。
         */
        private val cache = object : LinkedHashMap<Pair<Mode, List<PurifyRule>>, Purifier>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Mode, List<PurifyRule>>, Purifier>?) =
                size > CACHE_SIZE
        }
        private const val CACHE_SIZE = 32

        private fun cached(mode: Mode, rules: List<PurifyRule>, build: () -> Purifier): Purifier {
            if (rules.isEmpty()) return build()
            // 拷一份当键：调用方传进来的可能是之后还会被改的可变列表
            val key = mode to rules.toList()
            synchronized(cache) { cache[key] }?.let { return it }
            // 锁外编译：几百条正则编一遍不短，别让别的线程陪着等（重了也只是多编一次，结果一样）
            val built = build()
            return synchronized(cache) { cache.getOrPut(key) { built } }
        }

        /**
         * 单次净化（一整章）的时间预算。
         *
         * 正常净化是毫秒级的，1 秒是百倍富余；上限压这么低是因为它**只可能**在病态规则上撞到，
         * 而那种情况下等多久都等不出结果，早停早降级。
         */
        const val BUDGET_MS = 1_000L
    }
}

/** 净化超时：某条规则陷入灾难性回溯，已放弃净化（正文按未净化返回） */
class PurifyTimeoutException : RuntimeException("净化规则执行超时")

private sealed interface Mark {
    data object LegacyNumber : Mark
    data object LegacyRuby : Mark
    data class Reading(val value: RubyAnnotation) : Mark
    data class Color(val value: TextColorSpan) : Mark
    data class Link(val value: TextLink) : Mark
    data class Note(val value: FootnoteRef) : Mark
    data class Anchor(val id: String) : Mark
}

/** 跟随替换和捕获组移动的区间。基字被实际改写时舍弃原读音，避免把它标在别的字上。 */
private data class TextMark(val range: IntRange, val mark: Mark) {
    val first get() = range.first
    val last get() = range.last
    fun shift(delta: Int) = copy(range = first + delta..last + delta)
    fun inTextSlice(start: Int, end: Int): TextMark? {
        if (mark is Mark.Reading && (first < start || last >= end)) return null
        val from = maxOf(first, start)
        val to = minOf(last + 1, end)
        return if (from < to) copy(range = (from - start) until (to - start)) else null
    }
}

private fun ContentElement.Paragraph.hasMarks() =
    legacyLineNumbers.isNotEmpty() || legacyRubyRanges.isNotEmpty() || ruby.isNotEmpty() ||
        colorSpans.isNotEmpty() || links.isNotEmpty() || footnotes.isNotEmpty()

private fun ContentElement.Paragraph.marks(anchors: List<TextMark>): List<TextMark> {
    if (!hasMarks() && anchors.isEmpty()) return emptyList()
    return buildList {
        addAll(anchors)
        legacyLineNumbers.mapTo(this) { TextMark(it, Mark.LegacyNumber) }
        legacyRubyRanges.mapTo(this) { TextMark(it, Mark.LegacyRuby) }
        ruby.mapTo(this) { TextMark(it.start until it.endExclusive, Mark.Reading(it)) }
        colorSpans.mapTo(this) { TextMark(it.start until it.endExclusive, Mark.Color(it)) }
        links.mapTo(this) { TextMark(it.start until it.endExclusive, Mark.Link(it)) }
        for (note in footnotes) {
            if (note.inlineImageIndex == null) add(TextMark(note.start until note.endExclusive, Mark.Note(note)))
        }
        sortBy { it.first }
    }
}

private class TrackedMarks(ranges: List<TextMark>) {
    // 彩字、链接和读音可以重叠。按起点排序后，终点的前缀最大值才是单调的。
    var ranges = ranges
        set(value) {
            field = value
            maxEnds = null
        }
    private var maxEnds: IntArray? = null

    fun overlapping(start: Int, end: Int): Sequence<TextMark> = sequence {
        var max = -1
        val limits = maxEnds ?: IntArray(ranges.size) {
            max = maxOf(max, ranges[it].last)
            max
        }.also { maxEnds = it }
        var low = 0
        var high = ranges.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (limits[mid] < start) low = mid + 1 else high = mid
        }
        for (i in low until ranges.size) {
            val span = ranges[i]
            if (span.first >= end) break
            if (span.last >= start) yield(span)
        }
    }

    fun marksIn(start: Int, end: Int) = overlapping(start, end).mapNotNull { it.inTextSlice(start, end) }
}

private data class CellPart(val index: Int, val start: Int, val end: Int)

private data class TextReplacement(
    val start: Int,
    val end: Int,
    val text: String,
    val spans: List<TextMark> = emptyList(),
    val owner: Int? = null,
)

private fun contiguousCellScopes(cells: List<CellPart>): List<IntRange> = buildList {
    var previous = -2
    for (cell in cells) {
        val start = if (previous + 1 == cell.index) removeAt(lastIndex).first else cell.start
        add(start until cell.end)
        previous = cell.index
    }
}

private fun mergeReplacements(global: Sequence<TextReplacement>, local: Sequence<TextReplacement>): Sequence<TextReplacement> = sequence {
    val iterator = local.iterator()
    fun nextLocal(): TextReplacement? = if (iterator.hasNext()) iterator.next() else null
    var cell = nextLocal()
    for (edit in global) {
        while (cell != null && cell.start < edit.start && cell.end <= edit.start) {
            yield(cell)
            cell = nextLocal()
        }
        while (cell != null && (cell.start < edit.end || cell.start == edit.start)) cell = nextLocal()
        yield(edit)
    }
    while (cell != null) {
        yield(cell)
        cell = nextLocal()
    }
}

private fun findReplacements(
    matcher: Matcher,
    replacement: String,
    projected: Purifier.TextProjection?,
    spans: TrackedMarks?,
    accept: (Int, Int) -> Boolean = { _, _ -> true },
): Sequence<TextReplacement> = sequence {
    val expansion = StringBuffer()
    var previousEnd = 0
    while (matcher.find()) {
        val matchStart = matcher.start()
        val matchEnd = matcher.end()
        val start = projected?.toOriginal?.invoke(matchStart) ?: matchStart
        val end = projected?.toOriginal?.invoke(matchEnd) ?: matchEnd
        if ((start == end && matchStart != matchEnd) || !accept(start, end)) continue
        matcher.appendReplacement(expansion, replacement)
        val output = expansion.substring(matchStart - previousEnd)
        expansion.setLength(0)
        previousEnd = matchEnd

        val retained = when {
            spans == null -> emptyList()
            output.isNotEmpty() && '$' in replacement -> matcher.retainedMarks(replacement, spans, projected)
            else -> spans.overlapping(start, end).mapNotNull { span ->
                when {
                    // 锚点标记的是位置。其后的字被删除时，仍能定位到紧接删除处的正文。
                    span.mark is Mark.Anchor -> span.copy(range = 0..0)
                    output.isEmpty() || span.mark is Mark.Reading -> null
                    start >= span.first && end <= span.last + 1 -> span.copy(range = output.indices)
                    else -> null
                }
            }.toList()
        }
        yield(TextReplacement(start, end, output, retained))
    }
}

/** 展开器已校验模板。这里只定位捕获组贡献的字符，避免把整段替换文字当成标注。 */
private fun Matcher.retainedMarks(
    template: String,
    spans: TrackedMarks,
    projected: Purifier.TextProjection?,
): List<TextMark> = buildList {
    var index = 0
    var output = 0
    while (index < template.length) {
        when (template[index++]) {
            '\\' -> { index++; output++ }
            '$' -> {
                val (from, end) = if (template[index] == '{') {
                    val close = template.indexOf('}', index + 1)
                    val name = template.substring(index + 1, close)
                    index = close + 1
                    start(name) to end(name)
                } else {
                    var group = template[index++].digitToInt()
                    while (index < template.length && template[index] in '0'..'9') {
                        val next = group.toLong() * 10 + template[index].digitToInt()
                        if (next > groupCount()) break
                        group = next.toInt()
                        index++
                    }
                    start(group) to end(group)
                }
                if (from == -1) continue
                if (projected == null) {
                    for (span in spans.marksIn(from, end)) add(span.shift(output))
                } else {
                    val startInOriginal = projected.toOriginal(from)
                    val endInOriginal = projected.toOriginal(end)
                    for (span in spans.marksIn(startInOriginal, endInOriginal)) {
                        val lo = projected.displayBoundary(from, end, startInOriginal + span.first)
                        val hi = projected.displayBoundary(from, end, startInOriginal + span.last + 1)
                        if (lo < hi) add(span.copy(range = (output + lo - from) until (output + hi - from)))
                    }
                }
                output += end - from
            }
            else -> output++
        }
    }
}

private fun Purifier.TextProjection.displayBoundary(start: Int, end: Int, original: Int): Int {
    var low = start
    var high = end
    while (low < high) {
        val middle = (low + high) ushr 1
        if (toOriginal(middle) < original) low = middle + 1 else high = middle
    }
    return low
}

/** 只有整条规则成功时才提交锚点和标注区间。 */
private fun replaceTrackingOffsets(
    text: String,
    replacements: Sequence<TextReplacement>,
    offsets: IntArray?,
    mapInsideToEnd: Boolean,
    marks: TrackedMarks?,
): String {
    val edits = replacements.iterator()
    if (!edits.hasNext()) return text
    val result = StringBuilder()
    val mapped = offsets?.let { IntArray(it.size) }
    val keptMarks = marks?.let { mutableListOf<TextMark>() }
    val previousFragment = marks?.let { IdentityHashMap<Mark, Int>() }
    var previousEnd = 0
    var boundary = 0
    var delta = 0

    // 标注内部删改文字后重新合并相邻片段，后续规则仍可完整替换同一条链接或注标。
    fun keep(span: TextMark) {
        if (keptMarks == null || previousFragment == null) return
        val shifted = span.shift(result.length)
        val mark = span.mark
        if (mark is Mark.Color || mark is Mark.Link || mark is Mark.Note) {
            val index = previousFragment[mark]
            if (index != null && keptMarks[index].last + 1 == shifted.first) {
                keptMarks[index] = shifted.copy(range = keptMarks[index].first..shifted.last)
                return
            }
            previousFragment[mark] = keptMarks.size
        }
        keptMarks += shifted
    }

    fun appendUnchanged(end: Int) {
        if (marks != null) for (span in marks.marksIn(previousEnd, end)) keep(span)
        result.append(text, previousEnd, end)
    }

    for ((start, end, replacement, spans, owner) in edits) {
        if (offsets != null && mapped != null) {
            while (boundary < offsets.size && offsets[boundary] < start) {
                mapped[boundary] = offsets[boundary] + delta
                boundary++
            }
            // 单元格在同一位置插入时，只让该单元格自己的起点留在插入之前。
            while (boundary < offsets.size && offsets[boundary] == start && (owner == null || boundary <= owner)) {
                mapped[boundary++] = start + delta
            }
        }
        appendUnchanged(start)
        for (span in spans) keep(span)
        result.append(replacement)
        if (offsets != null && mapped != null) {
            // 被替换吞掉的单元格分界移到替换文本之后，使替换落在匹配开始的单元格。
            val boundaryPosition = if (mapInsideToEnd) result.length else start + delta
            while (boundary < offsets.size && offsets[boundary] < end) mapped[boundary++] = boundaryPosition
        }
        previousEnd = end
        delta = result.length - end
    }
    appendUnchanged(text.length)
    if (offsets != null && mapped != null) {
        while (boundary < offsets.size) {
            mapped[boundary] = offsets[boundary] + delta
            boundary++
        }
        // 非法组引用会中途失败，整条规则成功后才提交段首位置。
        mapped.copyInto(offsets)
    }
    if (marks != null && keptMarks != null) marks.ranges = keptMarks
    return result.toString()
}

/**
 * 预算耗尽。名字是中性的：这套关卡不只净化在用 —— 书源规则里的正则（`##替换##`、`:regex`）
 * 同样来自不可信的第三方书源，同样能写出灾难性回溯，见 [RuleEvaluator]。
 *
 * 各调用方自己决定怎么降级：净化翻译成 [PurifyTimeoutException]（正文按未净化返回），
 * 规则求值按「这条规则没匹配上」处理。
 */
internal class RegexBudgetExceeded : RuntimeException("正则执行超出时间预算")

/**
 * 正则执行的时间预算。
 *
 * **为什么非得这么绕**：Java 正则的灾难性回溯既不抛异常、也不理会线程中断标志 —— 它就是不返回。
 * 协程取消是协作式的，`withTimeout` 对它完全无效（换个 Dispatcher 也只是换条线程一起卡死）。
 * 正则引擎在回溯期间唯一会反复回调到我们手里的东西，是输入序列的取字符方法 ——
 * 于是把输入包一层（[GuardedText]），在取字符时检查预算，回溯就有了出口。
 *
 * 每次都读时钟太贵（回溯期间取字符会被调用上亿次），按调用次数分摊：走满 [CHECK_STRIDE] 次
 * 才真读一次 `nanoTime`。
 */
internal class Budget(budgetMs: Long = Purifier.BUDGET_MS) {
    private val deadline = System.nanoTime() + budgetMs * 1_000_000
    private var countdown = CHECK_STRIDE

    fun check() {
        if (--countdown > 0) return
        countdown = CHECK_STRIDE
        if (System.nanoTime() > deadline) throw RegexBudgetExceeded()
    }

    private companion object {
        const val CHECK_STRIDE = 4096
    }
}

/** 取每个字符时都过一道预算关卡的输入序列；除此之外完全透明地代理原文 */
internal class GuardedText(
    private val delegate: CharSequence,
    private val budget: Budget,
) : CharSequence {
    override val length: Int get() = delegate.length

    override fun get(index: Int): Char {
        budget.check()
        return delegate[index]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        GuardedText(delegate.subSequence(startIndex, endIndex), budget)

    override fun toString(): String = delegate.toString()
}
