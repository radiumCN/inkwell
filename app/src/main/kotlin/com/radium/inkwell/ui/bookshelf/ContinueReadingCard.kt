package com.radium.inkwell.ui.bookshelf

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.DpSize
import coil3.compose.AsyncImagePainter
import com.radium.inkwell.ui.nav.CoverAnchor
import com.radium.inkwell.ui.nav.CoverSlot
import com.radium.inkwell.ui.nav.rememberCoverAnchor
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.ui.theme.AppTheme
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.BookCover
import com.radium.inkwell.ui.components.CoverDisplay
import com.radium.inkwell.ui.components.CoverGlassCard
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.ReadingProgressMeter
import com.radium.inkwell.ui.components.compactWhitespace
import com.radium.inkwell.ui.components.coverDisplay
import com.radium.inkwell.ui.components.formatRelativeTime
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.LocalContentColor
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.tiltOnPress

/**
 * 书架顶上的「继续阅读」：最近在读的那本放大摆出来，点一下回到上次的位置。
 *
 * 书架本身按最近阅读排序，第一本其实就是它 —— 但在三列网格里，第一格和别的格子一样大、一样不起眼，
 * 打开 App 十次有九次是要接着读这一本，却每次都得在一排封面里先认出它。卡片里多给的东西
 * （作者、在读、最新章节、阅读进度和时间）也正是决定「接着读还是换一本」时要看的。
 *
 * 这本书不在下方书架重复显示（见 BookshelfScreen）。卡片保留隐藏标记，有更新时显示最新章名。
 *
 * 底是这本书自己的封面毛玻璃（[CoverGlassCard]）：书架上唯一一块带颜色的面，一眼就能落上去，颜色还是这本书的。
 * 文字统一一种颜色（玻璃给的 LocalContentColor），层级靠字号拉开 —— 半透明的玻璃上没有对应的「次要文字」令牌，
 * 硬套 onSurfaceVariantSummary 对比度不保证。
 *
 * 交互与网格里的书一致：点开进书（从这张封面展开）、长按从卡片上弹出同一个操作菜单。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ContinueReadingCard(
    book: BookEntity,
    loadChapterTitle: suspend (String, Int) -> String?,
    onClick: (CoverAnchor) -> Unit,
    onLongClick: (CoverAnchor) -> Unit,
    modifier: Modifier = Modifier,
    hiddenAnchor: CoverAnchor? = null,
) {
    val cover = rememberCoverAnchor(book.id, book.displayCoverPath, CoverSlot.Shelf)
    val progress = book.readingProgress()
    val author = book.displayAuthor.compactWhitespace().replaceFirst(AUTHOR_PREFIX, "")
    val latestChapter = book.latestChapterTitle
        ?.compactWhitespace()
        ?.takeIf { it.isNotEmpty() }
    // 按下时整张玻璃卡朝按住的那个角倾一下（见 tiltOnPress）：反馈挂在卡片外层，点击在里面那行，共用这一个源
    val press = remember { MutableInteractionSource() }
    var artwork by remember(book.id, book.displayCoverPath) { mutableStateOf<AsyncImagePainter.State?>(null) }
    val image = artwork as? AsyncImagePainter.State.Success
    val coverStarted = remember(book.id, book.displayCoverPath) { SystemClock.elapsedRealtime() }
    CoverGlassCard(
        coverTitle = book.displayTitle,
        coverModel = book.displayCoverPath.takeUnless { artwork is AsyncImagePainter.State.Error },
        modifier = modifier.fillMaxWidth().tiltOnPress(press),
        // 只有真正显示封面且页面稳态停留时才订阅倾斜传感器；退场滑出时立即暂停，避免拖累进页 120Hz 帧率。
        tiltHighlight = image != null && com.radium.inkwell.ui.components.LocalPageSettled.current,
        coverBackdrop = {
            key(book.id, book.displayCoverPath) {
                // 和前景缩略图共用显示策略，侧滑回书架命中缓存时不再逐帧淡入、重画整块玻璃。
                val display = coverDisplay(
                    shelfThumbnail = true,
                    hasModel = book.displayCoverPath != null,
                    source = image?.result?.dataSource,
                )
                val background = if (display == CoverDisplay.DIRECT) {
                    Modifier.fillMaxSize()
                } else {
                    val alpha by animateFloatAsState(
                        if (image == null) 0f else 1f,
                        AppTheme.motionScheme.defaultEffectsSpec(), label = "shelfCoverBackdrop",
                    )
                    Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }
                }
                if (image != null) {
                    Image(image.painter, null, background, contentScale = ContentScale.Crop)
                }
            }
        },
    ) {
        val content = LocalContentColor.current
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 平板宽幅网格下整卡与下方书封左右对齐，内部拆成「左封面 · 中书目 · 右进度」，不再把细进度条拉成 900dp 横线。
            val wideHero = maxWidth >= Dimens.contentMaxWidth
            Row(
                Modifier
                    .fillMaxWidth()
                    // 整张卡一个焦点，读屏按界面顺序念书名、作者、章节和进度。
                    .semantics(mergeDescendants = true) {}
                    .combinedClickable(
                        interactionSource = press,
                        indication = LocalIndication.current,
                        role = Role.Button,
                        onClick = { onClick(cover) },
                        onLongClick = { onLongClick(cover) },
                    )
                    .padding(horizontal = if (wideHero) Dimens.gapXL else Dimens.gapL, vertical = Dimens.gapL),
                horizontalArrangement = Arrangement.spacedBy(if (wideHero) Dimens.gapXL else Dimens.gapL),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(Dimens.coverDetailWidth, Dimens.coverDetailHeight)
                        .graphicsLayer { alpha = if (hiddenAnchor === cover || cover.inFlight) 0f else 1f },
                ) {
                    BookCover(
                        title = book.displayTitle,
                        coverModel = book.displayCoverPath,
                        modifier = Modifier
                            .matchParentSize()
                            .onPlaced { cover.coordinates = it },
                        placeholderChars = 14,
                        shelfThumbnail = true,
                        fixedSize = DpSize(Dimens.coverDetailWidth, Dimens.coverDetailHeight),
                        onCoverResult = { state ->
                            val success = state as? AsyncImagePainter.State.Success
                            artwork = state
                            cover.coverImage = success?.result?.image
                            UsageLog.event("bookshelf.continue.cover",
                                "result" to (success?.result?.dataSource?.name ?: "error"),
                                "duration_ms" to SystemClock.elapsedRealtime() - coverStarted)
                        },
                        // 书名就在旁边，封面不再进读屏
                        contentDescription = null,
                    )
                    // 与网格书卡用同一个隐藏标记。
                    if (book.hidden) {
                        Icon(
                            AppIcons.Hide,
                            contentDescription = "已隐藏",
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(Dimens.gapXS)
                                .size(Dimens.iconSm),
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                if (wideHero) {
                    Column(
                        Modifier
                            .weight(1f)
                            .heightIn(min = Dimens.coverDetailHeight),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("继续阅读", style = MiuixTheme.textStyles.footnote1, color = content)
                        Text(
                            book.displayTitle,
                            style = MiuixTheme.textStyles.title3,
                            fontWeight = FontWeight.Medium,
                            color = content,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = Dimens.gapXS),
                        )
                        if (author.isNotEmpty()) {
                            ContinueReadingDetail("作者 · $author", content)
                        }
                        key(book.id, book.readChapterIndex) {
                            ContinueChapterLine(book, content, loadChapterTitle)
                        }
                        if (latestChapter != null) {
                            ContinueReadingDetail("最新 · $latestChapter", content)
                        }
                    }
                    Column(
                        Modifier
                            .width(Dimens.continueReadingProgressWidth)
                            .heightIn(min = Dimens.coverDetailHeight),
                        horizontalAlignment = Alignment.End,
                    ) {
                        Text(
                            formatRelativeTime(book.lastActiveAt()),
                            style = MiuixTheme.textStyles.footnote1,
                            color = content,
                        )
                        Box(Modifier.weight(1f))
                        if (progress != null) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ReadingProgressMeter(
                                    progress = progress,
                                    color = content,
                                    trackColor = content.copy(alpha = 0.16f),
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    formatProgressPercent(progress),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = content,
                                    modifier = Modifier.padding(start = Dimens.gapS),
                                )
                            }
                        }
                    }
                } else {
                    Column(
                        Modifier
                            .weight(1f)
                            .heightIn(min = Dimens.coverDetailHeight),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                        ) {
                            Text("继续阅读", Modifier.weight(1f), style = MiuixTheme.textStyles.footnote1, color = content)
                            Text(formatRelativeTime(book.lastActiveAt()), style = MiuixTheme.textStyles.footnote1, color = content)
                        }
                        Text(
                            book.displayTitle,
                            style = MiuixTheme.textStyles.headline2,
                            fontWeight = FontWeight.Medium,
                            color = content,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = Dimens.gapXS),
                        )
                        if (author.isNotEmpty()) {
                            ContinueReadingDetail("作者 · $author", content)
                        }
                        key(book.id, book.readChapterIndex) {
                            ContinueChapterLine(book, content, loadChapterTitle)
                        }
                        if (latestChapter != null) {
                            ContinueReadingDetail("最新 · $latestChapter", content)
                        }
                        Box(Modifier.weight(1f))
                        if (progress != null) {
                            Row(
                                Modifier.padding(top = Dimens.gapXS),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ReadingProgressMeter(
                                    progress = progress,
                                    color = content,
                                    trackColor = content.copy(alpha = 0.16f),
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    formatProgressPercent(progress),
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = content,
                                    modifier = Modifier.padding(start = Dimens.gapS),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 平板横屏左侧「在读焦点柱」（方案 B）：用更大号的竖向封面把主角地位立住，避免在宽屏上
 * 顶部横卡中段过空、且主角封面反被下方网格书封压小。
 *
 * 复用与 [ContinueReadingCard] 同一套 [CoverGlassCard] 封面毛玻璃材质、陀螺仪高光、按压微倾、
 * [CoverAnchor] 进出书转场与长按菜单语义；窗口极矮时内部可纵向滚动，保证主按钮不被裁切。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ContinueReadingPillar(
    book: BookEntity,
    loadChapterTitle: suspend (String, Int) -> String?,
    onClick: (CoverAnchor) -> Unit,
    onLongClick: (CoverAnchor) -> Unit,
    modifier: Modifier = Modifier,
    hiddenAnchor: CoverAnchor? = null,
) {
    val cover = rememberCoverAnchor(book.id, book.displayCoverPath, CoverSlot.Shelf)
    val progress = book.readingProgress()
    val author = book.displayAuthor.compactWhitespace().replaceFirst(AUTHOR_PREFIX, "")
    val latestChapter = book.latestChapterTitle
        ?.compactWhitespace()
        ?.takeIf { it.isNotEmpty() }
    val press = remember { MutableInteractionSource() }
    var artwork by remember(book.id, book.displayCoverPath) { mutableStateOf<AsyncImagePainter.State?>(null) }
    val image = artwork as? AsyncImagePainter.State.Success
    val coverStarted = remember(book.id, book.displayCoverPath) { SystemClock.elapsedRealtime() }
    CoverGlassCard(
        coverTitle = book.displayTitle,
        coverModel = book.displayCoverPath.takeUnless { artwork is AsyncImagePainter.State.Error },
        modifier = modifier.fillMaxWidth().tiltOnPress(press),
        tiltHighlight = image != null && com.radium.inkwell.ui.components.LocalPageSettled.current,
        coverBackdrop = {
            key(book.id, book.displayCoverPath) {
                val display = coverDisplay(
                    shelfThumbnail = true,
                    hasModel = book.displayCoverPath != null,
                    source = image?.result?.dataSource,
                )
                val background = if (display == CoverDisplay.DIRECT) {
                    Modifier.fillMaxSize()
                } else {
                    val alpha by animateFloatAsState(
                        if (image == null) 0f else 1f,
                        AppTheme.motionScheme.defaultEffectsSpec(), label = "shelfPillarBackdrop",
                    )
                    Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha }
                }
                if (image != null) {
                    Image(image.painter, null, background, contentScale = ContentScale.Crop)
                }
            }
        },
    ) {
        val content = LocalContentColor.current
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val minContentHeight = if (constraints.hasBoundedHeight) maxHeight else 0.dp
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = minContentHeight)
                    .verticalScroll(rememberScrollState())
                    .combinedClickable(
                        interactionSource = press,
                        indication = LocalIndication.current,
                        role = Role.Button,
                        onClick = { onClick(cover) },
                        onLongClick = { onLongClick(cover) },
                    )
                    .padding(Dimens.gapL),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "正在阅读",
                        style = MiuixTheme.textStyles.footnote1,
                        fontWeight = FontWeight.Medium,
                        color = content,
                    )
                    Text(
                        formatRelativeTime(book.lastActiveAt()),
                        style = MiuixTheme.textStyles.footnote1,
                        color = content,
                    )
                }
                Box(
                    Modifier
                        .padding(vertical = Dimens.gapL)
                        .size(Dimens.shelfHeroCoverWidth, Dimens.shelfHeroCoverHeight)
                        .graphicsLayer { alpha = if (hiddenAnchor === cover || cover.inFlight) 0f else 1f },
                ) {
                    BookCover(
                        title = book.displayTitle,
                        coverModel = book.displayCoverPath,
                        modifier = Modifier
                            .matchParentSize()
                            .onPlaced { cover.coordinates = it },
                        placeholderChars = 14,
                        shelfThumbnail = true,
                        fixedSize = DpSize(Dimens.shelfHeroCoverWidth, Dimens.shelfHeroCoverHeight),
                        onCoverResult = { state ->
                            val success = state as? AsyncImagePainter.State.Success
                            artwork = state
                            cover.coverImage = success?.result?.image
                            UsageLog.event(
                                "bookshelf.continue.cover",
                                "result" to (success?.result?.dataSource?.name ?: "error"),
                                "duration_ms" to SystemClock.elapsedRealtime() - coverStarted,
                            )
                        },
                        contentDescription = null,
                    )
                    if (book.hidden) {
                        Icon(
                            AppIcons.Hide,
                            contentDescription = "已隐藏",
                            modifier = Modifier
                                .align(Alignment.TopStart)
                                .padding(Dimens.gapXS)
                                .size(Dimens.iconSm),
                            tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        book.displayTitle,
                        style = MiuixTheme.textStyles.title3,
                        fontWeight = FontWeight.Medium,
                        color = content,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (author.isNotEmpty()) {
                        ContinueReadingDetail(
                            text = "作者 · $author",
                            color = content,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = Dimens.gapXS),
                        )
                    }
                    key(book.id, book.readChapterIndex) {
                        ContinueChapterLine(
                            book = book,
                            color = content,
                            loadChapterTitle = loadChapterTitle,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = Dimens.gapXS),
                        )
                    }
                    if (latestChapter != null) {
                        ContinueReadingDetail(
                            text = "最新 · $latestChapter",
                            color = content,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = Dimens.gapXS),
                        )
                    }
                    if (progress != null) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = Dimens.gapM),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ReadingProgressMeter(
                                progress = progress,
                                color = content,
                                trackColor = content.copy(alpha = 0.16f),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                formatProgressPercent(progress),
                                style = MiuixTheme.textStyles.footnote1,
                                color = content,
                                modifier = Modifier.padding(start = Dimens.gapS),
                            )
                        }
                    }
                    PrimaryButton(
                        text = "继续阅读",
                        onClick = { onClick(cover) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = Dimens.gapM),
                    )
                }
            }
        }
    }
}

/** 查章名只更新这一行，首屏可以先画卡片和固定章号。 */
@Composable
private fun ContinueChapterLine(
    book: BookEntity,
    color: Color,
    loadChapterTitle: suspend (String, Int) -> String?,
    textAlign: TextAlign = TextAlign.Start,
    modifier: Modifier = Modifier,
) {
    val title by produceState<String?>(null, book) {
        value = loadChapterTitle(book.id, book.readChapterIndex)
            ?.compactWhitespace()
            ?.takeIf { it.isNotEmpty() }
    }
    val chapter = title ?: "第 ${book.readChapterIndex + 1} 章"
    ContinueReadingDetail("在读 · $chapter", color, textAlign, modifier)
}

@Composable
private fun ContinueReadingDetail(
    text: String,
    color: Color,
    textAlign: TextAlign = TextAlign.Start,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        modifier = modifier,
        style = MiuixTheme.textStyles.footnote1,
        fontWeight = FontWeight.Normal,
        color = color,
        textAlign = textAlign,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

private val AUTHOR_PREFIX = Regex("^作\\s*者\\s*[:：]\\s*")

/**
 * 封面底边的阅读进度（YouTube 看过多少那种）。贴着封面底边画、不占一行：网格里每多一行，一屏就少一排书；
 * 也不能只给有进度的书留这一行 —— 同一排里有的书标题被往下推、有的不推，书名就对不齐了。
 */
@Composable
internal fun BoxScope.CoverProgressOverlay(progress: Float?, shape: Shape) {
    if (progress == null) return
    Box(
        Modifier
            .matchParentSize()
            .clip(shape),
        contentAlignment = Alignment.BottomCenter,
    ) {
        ReadingProgressMeter(progress = progress)
    }
}
