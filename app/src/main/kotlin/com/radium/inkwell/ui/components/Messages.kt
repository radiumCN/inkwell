package com.radium.inkwell.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.yukonga.miuix.kmp.basic.SnackbarData
import top.yukonga.miuix.kmp.basic.SnackbarDuration
import top.yukonga.miuix.kmp.basic.SnackbarResult
import top.yukonga.miuix.kmp.basic.SnackbarVisuals
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.material.edgeStroke
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 一次性提示事件流。
 * 不能用 StateFlow：它会对相同值去重，连续两次结果相同的操作（如重复导入）
 * 第二次提示会被静默吞掉，用户以为操作没生效。
 */
class MessageBus {
    private val _messages = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val messages: Flow<String> = _messages

    fun emit(message: String) {
        _messages.tryEmit(message)
    }
}

/**
 * 全应用统一的悬浮提示胶囊状态，配合 [AppSnackbarHost] 使用。
 *
 * 不再用 Miuix `SnackbarHost` + `SnackbarHostState`：Miuix 的宿主内部套了一层 `LazyColumn` 并用
 * `slideInVertically + expandVertically(clip = true)` / `slideOutVertically + shrinkVertically(clip = true)`，
 * 胶囊在手势导航条或底部浮条上方滑入滑出时会被水平硬切平，退出末尾还在小白条上方残留 ~200ms 的平底黑线；
 * 而且 Miuix 的 `SnackbarHostState` 在协程被取消时不回收已入队条目。
 *
 * 本状态始终只保留当前一条有效提示：新提示到达或协程取消时立即收尾并清空，连点多次不会叠成一摞，
 * 相同文案连续触发也会生成新实例以重置自动消失计时。
 */
@Stable
class AppSnackbarHostState {
    private val mutex = Mutex()

    /** 当前展示中的提示；为 null 时触发 [AppSnackbarHost] 退场动画。 */
    var currentSnackbarData: SnackbarData? by mutableStateOf(null)
        private set

    fun dismissCurrent() {
        (currentSnackbarData as? Entry)?.resume(SnackbarResult.Dismissed)
    }

    suspend fun showSnackbar(
        message: String,
        actionLabel: String? = null,
        withDismissAction: Boolean = false,
        duration: SnackbarDuration = SnackbarDuration.Short,
    ): SnackbarResult {
        dismissCurrent()
        return mutex.withLock {
            try {
                suspendCancellableCoroutine { cont ->
                    currentSnackbarData = Entry(
                        visuals = SnackbarVisuals(
                            message = message,
                            actionLabel = actionLabel,
                            withDismissAction = withDismissAction,
                            duration = duration,
                        ),
                        continuation = cont,
                    )
                }
            } finally {
                currentSnackbarData = null
            }
        }
    }

    private class Entry(
        override val visuals: SnackbarVisuals,
        private val continuation: CancellableContinuation<SnackbarResult>,
    ) : SnackbarData {
        override suspend fun performAction() {
            resume(SnackbarResult.ActionPerformed)
        }

        override suspend fun dismiss() {
            resume(SnackbarResult.Dismissed)
        }

        fun resume(result: SnackbarResult) {
            if (continuation.isActive) {
                continuation.resume(result)
            }
        }
    }
}

@Composable
fun rememberAppSnackbarHostState(): AppSnackbarHostState = remember { AppSnackbarHostState() }

/**
 * 订阅提示事件并弹胶囊提示；新消息到达时替换正在显示的那条。
 *
 * 必须是 collectLatest：showSnackbar 要挂到这条提示消失才返回，普通 collect 在这期间根本不取下一条 ——
 * 新消息只会排队，一条条等满 4 秒（连点 7 次版本号，「已开启开发者模式」要十几秒后才轮到）。
 */
@Composable
fun CollectMessages(bus: MessageBus, snackbar: AppSnackbarHostState) {
    LaunchedEffect(bus, snackbar) {
        bus.messages.collectLatest { msg ->
            snackbar.showSnackbar(msg)
        }
    }
}

/**
 * 全应用统一的一次性提示。
 *
 * 不走 Miuix 默认的 `Snackbar`：那条左右只留 12dp、通栏铺开，短到「已是最新版本」六个字也会被拉成贴底横杠。
 * 这里是**居中、随文案收窄的浮起胶囊**（HyperOS 的 Toast 就是这个样子）：
 * - 短提示是一颗药丸，长提示才横向展开（上限吃满宿主宽度）；
 * - 底色/字色取 Miuix Snackbar 自己读的那一对（`onSecondaryVariant` 底、`secondaryVariant` 字 ——
 *   浅色主题下是深底浅字、深色主题下自动对调），对比度自带；
 * - 圆角走 [AppShapes.extraLarge]；**不投影**，靠深浅对比浮起；
 * - 正文用 body2，操作键用强调色 —— 但要**推到胶囊上读得清**：浅色主题的强调色本就是深色（暖纸的墨褐），
 *   直接放在近黑的胶囊上只有约 1.9:1。M3 时代用 inversePrimary 解决，Miuix 没有这个槽，这里现场推一档。
 *
 * 在 [AppScaffold] 里时胶囊是**毛玻璃**：对页面内容取样模糊（与顶栏同一个图层），胶囊色只叠
 * [SNACKBAR_GLASS_ALPHA]，再描一圈 Small 档的边缘高光 —— 浮在页面上的一颗玻璃，而不是贴上去的一块色。
 * 叠多厚由 CoverGlassTest 按最坏的页面内容（深色胶囊下面一片纯白、浅色胶囊下面一片纯黑）算出来，
 * 正文和操作键都还够 4.5:1。不在 AppScaffold 里（没有可取样的图层）时照旧实色。
 */
@Composable
fun AppSnackbar(
    data: SnackbarData,
    modifier: Modifier = Modifier,
) {
    val visuals = data.visuals
    val scheme = MiuixTheme.colorScheme
    val scope = rememberCoroutineScope()
    val container = scheme.onSecondaryVariant
    val popupStyle = LocalPopupStyle.current
    val softGlass = popupStyle.isSoftGlass
    val candidate = LocalBarBackdrop.current.takeIf { popupStyle.usesGlass }
    val glassContrast = remember(container, softGlass, candidate != null) {
        if (candidate == null) null else snackbarGlassContrast(container, softGlass)
    }
    val backdrop = candidate.takeIf { glassContrast != null }
    val contrast = glassContrast ?: GlassContrast.solid(container)
    val action = contrast.readable(scheme.primary)
    val glass = if (backdrop != null) {
        val shape = remember { squircleShape(AppShapes.radiusExtraLarge) }
        val containerDark = container.luminance() < 0.5f
        val alpha = if (softGlass) SNACKBAR_SOFT_GLASS_ALPHA else SNACKBAR_GLASS_ALPHA
        val blurRadius = glassMaterial(softGlass).snackbarBlur
        val colors = BlurDefaults.blurColors(
            blendColors = listOf(BlendColorEntry(color = container.copy(alpha = alpha))),
        )
        val base = Modifier.squircleClip(AppShapes.radiusExtraLarge).background(container, shape).textureBlur(
            backdrop = backdrop,
            shape = shape,
            blurRadius = blurRadius,
            colors = colors,
        )
        if (softGlass) {
            base.softGlassEdge(container, AppShapes.radiusExtraLarge, containerDark)
        } else {
            base.edgeStroke(shape, smallGlassStroke(dark = containerDark))
        }
    } else {
        Modifier
    }
    AppSurface(
        cornerRadius = AppShapes.radiusExtraLarge,
        // 点在提示字上别漏给下面那一行
        modifier = modifier.then(glass).blockTouchesBelow(),
        color = if (backdrop != null) Color.Transparent else container,
        contentColor = contrast.readable(scheme.secondaryVariant),
    ) {
        Row(
            Modifier.padding(
                start = Dimens.gapL,
                // 有操作按钮时右侧少留一点，避免按钮外侧空一截
                end = if (visuals.actionLabel != null) Dimens.gapXS else Dimens.gapL,
                top = Dimens.gapM,
                bottom = Dimens.gapM,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
        ) {
            Text(
                text = visuals.message,
                // fill=false：短文案按自身宽度收，别被 Row 撑满
                modifier = Modifier.weight(1f, fill = false),
                style = MiuixTheme.textStyles.body2,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            visuals.actionLabel?.let { label ->
                AppTextButton(
                    text = label,
                    onClick = { scope.launch { data.performAction() } },
                    contentColor = action,
                )
            }
        }
    }
}

/** 毛玻璃胶囊上叠的胶囊色（见 [AppSnackbar]）。CoverGlassTest 算出最难的配色要多少，这里往上取整 */
internal const val SNACKBAR_GLASS_ALPHA = 0.85f
internal const val SNACKBAR_SOFT_GLASS_ALPHA = 0.76f

internal fun snackbarGlassContrast(container: Color, soft: Boolean = false): GlassContrast? {
    val alpha = if (soft) SNACKBAR_SOFT_GLASS_ALPHA else SNACKBAR_GLASS_ALPHA
    return GlassContrast.over(container.copy(alpha = alpha), container.luminance() < 0.5f, soft)
}

/**
 * 全应用统一的悬浮提示宿主：把 [AppSnackbar] 居中托起，无裁剪原地轻浮淡入/淡出（[snackbarEnter] / [snackbarExit]）。
 * 页面只通过这里挂 host，别再用 Miuix 裸 `SnackbarHost`（其 `LazyColumn` + 垂直裁切会在手势条上方削平胶囊）。
 * 未开启 `AppScaffold(avoidIme = true)` 的页面自动避让正在收起或展开的软键盘。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppSnackbarHost(hostState: AppSnackbarHostState, modifier: Modifier = Modifier) {
    val current = hostState.currentSnackbarData
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(current) {
        if (current != null) {
            val durationMs = current.visuals.duration.durationMillis(
                hasAction = current.visuals.actionLabel != null,
                accessibility = accessibility,
            )
            if (durationMs != Long.MAX_VALUE) {
                delay(durationMs)
                current.dismiss()
            }
        }
    }
    var rendered by remember { mutableStateOf<SnackbarData?>(null) }
    if (current != null) rendered = current

    val imeModifier = if (LocalScaffoldAvoidsIme.current) {
        Modifier
    } else {
        Modifier.windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets.navigationBarsIgnoringVisibility))
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(imeModifier)
            .padding(horizontal = Dimens.screenPadding)
            .padding(bottom = Dimens.gapL),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AnimatedVisibility(
            visible = current != null,
            enter = snackbarEnter(),
            exit = snackbarExit(),
        ) {
            val data = rendered ?: return@AnimatedVisibility
            AppSnackbar(
                data = data,
                modifier = Modifier
                    .wrapContentWidth(align = Alignment.CenterHorizontally)
                    .animateContentSize(AppTheme.motionScheme.defaultSpatialSpec()),
            )
        }
    }
}

private fun SnackbarDuration.durationMillis(
    hasAction: Boolean,
    accessibility: AccessibilityManager?,
): Long {
    val base = when (this) {
        SnackbarDuration.Indefinite -> return Long.MAX_VALUE
        SnackbarDuration.Long -> 10_000L
        SnackbarDuration.Short -> 4_000L
        else -> 4_000L
    }
    return accessibility?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = base,
        containsIcons = true,
        containsText = true,
        containsControls = hasAction,
    ) ?: base
}
