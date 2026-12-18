package com.radium.inkwell.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.InfiniteRepeatableSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Miuix 主题**没有**的两样东西：圆角刻度与动效方案。颜色和字体直接读 Miuix 自己的
 * `MiuixTheme.colorScheme` / `MiuixTheme.textStyles`，别在这里再包一层别名 —— 两套入口
 * 迟早一边改了另一边没跟上。
 *
 * - [shapes]：圆角刻度。静态的，不随主题变；
 * - [motionScheme]：组件与浮层动效的唯一来源，系统「移除动画」时整套换成 0 时长的一份。
 */
object AppTheme {
    val shapes: AppShapes get() = AppShapes

    val motionScheme: AppMotionScheme
        @Composable @ReadOnlyComposable
        get() = LocalMotionScheme.current
}

/**
 * 圆角刻度。Miuix 组件自己按 Dp 收圆角（`cornerRadius = 16.dp` 这类参数），没有主题级的 Shapes，
 * 所以这里同时给两种形态：Dp 半径（Miuix 组件的 `cornerRadius`、`miuix-squircle` 的修饰符用）与 Shape。
 *
 * **12dp 及以上的「面」一律 squircle**（HyperOS 的连续曲率圆角，Miuix 的卡片、按钮、面板、页签全是它）：
 * 卡片用 Miuix `Card`，其余的面用 `AppSurface` / `Modifier.squircleSurface`，描边 `squircleBorder`，
 * 分组卡里按角切的行用 `SquircleCorners`（都在 ui/components/AppSurface.kt）。
 * 别再 `clip(AppShapes.large)` / `Surface(shape = …)`：那是普通圆弧，夹在 Miuix 组件中间，弯法差一截，
 * 装上后被指出「圆角不统一」。
 *
 * Shape 只剩给**小半径**用：4~8dp 的标签、封面、热力图格子。连续曲率在这么小的半径上看不出来
 * （miuix-squircle 文档：差异在中到大半径时最明显），而 squircle 每个都要开一个离屏层 —— 书架一屏几十本封面，不值。
 *
 * 基础刻度为 4 / 8 / 12 / 16 / 28 / 32。对话框用 [radiusDialog]（32dp，对齐 Miuix `DialogDefaults.CornerRadius`），
 * 底部面板用 [radiusExtraLarge]（28dp，对齐 Miuix `BottomSheetDefaults.cornerRadius`），
 * 锚点弹出菜单用 [radiusPopup]（24dp）。
 */
object AppShapes {
    val radiusExtraSmall: Dp = 4.dp
    val radiusSmall: Dp = 8.dp
    val radiusMedium: Dp = 12.dp
    val radiusLarge: Dp = 16.dp
    /** 底部面板的外轮廓（28dp，对齐 Miuix `BottomSheetDefaults.cornerRadius`）。 */
    val radiusExtraLarge: Dp = 28.dp
    /** 对话框的外轮廓（32dp，对齐 Miuix `DialogDefaults.CornerRadius`）。 */
    val radiusDialog: Dp = 32.dp
    /** 锚点弹出菜单的外轮廓（24dp，参考 Miuix OS 4 玻璃菜单）。 */
    val radiusPopup: Dp = 24.dp

    val extraSmall: RoundedCornerShape = RoundedCornerShape(radiusExtraSmall)
    val small: RoundedCornerShape = RoundedCornerShape(radiusSmall)
    val medium: RoundedCornerShape = RoundedCornerShape(radiusMedium)
    val large: RoundedCornerShape = RoundedCornerShape(radiusLarge)
    val extraLarge: RoundedCornerShape = RoundedCornerShape(radiusExtraLarge)
}

/**
 * 动效方案：spatial（位移/尺寸）与 effects（alpha/颜色）两类、快中慢三档。
 *
 * 接口照搬 M3 的 `MotionScheme`，迁到 Miuix 时调用点只换了接收者（`AppTheme.motionScheme`）。
 * 分工照旧，别混：位移用 spatial、纯视觉属性用 effects；用 effects 做位移会发木，
 * 用 spatial 做淡入会让透明度过冲，看着像闪了一下。
 *
 * 只管**我们自己写**的动画（顶栏/底栏/蒙层/展开帮手、Tab 内容切换、封面淡入）。Miuix 组件内部的动画
 * （开关拇指、弹窗滑入、按压缩放）是它自己的 spring，不读这里 —— 系统「移除动画」时那一部分由框架的
 * `MotionDurationScale` 管。
 */
@Stable
interface AppMotionScheme {
    val flowBackgroundSpec: InfiniteRepeatableSpec<Float>?
    fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T>
    fun <T> fastSpatialSpec(): FiniteAnimationSpec<T>
    fun <T> slowSpatialSpec(): FiniteAnimationSpec<T>
    fun <T> linearSpatialSpec(): FiniteAnimationSpec<T>
    fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T>
    fun <T> fastEffectsSpec(): FiniteAnimationSpec<T>
    fun <T> slowEffectsSpec(): FiniteAnimationSpec<T>

    companion object {
        /**
         * 默认方案。spatial 取 M3 **standard** 那组（阻尼 0.9，几乎不回弹），不是 Expressive 的 0.6~0.8：
         * HyperOS 的动效是「快、稳、落定干脆」，Miuix 自己的组件也基本不过冲；
         * 我们的帮手若还带 Expressive 那点回弹，同一屏上就是两种手感。
         * effects 一律不回弹（阻尼 1），刚度与 M3 一致。
         */
        val Default: AppMotionScheme = object : AppMotionScheme {
            override val flowBackgroundSpec = infiniteRepeatable<Float>(
                animation = tween(7_500, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            )
            override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = spring(0.9f, 700f)
            override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = spring(0.9f, 1400f)
            override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = spring(0.9f, 300f)
            override fun <T> linearSpatialSpec(): FiniteAnimationSpec<T> = tween(120, easing = LinearEasing)
            override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = spring(Spring.DampingRatioNoBouncy, 1600f)
            override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = spring(Spring.DampingRatioNoBouncy, 3800f)
            override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = spring(Spring.DampingRatioNoBouncy, 800f)
        }

        /**
         * 系统「移除动画」时顶替整套方案：各档 spec 都用 `tween(0)`，读令牌的动画立刻到位。
         * 在 [com.radium.inkwell.ui.theme.InkwellTheme] 里按开关切换，帮手里不必再判 animationsEnabled()。
         */
        val Instant: AppMotionScheme = object : AppMotionScheme {
            override val flowBackgroundSpec: InfiniteRepeatableSpec<Float>? = null
            override fun <T> defaultSpatialSpec(): FiniteAnimationSpec<T> = tween(0)
            override fun <T> fastSpatialSpec(): FiniteAnimationSpec<T> = tween(0)
            override fun <T> slowSpatialSpec(): FiniteAnimationSpec<T> = tween(0)
            override fun <T> linearSpatialSpec(): FiniteAnimationSpec<T> = tween(0)
            override fun <T> defaultEffectsSpec(): FiniteAnimationSpec<T> = tween(0)
            override fun <T> fastEffectsSpec(): FiniteAnimationSpec<T> = tween(0)
            override fun <T> slowEffectsSpec(): FiniteAnimationSpec<T> = tween(0)
        }
    }
}

/**
 * 默认给 [AppMotionScheme.Default] 而不是报错：Compose 预览、单个组件的截图测试里没有 InkwellTheme，
 * 有动效总比崩掉好。正式界面一律经 InkwellTheme 提供。
 */
internal val LocalMotionScheme = staticCompositionLocalOf { AppMotionScheme.Default }
