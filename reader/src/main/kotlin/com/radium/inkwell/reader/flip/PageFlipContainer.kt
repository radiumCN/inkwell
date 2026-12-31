package com.radium.inkwell.reader.flip

import android.os.SystemClock
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import com.radium.inkwell.reader.api.FlipAnimation
import com.radium.inkwell.reader.api.FlipDirection
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.api.TapZones
import com.radium.inkwell.reader.measure.MeasuredParagraph
import com.radium.inkwell.reader.paginate.LayoutSpec
import com.radium.inkwell.reader.paginate.PageItem
import com.radium.inkwell.reader.paginate.PageSpec
import com.radium.inkwell.reader.paginate.SpreadSide
import com.radium.inkwell.reader.render.DialogueHighlight
import com.radium.inkwell.reader.render.PageAnnotationHit
import com.radium.inkwell.reader.render.PageCanvas
import com.radium.inkwell.reader.render.SpreadCanvas
import com.radium.inkwell.reader.render.SpreadPages
import com.radium.inkwell.reader.render.TextSelection
import com.radium.inkwell.reader.render.RenderablePage
import com.radium.inkwell.reader.render.annotationAt
import com.radium.inkwell.reader.render.drawPage
import com.radium.inkwell.reader.render.drawPageContent
import com.radium.inkwell.reader.render.drawSpreadSpineHairline
import com.radium.inkwell.reader.render.imageAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/** 程序化翻页入口（点击区域 / 音量键 / 菜单滑动共用动画路径） */
class FlipController {
    internal val requests = MutableSharedFlow<FlipDirection>(extraBufferCapacity = 2)
    fun requestFlip(direction: FlipDirection) {
        requests.tryEmit(direction)
    }
}

/** 收尾被打断时本地挪一格 prev/cur/next（双栏成对挪动），等 ViewModel 换页追上再丢。 */
private data class HeldPages(
    val current: RenderablePage?,
    val currentRight: RenderablePage?,
    val prev: RenderablePage?,
    val prevRight: RenderablePage?,
    val next: RenderablePage?,
    val nextRight: RenderablePage?,
)

/**
 * 翻页容器：手势判向 → 跟手拖拽 → 松手按位移/速度裁决 commit/回滚。
 * COVER/SLIDE 用图层位移驱动（offset），CURL 用真实触点驱动仿真卷页。
 *
 * 拖拽和收尾只更新绘制阶段读取的位移与触点。仿真在手势期间重放两页的绘制指令。
 */
@Composable
fun PageFlipContainer(
    current: RenderablePage?,
    prev: RenderablePage?,
    next: RenderablePage?,
    layout: LayoutSpec,
    theme: ReaderTheme,
    animation: FlipAnimation,
    /**
     * 是否允许播放动画（系统「移除动画」的取反）。由 ReaderScreen 透传 ——
     * 它用 ContentObserver 实时监听，用户在系统设置里一改立刻生效；
     * 本模块（:reader）看不到 :app 的 animationsEnabled()，故上提为参数。
     */
    animationsEnabled: Boolean,
    /** 翻页落定时震一下。默认关；见 ReaderSettings.flipHaptic */
    hapticOnFlip: Boolean = false,
    gesturesEnabled: Boolean,
    canFlip: (FlipDirection) -> Boolean,
    onCommit: (FlipDirection) -> Unit,
    onCenterTap: () -> Unit,
    controller: FlipController,
    /** 点击分区：哪一格翻上一页、下一页、开菜单。见 [TapZones] */
    tapZones: TapZones = TapZones.DEFAULT,
    modifier: Modifier = Modifier,
    /** 双栏对开时的右页与相邻对开右页；单栏模式下均为 null。 */
    currentRight: RenderablePage? = null,
    prevRight: RenderablePage? = null,
    nextRight: RenderablePage? = null,
    /** 长按选中的文字；只在静止态（没在翻页）才可能非空。非空时不接程序化翻页 */
    selection: TextSelection? = null,
    /** 双栏下选区所属的栏。 */
    selectionSide: SpreadSide? = null,
    /**
     * 只画不拦的高亮（朗读到的那一段）。和 [selection] 分开：从前朗读高亮也从 selection 传进来，
     * 被当成「正在选字」，菜单上滑动翻页、音量键这些程序化翻页全被拦下
     */
    highlight: TextSelection? = null,
    /** 双栏下朗读高亮所属的栏。 */
    highlightSide: SpreadSide? = null,
    /** 对白样式随正文一起绘制，翻动中的两页也保留。 */
    dialogue: DialogueHighlight? = null,
    /** 是否绘制电子书原书 CSS 文字颜色。 */
    showBookTextColor: Boolean = true,
    /**
     * 点在当前页的一张图上（含没取到的那条提示）。返回 true = 这一下处理掉了（点提示条重试），不再翻页 / 开菜单；
     * 点在真图上照旧按点击分区走，由调用方返回 false。
     */
    onImageTap: ((PageItem.ImageBox) -> Boolean)? = null,
    /** 点在当前页的电子书弹注或超链接上。返回 true = 已消费，不再触发翻页/开菜单。 */
    onAnnotationTap: ((PageAnnotationHit) -> Boolean)? = null,
    onTrace: (ReaderTrace) -> Unit = {},
) {
    val traceLatest = rememberUpdatedState(onTrace)
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val flipSlopPx = with(density) { FLIP_SLOP_DP.dp.toPx() }
    // 系统「移除动画」开启时降级为无动画直切（无障碍）
    val effectiveAnim = if (!animationsEnabled) FlipAnimation.NONE else animation
    // 位移/触点用 State 对象本身传给图层，组合阶段不读 .floatValue ——
    // 否则每一帧拖动都会重组两张 PageCanvas，跟手路径变成「每事件重绘整页」。
    val offset = remember { mutableFloatStateOf(0f) }
    val touchX = remember { mutableFloatStateOf(0f) }
    val touchY = remember { mutableFloatStateOf(0f) }
    var downX by remember { mutableFloatStateOf(0f) }
    var cornerBottom by remember { mutableStateOf(true) }
    // 钉 Y（揪整页，卷出竖直圆柱：中间横划、所有后翻）vs 前翻从上下三分之一起手（揪角）。见 curlGrip
    var flatSwipe by remember { mutableStateOf(false) }
    var direction by remember { mutableStateOf<FlipDirection?>(null) }
    var flipId by remember { mutableStateOf(0) }
    var settling by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val settleJob = remember { arrayOf<Job?>(null) }
    val settleGen = remember { intArrayOf(0) }
    val settleStartedAt = remember { longArrayOf(0L) }
    // 收尾动画还在飞时下一刀按上屏幕：必须先把这一页提交掉。
    // 只 cancel + 复位的话，纸会弹回当前页，连翻就像翻不动。
    val inFlightCommitDir = remember { arrayOf<FlipDirection?>(null) }
    var heldPages by remember { mutableStateOf<HeldPages?>(null) }
    val currentLatest = rememberUpdatedState(current)
    val currentRightLatest = rememberUpdatedState(currentRight)
    val prevLatest = rememberUpdatedState(prev)
    val prevRightLatest = rememberUpdatedState(prevRight)
    val nextLatest = rememberUpdatedState(next)
    val nextRightLatest = rememberUpdatedState(nextRight)
    val canFlipLatest by rememberUpdatedState(canFlip)
    val onCommitLatest by rememberUpdatedState(onCommit)
    fun trace(
        action: ReaderTrace.Action,
        dir: FlipDirection? = null,
        reason: String? = null,
        settleMs: Long? = null,
        id: Int? = flipId.takeIf { direction != null },
    ) {
        traceLatest.value(ReaderTrace(action, dir, id, reason = reason, settleMs = settleMs))
    }
    SideEffect {
        if (heldPages != null && current?.spec != null && current.spec == heldPages?.current?.spec) {
            heldPages = null
        }
    }
    // ViewModel 追上来了（当前页对上）就用它给的三页，别等上面那个 SideEffect：它清掉 heldPages 要到下一次重组，
    // 而 held 的邻页是翻之前不知道的（前翻没有 next、后翻没有 prev）。这一帧正好起手下一刀（连着快翻），
    // 底下露出来的就是一张白纸，字闪一下才出来。
    val held = heldPages?.takeUnless { current?.spec != null && current.spec == it.current?.spec }
    val shownCurrent = held?.current ?: current
    val shownCurrentRight = if (held == null) currentRight else held.currentRight
    val shownPrev = if (held == null) prev else held.prev
    val shownPrevRight = if (held == null) prevRight else held.prevRight
    val shownNext = if (held == null) next else held.next
    val shownNextRight = if (held == null) nextRight else held.nextRight

    // 松手速度越快，收尾动画越短（更跟手）；范围 [minMs, maxMs]
    fun settleDuration(velocity: Float, minMs: Int, maxMs: Int): Int {
        val speed = abs(velocity)
        val t = (speed / 4000f).coerceIn(0f, 1f) // 4000px/s 视为最快
        return (maxMs - (maxMs - minMs) * t).toInt()
    }

    fun commitFlip(dir: FlipDirection, reason: String, settleMs: Long? = null) {
        trace(ReaderTrace.Action.COMMIT, dir, reason, settleMs)
        onCommitLatest(dir)
    }

    fun resetFlipState() {
        direction = null
        settling = false
    }

    // direction 在组合阶段切换图层，offset 则由 graphicsLayer 延后读取。收尾时立刻归零，
    // 旧的动画图层可能还没被移除，就先回到原位，把已经滑走的旧页闪回来一帧。
    // 等静止页的组合成功提交、动画图层卸下后再清位移；新手势仍在起手时自行设初值。
    SideEffect {
        if (direction == null) offset.floatValue = 0f
    }

    fun holdAfterCommit(dir: FlipDirection) {
        val cur = currentLatest.value
        val curR = currentRightLatest.value
        val prv = prevLatest.value
        val prvR = prevRightLatest.value
        val nxt = nextLatest.value
        val nxtR = nextRightLatest.value
        val shifted = when (dir) {
            FlipDirection.FORWARD -> nxt?.let {
                HeldPages(current = it, currentRight = nxtR, prev = cur, prevRight = curR, next = null, nextRight = null)
            }
            FlipDirection.BACKWARD -> prv?.let {
                HeldPages(current = it, currentRight = prvR, prev = null, prevRight = null, next = cur, nextRight = curR)
            }
        }
        if (shifted != null) heldPages = shifted
    }

    /** 把还在飞的那一刀落地。ViewModel 换页比重组慢一拍，先本地挪 prev/cur/next，避免弹回旧页。 */
    fun consumeInFlightCommit(elapsedMs: Long) {
        val dir = inFlightCommitDir[0] ?: return
        inFlightCommitDir[0] = null
        holdAfterCommit(dir)
        if (hapticOnFlip) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        commitFlip(dir, "interrupted", elapsedMs)
    }

    suspend fun settle(commit: Boolean, durationMs: Int, gen: Int) {
        val dir = direction ?: return
        val width = size.width.toFloat()
        val targetOffset = when {
            !commit -> 0f
            dir == FlipDirection.FORWARD -> -width
            else -> width
        }
        try {
            if (effectiveAnim == FlipAnimation.CURL && !layout.isDualPage) {
                // 后翻用相对位移（downX 为折叠原点），目标要换算回绝对触点。
                val target = when {
                    commit && dir == FlipDirection.FORWARD -> forwardCurlEndX(width)
                    commit -> downX + width
                    dir == FlipDirection.FORWARD -> width - 1.5f
                    else -> downX - width * 0.3f
                }
                val startOffset = offset.floatValue
                val startTouchX = touchX.floatValue
                val startTouchY = touchY.floatValue
                val finishForward = commit && dir == FlipDirection.FORWARD
                val endTouchY = if (cornerBottom) size.height - 1f else 1f
                animate(0f, 1f, animationSpec = tween(durationMs, easing = LinearOutSlowInEasing)) { progress, _ ->
                    touchX.floatValue = startTouchX + (target - startTouchX) * progress
                    // 斜卷向页边收平，让左上/左下两角的纸背在提交前都离开屏幕。
                    if (finishForward) touchY.floatValue = startTouchY + (endTouchY - startTouchY) * progress
                    offset.floatValue = startOffset + (targetOffset - startOffset) * progress
                }
            } else {
                animate(offset.floatValue, targetOffset, animationSpec = tween(durationMs, easing = LinearOutSlowInEasing)) { v, _ ->
                    offset.floatValue = v
                }
            }
            val elapsedMs = SystemClock.uptimeMillis() - settleStartedAt[0]
            if (commit) {
                // 先换页并复位 direction，再归零：任何中间帧都只会画新当前页。
                inFlightCommitDir[0] = null
                holdAfterCommit(dir)
                if (hapticOnFlip) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                commitFlip(dir, "animation_finished", elapsedMs)
            } else {
                trace(ReaderTrace.Action.ROLLBACK, dir, "animation_finished", elapsedMs)
            }
        } finally {
            // 只复位自己这一轮。新一轮 settle 已经加过 gen 的话，这里动 direction 会把新动画掐死
            if (gen == settleGen[0]) {
                inFlightCommitDir[0] = null
                resetFlipState()
            }
        }
    }

    fun launchSettle(commit: Boolean, velocity: Float = 0f) {
        if (settling) return
        val dir = direction ?: return
        val durationMs = when {
            effectiveAnim == FlipAnimation.CURL && commit -> settleDuration(velocity, 200, 320)
            effectiveAnim == FlipAnimation.CURL -> settleDuration(velocity, 160, 240)
            commit -> settleDuration(velocity, 180, 260)
            else -> settleDuration(velocity, 140, 200)
        }
        val gen = ++settleGen[0]
        settleStartedAt[0] = SystemClock.uptimeMillis()
        settling = true
        trace(ReaderTrace.Action.ANIMATION_START, dir, if (commit) "commit" else "rollback", durationMs.toLong())
        inFlightCommitDir[0] = if (commit) direction else null
        settleJob[0] = scope.launch { settle(commit, durationMs, gen) }
    }

    /** 下一刀接手：该翻过去的立刻提交，再清动画。只清不提交会把纸弹回来。 */
    fun interruptSettle(reason: String) {
        if (settling) {
            val elapsedMs = SystemClock.uptimeMillis() - settleStartedAt[0]
            trace(ReaderTrace.Action.INTERRUPTED, direction, reason, elapsedMs)
            consumeInFlightCommit(elapsedMs)
        }
        settleGen[0] += 1
        settleJob[0]?.cancel()
        resetFlipState()
    }

    fun startProgrammaticFlip(dir: FlipDirection, reason: String) {
        interruptSettle(reason)
        if (!canFlipLatest(dir)) {
            trace(ReaderTrace.Action.BLOCKED, dir)
            if (dir == FlipDirection.FORWARD) commitFlip(dir, "boundary") // 让上层弹"最后一页"提示
            return
        }
        if (effectiveAnim == FlipAnimation.NONE) {
            commitFlip(dir, if (animationsEnabled) "animation_none" else "system_animations_disabled")
            return
        }
        // 点击翻页 = 翻整页，走竖直圆柱：触点 Y 钉到页底（与中间横划一致），别卷出斜角
        cornerBottom = true
        flatSwipe = true
        touchY.floatValue = size.height.toFloat()
        downX = if (dir == FlipDirection.FORWARD) size.width * 0.92f else size.width * 0.08f
        touchX.floatValue = downX
        offset.floatValue = 0f
        flipId++
        direction = dir
        launchSettle(commit = true)
    }

    // startProgrammaticFlip 是每次重组都重新捕获 effectiveAnim / onCommit / canFlip 的局部函数；
    // LaunchedEffect 只随 controller 重启，直接在里面调它就永远是**首帧**那一份 —— 用户在
    // 阅读中把仿真换成滑动、或系统关掉动画后，音量键与菜单滑动翻页仍按旧类型跑。
    // 经 rememberUpdatedState 取最新，与下面 pointerInput 里读到的保持同一帧。
    val programmaticFlip by rememberUpdatedState<(FlipDirection, String) -> Unit> { dir, reason ->
        startProgrammaticFlip(dir, reason)
    }
    val selectionLatest = rememberUpdatedState(selection)
    // 手势循环的 pointerInput 不以它为 key：在面板里改分区不该把正在进行的手势循环拆了重建
    val tapZonesLatest = rememberUpdatedState(tapZones)
    val onImageTapLatest = rememberUpdatedState(onImageTap)
    val onAnnotationTapLatest = rememberUpdatedState(onAnnotationTap)
    val layoutLatest = rememberUpdatedState(layout)
    LaunchedEffect(controller) {
        controller.requests.collect { dir ->
            // 选字中不接程序化翻页（音量键、菜单上的滑动翻页）。拖拽/点按手势早就因为选区停了，
            // 这条路从前却不看：选区和工具条还亮着，底下那页先翻走了，「复制」「净化」拿到的是上一页的字。
            // 这里**不**看 gesturesEnabled —— 菜单上滑动翻页是先关菜单再发请求，请求到的那一刻
            // gesturesEnabled 还没跟上，按它拦就把这一下吞了。
            if (selectionLatest.value != null) {
                trace(ReaderTrace.Action.BLOCKED, dir)
                return@collect
            }
            programmaticFlip(dir, "controller")
        }
    }
    LaunchedEffect(gesturesEnabled) {
        if (!gesturesEnabled) interruptSettle("gestures_disabled")
    }

    Box(
        modifier
            .fillMaxSize()
            .onSizeChanged { size = it }
            // 读屏：本页文字 + 翻页 / 开菜单两个动作（见 readerPageSemantics）
            .readerPageSemantics(
                page = current,
                canFlip = { gesturesEnabled && canFlip(it) },
                onFlip = { trace(ReaderTrace.Action.ACCESSIBILITY, it); programmaticFlip(it, "accessibility") },
                onMenu = onCenterTap,
            )
            .pointerInput(gesturesEnabled, effectiveAnim, flipSlopPx) {
                if (!gesturesEnabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    // 先让上一页继续播，等横向翻页手势成立再接管。
                    val startedDuringFlip = direction != null
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var last = down
                    var dragDir: FlipDirection? = null
                    var followedFlipId: Int? = null
                    fun isFollowing() = followedFlipId == flipId && direction != null && !settling
                    fun traceSwipe(dir: FlipDirection, velocityX: Float, elapsed: Long) {
                        val swipe = ReaderTrace.Swipe(
                            down.position.round(), last.position.round(), size, elapsed, velocityX.toInt(),
                        )
                        traceLatest.value(ReaderTrace(ReaderTrace.Action.SWIPE_RELEASE, dir, followedFlipId, swipe = swipe))
                    }
                    var cancelled = false
                    // 快甩时位移经常整段落在抬手那一帧。必须先判 slop 再看 pressed ——
                    // 先因 UP 跳出的话，offset 几乎是 0，松手当回弹，中间还会被当成开菜单。
                    // 也不走 horizontalDrag：它不把 UP 交给回调，抬手位移和速度都会丢；
                    // 若 UP 已经发生，它还会一直等下一个事件，仿真就停在半页。
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            // 系统收走手势（边缘侧滑返回、下拉通知栏、弹窗抢焦点）时，Compose 把 ACTION_CANCEL
                            // 合成为一次「已消费的抬手」。只看 pressed 会当成真松手：没过 slop 判成点按 →
                            // 翻页或开菜单，过了 slop 按松手速度提交翻页。真抬手到这里还没人消费过。
                            // 手指还按着、事件却已被消费，是外层在 Initial 阶段把这一手接走了（阅读页的双指调字号、
                            // 右边缘调亮度）：同样按取消收场 —— 否则第二根手指按下前那一截位移会被当成翻页，
                            // 边调字号边卷页。这一层自己的 consume 只作用于当次事件，不会让下一次事件看着「已消费」
                            if (change.isConsumed) {
                                cancelled = true
                                break
                            }
                            tracker.addPosition(change.uptimeMillis, change.position)
                            last = change
                            val dx = change.position.x - down.position.x
                            val dy = change.position.y - down.position.y
                            if (dragDir == null) {
                                val dir = passedFlipSlop(dx, dy, flipSlopPx)
                                if (dir == null) {
                                    if (!change.pressed) break
                                    continue
                                }
                                change.consume()
                                dragDir = dir
                                // 连翻：收尾还在播时下一刀接手。先把上一页提交掉，再跟手。
                                if (settling || direction != null || inFlightCommitDir[0] != null) {
                                    interruptSettle("next_swipe")
                                }
                                val flippable = canFlipLatest(dir)
                                val width = size.width.toFloat()
                                // 必须用 effectiveAnim：系统把动画时长设为 0 时（开发者选项/无障碍）它降级为 NONE，
                                // 而 animation 仍是 CURL/COVER/SLIDE。用后者会把 direction 置上，紧接着下面
                                // NONE 分支提前 return、永不复位 direction，此后点击与拖拽翻页全被挡死。
                                if (flippable && effectiveAnim != FlipAnimation.NONE) {
                                    val h = size.height.toFloat()
                                    // 卷角与触点 Y 在手势开始时锁定：后翻一律右下角、一律钉 Y；
                                    // 前翻中间那一带钉 Y、上下三分之一揪角。两条互相牵连，规则与来由见 curlGrip
                                    val grip = curlGrip(dir, down.position.y, h)
                                    cornerBottom = grip.cornerBottom
                                    flatSwipe = grip.pinTouchY
                                    touchY.floatValue = if (flatSwipe) {
                                        if (cornerBottom) h else 0f
                                    } else {
                                        change.position.y
                                    }
                                    downX = down.position.x
                                    touchX.floatValue = change.position.x
                                    offset.floatValue = seedFlipOffset(dx, dir, width)
                                    flipId++
                                    direction = dir
                                    followedFlipId = flipId
                                }
                                if (!change.pressed) break
                                continue
                            }
                            change.consume()
                            if (isFollowing()) {
                                val width = size.width.toFloat()
                                val dir = dragDir
                                // 拖拽路径直写状态，不经协程（每事件 launch 会造成输入延迟与分配抖动）。
                                // 钉 Y 时（中间横划、所有后翻）Y 保持钉在页边，不跟手指上下漂 —— 否则折痕会随手抖来抖去
                                touchY.floatValue = if (flatSwipe) {
                                    if (cornerBottom) size.height.toFloat() else 0f
                                } else {
                                    change.position.y
                                }
                                touchX.floatValue = change.position.x
                                // 用相对落点的总位移，不累加 positionChange：UP 没有 delta，累加会少最后一截。
                                offset.floatValue = seedFlipOffset(
                                    change.position.x - down.position.x, dir, width,
                                )
                            }
                            if (!change.pressed) break
                        }
                    } catch (e: CancellationException) {
                        trace(ReaderTrace.Action.SWIPE_CANCELLED, dragDir, "input_restarted", id = followedFlipId)
                        // pointerInput 被掐时别把 direction 晾着：仿真会停在半页，此后点击也不翻。
                        if (isFollowing()) {
                            val dir = direction
                            if (dir != null && canFlipLatest(dir)) {
                                val width = size.width.toFloat()
                                val elapsed = (last.uptimeMillis - down.uptimeMillis).coerceAtLeast(0L)
                                if (shouldCommitHorizontalFlip(
                                        offset.floatValue,
                                        tracker.calculateVelocity().x,
                                        width,
                                        dir,
                                        elapsed,
                                    )
                                ) {
                                    holdAfterCommit(dir)
                                    commitFlip(dir, "gesture_cancelled")
                                }
                            }
                            resetFlipState()
                        }
                        throw e
                    }
                    if (cancelled) {
                        trace(ReaderTrace.Action.SWIPE_CANCELLED, dragDir, "input_consumed", id = followedFlipId)
                        // 跟手到一半被收走：弹回当前页，不提交
                        if (isFollowing()) launchSettle(commit = false)
                        return@awaitEachGesture
                    }
                    if (dragDir == null) {
                        val dx = last.position.x - down.position.x
                        val dy = last.position.y - down.position.y
                        val velocity = tracker.calculateVelocity().x
                        val action = classifyReleaseBeforeSlop(
                            dx, dy, velocity, flipSlopPx, FLIP_COMMIT_VELOCITY_PX,
                        )
                        when (action) {
                            is FlipReleaseBeforeSlop.Flick -> {
                                traceSwipe(action.direction, velocity, (last.uptimeMillis - down.uptimeMillis).coerceAtLeast(0L))
                                programmaticFlip(action.direction, "next_flick")
                            }
                            FlipReleaseBeforeSlop.Tap -> {
                                val idle = !startedDuringFlip && direction == null
                                val activeLayout = layoutLatest.value
                                val dual = activeLayout.spread
                                val hitSide = dual?.hitSide(down.position.x)
                                val activePage = when (hitSide) {
                                    SpreadSide.RIGHT -> heldPages?.currentRight ?: currentRightLatest.value
                                    else -> heldPages?.current ?: currentLatest.value
                                }
                                val hitLayout = if (hitSide != null) activeLayout.columnLayout(hitSide) else activeLayout
                                val hit = if (!idle) null else onImageTapLatest.value?.let {
                                    activePage?.imageAt(down.position.x, down.position.y, hitLayout)
                                }
                                val consumedByImage = hit != null && onImageTapLatest.value?.invoke(hit) == true
                                val annotationHit = if (!idle || consumedByImage) null else onAnnotationTapLatest.value?.let {
                                    activePage?.annotationAt(down.position.x, down.position.y, hitLayout)
                                }
                                val consumedByAnnotation = annotationHit != null &&
                                    onAnnotationTapLatest.value?.invoke(annotationHit) == true
                                if (!consumedByImage && !consumedByAnnotation) {
                                    tapAction(
                                        down.position.x, down.position.y,
                                        size.width.toFloat(), size.height.toFloat(),
                                        tapZonesLatest.value,
                                    ).dispatch(
                                        onMenu = {
                                            if (idle) {
                                                trace(ReaderTrace.Action.TAP)
                                                onCenterTap()
                                            }
                                        },
                                        onFlip = {
                                            trace(ReaderTrace.Action.TAP, it, id = null)
                                            programmaticFlip(it, "next_tap")
                                        },
                                    )
                                }
                            }
                            FlipReleaseBeforeSlop.Ignore -> Unit
                        }
                        return@awaitEachGesture
                    }
                    val dir = dragDir
                    val velocity = tracker.calculateVelocity().x
                    val elapsed = (last.uptimeMillis - down.uptimeMillis).coerceAtLeast(0L)
                    traceSwipe(dir, velocity, elapsed)
                    if (followedFlipId != null && !isFollowing()) return@awaitEachGesture
                    val flippable = canFlipLatest(dir)
                    val width = size.width.toFloat()
                    if (!flippable) {
                        trace(ReaderTrace.Action.BLOCKED, dir)
                        // 书首/书末：无动画，前翻到底时提示
                        if (dir == FlipDirection.FORWARD) commitFlip(dir, "boundary")
                        if (isFollowing()) resetFlipState()
                        return@awaitEachGesture
                    }
                    if (effectiveAnim == FlipAnimation.NONE) {
                        commitFlip(dir, if (animationsEnabled) "animation_none" else "system_animations_disabled")
                        return@awaitEachGesture
                    }
                    val displacement = seedFlipOffset(last.position.x - down.position.x, dir, width)
                    val commit = shouldCommitHorizontalFlip(displacement, velocity, width, dir, elapsed)
                    if (isFollowing()) {
                        launchSettle(commit, velocity)
                    } else if (commit) {
                        programmaticFlip(dir, "next_swipe")
                    }
                }
            },
    ) {
        val painted = selection ?: highlight
        if (layout.isDualPage) {
            val curSpread = SpreadPages(shownCurrent, shownCurrentRight)
            val prevSpread = SpreadPages(shownPrev, shownPrevRight)
            val nextSpread = SpreadPages(shownNext, shownNextRight)
            when (effectiveAnim) {
                FlipAnimation.NONE, FlipAnimation.SCROLL -> SpreadCanvas(
                    spread = curSpread, layout = layout, theme = theme,
                    selection = selection, selectionSide = selectionSide,
                    highlight = highlight, highlightSide = highlightSide,
                    dialogue = dialogue, showBookTextColor = showBookTextColor,
                )
                FlipAnimation.SLIDE -> DualSlideLayers(
                    curSpread, prevSpread, nextSpread, layout, theme, direction, offset, size.width.toFloat(),
                    selection = selection, selectionSide = selectionSide,
                    highlight = highlight, highlightSide = highlightSide,
                    dialogue = dialogue, showBookTextColor = showBookTextColor,
                )
                FlipAnimation.COVER -> DualCoverLayers(
                    curSpread, prevSpread, nextSpread, layout, theme, direction, offset, size.width.toFloat(),
                    selection = selection, selectionSide = selectionSide,
                    highlight = highlight, highlightSide = highlightSide,
                    dialogue = dialogue, showBookTextColor = showBookTextColor,
                )
                FlipAnimation.CURL -> DualCurlLayer(
                    current = curSpread, prev = prevSpread, next = nextSpread,
                    layout = layout, theme = theme, direction = direction,
                    gesturesEnabled = gesturesEnabled,
                    offset = offset,
                    cornerBottom = cornerBottom,
                    pinTouchY = flatSwipe,
                    size = size,
                    flipId = flipId,
                    onTrace = { traceLatest.value(it) },
                    selection = selection, selectionSide = selectionSide,
                    highlight = highlight, highlightSide = highlightSide,
                    dialogue = dialogue, showBookTextColor = showBookTextColor,
                )
            }
        } else when (effectiveAnim) {
            // 滚动模式根本不该走到这里 —— 它是另一条渲染路径，由 ReaderScreen 分流。
            // 万一走到了（比如设置迁移遗漏），静态画当前页，总好过崩溃或白屏。
            FlipAnimation.NONE, FlipAnimation.SCROLL ->
                PageCanvas(shownCurrent, layout, theme, selection = painted, dialogue = dialogue, showBookTextColor = showBookTextColor)
            FlipAnimation.SLIDE -> SlideLayers(
                painted, shownCurrent, shownPrev, shownNext, layout, theme, direction, offset, size.width.toFloat(),
                dialogue = dialogue, showBookTextColor = showBookTextColor,
            )
            FlipAnimation.COVER -> CoverLayers(
                painted, shownCurrent, shownPrev, shownNext, layout, theme, direction, offset, size.width.toFloat(),
                dialogue = dialogue, showBookTextColor = showBookTextColor,
            )
            FlipAnimation.CURL -> CurlLayer(
                selection = painted,
                dialogue = dialogue,
                showBookTextColor = showBookTextColor,
                current = shownCurrent, prev = shownPrev, next = shownNext,
                layout = layout, theme = theme, direction = direction,
                gesturesEnabled = gesturesEnabled,
                touchX = touchX,
                downX = downX,
                touchY = touchY,
                cornerBottom = cornerBottom,
                pinTouchY = flatSwipe,
                size = size,
                flipId = flipId, onTrace = { traceLatest.value(it) },
            )
        }
    }
}

@Composable
private fun SlideLayers(
    selection: TextSelection? = null,
    current: RenderablePage?,
    prev: RenderablePage?,
    next: RenderablePage?,
    layout: LayoutSpec,
    theme: ReaderTheme,
    direction: FlipDirection?,
    offset: MutableFloatState,
    width: Float,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    when (direction) {
        null -> PageCanvas(current, layout, theme, selection = selection, dialogue = dialogue, showBookTextColor = showBookTextColor)
        FlipDirection.FORWARD -> {
            PageCanvas(current, layout, theme, Modifier.graphicsLayer { translationX = offset.floatValue }, dialogue = dialogue, showBookTextColor = showBookTextColor)
            PageCanvas(next, layout, theme, Modifier.graphicsLayer { translationX = offset.floatValue + width }, dialogue = dialogue, showBookTextColor = showBookTextColor)
        }
        FlipDirection.BACKWARD -> {
            PageCanvas(current, layout, theme, Modifier.graphicsLayer { translationX = offset.floatValue }, dialogue = dialogue, showBookTextColor = showBookTextColor)
            PageCanvas(prev, layout, theme, Modifier.graphicsLayer { translationX = offset.floatValue - width }, dialogue = dialogue, showBookTextColor = showBookTextColor)
        }
    }
}

@Composable
private fun CoverLayers(
    selection: TextSelection? = null,
    current: RenderablePage?,
    prev: RenderablePage?,
    next: RenderablePage?,
    layout: LayoutSpec,
    theme: ReaderTheme,
    direction: FlipDirection?,
    offset: MutableFloatState,
    width: Float,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    when (direction) {
        null -> PageCanvas(current, layout, theme, selection = selection, dialogue = dialogue, showBookTextColor = showBookTextColor)
        FlipDirection.FORWARD -> {
            // 下页静止在底，当前页被拖走并带右缘阴影
            PageCanvas(next, layout, theme, dialogue = dialogue, showBookTextColor = showBookTextColor)
            PageCanvas(
                current, layout, theme,
                Modifier.graphicsLayer { translationX = offset.floatValue }.edgeShadow(),
                dialogue = dialogue,
                showBookTextColor = showBookTextColor,
            )
        }
        FlipDirection.BACKWARD -> {
            // 上一页从左滑入盖住当前页
            PageCanvas(current, layout, theme, dialogue = dialogue, showBookTextColor = showBookTextColor)
            PageCanvas(
                prev, layout, theme,
                Modifier.graphicsLayer { translationX = offset.floatValue - width }.edgeShadow(),
                dialogue = dialogue,
                showBookTextColor = showBookTextColor,
            )
        }
    }
}

/** 页面右缘渐变投影。颜色常驻，避免 COVER 每帧 listOf */
private val EDGE_SHADOW_COLORS = listOf(Color(0x33000000), Color.Transparent)

private fun Modifier.edgeShadow(): Modifier = drawBehind {
    val shadow = 16f
    drawRect(
        brush = androidx.compose.ui.graphics.Brush.horizontalGradient(
            colors = EDGE_SHADOW_COLORS,
            startX = size.width,
            endX = size.width + shadow,
        ),
        topLeft = Offset(size.width, 0f),
        size = androidx.compose.ui.geometry.Size(shadow, size.height),
    )
}

@Composable
private fun CurlLayer(
    current: RenderablePage?,
    prev: RenderablePage?,
    next: RenderablePage?,
    layout: LayoutSpec,
    theme: ReaderTheme,
    direction: FlipDirection?,
    gesturesEnabled: Boolean,
    touchX: MutableFloatState,
    downX: Float,
    touchY: MutableFloatState,
    cornerBottom: Boolean,
    pinTouchY: Boolean,
    size: IntSize,
    flipId: Int,
    onTrace: (ReaderTrace) -> Unit,
    selection: TextSelection? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    // 设置面板和选区遮住手势时，只用静态正文预览。
    if (size.width <= 1 || size.height <= 1 || (!gesturesEnabled && direction == null)) {
        PageCanvas(current, layout, theme, selection = selection, dialogue = dialogue, showBookTextColor = showBookTextColor)
        return
    }
    // 跨手势复用路径和阴影。
    val renderer = remember(size) { CurlRenderer(size.width.toFloat(), size.height.toFloat()) }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    // 同一页在当前页和邻页之间挪动时也能复用记录。离开这个范围就由 Compose 释放。
    val pages = listOfNotNull(current, prev, next).associateBy { it.curlKey() }
    val recordings = pages.mapValues { (pageKey, page) ->
        key(pageKey, layout, theme, dialogue, showBookTextColor, size, density, layoutDirection) {
            val layer = rememberGraphicsLayer()
            remember(layer) {
                CurlPageRecording(layer) {
                    layer.record(density, layoutDirection, size) { drawCurlPage(page, layout, theme, dialogue, showBookTextColor) }
                }
            }
        }
    }
    if (direction == null) {
        LaunchedEffect(recordings) {
            // 使用普通绘制记录。空闲时每帧至多准备一页，纸背的离屏纹理只在翻页时创建。
            for (recording in recordings.values) {
                if (!recording.isPrepared) withFrameNanos { recording.prepare() }
            }
        }
        PageCanvas(current, layout, theme, selection = selection, dialogue = dialogue, showBookTextColor = showBookTextColor)
        return
    }
    val frontPage = if (direction == FlipDirection.FORWARD) current else prev
    val underPage = if (direction == FlipDirection.FORWARD) next else current
    val grip = CurlGrip(cornerBottom, pinTouchY)
    // 连翻可在上一页提交的同一帧启动，但 ViewModel 的相邻页还未跟上。
    // 本次先显示整页，避免卷开空白页，也避免相邻页到齐后从动画中途突然出现。
    val missingPageReason = when {
        frontPage == null -> "front_page_unavailable"
        underPage == null -> "under_page_unavailable"
        else -> null
    }
    val pendingPage = remember(flipId) { missingPageReason } ?: missingPageReason
    if (pendingPage != null) {
        LaunchedEffect(flipId, pendingPage) {
            onTrace(
                ReaderTrace(
                    ReaderTrace.Action.RENDER_SELECTED, direction, flipId,
                    ReaderTrace.Render.CURL_PENDING_PAGE, pendingPage, curlGrip = grip,
                ),
            )
        }
        PageCanvas(current, layout, theme, selection = selection, dialogue = dialogue, showBookTextColor = showBookTextColor)
        return
    }
    val front = checkNotNull(frontPage)
    val under = checkNotNull(underPage)
    val frontRecording = recordings.getValue(front.curlKey())
    val underRecording = recordings.getValue(under.curlKey())
    LaunchedEffect(flipId) {
        onTrace(
            ReaderTrace(ReaderTrace.Action.RENDER_SELECTED, direction, flipId, ReaderTrace.Render.CURL_LAYERS, curlGrip = grip),
        )
    }
    val drawing = remember(renderer, frontRecording, underRecording, direction, downX, cornerBottom, touchX, touchY) {
        Modifier.drawWithCache {
            // 连翻时空闲帧还没准备好邻页，在起手时补录这一页。
            val frontLayer = frontRecording.prepare()
            val underLayer = underRecording.prepare()
            val backLayer = obtainGraphicsLayer().apply {
                // 纸背复用正面的绘制记录，整组应用淡墨透明度。镜像和裁剪在外层随触点变化。
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = CURL_BACK_INK_ALPHA / 255f
                record { drawLayer(frontLayer) }
            }
            onDrawBehind {
                val tx = if (direction == FlipDirection.BACKWARD) touchX.floatValue - downX else touchX.floatValue
                drawIntoCanvas { canvas ->
                    val native = canvas.nativeCanvas
                    val hardware = native.isHardwareAccelerated
                    renderer.draw(
                        native, tx, touchY.floatValue, cornerBottom,
                        paperColor = theme.background.toInt(),
                        drawFront = { if (hardware) drawLayer(frontLayer) else drawCurlPage(front, layout, theme, dialogue, showBookTextColor) },
                        drawUnder = { if (hardware) drawLayer(underLayer) else drawCurlPage(under, layout, theme, dialogue, showBookTextColor) },
                        drawBack = if (hardware) ({ drawLayer(backLayer) }) else null,
                    )
                }
            }
        }
    }
    Spacer(Modifier.fillMaxSize().then(drawing))
}

private class CurlPageRecording(
    private val layer: GraphicsLayer,
    private val record: () -> Unit,
) {
    var isPrepared = false
        private set

    fun prepare(): GraphicsLayer {
        if (!isPrepared) {
            record()
            isPrepared = true
        }
        return layer
    }
}

private fun DrawScope.drawCurlPage(
    page: RenderablePage,
    layout: LayoutSpec,
    theme: ReaderTheme,
    dialogue: DialogueHighlight?,
    showBookTextColor: Boolean,
) {
    // 渲染器已铺纸色。透明的正文层合成到同一纸色，淡墨和插图保留原有透明度。
    if (Color(theme.background).alpha == 1f) {
        drawPageContent(page, layout, theme, dialogue = dialogue, showBookTextColor = showBookTextColor)
    } else {
        drawPage(page, layout, theme, dialogue = dialogue, showBookTextColor = showBookTextColor)
    }
}

/**
 * 一张卷页绘制记录对应的页面内容。
 *
 * 光比 [PageSpec] 不够：改了净化规则后重排，同一页的 spec 可能一模一样（行数、偏移都没变），字却换过了。
 * 那时 measured 一定是新的一份（每次分页都新建），所以再按引用比一次 measured。
 * 图片异步解码后 spec 和 measured 不变，必须同时比较 images，避免复用带占位框的旧绘制记录。
 */
internal class CurlPageKey(
    val spec: PageSpec,
    val measured: Map<Int, MeasuredParagraph>,
    val images: Map<Int, androidx.compose.ui.graphics.ImageBitmap>,
    val failedImages: Set<Int> = emptySet(),
) {
    override fun equals(other: Any?): Boolean =
        other is CurlPageKey && other.measured === measured && other.spec == spec &&
            other.images == images && other.failedImages == failedImages

    // 一次只驻留当前页和邻页。用章、页和测量实例定位，避免建表、查找和 Compose key 反复哈希表格与行内图。
    // 真正复用前仍由 equals 核对测量结果、排版与图片。
    override fun hashCode(): Int =
        31 * (31 * spec.chapterIndex + spec.pageIndexInChapter) + System.identityHashCode(measured)
}

private fun RenderablePage.curlKey() = CurlPageKey(spec, measured, images, failedImages)

@Composable
private fun DualSlideLayers(
    current: SpreadPages,
    prev: SpreadPages,
    next: SpreadPages,
    layout: LayoutSpec,
    theme: ReaderTheme,
    direction: FlipDirection?,
    offset: MutableFloatState,
    width: Float,
    selection: TextSelection? = null,
    selectionSide: SpreadSide? = null,
    highlight: TextSelection? = null,
    highlightSide: SpreadSide? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    when (direction) {
        null -> SpreadCanvas(
            current, layout, theme,
            selection = selection, selectionSide = selectionSide,
            highlight = highlight, highlightSide = highlightSide,
            dialogue = dialogue, showBookTextColor = showBookTextColor,
        )
        FlipDirection.FORWARD -> {
            SpreadCanvas(current, layout, theme, Modifier.graphicsLayer { translationX = offset.floatValue }, dialogue = dialogue, showBookTextColor = showBookTextColor)
            SpreadCanvas(next, layout, theme, Modifier.graphicsLayer { translationX = offset.floatValue + width }, dialogue = dialogue, showBookTextColor = showBookTextColor)
        }
        FlipDirection.BACKWARD -> {
            SpreadCanvas(current, layout, theme, Modifier.graphicsLayer { translationX = offset.floatValue }, dialogue = dialogue, showBookTextColor = showBookTextColor)
            SpreadCanvas(prev, layout, theme, Modifier.graphicsLayer { translationX = offset.floatValue - width }, dialogue = dialogue, showBookTextColor = showBookTextColor)
        }
    }
}

@Composable
private fun DualCoverLayers(
    current: SpreadPages,
    prev: SpreadPages,
    next: SpreadPages,
    layout: LayoutSpec,
    theme: ReaderTheme,
    direction: FlipDirection?,
    offset: MutableFloatState,
    width: Float,
    selection: TextSelection? = null,
    selectionSide: SpreadSide? = null,
    highlight: TextSelection? = null,
    highlightSide: SpreadSide? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    when (direction) {
        null -> SpreadCanvas(
            current, layout, theme,
            selection = selection, selectionSide = selectionSide,
            highlight = highlight, highlightSide = highlightSide,
            dialogue = dialogue, showBookTextColor = showBookTextColor,
        )
        FlipDirection.FORWARD -> {
            SpreadCanvas(next, layout, theme, dialogue = dialogue, showBookTextColor = showBookTextColor)
            SpreadCanvas(
                current, layout, theme,
                Modifier.graphicsLayer { translationX = offset.floatValue }.edgeShadow(),
                dialogue = dialogue, showBookTextColor = showBookTextColor,
            )
        }
        FlipDirection.BACKWARD -> {
            SpreadCanvas(current, layout, theme, dialogue = dialogue, showBookTextColor = showBookTextColor)
            SpreadCanvas(
                prev, layout, theme,
                Modifier.graphicsLayer { translationX = offset.floatValue - width }.edgeShadow(),
                dialogue = dialogue, showBookTextColor = showBookTextColor,
            )
        }
    }
}

private data class DualSideKey(val side: SpreadSide, val pageKey: CurlPageKey)

@Composable
private fun DualCurlLayer(
    current: SpreadPages,
    prev: SpreadPages,
    next: SpreadPages,
    layout: LayoutSpec,
    theme: ReaderTheme,
    direction: FlipDirection?,
    gesturesEnabled: Boolean,
    offset: MutableFloatState,
    cornerBottom: Boolean,
    pinTouchY: Boolean,
    size: IntSize,
    flipId: Int,
    onTrace: (ReaderTrace) -> Unit,
    selection: TextSelection? = null,
    selectionSide: SpreadSide? = null,
    highlight: TextSelection? = null,
    highlightSide: SpreadSide? = null,
    dialogue: DialogueHighlight? = null,
    showBookTextColor: Boolean = true,
) {
    val dual = layout.spread
    if (dual == null || size.width <= 1 || size.height <= 1 || (!gesturesEnabled && direction == null)) {
        SpreadCanvas(
            current, layout, theme,
            selection = selection, selectionSide = selectionSide,
            highlight = highlight, highlightSide = highlightSide,
            dialogue = dialogue, showBookTextColor = showBookTextColor,
        )
        return
    }
    val renderer = remember(size, dual.spineX) {
        DualCurlRenderer(size.width.toFloat(), size.height.toFloat(), dual.spineX)
    }
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val leftLayout = remember(layout) { layout.columnLayout(SpreadSide.LEFT) }
    val rightLayout = remember(layout) { layout.columnLayout(SpreadSide.RIGHT) }

    // 按 (栏位, 页指纹) 缓存各单叶录制图层，连翻时复用的页无需重绘。
    val slotEntries = buildMap<DualSideKey, Pair<SpreadSide, RenderablePage>> {
        current.left?.let { put(DualSideKey(SpreadSide.LEFT, it.curlKey()), SpreadSide.LEFT to it) }
        current.right?.let { put(DualSideKey(SpreadSide.RIGHT, it.curlKey()), SpreadSide.RIGHT to it) }
        prev.left?.let { put(DualSideKey(SpreadSide.LEFT, it.curlKey()), SpreadSide.LEFT to it) }
        prev.right?.let { put(DualSideKey(SpreadSide.RIGHT, it.curlKey()), SpreadSide.RIGHT to it) }
        next.left?.let { put(DualSideKey(SpreadSide.LEFT, it.curlKey()), SpreadSide.LEFT to it) }
        next.right?.let { put(DualSideKey(SpreadSide.RIGHT, it.curlKey()), SpreadSide.RIGHT to it) }
    }
    val recordings = slotEntries.mapValues { (slotKey, pair) ->
        val (side, page) = pair
        val colLayout = if (side == SpreadSide.LEFT) leftLayout else rightLayout
        key(slotKey, colLayout, theme, dialogue, showBookTextColor, size, density, layoutDirection) {
            val layer = rememberGraphicsLayer()
            remember(layer) {
                CurlPageRecording(layer) {
                    layer.record(density, layoutDirection, size) {
                        drawCurlPage(page, colLayout, theme, dialogue, showBookTextColor)
                    }
                }
            }
        }
    }

    if (direction == null) {
        LaunchedEffect(recordings) {
            for (recording in recordings.values) {
                if (!recording.isPrepared) withFrameNanos { recording.prepare() }
            }
        }
        SpreadCanvas(
            current, layout, theme,
            selection = selection, selectionSide = selectionSide,
            highlight = highlight, highlightSide = highlightSide,
            dialogue = dialogue, showBookTextColor = showBookTextColor,
        )
        return
    }

    val fromRight = direction == FlipDirection.FORWARD
    val targetSpread = if (fromRight) next else prev
    val grip = CurlGrip(cornerBottom, pinTouchY)
    val missingReason = when {
        current.left == null -> "front_page_unavailable"
        targetSpread.left == null -> "under_page_unavailable"
        else -> null
    }
    val pending = remember(flipId) { missingReason } ?: missingReason
    if (pending != null) {
        LaunchedEffect(flipId, pending) {
            onTrace(
                ReaderTrace(
                    ReaderTrace.Action.RENDER_SELECTED, direction, flipId,
                    ReaderTrace.Render.CURL_PENDING_PAGE, pending, curlGrip = grip,
                ),
            )
        }
        SpreadCanvas(
            current, layout, theme,
            selection = selection, selectionSide = selectionSide,
            highlight = highlight, highlightSide = highlightSide,
            dialogue = dialogue, showBookTextColor = showBookTextColor,
        )
        return
    }

    // 前翻：左底 curLeft 静止，右底露 nextRight，翻叶正面 curRight，翻叶背面正向绘 nextLeft。
    // 后翻：右底 curRight 静止，左底露 prevLeft，翻叶正面 curLeft，翻叶背面正向绘 prevRight。
    val staticPage = if (fromRight) current.left else current.right
    val revealedPage = if (fromRight) next.right else prev.left
    val frontPage = if (fromRight) current.right else current.left
    val backPage = if (fromRight) next.left else prev.right

    val staticSide = if (fromRight) SpreadSide.LEFT else SpreadSide.RIGHT
    val revealedSide = if (fromRight) SpreadSide.RIGHT else SpreadSide.LEFT
    val frontSide = if (fromRight) SpreadSide.RIGHT else SpreadSide.LEFT
    val backSide = if (fromRight) SpreadSide.LEFT else SpreadSide.RIGHT

    val staticRec = staticPage?.let { recordings[DualSideKey(staticSide, it.curlKey())] }
    val revealedRec = revealedPage?.let { recordings[DualSideKey(revealedSide, it.curlKey())] }
    val frontRec = frontPage?.let { recordings[DualSideKey(frontSide, it.curlKey())] }
    val backRec = backPage?.let { recordings[DualSideKey(backSide, it.curlKey())] }

    LaunchedEffect(flipId) {
        onTrace(
            ReaderTrace(ReaderTrace.Action.RENDER_SELECTED, direction, flipId, ReaderTrace.Render.CURL_LAYERS, curlGrip = grip),
        )
    }

    val drawing = remember(
        renderer, staticRec, revealedRec, frontRec, backRec, fromRight, cornerBottom, pinTouchY,
        offset, layout, theme, dialogue, showBookTextColor,
    ) {
        Modifier.drawWithCache {
            val staticLayer = staticRec?.prepare()
            val revealedLayer = revealedRec?.prepare()
            val frontLayer = frontRec?.prepare()
            val backLayer = backRec?.prepare()
            onDrawBehind {
                val tx = if (fromRight) size.width + offset.floatValue else offset.floatValue
                drawIntoCanvas { canvas ->
                    val native = canvas.nativeCanvas
                    val hardware = native.isHardwareAccelerated
                    fun drawSlot(layer: GraphicsLayer?, page: RenderablePage?, side: SpreadSide) {
                        if (page == null) return
                        if (hardware && layer != null) drawLayer(layer)
                        else drawCurlPage(page, if (side == SpreadSide.LEFT) leftLayout else rightLayout, theme, dialogue, showBookTextColor)
                    }
                    renderer.draw(
                        canvas = native,
                        touchX = tx,
                        fromRight = fromRight,
                        cornerBottom = cornerBottom,
                        pinTouchY = pinTouchY,
                        paperColor = theme.background.toInt(),
                        drawStaticSide = { drawSlot(staticLayer, staticPage, staticSide) },
                        drawRevealedSide = { drawSlot(revealedLayer, revealedPage, revealedSide) },
                        drawLeafFront = { drawSlot(frontLayer, frontPage, frontSide) },
                        drawLeafBack = { drawSlot(backLayer, backPage, backSide) },
                    )
                    drawSpreadSpineHairline(dual.spineX, layout, theme)
                }
            }
        }
    }
    Spacer(Modifier.fillMaxSize().then(drawing))
}
