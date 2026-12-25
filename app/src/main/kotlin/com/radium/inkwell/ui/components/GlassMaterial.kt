package com.radium.inkwell.ui.components

import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.theme.AppThemes
import java.util.function.Consumer

/** 每个 Activity 只注册一份系统监听，向各页面传递当前实际可绘制的材质。 */
@Composable
internal fun ProvidePopupStyle(preference: PopupStyle, content: @Composable () -> Unit) {
    // 同窗口的 LayerBackdrop / RenderEffect 不依赖系统的跨窗口模糊开关。
    // 只有 Window* 弹层需要下面这个独立状态。
    val crossWindowBlurEnabled = observeCrossWindowBlur()
    val style = resolvedPopupStyle(preference, supportsGlassEffects())
    CompositionLocalProvider(
        LocalPopupStyle provides style,
        LocalCrossWindowBlurEnabled provides crossWindowBlurEnabled,
        content = content,
    )
}

@Composable
private fun observeCrossWindowBlur(): Boolean {
    if (!supportsGlassEffects()) return false
    val context = LocalContext.current
    val windowManager = remember(context) { context.getSystemService(WindowManager::class.java) }
    var enabled by remember(windowManager) { mutableStateOf(windowManager?.isCrossWindowBlurEnabled == true) }
    DisposableEffect(windowManager) {
        if (windowManager == null) return@DisposableEffect onDispose { }
        val listener = Consumer<Boolean> { enabled = it }
        windowManager.addCrossWindowBlurEnabledListener(listener)
        onDispose { windowManager.removeCrossWindowBlurEnabledListener(listener) }
    }
    return enabled
}

/** 跨窗口模糊只影响独立窗口。未经过应用入口提供能力状态时保持关闭。 */
internal val LocalCrossWindowBlurEnabled = compositionLocalOf { false }

/** 只按同窗口能力解析设备材质，保留用户偏好，以便系统能力恢复后自动恢复材质。 */
internal fun resolvedPopupStyle(
    preference: PopupStyle,
    effectsSupported: Boolean,
): PopupStyle = if (effectsSupported) preference else PopupStyle.SOLID

internal fun crossWindowBlurAllowed(
    style: PopupStyle,
    effectsSupported: Boolean,
    crossWindowEnabled: Boolean,
): Boolean = style.usesGlass && effectsSupported && crossWindowEnabled

internal fun PopupStyle.forReader(lightweightEffects: Boolean): PopupStyle =
    if (lightweightEffects) PopupStyle.SOLID else this

internal fun PopupStyle.glassMaterialOrNull(): GlassMaterial? =
    if (usesGlass) glassMaterial(isSoftGlass) else null

internal fun glassMaterial(soft: Boolean): GlassMaterial =
    if (soft) GlassMaterial.SOFT else GlassMaterial.FROSTED

/** 同一种字色必须同时适用于最暗、最亮的实际叠色。中灰纸张的文字方向不能用主题明暗推断。 */
@Immutable
internal class GlassContrast private constructor(
    val floor: Color,
    private val other: Color,
    private val fallback: Color,
) {
    fun readable(color: Color): Color {
        val opaque = if (color.alpha < 1f) color.compositeOver(floor) else color
        val ink = AppThemes.readableOn(opaque, floor)
        // 接近中灰时，原色可能只在所选端点达标，另一端恰好与它同色。
        return if (AppThemes.contrast(ink, other) >= 4.5f) ink else fallback
    }

    companion object {
        fun between(darkest: Color, brightest: Color): GlassContrast? {
            val black = AppThemes.contrast(Color.Black, darkest)
            val white = AppThemes.contrast(Color.White, brightest)
            if (maxOf(black, white) < 4.5f) return null
            return if (black >= white) GlassContrast(darkest, brightest, Color.Black)
            else GlassContrast(brightest, darkest, Color.White)
        }

        fun solid(color: Color) = checkNotNull(between(color, color))

        fun across(surfaces: List<Color>) =
            between(surfaces.minBy { it.luminance() }, surfaces.maxBy { it.luminance() })

        /** 统一计算面板、浮条和菜单的薄底、顶部白光及可选的半透明内卡。 */
        fun over(veil: Color, dark: Boolean, soft: Boolean, card: Color? = null): GlassContrast? {
            val low = veil.compositeOver(Color.Black)
            val light = veil.compositeOver(Color.White)
            val high = if (soft) Color.White.copy(alpha = softGlowAlpha(dark)).compositeOver(light) else light
            if (card == null) return between(low, high)
            return between(
                minOf(low, card.compositeOver(low), compareBy { it.luminance() }),
                maxOf(high, card.compositeOver(high), compareBy { it.luminance() }),
            )
        }
    }
}

/** 窗口与自绘烘焙使用 Dp，Miuix textureBlur 使用原生 Float 参数。 */
internal enum class GlassMaterial(val soft: Boolean) {
    SOFT(true),
    FROSTED(false),
    ;

    val downscale = if (soft) 4f else 6f
    val panelBlur = if (soft) 22.dp else 36.dp
    val menuBlur = if (soft) 12.dp else 16.dp
    val windowBlur = if (soft) 16.dp else 24.dp
    val toolbarBlur = if (soft) 16f else 25f
    val snackbarBlur = if (soft) 28f else 60f
    val barBlur = if (soft) 14f else 20f
    val barTintAlpha = if (soft) 0.20f else 0.30f

    val readerBlur = if (soft) 24f else 60f
    // 柔光顶端在夜色纸下还会叠白光，薄底需能压住整页亮色插图。
    val readerTintAlpha = if (soft) 0.75f else 0.80f
    val readerSheetBlur = if (soft) 20.dp else 30.dp
    val readerSliderBlur = if (soft) 16.dp else 24.dp
    val tocBlur = readerSliderBlur
    // 目录保留两层独立取样，避免在翻页和滚动时合成整屏。
    val tocDownscale = 4f
    val coverRadius = if (soft) 14.dp else 20.dp
}

internal const val POPUP_PANEL_ALPHA = 0.94f

internal fun popupPanelAlpha(style: PopupStyle): Float = when (style) {
    PopupStyle.SOFT_GLASS -> 0.90f
    PopupStyle.GLASS -> POPUP_PANEL_ALPHA
    PopupStyle.SOLID -> 1f
}
