package com.radium.inkwell.ui.components

import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassStyles
import top.yukonga.miuix.kmp.material.ShaderBrushCache
import top.yukonga.miuix.kmp.material.drawGlassEdge
import top.yukonga.miuix.kmp.material.drawGlassRim
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 顶栏毛玻璃取样的内容层：[AppScaffold] 把页面内容录进这里，[AppTopBar] / [AppToolbar] 读它画毛玻璃。
 * null = 不模糊（不在 AppScaffold 里，或在被录制的内容里面 —— 自己糊自己会递归）。
 * 延迟启用时只通知实际取样的栏，避免在侧滑途中让整页内容随之重组。
 */
internal val LocalBarBackdrop = compositionLocalOf<LayerBackdrop?> { null }

/** 只在可取样的顶栏等待转场时为真。实色、WebView 和没有背景源的浮层都不走此路径。 */
internal val LocalBarBlurDeferred = compositionLocalOf { false }

/** 当前 [AppScaffold] 是否已通过 `imeViewport()` 自行避让软键盘，供 [AppSnackbarHost] 避免重复加 IME 留白。 */
internal val LocalScaffoldAvoidsIme = compositionLocalOf { false }

/**
 * 当前导航页面是否已结束进场转场并稳定停留在前台（由 [rememberPageSlideDecorator] 提供）。
 * 120Hz 下单帧预算仅 8.33ms，延迟顶栏模糊、封面取色动画与退场页陀螺仪高光都以它为准，避免在 350ms 滑入窗口内叠加重绘。
 */
internal val LocalPageSettled = compositionLocalOf { true }

@ChecksSdkIntAtLeast(api = Build.VERSION_CODES.TIRAMISU)
internal fun supportsGlassEffects(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

/**
 * 只在初次进入且列表位于起点时延迟录制。返回已滚动的页面时，首帧就有内容位于栏下。
 * 只读恢复出的初始位置，避免日常滚动让取样层反复销毁重建。
 */
@Composable
internal fun rememberBarBlurDeferral(scroll: ScrollState): Boolean =
    remember(scroll) { scroll.value == 0 }

@Composable
internal fun rememberBarBlurDeferral(list: LazyListState): Boolean =
    remember(list) { list.atBarStart }

internal val LazyListState.atBarStart: Boolean
    get() = firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0

/** 仅用于背景铺到状态栏下的详情与关于页。等待实时取样期间直接露出头图，不让滚动文字透到栏下。 */
@Composable
internal fun headerBarColor(surface: Color, blurTint: Color = surface, atTop: () -> Boolean): Color = when {
    barBlurActive() -> blurTint
    LocalBarBlurDeferred.current && atTop() -> Color.Transparent
    else -> surface
}

@Composable
private fun rememberDeferredBarBlur(): Boolean {
    val settled = LocalPageSettled.current
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(settled) {
        if (!ready && settled) {
            // 等导航滑入真正落定后再留 1 帧开始录制毛玻璃图层，避免在 120Hz 第 2 帧（16.7ms）就拉起 3 路实时模糊。
            withFrameNanos { }
            ready = true
        }
    }
    return ready
}

@Composable
internal fun rememberGlassBackdrop(backgroundColor: Color = Color.Unspecified): LayerBackdrop? =
    if (LocalPopupStyle.current.usesGlass && supportsGlassEffects()) rememberLayerBackdrop(backgroundColor = backgroundColor) else null

internal fun Modifier.recordGlassBackdrop(backdrop: LayerBackdrop?): Modifier =
    if (backdrop != null) layerBackdrop(backdrop) else this

/**
 * 普通导航页面的骨架，统一提供 HyperOS 的顶栏毛玻璃。阅读设置实时预览使用阅读页的同窗口宿主。
 *
 * Miuix `Scaffold` 本来就把内容铺满整屏、顶栏叠在上面（[padding] 只是告诉内容「上面被顶栏盖住多少」）。
 * 这里把内容录进一个 [LayerBackdrop]（miuix-blur），顶栏改成透明 + 对这层取样做模糊 ——
 * 内容滚到顶栏下面时透出来一片糊开的颜色，就是 HyperOS 设置页那种玻璃顶栏。
 *
 * **前提是内容真的滚到顶栏下面**：顶栏高度要垫在**滚动内容的开头**（Lazy 列表进 `contentPadding.top`，
 * 滚动 Column 加在 `verticalScroll` 之后），外层只让开两侧（[horizontalOnly]）。
 * 外层照旧 `padding(padding)` 整块往下推的话，顶栏下面永远只有页面底色，模糊等于没做。
 * 不滚动的居中态（加载、空态、错误态）照旧整块 `padding(padding)`。
 *
 * 模糊要 RuntimeShader（API 33），Android 11 和 12 通过空背景层走实色顶栏。
 *
 * @param blurBars false 时退回实色顶栏：内容里有 WebView 这类不在 Compose 里画的东西时关掉 ——
 *   录不进图层，顶栏下面会是一片空白
 * @param deferBarBlur 先画页面，再启用顶栏取样。延迟状态在骨架内读取，不触发外层页面重组。
 * @param avoidIme 页面带输入框时用实际遮挡量缩小整个 Scaffold，列表、浮动按钮和提示一起让开键盘。
 * @param floatingToolbar 底部居中的悬浮工具条（多选态的 [BatchActionBar]）。Miuix Scaffold **不**把它算进
 *   给内容的 padding，列表末尾要自己再垫它的高度（见 [BatchActionBar]）
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppScaffold(
    modifier: Modifier = Modifier,
    topBar: @Composable () -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    floatingToolbar: @Composable () -> Unit = {},
    containerColor: Color = MiuixTheme.colorScheme.surface,
    blurBars: Boolean = true,
    avoidIme: Boolean = false,
    deferBarBlur: Boolean = false,
    maxContentWidth: Dp = Dimens.contentMaxWidth,
    content: @Composable (PaddingValues) -> Unit,
) {
    // 录下来的内容自己不带底色（页面底是 Scaffold 画的，不在这一层里）：透明处先垫页面底，
    // 否则模糊时四周会渗进黑边（miuix-blur 文档点名的坑）。实色卡片模式下不录制图层，彻底省去实时模糊开销。
    val popupStyle = LocalPopupStyle.current
    val canBlur = blurBars && popupStyle.usesGlass && supportsGlassEffects()
    val deferred = canBlur && deferBarBlur && !rememberDeferredBarBlur()
    val backdrop = if (canBlur && !deferred) rememberGlassBackdrop(containerColor) else null
    val overlayRegistry = LocalOverlayBackdropRegistry.current
    DisposableEffect(overlayRegistry, backdrop, containerColor) {
        if (overlayRegistry != null) {
            overlayRegistry.backdrop = backdrop
            overlayRegistry.pageColor = containerColor
        }
        onDispose {
            if (overlayRegistry != null && overlayRegistry.backdrop === backdrop) {
                overlayRegistry.backdrop = null
            }
        }
    }
    val systemBars = WindowInsets.systemBars
    val navigation = WindowInsets.navigationBarsIgnoringVisibility
    val ime = WindowInsets.ime
    // Android 17 上软键盘收尾时 navigationBars 可见性会短暂归零，且 onEnd 在布局阶段派发；
    // avoidIme 页面改用布局期同步求值的 imeAwareContentInsets，与 imeViewport() 读取同一帧快照，
    // 消除组合期 keyboardOpen 滞后 1 帧导致的提示胶囊瞬时掉到手势条再弹回。
    val contentInsets = remember(avoidIme, systemBars, navigation, ime) {
        if (avoidIme) {
            imeAwareContentInsets(systemBars, navigation, ime)
        } else {
            systemBars.union(navigation)
        }
    }
    CompositionLocalProvider(
        LocalBarBackdrop provides backdrop,
        LocalOverlayBackdrop provides backdrop,
        LocalOverlayPageColor provides containerColor,
        LocalScaffoldAvoidsIme provides avoidIme,
    ) {
        Scaffold(
            modifier = if (avoidIme) modifier.fillMaxSize().imeViewport() else modifier,
            topBar = { CompositionLocalProvider(LocalBarBlurDeferred provides deferred, content = topBar) },
            floatingActionButton = floatingActionButton,
            snackbarHost = snackbarHost,
            floatingToolbar = floatingToolbar,
            containerColor = containerColor,
            contentWindowInsets = contentInsets,
        ) { padding ->
            CompositionLocalProvider(LocalBarBackdrop provides null) {
                Box(
                    Modifier.fillMaxSize().recordGlassBackdrop(backdrop),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    if (maxContentWidth != Dp.Unspecified) {
                        Box(Modifier.widthIn(max = maxContentWidth).fillMaxSize()) {
                            content(padding)
                        }
                    } else {
                        content(padding)
                    }
                }
            }
            if (popupStyle.isSoftGlass && backdrop != null) {
                SoftGlassShaderWarmup(containerColor)
            }
        }
    }
}

/** 进程级 AGSL 柔光边光着色器是否已完成预热；仅在首个稳态页空闲帧执行一次 1dp 离屏绘制以消除首次弹层冷编译尖峰。 */
private var softGlassShadersWarmed = false

@Composable
private fun SoftGlassShaderWarmup(surface: Color) {
    if (softGlassShadersWarmed || !isRenderEffectSupported()) return
    val settled = LocalPageSettled.current
    var trigger by remember { mutableStateOf(false) }
    LaunchedEffect(settled) {
        if (settled && !softGlassShadersWarmed) {
            withFrameNanos { }
            withFrameNanos { }
            trigger = true
            withFrameNanos { }
            softGlassShadersWarmed = true
            trigger = false
        }
    }
    if (trigger) {
        val rimCache = remember { ShaderBrushCache() }
        val edgeCache = remember { ShaderBrushCache() }
        val shape = remember { GlassShape(1.dp) }
        Box(
            Modifier
                .size(2.dp)
                .alpha(0.01f)
                .drawBehind {
                    drawGlassRim(shape, GlassStyles.CommonSmallRegular, surface, 1f, rimCache)
                    drawGlassEdge(shape, GlassEdgeStrokes.SmallLight, GlassStyles.CommonSmallRegular, surface, 1f, edgeCache)
                },
        )
    }
}

/**
 * 栏的毛玻璃：对 [LocalBarBackdrop] 取样的**渐进**模糊 —— 状态栏那头糊得最重，往下越来越清，到栏底边糊和叠色
 * 一起淡到零，内容是从栏底下一点点化进去的，没有一道「栏的下边」。参数照 Miuix 示例 App 设置里的
 * 「Progressive」顶栏（`BlurredBar`）：渐变铺满整条栏、曲线 2.2（前大半截几乎满强度，到下面才快速变清），
 * 叠一层三成的栏底色；半径取示例模糊页 Progressive Blur 那一档的 20。
 * 不在 [AppScaffold] 里时原样返回 —— 调用方此时该给栏实色底。
 * [tint] 自带的透明度会乘进去：关于页停在顶部时传透明色，栏就只糊不叠色，彩色头部从栏底下透上来。
 *
 * 从前是「满强度 + 八成底色，只在最底下 16dp 里淡出」：八成底色基本就是一条实色栏，16dp 的淡出在手机上看不出来，
 * 被指出「渐变没有实现」。渐变按比例铺满整条，大标题栏折叠时跟着高度一起伸缩，不用量高度。
 * 标题那一行落在渐变的后半截，背后的内容只糊了一半 —— 这正是 HyperOS 的样子。放进 bottomContent 的东西落在
 * 最清的那一头：chip、搜索框自己有底色，不靠栏托字；纯文字的那几条（搜索页的结果数）列表滚上来时背后几乎是原样。
 */
@Composable
internal fun Modifier.barBlur(tint: Color): Modifier {
    val popupStyle = LocalPopupStyle.current
    if (!popupStyle.usesGlass) return this
    val backdrop = LocalBarBackdrop.current ?: return this
    val material = glassMaterial(popupStyle.isSoftGlass)
    val tintAlpha = material.barTintAlpha
    val blurRadius = material.barBlur
    val gradient = if (material.soft) BAR_SOFT_GRADIENT else BAR_GRADIENT
    val colors = BlurDefaults.blurColors(blendColors = listOf(BlendColorEntry(color = tint.copy(alpha = tint.alpha * tintAlpha))))
    return progressiveTextureBlur(
        backdrop = backdrop,
        shape = RectangleShape,
        blurRadius = blurRadius,
        gradient = gradient,
        colors = colors,
    )
}

/** 当前栏是否走毛玻璃（是的话栏自己的底色要给透明） */
@Composable
@ReadOnlyComposable
internal fun barBlurActive(): Boolean = LocalBarBackdrop.current != null && LocalPopupStyle.current.usesGlass

private val BAR_GRADIENT = ProgressiveBlur.Top.copy(curve = 2.2f)

// 柔光玻璃档：更轻的渐进模糊与更薄的叠色，状态栏下缘过渡更通透
private val BAR_SOFT_GRADIENT = ProgressiveBlur.Top.copy(curve = 2.0f)

/**
 * 页面主滚动区的 HyperOS 手感：拉到头的弹性回弹 + 甩到头轻震一下。挂在 `LazyColumn` / `verticalScroll` 的
 * Column 上，**同时**给那个滚动组件传 `overscrollEffect = null`。
 *
 * `MiuixTheme` 已经给所有滚动组件装了同一套回弹（MiuixOverscrollFactory），但它只在内容超出一屏、
 * 真滚到边时才触发 —— 设置页这种不满一屏的页面拉不动。这个修饰符不管内容多少都弹；两套一起开会叠成双倍位移，
 * 所以滚动组件自己的那份要关掉。
 *
 * 顶栏折叠照旧挂在 Scaffold 上（[topBarScroll]）：回弹层先把滚动量交给外层，顶栏收完 / 展开完才轮到它弹。
 */
fun Modifier.pageScroll(onOffsetChanged: ((Float) -> Unit)? = null): Modifier = this
    .scrollEndHaptic()
    .overScrollVertical(onOffsetChanged = onOffsetChanged)

/**
 * Scaffold 给的内边距只留两侧（刘海 / 横屏导航栏）。配 [AppScaffold]：顶栏和导航栏的高度都垫进滚动内容的首尾，
 * 内容才能滚到玻璃顶栏下面、也滚到手势条下面。
 */
@Composable
@ReadOnlyComposable
fun PaddingValues.horizontalOnly(): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(direction),
        end = calculateEndPadding(direction),
    )
}

/**
 * 延迟读取 [PaddingValues] 的上下内边距并叠加额外留白（左右归零，配合外层 [horizontalOnly] 使用）。
 *
 * Miuix `Scaffold` 传入的 `contentPadding` 是在布局测量 `topBar` 后才更新内部状态的；
 * 若在组合期直接调用 `padding.calculateTopPadding()` 再塞进静态 `PaddingValues`，当 `topBar` 动态出现/收起
 * 搜索框或筛选条时，列表会按旧高度画一帧再在下一帧整块跳位。用本包装把读取延迟到列表测量期即可首帧对齐。
 */
fun PaddingValues.verticalPlus(top: Dp = 0.dp, bottom: Dp = 0.dp): PaddingValues =
    VerticalAddedPaddingValues(this, top, bottom)

private class VerticalAddedPaddingValues(
    private val base: PaddingValues,
    private val extraTop: Dp,
    private val extraBottom: Dp,
) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = 0.dp
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = 0.dp
    override fun calculateTopPadding(): Dp = base.calculateTopPadding() + extraTop
    override fun calculateBottomPadding(): Dp = base.calculateBottomPadding() + extraBottom

    override fun equals(other: Any?): Boolean =
        other is VerticalAddedPaddingValues &&
            base == other.base &&
            extraTop == other.extraTop &&
            extraBottom == other.extraBottom

    override fun hashCode(): Int {
        var result = base.hashCode()
        result = 31 * result + extraTop.hashCode()
        result = 31 * result + extraBottom.hashCode()
        return result
    }
}
