package com.radium.inkwell.ui.components

import android.graphics.Color as AndroidColor
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.offset
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 全应用统一的 Edge-to-Edge 初始化（对齐金标联盟手势导航条沉浸规范）。
 *
 * 无参 `enableEdgeToEdge()` 在 Android 11~14 上默认给导航栏加对比度保护遮罩（`isNavigationBarContrastEnforced = true`）
 * 并使用半透明白/黑 scrim；切到强制日/夜模式或三键导航时会在底边出现色带。这里统一设成完全透明并关闭系统对比度遮罩，
 * 随后由 [applyWindowEdgeToEdge] 按当前生效的 App 主题实时同步系统栏图标明暗。
 */
internal fun ComponentActivity.enableInkwellEdgeToEdge() {
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
        navigationBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
    )
    window.disableSystemBarContrastScrim()
}

/** 同步窗口边缘延伸、透明系统栏与图标明暗；供 Activity 与独立弹层窗口复用。 */
internal fun applyWindowEdgeToEdge(window: Window, view: View, lightStatusBars: Boolean, lightNavigationBars: Boolean) {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    window.disableSystemBarContrastScrim()
    WindowCompat.getInsetsController(window, view).apply {
        isAppearanceLightStatusBars = lightStatusBars
        isAppearanceLightNavigationBars = lightNavigationBars
    }
}

private fun Window.disableSystemBarContrastScrim() {
    // Android 15 起这些属性由系统默认透明接管并标记为 deprecated，但 minSdk = 30 仍需在 Android 11~14 上显式清掉系统对比度遮罩。
    @Suppress("DEPRECATION")
    statusBarColor = AndroidColor.TRANSPARENT
    @Suppress("DEPRECATION")
    navigationBarColor = AndroidColor.TRANSPARENT
    @Suppress("DEPRECATION")
    isStatusBarContrastEnforced = false
    isNavigationBarContrastEnforced = false
    attributes = attributes.apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }
}

/**
 * 独立窗口弹层（Miuix `WindowBottomSheet` / `WindowDialog` / `WindowListPopup`）的导航条沉浸同步。
 *
 * Miuix 的 `WindowComponentHost` 只清掉了平台默认窗口动画，不会把 Compose `Dialog` 新建的 `Window`
 * 设成透明导航栏、也不会关闭 `isNavigationBarContrastEnforced` 或同步宿主窗口的系统栏图标明暗；
 * 导致实色模式、面板内二级菜单等独立窗口在弹出与消失销毁瞬间出现导航条色带或明暗闪烁。
 */
@Composable
internal fun SyncDialogWindowEdgeToEdge() {
    val hostWindow = LocalActivity.current?.window
    val view = LocalView.current
    val popupWindow = (view.parent as? DialogWindowProvider)?.window ?: return
    val fallbackLight = !isDarkTheme(MiuixTheme.colorScheme)
    SideEffect {
        val hostBars = hostWindow?.let { WindowCompat.getInsetsController(it, it.decorView) }
        applyWindowEdgeToEdge(
            window = popupWindow,
            view = view,
            lightStatusBars = hostBars?.isAppearanceLightStatusBars ?: fallbackLight,
            lightNavigationBars = hostBars?.isAppearanceLightNavigationBars ?: fallbackLight,
        )
    }
}

/**
 * 滚动区铺到屏幕底时，把导航栏高度垫在滚动内容末尾，让末行能滚到手势栏上方。
 * [AppBottomSheet] 此时传 `padNavigationBar = false`，由滚动区使用这一份边距。
 * 短面板和带固定页脚的面板由外层统一留白。键盘由 Miuix 面板的 `imePadding()` 处理。
 */
@Composable
fun sheetBottomInset(): Dp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** 整页只扣掉键盘实际遮挡的高度。系统已缩小的部分由父容器的约束体现。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.imeViewport(): Modifier {
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val manager = view.context.getSystemService(WindowManager::class.java)
    val windowBottom = remember(manager, configuration) { manager.currentWindowMetrics.bounds.bottom }
    val ime = WindowInsets.ime
    val navigation = WindowInsets.navigationBarsIgnoringVisibility
    var topOnScreen by remember { mutableStateOf<Int?>(null) }
    return onGloballyPositioned { coordinates ->
        val top = coordinates.positionOnScreen().y
        if (top.isFinite()) topOnScreen = top.roundToInt()
    }.layout { measurable, constraints ->
        val imeHeight = ime.getBottom(this)
        val height = if (imeHeight == 0) constraints.maxHeight else {
            imeViewportHeight(windowBottom, topOnScreen, constraints.maxHeight, maxOf(imeHeight, navigation.getBottom(this)))
        }
        val placeable = measurable.measure(constraints.offset(vertical = height - constraints.maxHeight))
        layout(placeable.width, constraints.maxHeight) { placeable.place(0, 0) }
    }
}

internal fun imeViewportHeight(windowBottom: Int, viewportTop: Int?, viewportHeight: Int, bottomInset: Int): Int {
    val available = if (viewportTop == null) viewportHeight - bottomInset else windowBottom - bottomInset - viewportTop
    return available.coerceIn(0, viewportHeight)
}

/**
 * 与 [imeViewport] 配套的布局期 `contentWindowInsets`：
 * 两者在同一轮测量/布局阶段读取同一份 `ime` 与 `navigationBarsIgnoringVisibility` 快照，
 * 避免在组合期用 `keyboardOpen` 切换两套 `WindowInsets` 导致键盘归零那 1 帧出现相位错位、提示胶囊瞬时掉到手势条上再弹回。
 */
internal fun imeAwareContentInsets(
    systemBars: WindowInsets,
    navigation: WindowInsets,
    ime: WindowInsets,
): WindowInsets = ImeAwareContentInsets(systemBars, navigation, ime)

private class ImeAwareContentInsets(
    private val systemBars: WindowInsets,
    private val navigation: WindowInsets,
    private val ime: WindowInsets,
) : WindowInsets {
    override fun getLeft(density: Density, layoutDirection: LayoutDirection): Int =
        systemBars.getLeft(density, layoutDirection)

    override fun getTop(density: Density): Int =
        systemBars.getTop(density)

    override fun getRight(density: Density, layoutDirection: LayoutDirection): Int =
        systemBars.getRight(density, layoutDirection)

    override fun getBottom(density: Density): Int =
        if (ime.getBottom(density) > 0) 0 else maxOf(systemBars.getBottom(density), navigation.getBottom(density))

    override fun equals(other: Any?): Boolean =
        other is ImeAwareContentInsets &&
            systemBars == other.systemBars &&
            navigation == other.navigation &&
            ime == other.ime

    override fun hashCode(): Int {
        var result = systemBars.hashCode()
        result = 31 * result + navigation.hashCode()
        result = 31 * result + ime.hashCode()
        return result
    }
}
