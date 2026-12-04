package com.radium.inkwell.ui.components

import android.view.WindowManager
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.offset
import kotlin.math.roundToInt

/**
 * 会滚动的底部弹层（目录、阅读设置、换源）垫在**滚动内容末尾**的导航栏高度：与页面同一个道理，
 * 让列表滚到手势条下面，最后一行又仍能完整滚出来。
 *
 * Miuix 的面板一直铺到屏幕底、不替内容让导航栏；[AppBottomSheet] 默认在内容末尾垫一份，
 * 会滚动的面板关掉那份（`padNavigationBar = false`），改把这个值放进列表的 `contentPadding` 末尾 ——
 * 垫在列表外面的话，列表在手势条上方就截断了，下面空一条面板底色。
 * 键盘由 Miuix 面板自己 `imePadding()` 让开，这里不用管。
 */
@Composable
fun sheetBottomInset(): Dp = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/** 整页只扣掉键盘实际遮挡的高度。系统已缩小的部分由父容器的约束体现。 */
@Composable
internal fun Modifier.imeViewport(): Modifier {
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val manager = view.context.getSystemService(WindowManager::class.java)
    val windowBottom = remember(manager, configuration) { manager.currentWindowMetrics.bounds.bottom }
    val ime = WindowInsets.ime
    val navigation = WindowInsets.navigationBars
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
