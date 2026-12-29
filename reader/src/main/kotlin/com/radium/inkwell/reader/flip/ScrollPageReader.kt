package com.radium.inkwell.reader.flip

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import com.radium.inkwell.reader.api.FlipDirection
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.api.TapZones
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.render.DialogueHighlight
import com.radium.inkwell.reader.render.PageAnnotationHit
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.reader.render.annotationAt
import com.radium.inkwell.reader.render.drawPageItems
import com.radium.inkwell.reader.render.extendSelection
import com.radium.inkwell.reader.render.imageAt
import com.radium.inkwell.reader.render.selectWordAt

/** 仅在保存位置或主动跳转时读写，滚动过程中仍由图层消费位移。 */
class ScrollPageState {
    internal val offset = mutableFloatStateOf(0f)
    val hiddenTopPx: Float get() = (-offset.floatValue).coerceAtLeast(0f)

    fun resetOffset() {
        offset.floatValue = 0f
    }
}

/**
 * 滚动阅读与仿真/覆盖共用分页。下一页太短时再接一张 [afterNext]，补满视口。
 * 越过当前页内容高就 [onFlip]，菜单标题跟 [showPage] 走，不会和正文错章。
 */
@Composable
fun ScrollPageReader(
    current: RenderablePage?,
    prev: RenderablePage?,
    next: RenderablePage?,
    layout: LayoutSpec,
    theme: ReaderTheme,
    hasPrev: Boolean,
    hasNext: Boolean,
    gesturesEnabled: Boolean,
    /** 点击是否按 [tapZones] 翻页。滚动默认关，避免误触丢掉页内偏移；关着时点哪儿都开菜单。 */
    clickToFlip: Boolean = false,
    tapZones: TapZones = TapZones.DEFAULT,
    onFlip: (FlipDirection) -> Unit,
    onCenterTap: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 点在一张图上（含没取到的那条提示）。返回 true = 这一下处理掉了（点提示条重试），不再翻页 / 开菜单；
     * 点在真图上照旧翻页 / 开菜单，由调用方返回 false。
     */
    onImageTap: ((PageItem.ImageBox) -> Boolean)? = null,
    onAnnotationTap: ((PageAnnotationHit) -> Boolean)? = null,
    /** 长按一张图（看大图）。null = 不接长按 */
    onImageLongPress: ((PageItem.ImageBox) -> Unit)? = null,
    onTrace: (ReaderTrace) -> Unit = {},
    highlight: TextSelection? = null,
    selectedPage: PageSpec? = null,
    textSelection: TextSelection? = null,
    /** 回传选区所在的页、该页相对普通翻页坐标的纵向偏移、选区。 */
    onTextSelection: ((PageSpec, Float, TextSelection) -> Unit)? = null,
    onClearSelection: () -> Unit = {},
    waitingForPage: Boolean = false,
    onScroll: () -> Unit = {},
    afterNext: RenderablePage? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
    scrollState: ScrollPageState = remember { ScrollPageState() },
) {
    val traceLatest = rememberUpdatedState(onTrace)
    fun trace(action: ReaderTrace.Action, dir: FlipDirection? = null) {
        traceLatest.value(ReaderTrace(action, dir))
    }

    val offset = scrollState.offset
    var size by remember { mutableStateOf(IntSize.Zero) }
    // 翻页已经要了、新页还没进组合（非 null 期间滚动只攒进 leftover，见滚动回调开头）；新页进来那一帧据它接上 leftover
    var pendingFlip by remember { mutableStateOf<FlipDirection?>(null) }
    // pendingFlip 是否已经交给 onFlip。滚动回调/点按当场就翻了，pendingFlip 只是让换页那帧接上 leftover；
    // 只有换页当帧算出的「连翻」才要下面的 LaunchedEffect 代发。不分开的话，重组先看到 pendingFlip、
    // 后看到新页（跨章要等分页，几乎必然）时 effect 会再翻一次 —— 而 ViewModel 读的是已经前进过的页，
    // 结果是跳过新章第一页，或同一章被重复加载。
    var pendingDispatched by remember { mutableStateOf(false) }
    var pendingWithoutNeighbor by remember { mutableStateOf(false) }
    var handoffStart by remember { mutableStateOf<Float?>(null) }
    val currentLatest = rememberUpdatedState(current)
    val prevLatest = rememberUpdatedState(prev)
    val nextLatest = rememberUpdatedState(next)
    val layoutLatest = rememberUpdatedState(layout)
    val hasPrevLatest = rememberUpdatedState(hasPrev)
    val hasNextLatest = rememberUpdatedState(hasNext)
    val onFlipLatest = rememberUpdatedState(onFlip)
    val clickToFlipLatest = rememberUpdatedState(clickToFlip)
    val tapZonesLatest = rememberUpdatedState(tapZones)
    // 与 onFlip 一样取最新：点按的 pointerInput 不以回调为 key，直接捕获会一直拿着第一次组合时的那个
    val onCenterTapLatest = rememberUpdatedState(onCenterTap)
    val waitingForPageLatest = rememberUpdatedState(waitingForPage)
    val onScrollLatest = rememberUpdatedState(onScroll)
    val onImageTapLatest = rememberUpdatedState(onImageTap)
    val onAnnotationTapLatest = rememberUpdatedState(onAnnotationTap)
    val onImageLongPressLatest = rememberUpdatedState(onImageLongPress)
    val onTextSelectionLatest = rememberUpdatedState(onTextSelection)
    val onClearSelectionLatest = rememberUpdatedState(onClearSelection)
    val selectionActive = textSelection != null
    val selectionActiveLatest = rememberUpdatedState(selectionActive)
    val placements = remember(current, prev, next, afterNext) { scrollPagePlacements(current, prev, next, afterNext) }
    val placementsLatest = rememberUpdatedState(placements)

    val leftover = remember { mutableFloatStateOf(0f) }
    var leftoverChain by remember { mutableIntStateOf(0) }
    // 翻页交出去以后、新页进组合之前，滚动回调攒了几下位移（见回调开头）。只在回调和换页那帧里读写，不必是状态
    val heldDeltas = remember { intArrayOf(0) }
    val pageKey = current?.spec?.chapterIndex to current?.spec?.pageIndexInChapter
    var seenPage by remember { mutableStateOf(current?.spec, referentialEqualityPolicy()) }
    val outgoing = seenPage
    if (outgoing !== current?.spec) seenPage = current?.spec
    // EPUB 前文排完后，当前页会补上文件内的页码。排版项仍是原来那一组，保留页内滚动位置。
    val renumbered = outgoing != null && current != null && outgoing.chapterIndex == current.spec.chapterIndex &&
        outgoing.items === current.spec.items
    if (!renumbered && (pageKey.first != outgoing?.chapterIndex || pageKey.second != outgoing?.pageIndexInChapter)) {
        // 换页当帧就把 leftover 接上。先归零再等 LaunchedEffect 补，中间会闪一帧页顶。
        val extra = leftover.floatValue
        val incoming = pendingFlip
        fun RenderablePage?.isOutgoingPage() =
            this != null && spec.chapterIndex == outgoing?.chapterIndex && spec.pageIndexInChapter == outgoing.pageIndexInChapter
        // 慢速跨章时仍从刚才看到的位置开始，让加载完的下一页滚进视口。
        handoffStart = if (pendingWithoutNeighbor) when {
            incoming == FlipDirection.FORWARD && prev.isOutgoingPage() -> offset.floatValue + scrollPageHeight(prev)
            incoming == FlipDirection.BACKWARD && next.isOutgoingPage() -> offset.floatValue - scrollPageHeight(current)
            else -> null
        } else null
        leftover.floatValue = 0f
        pendingFlip = null
        pendingWithoutNeighbor = false
        heldDeltas[0] = 0
        val handoff = handoffStart
        if (handoff != null || incoming == null || extra == 0f) {
            offset.floatValue = handoff ?: 0f
        } else if (leftoverChain >= 8) {
            offset.floatValue = 0f
        } else {
            leftoverChain++
            val curH = scrollPageHeight(current).let { if (it <= 0f) 1f else it }
            val step = consumeScroll(
                pageOffset = 0f,
                dragDelta = extra,
                currentHeight = curH,
                prevHeight = scrollPageHeight(prev),
                nextHeight = scrollPageHeight(next),
                hasPrev = hasPrev,
                hasNext = hasNext,
                viewportHeight = layout.contentHeightPx,
            )
            offset.floatValue = step.drawOffset
            pendingFlip = step.flip
            pendingWithoutNeighbor = when (step.flip) {
                FlipDirection.FORWARD -> scrollPageHeight(next) <= 0f
                FlipDirection.BACKWARD -> scrollPageHeight(prev) <= 0f
                null -> false
            }
            leftover.floatValue = if (pendingWithoutNeighbor) 0f else step.leftover
            pendingDispatched = false
        }
    }
    val nextReady = next != null
    val prevReady = prev != null
    LaunchedEffect(pageKey, nextReady, prevReady, pendingFlip) {
        val chained = pendingFlip ?: return@LaunchedEffect
        if (pendingDispatched) return@LaunchedEffect
        if (leftoverChain >= 8) {
            leftover.floatValue = 0f
            pendingFlip = null
            pendingWithoutNeighbor = false
            return@LaunchedEffect
        }
        leftoverChain++
        // pendingFlip 留着、只记「已交出」：新页进来那一帧照它接上 leftover，等新页期间的滚动也照它攒着（见滚动回调开头）。
        // 从前这里先清掉它，连翻落地时当成「不是滚过来的」，攒下的那截位移整个丢掉、新页从页顶开始
        pendingDispatched = true
        heldDeltas[0] = 0
        trace(ReaderTrace.Action.SCROLL_BOUNDARY, chained)
        onFlipLatest.value(chained)
    }

    val scrollableState = rememberScrollableState { composeDelta ->
        if (selectionActiveLatest.value || waitingForPageLatest.value) return@rememberScrollableState 0f
        if (composeDelta != 0f) onScrollLatest.value()
        // scrollable 默认 reverseDirection=false：正 delta = 手指下滑，与 pageOffset 同号。
        val drag = composeDelta
        // 翻页已经交出去、新页还没进组合：手里的 current / prev / next 和 offset 还是翻之前那一窗的，
        // 这时再按它们算，越过的还是同一条页界 —— 又翻一页，ViewModel 已经在新页上了，于是直接跳到下下页，
        // 中间那页整个没露面（被反馈过「滚动时会自己往上跳几行」）。惯性快滑必中：新页要等下一帧重组才进来，
        // 而下一帧惯性的那一下位移是在重组**之前**送到的（同一帧里先推动画、后重组）。
        // 所以先把位移攒进 leftover、画面停在页界上（这时看到的正是新页的页顶），新页进来那一帧一并接上。
        val pending = pendingFlip
        if (pending != null) {
            val neighborArrived = pendingWithoutNeighbor && when (pending) {
                FlipDirection.FORWARD -> scrollPageHeight(nextLatest.value) > 0f
                FlipDirection.BACKWARD -> scrollPageHeight(prevLatest.value) > 0f
            }
            if (!neighborArrived && ++heldDeltas[0] <= FLIP_PENDING_MAX_DELTAS) {
                if (pendingWithoutNeighbor) return@rememberScrollableState 0f
                leftover.floatValue += drag
                // 照单全收：返回少了，惯性当成撞墙就停了
                return@rememberScrollableState composeDelta
            }
            // 攒了这么多下新页还没来：这一下 ViewModel 没接（本章还在往后排，翻不过去），别把画面一直冻在页界上
            pendingFlip = null
            pendingWithoutNeighbor = false
            leftover.floatValue = 0f
        }
        val spec = layoutLatest.value
        val curH = scrollPageHeight(currentLatest.value).let {
            if (it <= 0f) 1f else it
        }
        val prevH = scrollPageHeight(prevLatest.value)
        val nextH = scrollPageHeight(nextLatest.value)
        leftoverChain = 0
        val before = offset.floatValue
        val step = consumeScroll(
            pageOffset = before,
            dragDelta = drag,
            currentHeight = curH,
            prevHeight = prevH,
            nextHeight = nextH,
            hasPrev = hasPrevLatest.value,
            hasNext = hasNextLatest.value,
            viewportHeight = spec.contentHeightPx,
        )
        offset.floatValue = step.drawOffset
        if (step.flip != null) {
            val ready = if (step.flip == FlipDirection.FORWARD) nextH > 0f else prevH > 0f
            pendingWithoutNeighbor = !ready
            leftover.floatValue = if (ready) step.leftover else 0f
            pendingFlip = step.flip
            pendingDispatched = true
            heldDeltas[0] = 0
            trace(ReaderTrace.Action.SCROLL_BOUNDARY, step.flip)
            onFlipLatest.value(step.flip)
            return@rememberScrollableState if (ready) composeDelta else step.drawOffset - before
        }
        val applied = step.drawOffset - before
        if (drag == 0f) 0f else composeDelta * (applied / drag)
    }

    LaunchedEffect(pageKey, handoffStart) {
        val start = handoffStart ?: return@LaunchedEffect
        scrollableState.scroll {
            animate(start, 0f, animationSpec = tween(CHAPTER_HANDOFF_MS, easing = LinearOutSlowInEasing)) { value, _ ->
                offset.floatValue = value
            }
        }
    }

    // 点按翻页与读屏的翻页动作走同一条路：先记下 pendingFlip（换页那帧据此接上 leftover），再交给 onFlip
    fun flipBy(dir: FlipDirection) {
        if (waitingForPageLatest.value) return
        val can = when (dir) {
            FlipDirection.BACKWARD -> hasPrevLatest.value
            FlipDirection.FORWARD -> hasNextLatest.value
        }
        if (can) {
            // 点一下翻的是整页：新页从页顶开始，不接上一次滚动剩下的零头
            leftover.floatValue = 0f
            pendingFlip = dir
            pendingDispatched = true
            pendingWithoutNeighbor = false
            heldDeltas[0] = 0
            onFlipLatest.value(dir)
        } else {
            trace(ReaderTrace.Action.BLOCKED, dir)
        }
    }

    val contentTop = scrollContentTop(layout)
    val contentBottom = scrollContentBottom(layout)

    Box(
        modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            .drawBehind { drawRect(Color(theme.background)) }
            // 读屏：本页文字 + 翻页 / 开菜单两个动作（见 readerPageSemantics）
            .readerPageSemantics(
                page = current,
                canFlip = { dir ->
                    gesturesEnabled && !selectionActive && if (dir == FlipDirection.BACKWARD) hasPrev else hasNext
                },
                onFlip = { trace(ReaderTrace.Action.ACCESSIBILITY, it); flipBy(it) },
                onMenu = { onCenterTapLatest.value() },
            )
            .scrollable(
                state = scrollableState,
                orientation = Orientation.Vertical,
                enabled = gesturesEnabled && !selectionActive,
                // 默认 false：正 delta = 手指下滑，和 pageOffset 同号。verticalScroll 会把这个翻掉，这里别学。
                reverseDirection = false,
            )
            .pointerInput(gesturesEnabled, size, clickToFlip, onImageLongPress != null, onTextSelection != null) {
                if (!gesturesEnabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    // 超时前由 scrollable 抢走移动手势；长按命中文字后由选区独占后续拖动。
                    val up = try {
                        if (!selectionActiveLatest.value &&
                            (onImageLongPressLatest.value != null || onTextSelectionLatest.value != null)
                        ) {
                            withTimeout(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() }
                        } else {
                            waitForUpOrCancellation()
                        }
                    } catch (_: PointerEventTimeoutCancellationException) {
                        val pos = currentEvent.changes.firstOrNull { it.id == down.id && it.pressed }?.position
                            ?: return@awaitEachGesture
                        val spec = layoutLatest.value
                        val scrollOffset = offset.floatValue
                        val placement = placementsLatest.value.pageAt(pos.y, spec, scrollOffset)
                            ?: return@awaitEachGesture
                        val shift = placement.offsetY + scrollOffset
                        val page = placement.page
                        val image = page.imageAt(pos.x, pos.y, spec, originY = scrollContentTop(spec) + shift)
                        val openImage = onImageLongPressLatest.value
                        if (openImage != null && image != null && !image.failed) {
                            openImage(image)
                            drag(down.id) { it.consume() }
                        } else {
                            val select = onTextSelectionLatest.value ?: return@awaitEachGesture
                            val anchor = page.selectWordAt(pos.x, pos.y - shift, spec)
                                ?.takeUnless { it.isEmpty } ?: return@awaitEachGesture
                            select(page.spec, shift, anchor)
                            drag(down.id) { change ->
                                change.consume()
                                val y = change.position.y.coerceIn(scrollContentTop(spec), scrollContentBottom(spec))
                                val extended = page.extendSelection(anchor, change.position.x, y - shift, spec)
                                onTextSelectionLatest.value?.invoke(page.spec, shift, extended)
                            }
                        }
                        return@awaitEachGesture
                    } ?: return@awaitEachGesture
                    up.consume()
                    if (selectionActiveLatest.value) {
                        onClearSelectionLatest.value()
                        return@awaitEachGesture
                    }
                    val pos = up.position
                    val spec = layoutLatest.value
                    val scrollOffset = offset.floatValue
                    val placement = placementsLatest.value.pageAt(pos.y, spec, scrollOffset)
                    val image = placement?.let {
                        it.page.imageAt(pos.x, pos.y, spec, originY = scrollContentTop(spec) + scrollOffset + it.offsetY)
                    }
                    if (image != null && onImageTapLatest.value?.invoke(image) == true) return@awaitEachGesture
                    val annotation = placement?.let {
                        it.page.annotationAt(pos.x, pos.y, spec, originY = scrollContentTop(spec) + scrollOffset + it.offsetY)
                    }
                    if (annotation != null && onAnnotationTapLatest.value?.invoke(annotation) == true) return@awaitEachGesture
                    tapAction(
                        pos.x, pos.y, size.width.toFloat(), size.height.toFloat(),
                        tapZonesLatest.value, enabled = clickToFlipLatest.value,
                    ).dispatch(onMenu = { trace(ReaderTrace.Action.TAP); onCenterTapLatest.value() }) { dir ->
                        trace(ReaderTrace.Action.TAP, dir)
                        flipBy(dir)
                    }
                }
            },
    ) {
        if (current != null) {
            // 只在正文带里画。页眉/页脚是 PageInfoBar 的固定层，字滑进去会盖住章节名和时间。
            Box(
                Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        // this.size：外面有个同名的 IntSize 局部变量，裸写 size 会解析到它
                        clipRect(left = 0f, top = contentTop, right = this.size.width, bottom = contentBottom) {
                            this@drawWithContent.drawContent()
                        }
                    },
            ) {
                for (placement in placements) {
                    val page = placement.page
                    // 相邻页切成当前页时沿用它原来的图层。
                    key(page.spec.chapterIndex, page.spec.pageIndexInChapter) {
                        ScrollPageLayer(
                            page, layout, theme, baseY = contentTop + placement.offsetY, offset = offset,
                            dialogue = dialogue,
                            showBookTextColor = showBookTextColor,
                            selection = when {
                                page.spec == selectedPage -> textSelection
                                !selectionActive && page.spec == current.spec -> highlight
                                else -> null
                            },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 滚动叠页里的一页：正文只录一次，滚动只挪图层。
 *
 * 从前三页都画在外层同一个 drawBehind 里、在里面读 [offset]：滚动的每一帧都把三页几十个段落的
 * MultiParagraph 重新 paint、重录一遍显示列表，120Hz 屏、中低端机上直接掉帧。翻页模式早就是图层位移
 * （见 PageFlipContainer），滚动模式这里补上：位移只在 graphicsLayer 里读，正文的 drawBehind 不读任何
 * 跟手的状态，换页 / 换主题 / 换排版时才重录。
 */
@Composable
private fun ScrollPageLayer(
    page: RenderablePage,
    layout: LayoutSpec,
    theme: ReaderTheme,
    baseY: Float,
    offset: FloatState,
    selection: TextSelection? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    Spacer(
        Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = baseY + offset.floatValue }
            .drawBehind {
                drawPageItems(page, layout, theme, originY = 0f, selection = selection, dialogue = dialogue, showBookTextColor = showBookTextColor)
            },
    )
}

/**
 * 翻页交出去以后，最多替它攒几下滚动位移。正常一两下新页就进来了（ViewModel 同步换页，下一帧重组）；
 * 攒到这么多还没来，是 ViewModel 没接这一下（本章还在往后排），放手、照常滚。
 * 按下数而不按毫秒：主线程卡一下（GC）时一帧能拖几百毫秒，按时间算会在新页进来前放手，又翻出第二页。
 */
private const val FLIP_PENDING_MAX_DELTAS = 8
private const val CHAPTER_HANDOFF_MS = 200
