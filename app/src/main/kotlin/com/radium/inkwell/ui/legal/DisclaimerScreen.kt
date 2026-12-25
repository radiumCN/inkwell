package com.radium.inkwell.ui.legal

import android.content.Context
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.rememberBarBlurDeferral
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.ChipRow
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.components.NO_BROWSER_MESSAGE
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.animationsEnabled
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.rememberExternalLinkOpener
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.topBarScroll
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import com.radium.inkwell.update.UpdateChecker
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 用户协议与免责声明（只读）。关于页、欢迎页进的都是这一页。
 *
 * 正文来自 `assets/legal/disclaimer.txt`，与仓库根目录 [DISCLAIMER.md] 保持同文；
 * 改条文时两处一起改，避免应用内与 GitHub 文档各说各话。
 *
 * 从前整篇是一个 14sp 的 Text：一个样式从头排到尾，「一、」「1.」都埋在正文里，想找「隐私」那节只能从头扫；
 * 设置类页面都是灰底白卡，只有这页是一整块字。现在按 [parseDisclaimer] 认出的结构排（条文一个字不改）：
 * - 「特别提示」单独一张淡强调底的卡，「用了就算同意」那句一进来就看得到；
 * - 每一节一个小标题（序号放进小色块 —— 单独一个强调色的「一」看着像一道破折号），条款装进白卡，
 *   编号单独一列、换行后文字和第一行对齐（悬挂缩进），行高 1.7；
 * - 顶栏下一条节 chip：滚到哪节亮哪节，点一下跳过去（[jumpTo]）；
 * - 末尾注明与 DISCLAIMER.md 同文，「在 GitHub 上查看」走外链确认。正文可长按选中复制 —— 条文常要被引用。
 */
@Composable
fun DisclaimerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    // 文件读取和条文解析离开主线程。正文保留同一个选择区，可跨节复制。
    val doc = produceState<DisclaimerDoc?>(null, context) {
        value = withContext(Dispatchers.IO) { parseDisclaimer(loadDisclaimer(context)) }
    }.value
    val sections = doc?.sections.orEmpty()
    val messages = remember { MessageBus() }
    val snackbar = rememberAppSnackbarHostState()
    CollectMessages(messages, snackbar)
    val links = rememberExternalLinkOpener { messages.emit(NO_BROWSER_MESSAGE) }

    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()
    val scroll = rememberScrollState()
    val animate = animationsEnabled()
    val spatial = AppTheme.motionScheme.defaultSpatialSpec<Float>()
    val density = LocalDensity.current
    val topGapPx = with(density) { CONTENT_TOP_GAP.roundToPx() }
    val spyTolerancePx = with(density) { Dimens.gapS.roundToPx() }

    // 每一节在正文里的纵坐标（px，从正文顶端算，不含顶栏）。节 chip 据它跳过去、滚动时据它亮哪一节
    val sectionTops = remember { mutableStateMapOf<Int, Int>() }
    // 末节滚不到顶栏下。重建时按所选章节重新定位，不能拿旧字号下的像素位置反推章节。
    var pinned by rememberSaveable { mutableStateOf<Int?>(null) }
    var animateJump by remember { mutableStateOf(false) }
    // 条文加载后重建索引，避免滚动时仍按初始的空文档选节。只有亮起的节变化才重组顶栏。
    val selected by remember(sections.size, topGapPx, spyTolerancePx) {
        derivedStateOf(structuralEqualityPolicy()) {
            pinned ?: activeSection(sectionTops, sections.size, scroll.value - topGapPx + spyTolerancePx)
        }
    }

    /**
     * 选中的一节停在收起后的窄栏底下。程序滚动不走 nestedScroll，顶栏不会自己收起，
     * 这里一起把它收了 —— 否则大标题还撑着，节标题落在它下面一大截。
     * 停的位置和顶栏高度无关：正文顶上垫的是「顶栏高度 + [CONTENT_TOP_GAP]」，滚过「节的纵坐标 + [CONTENT_TOP_GAP]」，
     * 这一节的上沿就正好贴着栏底（标题自己带着上边距）。
     */
    LaunchedEffect(pinned, doc) {
        val index = pinned ?: return@LaunchedEffect
        if (doc == null) return@LaunchedEffect
        if (index !in sections.indices) {
            pinned = null
            return@LaunchedEffect
        }
        // 等分帧排版完成。连点其他节时，旧的等待、顶栏动画和正文动画一起取消。
        val top = snapshotFlow { sectionTops[index] }.filterNotNull().first()
        val bar = topBarScroll.state
        val target = top + topGapPx
        if (animate && animateJump) {
            coroutineScope {
                launch {
                    animate(bar.heightOffset, bar.heightOffsetLimit, animationSpec = spatial) { v, _ -> bar.heightOffset = v }
                }
                launch { scroll.animateScrollTo(target, spatial) }
            }
        } else {
            bar.heightOffset = bar.heightOffsetLimit
            scroll.scrollTo(target)
        }
        // 手动滚动后解除固定，即使滚回相同像素也不再恢复旧选择。
        val stoppedAt = scroll.value
        snapshotFlow { scroll.value }.first { it != stoppedAt }
        if (pinned == index) pinned = null
    }

    AppScaffold(
        modifier = Modifier.topBarScroll(topBarScroll),
        containerColor = pageColor,
        deferBarBlur = rememberBarBlurDeferral(scroll),
        snackbarHost = { AppSnackbarHost(snackbar) },
        topBar = {
            AppTopBar(
                "用户协议与免责声明",
                topBarScroll,
                onBack = onBack,
                containerColor = pageColor,
                bottomContent = {
                    if (sections.size > 1) {
                        ChipRow(
                            options = remember(sections) { sections.map { it.shortTitle } },
                            selectedIndex = selected,
                            onSelect = {
                                animateJump = true
                                pinned = it
                            },
                            contentPadding = PaddingValues(horizontal = Dimens.listHorizontal, vertical = Dimens.gapXS),
                            bringSelectedIntoView = true,
                        )
                    }
                },
            )
        },
    ) { padding ->
        // 等正文就绪再挂滚动容器，否则恢复页面时空内容会把上次的滚动位置夹到 0。
        if (doc == null) return@AppScaffold
        // 首屏先排提示和前两节，其余条文分帧追加。恢复滚动位置或移除动画时直接排全文。
        val count = doc.blocks.size
        val initial = remember(doc) { if (animate && scroll.value == 0) minOf(3, count) else count }
        val visible by produceState(initial, doc) {
            while (value < count) {
                withFrameNanos { }
                value = minOf(value + 3, count)
            }
        }
        // 顶栏、导航栏的高度都垫在滚动内容首尾：内容能滚到玻璃顶栏和手势条下面（见 AppScaffold）
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding.horizontalOnly())
                .pageScroll()
                .verticalScroll(scroll, overscrollEffect = null)
                .padding(
                    top = padding.calculateTopPadding() + CONTENT_TOP_GAP,
                    bottom = Dimens.gapXL + padding.calculateBottomPadding(),
                ),
        ) {
            SelectionContainer {
                Column {
                    var sectionIndex = 0
                    repeat(visible) { index ->
                        when (val block = doc.blocks[index]) {
                            is DisclaimerBlock.Notice -> NoticeCard(block)
                            is DisclaimerBlock.Paragraph -> Text(
                                block.text,
                                style = legalBody(),
                                color = MiuixTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(
                                    horizontal = cardMargin() + Dimens.listHorizontal,
                                    vertical = Dimens.gapS,
                                ),
                            )
                            is DisclaimerBlock.Section -> {
                                val i = sectionIndex++
                                SectionBlock(
                                    section = block,
                                    modifier = Modifier.onPlaced { coords ->
                                        val y = coords.positionInParent().y.roundToInt()
                                        if (sectionTops[i] != y) sectionTops[i] = y
                                    },
                                )
                            }
                        }
                    }
                }
            }
            if (visible < count) return@Column
            SettingFootnote(
                "本页与开源仓库中的 DISCLAIMER.md 同文。长按文字可以选中复制。",
                modifier = Modifier.padding(top = Dimens.gapL),
            )
            // 文字按钮自带 gapM 的左右内边距：往左让出这一截，字和上面的脚注对齐
            AppTextButton(
                "在 GitHub 上查看",
                onClick = { links.open(DISCLAIMER_URL) },
                modifier = Modifier.padding(start = cardMargin() + Dimens.listHorizontal - Dimens.gapM),
            )
        }
    }
}

/** 「特别提示」：淡强调底的一张卡，标题带 ⓘ */
@Composable
private fun NoticeCard(notice: DisclaimerBlock.Notice) {
    val scheme = MiuixTheme.colorScheme
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = cardMargin(), vertical = Dimens.gapS),
        cornerRadius = AppShapes.radiusLarge,
        insideMargin = PaddingValues(Dimens.listHorizontal),
        colors = CardDefaults.defaultColors(color = scheme.tertiaryContainer),
    ) {
        Row(
            Modifier.semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
        ) {
            Icon(
                AppIcons.Info,
                contentDescription = null,
                tint = scheme.onTertiaryContainer,
                modifier = Modifier.size(Dimens.iconSm),
            )
            Text(
                notice.title,
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.Medium,
                color = scheme.onTertiaryContainer,
            )
        }
        if (notice.text.isNotEmpty()) {
            Spacer(Modifier.height(Dimens.gapS))
            Text(notice.text, style = legalBody(), color = scheme.onSurface)
        }
    }
}

/** 一节：序号小色块 + 标题，底下的条款装进一张白卡 */
@Composable
private fun SectionBlock(section: DisclaimerBlock.Section, modifier: Modifier = Modifier) {
    val scheme = MiuixTheme.colorScheme
    Column(modifier) {
        Row(
            Modifier
                .padding(start = cardMargin() + Dimens.listHorizontal, end = cardMargin(), top = Dimens.gapXL)
                .semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
        ) {
            Box(
                Modifier
                    .size(Dimens.iconMd)
                    .background(scheme.tertiaryContainer, AppShapes.small),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    section.numeral,
                    style = MiuixTheme.textStyles.footnote1,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onTertiaryContainer,
                )
            }
            Text(
                section.title,
                style = MiuixTheme.textStyles.headline2,
                fontWeight = FontWeight.Medium,
                color = scheme.onSurface,
            )
        }
        if (section.items.isNotEmpty()) {
            SettingGroup {
                Column(Modifier.padding(vertical = Dimens.gapXS)) {
                    section.items.forEach { ItemRow(it) }
                }
            }
        }
    }
}

/** 一条：编号单独一列（强调色），文字换行后和第一行对齐 */
@Composable
private fun ItemRow(item: DisclaimerItem) {
    val scheme = MiuixTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.listHorizontal, vertical = Dimens.gapS),
        horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
    ) {
        if (item.number != null) {
            Text(
                item.number,
                style = legalBody(),
                fontWeight = FontWeight.Medium,
                color = scheme.primary,
                modifier = Modifier.widthIn(min = Dimens.gapL),
            )
        }
        Text(item.text, style = legalBody(), color = scheme.onSurface, modifier = Modifier.weight(1f))
    }
}

/** 条文正文：body2（14sp），行高放到 1.7 倍 —— 大段条文挤在默认行高里一面墙似的，读两行就串行 */
@Composable
private fun legalBody(): TextStyle = MiuixTheme.textStyles.body2.copy(lineHeight = LEGAL_LINE_HEIGHT)

/** 纵坐标 [line] 以上（含）最后一节的序号；还没到第一节时算第一节 */
internal fun activeSection(tops: Map<Int, Int>, count: Int, line: Int): Int {
    var active = 0
    for (i in 0 until count) {
        val top = tops[i] ?: continue
        if (top <= line) active = i
    }
    return active
}

private fun loadDisclaimer(context: Context): String =
    runCatching {
        context.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { it.readText() }
    }.getOrElse {
        "暂时无法加载声明全文。请查阅开源仓库中的 DISCLAIMER.md。"
    }

private const val ASSET_PATH = "legal/disclaimer.txt"

private const val DISCLAIMER_URL = "${UpdateChecker.REPO_URL}/blob/main/DISCLAIMER.md"

/** 正文顶上、顶栏底下留的空 */
private val CONTENT_TOP_GAP = Dimens.gapM

private val LEGAL_LINE_HEIGHT = 1.7.em
