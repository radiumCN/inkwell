package com.radium.inkwell.ui.nav

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.IntSize
import coil3.Image
import coil3.toBitmap
import com.itgsa.animation.sharedview.ViewAnimationConfig
import com.itgsa.animation.sharedview.ViewAnimationExtras
import com.itgsa.animation.sharedview.ViewAnimationListener
import com.itgsa.animation.sharedview.ViewAnimationManager
import com.itgsa.animation.sharedview.ViewAnimationType
import com.radium.inkwell.ReaderActivity
import com.radium.inkwell.ui.components.COVER_PALETTE
import com.radium.inkwell.ui.components.COVER_TITLE_INK
import com.radium.inkwell.ui.components.colorIndex
import com.radium.inkwell.ui.components.defaultCoverLabel
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 金标联盟（ITGSA）SharedView Kit 要求的 bounds 坐标系。
 *
 * 不能按品牌或系统版本硬编码：必须在启动前和返回前查询 `getViewAnimationExtras()`
 * 里的 `EXTRA_BOUNDS` 声明，由协议决定采屏幕坐标还是窗口坐标。
 */
internal enum class SharedViewCoordinateSpace { SCREEN, WINDOW }

/**
 * 书架 / 继续阅读 / 听书胶囊 / 书籍详情共用的封面锚点。
 *
 * Compose 没有独立子 View，无法直接把 `AndroidComposeView`（整屏）传给 SharedView Kit 的 View 源接口；
 * 这里同时持有布局坐标和 Coil 已解码的封面图像，既能给单 Activity 退路计算 [TransformOrigin]，
 * 也能在支持 SharedView Kit 的设备上走 Bitmap 源重载构造精确的跨 Activity 一镜到底动画，并在返回前实时重算落点。
 */
class CoverAnchor {
    var coordinates: LayoutCoordinates? = null
    var coverImage: Image? = null

    /** 可见窗口边界，用于计算单 Activity 缩放原点。 */
    fun boundsInWindow(): ComposeRect? = coordinates?.takeIf { it.isAttached }?.boundsInWindow()

    /**
     * 按 [space] 采集封面的完整几何边界与可见裁切边界。
     *
     * `positionInRoot/Window + size` 对应卡片真实大小；`boundsInRoot/Window` 对应被滚动视口或顶/底栏裁切后的
     * 可见区域。若完全滚出视口返回 null。
     */
    internal fun captureBounds(hostView: View, space: SharedViewCoordinateSpace): CapturedBounds? {
        val coords = coordinates?.takeIf { it.isAttached } ?: return null
        val fullCompose: ComposeRect
        val visibleCompose: ComposeRect
        val offsetX: Int
        val offsetY: Int
        when (space) {
            SharedViewCoordinateSpace.WINDOW -> {
                val pos = coords.positionInWindow()
                fullCompose = ComposeRect(pos.x, pos.y, pos.x + coords.size.width, pos.y + coords.size.height)
                visibleCompose = coords.boundsInWindow()
                offsetX = 0
                offsetY = 0
            }

            SharedViewCoordinateSpace.SCREEN -> {
                // positionInRoot / boundsInRoot 相对 AndroidComposeView 左上角，加上它自身在屏幕中的偏移即精确等价于 View.getLocationOnScreen。
                val loc = IntArray(2)
                hostView.getLocationOnScreen(loc)
                val pos = coords.positionInRoot()
                fullCompose = ComposeRect(pos.x, pos.y, pos.x + coords.size.width, pos.y + coords.size.height)
                visibleCompose = coords.boundsInRoot()
                offsetX = loc[0]
                offsetY = loc[1]
            }
        }
        val full = fullCompose.toAndroidRect(offsetX, offsetY)
        val visible = visibleCompose.toAndroidRect(offsetX, offsetY)
        if (full.width() <= 0 || full.height() <= 0) return null
        if (visible.width() <= 0 || visible.height() <= 0) return null
        return CapturedBounds(full = full, visible = visible)
    }
}

internal data class CapturedBounds(
    val full: Rect,
    val visible: Rect,
) {
    val isPartiallyClipped: Boolean get() = visible != full
}

/**
 * 打开阅读页的视觉起点。
 *
 * - 支持金标联盟 SharedView Kit 且 [anchor] 有效时：拉起独立 [ReaderActivity] 走系统级一镜到底；
 * - 其余设备 / 关闭动画 / 锚点缺失（外部文件、搜索结果等）时：退回单 Activity NavDisplay，
 *   使用 [origin] 保持既有的书封缩放、屏幕圆角与预测性返回体验。
 */
data class BookLaunchSource(
    val origin: TransformOrigin = TransformOrigin.Center,
    val anchor: CoverAnchor? = null,
    val title: String = "",
    val cornerRadiusPx: Float = 0f,
    val placeholderChars: Int = 14,
    val isRtl: Boolean = false,
) {
    companion object {
        val Center = BookLaunchSource()

        fun fromAnchor(
            anchor: CoverAnchor,
            windowSize: IntSize,
            title: String,
            cornerRadiusPx: Float,
            placeholderChars: Int = 14,
            isRtl: Boolean = false,
        ): BookLaunchSource = BookLaunchSource(
            origin = transformOriginOf(anchor.boundsInWindow(), windowSize),
            anchor = anchor,
            title = title,
            cornerRadiusPx = cornerRadiusPx.coerceAtLeast(0f),
            placeholderChars = placeholderChars,
            isRtl = isRtl,
        )
    }
}

internal fun transformOriginOf(bounds: ComposeRect?, window: IntSize): TransformOrigin {
    if (bounds == null || window.width <= 0 || window.height <= 0) return TransformOrigin.Center
    return TransformOrigin(
        (bounds.center.x / window.width).coerceIn(0f, 1f),
        (bounds.center.y / window.height).coerceIn(0f, 1f),
    )
}

/**
 * 金标联盟 SharedView Kit 跨 Activity 阅读器桥接器。
 *
 * 进程内单例：把发起页（[com.radium.inkwell.MainActivity]）与目标页（[ReaderActivity]）的
 * 会话状态、返回落点重算和书架顺序解冻时机串在一起，所有对 Kit 的调用均做异常隔离，
 * 避免厂商 ROM 差异阻断进书或退出阅读。
 */
internal object SharedViewReaderBridge {
    private const val MAX_THUMBNAIL_EDGE_PX = 360
    private const val DESTROY_RELEASE_FALLBACK_MS = 650L
    private const val OPEN_REENTRY_GUARD_MS = 400L

    private val sessionSeq = AtomicLong(0L)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mutableReaderOpen = MutableStateFlow(false)

    /** 是否有 SharedView Kit 承载的 [ReaderActivity] 正处于打开或返回动画中；供书架维持顺序冻结。 */
    val readerOpen: StateFlow<Boolean> = mutableReaderOpen.asStateFlow()

    @Volatile
    private var activeSession: ActiveSession? = null

    @Volatile
    private var lastLaunchUptimeMs: Long = 0L

    private class ActiveSession(
        val id: Long,
        val anchorRef: WeakReference<CoverAnchor>,
        val hostViewRef: WeakReference<View>,
        val launchWindowWidth: Int,
        val launchWindowHeight: Int,
        val surfaceArgb: Int,
        val cornerRadiusPx: Float,
        val space: SharedViewCoordinateSpace,
        val releaseTask: Runnable,
    )

    /** 运行时协议探测；按官方规范不按品牌/版本硬编码。 */
    fun isSupported(): Boolean = runCatching {
        ViewAnimationManager.isViewAnimationSupported() > 0
    }.getOrDefault(false)

    /**
     * 尝试通过 SharedView Kit 启动 [ReaderActivity]。
     *
     * 返回 true 表示已交由 [ReaderActivity] 处理；返回 false 表示当前设备不支持、参数不足或
     * 构造 `ActivityOptions` 失败，调用方应立刻回退到单 Activity 的 `NavDisplay`。
     */
    fun tryLaunchReader(
        activity: Activity,
        hostView: View,
        bookId: String,
        source: BookLaunchSource,
        surfaceArgb: Int,
        animate: Boolean,
    ): Boolean {
        if (!animate || !isSupported()) return false
        val anchor = source.anchor ?: return false
        val now = android.os.SystemClock.uptimeMillis()
        if (activeSession != null || now - lastLaunchUptimeMs < OPEN_REENTRY_GUARD_MS) {
            UsageLog.event("sharedview.open.ignored", "reason" to "session_active")
            return true
        }

        val extras = runCatching { ViewAnimationManager.getViewAnimationExtras() }.getOrNull()
        val space = parseBoundsCoordinateSpace(extras?.get(ViewAnimationExtras.EXTRA_BOUNDS))
        val captured = anchor.captureBounds(hostView, space) ?: return false
        val radiusPx = source.cornerRadiusPx.coerceAtLeast(0f)
        val thumbnail = buildCoverThumbnail(
            image = anchor.coverImage,
            title = source.title,
            placeholderChars = source.placeholderChars,
            targetWidth = captured.full.width(),
            targetHeight = captured.full.height(),
            isRtl = source.isRtl,
        ) ?: return false

        val configBundle = ViewAnimationConfig()
            .setColor(surfaceArgb)
            .setRadius(radiusPx)
            .toBundle()
        applySupportedStartExtras(configBundle, extras, captured)

        val sessionId = sessionSeq.incrementAndGet()
        val listener = object : ViewAnimationListener {
            override fun onAnimationStart(animMode: Int) {
                UsageLog.event("sharedview.anim", "event" to "start", "mode" to animMode)
            }

            override fun onAnimationEnd(animMode: Int) {
                UsageLog.event("sharedview.anim", "event" to "end", "mode" to animMode)
                if (animMode == ViewAnimationManager.ANIM_MODE_BACK) {
                    mainHandler.post { releaseSession(sessionId) }
                }
            }

            override fun onAnimationCancel(animMode: Int) {
                UsageLog.event("sharedview.anim", "event" to "cancel", "mode" to animMode)
                if (animMode == ViewAnimationManager.ANIM_MODE_BACK) {
                    mainHandler.post { releaseSession(sessionId) }
                }
            }
        }

        val options = runCatching {
            ViewAnimationManager.makeViewAnimationOptions(
                thumbnail,
                captured.full,
                radiusPx,
                configBundle,
                listener,
            )
        }.onFailure {
            UsageLog.event("sharedview.open.error", "error" to it.javaClass.simpleName)
        }.getOrNull() ?: return false

        val releaseTask = Runnable { releaseSession(sessionId) }
        activeSession = ActiveSession(
            id = sessionId,
            anchorRef = WeakReference(anchor),
            hostViewRef = WeakReference(hostView),
            launchWindowWidth = hostView.width,
            launchWindowHeight = hostView.height,
            surfaceArgb = surfaceArgb,
            cornerRadiusPx = radiusPx,
            space = space,
            releaseTask = releaseTask,
        )
        lastLaunchUptimeMs = now
        mutableReaderOpen.value = true

        val intent = ReaderActivity.createIntent(activity, bookId, sessionId)
        val started = runCatching {
            activity.startActivity(intent, options.toBundle())
            true
        }.onFailure {
            UsageLog.event("sharedview.start.error", "error" to it.javaClass.simpleName)
            releaseSession(sessionId)
        }.getOrDefault(false)

        if (started) {
            UsageLog.event("sharedview.open", "space" to space.name, "clipped" to captured.isPartiallyClipped)
        }
        return started
    }

    /**
     * 在 [ReaderActivity.finish] 之前刷新返回落点与退场兜底策略。
     *
     * 目标封面仍在原窗口且尺寸未变时回传最新 bounds；若窗口尺寸变化（旋屏 / 折叠屏切换）
     * 或源封面已滚出视口，则按设备声明的支持集合回退到 `EXPLODE_OUT` / `FADE_OUT` / `FOLLOW_SYSTEM`。
     */
    fun prepareReturn(readerActivity: Activity, sessionId: Long) {
        val session = activeSession?.takeIf { it.id == sessionId } ?: return
        runCatching {
            val extras = ViewAnimationManager.getViewAnimationExtras()
            val space = parseBoundsCoordinateSpace(extras?.get(ViewAnimationExtras.EXTRA_BOUNDS))
            val hostView = session.hostViewRef.get()
            val anchor = session.anchorRef.get()
            val windowStable = hostView != null &&
                hostView.isAttachedToWindow &&
                hostView.width == session.launchWindowWidth &&
                hostView.height == session.launchWindowHeight
            val updated = if (windowStable && anchor != null) {
                anchor.captureBounds(hostView, space)
            } else {
                null
            }

            val config = ViewAnimationConfig().setColor(session.surfaceArgb)
            val bundle: Bundle
            if (updated != null) {
                config.setRadius(session.cornerRadiusPx).setBounds(updated.full)
                bundle = config.toBundle()
                if (updated.isPartiallyClipped && extras?.containsKey(ViewAnimationExtras.EXTRA_VISIBLE_RECT) == true) {
                    bundle.putParcelable(ViewAnimationExtras.EXTRA_VISIBLE_RECT, updated.visible)
                }
            } else {
                chooseFallbackBackAnimType(extras)?.let(config::setBackAnimType)
                bundle = config.toBundle()
            }
            ViewAnimationManager.overrideViewAnimationTransition(readerActivity, bundle)
        }.onFailure {
            UsageLog.event("sharedview.return.error", "error" to it.javaClass.simpleName)
        }
    }

    /**
     * [ReaderActivity] 销毁时的兜底释放：正常路径由 `onAnimationEnd(ANIM_MODE_BACK)` 解冻书架，
     * 但若 ROM 未回调或 Activity 被强制销毁，这里延迟兜底，避免书架顺序永久冻住。
     */
    fun onReaderDestroyed(sessionId: Long) {
        val session = activeSession?.takeIf { it.id == sessionId } ?: return
        mainHandler.removeCallbacks(session.releaseTask)
        mainHandler.postDelayed(session.releaseTask, DESTROY_RELEASE_FALLBACK_MS)
    }

    /** 紧急复位当前未完成的 Kit 动画（例如应用切回根任务前）。 */
    fun cancelActiveAnimation() {
        try {
            ViewAnimationManager.cancelCurrentViewAnimation()
        } catch (_: Throwable) {
            // ROM 侧异常忽略，避免影响任务切换
        }
    }

    private fun releaseSession(sessionId: Long) {
        val current = activeSession ?: return
        if (current.id != sessionId) return
        mainHandler.removeCallbacks(current.releaseTask)
        activeSession = null
        mutableReaderOpen.value = false
    }

    private fun applySupportedStartExtras(
        bundle: Bundle,
        extras: Map<String, String>?,
        captured: CapturedBounds,
    ) {
        if (extras.isNullOrEmpty()) return
        chooseExceptionFallbackAnimType(extras)?.let { fallback ->
            bundle.putInt(ViewAnimationExtras.EXTRA_FALLBACK_ANIM_TYPE, fallback)
        }
        if (captured.isPartiallyClipped && extras.containsKey(ViewAnimationExtras.EXTRA_VISIBLE_RECT)) {
            bundle.putParcelable(ViewAnimationExtras.EXTRA_VISIBLE_RECT, captured.visible)
        }
    }

    /**
     * 同步生成传给 SharedView Kit 的软件 `ARGB_8888` 缩略图。
     *
     * 为什么一定要重绘到受控尺寸的软件位图：
     * 1. Coil 解码结果可能是 `HARDWARE` 位图，经 `ActivityOptions` 跨进程传递或部分 ROM 读取像素时会失效；
     * 2. 原图分辨率高时会触发 Binder IPC 大小上限（1MB），把长边压到 [MAX_THUMBNAIL_EDGE_PX] 兼顾清晰度与安全；
     * 3. 避免把 Coil 内存缓存共享的 Bitmap 直接交给系统框架（防止缓存驱逐后 recycle 冲突）。
     */
    private fun buildCoverThumbnail(
        image: Image?,
        title: String,
        placeholderChars: Int,
        targetWidth: Int,
        targetHeight: Int,
        isRtl: Boolean,
    ): Bitmap? {
        val (outW, outH) = computeThumbnailSize(targetWidth, targetHeight, MAX_THUMBNAIL_EDGE_PX)
        if (outW <= 0 || outH <= 0) return null

        val decoded = image?.let {
            runCatching { it.toBitmap() }.getOrNull()
        }?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }

        if (decoded != null) {
            return renderCenterCropSoftwareBitmap(decoded, outW, outH)
        }
        return renderDefaultCoverBitmap(title, placeholderChars, outW, outH, isRtl)
    }

    private fun renderCenterCropSoftwareBitmap(source: Bitmap, outW: Int, outH: Int): Bitmap? {
        val swSource = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && source.config == Bitmap.Config.HARDWARE) {
            source.copy(Bitmap.Config.ARGB_8888, false) ?: return null
        } else {
            source
        }
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = max(outW.toFloat() / swSource.width, outH.toFloat() / swSource.height)
        val dx = (outW - swSource.width * scale) * 0.5f
        val dy = (outH - swSource.height * scale) * 0.5f
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(dx, dy)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(swSource, matrix, paint)
        if (swSource !== source) swSource.recycle()
        return out
    }

    private fun renderDefaultCoverBitmap(
        title: String,
        maxChars: Int,
        outW: Int,
        outH: Int,
        isRtl: Boolean,
    ): Bitmap {
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val baseColor = COVER_PALETTE[colorIndex(title)].toArgb()
        canvas.drawColor(baseColor)

        val spineWidth = outW * DEFAULT_COVER_SPINE_FRACTION
        val spinePaint = Paint().apply { color = 0x29000000 }
        if (isRtl) {
            canvas.drawRect(outW - spineWidth, 0f, outW.toFloat(), outH.toFloat(), spinePaint)
        } else {
            canvas.drawRect(0f, 0f, spineWidth, outH.toFloat(), spinePaint)
        }

        val label = defaultCoverLabel(title, maxChars)
        if (label.isNotEmpty()) {
            val contentWidth = (outW - spineWidth - outW * 0.12f).roundToInt().coerceAtLeast(1)
            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COVER_TITLE_INK.toArgb()
                textSize = (min(outW, outH) * 0.14f).coerceIn(14f, 44f)
                isFakeBoldText = true
            }
            val layout = StaticLayout.Builder.obtain(label, 0, label.length, textPaint, contentWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(3)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            val contentStart = if (isRtl) outW * 0.06f else spineWidth + outW * 0.06f
            val dy = ((outH - layout.height) * 0.5f).coerceAtLeast(0f)
            canvas.save()
            canvas.translate(contentStart, dy)
            layout.draw(canvas)
            canvas.restore()
        }
        return out
    }

    private const val DEFAULT_COVER_SPINE_FRACTION = 0.07f
}

private fun ComposeRect.toAndroidRect(offsetX: Int, offsetY: Int): Rect = Rect(
    left.roundToInt() + offsetX,
    top.roundToInt() + offsetY,
    right.roundToInt() + offsetX,
    bottom.roundToInt() + offsetY,
)

/**
 * 解析 `EXTRA_BOUNDS` 元数据声明的坐标系（严格对齐金标联盟 SharedView Kit 协议）。
 *
 * 格式形如 `rect|WINDOW|desc`、`rect|SCREEN|desc`、`rect|desc`、`rect` 或 `null`；
 * 第二段 token 为 `SCREEN` / `WINDOW` 时优先消费，否则仅在老格式描述含 `WINDOW` 时回落为窗口坐标。
 */
internal fun parseBoundsCoordinateSpace(boundsMeta: String?): SharedViewCoordinateSpace {
    if (boundsMeta.isNullOrBlank()) return SharedViewCoordinateSpace.SCREEN
    val parts = boundsMeta.split("|")
    if (parts.size >= 2) {
        when (parts[1].trim().uppercase(Locale.ROOT)) {
            "WINDOW" -> return SharedViewCoordinateSpace.WINDOW
            "SCREEN" -> return SharedViewCoordinateSpace.SCREEN
        }
    }
    return if (boundsMeta.uppercase(Locale.ROOT).contains("WINDOW")) {
        SharedViewCoordinateSpace.WINDOW
    } else {
        SharedViewCoordinateSpace.SCREEN
    }
}

/**
 * 解析 `EXTRA_BACK_ANIM_TYPE` / `EXTRA_FALLBACK_ANIM_TYPE` 元数据中的机器可读支持集合。
 *
 * - 返回 null：参数未声明，或元数据仅有 `int`（可写但精确支持集合未知）；
 * - 返回非空集合：第二段明确列出的 `VIEW_ANIM_*` 整型值。
 */
internal fun parseSupportedAnimTypes(meta: String?): Set<Int>? {
    if (meta.isNullOrBlank()) return null
    val parts = meta.split("|")
    if (parts.size < 2) return null
    val tokens = parts[1].split(",").map { it.trim().uppercase(Locale.ROOT) }.filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return null
    val resolved = LinkedHashSet<Int>()
    for (token in tokens) {
        val value = ANIM_TYPE_TOKENS[token] ?: return null
        resolved += value
    }
    return resolved.takeIf { it.isNotEmpty() }
}

/**
 * 目标封面丢失或窗口尺寸变化时，挑选设备支持的返回动画兜底类型。
 *
 * 按协议：未返回 `EXTRA_BACK_ANIM_TYPE` 时不显式写入，交由设备默认策略处理。
 */
internal fun chooseFallbackBackAnimType(extras: Map<String, String>?): Int? {
    val meta = extras?.get(ViewAnimationExtras.EXTRA_BACK_ANIM_TYPE) ?: return null
    val supported = parseSupportedAnimTypes(meta)
        ?: return ViewAnimationType.VIEW_ANIM_EXPLODE_OUT
    return FALLBACK_PRIORITY.firstOrNull { it in supported }
}

/**
 * 启动动画时挑选设备支持的 `EXTRA_FALLBACK_ANIM_TYPE`（截图丢失/目标异常兜底）。
 */
internal fun chooseExceptionFallbackAnimType(extras: Map<String, String>?): Int? {
    val meta = extras?.get(ViewAnimationExtras.EXTRA_FALLBACK_ANIM_TYPE) ?: return null
    val supported = parseSupportedAnimTypes(meta)
        ?: return ViewAnimationType.VIEW_ANIM_EXPLODE_OUT
    return FALLBACK_PRIORITY.firstOrNull { it in supported }
}

/**
 * 按目标封面宽高比计算缩略图尺寸，长边不超过 [maxEdgePx]（远离 Binder 1MB 上限）。
 */
internal fun computeThumbnailSize(targetWidth: Int, targetHeight: Int, maxEdgePx: Int): Pair<Int, Int> {
    if (targetWidth <= 0 || targetHeight <= 0 || maxEdgePx <= 0) return 0 to 0
    val longest = max(targetWidth, targetHeight)
    if (longest <= maxEdgePx) return targetWidth to targetHeight
    val scale = maxEdgePx.toFloat() / longest.toFloat()
    val w = (targetWidth * scale).roundToInt().coerceAtLeast(1)
    val h = (targetHeight * scale).roundToInt().coerceAtLeast(1)
    return w to h
}

private val ANIM_TYPE_TOKENS = mapOf(
    "VIEW_ANIM_DEFAULT" to ViewAnimationType.VIEW_ANIM_DEFAULT,
    "VIEW_ANIM_NONE" to ViewAnimationType.VIEW_ANIM_NONE,
    "VIEW_ANIM_FOLLOW_SYSTEM" to ViewAnimationType.VIEW_ANIM_FOLLOW_SYSTEM,
    "VIEW_ANIM_FADE_OUT" to ViewAnimationType.VIEW_ANIM_FADE_OUT,
    "VIEW_ANIM_EXPLODE_OUT" to ViewAnimationType.VIEW_ANIM_EXPLODE_OUT,
)

private val FALLBACK_PRIORITY = listOf(
    ViewAnimationType.VIEW_ANIM_EXPLODE_OUT,
    ViewAnimationType.VIEW_ANIM_FADE_OUT,
    ViewAnimationType.VIEW_ANIM_FOLLOW_SYSTEM,
)
