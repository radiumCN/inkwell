package com.radium.inkwell.ui.nav

import android.graphics.Bitmap
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import coil3.BitmapImage
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.Motion
import com.radium.inkwell.ui.components.blockTouchesBelow
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

internal enum class CoverSlot { Shelf, Detail, Search, Preview, Speech }
internal data class CoverKey(val slot: CoverSlot, val id: String)
internal val LocalCoverMotion = staticCompositionLocalOf<CoverMotion?> { null }

/** 页面退出组合后旧坐标会失效。用书籍和入口重新绑定，不让朗读条和书架上同一本书互相抢落点。 */
@Composable
internal fun rememberCoverAnchor(id: String?, model: Any?, slot: CoverSlot): CoverAnchor {
    val owner = LocalCoverMotion.current
    val anchor = remember(owner, slot, id, model) {
        CoverAnchor().apply {
            key = id?.let { CoverKey(slot, it) }
            motion = owner
        }
    }
    val key = anchor.key
    if (owner != null && key != null) {
        DisposableEffect(owner, anchor) {
            owner.anchors[key] = anchor
            onDispose {
                if (owner.anchors[key] === anchor) owner.anchors.remove(key)
            }
        }
    }
    return anchor
}

internal data class CoverBounds(val full: Rect, val visible: Rect)

private fun CoverAnchor.bounds(window: IntSize, top: Float, bottom: Float): CoverBounds? {
    val coords = coordinates?.takeIf { it.isAttached } ?: return null
    val start = coords.localToRoot(Offset.Zero)
    val end = coords.localToRoot(Offset(coords.size.width.toFloat(), coords.size.height.toFloat()))
    val full = Rect(start, end)
    val visible = coords.boundsInRoot().intersect(Rect(0f, top, window.width.toFloat(), window.height - bottom))
    if (!full.isFinite || full.isEmpty || visible.isEmpty || visible.height < full.height * .12f) return null
    return CoverBounds(full, visible)
}

/** 每个导航栈独立。只保留进书时的图与位置，不把 View、布局节点或位图写入可恢复的路由。 */
internal class CoverMotion {
    val anchors = mutableStateMapOf<CoverKey, CoverAnchor>()
    var active by mutableStateOf<CoverFlight?>(null)
    var reader: CoverFlight? = null
    var detail: CoverFlight? = null

    fun capture(bookId: String, source: BookLaunchSource, window: IntSize, toReader: Boolean): CoverFlight? {
        val anchor = source.anchor ?: return null
        val key = anchor.key ?: return null
        val bounds = anchor.bounds(window, source.topCoverPx, source.bottomCoverPx) ?: return null
        // 同进程的硬件画布直接复用已解码的封面，避免在点击回调里同步读回硬件位图。
        val image = anchor.bitmap() ?: SharedViewReaderBridge.buildCoverThumbnail(
            anchor.coverImage, source.title, source.placeholderChars,
            bounds.full.width.roundToInt(), bounds.full.height.roundToInt(), source.isRtl,
        ) ?: return null
        return CoverFlight(
            bookId, key, if (toReader) null else CoverKey(CoverSlot.Detail, bookId),
            window, bounds, image, source.cornerRadiusPx, source.topCoverPx, source.bottomCoverPx,
        )
    }
}

private fun CoverAnchor.bitmap() = (coverImage as? BitmapImage)?.bitmap?.takeUnless { it.isRecycled }

internal class CoverFlight(
    val bookId: String,
    val source: CoverKey,
    val destination: CoverKey?,
    val window: IntSize,
    val start: CoverBounds,
    val image: Bitmap,
    val radius: Float,
    val top: Float,
    val bottom: Float,
) {
    val toReader get() = destination == null
    fun includes(key: CoverKey?) = key != null && (key == source || key == destination)

    fun canReturnFromDetail(owner: CoverMotion): Boolean =
        destination != null && owner.anchors[destination]?.bounds(window, 0f, 0f) != null
}

private val Expand = Easing { t -> 1f - (1f + 3.2f * t) * (1f - t).pow(3.2f) }
private val Collapse = Easing { t -> t * t * (3f - 2f * t) }

private fun Float.fade(start: Float, end: Float): Float =
    Collapse.transform(((this - start) / (end - start)).coerceIn(0f, 1f))

/** 详情加载正文目录时可能还没有首帧布局。仅在入场前段预估，实测锚点一就绪就以它为准。 */
@Composable
private fun initialDetailBounds(window: IntSize): Rect = with(LocalDensity.current) {
    val w = Dimens.coverDetailWidth.toPx()
    val left = if (LocalLayoutDirection.current == LayoutDirection.Rtl) {
        window.width - Dimens.listHorizontal.toPx() - w
    } else Dimens.listHorizontal.toPx()
    val top = WindowInsets.statusBars.getTop(this) + Dimens.toolbarHeight.toPx() + Dimens.screenPadding.toPx()
    Rect(left, top, left + w, top + Dimens.coverDetailHeight.toPx())
}

/**
 * 只给当前导航段的上层页面挂动画。列表与详情页各自保留原测量尺寸，绘制时只移动一张封面。
 * 侧滑、取消和松手都由同一个 NavDisplay transition 驱动，退场结束前不会销毁页面。
 */
@Composable
internal fun CoverTransition(
    owner: CoverMotion,
    slide: PageSlideState,
    flight: CoverFlight?,
    paper: (() -> Color)? = null,
    content: @Composable () -> Unit,
) {
    val transition = LocalNavAnimatedContentScope.current.transition
    val window = LocalWindowInfo.current.containerSize
    val moving = transition.currentState != transition.targetState
    val selected = flight?.takeIf { slide.cover === it && it.window == window }
    val progress = transition.animateFloat(
        transitionSpec = {
            when {
                selected == null -> tween(0)
                slide.seekingCover -> tween(Motion.PREDICTIVE_BACK_MS, easing = LinearEasing)
                targetState == EnterExitState.Visible -> tween(if (selected.toReader) 380 else 400, easing = Expand)
                else -> tween(if (selected.toReader) 260 else 300, easing = Collapse)
            }
        },
        label = "CoverTransition",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    val active = if (moving) selected else null
    val goingBack = transition.targetState == EnterExitState.PostExit
    if (active != null) {
        DisposableEffect(active) {
            owner.active = active
            onDispose { if (owner.active === active) owner.active = null }
        }
    }
    val backdrop = MiuixTheme.colorScheme.surface
    val screenRadius = with(LocalDensity.current) { rememberScreenCornerRadius().toPx() }
    val estimate = if (active != null && !active.toReader) initialDetailBounds(window) else Rect.Zero
    val drawing = if (active != null) {
        val path = remember { Path() }
        Modifier.drawWithContent {
            val p = progress.value.coerceIn(0f, 1f)
            val source = owner.anchors[active.source]
            // 返回时只信任当前仍可见的书封。书被移除或隐藏后不能把旧快照飞回空位。
            val start = if (goingBack) source?.bounds(window, active.top, active.bottom) else active.start
            val target = active.destination?.let { owner.anchors[it] }
            val detailBounds = target?.bounds(window, 0f, 0f)
            val end = if (active.toReader) Rect(Offset.Zero, size) else detailBounds?.full ?: estimate
            if (start == null || (active.toReader && p >= 1f)) {
                drawContent()
                return@drawWithContent
            }
            val arc = if (active.toReader) 0f else 4f * p * (1f - p)
            val shift = Offset(15f * density * arc, -27f * density * arc)
            val box = lerp(start.full, end, p).translate(shift)
            val visible = lerp(start.visible, detailBounds?.visible ?: end, p).translate(shift)
            val bitmap = if (goingBack) source?.bitmap() ?: target?.bitmap() ?: active.image else active.image
            if (!active.toReader) {
                drawRect(backdrop, alpha = p.fade(.02f, .59f))
                drawContent()
            }
            val radius = if (active.toReader) {
                active.radius * (1f - p) + screenRadius * p + 16f * density * p * (1f - p)
            } else active.radius
            path.reset()
            path.addRoundRect(RoundRect(box, CornerRadius(radius)))
            clipRect(visible.left, visible.top, visible.right, visible.bottom) {
                clipPath(path) {
                    if (!bitmap.isRecycled) drawCroppedCover(bitmap, box)
                    if (active.toReader) {
                        // 先过渡到当前阅读纸色，再显出正文，避免文字和封面里的图案叠在一起。
                        drawRect(paper?.invoke() ?: backdrop, alpha = p.fade(.4f, .86f))
                        this@drawWithContent.drawContent()
                    }
                }
            }
        }
    } else Modifier
    Box(drawing, propagateMinConstraints = true) {
        Box(
            if (active == null) Modifier else Modifier.graphicsLayer {
                val p = progress.value.coerceIn(0f, 1f)
                if (active.toReader) {
                    val origin = active.start.full
                    scaleX = 1f - (1f - p) * (1f - origin.width / size.width.coerceAtLeast(1f))
                    scaleY = scaleX
                    translationX = (origin.center.x - size.width / 2) * (1f - p)
                    translationY = (origin.center.y - size.height / 2) * (1f - p)
                    alpha = p.fade(.66f, .998f)
                } else alpha = p.fade(.42f, .97f)
            },
            propagateMinConstraints = true,
        ) { content() }
        if (active != null) Box(Modifier.matchParentSize().blockTouchesBelow())
    }
}

private fun DrawScope.drawCroppedCover(image: Bitmap, box: Rect) {
    val scale = max(box.width / image.width, box.height / image.height)
    val w = (image.width * scale).roundToInt()
    val h = (image.height * scale).roundToInt()
    drawImage(
        image.asImageBitmap(),
        dstOffset = IntOffset((box.center.x - w / 2f).roundToInt(), (box.center.y - h / 2f).roundToInt()),
        dstSize = IntSize(w, h),
    )
}
