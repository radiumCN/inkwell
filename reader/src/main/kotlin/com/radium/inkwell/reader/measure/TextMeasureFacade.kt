package com.radium.inkwell.reader.measure

import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.RubyAnnotation
import com.radium.inkwell.core.model.TextColorSpan
import com.radium.inkwell.core.model.TextLink
import com.radium.inkwell.reader.api.ReaderSettings

/**
 * 文本测量抽象。分页算法只依赖本接口，不触碰 Android 类型：
 * Android 实现包装 Compose TextMeasurer，JVM 测试用确定性 Fake。
 */
interface TextMeasureFacade {
    fun measureParagraph(
        text: String,
        style: ResolvedTextStyle,
        widthPx: Int,
    ): MeasuredParagraph

    fun measureParagraph(
        text: String,
        style: ResolvedTextStyle,
        widthPx: Int,
        inlineImages: List<InlineImageSpan>,
    ): MeasuredParagraph = measureParagraph(text, style, widthPx)

    fun measureParagraph(
        text: String,
        style: ResolvedTextStyle,
        widthPx: Int,
        inlineImages: List<InlineImageSpan>,
        ruby: List<RubyAnnotation>,
    ): MeasuredParagraph = measureParagraph(text, style, widthPx, inlineImages)
}

data class InlineImageSpan(
    val offset: Int,
    val resourceId: String?,
    val width: Float,
    val height: Float,
    val spaceBefore: Float,
    val spaceAfter: Float,
    /** 原段落中的下标。前面的插图可能因资源缺失未参与排版。 */
    val sourceIndex: Int = -1,
)

data class InlineImagePlacement(val span: InlineImageSpan, val line: Int, val left: Float, val top: Float)

interface MeasuredParagraph {
    val lineCount: Int
    fun lineTop(line: Int): Float
    fun lineBottom(line: Int): Float
    /** 该行首字符在段内的偏移 */
    fun lineStartOffset(line: Int): Int
    fun lineEndOffset(line: Int): Int
    /** 段落原文。长按选字要拿它切子串 */
    val text: String
    /** 段内坐标 → 字符偏移。自绘正文没有系统级文字选择，只能自己做命中测试 */
    fun offsetForPosition(x: Float, y: Float): Int
    /** 偏移所在的词边界；中日文没有空格，交给平台的分词器 */
    fun wordBoundary(offset: Int): IntRange
    /** 渲染句柄：Android 实现持有 TextLayoutResult，Fake 为 null */
    val renderHandle: Any?
    /** 段落内的对白范围（原文偏移，含引号）。按需识别，跨页共用，不参与断行。 */
    val dialogueRanges: List<IntRange> get() = emptyList()
    /** 电子书 CSS 文字颜色范围（不进 LayoutSpec，零重排）。 */
    val colorSpans: List<TextColorSpan> get() = emptyList()
    /** 书内目录/正文超链接范围。 */
    val links: List<TextLink> get() = emptyList()
    /** 电子书文本弹注引用。 */
    val footnotes: List<FootnoteRef> get() = emptyList()
    val inlineImages: List<InlineImagePlacement> get() = emptyList()
    /** 包含隐藏或未加载的行内图，文本操作也需要保留原来的词边界。 */
    val inlineImageSpaceOffsets: List<Int> get() = emptyList()
    /** 正文偏移转渲染偏移。选区首尾可跳过恰好贴在边界上的图片。 */
    fun layoutOffset(textOffset: Int, afterImages: Boolean): Int = textOffset
}

data class ResolvedTextStyle(
    val fontSizePx: Float,
    val lineHeightPx: Float,
    val fontId: String,
    val firstLineIndentEm: Float,
    val isBold: Boolean = false,
    val justify: Boolean = true,
    val letterSpacingEm: Float = 0f,
    val fontWeight: Int = ReaderSettings.FONT_WEIGHT_NORMAL,
    /** 只在普通正文中识别对白，跳过标题、代码和表格。 */
    val isBodyText: Boolean = false,
) {
    // 设置里的缩进按字数计。要和续行第 N+1 字对齐，要跨过 N 个全角字和 N 份字距。
    // 两端对齐为填满单行额外分配的间距不计入段首，避免各段起点参差。
    internal val indentWidthEm: Float get() = firstLineIndentEm * (1f + letterSpacingEm)
}
