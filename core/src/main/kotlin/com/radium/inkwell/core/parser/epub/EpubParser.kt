package com.radium.inkwell.core.parser.epub

import com.radium.inkwell.core.model.BookHandle
import com.radium.inkwell.core.model.BookMetadata
import com.radium.inkwell.core.model.BookParseException
import com.radium.inkwell.core.model.BookParser
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ChapterRef
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.FootnoteBody
import com.radium.inkwell.core.model.ImageBlob
import com.radium.inkwell.core.model.ImageReadFailure
import com.radium.inkwell.core.model.LinkTarget
import com.radium.inkwell.core.model.TocEntry
import com.radium.inkwell.core.parser.html.FootnoteCandidate
import com.radium.inkwell.core.parser.html.HtmlToElements
import com.radium.inkwell.core.parser.html.hasBlockDisplay
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.ZipFile
import java.util.Base64

/**
 * 自研 EPUB 解析：zip + container.xml + OPF + nav.xhtml/NCX。
 * 章节 = spine item，逻辑目录单独解析（支持锚点与嵌套）。
 */
class EpubParser : BookParser {

    override val extensions = setOf("epub")

    override fun sniff(file: File): Boolean {
        if (!file.isFile || file.length() < 4) return false
        val magic = ByteArray(4)
        file.inputStream().use { it.read(magic) }
        // zip magic "PK\x03\x04"
        if (!(magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte())) return false
        return file.extension.equals("epub", ignoreCase = true) ||
            runCatching {
                ZipFile(file).use { it.getEntry("META-INF/container.xml") != null }
            }.getOrDefault(false)
    }

    override fun open(file: File): BookHandle = open(file, validateSpine = false)

    override fun openForReplacement(file: File): BookHandle = open(file, validateSpine = true)

    private fun open(file: File, validateSpine: Boolean): BookHandle {
        val zip = try {
            ZipFile(file)
        } catch (e: Exception) {
            throw BookParseException.Corrupted("无法打开 EPUB: ${file.name}", e, BookParseException.Issue.EPUB_ARCHIVE)
        }
        try {
            val book = EpubBookHandle.create(zip, validateSpine)
            // 封面和分卷页可以为空，只需找到一份有内容的正文，不逐章解压整本书。
            if (validateSpine && book.chapters.none { book.loadChapter(it.index).elements.isNotEmpty() }) {
                throw BookParseException.Corrupted("EPUB 没有可读正文，请检查文件是否完整")
            }
            return book
        } catch (e: BookParseException) {
            zip.close()
            throw e
        } catch (e: Exception) {
            zip.close()
            throw BookParseException.Corrupted("EPUB 解析失败: ${file.name}", e)
        }
    }
}

private class EpubBookHandle(
    private val zip: ZipFile,
    override val metadata: BookMetadata,
    override val chapters: List<ChapterRef>,
    override val toc: List<TocEntry>,
    /** spine index → zip 内规范化路径 */
    private val spinePaths: List<String>,
    private val spineIndexByPath: Map<String, Int>,
    private val entryIndex: Map<String, String>,
) : BookHandle {
    // 集中尾注通常只占一个文件。每章单独一份时也不能随阅读进度无限增长。
    private val crossFileNotesCache = object : LinkedHashMap<String, Map<String, FootnoteBody>>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Map<String, FootnoteBody>>): Boolean = size > 3
    }

    override fun loadChapter(index: Int): ChapterContent {
        val path = spinePaths[index]
        val bytes = readEntry(path) ?: return ChapterContent(emptyList())
        // 内容文件用 html 模式解析（容错非良构 XHTML）
        val doc = Jsoup.parse(bytes.inputStream(), null, "")
        // 插图照收（阅读页显示不显示是阅读设置的事，见 HtmlToElements）。地址是相对本章文件的包内路径，
        // svg 包着的整页插画写在 xlink:href 上
        val dir = path.substringBeforeLast('/', "")
        // 一章里图片、段落和整页背景共用同一组样式，避免反复解压。
        val sheets = stylesheets(doc, dir).toList()
        val layout = EpubStyles(sheets.asSequence().flatMap { STYLE_RULE.findAll(it.css) })
        val body = doc.body()
        val extracted = extractChapterFootnotes(body, layout)
        val converter = HtmlToElements(
            keepImages = true,
            keepBlocks = false,
            resolveImage = { img ->
                val src = img.attr("src").ifBlank { img.attr("xlink:href") }.ifBlank { img.attr("href") }.trim()
                when {
                    src.isEmpty() -> null
                    src.startsWith("data:image/", ignoreCase = true) -> src
                    src.startsWith("data:", ignoreCase = true) -> null
                    else -> resolvePath(dir, src.substringBefore('#').substringBefore('?'))
                }
            },
            keepInlineImages = true,
            blockImages = blockImages(doc, sheets),
            resolveLink = { a -> resolveAnchorTarget(a, index, dir) },
            resolveFootnote = { a -> resolveFootnoteTrigger(a, dir, extracted.bodies) },
            omittedFootnotes = extracted.omittedElements,
            chapterFootnotes = extracted.bodies,
        )
        val content = converter.convertBook(body, trackAnchors = true, layout = layout)
        // 有些简介、分卷页的正文只有占位空格，整页内容画在 body 的背景图里。
        // 只给这种空页补图，普通正文的底纹和插图继续按阅读器自己的版式处理。
        if (content.elements.isNotEmpty()) return content
        val background = pageBackground(doc, dir, sheets) ?: return content
        return content.copy(elements = listOf(ContentElement.Image(background, isPageArtwork = true)))
    }

    /** 跨文件尾注按需解析（key 格式为 `"normalizedPath#anchor"`），避免加载正文时提前解压整本尾注文件。 */
    override fun resolveFootnote(noteId: String): FootnoteBody? {
        val hash = noteId.indexOf('#')
        if (hash <= 0 || hash >= noteId.lastIndex) return null
        val path = noteId.substring(0, hash)
        val anchor = noteId.substring(hash + 1)
        val map = synchronized(crossFileNotesCache) {
            crossFileNotesCache.getOrPut(path.lowercase()) {
                val bytes = readEntry(path) ?: return@getOrPut emptyMap()
                val doc = Jsoup.parse(bytes.inputStream(), null, "")
                val body = doc.body()
                val extracted = extractChapterFootnotes(body, null).bodies.toMutableMap()
                // 若目标锚点是普通段落/列表项（EPUB2 集中尾注页），直接按 id 提取单条。
                body.select("[id]").forEach { el ->
                    val id = el.id()
                    if (id.isNotEmpty() && id !in extracted) {
                        extractFootnoteBody(el)?.let { extracted[id] = it }
                    }
                }
                extracted
            }
        }
        return map[anchor]
    }

    private data class ExtractedFootnotes(
        val bodies: Map<String, FootnoteBody>,
        val omittedElements: Set<Element>,
    )

    private fun extractChapterFootnotes(body: Element, layout: EpubStyles?): ExtractedFootnotes {
        val bodies = linkedMapOf<String, FootnoteBody>()
        val omitted = linkedSetOf<Element>()

        // 1. EPUB 3 标准：<aside epub:type="footnote|rearnote|note"> 或 [role=doc-footnote|doc-endnote]
        body.select("aside, [role=doc-footnote], [role=doc-endnote]").forEach { el ->
            val types = el.attr("epub:type").lowercase().split(WHITESPACE)
            val role = el.attr("role").lowercase()
            val isNote = role == "doc-footnote" || role == "doc-endnote" ||
                types.any { it == "footnote" || it == "rearnote" || it == "note" }
            if (isNote && el.id().isNotEmpty()) {
                extractFootnoteBody(el)?.let {
                    bodies[el.id()] = it
                    omitted.add(el)
                }
            }
        }

        // 2. 多看（Duokan）弹注格式：<ol class="duokan-footnote-content"><li id="...">...</li></ol>
        body.select(".duokan-footnote-content, .duokan-footnote-item").forEach { el ->
            if (el.hasClass("duokan-footnote-content")) {
                el.select("li[id]").forEach { li ->
                    extractFootnoteBody(li)?.let {
                        bodies[li.id()] = it
                        omitted.add(li)
                    }
                }
            } else if (el.id().isNotEmpty()) {
                extractFootnoteBody(el)?.let {
                    bodies[el.id()] = it
                    omitted.add(el)
                }
            }
        }

        // 3. 被同章注标引用且 CSS display:none 隐藏或显式带 footnote/endnote 类名的注释体
        val localNoteRefs = body.select("a[href^=#]").mapNotNull { a ->
            if (!looksLikeFootnoteLink(a)) null else epubFragment(a.attr("href"))
        }.toSet()
        for (id in localNoteRefs) {
            if (id in bodies) continue
            val target = body.getElementById(id) ?: continue
            val hidden = layout?.isHidden(target) == true ||
                target.classNames().any { c -> c.contains("footnote", true) || c.contains("endnote", true) }
            if (hidden) {
                extractFootnoteBody(target)?.let {
                    bodies[id] = it
                    omitted.add(target)
                }
            }
        }
        return ExtractedFootnotes(bodies, omitted)
    }

    private fun extractFootnoteBody(el: Element): FootnoteBody? {
        // 只收一次叶子文字。li 可以包 p，也可以在段落两侧夹裸文本。
        val paragraphs = mutableListOf<String>()
        val text = StringBuilder()
        fun flush() {
            if (text.isEmpty()) return
            val value = text.toString().replace('\u00a0', ' ').trim().replace(WHITESPACE, " ")
            if (value.isNotEmpty()) paragraphs += value
            text.clear()
        }
        el.filter(object : NodeFilter {
            override fun head(node: Node, depth: Int): FilterResult {
                when (node) {
                    is TextNode -> text.append(node.wholeText)
                    is Element -> {
                        if (node.normalName() == "a" && (node.text().trim() in BACKLINK_LABELS ||
                                node.attr("epub:type").contains("backlink", true) ||
                                node.attr("role").equals("doc-backlink", true))
                        ) return FilterResult.SKIP_ENTIRELY
                        if (node.isBlock || node.normalName() == "br") flush()
                    }
                }
                return FilterResult.CONTINUE
            }

            override fun tail(node: Node, depth: Int): FilterResult {
                if (node is Element && node.isBlock) flush()
                return FilterResult.CONTINUE
            }
        })
        flush()
        if (paragraphs.isEmpty()) return null
        return FootnoteBody(paragraphs = paragraphs)
    }

    private fun resolveFootnoteTrigger(
        a: Element,
        dir: String,
        localBodies: Map<String, FootnoteBody>,
    ): FootnoteCandidate? {
        val href = a.attr("href").trim()
        if (href.isEmpty() || EXTERNAL_STYLE.containsMatchIn(href)) return null
        val anchor = epubFragment(href) ?: return null
        // 导航页的数字、图标和上标都是链接，不能因形似注标就优先走弹注。
        if (isNavigationLink(a)) return null
        if (href.startsWith("#")) {
            if (anchor in localBodies) {
                // 同章注释体已从正文移除，没有可供跳转的原文位置。
                return FootnoteCandidate(anchor)
            }
            return null
        }
        val targetPath = resolvePath(dir, href.substringBefore('#').substringBefore('?'))
        if (targetPath.lowercase() !in entryIndex) return null
        val fallback = spineIndexByPath[targetPath.lowercase()]?.let { LinkTarget.Internal(it, anchor) }
        // 在阅读顺序内，普通数字也可能是章节或页码，仅凭数字推断时再核对目标名。
        // 不在 spine 的独立尾注文件没有正文可跳，仍允许按需解压读取。
        if (!looksLikeFootnoteLink(a, targetPath.takeIf { fallback != null }, anchor)) return null
        return FootnoteCandidate("$targetPath#$anchor", fallbackTarget = fallback)
    }

    private fun isNavigationLink(a: Element): Boolean = generateSequence(a) { it.parent() }.any { node ->
        node.normalName() == "nav" ||
            node.attr("role").lowercase() in NAV_ROLES ||
            (node.hasAttr("epub:type") && node.attr("epub:type").lowercase().split(WHITESPACE).any { it in NAV_TYPES })
    }

    private fun isExplicitFootnoteLink(a: Element): Boolean {
        val types = a.attr("epub:type").lowercase().split(WHITESPACE)
        if ("noteref" in types) return true
        if (a.attr("role").equals("doc-noteref", true)) return true
        return a.classNames().any {
            it.equals("duokan-footnote", true) || it.contains("noteref", true) || it.contains("footnote", true)
        }
    }

    private fun looksLikeFootnoteLink(a: Element, spineTarget: String? = null, anchor: String = ""): Boolean {
        if (isExplicitFootnoteLink(a)) return true
        val text = a.text().trim()
        val hasOnlyIcon = text.isEmpty() && a.selectFirst("img") != null
        val inSup = a.parent()?.normalName() == "sup" || a.selectFirst("sup") != null
        if (hasOnlyIcon || (inSup && text.length <= 8)) return true
        if (text.length !in 1..6 || !FOOTNOTE_MARKER.matches(text)) return false
        return spineTarget == null || !text.all { it.isDigit() } ||
            NOTE_TARGET.containsMatchIn(anchor) || NOTE_TARGET.containsMatchIn(spineTarget.substringAfterLast('/'))
    }

    private fun resolveAnchorTarget(a: Element, chapterIndex: Int, dir: String): LinkTarget? {
        val href = a.attr("href").trim()
        if (href.isEmpty() || href.startsWith("javascript:", true)) return null
        if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
            return LinkTarget.External(href)
        }
        if (EXTERNAL_STYLE.containsMatchIn(href)) return null
        if (href.startsWith("#")) {
            val anchor = epubFragment(href) ?: return null
            return LinkTarget.Internal(chapterIndex, anchor)
        }
        val path = resolvePath(dir, href.substringBefore('#').substringBefore('?'))
        val targetIdx = spineIndexByPath[path.lowercase()] ?: return null
        return LinkTarget.Internal(targetIdx, epubFragment(href))
    }

    /** 只读包内样式的块级图片声明，避免与图注同段的大图被压成字高。 */
    private fun blockImages(doc: Document, sheets: List<Stylesheet>): Set<Element> {
        if (doc.getElementsByTag("img").isEmpty()) return emptySet()
        return buildSet {
            for (sheet in sheets) {
                for (rule in STYLE_RULE.findAll(sheet.css)) {
                    if (!hasBlockDisplay(rule.groupValues[2])) continue
                    rule.groupValues[1].split(',').forEach { raw ->
                        val selector = raw.trim()
                        // 只识别常见的标签、类、ID 及组合选择器，不计算整套 CSS 层叠。
                        if (IMAGE_SELECTOR.matches(selector)) {
                            runCatching { doc.select(selector) }.getOrNull()?.forEach { element ->
                                if (element.normalName() == "img") add(element)
                            }
                        }
                    }
                }
            }
        }
    }

    private data class Stylesheet(val directory: String, val css: String)

    private fun stylesheets(doc: Document, dir: String): Sequence<Stylesheet> = sequence {
        // 正文也需要读取书内样式表。限制每章解压量，超大样式无需为了重排加载到内存。
        var remaining = MAX_CSS_BYTES
        for (style in doc.select("style, link[href]")) {
            if (style.normalName() == "style") {
                val css = style.data()
                if (css.length > remaining) continue
                remaining -= css.length
                yield(Stylesheet(dir, withoutCssComments(css)))
            } else if (style.attr("rel").equals("stylesheet", ignoreCase = true)) {
                val href = style.attr("href").trim().substringBefore('#').substringBefore('?')
                if (href.isEmpty() || EXTERNAL_STYLE.containsMatchIn(href)) continue
                val path = resolvePath(dir, href)
                val name = entryIndex[path.lowercase()] ?: continue
                val entry = zip.getEntry(name) ?: continue
                if (entry.size !in 1..remaining) continue
                val bytes = ByteArray(entry.size.toInt())
                remaining -= bytes.size
                try {
                    DataInputStream(zip.getInputStream(entry)).use { it.readFully(bytes) }
                } catch (_: IOException) {
                    // 样式表损坏仍应允许打开正文。
                    continue
                }
                yield(Stylesheet(path.substringBeforeLast('/', ""), withoutCssComments(bytes.decodeToString())))
            }
        }
    }

    /** 遇到未闭合注释直接忽略尾部，避免反复从每一个起始符搜索到文件末。 */
    private fun withoutCssComments(css: String): String {
        var start = css.indexOf("/*")
        if (start < 0) return css
        return buildString {
            var offset = 0
            while (start >= 0) {
                append(css, offset, start)
                val end = css.indexOf("*/", start + 2)
                if (end < 0) return@buildString
                offset = end + 2
                start = css.indexOf("/*", offset)
            }
            append(css, offset, css.length)
        }
    }

    private data class Background(val directory: String, val value: String, val specificity: Int, val important: Boolean)

    private fun pageBackground(doc: Document, dir: String, sheets: List<Stylesheet>): String? {
        val body = doc.body()
        var winner: Background? = null
        fun consider(style: String, directory: String, specificity: Int) {
            for (declaration in BACKGROUND_STYLE.findAll(style)) {
                val value = declaration.groupValues[1].trim()
                val candidate = Background(directory, value, specificity, CSS_IMPORTANT.containsMatchIn(value))
                val previous = winner
                if (previous == null || compareValuesBy(candidate, previous, Background::important, Background::specificity) >= 0) {
                    winner = candidate
                }
            }
        }

        for (sheet in sheets) {
            for (rule in STYLE_RULE.findAll(sheet.css)) {
                // 支持 body 及直接匹配它的类、ID。相同优先级时后写的背景覆盖前面的。
                val specificity = rule.groupValues[1].split(',').asSequence().map(String::trim)
                    .filter { it.isNotEmpty() && PAGE_SELECTOR.matches(it) && body.`is`(it) }
                    .maxOfOrNull { selector ->
                        selector.count { it == '#' } * 100 + selector.count { it == '.' } * 10 +
                            if (selector.startsWith("body", ignoreCase = true)) 1 else 0
                    } ?: continue
                consider(rule.groupValues[2], sheet.directory, specificity)
            }
        }
        consider(body.attr("style"), dir, INLINE_SPECIFICITY)
        val background = winner ?: return null
        val href = CSS_URL.find(background.value)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }
            ?.trim()?.substringBefore('#')?.substringBefore('?') ?: return null
        if (EXTERNAL_STYLE.containsMatchIn(href)) return null
        val path = resolvePath(background.directory, href)
        return path.takeIf { guessMime(it) != null && it.lowercase() in entryIndex }
    }

    override fun loadResource(resourceId: String): ImageBlob? {
        if (resourceId.startsWith("data:", ignoreCase = true)) return decodeImageDataUri(resourceId)
        val bytes = readEntry(resourceId) ?: return null
        return ImageBlob(bytes, guessMime(resourceId))
    }

    override fun close() = zip.close()

    override fun <T> readResource(
        resourceId: String, onFailure: (ImageReadFailure) -> Unit, read: (InputStream) -> T,
    ): T? {
        if (resourceId.startsWith("data:", ignoreCase = true)) return super.readResource(resourceId, onFailure, read)
        val real = entryIndex[resourceId.lowercase()] ?: return null
        val entry = zip.getEntry(real) ?: return null
        return zip.getInputStream(entry).use(read)
    }

    private fun readEntry(path: String): ByteArray? {
        val real = entryIndex[path.lowercase()] ?: return null
        val entry = zip.getEntry(real) ?: return null
        return zip.getInputStream(entry).use { it.readBytes() }
    }

    companion object {
        private const val MAX_CSS_BYTES = 1024 * 1024
        private val EXTERNAL_STYLE = Regex("(?i)^(?:[a-z][a-z0-9+.-]*:|//)")
        private val STYLE_RULE = Regex("(?<![^{};])([^{};]+)\\{([^{}]*)\\}")
        private val IMAGE_SELECTOR = Regex("[\\p{L}\\p{N}_#.*>+~\\s-]+")
        private val PAGE_SELECTOR = Regex("""(?:body)?(?:[.#][\p{L}\p{N}_-]+)*""", RegexOption.IGNORE_CASE)
        private val BACKGROUND_STYLE = Regex("""(?:^|;)\s*background(?:-image)?\s*:\s*([^;{}]+)""", RegexOption.IGNORE_CASE)
        private val CSS_IMPORTANT = Regex("""!\s*important\s*$""", RegexOption.IGNORE_CASE)
        private val CSS_URL = Regex("""\burl\(\s*(?:"([^"]+)"|'([^']+)'|([^"')]+))\s*\)""", RegexOption.IGNORE_CASE)
        private const val INLINE_SPECIFICITY = 1_000
        private val WHITESPACE = Regex("\\s+")
        private val NAV_TYPES = setOf("toc", "page-list", "landmarks", "pagebreak")
        private val NAV_ROLES = setOf("doc-toc", "doc-pagelist", "doc-pagebreak")
        private val NOTE_TARGET = Regex("""(?:^|[-_.])(?:n|fn|notes?|footnotes?|endnotes?|rearnotes?)(?=$|[-_.\d])""", RegexOption.IGNORE_CASE)
        private val FOOTNOTE_MARKER = Regex("""^(?:\[\d{1,3}]|\(\d{1,3}\)|（\d{1,3}）|【\d{1,3}】|[①-⑳㉑-㉟]|[*†‡]+|注\d{0,3}|\d{1,3})$""")
        private val BACKLINK_LABELS = setOf("↩", "↩︎", "↑", "⇑", "返回", "[返回]", "【返回】", "back", "[back]")

        fun create(zip: ZipFile, validateSpine: Boolean): EpubBookHandle {
            // 大小写不敏感的 entry 索引（真实 EPUB 常见 href 大小写不匹配）
            val entryIndex = buildMap {
                zip.entries().asSequence().forEach { put(it.name.lowercase(), it.name) }
            }

            fun read(path: String): ByteArray? {
                val real = entryIndex[path.lowercase()] ?: return null
                return zip.getInputStream(zip.getEntry(real)).use { it.readBytes() }
            }

            fun readXml(path: String): Document? = read(path)?.let {
                Jsoup.parse(it.inputStream(), null, "", Parser.xmlParser())
            }

            // DRM 检测。encryption.xml 里登记的不全是 DRM：IDPF / Adobe 的**字体混淆**也写在这里 ——
            // 那只是把嵌入字体按书的标识符异或一遍、防字体被原样抠走，正文仍是明文。出版社的书、
            // Sigil「混淆字体」导出的书都带它，从前一律当成 DRM 拒之门外。我们本来就不用书里的字体，
            // 这类条目直接忽略；剩下的（含没写算法的）才当真加密。
            read("META-INF/encryption.xml")?.let { enc ->
                val doc = Jsoup.parse(String(enc, Charsets.UTF_8), "", Parser.xmlParser())
                val encrypted = doc.select("EncryptedData, enc|EncryptedData").filterNot { data ->
                    val algorithm = data.selectFirst("EncryptionMethod, enc|EncryptionMethod")
                        ?.attr("Algorithm")?.trim()
                    algorithm in FONT_OBFUSCATION
                }
                if (encrypted.isNotEmpty()) {
                    throw BookParseException.DrmProtected("该 EPUB 受 DRM 保护，无法打开")
                }
            }

            // container.xml → OPF 路径
            val container = readXml("META-INF/container.xml")
                ?: throw BookParseException.Corrupted(
                    "缺少 META-INF/container.xml", issue = BookParseException.Issue.EPUB_CONTAINER,
                )
            // 部分打包器写出 ./、前导斜杠或 %20。先认 ZIP 中的原名，避免把字面量 %xx 解错。
            // 支持带 XML 命名空间前缀和多份 rendition 的容器，只在声明的路径中查找。
            val opfPath = container.select("*|rootfile").asSequence()
                .map { it.attr("full-path").trim() }.filter { it.isNotEmpty() }
                .flatMap { sequenceOf(it, resolvePath("", it)) }
                .firstOrNull { it.lowercase() in entryIndex }
                ?: throw BookParseException.Corrupted("缺少 OPF", issue = BookParseException.Issue.EPUB_PACKAGE)
            val opfDir = opfPath.substringBeforeLast('/', "")
            val opf = readXml(opfPath)
                ?: throw BookParseException.Corrupted("缺少 OPF", issue = BookParseException.Issue.EPUB_PACKAGE)

            // metadata
            val title = opf.select("metadata > dc|title, dc|title").firstOrNull()?.text()?.trim()
                ?.ifBlank { null } ?: "未命名"
            val author = opf.select("metadata > dc|creator, dc|creator").firstOrNull()?.text()?.trim()
            val language = opf.select("dc|language").firstOrNull()?.text()?.trim()
            val description = opf.select("dc|description").firstOrNull()?.text()?.trim()
            val identifier = opf.select("dc|identifier").firstOrNull()?.text()?.trim()

            // manifest: id → (href, media-type, properties)
            data class Item(val href: String, val mediaType: String, val properties: String)
            val manifest = opf.select("*|manifest > *|item").associate { el ->
                el.attr("id") to Item(el.attr("href"), el.attr("media-type"), el.attr("properties"))
            }

            fun itemPath(item: Item): String = resolvePath(opfDir, item.href)

            // spine
            val spineIds = opf.select("*|spine > *|itemref").map { it.attr("idref") }
            val spinePaths = spineIds.mapNotNull { id -> manifest[id]?.let { itemPath(it) } }
            if (spinePaths.isEmpty()) throw BookParseException.Corrupted(
                "EPUB spine 为空", issue = BookParseException.Issue.EPUB_SPINE,
            )
            if (validateSpine) {
                // 旧书阅读容忍缺章，但新文件缺章时不能删掉原副本。只看 ZIP 目录，沿用大小写容错。
                val complete = spineIds.size == spinePaths.size && spinePaths.all { path ->
                    val entry = entryIndex[path.lowercase()]?.let(zip::getEntry)
                    entry != null && !entry.isDirectory && entry.size != 0L
                }
                if (!complete) throw BookParseException.Corrupted("EPUB 正文文件缺失，请检查文件是否完整")
            }

            // 封面：EPUB3 properties → EPUB2 meta → 猜测
            val coverItem = manifest.values.firstOrNull { it.properties.contains("cover-image") }
                ?: opf.select("metadata > meta[name=cover]").firstOrNull()?.attr("content")
                    ?.let { manifest[it] }
                ?: manifest.entries.firstOrNull { (id, item) ->
                    item.mediaType.startsWith("image/") &&
                        (id.contains("cover", true) || item.href.contains("cover", true))
                }?.value
            val cover = coverItem?.let { item ->
                read(itemPath(item))?.let { ImageBlob(it, item.mediaType.ifBlank { null }) }
            }

            // 目录：EPUB3 nav 优先，回退 NCX
            val spineIndexByPath = spinePaths.withIndex().associate { (i, p) -> p.lowercase() to i }
            val navItem = manifest.values.firstOrNull { it.properties.split(' ').contains("nav") }
            val navToc = navItem?.let { parseNav(read(itemPath(it)), itemPath(it), spineIndexByPath) }.orEmpty()
            val toc: List<TocEntry> = navToc.ifEmpty {
                val ncxId = opf.select("*|spine").attr("toc").ifBlank { null }
                val ncxItem = ncxId?.let { manifest[it] }
                    ?: manifest.values.firstOrNull { it.mediaType == "application/x-dtbncx+xml" }
                ncxItem?.let { parseNcx(readXml(itemPath(it)), itemPath(it), spineIndexByPath) }
                    ?: emptyList()
            }

            // 章节标题：TOC 覆盖到的用 TOC 标题，未覆盖的沿用最近一条。
            // 先认不带锚点的条目（整份文件就是这一章）；一份文件只被带锚点的条目指到时
            // （calibre / Sigil 常见的 `part0003.html#ch3`），取其中第一条 —— 只认前者的话，
            // 这类书每一章都落到「沿用最近一条」，从书名一路沿用下去，目录满屏都是书名。
            val titles = arrayOfNulls<String>(spinePaths.size)
            toc.forEach { e -> if (titles[e.chapterIndex] == null && e.anchor == null) titles[e.chapterIndex] = e.title }
            toc.forEach { e -> if (titles[e.chapterIndex] == null) titles[e.chapterIndex] = e.title }
            var lastTitle = title
            val chapters = spinePaths.mapIndexed { i, _ ->
                val t = titles[i] ?: lastTitle
                lastTitle = t
                ChapterRef(i, t)
            }

            return EpubBookHandle(
                zip = zip,
                metadata = BookMetadata(title, author, description, language, identifier, cover),
                chapters = chapters,
                toc = toc.ifEmpty { chapters.map { TocEntry(it.title, it.index) } },
                spinePaths = spinePaths,
                spineIndexByPath = spineIndexByPath,
                entryIndex = entryIndex,
            )
        }

        /** 字体混淆算法（IDPF 2008、Adobe）：只作用于嵌入字体，不是内容加密 */
        private val FONT_OBFUSCATION = setOf(
            "http://www.idpf.org/2008/embedding",
            "http://ns.adobe.com/pdf/enc#RC",
        )

        private fun parseNav(
            bytes: ByteArray?,
            navPath: String,
            spineIndexByPath: Map<String, Int>,
        ): List<TocEntry> {
            bytes ?: return emptyList()
            val doc = Jsoup.parse(String(bytes, Charsets.UTF_8))
            val nav = pickTocNav(doc) ?: return emptyList()
            val navDir = navPath.substringBeforeLast('/', "")
            val out = mutableListOf<TocEntry>()

            fun walk(ol: Element, level: Int) {
                ol.children().filter { it.tagName() == "li" }.forEach { li ->
                    val a = li.selectFirst("> a")
                    if (a != null) {
                        val href = a.attr("href")
                        val path = resolvePath(navDir, href.substringBefore('#').substringBefore('?'))
                        val anchor = epubFragment(href)
                        spineIndexByPath[path.lowercase()]?.let { idx ->
                            out += TocEntry(a.text().trim(), idx, anchor, level)
                        }
                    }
                    li.selectFirst("> ol")?.let { walk(it, level + 1) }
                }
            }
            nav.selectFirst("ol")?.let { walk(it, 0) }
            return out
        }

        /**
         * 导航文档里挑目录那个 `<nav>`，按优先级而不是文档顺序：`epub:type` 含 toc → `id="toc"` →
         * 第一个不是 landmarks / page-list 的 nav。
         *
         * 从前一条并集选择器取 first：Jsoup 的并集按**文档顺序**返回，排在前面的 landmarks（「封面」
         * 「正文开始」两三项）或 page-list（页码表）就顶替了真目录 —— 整本书的目录只剩两三条，或成了一串页码。
         */
        private fun pickTocNav(doc: Document): Element? {
            val navs = doc.select("nav")
            fun types(nav: Element) = nav.attr("epub:type").split(Regex("\\s+")).filter { it.isNotBlank() }
            return navs.firstOrNull { "toc" in types(it) }
                ?: navs.firstOrNull { it.id() == "toc" }
                ?: navs.firstOrNull { nav -> types(nav).none { it == "landmarks" || it == "page-list" } }
        }

        private fun parseNcx(
            doc: Document?,
            ncxPath: String,
            spineIndexByPath: Map<String, Int>,
        ): List<TocEntry> {
            doc ?: return emptyList()
            val ncxDir = ncxPath.substringBeforeLast('/', "")
            val out = mutableListOf<TocEntry>()

            fun walk(navPoint: Element, level: Int) {
                val label = navPoint.select("> navLabel > text").firstOrNull()?.text()?.trim() ?: ""
                val src = navPoint.select("> content").firstOrNull()?.attr("src") ?: ""
                if (label.isNotEmpty() && src.isNotEmpty()) {
                    val path = resolvePath(ncxDir, src.substringBefore('#').substringBefore('?'))
                    val anchor = epubFragment(src)
                    spineIndexByPath[path.lowercase()]?.let { idx ->
                        out += TocEntry(label, idx, anchor, level)
                    }
                }
                navPoint.children().filter { it.tagName() == "navPoint" }.forEach { walk(it, level + 1) }
            }
            doc.select("navMap > navPoint").forEach { walk(it, 0) }
            return out
        }
    }
}

/** 以 baseDir 为基准解析相对路径，处理 ../ 与 URL 编码 */
private fun epubFragment(href: String): String? =
    href.substringAfter('#', "").takeIf(String::isNotBlank)?.let { value ->
        runCatching { URLDecoder.decode(value.replace("+", "%2B"), "UTF-8") }.getOrDefault(value)
    }

internal fun resolvePath(baseDir: String, href: String): String {
    // href 是 URI 引用：`+` 是字面的加号，空格写作 %20。URLDecoder 按表单编码解，会把 `+` 解成空格 ——
    // 文件名带 `+` 的章节（`chapter+1.xhtml`）就找不到了。先把 `+` 护住再解
    val decoded = runCatching { URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") }.getOrDefault(href)
    val parts = ArrayDeque<String>()
    if (baseDir.isNotEmpty() && !decoded.startsWith("/")) {
        baseDir.split('/').filter { it.isNotEmpty() }.forEach { parts.addLast(it) }
    }
    decoded.trimStart('/').split('/').forEach { seg ->
        when (seg) {
            "", "." -> {}
            ".." -> parts.removeLastOrNull()
            else -> parts.addLast(seg)
        }
    }
    return parts.joinToString("/")
}

internal fun guessMime(path: String): String? = when (path.substringAfterLast('.').lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "gif" -> "image/gif"
    "webp" -> "image/webp"
    "svg" -> "image/svg+xml"
    else -> null
}


/** 包内 data URI 图片不走网络。限制编码长度，避免异常书籍造成大块内存分配。 */
internal fun decodeImageDataUri(uri: String): ImageBlob? = runCatching {
    if (uri.length > 16 * 1024 * 1024) return null
    val comma = uri.indexOf(',')
    if (comma < 0) return null
    val header = uri.substring(5, comma)
    val mime = header.substringBefore(';').lowercase()
    if (!mime.startsWith("image/")) return null
    val payload = uri.substring(comma + 1)
    val bytes = if (header.split(';').any { it.equals("base64", true) }) {
        Base64.getDecoder().decode(payload.filterNot { it.isWhitespace() })
    } else {
        // URI 数据中的 + 是字面加号；按字节解码，不能把二进制图片转成 UTF-8 字符串。
        val out = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < payload.length) {
            if (payload[i] == '%') {
                out.write(payload.substring(i + 1, i + 3).toInt(16)); i += 3
            } else {
                require(payload[i].code <= 127)
                out.write(payload[i].code); i++
            }
        }
        out.toByteArray()
    }
    bytes.takeIf { it.isNotEmpty() }?.let { ImageBlob(it, mime) }
}.getOrNull()
