package com.radium.inkwell.core.parser.mobi

import com.radium.inkwell.core.model.BookHandle
import com.radium.inkwell.core.model.BookMetadata
import com.radium.inkwell.core.model.BookParseException
import com.radium.inkwell.core.model.BookParser
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ChapterRef
import com.radium.inkwell.core.model.ImageBlob
import com.radium.inkwell.core.model.ImageReadFailure
import com.radium.inkwell.core.model.LinkTarget
import com.radium.inkwell.core.model.TocEntry
import com.radium.inkwell.core.parser.html.HtmlToElements
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.io.File

/**
 * 自研 MOBI/AZW3 解析：PDB 容器 + PalmDOC 解压 + MOBI7 filepos 切章 / KF8 skeleton 重组。
 * HUFF/CDIC 压缩与 DRM 明确报错；FONT/RESC/SRCS 等资源记录跳过。
 */
class MobiParser : BookParser {

    override val extensions = setOf("mobi", "azw", "azw3")

    override fun sniff(file: File): Boolean {
        if (!file.isFile || file.length() < 78) return false
        val head = ByteArray(68)
        file.inputStream().use { it.read(head) }
        // PDB type "BOOK" + creator "MOBI"
        return head.hasMagic(60, "BOOKMOBI")
    }

    override fun open(file: File): BookHandle {
        val pdb = try {
            PdbFile.open(file)
        } catch (e: BookParseException) {
            throw e
        } catch (e: Exception) {
            throw BookParseException.Corrupted("无法打开 MOBI: ${file.name}", e)
        }
        try {
            return MobiBookHandle.create(pdb)
        } catch (e: BookParseException) {
            pdb.close()
            throw e
        } catch (e: Exception) {
            pdb.close()
            throw BookParseException.Corrupted("MOBI 解析失败: ${file.name}", e)
        }
    }
}

/**
 * 混合书的 kindle:embed 从 MOBI7 共享资源区开始编号，再接 KF8 自有资源区。
 * 两段之间的 BOUNDARY、KF8 头和正文不占号，资源区内部的字体等非图片记录照常占号。
 * 独立 KF8 和 MOBI7 只有一段。
 */
private class MobiResources(
    private val base: Long,
    private val sharedBase: Long = 0,
    private val sharedCount: Long = 0,
) {
    fun record(offset: Long): Long =
        if (offset < sharedCount) sharedBase + offset else base + (offset - sharedCount)
}

private fun MobiHeader.resourceStart(): Long =
    if (firstImageIndex == NULL_INDEX || firstImageIndex == 0L) textRecordCount + 1L else firstImageIndex

private class MobiBookHandle(
    private val pdb: PdbFile,
    override val metadata: BookMetadata,
    override val chapters: List<ChapterRef>,
    override val toc: List<TocEntry>,
    /** 每个物理章节的 html 串（已解码） */
    private val chapterHtml: List<String>,
    private val resources: MobiResources,
    /** MOBI7 各物理章节在原始字节流中的起始偏移，用于解析正文内 `<a filepos="N">` 目录跳转。 */
    private val mobi7ChapterStarts: List<Int> = emptyList(),
) : BookHandle {

    override fun loadChapter(index: Int): ChapterContent {
        val html = chapterHtml.getOrNull(index) ?: return ChapterContent(emptyList())
        val doc = Jsoup.parse(html)
        // 插图照收（阅读页显示不显示是阅读设置的事，见 HtmlToElements）
        val converter = HtmlToElements(
            keepImages = true,
            keepBlocks = false,
            resolveImage = ::resolveImage,
            resolveLink = { a -> resolveMobiLink(a, index) },
        )
        return converter.convertBook(doc.body(), trackAnchors = true)
    }

    private fun resolveMobiLink(a: Element, chapterIndex: Int): LinkTarget? {
        val filepos = a.attr("filepos").trim().toIntOrNull()
        if (filepos != null && mobi7ChapterStarts.isNotEmpty()) {
            val pos = mobi7ChapterStarts.binarySearch(filepos)
            val idx = if (pos >= 0) pos else (-pos - 2).coerceIn(0, mobi7ChapterStarts.lastIndex)
            return LinkTarget.Internal(idx)
        }
        val href = a.attr("href").trim()
        if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
            return LinkTarget.External(href)
        }
        if (href.startsWith("#")) {
            val anchor = href.substring(1).takeIf(String::isNotBlank) ?: return null
            return LinkTarget.Internal(chapterIndex, anchor)
        }
        return null
    }

    /** img 的 recindex（MOBI7）或 kindle:embed 地址（KF8）→ `rec:<PDB 记录号>`，[loadResource] 认这个 */
    private fun resolveImage(img: Element): String? {
        val recindex = img.attr("recindex").trim().toIntOrNull()?.takeIf { it > 0 }
        val n = recindex?.toLong() ?: run {
            val src = img.attr("src").ifBlank { img.attr("xlink:href") }.ifBlank { img.attr("href") }.trim()
            if (!src.startsWith("kindle:embed:", ignoreCase = true)) return null
            val token = src.drop("kindle:embed:".length).takeWhile { it.isLetterOrDigit() }
            mobiBase32(token)?.takeIf { it > 0 } ?: return null
        }
        return "rec:${resources.record(n - 1)}"
    }

    override fun loadResource(resourceId: String): ImageBlob? = loadResource(resourceId) {}

    override fun loadResource(resourceId: String, onFailure: (ImageReadFailure) -> Unit): ImageBlob? {
        val bytes = resourceId.removePrefix("rec:").toIntOrNull()?.let(pdb::record)
        val image = bytes?.let(::imageFromRecord)
        if (image == null) {
            onFailure(when {
                bytes == null -> ImageReadFailure.RECORD_OUT_OF_RANGE
                bytes.isEmpty() -> ImageReadFailure.EMPTY_RECORD
                else -> ImageReadFailure.UNRECOGNIZED_RECORD
            })
        }
        return image
    }

    override fun close() = pdb.close()

    companion object {
        fun create(pdb: PdbFile): MobiBookHandle {
            if (pdb.type != "BOOK" || pdb.creator != "MOBI") {
                throw BookParseException.Corrupted("不是 MOBI/AZW3 文件（PDB type=${pdb.type}/${pdb.creator}）")
            }
            val record0 = pdb.record(0) ?: throw BookParseException.Corrupted("MOBI record0 缺失")
            val h6 = MobiHeader(record0) // encryption != 0 时此处抛 DrmProtected

            // KF8 判定：纯 AZW3（version >= 8）/ combo（EXTH 121 boundary）/ 纯 MOBI7
            var boundary = 0
            var kf8: MobiHeader? = null
            if (h6.fileVersion >= 8 && h6.skeletonIndex != NULL_INDEX) {
                kf8 = h6
            } else {
                val index = h6.kf8BoundaryIndex?.toInt()
                if (index != null && index in 1 until pdb.numRecords) {
                    // EXTH 121 通常指向 KF8 头，兼容直接指向前一条 BOUNDARY 标记的书。
                    boundary = if (pdb.isBoundary(index)) index + 1 else index
                    kf8 = runCatching {
                        pdb.record(boundary)?.takeIf { it.hasMagic(16, "MOBI") }
                            ?.let(::MobiHeader)?.takeIf { it.fileVersion >= 8 }
                    }.getOrNull()
                }
            }

            // 元数据统一取第一个 record0 的 EXTH（combo 文件两份 EXTH 内容一致）
            val title = h6.updatedTitle ?: h6.fullName ?: pdb.name.ifBlank { "未命名" }
            val language = h6.exthString(524)

            return if (kf8 != null) {
                createKf8(pdb, h6, kf8, boundary, title, language)
            } else {
                createMobi7(pdb, h6, title, language)
            }
        }

        // ---- KF8 路径 ----

        private fun createKf8(
            pdb: PdbFile,
            h6: MobiHeader,
            h8: MobiHeader,
            boundary: Int,
            title: String,
            language: String?,
        ): MobiBookHandle {
            val record: (Int) -> ByteArray? = { i -> pdb.record(boundary + i) }
            val rawMl = MobiText.extract(h8, record)
            val result = Kf8Reader(h8, record).read(rawMl, title)

            val kf8Base = boundary + h8.resourceStart()
            val resources = if (boundary == 0) MobiResources(kf8Base) else {
                val sharedBase = h6.resourceStart()
                val end = if (pdb.isBoundary(boundary - 1)) boundary - 1 else boundary
                MobiResources(kf8Base, sharedBase, (end - sharedBase).coerceAtLeast(0))
            }

            val chapters = result.chapterTitles.mapIndexed { i, t -> ChapterRef(i, t) }
            val toc = result.toc.ifEmpty { chapters.map { TocEntry(it.title, it.index) } }
            val cover = findCover(pdb, h6, resources)
            val metadata = BookMetadata(title, h6.author, h6.description, language, h6.isbn, cover)
            return MobiBookHandle(pdb, metadata, chapters, toc, result.chapterHtml, resources)
        }

        // ---- MOBI7 路径 ----

        private fun createMobi7(
            pdb: PdbFile,
            h6: MobiHeader,
            title: String,
            language: String?,
        ): MobiBookHandle {
            val text = MobiText.extract(h6) { i -> pdb.record(i) }
            // 用 Latin-1 视图做位置计算：字符下标 == 字节偏移（filepos 是解码前字节偏移）
            val latin = String(text, Charsets.ISO_8859_1)

            // 目录来源优先级：NCX INDX → guide 内联 TOC 的 filepos 锚点 → <mbp:pagebreak/> → 整书一章
            var tocPairs = readMobi7Ncx(pdb, h6, text.size)
            if (tocPairs.isEmpty()) tocPairs = readInlineToc(latin)
            val boundaries = sortedSetOf(0)
            tocPairs.forEach { boundaries += it.pos }
            if (tocPairs.isEmpty()) {
                PAGEBREAK.findAll(latin).forEach { boundaries += it.range.first }
            }
            var starts = boundaries.filter { it in 0 until text.size }.sorted()
            // 前导切片只有 head/guide 没有可见内容时丢弃（TOC 第一项才是正文开头）
            if (starts.size > 1 && starts[0] == 0) {
                val lead = latin.substring(0, starts[1])
                val visible = lead.replace(TAG, "").isNotBlank() ||
                    lead.contains("<img", ignoreCase = true)
                if (!visible) starts = starts.drop(1)
            }

            // 切片在字节层面做，再逐章解码
            val chapterHtml = starts.mapIndexed { i, s ->
                val e = if (i + 1 < starts.size) starts[i + 1] else text.size
                String(text, s, e - s, h6.charset).replace("\u0000", "")
            }

            val startIndex = starts.withIndex().associate { (i, s) -> s to i }
            val toc = tocPairs.mapNotNull { t ->
                startIndex[t.pos]?.let { TocEntry(t.label, it, null, t.depth) }
            }

            // 章节标题：TOC 覆盖的用 TOC 标题，否则取 h1-h3，再沿用上一章
            val titles = arrayOfNulls<String>(starts.size)
            toc.forEach { e -> if (titles[e.chapterIndex] == null) titles[e.chapterIndex] = e.title }
            var last = title
            val chapters = chapterHtml.mapIndexed { i, html ->
                val t = titles[i] ?: firstHeading(html) ?: last
                last = t
                ChapterRef(i, t)
            }

            val resources = MobiResources(h6.resourceStart())
            val cover = findCover(pdb, h6, resources)
            val metadata = BookMetadata(title, h6.author, h6.description, language, h6.isbn, cover)
            return MobiBookHandle(
                pdb, metadata, chapters,
                toc.ifEmpty { chapters.map { TocEntry(it.title, it.index) } },
                chapterHtml, resources,
                mobi7ChapterStarts = starts,
            )
        }

        private class TocPos(val pos: Int, val label: String, val depth: Int)

        /** MOBI7 NCX：tag1 = pos（正文字节偏移），tag3 = label(cncx)，tag4 = depth */
        private fun readMobi7Ncx(pdb: PdbFile, h6: MobiHeader, textLen: Int): List<TocPos> {
            if (h6.ncxIndex == NULL_INDEX) return emptyList()
            val ncx = IndxParser.read(h6.ncxIndex.toInt(), { i -> pdb.record(i) }, h6.charset)
                ?: return emptyList()
            return ncx.entries.mapNotNull { e ->
                val pos = e.tags[1]?.firstOrNull()?.toInt() ?: return@mapNotNull null
                val label = ncx.cncxString(e.tags[3]?.firstOrNull())?.trim()?.ifBlank { null }
                    ?: return@mapNotNull null
                if (pos !in 0 until textLen) return@mapNotNull null
                TocPos(pos, label, (e.tags[4]?.firstOrNull() ?: 0L).toInt().coerceAtLeast(0))
            }
        }

        /** guide 的 <reference type="toc" filepos=N> → TOC 页内 <a filepos=N>label</a> 锚点 */
        private fun readInlineToc(latin: String): List<TocPos> {
            val ref = REFERENCE.findAll(latin).firstOrNull { TOC_TYPE.containsMatchIn(it.value) }
                ?: return emptyList()
            val tocPos = FILEPOS.find(ref.value)?.groupValues?.get(1)?.toIntOrNull() ?: return emptyList()
            if (tocPos !in latin.indices) return emptyList()
            // TOC 页范围：到下一个 pagebreak 为止（找不到则给一个安全窗口）
            val end = PAGEBREAK.find(latin, startIndex = tocPos + 1)?.range?.first
                ?: minOf(latin.length, tocPos + 200_000)
            return ANCHOR.findAll(latin.substring(tocPos, end)).mapNotNull { m ->
                val pos = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                val label = m.groupValues[2].replace(TAG, "")
                    .let { org.jsoup.parser.Parser.unescapeEntities(it, false) }
                    .replace(WHITESPACE, " ").trim()
                if (label.isBlank() || pos !in latin.indices) null else TocPos(pos, label, 0)
            }.toList()
        }

        private fun firstHeading(html: String): String? =
            HEADING.find(html)?.groupValues?.get(1)
                ?.replace(TAG, "")
                ?.let { org.jsoup.parser.Parser.unescapeEntities(it, false) }
                ?.replace(WHITESPACE, " ")?.trim()?.ifBlank { null }

        /** 封面：EXTH 201 coverOffset + 图片区起点；无则取首个图片记录 */
        private fun findCover(pdb: PdbFile, exthHeader: MobiHeader, resources: MobiResources): ImageBlob? {
            fun imageAt(offset: Long): ImageBlob? {
                val idx = resources.record(offset)
                if (idx !in 0 until pdb.numRecords) return null
                return pdb.record(idx.toInt())?.let(::imageFromRecord)
            }
            return exthHeader.coverOffset?.let(::imageAt) ?: (0L until 32L).firstNotNullOfOrNull(::imageAt)
        }

        private fun imageFromRecord(record: ByteArray): ImageBlob? {
            // CRES 图片容器在图像字节前有 12 字节头。仍需识别实际格式，不能把 FONT 等记录当图。
            val start = if (record.hasMagic(0, "CRES")) 12 else 0
            val mime = sniffImageMime(record, start) ?: return null
            return ImageBlob(if (start == 0) record else record.copyOfRange(start, record.size), mime)
        }

        private fun sniffImageMime(bytes: ByteArray, start: Int): String? = when {
            bytes.size - start < 4 -> null
            bytes.u16(start) == 0xFFD8 -> "image/jpeg"
            bytes.u32(start) == 0x89504E47L -> "image/png"
            bytes.hasMagic(start, "GIF8") -> "image/gif"
            bytes.hasMagic(start, "RIFF") && bytes.hasMagic(start + 8, "WEBP") -> "image/webp"
            bytes.hasMagic(start, "BM") -> "image/bmp"
            bytes.size - start >= 16 && bytes.hasMagic(start + 4, "ftyp") -> when {
                bytes.hasMagic(start + 8, "avif") || bytes.hasMagic(start + 8, "avis") -> "image/avif"
                bytes.hasMagic(start + 8, "heic") || bytes.hasMagic(start + 8, "heix") ||
                    bytes.hasMagic(start + 8, "mif1") -> "image/heif"
                else -> null
            }
            else -> null
        }

        private val PAGEBREAK = Regex("<mbp:pagebreak", RegexOption.IGNORE_CASE)
        /** 目录项、章标题逐个规整空白：每章一次，别在循环里现编 */
        private val WHITESPACE = Regex("\\s+")
        private val REFERENCE = Regex("<reference[^>]*>", RegexOption.IGNORE_CASE)
        private val TOC_TYPE = Regex("type=[\"']?toc[\"'\\s/>]", RegexOption.IGNORE_CASE)
        private val FILEPOS = Regex("filepos=[\"']?(\\d+)", RegexOption.IGNORE_CASE)
        private val ANCHOR = Regex(
            "<a[^>]+filepos=[\"']?(\\d+)[\"']?[^>]*>(.*?)</a>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val HEADING = Regex(
            "<h[1-3][^>]*>(.*?)</h[1-3]>",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        private val TAG = Regex("<[^>]*>")
    }
}
