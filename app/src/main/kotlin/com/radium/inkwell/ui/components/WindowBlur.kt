package com.radium.inkwell.ui.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import com.radium.inkwell.ui.theme.AppTheme

/**
 * 弹层背后的页面模糊（HyperOS 对话框、底部面板背后那层毛玻璃）。**放在弹层内容里调用** ——
 * Miuix 的 `Window*` 弹层各开一个 Dialog 窗口，只有在那个窗口的组合里才拿得到它。
 *
 * 用的是系统的跨窗口模糊（`blurBehindRadius`，Android 12+）：由合成器把弹层窗口**后面**的应用窗口糊掉，
 * 不用我们录图层，也就不受 WebView、阅读器画布这些录不进去的东西影响。
 * 半径跟着 [visible] 渐变（弹层播退场动画时就开始收），系统动效「移除动画」时一步到位。
 *
 * 系统允许模糊和窗口已提交半径都不能保证当前帧真的模糊，尤其是原地恢复系统模糊时。
 * 因此独立窗口保留 Miuix 不透明底色，跨窗口模糊只在面板外可见。关模糊时保留压暗遮罩。
 */
@Composable
internal fun DialogWindowBlur(visible: Boolean) {
    // The app's glass-effect capability is deliberately API 33+, while the
    // window blur properties themselves were added in API 31. Keep this
    // explicit guard next to the property access so old devices never reach
    // the API 31 calls and lint can verify the same runtime contract.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val style = LocalPopupStyle.current
    val effectsSupported = supportsGlassEffects()
    if (!crossWindowBlurAllowed(style, effectsSupported, LocalCrossWindowBlurEnabled.current)) return
    val material = style.glassMaterialOrNull() ?: return
    // HyperOS and Android can disable cross-window blur while same-window
    // RenderEffect remains available. Keep the window opaque in that case and
    // leave the in-window glass path untouched.
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    val entering = visible
    val target = if (entering) with(LocalDensity.current) { material.windowBlur.roundToPx() } else 0
    val motion = AppTheme.motionScheme
    val radius by animateIntAsState(
        targetValue = target,
        animationSpec = if (entering) motion.defaultEffectsSpec() else motion.fastEffectsSpec(),
        label = "blurBehind",
    )
    DisposableEffect(window) {
        val flag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        val wasEnabled = window.attributes.flags and flag != 0
        val originalRadius = window.attributes.blurBehindRadius
        window.addFlags(flag)
        onDispose {
            window.attributes = window.attributes.apply { blurBehindRadius = originalRadius }
            if (!wasEnabled) window.clearFlags(flag)
        }
    }
    LaunchedEffect(window) {
        // 改 attributes 要整份赋回去，窗口才会重新提交给合成器；系统文档的模糊示例也是逐帧这么推的
        snapshotFlow { radius }.collect { r ->
            window.attributes = window.attributes.apply { blurBehindRadius = r }
        }
    }
}
