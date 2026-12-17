package com.radium.inkwell.ui.reader

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.util.lerp
import com.radium.inkwell.reader.render.SelectionEnd
import com.radium.inkwell.reader.render.SelectionHandlePosition
import com.radium.inkwell.ui.components.AppSurface
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.blockTouchesBelow
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.smallGlassStroke
import com.radium.inkwell.ui.components.squircleShape
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val PREVIEW_LINES = 2

@Composable
internal fun ReaderSelectionTranslationCard(
    source: String,
    handles: Map<SelectionEnd, SelectionHandlePosition>,
    contentTop: Float,
    contentBottom: Float,
    expanded: Boolean,
    session: ReaderTranslationSession,
    onExpand: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenModels: () -> Unit,
    onCopy: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    pageBackdrop: LayerBackdrop? = null,
) {
    val result = session.result(source)
    val translated = (result as? TranslationResult.Ready)?.text
    val message = if (session.model == null) session.modelStatus() else result.message()
    val scheme = MiuixTheme.colorScheme
    val overlayColor = readerOverlayColor()
    val popupStyle = com.radium.inkwell.ui.components.LocalPopupStyle.current
    val effectiveBackdrop = pageBackdrop.takeIf { popupStyle.usesGlass }
    val glass = effectiveBackdrop != null
    val floor = if (glass) readerGlassFloor(overlayColor, scheme.onSurface, soft = popupStyle.isSoftGlass) else overlayColor
    val textColor = remember(scheme.onBackground, floor) { AppThemes.readableOn(scheme.onBackground, floor) }
    val actionColor = remember(scheme.primary, floor) { AppThemes.readableOn(scheme.primary, floor) }
    val shape = remember { squircleShape(AppShapes.radiusLarge) }
    val bodyStyle = MiuixTheme.textStyles.body1
    val measure = rememberTextMeasurer()
    val previewHeight = remember(measure, bodyStyle) { measure.measure("译\n文", style = bodyStyle).size.height }
    val cutout = WindowInsets.displayCutout
    var canExpand by remember(translated) { mutableStateOf(false) }
    var compactHeight by remember(source) { mutableIntStateOf(0) }
    val motion = AppTheme.motionScheme
    val progress = animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = if (expanded) motion.defaultSpatialSpec() else motion.fastSpatialSpec(),
        label = "selectionTranslationExpansion",
    )
    val hasExpansion by remember(progress) { derivedStateOf { progress.value > 0f } }
    val useExpandedContent = expanded || hasExpansion
    val buttonPadding = PaddingValues(horizontal = Dimens.gapS)

    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val margin = with(density) { Dimens.screenPadding.roundToPx() }
        val left = (cutout.getLeft(density, direction) + margin).coerceAtMost(width / 2)
        val right = (width - cutout.getRight(density, direction) - margin).coerceAtLeast(left)
        val gap = with(density) { Dimens.gapS.roundToPx() }
        val top = (contentTop.roundToInt() + gap).coerceIn(0, height)
        val bottom = (contentBottom.roundToInt() - gap).coerceIn(top, height)
        val available = bottom - top
        val cardWidth = minOf(right - left, with(density) { Dimens.selectionTranslationMaxWidth.roundToPx() })
        val controlsHeight = with(density) { Dimens.touchTarget.roundToPx() * 2 + Dimens.gapXS.roundToPx() * 2 }
        val previewSpace = previewHeight + controlsHeight
        val start = handles[SelectionEnd.START]
        val end = handles[SelectionEnd.END]
        val beforeSelection = start?.let { (2 * it.lineCenterY - it.anchor.y).roundToInt() - gap } ?: top
        val handleBottom = with(density) { (Dimens.selectionHandleCenterOffset + Dimens.selectionHandleWidth / 2).roundToPx() }
        val afterSelection = end?.let {
            it.anchor.y.roundToInt() + handleBottom + gap
        } ?: bottom
        fun anchorFor(cardHeight: Int) = selectionTranslationAnchor(top, bottom, beforeSelection, afterSelection, previewSpace, cardHeight)

        val compactTarget = (compactHeight.takeIf { it > 0 } ?: previewSpace).coerceAtMost(available)
        val expansionAnchor = anchorFor(compactTarget)
        val bodyWidth = (cardWidth - gap * 4).coerceAtLeast(0)
        val bodyHeight = remember(useExpandedContent, message, measure, bodyStyle, bodyWidth) {
            if (useExpandedContent) measure.measure(message, style = bodyStyle, constraints = Constraints(maxWidth = bodyWidth)).size.height
            else 0
        }
        val expandedHeight = (bodyHeight + controlsHeight).coerceIn(compactTarget, available)
        val expandedTop = expansionAnchor.expandedTop(compactTarget, expandedHeight, top, bottom)
        val needsScroll = useExpandedContent && bodyHeight > expandedHeight - controlsHeight

        Layout(modifier = Modifier.matchParentSize(), content = {
            AppSurface(
                cornerRadius = AppShapes.radiusLarge,
                color = if (glass) Color.Transparent else overlayColor,
                contentColor = textColor,
                borderColor = scheme.dividerLine.takeUnless { glass },
                modifier = Modifier
                    .readerGlass(
                        backdrop = effectiveBackdrop,
                        shape = shape,
                        tint = overlayColor,
                        stroke = smallGlassStroke(dark = overlayColor.luminance() < 0.5f),
                        opticalCornerRadius = AppShapes.radiusLarge,
                    )
                    .blockTouchesBelow()
                    .onSizeChanged { if (!useExpandedContent) compactHeight = it.height },
            ) {
                Column(Modifier.padding(horizontal = Dimens.gapS, vertical = Dimens.gapXS)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (useExpandedContent) {
                            Text(
                                "选区译文", Modifier.weight(1f).padding(horizontal = Dimens.gapS),
                                style = MiuixTheme.textStyles.body2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                AppTextButton(session.language.label, onOpenSettings, contentPadding = buttonPadding, contentColor = actionColor)
                            }
                        }
                        AppTextButton("复制", { translated?.let(onCopy) }, enabled = translated != null, contentPadding = buttonPadding, contentColor = actionColor)
                        AppTextButton("关闭", onDismiss, contentPadding = buttonPadding, contentColor = actionColor)
                    }
                    val body = if (useExpandedContent) {
                        Modifier.weight(1f).fillMaxWidth().then(
                            if (needsScroll) Modifier.pageScroll().verticalScroll(rememberScrollState(), overscrollEffect = null)
                            else Modifier,
                        )
                    } else Modifier.fillMaxWidth()
                    Text(
                        message,
                        modifier = body.padding(horizontal = Dimens.gapS).semantics { liveRegion = LiveRegionMode.Polite },
                        style = bodyStyle,
                        maxLines = if (useExpandedContent) Int.MAX_VALUE else PREVIEW_LINES,
                        overflow = TextOverflow.Ellipsis,
                        onTextLayout = { if (!useExpandedContent && translated != null) canExpand = it.hasVisualOverflow },
                    )
                    val actions = if (useExpandedContent) Modifier.fillMaxWidth() else Modifier.align(Alignment.End)
                    Row(actions, verticalAlignment = Alignment.CenterVertically) {
                        when {
                            useExpandedContent -> {
                                AppTextButton(session.language.label, onOpenSettings, contentPadding = buttonPadding, contentColor = actionColor)
                                Spacer(Modifier.weight(1f))
                                AppTextButton("收起", { onExpand(false) }, contentPadding = buttonPadding, contentColor = actionColor)
                            }
                            canExpand -> AppTextButton("展开译文", { onExpand(true) }, contentPadding = buttonPadding, contentColor = actionColor)
                            result is TranslationResult.Failed -> AppTextButton("重试", { session.retry(source) }, contentPadding = buttonPadding, contentColor = actionColor)
                            session.canInstallEngine -> TranslationEngineInstallAction(contentPadding = buttonPadding, contentColor = actionColor)
                            session.model == null && session.canOpenModels -> AppTextButton("打开翻译模型", onOpenModels, contentPadding = buttonPadding, contentColor = actionColor)
                        }
                    }
                }
            }
        }) { measurables, _ ->
            // 伸缩共用线性进度。预先算好文字高度和扩张方向，避免每帧重新测全文。
            val fraction = progress.value
            val cardHeight = if (useExpandedContent) lerp(compactTarget, expandedHeight, fraction) else available
            val card = measurables.single().measure(
                Constraints(minWidth = cardWidth, maxWidth = cardWidth, minHeight = if (useExpandedContent) cardHeight else 0, maxHeight = cardHeight),
            )
            val selectionCenter = if (start != null && end != null && start.lineCenterY == end.lineCenterY) {
                ((start.anchor.x + end.anchor.x) / 2).roundToInt()
            } else (left + right) / 2
            val x = (selectionCenter - card.width / 2).coerceIn(left, right - card.width)
            val y = if (useExpandedContent) lerp(expansionAnchor.top(compactTarget), expandedTop, fraction)
                else anchorFor(card.height).top(card.height)
            layout(width, height) { card.place(x, y) }
        }
    }
}

internal data class SelectionTranslationAnchor(val edge: Int, val growsDown: Boolean) {
    fun top(cardHeight: Int): Int = if (growsDown) edge else edge - cardHeight
    fun availableHeight(top: Int, bottom: Int): Int = if (growsDown) bottom - edge else edge - top

    fun expandedTop(compactHeight: Int, expandedHeight: Int, viewportTop: Int, viewportBottom: Int): Int {
        if (expandedHeight <= availableHeight(viewportTop, viewportBottom)) return top(expandedHeight)
        val compactTop = top(compactHeight)
        val oppositeTop = if (growsDown) compactTop + compactHeight - expandedHeight else compactTop
        if (oppositeTop >= viewportTop && oppositeTop + expandedHeight <= viewportBottom) return oppositeTop
        // 两侧都放不下时从原有卡片向两侧扩展，直到占满可用范围。
        return top(expandedHeight).coerceIn(viewportTop, viewportBottom - expandedHeight)
    }
}

internal fun selectionTranslationAnchor(
    top: Int,
    bottom: Int,
    beforeSelection: Int,
    afterSelection: Int,
    reservedHeight: Int,
    cardHeight: Int,
): SelectionTranslationAnchor {
    val roomBelow = bottom - afterSelection
    val roomAbove = beforeSelection - top
    val placeBelow = roomBelow >= reservedHeight || (roomAbove < reservedHeight && roomBelow >= roomAbove)
    val wanted = if (placeBelow) afterSelection else beforeSelection - cardHeight
    val cardTop = wanted.coerceIn(top, bottom - cardHeight)
    val cardBottom = cardTop + cardHeight
    // 选区占满纸面时，先保证紧凑卡可见，再使用卡片剩余空间较多的一侧。
    val growsDown = if (cardTop == wanted) placeBelow else bottom - cardBottom >= cardTop - top
    return SelectionTranslationAnchor(if (growsDown) cardTop else cardBottom, growsDown)
}
