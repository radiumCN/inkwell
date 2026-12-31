package com.radium.inkwell.core.parser.html

import com.radium.inkwell.core.model.BookParagraphStyle
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.FootnoteBody
import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.InlineImage
import com.radium.inkwell.core.model.LinkTarget
import com.radium.inkwell.core.model.RubyAnnotation
import com.radium.inkwell.core.model.TextColorSpan
import com.radium.inkwell.core.model.TextLink
import com.radium.inkwell.core.model.textOrNull
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

private val blockDisplay = Regex("(?i)(?:^|;)\\s*display\\s*:\\s*block\\b")

internal fun hasBlockDisplay(declarations: String): Boolean = blockDisplay.containsMatchIn(declarations)

/** 只在 EPUB 入口提供。其他格式沿用自己的段落规则。 */
internal interface BookLayout {
    fun paragraphStyle(node: Element): BookParagraphStyle?
    fun rubyFontScale(rt: Element): Float
    fun textColor(node: Element): Int? = null
    fun isHidden(node: Element): Boolean = false
}

/** 弹注引用候选，由解析器按 EPUB3 / 多看 / EPUB2 规范识别后传给 [HtmlToElements]。 */
data class FootnoteCandidate(
    val noteId: String,
    val fallbackTarget: LinkTarget? = null,
)

/**
 * HTML → 段落流转换器。EPUB 章节、MOBI 正文、书源抓取的正文三方共用。
 * [blockImages] 保留 EPUB 样式表中明确标为块级的插图。
 *
 * [keepImages] 关着（默认）时 `<img>` / `<image>` / svg 内嵌图直接抹掉。
 *
 * 开着时收成 [ContentElement.Image]，EPUB、MOBI 和来源正文都开。
 * 书里的图收不收和「阅读页显示不显示」是两件事：解析一律收下，显示与否是阅读设置里的开关，由阅读页在排版时决定 ——
 * 解析结果要进正文缓存，开关一拨就得重抓一遍的话，离线缓存的书就看不了了。
 * 0.2.9 到 0.5.8 之间书一律不收图：那时阅读页不画图，分页却按整栏宽 4:3 给图留框，滚动时半页空白。
 *
 * [resolveImage] 只给 EPUB、MOBI：图的地址不是网址，是包里的路径（`../Images/1.jpg`）或记录号（`recindex`、
 * `kindle:embed`），交给解析器自己换成它认得的资源 id。有它时 svg 里包着的 `<image>` 也收 —— 那是 EPUB 整页插画
 * 的标准写法（svg 只是为了按页面等比缩放）；网页上的 svg 多是图标，整块丢掉。
 * 没有它时按网页的规矩取地址（懒加载属性、相对地址按页面地址补全，见 [imageOf]）。
 *
 * 表情图（WordPress 的 wp-smiley 之类）不管收不收图，一律换回它的 alt 那个字、留在段落里（见 [emojiText]）。
 *
 * [keepBlocks]（默认跟 [keepImages] 一起，书显式关掉）把代码块、列表、引用分别转成
 * [ContentElement.Code] / [ContentElement.ListItem] / [ContentElement.Quote]。
 * [convertBook] 为本地书保留明确标记的代码块和数据表格。
 */
class HtmlToElements(
    private val keepImages: Boolean = false,
    private val keepBlocks: Boolean = keepImages,
    private val resolveImage: ((Element) -> String?)? = null,
    private val keepInlineImages: Boolean = false,
    private val blockImages: Set<Element> = emptySet(),
    private val preserveLineBreaks: Boolean = false,
    private val resolveLink: ((Element) -> LinkTarget?)? = null,
    private val resolveFootnote: ((Element) -> FootnoteCandidate?)? = null,
    private val omittedFootnotes: Set<Element> = emptySet(),
    private val chapterFootnotes: Map<String, FootnoteBody> = emptyMap(),
) {

    fun convert(body: Element, anchors: MutableMap<String, Int>? = null): List<ContentElement> =
        convert(body, anchors, formatBook = false)

    /** 保存被移出正文的节点。旧字符流仍按原始 DOM 遍历，便于逐字映射阅读位置。 */
    private class BookMarkup(val layout: BookLayout?, omittedFootnotes: Set<Element>) {
        val omittedNumbers = mutableSetOf<Element>()
        val omittedRuby = mutableSetOf<Element>()
        val omittedFootnotes: MutableSet<Element> = omittedFootnotes.toMutableSet()
        var restoredNotes: Set<String> = emptySet()
    }

    internal fun convertBook(body: Element, trackAnchors: Boolean = false, layout: BookLayout? = null): ChapterContent {
        val anchors = if (trackAnchors) mutableMapOf<String, Int>() else null
        val anchorOffsets = if (trackAnchors) mutableMapOf<String, Int>() else null
        val markup = BookMarkup(layout, omittedFootnotes)
        var elements = convert(body, anchors, formatBook = true, markup = markup, anchorOffsets = anchorOffsets)
        if (markup.omittedFootnotes.isNotEmpty()) {
            // 独立尾注页、空链接等没有可点的注标。只隐藏实际生成了弹注入口的正文。
            val referenced = elements.asSequence().filterIsInstance<ContentElement.Paragraph>()
                .flatMap { it.footnotes.asSequence() }.mapTo(hashSetOf()) { it.noteId }
            if (markup.omittedFootnotes.removeAll { it.id() !in referenced }) {
                markup.restoredNotes = chapterFootnotes.keys - referenced
                anchors?.clear()
                anchorOffsets?.clear()
                markup.omittedRuby.clear()
                markup.omittedNumbers.clear()
                elements = convert(body, anchors, formatBook = true, markup = markup, anchorOffsets = anchorOffsets)
            }
        }
        val legacyElements = if (markup.omittedRuby.isNotEmpty() ||
            markup.omittedFootnotes.isNotEmpty() ||
            elements.any {
                it is ContentElement.Code || it is ContentElement.TableCell ||
                    (it is ContentElement.Paragraph && it.isTableCaption)
            }
        ) {
            // EPUB 记录锚点时也会切段。用和旧解析相同的选项，连代码块前后粘连的段落也照旧恢复。
            convert(body, if (trackAnchors) mutableMapOf() else null, formatBook = false, markup = markup)
        } else null
        return ChapterContent(
            elements = elements,
            anchors = anchors.orEmpty(),
            legacyElements = legacyElements,
            footnotes = if (markup.restoredNotes.isEmpty()) chapterFootnotes else chapterFootnotes - markup.restoredNotes,
            anchorOffsets = anchorOffsets.orEmpty(),
        )
    }

    private fun convert(
        body: Element,
        anchors: MutableMap<String, Int>?,
        formatBook: Boolean,
        markup: BookMarkup? = null,
        anchorOffsets: MutableMap<String, Int>? = null,
    ): List<ContentElement> {
        val run = Run(anchors, anchorOffsets, formatBook, markup)
        run.recordAnchors(body)
        run.walkBlock(body)
        return run.out
    }

    /** 一次转换的状态。写成类而不是 convert 里的局部函数：遍历、列表、引用要互相递归调用 */
    private inner class Run(
        private val anchors: MutableMap<String, Int>?,
        private val anchorOffsets: MutableMap<String, Int>?,
        private val formatBook: Boolean,
        private val markup: BookMarkup?,
    ) {
        val out = mutableListOf<ContentElement>()
        private val textBuf = StringBuilder()
        private val inlineImages = mutableListOf<ContentElement.Image>()
        private val rawLineNumbers = mutableListOf<IntRange>()
        private var inLineNumber = false
        private val layout = if (formatBook) markup?.layout else null
        private var paragraphStyle: BookParagraphStyle? = null
        private var activeColor: Int? = null
        private val rawRuby = mutableListOf<RubyAnnotation>()
        private val legacyRuby = mutableListOf<IntRange>()
        private val rawColorSpans = mutableListOf<TextColorSpan>()
        private val rawLinks = mutableListOf<TextLink>()
        private val rawFootnotes = mutableListOf<FootnoteRef>()
        private val pendingImageFootnotes = mutableMapOf<Int, FootnoteCandidate>()
        private val rawAnchors = mutableListOf<Pair<String, Int>>()

        fun recordAnchors(element: Element, includeChildren: Boolean = false) {
            val targets = anchors ?: return
            fun record(node: Element) {
                val rawPos = textBuf.length
                node.id().takeIf(String::isNotEmpty)?.let { id ->
                    if (targets.putIfAbsent(id, out.size) == null && rawPos > 0 && anchorOffsets != null) {
                        rawAnchors += id to rawPos
                    }
                }
                if (node.normalName() == "a") {
                    node.attr("name").takeIf(String::isNotEmpty)?.let { name ->
                        if (targets.putIfAbsent(name, out.size) == null && rawPos > 0 && anchorOffsets != null) {
                            rawAnchors += name to rawPos
                        }
                    }
                }
            }
            if (includeChildren) element.getAllElements().forEach(::record) else record(element)
        }

        fun flushText() {
            if (textBuf.isEmpty()) {
                rawAnchors.clear()
                return
            }
            val raw = textBuf.toString()
            textBuf.setLength(0)
            val numbers = if (rawLineNumbers.isEmpty()) null else RawPositions(raw, rawLineNumbers, splitOnSpace = true)
            val omitted = if (legacyRuby.isEmpty()) null else RawPositions(raw, legacyRuby)
            val readings = if (rawRuby.isEmpty()) null else RawPositions(raw, rawRuby.map { it.start until it.endExclusive })
            val colors = if (rawColorSpans.isEmpty()) null else RawPositions(raw, rawColorSpans.map { it.start until it.endExclusive })
            val linksPos = if (rawLinks.isEmpty()) null else RawPositions(raw, rawLinks.map { it.start until it.endExclusive })
            val notesPos = if (rawFootnotes.isEmpty()) null else RawPositions(raw, rawFootnotes.map { it.start until it.endExclusive })
            val anchorPos = if (rawAnchors.isEmpty() || anchorOffsets == null) null else RawPositions(
                raw,
                rawAnchors.map { (_, pos) -> pos.coerceAtMost(raw.lastIndex).let { it..it } },
            )
            fun emit(text: String, images: List<InlineImage> = emptyList(), imageBaseIndex: Int = 0) {
                val projectedNotes = notesPos?.project(text) { i, span ->
                    rawFootnotes[i].copy(start = span.first, endExclusive = span.last + 1)
                }.orEmpty()
                val iconNotes = if (pendingImageFootnotes.isEmpty() || images.isEmpty()) emptyList() else {
                    images.mapIndexedNotNull { localIdx, img ->
                        val cand = pendingImageFootnotes[imageBaseIndex + localIdx] ?: return@mapIndexedNotNull null
                        FootnoteRef(
                            start = img.offset,
                            endExclusive = img.offset,
                            noteId = cand.noteId,
                            inlineImageIndex = localIdx,
                            fallbackTarget = cand.fallbackTarget,
                        )
                    }
                }
                if (anchorPos != null && anchorOffsets != null) {
                    val elemIdx = out.size
                    anchorPos.project(text) { i, span ->
                        val id = rawAnchors[i].first
                        anchors?.put(id, elemIdx)
                        if (span.first > 0) anchorOffsets[id] = span.first
                    }
                }
                out += ContentElement.Paragraph(
                    text = text,
                    inlineImages = images,
                    legacyLineNumbers = numbers?.ranges(text).orEmpty(),
                    bookStyle = paragraphStyle,
                    ruby = readings?.project(text) { i, span ->
                        rawRuby[i].copy(start = span.first, endExclusive = span.last + 1)
                    }.orEmpty(),
                    legacyRubyRanges = omitted?.ranges(text).orEmpty(),
                    colorSpans = colors?.project(text) { i, span ->
                        rawColorSpans[i].copy(start = span.first, endExclusive = span.last + 1)
                    }.orEmpty(),
                    links = linksPos?.project(text) { i, span ->
                        rawLinks[i].copy(start = span.first, endExclusive = span.last + 1)
                    }.orEmpty(),
                    footnotes = if (iconNotes.isEmpty()) projectedNotes else projectedNotes + iconNotes,
                )
            }
            // 有的站点正文既不用 <p> 也不用 <br>：靠原始换行分段，每段开头全角空格（或 &nbsp;）缩进。
            // 不切的话整章会挤成一大坨，而段首缩进不在 WHITESPACE 字符类里、会原样留在句子之间，
            // 变成正文里一个个空隙 —— 恰好落在本该分段的位置。
            var imageIndex = 0
            raw.split(INDENT_BREAK).forEach { piece ->
                val text = normalize(piece)
                if (inlineImages.isEmpty() || INLINE_IMAGE_MARKER !in text) {
                    val paragraph = restoreLineBreaks(text)
                    if (paragraph.isNotBlank()) emit(paragraph)
                    return@forEach
                }
                val parts = text.split(INLINE_IMAGE_MARKER)
                val paragraph = StringBuilder()
                val baseImgIdx = imageIndex
                val images = ArrayList<InlineImage>(parts.lastIndex)
                for ((index, part) in parts.withIndex()) {
                    // 图两侧的文字以前各自去掉首尾留白。留白单独交给排版，使旧书进度仍按同一串字符定位。
                    paragraph.append(normalize(part))
                    if (index != parts.lastIndex) {
                        images += InlineImage(
                            offset = paragraph.length,
                            image = inlineImages[imageIndex++],
                            spaceBefore = part.lastOrNull()?.isWhitespace() == true,
                            spaceAfter = parts[index + 1].firstOrNull()?.isWhitespace() == true,
                        )
                    }
                }
                if (paragraph.isEmpty()) images.forEach { out += it.image }
                else emit(restoreLineBreaks(paragraph.toString()), images, baseImgIdx)
            }
            inlineImages.clear()
            rawLineNumbers.clear()
            rawRuby.clear()
            legacyRuby.clear()
            rawColorSpans.clear()
            rawLinks.clear()
            rawFootnotes.clear()
            pendingImageFootnotes.clear()
            rawAnchors.clear()
        }

        fun walk(node: Node) {
            when (node) {
                // 用 wholeText 而不是 text()：后者当场把换行归一化成空格，
                // 上面那类源的段落结构在这一步就没了，再也救不回来
                is TextNode -> appendText(node.wholeText)
                is Element -> {
                    if (formatBook && markup?.omittedFootnotes?.contains(node) == true) return
                    val previous = inLineNumber
                    if (!formatBook && markup?.omittedNumbers?.contains(node) == true) inLineNumber = true
                    val prevColor = activeColor
                    if (formatBook && layout != null) {
                        activeColor = layout.textColor(node)
                    }
                    val start = textBuf.length
                    walkElement(node)
                    if (!formatBook && textBuf.length > start &&
                        (markup?.omittedRuby?.contains(node) == true || markup?.omittedFootnotes?.contains(node) == true)
                    ) {
                        legacyRuby += start until textBuf.length
                    }
                    activeColor = prevColor
                    inLineNumber = previous
                }
            }
        }

        private fun appendText(raw: String) {
            var text = raw
            if (keepInlineImages) text = text.replace(INLINE_IMAGE_MARKER, '\uFFFD')
            if (preserveLineBreaks) text = text.replace(LINE_BREAK_MARKER, '\uFFFD')
            val start = textBuf.length
            val end = start + text.length
            if (inLineNumber && text.isNotEmpty()) rawLineNumbers += start until end
            val color = activeColor
            if (formatBook && color != null && text.isNotEmpty()) {
                val last = rawColorSpans.lastOrNull()
                if (last != null && last.argb == color && last.endExclusive == start) {
                    rawColorSpans[rawColorSpans.lastIndex] = last.copy(endExclusive = end)
                } else {
                    rawColorSpans += TextColorSpan(start, end, color)
                }
            }
            textBuf.append(text)
        }

        fun walkBlock(node: Element) {
            flushText()
            val style = layout?.paragraphStyle(node)
            val previous = paragraphStyle
            val first = out.size
            // 原书用 br 拆行时，块内不重复插入块的外边距。显式的零间距也要保留。
            paragraphStyle = if (style == null || (style.marginTopEm ?: 0f) == 0f && (style.marginBottomEm ?: 0f) == 0f) {
                style
            } else {
                style.copy(marginTopEm = style.marginTopEm?.let { 0f }, marginBottomEm = style.marginBottomEm?.let { 0f })
            }
            node.childNodes().forEach(::walk)
            flushText()
            paragraphStyle = previous
            if (first == out.size || style == null || (style.marginTopEm == null && style.marginBottomEm == null)) return
            // 容器的外边距只落在首尾，不能把原文和译文也隔开。相邻外边距取大值。
            fun applyEdges(index: Int, top: Float?, bottom: Float?) {
                val p = out[index] as? ContentElement.Paragraph ?: return
                val own = p.bookStyle ?: BookParagraphStyle()
                val before = top?.coerceAtLeast(own.marginTopEm ?: 0f) ?: own.marginTopEm
                val after = bottom?.coerceAtLeast(own.marginBottomEm ?: 0f) ?: own.marginBottomEm
                if (before == own.marginTopEm && after == own.marginBottomEm) return
                out[index] = p.copy(bookStyle = own.copy(marginTopEm = before, marginBottomEm = after))
            }
            if (first == out.lastIndex) {
                applyEdges(first, style.marginTopEm, style.marginBottomEm)
            } else {
                if (style.marginTopEm != null) applyEdges(first, style.marginTopEm, null)
                if (style.marginBottomEm != null) applyEdges(out.lastIndex, null, style.marginBottomEm)
            }
        }

        /** 记录原始字符位置。等整段折叠空白、剥离行内图占位符后再投影到最终段落。 */
        private fun walkRuby(node: Element, style: BookLayout) {
            val count = readingCount(node)
            if (count == 0) {
                node.childNodes().forEach(::walk)
                return
            }
            var start = textBuf.length
            val bases = if (count > 1) ArrayDeque<IntRange>() else null
            for (child in node.childNodes()) {
                if (child is TextNode) {
                    // 书内换行缩进常在每个基字和读音之间。整词内部的空格仍保留。
                    val raw = child.wholeText
                    if (!child.isBlank) appendText(if ('\n' in raw || '\r' in raw) raw.trim() else raw)
                    continue
                }
                if (child !is Element) continue
                val tag = child.normalName()
                if (tag == "rt" || tag == "rp") {
                    // 多出的 rt 没有可附着的基字，保留原文，旧版进度也不能把它当作删除。
                    if (tag == "rt" && bases.isNullOrEmpty() && start == textBuf.length) {
                        walk(child)
                        start = textBuf.length
                        continue
                    }
                    checkNotNull(markup).omittedRuby.add(child)
                    recordAnchors(child, includeChildren = child.childrenSize() > 0)
                    if (tag == "rp") continue
                    // rb、rt 可以交替出现，也可以先列完一组 rb 再逐一给读音。
                    val range = bases?.removeFirstOrNull() ?: (start until textBuf.length)
                    val reading = child.text().trim()
                    if (reading.isNotEmpty() && !range.isEmpty()) {
                        rawRuby += RubyAnnotation(range.first, range.last + 1, reading, style.rubyFontScale(child))
                    }
                    start = textBuf.length
                } else {
                    val before = textBuf.length
                    walk(child)
                    if (tag == "rb" && textBuf.length > before) bases?.addLast(before until textBuf.length)
                }
            }
        }

        private fun walkElement(node: Element) {
            val tag = node.normalName()
            val bookCode = if (tag == "pre" && formatBook && isBookCode(node) && !hasDistinctChildAnchors(node)) {
                codeOf(node, preserveWhitespace = true, omittedNumbers = markup?.omittedNumbers)
            } else null
            val codeBlock = tag == "pre" && (keepBlocks || bookCode != null)
            if (anchors != null && tag !in IGNORED_ANCHOR_TAGS) {
                if (tag in ANCHOR_BLOCKS || codeBlock) flushText()
                recordAnchors(node, includeChildren = tag in HEADING_TAGS || tag == "svg" || codeBlock)
            }
            when (tag) {
                    "ruby" -> if (layout != null) walkRuby(node, layout) else node.childNodes().forEach(::walk)
                    "h1", "h2", "h3", "h4", "h5", "h6" -> {
                        flushText()
                        val level = node.tagName()[1].digitToInt()
                        if (markup?.layout != null && (node.selectFirst("ruby, a[href], span, font") != null || layout?.textColor(node) != null)) {
                            // 小标题也可能带读音、文字颜色或超链接。共用正文的空白归一化与范围投影。
                            val first = out.size
                            node.childNodes().forEach(::walk)
                            flushText()
                            for (i in first until out.size) {
                                val p = out[i] as? ContentElement.Paragraph ?: continue
                                out[i] = ContentElement.Heading(level, p.text, p.ruby, p.legacyRubyRanges, p.colorSpans, p.links)
                            }
                        } else {
                            val text = headingText(node)
                            if (text.isNotEmpty()) out += ContentElement.Heading(level, text)
                        }
                    }
                    "a" -> {
                        if (!formatBook || (resolveFootnote == null && resolveLink == null)) {
                            node.childNodes().forEach(::walk)
                        } else {
                            // 独立注释之间的互引仍是普通内链，目标已经恢复到正文中。
                            val fn = resolveFootnote?.invoke(node)?.takeUnless { markup?.restoredNotes?.contains(it.noteId) == true }
                            if (fn != null) {
                                val start = textBuf.length
                                val imgStart = inlineImages.size
                                node.childNodes().forEach(::walk)
                                val hasVisibleChars = (start until textBuf.length).any {
                                    val c = textBuf[it]
                                    !c.isWhitespace() && c != INLINE_IMAGE_MARKER
                                }
                                if (hasVisibleChars) {
                                    rawFootnotes += FootnoteRef(start, textBuf.length, fn.noteId, fallbackTarget = fn.fallbackTarget)
                                } else if (inlineImages.size > imgStart) {
                                    // 多看无字小图标注标：<a class="duokan-footnote"><img .../></a>
                                    pendingImageFootnotes[imgStart] = fn
                                }
                            } else {
                                val link = resolveLink?.invoke(node)
                                if (link != null) {
                                    val start = textBuf.length
                                    node.childNodes().forEach(::walk)
                                    if (textBuf.length > start) {
                                        rawLinks += TextLink(start, textBuf.length, link)
                                    }
                                } else {
                                    node.childNodes().forEach(::walk)
                                }
                            }
                        }
                    }
                    "img", "image" -> {
                        // 表情图就是一个字：接回这一段里，不切段、不当插图（见 emojiText）
                        emojiText(node)?.let { textBuf.append(it); return }
                        // 在线正文有时用 img 承载章评入口。在切段、预留图片框和写入缓存之前处理。
                        val onlineChapter = keepImages && resolveImage == null && !keepBlocks
                        if (onlineChapter && node.isChapterCommentImage()) return
                        val image = if (keepImages) imageOf(node) else null
                        if (onlineChapter && image != null && isChapterCommentResource(image.resourceId, image.alt)) return
                        if (keepImages && keepInlineImages && tag == "img" &&
                            node !in blockImages && !hasBlockDisplay(node.attr("style"))
                        ) {
                            inlineImages += image ?: return
                            textBuf.append(INLINE_IMAGE_MARKER)
                        } else {
                            flushText()
                            if (image != null) out += image
                        }
                    }
                    "hr" -> {
                        flushText()
                        out += ContentElement.Divider
                    }
                    "br" -> if (preserveLineBreaks) {
                        textBuf.append(LINE_BREAK_MARKER)
                    } else {
                        flushText()
                    }
                    "pre" -> if (codeBlock) {
                        flushText()
                        (bookCode ?: codeOf(node))?.let { out += it }
                    } else {
                        node.childNodes().forEach(::walk)
                    }
                    "ul", "ol" -> if (keepBlocks) {
                        flushText()
                        listItems(node, depth = 0)
                    } else {
                        node.childNodes().forEach(::walk)
                    }
                    "blockquote" -> {
                        flushText()
                        if (keepBlocks) quote(node) else node.childNodes().forEach(::walk)
                        flushText()
                    }
                    // figure / figcaption：图注自成一段，不和图后面的正文粘在一起
                    "p", "div", "li", "td", "section", "article", "dd", "dt", "figure", "figcaption" -> walkBlock(node)
                    "table" -> {
                        flushText()
                        if (keepBlocks && node.selectFirst("pre") != null) {
                            // 带行号的代码块（Hugo 的 lntable、不少博客主题）：一格行号、一格代码，各是一个 pre
                            codeTable(node)
                        } else if (!formatBook || !textTable(node)) {
                            // 含注音等不能铺成网格的 EPUB 表格，仍要保留表题和行锚点。
                            // 旧版字符流没有表题，继续只遍历单元格。
                            if (layout != null) tableCaptions(node)
                            // 按单元格顺序保留段落与图片。直接取 text() 会吞掉插图，并把表格前的文字挪到后面。
                            node.select("td, th").filter { cell ->
                                cell.parents().firstOrNull { it.tagName() == "table" } === node
                            }.forEach { cell ->
                                if (layout != null) cell.parent()?.let { row ->
                                    row.parent()?.let { recordAnchors(it) }
                                    recordAnchors(row)
                                }
                                recordAnchors(cell)
                                cell.childNodes().forEach(::walk)
                                flushText()
                            }
                        }
                    }
                    // svg 整块丢掉；书（有 resolveImage）收里面包着的 image —— EPUB 的整页插画就是这么写的
                    "svg" -> if (keepImages && resolveImage != null) {
                        flushText()
                        node.select("image, img").forEach { img -> imageOf(img)?.let { out += it } }
                    }
                    "script", "style", "head" -> Unit
                    else -> node.childNodes().forEach(::walk)
            }
        }

        /** 列表：每一项一个 [ContentElement.ListItem]，项里嵌着的列表、代码、图跟在它后面 */
        private fun listItems(list: Element, depth: Int) {
            val ordered = list.tagName().equals("ol", ignoreCase = true)
            var number = list.attr("start").trim().toIntOrNull() ?: 1
            for (child in list.children()) {
                if (!child.tagName().equals("li", ignoreCase = true)) {
                    // 列表里直接夹着别的（写错的 HTML）：照普通内容走
                    walk(child)
                    flushText()
                    continue
                }
                val marker = if (ordered) "${number++}." else BULLETS[minOf(depth, BULLETS.lastIndex)]
                val text = inlineText(child)
                if (text.isNotEmpty()) out += ContentElement.ListItem(text, marker, depth)
                listItemBlocks(child, depth)
            }
        }

        /** 列表项里不是字的那些：嵌套的列表、代码、图（字已经在 [inlineText] 里取过） */
        private fun listItemBlocks(node: Element, depth: Int) {
            for (child in node.children()) {
                when (child.tagName().lowercase()) {
                    "ul", "ol" -> listItems(child, depth + 1)
                    "pre" -> codeOf(child)?.let { out += it }
                    "img", "image" -> if (keepImages && emojiText(child) == null) imageOf(child)?.let { out += it }
                    "table", "script", "style", "svg" -> Unit
                    else -> listItemBlocks(child, depth)
                }
            }
        }

        /**
         * 引用：里面的段落、小标题合成一个 [ContentElement.Quote]（段与段之间换行），图跟在它后面。
         * 引用里再套代码块、列表的极少，按普通段落收进引用的字里。
         */
        private fun quote(blockquote: Element) {
            val inner = HtmlToElements(keepImages = keepImages, keepBlocks = false, resolveImage = resolveImage).convert(blockquote)
            val text = inner
                .filter { it is ContentElement.Paragraph || it is ContentElement.Heading }
                .mapNotNull { it.textOrNull }
                .joinToString("\n")
            if (text.isNotBlank()) out += ContentElement.Quote(text)
            out += inner.filterIsInstance<ContentElement.Image>()
        }

        private fun codeTable(table: Element) {
            for (pre in table.select("pre")) {
                // 行号那一格：只有数字和空白
                if (LINE_NUMBERS_ONLY.matches(pre.wholeText())) continue
                codeOf(pre)?.let { out += it }
            }
        }

        private fun textTable(table: Element): Boolean {
            // 旧版电子书会用无表头的表格排目录、版权页等。只给有数据表格标记的内容加网格。
            val role = table.attr("role").trim().lowercase()
            if (role == "presentation" || role == "none") return false
            val hasTableSemantics = role == "table" || table.selectFirst("th, thead, caption") != null
            val bordered = (table.attr("border").trim().toIntOrNull() ?: 0) > 0
            if (!hasTableSemantics && !bordered) return false
            // 这些表格复用正文路径，保留内嵌的内容及其锚点。
            if (table.getElementsByTag("table").size > 1 ||
                table.selectFirst("pre, img, image, svg, hr, [rowspan]:not([rowspan=1])") != null ||
                (layout != null && table.selectFirst("ruby") != null)
            ) return false
            val rows = table.getElementsByTag("tr").associateWith { row ->
                row.children().filter { it.normalName() in CELL_TAGS }
            }.filterValues { it.isNotEmpty() }
            val columnCount = rows.values.maxOfOrNull { row -> row.sumOf(::columnSpan) } ?: return false
            if (!hasTableSemantics && columnCount == 1) return false
            if (rows.values.any { cells -> cells.any(::hasDistinctChildAnchors) }) return false
            tableCaptions(table)
            val converter = HtmlToElements()
            val firstCellIndex = out.size
            for ((row, cells) in rows) {
                row.parent()?.let { recordAnchors(it) }
                recordAnchors(row)
                var column = 0
                for (cell in cells) {
                    recordAnchors(cell, includeChildren = true)
                    val text = converter.convert(cell).mapNotNull { it.textOrNull }.joinToString("\n")
                    val span = columnSpan(cell)
                    out += ContentElement.TableCell(text, column, columnCount, span,
                        isHeader = cell.normalName() == "th", startsTable = out.size == firstCellIndex)
                    column += span
                }
                if (column < columnCount) out += ContentElement.TableCell("", column, columnCount, columnCount - column)
            }
            return true
        }

        private fun tableCaptions(table: Element) {
            for (caption in table.children().filter { it.normalName() == "caption" }) {
                val begin = out.size
                walk(caption)
                flushText()
                for (index in begin until out.size) {
                    val paragraph = out[index] as? ContentElement.Paragraph ?: continue
                    out[index] = paragraph.copy(isTableCaption = true)
                }
            }
        }

        private fun hasDistinctChildAnchors(block: Element): Boolean {
            if (anchors == null || block.children().none { it.selectFirst("[id], a[name]") != null }) return false
            // 阅读器给锚点记元素下标。合并后若会把后面段落的锚点指向开头，沿用原来的切段。
            val targets = mutableMapOf<String, Int>()
            HtmlToElements().convert(block, targets)
            return targets.values.any { it > 0 }
        }

        private fun columnSpan(cell: Element): Int = cell.attr("colspan").toIntOrNull()?.coerceIn(1, 1000) ?: 1
    }

    /** 跳过缺失基字或混入块级结构的异常标记，沿用普通遍历，避免误删正文。 */
    private fun readingCount(node: Element): Int {
        var base = false
        var count = 0
        var hasReading = false
        for (child in node.childNodes()) {
            if (child is TextNode && !child.isBlank) base = true
            if (child !is Element) continue
            if (child.normalName() in INVALID_RUBY_BASES ||
                (child.childrenSize() > 0 && child.getAllElements().any { it.normalName() in INVALID_RUBY_BASES })
            ) return 0
            when (child.normalName()) {
                "rt" -> {
                    if (!base) return 0
                    // 连续 rb / rt 一一对应，包括用空 rt 跳过不需要注音的基字。
                    count++
                    if (child.hasText()) hasReading = true
                }
                "rp" -> Unit
                else -> if (child.hasText()) base = true
            }
        }
        return if (hasReading) count else 0
    }

    /** 按未变化的正文字符把有序的行号或注音范围投影到折叠后的段落。一次顺扫，避免挨个搜索重复字。 */
    private inner class RawPositions(
        private val raw: String,
        private val spans: List<IntRange>,
        private val splitOnSpace: Boolean = false,
    ) {
        private var source = 0
        private var index = 0

        fun ranges(text: String): List<IntRange> = project(text) { _, range -> range }

        fun <T> project(text: String, transform: (Int, IntRange) -> T): List<T> {
            val ranges = mutableListOf<T>()
            var first = -1
            var last = -1
            for (offset in text.indices) {
                val char = text[offset]
                if (char.isWhitespace()) {
                    // 行号只标记数字，复用原来的对齐方式；多字读音允许保留内部空格。
                    if (splitOnSpace && first >= 0) {
                        ranges += transform(index, first..last)
                        first = -1
                    }
                    continue
                }
                while (source < raw.length && isIgnored(raw[source])) source++
                if (raw.getOrNull(source) != char) {
                    source = raw.length
                    return emptyList()
                }
                while (index < spans.size && spans[index].last < source) {
                    if (first >= 0) ranges += transform(index, first..last)
                    first = -1
                    index++
                }
                if (spans.getOrNull(index)?.contains(source) == true) {
                    if (first < 0) first = offset
                    last = offset
                }
                source++
            }
            if (first >= 0) ranges += transform(index, first..last)
            return ranges
        }

        private fun isIgnored(char: Char): Boolean = char.isWhitespace() ||
            (keepInlineImages && char == INLINE_IMAGE_MARKER) ||
            (preserveLineBreaks && char == LINE_BREAK_MARKER)
    }

    /** 小说也用 pre 排信件和诗歌。含插图的块继续走原有的正文遍历。 */
    private fun isBookCode(pre: Element): Boolean =
        pre.selectFirst("img, image, svg, hr, table") == null &&
            (pre.selectFirst("code") != null || languageOf(pre) != null)

    /**
     * 代码块的字：原样的换行与缩进。代码高亮把一行拆成一堆 span，换行字符还在里面，照原样拼回来；
     * 有的高亮器一行一个 div、不带换行字符，或者用 br 换行，这两种补上换行。行内行号（Hugo 的 `ln`）不要。
     * 默认去掉首尾空行和行尾留白。制表符换成四个空格（Compose 的 Text 不按制表位对齐）。
     */
    private fun codeOf(
        pre: Element,
        preserveWhitespace: Boolean = false,
        omittedNumbers: MutableSet<Element>? = null,
    ): ContentElement.Code? {
        val sb = StringBuilder()
        val lineNumbers = if (omittedNumbers != null) mutableListOf<Element>() else null
        fun newLine() {
            if (sb.isNotEmpty() && sb.last() != '\n') sb.append('\n')
        }
        fun collect(node: Node) {
            when (node) {
                is TextNode -> sb.append(node.wholeText)
                is Element -> {
                    val tag = node.tagName().lowercase()
                    when {
                        LINE_NUMBER_CLASS.containsMatchIn(node.className()) -> lineNumbers?.add(node)
                        tag == "br" -> sb.append('\n')
                        tag == "img" || tag == "image" -> emojiText(node)?.let { sb.append(it) }
                        tag in CODE_LINE_TAGS -> {
                            newLine()
                            val lineStart = sb.length
                            node.childNodes().forEach(::collect)
                            if (preserveWhitespace && sb.length == lineStart) sb.append('\n') else newLine()
                        }
                        else -> node.childNodes().forEach(::collect)
                    }
                }
            }
        }
        pre.childNodes().forEach(::collect)
        val raw = sb.toString()
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace('\u00A0', ' ')
            .replace("\t", TAB)
        val text = if (preserveWhitespace) raw else raw.lines()
            .map { it.trimEnd() }.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }.joinToString("\n")
        if (text.isBlank()) return null
        omittedNumbers?.addAll(lineNumbers.orEmpty())
        return ContentElement.Code(text, languageOf(pre))
    }

    /**
     * 代码块标的语言：`language-bash` / `lang-bash`（Hugo、Prism、highlight.js）、`brush: bash`（WordPress 的
     * SyntaxHighlighter）、`data-lang` 这类属性。看 pre 自己和它里面的 code；外面两层只认 `language-`
     * （Jekyll 把它挂在包着的 div 上），`lang-` 太容易撞上别的（`lang-zh` 是网页语言）。text、plaintext 这类等于没标。
     */
    private fun languageOf(pre: Element): String? {
        fun clean(raw: String): String? =
            raw.trim().lowercase().takeIf { it.isNotEmpty() && it.length <= MAX_LANGUAGE && it !in NO_LANGUAGE }

        fun fromSelf(el: Element): String? {
            LANGUAGE_ATTRS.firstNotNullOfOrNull { el.attr(it).takeIf(String::isNotBlank) }?.let { return clean(it) }
            val m = LANGUAGE_CLASS.find(el.className()) ?: return null
            return clean(m.groupValues[1].ifEmpty { m.groupValues[2] })
        }

        fromSelf(pre)?.let { return it }
        pre.selectFirst("code")?.let { code -> fromSelf(code)?.let { return it } }
        var ancestor = pre.parent()
        repeat(2) {
            val a = ancestor ?: return null
            ANCESTOR_LANGUAGE_CLASS.find(a.className())?.let { m -> clean(m.groupValues[1])?.let { return it } }
            ancestor = a.parent()
        }
        return null
    }

    /**
     * 列表项的字：项里的段落、行内样式都摊平成一行，嵌套的列表、代码、表格不算（它们另成元素，见 listItemBlocks），
     * 表情图换回文字。在副本上改：别动调用方传进来的文档。
     */
    private fun inlineText(item: Element): String {
        val copy = item.clone()
        copy.select("ul, ol, pre, table, script, style, svg").remove()
        copy.select("img, image").forEach { img ->
            val emoji = emojiText(img)
            if (emoji != null) img.replaceWith(TextNode(emoji)) else img.remove()
        }
        return normalize(copy.text())
    }

    /**
     * 一张图的地址。懒加载的站 `src` 常是占位（一像素的 data: 图、loading.gif），真地址在
     * `data-src` / `data-original` 这类属性上；`src` 像真图就用它（少数派的 `src` 是按手机宽度缩过的版本，
     * `data-original` 是原图，动辄几 MB）。相对地址按页面地址补全，补不全的不要。
     * 一两像素的统计像素（feed 里常夹一个）也不要。
     * 有 [resolveImage]（EPUB、MOBI）时地址交给它，上面这套网页的规矩不用。
     */
    private fun imageOf(img: Element): ContentElement.Image? {
        val tiny = sequenceOf("width", "height").any { img.attr(it).trim().toIntOrNull()?.let { n -> n <= TRACKING_PIXEL } == true }
        if (tiny) return null
        resolveImage?.let { resolve ->
            return resolve(img)?.let { ContentElement.Image(it, img.attr("alt").trim().ifEmpty { null }) }
        }
        fun usable(name: String) = img.attr(name).trim().let { it.isNotEmpty() && !it.startsWith("data:", ignoreCase = true) }
        val lazy = LAZY_SRC_ATTRS.firstOrNull(::usable)
        // 有懒加载属性、src 又像占位图时才换：占位图的判断只看名字，没有别的地址可换时宁可信 src
        val attr = when {
            usable("src") && (lazy == null || !PLACEHOLDER.containsMatchIn(img.attr("src"))) -> "src"
            else -> lazy
        } ?: return null
        // absUrl：按页面地址补全相对地址；没有页面地址时相对地址补不出来，返回空串
        val url = img.absUrl(attr).takeIf { it.startsWith("http", ignoreCase = true) } ?: return null
        return ContentElement.Image(url, img.attr("alt").trim().ifEmpty { null })
    }

    /**
     * 表情图换回的那个字；不是表情图返回 null，是表情图但没写 alt 返回空串（丢掉，不切段）。
     *
     * WordPress 在 feed 和页面里把正文的 emoji 换成一张 72×72 的小图（`class="wp-smiley"`，
     * 地址在 s.w.org 的表情图库），网页上靠 `height: 1em` 缩成字高；Twemoji、GitHub、Discourse 同理。
     * 我们不读 CSS，当插图收进来就是按正文宽度铺满 —— 爱范儿的「图｜官方博客🔗 链接」那个 🔗
     * 被放大成整屏宽的一团糊，早报每条新闻前的 🚨💻🧠 一篇二十几个（用户截图反馈）。
     * 不收图的小说正文也有一半毛病：图当段落边界，一句话从表情那儿断成两段。
     *
     * alt 就是那个 emoji 本身，换回文字和原网页看到的一样；alt 太长的（不像一个字）不要，免得把一句描述塞进正文。
     */
    private fun emojiText(img: Element): String? {
        if (!isEmojiImage(img)) return null
        return img.attr("alt").trim().takeIf { it.length <= MAX_EMOJI_ALT } ?: ""
    }

    /** 小标题的字。`text()` 不念图，标题里的表情图得先换成文字，不然就丢了 */
    private fun headingText(heading: Element): String {
        val emojis = heading.select("img").filter { emojiText(it) != null }
        if (emojis.isEmpty()) return heading.text().trim()
        // 在副本上换：别改调用方传进来的文档
        val copy = heading.clone()
        copy.select("img").forEach { img -> emojiText(img)?.let { img.replaceWith(TextNode(it)) } }
        return copy.text().trim()
    }

    /** 折叠空白；全角空格开头的缩进交给排版层，不保留 */
    private fun normalize(text: String): String =
        text
            .replace('\u00A0', ' ')
            .replace(WHITESPACE, " ")
            .trim()
            .trimStart('　')
            .trim()
            .let {
                if (preserveLineBreaks) it.replace(" $LINE_BREAK_MARKER", "$LINE_BREAK_MARKER")
                    .replace("$LINE_BREAK_MARKER ", "$LINE_BREAK_MARKER") else it
            }

    private fun restoreLineBreaks(text: String): String =
        if (preserveLineBreaks) text.replace(LINE_BREAK_MARKER, '\n') else text

    private companion object {
        val CELL_TAGS = setOf("td", "th")
        val HEADING_TAGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
        val IGNORED_ANCHOR_TAGS = setOf("script", "style", "head")
        val ANCHOR_BLOCKS = HEADING_TAGS + setOf(
            "p", "div", "li", "td", "section", "article", "dd", "dt", "figure", "figcaption",
            "blockquote", "br", "hr", "table", "svg",
        )
        val INVALID_RUBY_BASES = ANCHOR_BLOCKS + IGNORED_ANCHOR_TAGS + setOf("ruby", "pre", "img", "image")
        val WHITESPACE = Regex("[ \\t\\r\\n]+")
        const val INLINE_IMAGE_MARKER = '\uFFFC'
        const val LINE_BREAK_MARKER = '\uFDD0'

        /** 懒加载放真地址的属性，常见的几种 */
        val LAZY_SRC_ATTRS = arrayOf("data-src", "data-original", "data-lazy-src", "data-actualsrc", "data-url")

        /** `src` 是这种的，当它是懒加载的占位图 */
        val PLACEHOLDER = Regex("(?i)blank\\.(gif|png)|placeholder|loading\\.(gif|svg|png)|lazy|spacer\\.|pixel\\.(gif|png)")

        /** 宽或高不到这么多像素的是统计像素，不是插图 */
        const val TRACKING_PIXEL = 2

        /** 表情的 alt 最长这么多个 UTF-16 单元：带 ZWJ 的组合（一家四口）十一个，Discourse 的 `:link:` 这类短码也在内 */
        const val MAX_EMOJI_ALT = 16

        /** 无序列表的圆点，按嵌套层数：第一层实心、第二层空心、再往里方块 */
        val BULLETS = arrayOf("•", "◦", "▪")

        /** 代码里一行一个元素的高亮器用的标签：进出时补换行 */
        val CODE_LINE_TAGS = setOf("div", "p", "li")

        /** 行内行号（Hugo chroma 的 `ln`、`lnt`，别的主题的 line-number / lineno / gutter） */
        val LINE_NUMBER_CLASS = Regex("(?i)(^|\\s)(ln|lnt|lineno|line-?numbers?|gutter)(\\s|$)")

        /** 带行号的代码表里，行号那一格的字只有数字和空白 */
        val LINE_NUMBERS_ONLY = Regex("[\\d\\s]*")

        const val TAB = "    "

        val LANGUAGE_ATTRS = arrayOf("data-lang", "data-language", "data-enlighter-language")
        val LANGUAGE_CLASS = Regex("(?:^|\\s)(?:language|lang)-([\\w+#.-]+)|brush:\\s*([\\w+#-]+)")
        val ANCESTOR_LANGUAGE_CLASS = Regex("(?:^|\\s)language-([\\w+#.-]+)")
        val NO_LANGUAGE = setOf("text", "plaintext", "plain", "txt", "none", "nohighlight", "no-highlight")
        const val MAX_LANGUAGE = 20

        /**
         * 段首信号：换行 + 全角空格 / `&nbsp;` 缩进。
         *
         * **只认这个组合**，不能见换行就切 —— HTML 源码里为了可读性折的行（换行后跟的是
         * 普通空格）不是段落边界，浏览器也只把它渲染成一个空格，切了就成了过度分段。
         * 而全角空格与 `&nbsp;` 是模板/作者**有意**打出来的缩进，普通空格不是，
         * 这正是两者能被区分开的依据。
         *
         * 第二支是同一个信号**被 Jsoup 压扁之后**的样子：`@html` 规则取的是 outerHtml()，
         * pretty-print 把文本里的换行折成了一个空格，`\n　　段2` 到这里只剩 ` 　　段2`。
         * 不认它的话，最常见的正文规则 `id.content@html` 会把整章挤成一段、段间夹着缩进空隙。
         * 这一支要求**至少两个**缩进字符：正文里空格后偶尔跟一个全角空格不算分段。
         * （不去关掉 pretty-print：Legado 的 @html 也是 pretty 的，书源里接在后面的 `##替换##`
         * 是照着那个格式写的。）
         */
        val INDENT_BREAK = Regex("\\n[ \\t]*[　\\u00A0]+|[ \\t]+[　\\u00A0]{2,}")
    }
}

/**
 * 这张图是不是表情（WordPress 的 wp-smiley、Twemoji、GitHub、Discourse 的 emoji 图）：网页上靠 CSS 缩成一个字高，
 * 我们不读 CSS，当插图就会被放大。正文解析（[HtmlToElements]）把它换回文字。
 */
fun isEmojiImage(img: Element): Boolean =
    EMOJI_CLASS.containsMatchIn(img.className()) || EMOJI_SRC.containsMatchIn(img.attr("src"))

/** 表情图的 class：WordPress 的 wp-smiley，Twemoji / Discourse 的 emoji，emojione 之类 */
private val EMOJI_CLASS = Regex("(?i)smiley|emoji|emoticon")

/** 表情图库的地址：WordPress（s.w.org/images/core/emoji/）、Twemoji、GitHub、Discourse 都带 emoji 一段路径 */
private val EMOJI_SRC = Regex("(?i)/emoji/|twemoji|emojione|joypixels")
