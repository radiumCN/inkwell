package com.radium.inkwell.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp

/**
 * 窗口宽屏分档。
 *
 * 不按「手机 / 平板」粗分：阔折叠内屏（约 600dp 宽，16:10）与大折叠竖持处于 [MEDIUM]，
 * 强拆双栏每侧不足 300dp 会过挤，应保持单栏 + 居中版心 + 居中限宽浮层；
 * 仅在 [EXPANDED]（≥ 840dp 或大折叠存在有效竖向折痕）进入双栏导航与默认双栏对开阅读。
 */
enum class WindowTier {
    /** < 600dp：直板机、折叠外屏、窄分屏。 */
    COMPACT,

    /** 600–839dp 且无有效竖折痕：阔折叠内屏、平板竖屏、半屏分屏。 */
    MEDIUM,

    /** ≥ 840dp，或大折叠展开态存在有效竖折痕（且单侧可用宽 ≥ 280dp）。 */
    EXPANDED,
}

/** 竖向物理折痕在当前窗口坐标系内的左右边界（px）。 */
@Immutable
data class VerticalHinge(
    val leftPx: Float,
    val rightPx: Float,
) {
    val widthPx: Float get() = (rightPx - leftPx).coerceAtLeast(0f)
    val centerPx: Float get() = (leftPx + rightPx) / 2f
}

/** 当前窗口的宽屏布局信息。 */
@Immutable
data class AppWindowLayout(
    val widthDp: Float,
    val heightDp: Float,
    val tier: WindowTier,
    val verticalHinge: VerticalHinge? = null,
) {
    val isWide: Boolean get() = tier != WindowTier.COMPACT
    val isExpanded: Boolean get() = tier == WindowTier.EXPANDED
    /** 横屏或近方形以上（宽 ≥ 高）。 */
    val isLandscape: Boolean get() = widthDp >= heightDp

    /**
     * 适合导航主从双栏（设置页、书架+详情）的视口：
     * 大折叠存在物理竖折痕，或横屏且宽高双裕（宽 ≥ 840dp 且高 ≥ 520dp），
     * 避免 13" 大平板竖屏被剖成两条细长竖栏，也避免手机横屏矮窗拥挤。
     */
    val prefersDualPane: Boolean
        get() = verticalHinge != null ||
            (widthDp >= EXPANDED_MIN_WIDTH_DP && heightDp >= DUAL_PANE_MIN_HEIGHT_DP && isLandscape)

    /**
     * 适合阅读器「自动」模式进入双栏对开的视口：
     * 大折叠存在物理竖折痕，或横屏宽屏（宽 ≥ 840dp 且宽 ≥ 高）；
     * 平板竖屏（含 13" 竖屏）与阔折叠竖持自动态保持单栏居中精排版心。
     */
    val autoDualPage: Boolean
        get() = verticalHinge != null || (widthDp >= EXPANDED_MIN_WIDTH_DP && isLandscape)

    /**
     * 适合书架方案 B（左侧「在读焦点柱」+ 右侧画廊）的视口：
     * 必须横屏且宽高双裕（宽 ≥ 840dp、高 ≥ 520dp），兜底手机横屏矮屏、大平板竖屏与大折叠近方内屏。
     */
    val usesTabletShelfPillar: Boolean
        get() = widthDp >= EXPANDED_MIN_WIDTH_DP && heightDp >= DUAL_PANE_MIN_HEIGHT_DP && isLandscape

    /**
     * 适合书架将分组胶囊并入单行顶栏的视口：横屏宽屏（含平板横屏、阔折叠横持、手机横屏），省出一整行纵高。
     */
    val usesInlineShelfFilters: Boolean
        get() = widthDp >= EXPANDED_MIN_WIDTH_DP && isLandscape

    /**
     * 适合目录使用右侧 380dp 侧边玻璃抽屉的视口：横屏宽屏或大折叠物理竖折痕；
     * 其余竖持设备（直板机、阔折叠竖持、平板竖屏）统一走底部两档上拉全屏底板（宽屏居中限宽 560dp）。
     */
    val usesTocSideDrawer: Boolean
        get() = verticalHinge != null || (isWide && isLandscape)
}

internal const val MEDIUM_MIN_WIDTH_DP = 600f
internal const val EXPANDED_MIN_WIDTH_DP = 840f
internal const val DUAL_PANE_MIN_HEIGHT_DP = 520f
private const val HINGE_MIN_SIDE_DP = 280f
private const val HINGE_CENTER_MIN_FRACTION = 0.35f
private const val HINGE_CENTER_MAX_FRACTION = 0.65f

/**
 * 筛选有效的竖向物理折痕。
 *
 * 只认位于视口中部（35%..65%）、且左右两侧各有至少 [HINGE_MIN_SIDE_DP] 可用宽度的竖折痕；
 * 横向折痕（如阔折叠或小折叠悬停）与过窄的分屏窗口一律忽略。
 */
internal fun selectVerticalHinge(
    hingeLeftPx: Float,
    hingeTopPx: Float,
    hingeRightPx: Float,
    hingeBottomPx: Float,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    density: Float,
): VerticalHinge? {
    if (viewportWidthPx <= 0f || viewportHeightPx <= 0f || density <= 0f) return null
    val widthPx = (hingeRightPx - hingeLeftPx).coerceAtLeast(0f)
    val heightPx = (hingeBottomPx - hingeTopPx).coerceAtLeast(0f)
    // 竖向折痕必须近似贯通纵向、且高度明显大于宽度。
    if (heightPx <= widthPx || heightPx < viewportHeightPx * 0.5f) return null
    val centerFraction = ((hingeLeftPx + hingeRightPx) * 0.5f) / viewportWidthPx
    if (centerFraction !in HINGE_CENTER_MIN_FRACTION..HINGE_CENTER_MAX_FRACTION) return null
    val minSidePx = HINGE_MIN_SIDE_DP * density
    if (hingeLeftPx < minSidePx || (viewportWidthPx - hingeRightPx) < minSidePx) return null
    return VerticalHinge(
        leftPx = hingeLeftPx.coerceIn(0f, viewportWidthPx),
        rightPx = hingeRightPx.coerceIn(0f, viewportWidthPx),
    )
}

internal fun resolveWindowTier(
    widthDp: Float,
    verticalHinge: VerticalHinge?,
): WindowTier = when {
    widthDp >= EXPANDED_MIN_WIDTH_DP || verticalHinge != null -> WindowTier.EXPANDED
    widthDp >= MEDIUM_MIN_WIDTH_DP -> WindowTier.MEDIUM
    else -> WindowTier.COMPACT
}

@OptIn(ExperimentalMaterial3AdaptiveApi::class)
@Composable
fun rememberAppWindowLayout(): AppWindowLayout {
    val adaptiveInfo = currentWindowAdaptiveInfoV2()
    val containerSize = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val widthPx = containerSize.width.toFloat()
    val heightPx = containerSize.height.toFloat()
    val widthDp = with(density) { containerSize.width.toDp().value }
    val heightDp = with(density) { containerSize.height.toDp().value }
    val hingeList = adaptiveInfo.windowPosture.hingeList
    return remember(widthPx, heightPx, density.density, hingeList) {
        val verticalHinge = hingeList.firstNotNullOfOrNull { info ->
            val bounds = info.bounds
            selectVerticalHinge(
                hingeLeftPx = bounds.left,
                hingeTopPx = bounds.top,
                hingeRightPx = bounds.right,
                hingeBottomPx = bounds.bottom,
                viewportWidthPx = widthPx,
                viewportHeightPx = heightPx,
                density = density.density,
            )
        }
        AppWindowLayout(
            widthDp = widthDp,
            heightDp = heightDp,
            tier = resolveWindowTier(widthDp, verticalHinge),
            verticalHinge = verticalHinge,
        )
    }
}

/**
 * 宽屏单栏内容页的版心居中容器：外层背景与毛玻璃顶栏仍通栏铺满，
 * 内部卡片流与表单在中屏/宽屏下收束到 [maxWidth] 居中。
 */
@Composable
fun ReadableWidthBox(
    modifier: Modifier = Modifier,
    maxWidth: Dp = Dimens.contentMaxWidth,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(
            modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth(),
            content = content,
        )
    }
}
