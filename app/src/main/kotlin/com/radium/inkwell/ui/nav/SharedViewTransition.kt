package com.radium.inkwell.ui.nav

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.boundsInWindow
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
import com.radium.inkwell.ui.reader.EpubTocTarget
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

/** SharedView 模糊是 ROM 可选能力，只在协议元数据明确声明时请求。 */
internal fun supportsSharedViewBlur(extras: Map<String, String>?): Boolean =
    extras?.containsKey(ViewAnimationExtras.EXTRA_BLUR) == true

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
    internal var key: CoverKey? = null
    internal var motion: CoverMotion? = null
    internal val inFlight: Boolean get() = motion?.active?.includes(key) == true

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
                // 两角都经 localToWindow 映射：点击瞬间若卡片仍处 sinkOnPress 微缩态，宽高与左上角同步反映真实视觉框。
                val tl = coords.localToWindow(Offset.Zero)
                val br = coords.localToWindow(Offset(coords.size.width.toFloat(), coords.size.height.toFloat()))
                fullCompose = ComposeRect(min(tl.x, br.x), min(tl.y, br.y), max(tl.x, br.x), max(tl.y, br.y))
                visibleCompose = coords.boundsInWindow()
                offsetX = 0
                offsetY = 0
            }

            SharedViewCoordinateSpace.SCREEN -> {
                // localToRoot 相对 AndroidComposeView 左上角，加上它自身在屏幕中的偏移即精确等价于 View.getLocationOnScreen。
                val loc = IntArray(2)
                hostView.getLocationOnScreen(loc)
                val tl = coords.localToRoot(Offset.Zero)
                val br = coords.localToRoot(Offset(coords.size.width.toFloat(), coords.size.height.toFloat()))
                fullCompose = ComposeRect(min(tl.x, br.x), min(tl.y, br.y), max(tl.x, br.x), max(tl.y, br.y))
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
 * - 其余设备使用单 Activity 的 [CoverMotion]，封面不可见时才退回 [origin] 缩放。
 */
data class BookLaunchSource(
    val origin: TransformOrigin = TransformOrigin.Center,
    val anchor: CoverAnchor? = null,
    val title: String = "",
    val cornerRadiusPx: Float = 0f,
    val placeholderChars: Int = 14,
    val isRtl: Boolean = false,
    /** 发起页顶部/底部悬浮栏（如毛玻璃顶栏、底部导航或悬浮条）的遮挡像素，换算为 EXTRA_COVER_RATIO。 */
    val topCoverPx: Float = 0f,
    val bottomCoverPx: Float = 0f,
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
            topCoverPx: Float = 0f,
            bottomCoverPx: Float = 0f,
        ): BookLaunchSource = BookLaunchSource(
            origin = transformOriginOf(anchor.boundsInWindow(), windowSize),
            anchor = anchor,
            title = title,
            cornerRadiusPx = cornerRadiusPx.coerceAtLeast(0f),
            placeholderChars = placeholderChars,
            isRtl = isRtl,
            topCoverPx = topCoverPx.coerceAtLeast(0f),
            bottomCoverPx = bottomCoverPx.coerceAtLeast(0f),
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
    private const val MAX_PROXY_EDGE_PX = 720
    private const val DESTROY_RELEASE_FALLBACK_MS = 650L
    private const val OPEN_REENTRY_GUARD_MS = 400L

    private val sessionSeq = AtomicLong(0L)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mutableReaderOpen = MutableStateFlow(false)
    private val mutableHiddenAnchor = MutableStateFlow<CoverAnchor?>(null)

    /** 是否有 SharedView Kit 承载的 [ReaderActivity] 正处于打开或返回动画中；供书架维持顺序冻结。 */
    val readerOpen: StateFlow<Boolean> = mutableReaderOpen.asStateFlow()

    /**
     * 当前正在由 SharedView Kit 接管动画的源封面锚点。
     *
     * Compose 节点没有独立的 Android View，进退场期间由 [SharedViewCoverProxy] 作为真实 View 承载 ROM 的
     * 同步显隐与帧提交；同时在 Compose 侧隐藏底层原封面（`alpha = 0f`），避免 ROM 隐藏代理 View 后底层原封面
     * 露出造成双影，动画结束时再于代理 View 下方先行显影、延迟两帧移除代理，实现开合全程零闪烁衔接。
     */
    val hiddenAnchor: StateFlow<CoverAnchor?> = mutableHiddenAnchor.asStateFlow()

    @Volatile
    private var activeSession: ActiveSession? = null

    @Volatile
    private var lastLaunchUptimeMs: Long = 0L

    private class ActiveSession(
        val id: Long,
        val anchorRef: WeakReference<CoverAnchor>,
        val hostViewRef: WeakReference<View>,
        val proxy: CoverProxyHandle?,
        val launchWindowWidth: Int,
        val launchWindowHeight: Int,
        val cornerRadiusPx: Float,
        val topCoverPx: Float,
        val bottomCoverPx: Float,
        val space: SharedViewCoordinateSpace,
        val releaseTask: Runnable,
    )

    private class CoverProxyHandle(
        val containerRef: WeakReference<FrameLayout>,
        val viewRef: WeakReference<RoundedCoverProxyView>,
    ) {
        fun detach() {
            val view = viewRef.get()
            view?.setImageDrawable(null)
            val container = containerRef.get() ?: return
            (container.parent as? ViewGroup)?.removeView(container)
        }
    }

    /** 运行时协议探测；按官方规范不按品牌/版本硬编码。 */
    fun isSupported(): Boolean = runCatching {
        ViewAnimationManager.isViewAnimationSupported() > 0
    }.getOrDefault(false)

    /**
     * 尝试通过 SharedView Kit 启动 [ReaderActivity]。
     *
     * 优先挂载轻量封面代理 View 走官方 View 源重载（`makeViewAnimationOptions(View, ...)` + `EXTRA_VIEW_VISIBLE=false`），
     * 让 ROM 在后台动画结束时按 Choreographer 同步显示源 View 再撤掉飞行图层，避免 Bitmap 源模式下的
     * `onFinish/no-view` 抢先撤层导致的落定闪黑；代理挂载失败时自动回退到 Bitmap 源重载，再失败则回退单 Activity。
     */
    fun tryLaunchReader(
        activity: Activity,
        hostView: View,
        bookId: String,
        source: BookLaunchSource,
        surfaceArgb: Int,
        animate: Boolean,
        startToc: EpubTocTarget? = null,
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
        val capturedWindow = anchor.captureBounds(hostView, SharedViewCoordinateSpace.WINDOW)
        val radiusPx = source.cornerRadiusPx.coerceAtLeast(0f)
        val maskColor = transparentMaskColor(surfaceArgb)

        val configBundle = ViewAnimationConfig()
            .setRadius(radiusPx)
            .setBounds(captured.full)
            .setColor(maskColor)
            .toBundle()
        val coverRatio = computeCoverRatio(hostView.height, source.topCoverPx, source.bottomCoverPx)
        applySupportedStartExtras(configBundle, extras, captured, coverRatio)

        val sessionId = sessionSeq.incrementAndGet()
        val listener = object : ViewAnimationListener {
            override fun onAnimationStart(animMode: Int) {
                UsageLog.event("sharedview.anim", "event" to "start", "mode" to animMode)
                if (animMode == ViewAnimationManager.ANIM_MODE_OPEN) {
                    runOnMain {
                        val current = activeSession?.takeIf { it.id == sessionId } ?: return@runOnMain
                        if (current.proxy == null) {
                            current.anchorRef.get()?.let { mutableHiddenAnchor.value = it }
                        }
                    }
                }
            }

            override fun onAnimationEnd(animMode: Int) {
                UsageLog.event("sharedview.anim", "event" to "end", "mode" to animMode)
                if (animMode == ViewAnimationManager.ANIM_MODE_BACK) {
                    runOnMain { releaseSession(sessionId, immediate = false) }
                }
            }

            override fun onAnimationCancel(animMode: Int) {
                UsageLog.event("sharedview.anim", "event" to "cancel", "mode" to animMode)
                if (animMode == ViewAnimationManager.ANIM_MODE_BACK) {
                    runOnMain { releaseSession(sessionId, immediate = false) }
                }
            }
        }

        val proxyBitmap = capturedWindow?.let {
            buildCoverThumbnail(
                image = anchor.coverImage,
                title = source.title,
                placeholderChars = source.placeholderChars,
                targetWidth = it.full.width(),
                targetHeight = it.full.height(),
                isRtl = source.isRtl,
                maxEdgePx = MAX_PROXY_EDGE_PX,
            )
        }
        val proxyHandle = if (capturedWindow != null && proxyBitmap != null) {
            attachCoverProxy(
                activity = activity,
                bitmap = proxyBitmap,
                windowRect = capturedWindow.full,
                radiusPx = radiusPx,
                topCoverPx = source.topCoverPx,
                bottomCoverPx = source.bottomCoverPx,
            )
        } else {
            null
        }

        val options = if (proxyHandle != null) {
            val viewBundle = Bundle(configBundle).apply {
                // 通知 ROM 在动画期间隐藏源代理 View 并在收尾前同步恢复可见（如 HyperOS 的 onFinish/animated），
                // 避免落定撤层与 Compose 重绘脱节产生黑洞闪屏。
                if (extras?.containsKey(ViewAnimationExtras.EXTRA_VIEW_VISIBLE) == true) {
                    putBoolean(ViewAnimationExtras.EXTRA_VIEW_VISIBLE, false)
                }
            }
            val proxyView = proxyHandle.viewRef.get()
            if (proxyView != null) {
                runCatching {
                    ViewAnimationManager.makeViewAnimationOptions(proxyView, viewBundle, listener)
                }.onFailure {
                    UsageLog.event("sharedview.open.error", "error" to it.javaClass.simpleName)
                }.getOrNull()
            } else {
                null
            }
        } else {
            null
        } ?: run {
            proxyHandle?.detach()
            val ipcThumbnail = buildCoverThumbnail(
                image = anchor.coverImage,
                title = source.title,
                placeholderChars = source.placeholderChars,
                targetWidth = captured.full.width(),
                targetHeight = captured.full.height(),
                isRtl = source.isRtl,
                maxEdgePx = MAX_THUMBNAIL_EDGE_PX,
            ) ?: return false
            runCatching {
                ViewAnimationManager.makeViewAnimationOptions(
                    ipcThumbnail,
                    captured.full,
                    radiusPx,
                    configBundle,
                    listener,
                )
            }.onFailure {
                UsageLog.event("sharedview.open.error", "error" to it.javaClass.simpleName)
            }.getOrNull()
        } ?: return false

        val activeProxy = proxyHandle?.takeIf { it.containerRef.get()?.parent != null }
        val releaseTask = Runnable { releaseSession(sessionId, immediate = true) }
        activeSession = ActiveSession(
            id = sessionId,
            anchorRef = WeakReference(anchor),
            hostViewRef = WeakReference(hostView),
            proxy = activeProxy,
            launchWindowWidth = hostView.width,
            launchWindowHeight = hostView.height,
            cornerRadiusPx = radiusPx,
            topCoverPx = source.topCoverPx,
            bottomCoverPx = source.bottomCoverPx,
            space = space,
            releaseTask = releaseTask,
        )
        lastLaunchUptimeMs = now
        mutableReaderOpen.value = true
        // View 代理已盖在原封面同一像素位置上，此时隐藏底层 Compose 封面不会出现开书前闪黑；
        // 若走 Bitmap 回退路径，则延迟到 onAnimationStart(ANIM_MODE_OPEN) 再隐藏，同样避免起手闪黑。
        if (activeProxy != null) {
            mutableHiddenAnchor.value = anchor
        }

        val intent = ReaderActivity.createIntent(activity, bookId, sessionId, startToc)
        val started = runCatching {
            activity.startActivity(intent, options.toBundle())
            true
        }.onFailure {
            UsageLog.event("sharedview.start.error", "error" to it.javaClass.simpleName)
            releaseSession(sessionId, immediate = true)
        }.getOrDefault(false)

        if (started) {
            val bookRef = UsageLog.reference(bookId)
            UsageLog.event("book.open", "book" to bookRef, "host" to "standalone")
            UsageLog.event(
                "sharedview.open",
                "book" to bookRef,
                "space" to space.name,
                "mode" to if (activeProxy != null) "view" else "bitmap",
                "clipped" to captured.isPartiallyClipped,
                "extras_count" to (extras?.size ?: 0),
            )
        }
        return started
    }

    /**
     * 在 [ReaderActivity.finish] 之前刷新返回落点与退场兜底策略。
     *
     * 目标封面仍在原窗口且尺寸未变时回传最新 bounds 与顶/底遮挡占比；若窗口尺寸变化（旋屏 / 折叠屏切换）、
     * 源封面已滚出视口，或在设备不支持 `EXTRA_COVER_RATIO` 时封面被顶/底栏遮挡，则显出原封面并按设备声明的
     * 支持集合回退到 `EXPLODE_OUT` / `FADE_OUT` / `FOLLOW_SYSTEM`。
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

            val supportsCoverRatio = extras?.containsKey(ViewAnimationExtras.EXTRA_COVER_RATIO) == true
            val coverRatio = if (hostView != null) {
                computeCoverRatio(hostView.height, session.topCoverPx, session.bottomCoverPx)
            } else {
                null
            }
            val occludedByBars = if (updated != null && hostView != null && anchor != null) {
                isOccludedByOverlayBars(
                    boundsInWindow = anchor.boundsInWindow(),
                    windowHeight = hostView.height,
                    topCoverPx = session.topCoverPx,
                    bottomCoverPx = session.bottomCoverPx,
                )
            } else {
                false
            }
            val config = ViewAnimationConfig()
            val bundle: Bundle
            if (updated != null && (!occludedByBars || supportsCoverRatio)) {
                val proxy = session.proxy
                if (proxy != null && hostView != null && anchor != null) {
                    anchor.captureBounds(hostView, SharedViewCoordinateSpace.WINDOW)?.let { winBounds ->
                        updateCoverProxyBounds(
                            handle = proxy,
                            windowRect = winBounds.full,
                            topCoverPx = session.topCoverPx,
                            bottomCoverPx = session.bottomCoverPx,
                        )
                    }
                }
                config.setRadius(session.cornerRadiusPx).setBounds(updated.full)
                bundle = config.toBundle()
                if (supportsCoverRatio && coverRatio != null) {
                    bundle.putFloatArray(ViewAnimationExtras.EXTRA_COVER_RATIO, coverRatio)
                }
                if (updated.isPartiallyClipped && extras?.containsKey(ViewAnimationExtras.EXTRA_VISIBLE_RECT) == true) {
                    bundle.putParcelable(ViewAnimationExtras.EXTRA_VISIBLE_RECT, updated.visible)
                }
            } else {
                // 不再落回封面时立即恢复原封面可见，避免书架上留出一格空白。
                session.proxy?.detach()
                mutableHiddenAnchor.value = null
                chooseFallbackBackAnimType(extras)?.let(config::setBackAnimType)
                bundle = config.toBundle()
            }
            // SharedView blur is a transition-level capability. Keep it independent from the
            // app's WindowBlur setting and request it only when this ROM advertises the key.
            applySupportedBlur(bundle, extras)
            ViewAnimationManager.overrideViewAnimationTransition(readerActivity, bundle)
        }.onFailure {
            session.proxy?.detach()
            mutableHiddenAnchor.value = null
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

    private fun releaseSession(sessionId: Long, immediate: Boolean) {
        val current = activeSession ?: return
        if (current.id != sessionId) return
        mainHandler.removeCallbacks(current.releaseTask)
        activeSession = null
        // 立刻恢复底层 Compose 封面可见（在 ROM 同步撤层前即可进入本帧绘制）。
        mutableHiddenAnchor.value = null
        val proxy = current.proxy
        if (proxy != null && !immediate) {
            // 等 2 个 Choreographer 帧，确保 ROM 已撤掉飞行图层且 Compose 已把原封面画到屏幕上，
            // 再摘掉代理 View 并解冻书架顺序，做到落定零闪烁、零多余停顿。
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback {
                    proxy.detach()
                    if (activeSession == null) {
                        mutableReaderOpen.value = false
                    }
                }
            }
        } else {
            proxy?.detach()
            mutableReaderOpen.value = false
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun attachCoverProxy(
        activity: Activity,
        bitmap: Bitmap,
        windowRect: Rect,
        radiusPx: Float,
        topCoverPx: Float,
        bottomCoverPx: Float,
    ): CoverProxyHandle? {
        val contentRoot = activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
        if (!contentRoot.isAttachedToWindow) return null
        val rootLoc = IntArray(2)
        contentRoot.getLocationInWindow(rootLoc)
        val clipTop = topCoverPx.roundToInt().coerceAtLeast(0)
        val clipBottom = bottomCoverPx.roundToInt().coerceAtLeast(0)
        val containerHeight = (contentRoot.height - clipTop - clipBottom).coerceAtLeast(0)
        val w = windowRect.width()
        val h = windowRect.height()
        if (w <= 0 || h <= 0 || contentRoot.width <= 0 || containerHeight <= 0) return null

        val relLeft = windowRect.left - rootLoc[0]
        val relTopInContainer = windowRect.top - rootLoc[1] - clipTop

        // 外层裁剪容器避开顶部/底部毛玻璃栏：半遮封面在进出交接的 1~2 帧内不会压到顶栏上方，
        // 同时内部 proxyView 自身仍保持完整未裁切的 3:4 尺寸与屏幕坐标，供 ROM 完整采集封面。
        val container = FrameLayout(activity).apply {
            clipChildren = true
            clipToPadding = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val imageView = RoundedCoverProxyView(activity, radiusPx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(bitmap)
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val childLp = FrameLayout.LayoutParams(w, h).apply {
            leftMargin = relLeft
            topMargin = relTopInContainer
        }
        container.addView(imageView, childLp)

        val containerLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT,
        ).apply {
            topMargin = clipTop
            bottomMargin = clipBottom
        }
        contentRoot.addView(container, containerLp)
        container.measure(
            View.MeasureSpec.makeMeasureSpec(contentRoot.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(containerHeight, View.MeasureSpec.EXACTLY),
        )
        container.layout(0, clipTop, contentRoot.width, clipTop + containerHeight)
        imageView.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        imageView.layout(relLeft, relTopInContainer, relLeft + w, relTopInContainer + h)
        return CoverProxyHandle(WeakReference(container), WeakReference(imageView))
    }

    private fun updateCoverProxyBounds(
        handle: CoverProxyHandle,
        windowRect: Rect,
        topCoverPx: Float,
        bottomCoverPx: Float,
    ) {
        val container = handle.containerRef.get() ?: return
        val proxy = handle.viewRef.get() ?: return
        val contentRoot = container.parent as? ViewGroup ?: return
        val rootLoc = IntArray(2)
        contentRoot.getLocationInWindow(rootLoc)
        val clipTop = topCoverPx.roundToInt().coerceAtLeast(0)
        val clipBottom = bottomCoverPx.roundToInt().coerceAtLeast(0)
        val containerHeight = (contentRoot.height - clipTop - clipBottom).coerceAtLeast(0)
        val w = windowRect.width()
        val h = windowRect.height()
        if (w <= 0 || h <= 0 || contentRoot.width <= 0 || containerHeight <= 0) return

        val relLeft = windowRect.left - rootLoc[0]
        val relTopInContainer = windowRect.top - rootLoc[1] - clipTop
        (container.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.topMargin = clipTop
            lp.bottomMargin = clipBottom
            container.layoutParams = lp
        }
        (proxy.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.width = w
            lp.height = h
            lp.leftMargin = relLeft
            lp.topMargin = relTopInContainer
            proxy.layoutParams = lp
        }
        container.measure(
            View.MeasureSpec.makeMeasureSpec(contentRoot.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(containerHeight, View.MeasureSpec.EXACTLY),
        )
        container.layout(0, clipTop, contentRoot.width, clipTop + containerHeight)
        proxy.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        proxy.layout(relLeft, relTopInContainer, relLeft + w, relTopInContainer + h)
    }

    // This is a programmatic animation proxy, never an XML/AppCompat widget.
    // Its only image operations are setImageBitmap/setImageDrawable and
    // CENTER_CROP, plus the custom canvas clip below. It has no tint or theme
    // resolution, so AppCompat's replacement behavior is not needed here.
    @SuppressLint("AppCompatCustomView")
    private class RoundedCoverProxyView(
        context: Context,
        private val radiusPx: Float,
    ) : ImageView(context) {
        private val clipPath = Path()
        private val clipRect = RectF()

        init {
            if (radiusPx > 0f) {
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
                    }
                }
                clipToOutline = true
            }
        }

        override fun onDraw(canvas: Canvas) {
            if (radiusPx > 0f && width > 0 && height > 0) {
                // ROM 采集源 View 快照时走软件 Canvas.draw，clipToOutline 不会生效；
                // 在 onDraw 内补一层圆角裁剪，保证缩回途中封面四角始终保持圆角。
                clipRect.set(0f, 0f, width.toFloat(), height.toFloat())
                clipPath.reset()
                clipPath.addRoundRect(clipRect, radiusPx, radiusPx, Path.Direction.CW)
                val save = canvas.save()
                canvas.clipPath(clipPath)
                super.onDraw(canvas)
                canvas.restoreToCount(save)
            } else {
                super.onDraw(canvas)
            }
        }
    }

    private fun applySupportedStartExtras(
        bundle: Bundle,
        extras: Map<String, String>?,
        captured: CapturedBounds,
        coverRatio: FloatArray?,
    ) {
        if (extras.isNullOrEmpty()) return
        applySupportedBlur(bundle, extras)
        chooseExceptionFallbackAnimType(extras)?.let { fallback ->
            bundle.putInt(ViewAnimationExtras.EXTRA_FALLBACK_ANIM_TYPE, fallback)
        }
        if (extras.containsKey(ViewAnimationExtras.EXTRA_EDGE_FILL_MODE)) {
            // 1 = 边缘像素填充：在声明支持该参数的 ROM 上平滑衔接长屏与 3:4 书封的下边缘。
            bundle.putInt(ViewAnimationExtras.EXTRA_EDGE_FILL_MODE, EDGE_FILL_PIXEL)
        }
        if (coverRatio != null && extras.containsKey(ViewAnimationExtras.EXTRA_COVER_RATIO)) {
            bundle.putFloatArray(ViewAnimationExtras.EXTRA_COVER_RATIO, coverRatio)
        }
        if (captured.isPartiallyClipped && extras.containsKey(ViewAnimationExtras.EXTRA_VISIBLE_RECT)) {
            bundle.putParcelable(ViewAnimationExtras.EXTRA_VISIBLE_RECT, captured.visible)
        }
    }

    private const val EDGE_FILL_PIXEL = 1

    /** Request protocol-level backdrop blur only on ROMs that expose the boolean capability. */
    internal fun applySupportedBlur(bundle: Bundle, extras: Map<String, String>?): Boolean {
        if (!supportsSharedViewBlur(extras)) return false
        bundle.putBoolean(ViewAnimationExtras.EXTRA_BLUR, true)
        return true
    }

    /**
     * 同步生成软件 `ARGB_8888` 封面位图。
     *
     * 为什么一定要重绘到受控尺寸的软件位图：
     * 1. Coil 解码结果可能是 `HARDWARE` 位图，在软件 `View.draw(Canvas)` 采样或跨进程 `ActivityOptions` 传递时会失效；
     * 2. Bitmap 回退路径经 Binder IPC 受 1MB 上限约束（压到 [MAX_THUMBNAIL_EDGE_PX]），View 代理路径在进程内绘制可保留
     *    更高清晰度（[MAX_PROXY_EDGE_PX]），与原书封像素一致；
     * 3. 避免直接持有 Coil 内存缓存的 Bitmap（防止缓存驱逐后 recycle 冲突）。
     */
    internal fun buildCoverThumbnail(
        image: Image?,
        title: String,
        placeholderChars: Int,
        targetWidth: Int,
        targetHeight: Int,
        isRtl: Boolean,
        maxEdgePx: Int = MAX_THUMBNAIL_EDGE_PX,
    ): Bitmap? {
        val (outW, outH) = computeThumbnailSize(targetWidth, targetHeight, maxEdgePx)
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
        val swSource = if (source.config == Bitmap.Config.HARDWARE) {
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

/**
 * 生成传给 `ViewAnimationConfig.setColor` 的几乎全透明掩膜填充色（alpha = 1/255，RGB 沿用当前页面底色）。
 *
 * 为什么不能传 0 或不透明色：
 * - 传 0（或留空）时，HyperOS 等 ROM 会自动从封面取主色填成不透明 `mViewColor`，在长屏（~9:20）缩回
 *   3:4 书封的过程中，封面下方会一直拖着一大块纯色矩形压住书名和下一排书；
 * - 传 alpha = 1 的非零 ARGB，遵守 alpha 的 ROM 会把多余区域渲染为透明，只保留 3:4 封面平滑缩放；
 *   即使个别 ROM 忽略 alpha（强行转不透明），RGB 也会落回当前日/夜主题的页面底色，不至于闪黑。
 */
internal fun transparentMaskColor(surfaceArgb: Int): Int =
    (surfaceArgb and 0x00FFFFFF) or 0x01000000

/**
 * 按窗口高度换算顶部/底部遮挡占比，供 `EXTRA_COVER_RATIO`（`float[2]`）裁切半遮封面动画。
 */
internal fun computeCoverRatio(windowHeight: Int, topCoverPx: Float, bottomCoverPx: Float): FloatArray? {
    if (windowHeight <= 0) return null
    val top = (topCoverPx / windowHeight).coerceIn(0f, 0.5f)
    val bottom = (bottomCoverPx / windowHeight).coerceIn(0f, 0.5f)
    if (top <= 0f && bottom <= 0f) return null
    return floatArrayOf(top, bottom)
}

/**
 * 封面是否被顶部毛玻璃栏或底部栏/手势条遮挡（且超出可见区）。
 * 当设备未声明支持 `EXTRA_COVER_RATIO` 时，避免返回动画直接压在顶栏上方穿帮。
 */
internal fun isOccludedByOverlayBars(
    boundsInWindow: ComposeRect?,
    windowHeight: Int,
    topCoverPx: Float,
    bottomCoverPx: Float,
): Boolean {
    if (boundsInWindow == null || windowHeight <= 0) return false
    val clippedTop = topCoverPx > 0f && boundsInWindow.top < topCoverPx - BAR_OCCLUSION_TOLERANCE_PX
    val clippedBottom = bottomCoverPx > 0f && boundsInWindow.bottom > windowHeight - bottomCoverPx + BAR_OCCLUSION_TOLERANCE_PX
    return clippedTop || clippedBottom
}

private const val BAR_OCCLUSION_TOLERANCE_PX = 4f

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
