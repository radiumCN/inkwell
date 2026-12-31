package com.radium.inkwell.reader.paginate

import com.radium.inkwell.core.model.BookParagraphStyle
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.FootnoteBody
import com.radium.inkwell.core.model.FootnoteRef
import com.radium.inkwell.core.model.TextColorSpan
import com.radium.inkwell.core.model.TextLink
import com.radium.inkwell.core.model.asParagraph
import com.radium.inkwell.core.model.charLength
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.measure.InlineImageSpan
import com.radium.inkwell.reader.measure.ResolvedTextStyle
import com.radium.inkwell.reader.measure.RubyLayout
import com.radium.inkwell.reader.measure.RubyParagraph
import com.radium.inkwell.reader.measure.TextMeasureFacade
import kotlinx.coroutines.runBlocking

/**
 * 分页器：把章节段落流按视口贪心装箱成页。纯逻辑，只依赖 TextMeasureFacade。
 *
 * 排版元素表 = [标题虚拟元素] + content.elements，PageItem.elementIndex 指向该表。
 * 规则：行是最小切割单位；图片不跨页（本页剩下的放不下就整张挪到下一页）；标题 keep-with-next（其后放不下 2 行正文则推下页）。
 *
 * 图在字符流里**不占偏移**（排不排都一样：开关关着、比一个字还小、没取到）。进度按章内字符偏移记：
 * - 0.2.9 ~ 0.5.8 书不收图，那时存下的进度是在只有字的字符流上算的。图要是占 1 个，升级后插图之前的进度
 *   全往前错几个字 —— 存下的偏移正好是页首，往前错一个字就落到上一页，「再进来退回一页」。
 * - 开关一拨、某张图这次没取到，后面的字偏移都不变，进度不会跟着挪。
 * 代价：一页上只有一张图时这一页的首尾偏移相同，按偏移定位会落到它后面那一页（停在整页插画上退出，
 * 再进来看到的是插画后面那页字），翻页本身不受影响。
 */
class Paginator(private val measurer: TextMeasureFacade) {

    /**
     * 优先交付的区间，字符范围用展示坐标。跳到区间外时可复用已解析的正文。
     * [provisional] 表示只排出了部分正文，不能当成真实章节或把页号拼进完整结果。
     */
    class SectionWindow(
        val chars: IntRange, val title: String, val content: ChapterContent,
        val provisional: Boolean = false,
    )

    /** 分页产物附带各元素的测量结果，供渲染层水合复用（保证测量渲染同源） */
    class Result(
        val chapter: PaginatedChapter,
        val measured: Map<Int, MeasuredParagraph>,
        /**
         * false = 排版尚未完成，[chapter.pages] 只有已封好的部分。多章共用文件时可能从中间起排。
         * 翻页时若已在最后一页且 !complete，不要跳下一章 —— 下一页马上就来。
         */
        val complete: Boolean = true,
        val elementOffsets: IntArray = intArrayOf(),
        val textOffsets: ChapterTextOffsets = ChapterTextOffsets.Identity,
        /** 与该次排版的注标一起发布和淘汰。首屏提前展示时也需要能点开同章弹注。 */
        val footnotes: Map<String, FootnoteBody> = emptyMap(),
        /** 为 false 时第 0 页只是当前窗口的起点，不能从这里退到上一份文件。 */
        val includesStart: Boolean = true,
        /** 普通首屏只排到某一页，不能据它推算章内百分比。 */
        val sectionWindow: SectionWindow? = null,
    )

    /**
     * @param notifyAfterChar 调用方想尽快看到的章内偏移（进书进度）。覆盖到该偏移的页
     *   单栏先出一页，双栏等右页一起出。多章共用的 EPUB 可先排目标章和邻章。
     *   `Int.MAX_VALUE`（跳到章末）不中途回调，避免先闪第一页再跳最后一页。
     * @param isAbandoned 每排一段问一次：这次排版是不是已经作废了（视口 / 字号换了、调用方被取消）。
     *   是就立刻收手，返回 `complete = false` 的半截结果 —— 调用方得自己丢掉它，别当缓存。
     *   正常排版是纯 CPU 循环，协程取消不会自动停下：不问这一句的话，连点几下 A+，
     *   每一档都要把整章排完、还一路占着测量锁，新字号排在它们后面干等。
     * @param images 每张图的尺寸或占位方式（只在 [LayoutSpec.showImages] 开着时问）。null = 不排这张。
     * @param displayTitle 用于排版和页眉的标题，可隐藏原始 [title] 中的卷名。正文偏移继续从原始标题末尾起算。
     * @param sectionAnchors 指向本文件的目录锚点。只有落在标题开头的才另起一页。
     * @param notifyAnchor 从目录进入时优先排该标题所在的章节。
     * @param alignSpreads 双栏强制偶数页起排时，需先排前文才能知道左右栏。
     */
    fun paginate(
        chapterIndex: Int,
        title: String,
        content: ChapterContent,
        spec: LayoutSpec,
        notifyAfterChar: Int = 0,
        onPartial: ((Result) -> Unit)? = null,
        isAbandoned: () -> Boolean = { false },
        displayTitle: String = title,
        textOffsets: ChapterTextOffsets = ChapterTextOffsets.Identity,
        sectionAnchors: Set<String> = emptySet(),
        notifyAnchor: String? = null,
        alignSpreads: Boolean = false,
        images: (ContentElement.Image) -> ImageInfo? = { null },
    ): Result = runBlocking {
        paginateInteractive(
            chapterIndex, title, content, spec, notifyAfterChar, onPartial, isAbandoned, displayTitle,
            textOffsets, sectionAnchors, notifyAnchor, alignSpreads, awaitIdle = {}, images = { images(it) },
        )
    }

    /** [previewDeepJump] 允许先交付目标附近的临时页。完整结果始终按原来的章首边界计算。 */
    suspend fun paginateInteractive(
        chapterIndex: Int,
        title: String,
        content: ChapterContent,
        spec: LayoutSpec,
        notifyAfterChar: Int,
        onPartial: ((Result) -> Unit)?,
        isAbandoned: () -> Boolean,
        displayTitle: String,
        textOffsets: ChapterTextOffsets,
        sectionAnchors: Set<String>,
        notifyAnchor: String?,
        alignSpreads: Boolean,
        awaitIdle: suspend () -> Unit,
        images: suspend (ContentElement.Image) -> ImageInfo?,
        onMorePages: ((Result) -> Unit)? = null,
        previewDeepJump: Boolean = false,
    ): Result {
        val pageArtwork = (content.elements.singleOrNull() as? ContentElement.Image)
            ?.takeIf { it.isPageArtwork && spec.showImages }
        val artworkInfo = pageArtwork?.let { images(it) }
        val showArtwork = artworkInfo is ImageInfo.Sized && fitImage(artworkInfo, spec) != null
        val headings = sectionAnchors.mapNotNullTo(sortedSetOf()) { id ->
            val index = content.anchors[id] ?: return@mapNotNullTo null
            val heading = content.elements.getOrNull(index) as? ContentElement.Heading ?: return@mapNotNullTo null
            if ((content.anchorOffsets[id] ?: 0) == 0 && heading.text.isNotBlank()) index + 1 else null
        }
        // Shaft 把书名、简介和所有章节放在同一文件。第一章已有原文标题，不能再提前排到简介之前。
        // 虚拟标题仍占原来的下标和字符数，保留旧进度、书签与朗读位置。
        val firstHeading = headings.firstOrNull()?.let { content.elements[it - 1] as ContentElement.Heading }
        val hideTitle = showArtwork || firstHeading?.text == title
        val elements = buildList(content.elements.size + 1) {
            add(TitleElement(if (hideTitle) "" else displayTitle))
            // 列表和引用降为正文。保留下标，PageItem.elementIndex 仍指向同一块。
            for (element in content.elements) add(element.asParagraph())
        }
        val measured = HashMap<Int, MeasuredParagraph>()
        // 字符位置只取决于原文，不必等量完前面几十万字才知道目标章从哪里开始。
        val elementOffsets = IntArray(elements.size + 1)
        elementOffsets[1] = title.length
        for (i in 1 until elements.size) {
            elementOffsets[i + 1] = elementOffsets[i] + (elements[i] as ContentElement).charLength
        }
        val anchorOffsets = content.anchors.mapValues { (id, index) ->
            elementOffsets[index + 1] + (content.anchorOffsets[id] ?: 0)
        }
        val pages = mutableListOf<PageSpec>()
        var cursor = PageCursor(spec)
        val bodyStyle = spec.bodyStyle()
        val paragraphStyle = bodyStyle.copy(isBodyText = true)
        val titleStyle = spec.titleStyle()
        val headingStyle = spec.headingStyle()
        val codeStyle = bodyStyle.copy(fontId = "mono", firstLineIndentEm = 0f, justify = false, letterSpacingEm = 0f)
        val cellStyle = bodyStyle.copy(firstLineIndentEm = 0f, justify = false, letterSpacingEm = 0f)
        val headerCellStyle = cellStyle.copy(isBold = true)
        val failedImageLabel by lazy(LazyThreadSafetyMode.NONE) {
            measurer.measureParagraph(IMAGE_FAILED_LABEL, spec.failedLabelStyle(), spec.contentWidthPx)
        }
        // 纯文字的段内锚点可以直接使用展示偏移。插图可能和下一页同偏移，等完整结果按元素定位。
        val target = notifyAnchor?.takeIf { id ->
            val index = content.anchors[id] ?: return@takeIf false
            val offset = content.anchorOffsets[id] ?: 0
            val paragraph = elements.getOrNull(index + 1) as? ContentElement.Paragraph
            (index + 1 in headings && offset == 0) || (previewDeepJump && headings.isEmpty() &&
                paragraph != null && paragraph.inlineImages.isEmpty() && offset in paragraph.text.indices)
        }?.let(anchorOffsets::get) ?: notifyAfterChar
        val partialCb = onPartial.takeIf { target != Int.MAX_VALUE }
        val window = if (partialCb != null && headings.isNotEmpty() && !(spec.isDualPage && alignSpreads)) {
            sectionWindow(headings, elementOffsets, target)
        } else null
        // 有强制换页标题时使用真实的章节边界。普通长章按正文偏移二分，跳过不占字符的图。
        val focus = if (previewDeepJump && partialCb != null && headings.isEmpty() &&
            target in 1 until elementOffsets.last() && !(spec.isDualPage && alignSpreads)
        ) {
            val index = elementOffsets.indexOfText(target)
            index.takeIf { it >= MIN_JUMP_ELEMENTS || (it >= 8 && target >= MIN_JUMP_CHARS) }
        } else null
        var previewStart = elements.size
        var previewEnd = 0
        var preparingPreview = false
        var partialEmitted = false
        var nextDelivery = Int.MAX_VALUE
        var startsAtBeginning = true

        fun snapshot(complete: Boolean, sectionWindow: SectionWindow? = null) = Result(
            PaginatedChapter(
                chapterIndex, displayTitle, pages.toList(), elementOffsets.last(), anchorOffsets, content.anchors,
            ),
            // 完整结果不再拷测量表：paginate 返回后不会再往里写。中途回调必须拷一份，
            // 否则 Default 线程继续 put 时，主线程若正在遍历会 ConcurrentModification。
            if (complete) measured else HashMap(measured),
            complete,
            elementOffsets,
            textOffsets,
            content.footnotes,
            includesStart = complete || startsAtBeginning,
            sectionWindow = sectionWindow,
        )

        // 首屏出来就拖进度时，后一次跳转可以直接沿用这份正文，省掉重新读盘、净化和繁简转换。
        fun textPreview(): Result {
            val reusable = previewDeepJump && headings.isEmpty() &&
                (preparingPreview || elements.size > MIN_JUMP_ELEMENTS || elementOffsets.last() >= MIN_JUMP_CHARS)
            val range = if (reusable) pages.first().startCharOffset until pages.last().endCharOffset else null
            return snapshot(false, range?.let { SectionWindow(it, title, content, provisional = true) })
        }

        fun sealPage(endOfChapter: Boolean) {
            if (!cursor.isEmpty) {
                val page = cursor.seal(chapterIndex, pages.size, keepTrailingGap = !endOfChapter)
                // 缩短后的标题第一行指向原文中的章序，章首页仍覆盖被隐藏的卷名前缀。
                pages += if (startsAtBeginning && pages.isEmpty() && (displayTitle != title || hideTitle)) {
                    page.copy(startCharOffset = 0)
                } else page
                cursor = PageCursor(spec)
                // 双栏只交付左页会让右栏空到整份文件排完。文件末尾不足两页时直接使用完整结果。
                val readyPage = pages.lastIndex - if (spec.isDualPage) 1 else 0
                if (!preparingPreview && window == null && partialCb != null && !partialEmitted &&
                    readyPage >= 0 && target < pages[readyPage].endCharOffset
                ) {
                    partialEmitted = true
                    partialCb(textPreview())
                    // 先交下一屏，再按页数倍增。快照要复制页和测量表，逐页发布会退化为平方开销。
                    if (onMorePages != null) nextDelivery = pages.size + if (spec.isDualPage) 2 else 1
                } else if (!endOfChapter && pages.size == nextDelivery && onMorePages != null) {
                    onMorePages(textPreview())
                    nextDelivery = pages.size * 2
                }
            }
        }

        /** 章内断页：页尾垫上的段距要记着，滚动模式拼页时补回来（见 [PageSpec.trailingGapPx]） */
        fun seal() = sealPage(endOfChapter = false)

        suspend fun measureBody(element: ContentElement.Paragraph): MeasuredParagraph? {
            val base = if (element.isTableCaption) bodyStyle else paragraphStyle
            val style = base.withBookStyle(element.bookStyle)
            val inline = if (element.inlineImages.isEmpty()) emptyList() else inlineImageSpans(element, spec, style, images)
            if (element.text.isBlank() && inline.isEmpty()) return null
            val raw = if (element.ruby.isEmpty()) {
                measurer.measureParagraph(element.text, style, spec.contentWidthPx, inline)
            } else {
                measurer.measureParagraph(element.text, style, spec.contentWidthPx, inline, element.ruby)
            }
            return raw.withAnnotations(element.colorSpans, element.links, element.footnotes)
        }

        // 书内的段距以正文字号为基准。用户调成「无」时也应能消掉书内间距。
        val marginUnitPx = spec.paragraphSpacingPx / defaults.paragraphSpacingEm
        fun topGap(style: BookParagraphStyle?) = style?.marginTopEm?.times(marginUnitPx) ?: 0f
        fun bottomGap(style: BookParagraphStyle?) = style?.marginBottomEm?.times(marginUnitPx) ?: spec.paragraphSpacingPx

        var measuredThrough = 0
        var nextElement = 0
        suspend fun layoutElement(idx: Int): Boolean {
            val element = elements[idx]
            val charOffset = elementOffsets[idx]
            when (element) {
                is TitleElement -> {
                    if (element.text.isNotBlank()) {
                        val mp = measurer.measureParagraph(element.text, titleStyle, spec.contentWidthPx)
                        measured[idx] = mp
                        cursor.addLeadingSpace(spec.titleTopSpacingPx)
                        val titleOffset = title.indexOf(displayTitle).coerceAtLeast(0)
                        placeParagraph(idx, element.text.length, mp, spec, cursor, titleOffset,
                            isTitle = true, onSeal = ::seal, currentCursor = { cursor })
                        cursor.addGap(spec.paragraphSpacingPx * 1.5f)
                    }
                    cursor.noteCharEnd(title.length)
                }
                is ContentElement.Paragraph -> {
                    val group = element.bookStyle?.keepGroup
                    if (group != null && !cursor.isEmpty &&
                        (elements[idx - 1] as? ContentElement.Paragraph)?.bookStyle?.keepGroup != group
                    ) {
                        // 只在组首试排一次，复用测量结果（包括没有可绘内容的段）。超过整页立刻停，
                        // 以免一本书把整章都标成 avoid，首屏一直等着后文测完。
                        var height = 0f
                        var gap = 0f
                        for (i in idx until elements.size) {
                            val part = elements[i] as? ContentElement.Paragraph ?: break
                            if (part.bookStyle?.keepGroup != group) break
                            if (i > idx && isAbandoned()) return false
                            measuredThrough = i
                            val block = measureBody(part) ?: continue
                            measured[i] = block
                            val top = topGap(part.bookStyle)
                            if (height == 0f) cursor.ensureGap(top) else height += maxOf(gap, top)
                            height += block.lineBottom(block.lineCount - 1) - block.lineTop(0)
                            if (height > spec.contentHeightPx) break
                            gap = bottomGap(part.bookStyle)
                        }
                        // 组后留白可以落在页外，不应为了它把恰好能放下的整组推走。
                        if (height > 0f && height <= spec.contentHeightPx && !cursor.fits(height)) seal()
                    }
                    val mp = if (idx <= measuredThrough || (idx >= previewStart && idx < previewEnd)) {
                        measured[idx]
                    } else measureBody(element)?.also { measured[idx] = it }
                    if (mp != null) {
                        cursor.ensureGap(topGap(element.bookStyle))
                        placeParagraph(idx, element.text.length, mp, spec, cursor, charOffset,
                            isTitle = false, onSeal = ::seal, currentCursor = { cursor })
                        cursor.addGap(bottomGap(element.bookStyle))
                    }
                }
                is ContentElement.Heading -> {
                    if (element.text.isNotBlank()) {
                        val sectionTitle = idx in headings
                        if (sectionTitle) {
                            sealPage(endOfChapter = true)
                            cursor.addLeadingSpace(spec.titleTopSpacingPx)
                        }
                        val style = if (sectionTitle) titleStyle else headingStyle
                        val raw = if (element.ruby.isEmpty()) {
                            measurer.measureParagraph(element.text, style, spec.contentWidthPx)
                        } else {
                            measurer.measureParagraph(element.text, style, spec.contentWidthPx, emptyList(), element.ruby)
                        }
                        val mp = raw.withAnnotations(element.colorSpans, element.links, emptyList())
                        measured[idx] = mp
                        placeParagraph(idx, element.text.length, mp, spec, cursor, charOffset,
                            isTitle = true, onSeal = ::seal, currentCursor = { cursor })
                        cursor.addGap(if (sectionTitle) spec.paragraphSpacingPx * 1.5f else spec.paragraphSpacingPx)
                    }
                }
                is ContentElement.Code -> {
                    if (element.text.isNotBlank()) {
                        val mp = measurer.measureParagraph(element.text, codeStyle, spec.contentWidthPx)
                        measured[idx] = mp
                        placeParagraph(idx, element.text.length, mp, spec, cursor, charOffset,
                            isTitle = false, onSeal = ::seal, currentCursor = { cursor })
                        cursor.addGap(spec.paragraphSpacingPx)
                    }
                }
                is ContentElement.TableCell -> {
                    // 一整行共用一个高度和页码，章内偏移仍按单元格原有顺序计算。
                    val cells = mutableListOf(element)
                    nextElement = idx + 1
                    while (nextElement < elements.size) {
                        val cell = elements[nextElement] as? ContentElement.TableCell ?: break
                        if (cell.column == 0) break
                        cells += cell
                        nextElement++
                    }
                    val columnWidth = spec.contentWidthPx.toFloat() / element.columnCount
                    val padding = minOf(spec.fontSizePx / 3f, columnWidth / 8f)
                    val grid = if (columnWidth >= cellStyle.fontSizePx * 1.5f) {
                        cells.map { cell ->
                            val style = if (cell.isHeader) headerCellStyle else cellStyle
                            val width = (columnWidth * cell.columnSpan - 2 * padding).toInt()
                            measurer.measureParagraph(cell.text, style, width)
                        }
                    } else emptyList()
                    val rowHeight = (grid.maxOfOrNull { it.lineBottom(it.lineCount - 1) - it.lineTop(0) } ?: 0f) + 2 * padding
                    val keepGrid = grid.isNotEmpty() && rowHeight <= spec.contentHeightPx
                    if (keepGrid && !cursor.fits(rowHeight) && !cursor.isEmpty) seal()
                    cells.forEachIndexed { index, cell ->
                        val cellIndex = idx + index
                        val cellOffset = elementOffsets[cellIndex]
                        if (keepGrid) {
                            val mp = grid[index]
                            measured[cellIndex] = mp
                            val box = TableCellBox(columnWidth * cell.column, columnWidth * cell.columnSpan,
                                rowHeight, padding, cell.isHeader)
                            cursor.addTextSlice(cellIndex, 0 until mp.lineCount, mp, false, cellOffset, box)
                        } else if (cell.text.isNotBlank()) {
                            // 极窄视口或单行表格内容超过整页时，按单元格依次分页，保留全部文字与定位。
                            val style = if (cell.isHeader) headerCellStyle else cellStyle
                            val mp = measurer.measureParagraph(cell.text, style, spec.contentWidthPx)
                            measured[cellIndex] = mp
                            placeParagraph(cellIndex, cell.text.length, mp, spec, cursor, cellOffset,
                                isTitle = false, onSeal = ::seal, currentCursor = { cursor })
                            cursor.addGap(spec.paragraphSpacingPx)
                        }
                    }
                    if (keepGrid) cursor.finishTableRow(rowHeight)
                    val nextCell = elements.getOrNull(nextElement) as? ContentElement.TableCell
                    if (keepGrid && (nextCell == null || nextCell.startsTable)) cursor.addGap(spec.paragraphSpacingPx)
                }
                is ContentElement.Image -> {
                    val info = when {
                        !spec.showImages -> null
                        element === pageArtwork -> artworkInfo
                        else -> images(element)
                    }
                    when (info) {
                        is ImageInfo.Sized -> fitImage(info, spec)?.let { size ->
                            placeImage(idx, element, size, failed = false, spec, cursor, charOffset,
                                onSeal = ::seal, currentCursor = { cursor })
                            cursor.addGap(spec.paragraphSpacingPx)
                        }
                        is ImageInfo.Reserved -> {
                            measured[idx] = failedImageLabel
                            val width = spec.contentWidthPx.toFloat()
                            val height = if (info.illustrationOnly) spec.contentHeightPx
                                else minOf(width * 0.65f, spec.contentHeightPx)
                            placeImage(idx, element, ImageSize(width, height), failed = false,
                                spec, cursor, charOffset, onSeal = ::seal, currentCursor = { cursor })
                            cursor.addGap(spec.paragraphSpacingPx)
                        }
                        ImageInfo.Failed -> {
                            // 提示条的字和正文同一套测量，渲染层照段落的办法画（见 PageCanvas）
                            val mp = failedImageLabel
                            measured[idx] = mp
                            val textH = mp.lineBottom(mp.lineCount - 1) - mp.lineTop(0)
                            val minH = IMAGE_FAILED_MIN_DP * spec.density
                            val size = ImageSize(
                                spec.contentWidthPx.toFloat(),
                                maxOf(minH, textH + minH / 3f).coerceAtMost(spec.contentHeightPx),
                            )
                            placeImage(idx, element, size, failed = true, spec, cursor, charOffset,
                                onSeal = ::seal, currentCursor = { cursor })
                            cursor.addGap(spec.paragraphSpacingPx)
                        }
                        null -> Unit
                    }
                    // 不占偏移（见类注释）
                }
                ContentElement.Divider -> cursor.addGap(spec.lineHeightPx)
            }
            return true
        }

        // 只在独立的普通段落之间切入，避免拆开表格、标题、整组保留的双语段落。
        // 从目标往前量出约一屏，再用同一套装页逻辑向后排，直到有足够的相邻页。
        suspend fun previewAt(index: Int): Boolean {
            fun paragraph(i: Int) = (elements.getOrNull(i) as? ContentElement.Paragraph)
                ?.takeIf { it.bookStyle?.keepGroup == null }
            val selected = paragraph(index) ?: return true
            if (isAbandoned()) return false
            if (selected.text.isBlank()) return true
            val columns = if (spec.isDualPage) 2 else 1
            previewStart = index
            previewEnd = index + 1
            val center = measureBody(selected) ?: return true
            measured[index] = center
            var precedingHeight = 0f
            while (precedingHeight < spec.contentHeightPx * columns &&
                index - previewStart < MAX_PREVIEW_PARAGRAPHS
            ) {
                val before = paragraph(previewStart - 1) ?: break
                if (isAbandoned()) return false
                previewStart--
                val mp = measureBody(before) ?: continue
                measured[previewStart] = mp
                precedingHeight += mp.lineBottom(mp.lineCount - 1) - mp.lineTop(0) + bottomGap(before.bookStyle)
            }
            if (previewStart <= 1) return true
            startsAtBeginning = false
            preparingPreview = true
            var i = previewStart
            while (i < elements.size && i - index < MAX_PREVIEW_PARAGRAPHS && paragraph(i) != null) {
                if (isAbandoned() || !layoutElement(i)) return false
                i++
                previewEnd = maxOf(previewEnd, i)
                val ready = pages.size - 2 * columns
                if (ready >= 0 && pages[ready].endCharOffset > target) break
            }
            if (isAbandoned()) return false
            if (i == elements.size) sealPage(endOfChapter = true)
            val last = pages.lastOrNull()
            if (last != null && target in pages.first().startCharOffset until last.endCharOffset) {
                partialEmitted = true
                partialCb?.invoke(textPreview())
                // 先让读者看到目标屏，再补足连续翻页需要的几屏，避免后面只能等章首排过来。
                if (onMorePages != null && i < elements.size) {
                    val firstCount = pages.size
                    while (i < elements.size && i - index < MAX_PREVIEW_PARAGRAPHS &&
                        pages.size < firstCount + 4 * columns && paragraph(i) != null
                    ) {
                        if (isAbandoned() || !layoutElement(i)) return false
                        i++
                        previewEnd = i
                    }
                    if (i == elements.size) sealPage(endOfChapter = true)
                    if (isAbandoned()) return false
                    if (pages.size > firstCount) onMorePages(textPreview())
                }
            }
            // 局部起点并非整章的真实页首。仅复用测量数据，从章首重新装页，绝不人为插入硬分页。
            pages.clear()
            cursor = PageCursor(spec)
            preparingPreview = false
            return true
        }

        // 各段都从强制另起页的标题开始，前一段的剩余高度不会影响后一段。每个元素仍只测一次。
        suspend fun layoutRange(start: Int, end: Int, background: Boolean = false): Boolean {
            startsAtBeginning = start == 0
            measuredThrough = start - 1
            nextElement = start
            for (idx in start until end) {
                if (idx < nextElement) continue
                if (background) awaitIdle()
                if (isAbandoned() || !layoutElement(idx)) return false
            }
            sealPage(endOfChapter = true)
            return true
        }

        if (window == null) {
            if (focus != null && !previewAt(focus)) return snapshot(complete = false)
            if (!layoutRange(0, elements.size, background = partialEmitted)) return snapshot(complete = false)
        } else {
            if (!layoutRange(window.first, window.last + 1)) return snapshot(complete = false)
            val chars = elementOffsets[window.first] until elementOffsets[window.last + 1]
            val preview = snapshot(complete = false, sectionWindow = SectionWindow(chars, title, content))
            partialCb?.invoke(preview)
            // 原文位置和元素下标从未改变。前文排完只需接回已排好的页，并补上文件内的页码。
            if (window.first > 0) {
                pages.clear()
                if (!layoutRange(0, window.first, background = true)) return snapshot(complete = false)
                for (page in preview.chapter.pages) pages += page.copy(pageIndexInChapter = pages.size)
            }
            if (!layoutRange(window.last + 1, elements.size, background = true)) return snapshot(complete = false)
        }
        if (pages.isEmpty()) {
            // 空章节兜底：产出一个空页，游标语义不塌
            pages += PageSpec(chapterIndex, 0, emptyList(), 0, 0)
        }
        return snapshot(complete = true)
    }

    /** 先排在读章及前后各一章，让双栏可以跨章，读者也能立即前后翻。短文件沿用普通首屏回调。 */
    private fun sectionWindow(headings: Set<Int>, offsets: IntArray, target: Int): IntRange? {
        val starts = headings.toList()
        // 简介与第一章共用进度条，停在简介时也把第二章一起交付。
        val current = starts.indexOfLast { offsets[it] <= target }.coerceAtLeast(0)
        val start = starts.getOrNull(current - 1) ?: 0
        val end = starts.getOrNull(current + 2) ?: offsets.lastIndex
        if (start == 0 && end == offsets.lastIndex) return null
        return start until end
    }

    private suspend fun inlineImageSpans(
        element: ContentElement.Paragraph,
        spec: LayoutSpec,
        bodyStyle: ResolvedTextStyle,
        images: suspend (ContentElement.Image) -> ImageInfo?,
    ): List<InlineImageSpan> = element.inlineImages.mapIndexedNotNull { index, inline ->
        val em = bodyStyle.fontSizePx
        val before = if (inline.spaceBefore) em / 4f else 0f
        val after = if (inline.spaceAfter) em / 4f else 0f
        val availableWidth = (spec.contentWidthPx - em * bodyStyle.indentWidthEm -
            before - after - 1f).coerceAtLeast(1f)
        val size = when (val info = if (spec.showImages) images(inline.image) else null) {
            is ImageInfo.Sized -> {
                val scale = minOf(em / info.height, availableWidth / info.width)
                ImageSize(info.width * scale, info.height * scale)
            }
            is ImageInfo.Reserved -> {
                val side = minOf(em, availableWidth)
                ImageSize(side, side)
            }
            else -> null
        }
        if (size != null) {
            InlineImageSpan(inline.offset, inline.image.resourceId, size.width, size.height, before, after, index)
        } else {
            // 图片隐藏或资源缺失时保留词间空白，字符进度仍按原文计算。
            if (before + after == 0f) null else InlineImageSpan(inline.offset, null, 0f, 0f, maxOf(before, after), 0f)
        }
    }

    private inline fun placeParagraph(
        elementIndex: Int,
        textLength: Int,
        mp: MeasuredParagraph,
        spec: LayoutSpec,
        startCursor: PageCursor,
        elementCharBase: Int,
        isTitle: Boolean,
        onSeal: () -> Unit,
        currentCursor: () -> PageCursor,
    ) {
        var line = 0
        var cursor = startCursor
        while (line < mp.lineCount) {
            // 标题 keep-with-next：标题起步、本页已有内容、而「整个标题 + 段距 + 两行正文」
            // 放不下 → 整体推下页，别让标题孤悬页底、正文全在下一页。
            // 从前这里写的是 `fit < minOf(mp.lineCount, 1)`，与 `fit == 0` 等价 —— 判定形同虚设，
            // 文件头 KDoc 承诺的规则实际从未生效过。页面本来就空时不推（再推还是空页，死循环）。
            if (isTitle && line == 0 && !cursor.isEmpty && !cursor.fits(keepWithNextHeight(mp, spec))) {
                onSeal()
                cursor = currentCursor()
                continue
            }
            val effectiveFit = cursor.fitLines(mp, fromLine = line)
            if (effectiveFit == 0) {
                if (cursor.isEmpty) {
                    // 单行都放不下的极端小视口：强放 1 行避免死循环
                    cursor.addTextSlice(elementIndex, line..line, mp, isTitle, elementCharBase)
                    line += 1
                    if (line < mp.lineCount) onSeal()
                    cursor = currentCursor()
                    continue
                }
                onSeal()
                cursor = currentCursor()
                continue
            }
            cursor.addTextSlice(elementIndex, line until line + effectiveFit, mp, isTitle, elementCharBase)
            line += effectiveFit
            if (line < mp.lineCount) {
                onSeal()
                cursor = currentCursor()
            }
        }
        // 记录段落尾字符（供 endCharOffset 精确）
        currentCursor().noteCharEnd(elementCharBase + textLength)
    }

    /** 标题要带着走的最小高度：标题全部行 + 一个段距 + [KEEP_WITH_NEXT_LINES] 行正文 */
    private fun keepWithNextHeight(title: MeasuredParagraph, spec: LayoutSpec): Float =
        (title.lineBottom(title.lineCount - 1) - title.lineTop(0)) +
            spec.paragraphSpacingPx +
            KEEP_WITH_NEXT_LINES * spec.lineHeightPx

    private inline fun placeImage(
        elementIndex: Int,
        element: ContentElement.Image,
        size: ImageSize,
        failed: Boolean,
        spec: LayoutSpec,
        startCursor: PageCursor,
        elementCharBase: Int,
        onSeal: () -> Unit,
        currentCursor: () -> PageCursor,
    ) {
        var cursor = startCursor
        // 本页剩下的地方放不下就整张挪到下一页（前一页底下空一截，纸书的插画页也是这样）。
        // 高度已经按一屏封顶（fitImage），挪过去一定放得下
        val boxH = size.height.coerceAtMost(spec.contentHeightPx)
        if (!cursor.fits(boxH) && !cursor.isEmpty) {
            onSeal()
            cursor = currentCursor()
        }
        cursor.addImage(elementIndex, element.resourceId, size.width, boxH, elementCharBase, failed)
    }

    internal class TitleElement(val text: String)

    private companion object {
        const val KEEP_WITH_NEXT_LINES = 2
        const val MIN_JUMP_ELEMENTS = 64
        const val MIN_JUMP_CHARS = 8192
        const val MAX_PREVIEW_PARAGRAPHS = 64
        val defaults = ReaderSettings()
    }

    /** 标准行距还原原书行高；调紧或调松时所有段落按比例一起变化。字距在书内值上叠加。 */
    private fun ResolvedTextStyle.withBookStyle(book: BookParagraphStyle?): ResolvedTextStyle {
        if (book == null || (book.fontScale == 1f && book.lineHeightEm == null && book.letterSpacingEm == null)) return this
        val size = fontSizePx * book.fontScale
        val lineScale = book.lineHeightEm?.let { it / defaults.lineSpacingMult } ?: 1f
        return copy(
            fontSizePx = size,
            lineHeightPx = (lineHeightPx * book.fontScale * lineScale).coerceAtLeast(size),
            letterSpacingEm = letterSpacingEm + (book.letterSpacingEm ?: 0f),
        )
    }

    // 字距三种样式一起带：标题按正文的字距走，否则正文调松以后标题显得挤成一团
    private fun LayoutSpec.bodyStyle() = ResolvedTextStyle(
        fontSizePx = fontSizePx,
        lineHeightPx = lineHeightPx,
        fontId = fontId,
        firstLineIndentEm = firstLineIndentEm,
        justify = justify,
        letterSpacingEm = letterSpacingEm,
        fontWeight = bodyFontWeight,
    )

    private fun LayoutSpec.titleStyle() = ResolvedTextStyle(
        fontSizePx = fontSizePx * titleFontScale,
        lineHeightPx = lineHeightPx * titleFontScale,
        fontId = fontId,
        firstLineIndentEm = 0f,
        isBold = true,
        justify = false,
        letterSpacingEm = letterSpacingEm,
    )

    private fun LayoutSpec.headingStyle() = ResolvedTextStyle(
        fontSizePx = fontSizePx * 1.15f,
        lineHeightPx = lineHeightPx * 1.15f,
        fontId = fontId,
        firstLineIndentEm = 0f,
        isBold = true,
        justify = false,
        letterSpacingEm = letterSpacingEm,
    )

    /** 「图片没加载出来」那一行：小一号、不缩进、不两端对齐（居中画，见 PageCanvas） */
    private fun LayoutSpec.failedLabelStyle() = ResolvedTextStyle(
        fontSizePx = fontSizePx * IMAGE_FAILED_TEXT_SCALE,
        lineHeightPx = fontSizePx * IMAGE_FAILED_TEXT_SCALE * 1.4f,
        fontId = fontId,
        firstLineIndentEm = 0f,
        justify = false,
    )
}

/** 查找覆盖目标字符的最后一个起点。相同偏移可能对应多张插图或空段。 */
private fun IntArray.indexOfText(offset: Int): Int {
    var low = 0
    var high = lastIndex
    while (low + 1 < high) {
        val mid = (low + high) ushr 1
        if (this[mid] <= offset) low = mid else high = mid
    }
    return low
}

/** 当前正在装配的页 */
internal class PageCursor(private val spec: LayoutSpec) {
    private val items = mutableListOf<PageItem>()
    private var usedHeight = 0f
    /** 最后一项的底边。usedHeight 比它多出来的那截，就是页尾垫上的段距 */
    private var contentBottom = 0f
    private var startChar = -1
    private var endChar = 0

    val isEmpty: Boolean get() = items.isEmpty()

    private val remaining: Float get() = spec.contentHeightPx - usedHeight

    fun fits(height: Float): Boolean = height <= remaining + EPSILON

    /** 从 fromLine 起最多能放下多少行 */
    fun fitLines(mp: MeasuredParagraph, fromLine: Int): Int {
        var count = 0
        val base = mp.lineTop(fromLine)
        while (fromLine + count < mp.lineCount) {
            val h = mp.lineBottom(fromLine + count) - base
            if (h > remaining + EPSILON) break
            count++
        }
        return count
    }

    fun addTextSlice(
        elementIndex: Int,
        lineRange: IntRange,
        mp: MeasuredParagraph,
        isTitle: Boolean,
        elementCharBase: Int,
        tableCell: TableCellBox? = null,
    ) {
        val startLine = lineRange.first
        val endLine = lineRange.last
        val height = mp.lineBottom(endLine) - mp.lineTop(startLine)
        val top = usedHeight + (tableCell?.padding ?: 0f)
        items += PageItem.TextSlice(elementIndex, startLine, endLine, top, height, isTitle, tableCell)
        for (image in mp.inlineImages) {
            if (image.line !in lineRange) continue
            val resourceId = image.span.resourceId ?: continue
            items += PageItem.ImageBox(
                elementIndex = elementIndex,
                resourceId = resourceId,
                left = image.left,
                top = usedHeight + image.top - mp.lineTop(startLine),
                width = image.span.width,
                height = image.span.height,
                bitmapKey = -items.size,
            )
        }
        if (tableCell == null) {
            usedHeight += height
            contentBottom = usedHeight
        }
        val sliceStart = elementCharBase + mp.lineStartOffset(startLine)
        val sliceEnd = elementCharBase + mp.lineEndOffset(endLine)
        if (startChar < 0) startChar = sliceStart
        endChar = maxOf(endChar, sliceEnd)
    }

    fun finishTableRow(height: Float) {
        usedHeight += height
        contentBottom = usedHeight
    }

    fun addImage(
        elementIndex: Int,
        resourceId: String,
        width: Float,
        height: Float,
        elementCharBase: Int,
        failed: Boolean = false,
    ) {
        val left = (spec.contentWidthPx - width) / 2f
        items += PageItem.ImageBox(elementIndex, resourceId, left, usedHeight, width, height, failed)
        usedHeight += height
        contentBottom = usedHeight
        // 图不占偏移（见 Paginator 类注释）：只把这一页的起点定在它所在的位置
        if (startChar < 0) startChar = elementCharBase
        endChar = maxOf(endChar, elementCharBase)
    }

    fun addGap(gap: Float) {
        if (items.isNotEmpty()) usedHeight += gap
    }

    /** 相邻的正外边距折叠为较大者。分页时留白保留在前页末尾，滚动拼页时只补一次。 */
    fun ensureGap(gap: Float) {
        if (gap > 0f && items.isNotEmpty()) usedHeight = maxOf(usedHeight, contentBottom + gap)
    }

    /**
     * 页首留白：与 [addGap] 相反，空页也照加。章节标题永远是章首页的第一个元素，
     * 从前用 addGap 加标题上间距，判空直接跳过 ——「标题上间距」那档设置调到哪都一样。
     * 不进 [items]，所以 [isEmpty] 仍为 true：keep-with-next 不会因为这段空白把标题推下页。
     */
    fun addLeadingSpace(space: Float) {
        usedHeight += space
    }

    fun noteCharEnd(offset: Int) {
        if (items.isNotEmpty()) endChar = maxOf(endChar, offset)
    }

    /** [keepTrailingGap] 章末一页传 false：见 [PageSpec.trailingGapPx] */
    fun seal(chapterIndex: Int, pageIndex: Int, keepTrailingGap: Boolean = true): PageSpec =
        PageSpec(
            chapterIndex, pageIndex, items.toList(), startChar.coerceAtLeast(0), endChar,
            trailingGapPx = if (keepTrailingGap) (usedHeight - contentBottom).coerceAtLeast(0f) else 0f,
        )

    private companion object {
        const val EPSILON = 0.5f
    }
}

private fun MeasuredParagraph.withAnnotations(
    colorSpans: List<TextColorSpan>,
    links: List<TextLink>,
    footnotes: List<FootnoteRef>,
): MeasuredParagraph {
    if (colorSpans.isEmpty() && links.isEmpty() && footnotes.isEmpty()) return this
    return AnnotatedMeasuredParagraph(this, colorSpans, links, footnotes)
}

private class AnnotatedMeasuredParagraph(
    private val delegate: MeasuredParagraph,
    override val colorSpans: List<TextColorSpan>,
    override val links: List<TextLink>,
    override val footnotes: List<FootnoteRef>,
) : MeasuredParagraph by delegate, RubyParagraph {
    override val rubyLayout: RubyLayout?
        get() = (delegate as? RubyParagraph)?.rubyLayout
}
