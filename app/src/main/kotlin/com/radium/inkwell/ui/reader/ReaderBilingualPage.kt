package com.radium.inkwell.ui.reader

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Velocity
import com.radium.inkwell.core.model.withInlineImageSpaces
import com.radium.inkwell.data.repo.MAX_TRANSLATION_CHUNK_LENGTH
import com.radium.inkwell.reader.api.FlipAnimation
import com.radium.inkwell.reader.api.FlipDirection
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.flip.dispatch
import com.radium.inkwell.reader.flip.tapAction
import com.radium.inkwell.reader.measure.FontRegistry
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.pageScroll
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.abs
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.VerticalDivider
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal sealed interface BilingualPart {
    data class TextBlock(val text: String, val title: Boolean, val images: List<InlineImage>) : BilingualPart
    data class Picture(val box: PageItem.ImageBox) : BilingualPart
}

internal data class InlineImage(val offset: Int, val box: PageItem.ImageBox)

/** 只取原分页露出的文字，行内图的锚点随补回的空格一起映射到双语文本。 */
internal fun RenderablePage?.bilingualParts(splitSentences: Boolean): List<BilingualPart> {
    val page = this ?: return emptyList()
    return buildList {
        for ((index, item) in page.spec.items.withIndex()) when (item) {
            is PageItem.ImageBox -> if (item.bitmapKey >= 0) add(BilingualPart.Picture(item))
            is PageItem.TextSlice -> {
                val paragraph = page.measured[item.elementIndex] ?: continue
                val start = paragraph.lineStartOffset(item.startLine)
                val end = paragraph.lineEndOffset(item.endLine).coerceIn(start, paragraph.text.length)
                val spaces = paragraph.inlineImageSpaceOffsets
                val text = paragraph.text.withInlineImageSpaces(spaces, start, end)
                val boxes = page.spec.items.asSequence().drop(index + 1)
                    .takeWhile { it is PageItem.ImageBox && it.bitmapKey < 0 }.filterIsInstance<PageItem.ImageBox>()
                val offsets = paragraph.inlineImages.asSequence().filter { it.line in item.lineRange }
                val anchors = offsets.zip(boxes) { placement, box ->
                    val sourceOffset = placement.span.offset.coerceIn(start, end)
                    InlineImage(sourceOffset - start + spaces.count { it > start && it < sourceOffset }, box)
                }
                    .toList()
                if (text.isEmpty()) {
                    if (anchors.isNotEmpty()) add(BilingualPart.TextBlock("", item.isTitle, anchors))
                    continue
                }
                if (!splitSentences || item.isTitle) {
                    add(BilingualPart.TextBlock(text, item.isTitle, anchors))
                    continue
                }
                val breaks = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(text) }
                var from = breaks.first()
                var to = breaks.next()
                while (to != BreakIterator.DONE) {
                    val segment = text.substring(from, to)
                    val leading = segment.length - segment.trimStart().length
                    val raw = segment.trim()
                    val images = anchors.filter { it.offset in from until to || (to == text.length && it.offset == to) }
                        .map { it.copy(offset = (it.offset - from - leading).coerceIn(0, raw.length)) }
                    if (raw.isNotEmpty() || images.isNotEmpty()) add(BilingualPart.TextBlock(raw, false, images))
                    from = to
                    to = breaks.next()
                }
            }
        }
    }
}

internal fun List<BilingualPart>.translationBlocks(layout: ReaderTranslationLayout): List<BilingualPart.TextBlock> = buildList {
    val paragraphs = mutableListOf<String>()
    var length = 0
    fun flush() {
        if (paragraphs.isEmpty()) return
        add(BilingualPart.TextBlock(paragraphs.joinToString("\n\n"), false, emptyList()))
        paragraphs.clear()
        length = 0
    }
    for (part in this@translationBlocks) {
        if (part is BilingualPart.Picture) {
            flush()
            continue
        }
        if (part !is BilingualPart.TextBlock || part.text.isBlank()) continue
        val text = part.text.trim()
        if (layout == ReaderTranslationLayout.INTERLEAVED || part.title) {
            flush()
            add(part.copy(text = text))
        } else {
            if (length + text.length > MAX_TRANSLATION_CHUNK_LENGTH) flush()
            paragraphs.add(text)
            length += text.length + 2
        }
    }
    flush()
}

@Composable
internal fun ReaderBilingualPage(
    page: RenderablePage,
    parts: List<BilingualPart>,
    translations: List<BilingualPart.TextBlock>,
    layout: ReaderTranslationLayout,
    spec: LayoutSpec,
    settings: ReaderSettings,
    fonts: FontRegistry,
    translation: ReaderTranslationSession,
    gesturesEnabled: Boolean,
    hasPrev: Boolean,
    hasNext: Boolean,
    onFlip: (FlipDirection) -> Unit,
    onMenu: () -> Unit,
    onDismissMenu: (() -> Unit)?,
    onOpenTranslationSettings: () -> Unit,
    onImage: (PageItem.ImageBox) -> Unit,
) {
    val verticalPaging = settings.flipAnimation == FlipAnimation.SCROLL
    val density = LocalDensity.current
    val threshold = with(density) { Dimens.gapXL.toPx() }
    val flip by rememberUpdatedState(onFlip)
    val menu by rememberUpdatedState(onMenu)
    val dismissMenu by rememberUpdatedState(onDismissMenu)
    val pagingEnabled by rememberUpdatedState(gesturesEnabled)
    val latestSettings by rememberUpdatedState(settings)
    val available by rememberUpdatedState(hasPrev to hasNext)
    fun turn(direction: FlipDirection): Boolean {
        if (!pagingEnabled || (if (direction == FlipDirection.FORWARD) !available.second else !available.first)) return false
        flip(direction)
        return true
    }
    val originalScroll = key(page.spec) { rememberScrollState() }
    val translatedScroll = key(page.spec) { rememberScrollState() }
    val scrollEnabled = gesturesEnabled || onDismissMenu != null
    val scrollPaging = remember(page.spec, verticalPaging, threshold) {
        object : NestedScrollConnection {
            private var delta = 0f
            private var turned = false
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (verticalPaging && source == NestedScrollSource.UserInput && available.y != 0f) {
                    dismissMenu?.let {
                        // 继续滚动当前页，本次手势不在边缘触发翻页。
                        turned = true
                        it()
                    }
                }
                return Offset.Zero
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!verticalPaging || !pagingEnabled || turned || source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y == 0f) {
                    delta = 0f
                    return Offset.Zero
                }
                if (delta * available.y < 0f) delta = 0f
                delta += available.y
                if (abs(delta) >= threshold) {
                    turned = turn(if (delta < 0f) FlipDirection.FORWARD else FlipDirection.BACKWARD)
                }
                return Offset.Zero
            }
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                delta = 0f
                turned = false
                return Velocity.Zero
            }
        }
    }
    val typeface = remember(fonts, spec.fontId) { fonts.resolve(spec.fontId) }
    val sourceStyle = with(density) {
        MiuixTheme.textStyles.body1.copy(
            fontFamily = typeface,
            fontSize = spec.fontSizePx.toSp(),
            lineHeight = spec.lineHeightPx.toSp(),
            fontWeight = FontWeight(spec.bodyFontWeight),
            color = Color(settings.theme.textColor),
        )
    }
    val targetStyle = sourceStyle.copy(color = Color(settings.theme.titleColor))
    val divider = Color(settings.theme.footerColor).copy(alpha = 0.25f)
    val padding = with(density) {
        Modifier.absolutePadding(
            left = spec.marginLeftPx.toDp(), right = spec.marginRightPx.toDp(),
            top = (spec.marginTopPx + spec.headerHeightPx).toDp(),
            bottom = (spec.marginBottomPx + spec.footerHeightPx).toDp(),
        )
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().nestedScroll(scrollPaging)
            .pointerInput(scrollEnabled) {
                if (!scrollEnabled) return@pointerInput
                detectTapGestures { position ->
                    val dismiss = dismissMenu
                    if (dismiss != null) {
                        dismiss()
                        return@detectTapGestures
                    }
                    if (!pagingEnabled) return@detectTapGestures
                    val settingsNow = latestSettings
                    tapAction(position.x, position.y, size.width.toFloat(), size.height.toFloat(), settingsNow.tapZones,
                        settingsNow.flipAnimation != FlipAnimation.SCROLL || settingsNow.scrollClickToFlip)
                        .dispatch({ menu() }) { turn(it) }
                }
            }
            .pointerInput(gesturesEnabled, threshold) {
                if (!gesturesEnabled) return@pointerInput
                var distance = 0f
                detectHorizontalDragGestures(
                    onDragStart = { distance = 0f },
                    onDragEnd = {
                        if (abs(distance) >= threshold) turn(if (distance < 0f) FlipDirection.FORWARD else FlipDirection.BACKWARD)
                    },
                ) { change, amount ->
                    change.consume()
                    distance += amount
                }
            }
            .semantics {
                customActions = buildList {
                    if (hasPrev) add(CustomAccessibilityAction("上一页") { turn(FlipDirection.BACKWARD) })
                    if (hasNext) add(CustomAccessibilityAction("下一页") { turn(FlipDirection.FORWARD) })
                    add(CustomAccessibilityAction("阅读菜单") {
                        val dismiss = dismissMenu
                        if (dismiss != null) dismiss() else if (pagingEnabled) menu()
                        dismiss != null || pagingEnabled
                    })
                }
            }
            .then(padding),
    ) {
        val pending = translations.firstOrNull { translation.result(it.text) == null }?.text
        val source: @Composable () -> Unit = {
            for (part in parts) OriginalPart(part, page, sourceStyle, onImage)
        }
        val target: @Composable () -> Unit = {
            for (part in translations) {
                TranslatedPart(part, part.text == pending, translation, targetStyle, onOpenTranslationSettings)
            }
        }
        val sourceScroll = Modifier.pageScroll().verticalScroll(originalScroll, enabled = scrollEnabled, overscrollEffect = null)
        val targetScroll = Modifier.pageScroll().verticalScroll(translatedScroll, enabled = scrollEnabled, overscrollEffect = null)
        when (layout) {
            ReaderTranslationLayout.INTERLEAVED -> Column(sourceScroll.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(Dimens.gapL)) {
                for (part in parts) Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
                    OriginalPart(part, page, sourceStyle, onImage)
                    if (part is BilingualPart.TextBlock) TranslatedPart(part, part.text.trim() == pending, translation, targetStyle, onOpenTranslationSettings)
                }
            }
            ReaderTranslationLayout.SPLIT -> if (maxWidth >= maxHeight) {
                Row(Modifier.fillMaxSize()) {
                    TranslationPane("原文", Modifier.weight(1f).fillMaxHeight(), sourceScroll, source)
                    VerticalDivider(color = divider)
                    TranslationPane("译文", Modifier.weight(1f).fillMaxHeight(), targetScroll, target)
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    TranslationPane("原文", Modifier.weight(1f).fillMaxWidth(), sourceScroll, source)
                    HorizontalDivider(color = divider)
                    TranslationPane("译文", Modifier.weight(1f).fillMaxWidth(), targetScroll, target)
                }
            }
            ReaderTranslationLayout.ORIGINAL -> Unit
        }
    }
}

@Composable
private fun TranslationPane(title: String, modifier: Modifier, scroll: Modifier, content: @Composable () -> Unit) {
    Column(modifier.padding(horizontal = Dimens.gapS, vertical = Dimens.gapS)) {
        Text(title, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Column(scroll.weight(1f).fillMaxWidth().padding(top = Dimens.gapS), verticalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
            content()
        }
    }
}

@Composable
private fun OriginalPart(part: BilingualPart, page: RenderablePage, style: TextStyle, onImage: (PageItem.ImageBox) -> Unit) {
    when (part) {
        is BilingualPart.Picture -> {
            val bitmap = page.images[part.box.bitmapKey]
            if (bitmap != null) Image(bitmap, "插图", Modifier.fillMaxWidth().aspectRatio(part.box.width / part.box.height))
            else if (part.box.failed || part.box.elementIndex in page.failedImages) {
                AppTextButton("插图加载失败，点按重试", onClick = { onImage(part.box) })
            }
        }
        is BilingualPart.TextBlock -> {
            val textStyle = if (part.title) style.copy(fontWeight = FontWeight.Bold) else style
            if (part.images.isEmpty()) {
                Text(part.text, style = textStyle)
            } else {
                val annotated = remember(part) {
                    buildAnnotatedString {
                        var start = 0
                        part.images.forEachIndexed { index, image ->
                            append(part.text.substring(start, image.offset))
                            appendInlineContent(index.toString(), "插图")
                            start = image.offset
                        }
                        append(part.text.substring(start))
                    }
                }
                val inline = with(LocalDensity.current) {
                    part.images.mapIndexed { index, image ->
                        index.toString() to InlineTextContent(
                            Placeholder(image.box.width.toSp(), image.box.height.toSp(), PlaceholderVerticalAlign.TextCenter),
                        ) {
                            page.images[image.box.bitmapKey]?.let { Image(it, "插图", Modifier.fillMaxSize()) }
                        }
                    }.toMap()
                }
                BasicText(annotated, style = textStyle, inlineContent = inline)
            }
        }
    }
}

@Composable
private fun TranslatedPart(
    part: BilingualPart.TextBlock,
    pending: Boolean,
    translation: ReaderTranslationSession,
    style: TextStyle,
    onOpenSettings: () -> Unit,
) {
    val text = part.text.trim()
    if (text.isEmpty()) return
    when (val translated = translation.result(text)) {
        is TranslationResult.Ready -> Text(translated.text, style = if (part.title) style.copy(fontWeight = FontWeight.Bold) else style)
        is TranslationResult.Failed -> AppTextButton(translated.message, onClick = { translation.retry(text) })
        null -> if (pending) {
            if (translation.model == null && (translation.canOpenModels || translation.canInstallEngine)) {
                AppTextButton(translation.modelStatus(), onClick = onOpenSettings)
            }
            else Text(if (translation.model != null) "正在翻译…" else translation.modelStatus(), style = MiuixTheme.textStyles.footnote1)
        }
    }
}
