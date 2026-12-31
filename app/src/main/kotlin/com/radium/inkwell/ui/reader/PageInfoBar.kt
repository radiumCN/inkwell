package com.radium.inkwell.ui.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.radium.inkwell.reader.api.BatteryDisplayStyle
import com.radium.inkwell.reader.api.PageInfoItem
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.theme.AppThemes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 页眉 + 页脚信息层：支持四槽位（页眉左/右、页脚左/右）自由配置。
 * 页眉位置跟随已经应用到正文的分页结果，系统栏临时出现时收起上移的页眉；
 * 顶部居中挖孔且页眉左右均有内容时，左右两槽分别落在挖孔两侧，不遮挡摄像头。
 */
@Composable
fun PageInfoBar(
    pageUi: ReaderPageUi,
    session: ReaderSessionUi,
    spec: LayoutSpec,
    showRaisedHeader: Boolean,
    menuProgress: State<Float>,
) {
    val density = LocalDensity.current
    val context = LocalContext.current
    val settings = session.settings
    val footerColor = remember(settings.theme.footerColor) {
        Color(settings.theme.footerColor)
    }
    val backgroundColor = remember(settings.theme.background) {
        Color(settings.theme.background)
    }
    val footerStyle = pageInfoTextStyle()
    val footerNumStyle = remember(footerStyle) { footerStyle.copy(fontFeatureSettings = "tnum") }
    val raisedHeader = spec.raisedHeader
    val showHeader = if (raisedHeader == null) spec.headerHeightPx > 0f else showRaisedHeader
    val showFooter = settings.hasVisibleFooter
    val batteryStyle = settings.batteryDisplayStyle
    val needsTime = settings.showsTimeInChrome
    val needsBattery = settings.showsBatteryInChrome

    var time by remember { mutableStateOf(currentTime()) }
    var battery by remember(context, needsBattery) { mutableStateOf<Int?>(null) }

    // 整点/每分钟系统会发 TIME_TICK，不必自己 30s 轮询；无槽位用到时间时不注册。
    DisposableEffect(context, needsTime) {
        if (!needsTime) return@DisposableEffect onDispose {}
        time = currentTime()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                time = currentTime()
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_TIME_TICK),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { context.unregisterReceiver(receiver) }
    }
    DisposableEffect(context, needsBattery) {
        if (!needsBattery) return@DisposableEffect onDispose {}
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                battery = batteryPercent(intent) ?: battery
            }
        }
        val sticky = ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        battery = batteryPercent(sticky)
        onDispose { context.unregisterReceiver(receiver) }
    }

    val bookPercent = remember(
        pageUi.chapterIndex,
        pageUi.pageInChapter,
        pageUi.rightPage,
        pageUi.rightPageCount,
        pageUi.pageCount,
        pageUi.pendingChapterProgress,
        pageUi.epubSection,
        pageUi.rightEpubSection,
        session.chapterCount,
    ) {
        bookProgressPercent(pageUi, session.chapterCount)
    }
    val dual = spec.spread
    val leftPageNum = (pageUi.leftEpubSection?.pageInSection ?: pageUi.pageInChapter) + 1
    val leftPageTotal = pageUi.leftEpubSection?.pageCount ?: pageUi.pageCount
    val rightPage = pageUi.rightPage
    val rightPageNum = (pageUi.rightEpubSection?.pageInSection ?: rightPage?.spec?.pageIndexInChapter)?.plus(1)?.takeIf { dual != null }
    val rightPageTotal = pageUi.rightEpubSection?.pageCount ?: pageUi.rightPageCount.takeIf { it > 0 } ?: pageUi.pageCount
    val crossChapter = dual != null && rightPage != null && (rightPage.spec.chapterIndex != pageUi.chapterIndex ||
        pageUi.rightEpubSection?.entry?.key != pageUi.leftEpubSection?.entry?.key)
    val slotData = PageInfoSlotData(
        bookTitle = session.bookTitle,
        chapterTitle = pageUi.chapterTitle,
        pageLabel = if (pageUi.pendingChapterProgress != null) "…" else "$leftPageNum / $leftPageTotal",
        progressLabel = "${"%.1f".format(bookPercent)}%",
        time = time,
        battery = battery,
        batteryStyle = batteryStyle,
        color = footerColor,
        background = backgroundColor,
        textStyle = footerStyle,
        numStyle = footerNumStyle,
    )

    val marginLeft = with(density) { spec.marginLeftPx.toDp() }
    val marginRight = with(density) { spec.marginRightPx.toDp() }
    val footerBottom = with(density) { spec.marginBottomPx.toDp() }

    Box(Modifier.fillMaxSize()) {
        if (dual != null) {
            val leftColStart = with(density) { dual.leftColumnX.toDp() }
            val leftColRightPad = with(density) { (spec.viewportWidthPx - dual.leftColumnX - dual.columnWidthPx).coerceAtLeast(0f).toDp() }
            val rightColStart = with(density) { dual.rightColumnX.toDp() }
            val rightColRightPad = with(density) { (spec.viewportWidthPx - dual.rightColumnX - dual.columnWidthPx).coerceAtLeast(0f).toDp() }
            // 双栏默认槽位（左章名/右空）下：同章左书名右章名；跨章对开时左右各显示各自所属章节名。
            val dualDefaultHeader = settings.headerLeft == PageInfoItem.CHAPTER_TITLE && settings.headerRight == PageInfoItem.NONE
            val leftHeaderItem = when {
                dualDefaultHeader && crossChapter -> PageInfoItem.CHAPTER_TITLE
                dualDefaultHeader -> PageInfoItem.BOOK_TITLE
                else -> settings.headerLeft
            }
            val rightHeaderItem = if (dualDefaultHeader) PageInfoItem.CHAPTER_TITLE else settings.headerRight
            val rightSlotData = if (rightPageNum != null) {
                slotData.copy(
                    chapterTitle = pageUi.rightChapterTitle.ifEmpty { pageUi.chapterTitle },
                    pageLabel = if (pageUi.pendingChapterProgress != null) "…" else "$rightPageNum / $rightPageTotal",
                )
            } else {
                slotData.copy(pageLabel = "")
            }

            if (showHeader) {
                val top = with(density) { (raisedHeader?.topPx ?: spec.marginTopPx).toDp() }
                val chapterFade = if (raisedHeader == null) Modifier else Modifier.graphicsLayer {
                    alpha = (1f - 2f * menuProgress.value).coerceIn(0f, 1f)
                }
                if (leftHeaderItem != PageInfoItem.NONE) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth()
                            .absolutePadding(left = leftColStart, right = leftColRightPad, top = top)
                            .then(chapterFade),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        PageInfoSlotContent(leftHeaderItem, slotData, alignEnd = false)
                    }
                }
                if (rightHeaderItem != PageInfoItem.NONE && pageUi.rightPage != null) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .fillMaxWidth()
                            .absolutePadding(left = rightColStart, right = rightColRightPad, top = top)
                            .then(chapterFade),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        PageInfoSlotContent(rightHeaderItem, rightSlotData, alignEnd = true)
                    }
                }
            }

            if (showFooter) {
                if (settings.footerLeft != PageInfoItem.NONE) {
                    Box(
                        Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .absolutePadding(left = leftColStart, right = leftColRightPad, bottom = footerBottom),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        PageInfoSlotContent(settings.footerLeft, slotData, alignEnd = false)
                    }
                }
                val rightFooterLeft = if (rightPageNum != null && settings.footerLeft == PageInfoItem.PAGE) {
                    PageInfoItem.PAGE
                } else {
                    PageInfoItem.NONE
                }
                PageInfoSlotBar(
                    leftItem = rightFooterLeft,
                    rightItem = settings.footerRight,
                    data = rightSlotData,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .absolutePadding(left = rightColStart, right = rightColRightPad, bottom = footerBottom),
                )
            }
        } else {
            if (showHeader) {
                val top = with(density) { (raisedHeader?.topPx ?: spec.marginTopPx).toDp() }
                val chapterFade = if (raisedHeader == null) Modifier else Modifier.graphicsLayer {
                    // 页眉先淡出，章名再在菜单栏里淡入。
                    alpha = (1f - 2f * menuProgress.value).coerceIn(0f, 1f)
                }
                val trailingSpan = raisedHeader?.trailingSpan
                if (raisedHeader != null && trailingSpan != null) {
                    val startLeft = with(density) { raisedHeader.leftInsetPx.toDp() }
                    val startRight = with(density) { raisedHeader.rightInsetPx.toDp() }
                    val endLeft = with(density) { trailingSpan.leftInsetPx.toDp() }
                    val endRight = with(density) { trailingSpan.rightInsetPx.toDp() }
                    if (settings.headerLeft != PageInfoItem.NONE) {
                        Box(
                            Modifier
                                .align(Alignment.TopStart)
                                .fillMaxWidth()
                                .absolutePadding(left = startLeft, right = startRight, top = top)
                                .then(chapterFade),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            PageInfoSlotContent(settings.headerLeft, slotData, alignEnd = false)
                        }
                    }
                    if (settings.headerRight != PageInfoItem.NONE) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .fillMaxWidth()
                                .absolutePadding(left = endLeft, right = endRight, top = top)
                                .then(chapterFade),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            PageInfoSlotContent(settings.headerRight, slotData, alignEnd = true)
                        }
                    }
                } else {
                    val left = with(density) { (raisedHeader?.leftInsetPx ?: spec.marginLeftPx).toDp() }
                    val right = with(density) { (raisedHeader?.rightInsetPx ?: spec.marginRightPx).toDp() }
                    PageInfoSlotBar(
                        leftItem = settings.headerLeft,
                        rightItem = settings.headerRight,
                        data = slotData,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .fillMaxWidth()
                            .absolutePadding(left = left, right = right, top = top)
                            .then(chapterFade),
                    )
                }
            }

            if (showFooter) {
                PageInfoSlotBar(
                    leftItem = settings.footerLeft,
                    rightItem = settings.footerRight,
                    data = slotData,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .absolutePadding(left = marginLeft, right = marginRight, bottom = footerBottom),
                )
            }
        }
    }
}

private data class PageInfoSlotData(
    val bookTitle: String,
    val chapterTitle: String,
    val pageLabel: String,
    val progressLabel: String,
    val time: String,
    val battery: Int?,
    val batteryStyle: BatteryDisplayStyle,
    val color: Color,
    val background: Color,
    val textStyle: TextStyle,
    val numStyle: TextStyle,
)

@Composable
private fun PageInfoSlotBar(
    leftItem: PageInfoItem,
    rightItem: PageInfoItem,
    data: PageInfoSlotData,
    modifier: Modifier = Modifier,
) {
    val hasLeft = leftItem != PageInfoItem.NONE
    val hasRight = rightItem != PageInfoItem.NONE
    if (!hasLeft && !hasRight) return
    when {
        hasLeft && !hasRight -> Box(modifier, contentAlignment = Alignment.CenterStart) {
            PageInfoSlotContent(leftItem, data, alignEnd = false)
        }
        !hasLeft && hasRight -> Box(modifier, contentAlignment = Alignment.CenterEnd) {
            PageInfoSlotContent(rightItem, data, alignEnd = true)
        }
        leftItem.flexible && rightItem.flexible -> {
            // 双长文本（如书名 + 章节名）：未溢出时各按自然宽度贴两侧，溢出时按余量优先让给更长的一侧并各自省略。
            val gapPx = with(LocalDensity.current) { Dimens.gapS.roundToPx() }
            Layout(
                modifier = modifier,
                content = {
                    PageInfoSlotContent(leftItem, data, alignEnd = false)
                    PageInfoSlotContent(rightItem, data, alignEnd = true)
                },
            ) { measurables, constraints ->
                val maxW = constraints.maxWidth
                val avail = (maxW - gapPx).coerceAtLeast(0)
                val loose = constraints.copy(minWidth = 0, maxWidth = avail)
                val leftNatural = measurables[0].maxIntrinsicWidth(constraints.maxHeight).coerceAtMost(avail)
                val rightNatural = measurables[1].maxIntrinsicWidth(constraints.maxHeight).coerceAtMost(avail)
                val (leftBudget, rightBudget) = allocateTwoFlexibleWidths(leftNatural, rightNatural, avail)
                val leftPlaceable = measurables[0].measure(loose.copy(maxWidth = leftBudget))
                val rightPlaceable = measurables[1].measure(loose.copy(maxWidth = rightBudget))
                val height = maxOf(leftPlaceable.height, rightPlaceable.height)
                layout(maxW, height) {
                    leftPlaceable.placeRelative(0, (height - leftPlaceable.height) / 2)
                    rightPlaceable.placeRelative(maxW - rightPlaceable.width, (height - rightPlaceable.height) / 2)
                }
            }
        }
        !leftItem.flexible && rightItem.flexible -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            PageInfoSlotContent(leftItem, data, alignEnd = false)
            Spacer(Modifier.width(Dimens.gapS))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                PageInfoSlotContent(rightItem, data, alignEnd = true)
            }
        }
        else -> Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                PageInfoSlotContent(leftItem, data, alignEnd = false)
            }
            Spacer(Modifier.width(Dimens.gapS))
            PageInfoSlotContent(rightItem, data, alignEnd = true)
        }
    }
}

internal fun allocateTwoFlexibleWidths(leftNatural: Int, rightNatural: Int, available: Int): Pair<Int, Int> {
    if (available <= 0) return 0 to 0
    if (leftNatural + rightNatural <= available) return leftNatural to rightNatural
    val half = available / 2
    return when {
        leftNatural <= half -> leftNatural to (available - leftNatural)
        rightNatural <= half -> (available - rightNatural) to rightNatural
        else -> half to (available - half)
    }
}

@Composable
private fun PageInfoSlotContent(
    item: PageInfoItem,
    data: PageInfoSlotData,
    alignEnd: Boolean,
) {
    val textAlign = if (alignEnd) TextAlign.End else TextAlign.Start
    when (item) {
        PageInfoItem.NONE -> Unit
        PageInfoItem.BOOK_TITLE -> Text(
            data.bookTitle,
            color = data.color,
            style = data.textStyle,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        PageInfoItem.CHAPTER_TITLE -> Text(
            data.chapterTitle,
            color = data.color,
            style = data.textStyle,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        PageInfoItem.PAGE -> Text(
            data.pageLabel,
            color = data.color,
            style = data.numStyle,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        PageInfoItem.PROGRESS -> Text(
            data.progressLabel,
            color = data.color,
            style = data.numStyle,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        PageInfoItem.PAGE_AND_PROGRESS -> Text(
            "${data.pageLabel}  ·  ${data.progressLabel}",
            color = data.color,
            style = data.numStyle,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        PageInfoItem.TIME -> Text(
            data.time,
            color = data.color,
            style = data.numStyle,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        PageInfoItem.BATTERY -> data.battery?.let { level ->
            BatteryIndicator(
                level = level,
                style = data.batteryStyle,
                color = data.color,
                background = data.background,
            )
        }
        PageInfoItem.TIME_AND_BATTERY -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                data.time,
                color = data.color,
                style = data.numStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            data.battery?.let { level ->
                Spacer(Modifier.width(Dimens.gapS))
                BatteryIndicator(
                    level = level,
                    style = data.batteryStyle,
                    color = data.color,
                    background = data.background,
                )
            }
        }
        PageInfoItem.PROGRESS_AND_TIME -> Text(
            "${data.progressLabel}  ·  ${data.time}",
            color = data.color,
            style = data.numStyle,
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        PageInfoItem.PROGRESS_TIME_BATTERY -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "${data.progressLabel}  ·  ${data.time}",
                color = data.color,
                style = data.numStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            data.battery?.let { level ->
                Spacer(Modifier.width(Dimens.gapS))
                BatteryIndicator(
                    level = level,
                    style = data.batteryStyle,
                    color = data.color,
                    background = data.background,
                )
            }
        }
    }
}

/**
 * 页眉/页脚小字的样式：排版角色 footnote1（13sp），正文性小字的下限。
 *
 * 从前裸写 11.sp，低于规范的下限，也不跟排版令牌走。分页给页眉页脚预留的那两条带
 * （ReaderScreen 的 buildLayoutSpec）按这里的行高兜底 —— 两边必须读同一个，否则调大系统字号后
 * 页脚的字就压进正文里了。
 *
 * 行高必须是 **sp**：Miuix 的 footnote1 不带行高（Unspecified），buildLayoutSpec 读到非 sp 就只按 dp 兜底，
 * 系统字号放大后两条带不再跟着撑开。这里补一个 18sp —— 正好等于默认的页脚带高 18dp
 * （页眉带 18 + gapS = 26dp 也与默认值相等），默认字号下排版一个像素都不变。
 */
@Composable
@ReadOnlyComposable
internal fun pageInfoTextStyle(): TextStyle = MiuixTheme.textStyles.footnote1.copy(lineHeight = 18.sp)

@Composable
internal fun BatteryIndicator(level: Int, style: BatteryDisplayStyle, color: Color, background: Color) {
    val percent = "$level%"
    val textStyle = pageInfoTextStyle().copy(fontFeatureSettings = "tnum")
    Row(
        Modifier.clearAndSetSemantics { contentDescription = "电量 $percent" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (style != BatteryDisplayStyle.PERCENT_ONLY) {
            BatteryIcon(level, style == BatteryDisplayStyle.PERCENT_INSIDE, color, background, textStyle)
        }
        if (style == BatteryDisplayStyle.PERCENT_ONLY || style == BatteryDisplayStyle.PERCENT_OUTSIDE) {
            Text(
                percent,
                modifier = if (style == BatteryDisplayStyle.PERCENT_OUTSIDE) Modifier.padding(start = Dimens.gapXS) else Modifier,
                color = color,
                style = textStyle,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun BatteryIcon(level: Int, showNumber: Boolean, color: Color, background: Color, textStyle: TextStyle) {
    val badgeSize = MiuixTheme.textStyles.footnote2.fontSize
    val numberStyle = remember(textStyle, badgeSize) {
        textStyle.copy(fontSize = badgeSize, lineHeight = TextUnit.Unspecified, fontWeight = FontWeight.SemiBold)
    }
    val measurer = rememberTextMeasurer()
    // 三种样式都按满电数字预留空间，电量变化时图标宽度不跳，放大系统字号时也一起撑开。
    val fullNumber = remember(measurer, numberStyle) {
        measurer.measure("100", style = numberStyle, maxLines = 1, softWrap = false)
    }
    val number = if (showNumber) {
        remember(measurer, level, numberStyle, fullNumber) {
            if (level == 100) fullNumber
            else measurer.measure(level.toString(), style = numberStyle, maxLines = 1, softWrap = false)
        }
    } else {
        null
    }
    val density = LocalDensity.current
    val width = maxOf(
        Dimens.readerBatteryIconWidth,
        with(density) { fullNumber.size.width.toDp() } + Dimens.gapXS + Dimens.strokeThick,
    )
    val height = maxOf(Dimens.readerBatteryIconHeight, with(density) { fullNumber.size.height.toDp() })
    val numberColor = if (showNumber) {
        remember(background, color) { AppThemes.readableOn(background.copy(alpha = 1f), color) }
    } else {
        Color.Unspecified
    }

    Canvas(Modifier.size(width = width, height = height)) {
        val bodyWidth = size.width - batteryTipWidth()
        val bodyRadius = 3.dp.toPx()
        if (number != null && bodyWidth >= number.size.width && size.height >= number.size.height) {
            drawRoundRect(color, size = Size(bodyWidth, size.height), cornerRadius = CornerRadius(bodyRadius))
            drawText(
                textLayoutResult = number,
                color = numberColor,
                topLeft = Offset((bodyWidth - number.size.width) / 2f, (size.height - number.size.height) / 2f),
            )
        } else {
            val stroke = Dimens.strokeThin.roundToPx().coerceAtLeast(1).toFloat()
            val fillInset = 2 * stroke
            if (bodyWidth <= fillInset * 2 || size.height <= fillInset * 2) return@Canvas
            // 描边沿路径居中，内缩半个线宽让外沿正好贴住画布边。
            drawRoundRect(
                color = color,
                topLeft = Offset(stroke / 2, stroke / 2),
                size = Size(bodyWidth - stroke, size.height - stroke),
                cornerRadius = CornerRadius(bodyRadius - stroke / 2),
                style = Stroke(stroke),
            )
            // 填充与外框同心，满电时四边留同样宽的缝。
            if (level > 0) {
                val fillMax = bodyWidth - fillInset * 2
                drawRoundRect(
                    color = color,
                    topLeft = Offset(fillInset, fillInset),
                    size = Size((fillMax * level / 100f).coerceAtLeast(1f), size.height - fillInset * 2),
                    cornerRadius = CornerRadius((bodyRadius - fillInset).coerceAtLeast(0f)),
                )
            }
        }
        drawBatteryTip(color, bodyWidth)
    }
}

private fun DrawScope.batteryTipWidth(): Float = 1.5.dp.roundToPx().coerceAtLeast(1).toFloat()

/** 正极紧贴外框，只圆右边两个角，避免接缝处留空。 */
private fun DrawScope.drawBatteryTip(color: Color, bodyWidth: Float) {
    val tipInset = ((size.height - Dimens.gapXS.toPx()) / 2).roundToInt().coerceAtLeast(0).toFloat()
    val tipRadius = CornerRadius(minOf(size.width - bodyWidth, (size.height - tipInset * 2) / 2))
    drawPath(
        Path().apply {
            addRoundRect(
                RoundRect(
                    left = bodyWidth,
                    top = tipInset,
                    right = size.width,
                    bottom = size.height - tipInset,
                    topRightCornerRadius = tipRadius,
                    bottomRightCornerRadius = tipRadius,
                ),
            )
        },
        color = color,
    )
}

private fun currentTime(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

private fun batteryPercent(intent: Intent?): Int? {
    intent ?: return null
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    return if (level >= 0 && scale > 0) (level.coerceAtMost(scale) * 100L / scale).toInt() else null
}

/**
 * 全书阅读进度（0..100）：章节 + 章内页比例。页脚与阅读菜单的进度行共用一个算法 —— 两处各算一遍的话，
 * 菜单里写着 32.0%、底下页脚写着 32.1%。
 */
internal fun bookProgressPercent(page: ReaderPageUi, chapterCount: Int): Float {
    (page.rightEpubSection ?: page.epubSection)?.let { section ->
        val fraction = (section.pageInSection + 1f) / section.pageCount.coerceAtLeast(1)
        return ((section.entry.key + fraction) / section.count * 100f).coerceIn(0f, 100f)
    }
    if (chapterCount <= 0) return 0f
    page.pendingChapterProgress?.let { fraction ->
        return ((page.chapterIndex + fraction) / chapterCount * 100f).coerceIn(0f, 100f)
    }
    val right = page.rightPage
    if (right != null) {
        val rightTotal = page.rightPageCount.takeIf { it > 0 } ?: page.pageCount
        val rightFraction = if (rightTotal > 0) ((right.spec.pageIndexInChapter + 1f) / rightTotal).coerceAtMost(1f) else 0f
        return ((right.spec.chapterIndex + rightFraction) / chapterCount * 100f).coerceIn(0f, 100f)
    }
    val pageFraction = if (page.pageCount > 0) ((page.pageInChapter + 1f) / page.pageCount).coerceAtMost(1f) else 0f
    return ((page.chapterIndex + pageFraction) / chapterCount * 100f).coerceIn(0f, 100f)
}
