package com.radium.inkwell.core.model

import java.io.Closeable
import java.io.File
import java.io.InputStream

data class BookMetadata(
    val title: String,
    val author: String? = null,
    val description: String? = null,
    val language: String? = null,
    val identifier: String? = null,
    val cover: ImageBlob? = null,
)

class ImageBlob(
    val data: ByteArray,
    val mimeType: String? = null,
)

/** 仅用于插图诊断，不携带书内路径或记录内容。 */
enum class ImageReadFailure(val code: String) {
    RECORD_OUT_OF_RANGE("record_out_of_range"),
    EMPTY_RECORD("empty_record"),
    UNRECOGNIZED_RECORD("unrecognized_record"),
}

/** 逻辑目录条目；chapterIndex 指向物理章节列表下标 */
@kotlinx.serialization.Serializable
data class TocEntry(
    val title: String,
    val chapterIndex: Int,
    val anchor: String? = null,
    val level: Int = 0,
)

/** 物理章节（EPUB spine item / txt 正则切片 / MOBI filepos 切片） */
data class ChapterRef(
    val index: Int,
    val title: String,
)

/** EPUB/电子书行内或段级文字颜色，按段内 UTF-16 半开区间保存；渲染期按当前纸色动态适配对比度，不触发重排。 */
data class TextColorSpan(
    val start: Int,
    val endExclusive: Int,
    val argb: Int,
)

/** 电子书内链或外链目标。 */
sealed interface LinkTarget {
    /** 书内跳转：指向物理章节下标 + 可选锚点 id。 */
    data class Internal(val chapterIndex: Int, val anchor: String? = null) : LinkTarget
    /** 外部网页地址：由 app 层经确认弹窗后打开。 */
    data class External(val url: String) : LinkTarget
}

/** 正文或书内目录页里的可点击超链接范围（段内 UTF-16 半开区间）。 */
data class TextLink(
    val start: Int,
    val endExclusive: Int,
    val target: LinkTarget,
)

/**
 * 文本弹注引用：支持文字注标（如 `[1]`/`①`，命中 `[start, endExclusive)`）与多看无字图标注标
 * （`start == endExclusive`，关联 [inlineImageIndex]）。
 */
data class FootnoteRef(
    val start: Int,
    val endExclusive: Int,
    val noteId: String,
    val inlineImageIndex: Int? = null,
    val fallbackTarget: LinkTarget? = null,
)

/** 解析出的弹注正文内容。 */
data class FootnoteBody(
    val title: String? = null,
    val paragraphs: List<String>,
)

/** EPUB 注音只附着于基字，范围是段内 UTF-16 半开区间，字号相对于基字。 */
data class RubyAnnotation(
    val start: Int,
    val endExclusive: Int,
    val text: String,
    val fontScale: Float = 0.42f,
)

/**
 * EPUB 书内排版相对值。字号和段距基于阅读设置，行高和字距相对于本段字号。null 沿用阅读器默认值。
 * [keepGroup] 相同的连续段落在一页放得下时尽量不拆开，编号只在本章有效。
 */
data class BookParagraphStyle(
    val fontScale: Float = 1f,
    val lineHeightEm: Float? = null,
    val letterSpacingEm: Float? = null,
    val marginTopEm: Float? = null,
    val marginBottomEm: Float? = null,
    val keepGroup: Int? = null,
)

sealed interface ContentElement {
    data class Paragraph(
        val text: String,
        val inlineImages: List<InlineImage> = emptyList(),
        /** 只在旧版字符流中记录新版隐藏的代码行号，范围按段内 UTF-16 偏移计。 */
        val legacyLineNumbers: List<IntRange> = emptyList(),
        /** 旧版不读取 HTML 表题，续读映射应将这段文字作为插入。 */
        val isTableCaption: Boolean = false,
        val ruby: List<RubyAnnotation> = emptyList(),
        val bookStyle: BookParagraphStyle? = null,
        /** 只在旧版字符流中记录新版转为注音的文字与回退括号，按段内 UTF-16 偏移计。 */
        val legacyRubyRanges: List<IntRange> = emptyList(),
        val colorSpans: List<TextColorSpan> = emptyList(),
        val links: List<TextLink> = emptyList(),
        val footnotes: List<FootnoteRef> = emptyList(),
    ) : ContentElement
    data class Heading(
        val level: Int,
        val text: String,
        val ruby: List<RubyAnnotation> = emptyList(),
        val legacyRubyRanges: List<IntRange> = emptyList(),
        val colorSpans: List<TextColorSpan> = emptyList(),
        val links: List<TextLink> = emptyList(),
    ) : ContentElement
    /** resourceId 对本地书是解析器内部标识，对网络书是图片绝对 URL */
    data class Image(
        val resourceId: String,
        val alt: String? = null,
        /** 以一张图承载整页内容，例如用 CSS 背景图排成的 EPUB 简介页。 */
        val isPageArtwork: Boolean = false,
    ) : ContentElement
    data object Divider : ContentElement

    /** 代码块：原样的换行与缩进。[language] 是网页上标的语言（bash、kotlin），没标为 null */
    data class Code(val text: String, val language: String? = null) : ContentElement

    /** 本地书的表格单元格，按行优先排列。每行从第 0 列开始。 */
    data class TableCell(
        val text: String,
        val column: Int,
        val columnCount: Int,
        val columnSpan: Int = 1,
        val isHeader: Boolean = false,
        val startsTable: Boolean = false,
    ) : ContentElement

    /** 列表的一项。[marker] 是「•」或「3.」；[depth] 是嵌套层数，0 起 */
    data class ListItem(val text: String, val marker: String, val depth: Int = 0) : ContentElement

    /** 引用。原文分了几段的，段与段之间是换行 */
    data class Quote(val text: String) : ContentElement
}

/** EPUB 行内图在正文字符流中的插入点，不占阅读进度偏移。 */
data class InlineImage(
    val offset: Int,
    val image: ContentElement.Image,
    val spaceBefore: Boolean = false,
    val spaceAfter: Boolean = false,
)

/**
 * 这一块在章内字符流里占几个偏移（阅读进度按它记）。图占 0 个：书有好几个版本不收图，
 * 那时存下的进度是在只有字的字符流上算的，图要是占位，升级后进度会往前错（见 reader 的 Paginator）
 */
val ContentElement.charLength: Int
    get() = when (this) {
        is ContentElement.Paragraph -> text.length
        is ContentElement.Heading -> text.length
        is ContentElement.Image -> 0
        ContentElement.Divider -> 1
        is ContentElement.Code -> text.length
        is ContentElement.TableCell -> text.length
        is ContentElement.ListItem -> text.length
        is ContentElement.Quote -> text.length
    }

/** 这一块的字（算字数、找摘要用）；图、分隔线没有字，为 null */
val ContentElement.textOrNull: String?
    get() = when (this) {
        is ContentElement.Paragraph -> text
        is ContentElement.Heading -> text
        is ContentElement.Code -> text
        is ContentElement.TableCell -> text
        is ContentElement.ListItem -> text
        is ContentElement.Quote -> text
        is ContentElement.Image, ContentElement.Divider -> null
    }

/**
 * 阅读器尚未给列表与引用单独排版，转成正文（列表项带上圆点）。代码与表格单元格保留原有字符偏移。
 */
fun ContentElement.asParagraph(): ContentElement = when (this) {
    is ContentElement.ListItem -> ContentElement.Paragraph("$marker $text")
    is ContentElement.Quote -> ContentElement.Paragraph(text.replace(LINE_BREAKS, " ").trim())
    else -> this
}

private val LINE_BREAKS = Regex("\\s*\\n\\s*")

data class ChapterContent(
    val elements: List<ContentElement>,
    /** EPUB 原书锚点对应的正文元素下标。 */
    val anchors: Map<String, Int> = emptyMap(),
    /** 新排版改变了正文结构时，保留旧版解析结果，用于读写已保存的章内偏移。 */
    val legacyElements: List<ContentElement>? = null,
    /** 同章抽取的弹注正文（id → 内容）；跨文件尾注通过 [BookHandle.resolveFootnote] 按需解析。 */
    val footnotes: Map<String, FootnoteBody> = emptyMap(),
    /** 锚点落在段落中间时的段内 UTF-16 偏移（0 或缺省表示段首）。 */
    val anchorOffsets: Map<String, Int> = emptyMap(),
)

/** 已打开的书；章节内容惰性加载 */
interface BookHandle : Closeable {
    val metadata: BookMetadata
    val chapters: List<ChapterRef>
    val toc: List<TocEntry>
    fun loadChapter(index: Int): ChapterContent
    fun loadResource(resourceId: String): ImageBlob?
    fun loadResource(resourceId: String, onFailure: (ImageReadFailure) -> Unit): ImageBlob? =
        loadResource(resourceId)
    /** 读完尺寸即可关流。压缩包可以直接交出条目流，其他格式沿用原有资源和错误处理。 */
    fun <T> readResource(resourceId: String, onFailure: (ImageReadFailure) -> Unit, read: (InputStream) -> T): T? =
        loadResource(resourceId, onFailure)?.data?.inputStream()?.use(read)
    /** 跨文件尾注按需解析（如 EPUB `notes.xhtml#fn1`）；默认不支持返回 null。 */
    fun resolveFootnote(noteId: String): FootnoteBody? = null
}

interface BookParser {
    /** 允许按该格式替换本地文件的扩展名。普通打开仍以 sniff 为准。 */
    val extensions: Set<String> get() = emptySet()

    /** 通过魔数/结构判断（不只靠扩展名） */
    fun sniff(file: File): Boolean
    @Throws(BookParseException::class)
    fun open(file: File): BookHandle

    /** 替换旧副本前可做额外的完整性检查，普通阅读不承担这部分开销。 */
    fun openForReplacement(file: File): BookHandle = open(file)

    /** 删掉这个文件留下的解析缓存（删书时调）。没有缓存的解析器不必实现 */
    fun evictCache(file: File) {}
}

sealed class BookParseException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class DrmProtected(message: String) : BookParseException(message)
    class UnsupportedFeature(message: String) : BookParseException(message)
    class Corrupted(
        message: String,
        cause: Throwable? = null,
        val issue: Issue = Issue.DAMAGED,
    ) : BookParseException(message, cause)

    /** 供导入诊断使用。异常原文可能包含私有文件名，不能用作日志或展示文本。 */
    enum class Issue { DAMAGED, FORMAT, EMPTY, EPUB_CONTAINER, EPUB_PACKAGE, EPUB_SPINE, EPUB_ARCHIVE }
}
