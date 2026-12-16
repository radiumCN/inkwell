package com.radium.inkwell.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.theme.AppThemes
import kotlin.math.abs
import kotlin.math.ceil
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.squircle.addSquircleRect
import top.yukonga.miuix.kmp.squircle.isSquircleEnabled
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.Colors

/**
 * 弹层视觉风格：全站底部面板、对话框、弹出选择菜单与阅读设置面板统一跟随此设置。
 * - [GLASS]：同窗口 1/6 降采样烘焙磨砂玻璃（系统不支持或关闭模糊时自动降级为实色）；
 * - [SOLID]：纯实色卡片风格，不启用实时模糊。
 */
enum class PopupStyle(val label: String) {
    GLASS("磨砂玻璃"),
    SOLID("实色卡片"),
}

/** 当前生效的用户弹层风格偏好，由 [MainActivity] 从 [AppPrefs] 注入。 */
internal val LocalPopupStyle = compositionLocalOf { PopupStyle.GLASS }

/**
 * 同窗口弹层（[AppBottomSheet]、[AppAlertDialog]、[AppDropdownMenu]）取样的页面图层。
 *
 * 由 [AppScaffold] 复用它已经为顶栏录制的 [LayerBackdrop] 提供：不开第二份录制层，平时滑动零额外开销。
 * 弹层若声明在 `AppScaffold` 外部（页面尾部的兄弟节点），经 [ScreenOverlayHost] 的 [OverlayBackdropRegistry]
 * 拿到同一页的图层并渲染到该页顶部的 [MiuixPopupUtils.MiuixPopupHost]。
 * 弹层进门后会把两处都清成 null，嵌套在面板里的第二层弹窗 / 下拉菜单退回独立窗口（`Window*`）叠在上面。
 * null 时（Android 12 及以下、WebView 页、阅读页未注册或系统关闭模糊）直接走原有 `Window*` 路径。
 */
internal val LocalOverlayBackdrop = compositionLocalOf<LayerBackdrop?> { null }

/** [LocalOverlayBackdrop] 所在页面的画布底色，用于录制降采样模糊图层前垫底，避免边缘渗黑。 */
internal val LocalOverlayPageColor = compositionLocalOf { Color.Unspecified }

@Stable
internal class OverlayBackdropRegistry {
    var backdrop: LayerBackdrop? by mutableStateOf(null)
    var pageColor: Color by mutableStateOf(Color.Unspecified)
}

internal val LocalOverlayBackdropRegistry = staticCompositionLocalOf<OverlayBackdropRegistry?> { null }

/**
 * 每个导航页（NavEntry）自带的同窗口弹层宿主：借助 Miuix 空壳 [Scaffold] 挂载当前页的 `MiuixPopupHost`，
 * 页面里的 [AppScaffold] 把自己的取样图层登记进 [OverlayBackdropRegistry]，写在 `AppScaffold` 外面的兄弟
 * [AppBottomSheet] / [AppAlertDialog] 即可在同一窗口局部磨砂取样，且严格隔离在当前页面内。
 */
@Composable
internal fun ScreenOverlayHost(content: @Composable () -> Unit) {
    val registry = remember { OverlayBackdropRegistry() }
    CompositionLocalProvider(LocalOverlayBackdropRegistry provides registry) {
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0),
        ) { _ ->
            content()
        }
    }
}

@Composable
internal fun currentOverlayBackdrop(): LayerBackdrop? =
    LocalOverlayBackdrop.current ?: LocalOverlayBackdropRegistry.current?.backdrop

@Composable
internal fun currentOverlayPageColor(): Color {
    val local = LocalOverlayPageColor.current
    if (local != Color.Unspecified) return local
    return LocalOverlayBackdropRegistry.current?.pageColor ?: Color.Unspecified
}

/**
 * 弹层处于同窗口磨砂玻璃态时向子组件透传的视觉上下文：
 * - 面板标题栏的 × / ✓ 图标按钮画成半透玻璃圆；
 * - 分组卡（[SettingCard]）叠加一层极细的玻璃高光边；
 * - 对话框的 [SecondaryButton] 换成半透玻璃胶囊。
 */
@Immutable
internal data class PopupGlassStyle(
    val dark: Boolean,
    val readablePrimary: Color,
    val innerCardColor: Color,
    val innerCardBorder: Color,
    val pillButtonColor: Color,
    val pillButtonBorder: Color,
    val actionCircleColor: Color,
    val actionCircleBorder: Color,
)

internal val LocalPopupGlass = staticCompositionLocalOf<PopupGlassStyle?> { null }

/**
 * 同窗口磨砂玻璃表面：按 1/6 分辨率（像素量 1/36）单次录制 [backdrop] 并将模糊结果烘焙进静态离屏
 * `GraphicsLayer`；进退场动画与内部列表滚动期间不再触发逐帧重绘或重复执行 `BlurEffect`，由硬件层直接合成。
 *
 * - [bottomDocked] 为 true（底部面板）时按落定位置计算取样偏移，避免进退场平移期间逐帧失效 `squircleClip` 与子树；
 * - [bottomDocked] 为 false（对话框、弹出菜单）时按布局锚点定位，原位缩放/淡入同样零逐帧重绘；
 * - 取样图层或坐标不可用（例如极速退出或转屏重建瞬间）时立即退回不透明 [tintColor]，不闪黑也不崩溃。
 */
@Composable
internal fun Modifier.popupGlassSurface(
    backdrop: LayerBackdrop,
    pageColor: Color,
    tintColor: Color,
    inkColor: Color,
    topAlpha: Float,
    bottomAlpha: Float,
    blurRadius: Dp,
    topCornerRadius: Dp,
    bottomCornerRadius: Dp,
    dark: Boolean,
    bottomDocked: Boolean = false,
): Modifier {
    val rawSample = rememberGraphicsLayer()
    val bakedSample = rememberGraphicsLayer()
    var anchorOffset by remember { mutableStateOf(Offset.Unspecified) }
    val squircleEnabled = isSquircleEnabled()
    val rimTop = Color.White.copy(alpha = if (dark) GLASS_RIM_TOP_DARK else GLASS_RIM_TOP_LIGHT)
    val rimBottom = if (bottomCornerRadius == 0.dp) {
        Color.Transparent
    } else {
        Color.White.copy(alpha = if (dark) GLASS_RIM_BOTTOM_DARK else GLASS_RIM_BOTTOM_LIGHT)
    }
    return this
        .squircleClip(
            topStart = topCornerRadius,
            topEnd = topCornerRadius,
            bottomEnd = bottomCornerRadius,
            bottomStart = bottomCornerRadius,
        )
        .then(
            if (bottomDocked) {
                Modifier
            } else {
                Modifier.onGloballyPositioned { coords ->
                    val bCoords = backdrop.backdropCoordinates
                    if (coords.isAttached && bCoords?.isAttached == true) {
                        val next = bCoords.localPositionOf(coords, Offset.Zero)
                        val prev = anchorOffset
                        if (prev == Offset.Unspecified ||
                            abs(next.x - prev.x) > 1f ||
                            abs(next.y - prev.y) > 1f
                        ) {
                            anchorOffset = next
                        }
                    }
                }
            },
        )
        .drawWithCache {
            val topVeil = tintColor.copy(alpha = topAlpha)
            val bottomVeil = tintColor.copy(alpha = bottomAlpha)
            val veilBrush = Brush.verticalGradient(listOf(topVeil, bottomVeil))
            val outline = Path().apply {
                addSquircleRect(
                    width = size.width,
                    height = size.height,
                    cornerRadius = topCornerRadius.toPx(),
                    squircleEnabled = squircleEnabled,
                )
            }
            val rimEndY = if (bottomCornerRadius == 0.dp) {
                (size.height * 0.45f).coerceAtLeast(1f)
            } else {
                size.height.coerceAtLeast(1f)
            }
            val rimBrush = Brush.verticalGradient(listOf(rimTop, rimBottom), endY = rimEndY)
            val rimStroke = Stroke(width = Dimens.strokeThick.toPx())
            // 浅色主题在白卡或浅灰画布上补一道随主题墨色的清晰发丝外框，让磨砂浮卡与同色系底面轮廓分明。
            val outerEdgeColor = if (dark) Color.Transparent else inkColor.copy(alpha = 0.12f)
            val outerEdgeStroke = Stroke(width = Dimens.strokeThin.toPx())
            val sampleBlurPx = blurRadius.toPx() / POPUP_GLASS_DOWNSCALE
            val fillPage = if (pageColor != Color.Unspecified) pageColor else tintColor
            var recordedSize = IntSize.Zero

            onDrawWithContent {
                val backdropCoords = backdrop.backdropCoordinates
                val cachedOffset = anchorOffset
                val canSample = backdropCoords?.isAttached == true &&
                    backdropCoords.size.width > 0 && backdropCoords.size.height > 0 &&
                    size.width > 0f && size.height > 0f &&
                    (bottomDocked || cachedOffset != Offset.Unspecified)
                if (canSample) {
                    val bSize = backdropCoords.size
                    if (recordedSize != bSize) {
                        val sampleSize = IntSize(
                            ceil(bSize.width / POPUP_GLASS_DOWNSCALE).toInt().coerceAtLeast(1),
                            ceil(bSize.height / POPUP_GLASS_DOWNSCALE).toInt().coerceAtLeast(1),
                        )
                        rawSample.renderEffect = BlurEffect(sampleBlurPx, sampleBlurPx, TileMode.Clamp)
                        rawSample.record(density = this, layoutDirection = layoutDirection, size = sampleSize) {
                            drawRect(fillPage)
                            scale(1f / POPUP_GLASS_DOWNSCALE, 1f / POPUP_GLASS_DOWNSCALE, pivot = Offset.Zero) {
                                drawLayer(backdrop.graphicsLayer)
                            }
                        }
                        // 将带 RenderEffect 的图层烘焙进无滤镜的静态离屏层，后续子控件交互或滚动不再重复跑模糊着色器。
                        bakedSample.compositingStrategy = CompositingStrategy.Offscreen
                        bakedSample.record(density = this, layoutDirection = layoutDirection, size = sampleSize) {
                            drawLayer(rawSample)
                        }
                        recordedSize = bSize
                    }
                    val offset = if (bottomDocked) {
                        Offset(
                            x = ((bSize.width - size.width) / 2f).coerceAtLeast(0f),
                            y = (bSize.height - size.height).coerceAtLeast(0f),
                        )
                    } else {
                        cachedOffset
                    }
                    translate(-offset.x, -offset.y) {
                        scale(POPUP_GLASS_DOWNSCALE, POPUP_GLASS_DOWNSCALE, pivot = Offset.Zero) {
                            drawLayer(bakedSample)
                        }
                    }
                    drawRect(veilBrush)
                } else {
                    drawRect(tintColor)
                }
                drawContent()
                drawPath(outline, rimBrush, style = rimStroke)
                if (outerEdgeColor.alpha > 0f) {
                    drawPath(outline, outerEdgeColor, style = outerEdgeStroke)
                }
            }
        }
}

/** 玻璃弹层的最差底色：顶部最薄那一层 [topAlpha] 压在反色纯底（浅色纯黑、深色纯白）上。 */
internal fun overlayGlassFloor(baseColor: Color, topAlpha: Float, dark: Boolean): Color {
    val under = if (dark) Color.White else Color.Black
    return baseColor.copy(alpha = topAlpha).compositeOver(under)
}

/**
 * 磨砂玻璃弹层上的文字与控件配色：把半透明说明色先合成到实底再经 [AppThemes.readableOn] 推算，
 * 并同时兼顾磨砂外底与提亮内卡的最差底色（深色模式下内卡更亮、浅色模式下外底更暗），
 * 保证直接落在玻璃面和内卡上的标题、说明、分组小标题、脚注与文字按钮在全部预设下 ≥ 4.5:1。
 */
internal fun glassAdjustedScheme(scheme: Colors, baseColor: Color, topAlpha: Float, dark: Boolean): Colors {
    val hardestFloor = hardestGlassFloor(scheme, baseColor, topAlpha, dark)
    fun readable(color: Color): Color {
        val opaque = if (color.alpha < 1f) color.compositeOver(hardestFloor) else color
        return AppThemes.readableOn(opaque, hardestFloor)
    }
    val onSurface = readable(scheme.onSurface)
    val secondary = readable(scheme.onSurfaceSecondary)
    val summary = readable(scheme.onSurfaceVariantSummary)
    val bgVariant = readable(scheme.onBackgroundVariant)
    val error = readable(scheme.error)
    // 保留 primary 原色，让 Switch / Checkbox / PrimaryButton 保持鲜亮的强调色；
    // 直接落在玻璃底上的文字按钮（AppTextButton）读 PopupGlassStyle.readablePrimary 保对比度。
    return scheme.copy(
        onSurface = onSurface,
        onBackground = onSurface,
        onSurfaceSecondary = secondary,
        onSurfaceVariantSummary = summary,
        onBackgroundVariant = bgVariant,
        error = error,
    )
}

internal fun hardestGlassFloor(scheme: Colors, baseColor: Color, topAlpha: Float, dark: Boolean): Color {
    val glassFloor = overlayGlassFloor(baseColor, topAlpha, dark)
    val cardFloor = glassInnerCardColor(scheme, baseColor, dark).compositeOver(glassFloor)
    // 深色下底越亮越难读，浅色下底越暗越难读：取更苛刻的一侧作基准。
    return if (dark) {
        if (cardFloor.luminance() >= glassFloor.luminance()) cardFloor else glassFloor
    } else {
        if (cardFloor.luminance() <= glassFloor.luminance()) cardFloor else glassFloor
    }
}

/**
 * 磨砂玻璃弹层内的提亮卡片与玻璃按钮样式：
 * - 浅色：在透色磨砂底上铺一层更亮的半透明卡片色（84%），配白色细高光边；
 * - 深色：取比面板底亮一档的半透明内卡（[sheetCardColor] 78%），配柔和白边。
 * 内卡叠加在玻璃最差底色上后，卡片正文与摘要小字的对比度均在 `SheetCardTest` / `CoverGlassTest` 中锁死 ≥ 4.5:1。
 */
internal fun popupGlassStyle(scheme: Colors, panelColor: Color, topAlpha: Float, dark: Boolean): PopupGlassStyle {
    val innerCard = glassInnerCardColor(scheme, panelColor, dark)
    val floor = hardestGlassFloor(scheme, panelColor, topAlpha, dark)
    return PopupGlassStyle(
        dark = dark,
        readablePrimary = AppThemes.readableOn(scheme.primary, floor),
        innerCardColor = innerCard,
        innerCardBorder = Color.White.copy(alpha = if (dark) 0.14f else 0.88f),
        pillButtonColor = if (dark) {
            sheetCardColor(scheme, panelColor).copy(alpha = GLASS_PILL_ALPHA_DARK)
        } else {
            sheetCardColor(scheme, panelColor).copy(alpha = GLASS_PILL_ALPHA_LIGHT)
        },
        pillButtonBorder = if (dark) {
            Color.White.copy(alpha = 0.16f)
        } else {
            scheme.onSurface.copy(alpha = 0.08f)
        },
        actionCircleColor = if (dark) {
            Color.White.copy(alpha = 0.12f)
        } else {
            Color.White.copy(alpha = 0.72f)
        },
        actionCircleBorder = Color.White.copy(alpha = if (dark) 0.18f else 0.90f),
    )
}

/** 玻璃面板里内卡（[SettingGroup] / [CardViewport] / 对话框选项块）的底色。 */
internal fun glassInnerCardColor(scheme: Colors, panelColor: Color, dark: Boolean): Color =
    if (dark) {
        sheetCardColor(scheme, panelColor).copy(alpha = GLASS_INNER_CARD_ALPHA_DARK)
    } else {
        scheme.surfaceContainer.copy(alpha = GLASS_INNER_CARD_ALPHA_LIGHT)
    }

/** 面板 / 对话框 / 弹出菜单各自在玻璃态下的背景压暗：随主题墨色保持底层清晰，只给层级分隔。 */
internal fun sheetGlassScrim(dark: Boolean, inkColor: Color): Color =
    if (dark) Color.Black.copy(alpha = 0.18f) else inkColor.copy(alpha = 0.06f)

internal fun dialogGlassScrim(dark: Boolean, inkColor: Color): Color =
    if (dark) Color.Black.copy(alpha = 0.34f) else inkColor.copy(alpha = 0.12f)

internal fun menuGlassScrim(dark: Boolean, inkColor: Color): Color =
    if (dark) Color.Black.copy(alpha = 0.16f) else inkColor.copy(alpha = 0.07f)

/**
 * 悬浮玻璃弹层（对话框、弹出菜单）的外部柔和投影：用 [ClipOp.Difference] 将投影严格裁切在轮廓外侧，
 * 避免 Android 标准 `Modifier.shadow` 透过半透明玻璃内部把面板压暗发灰；投影色随主题 [inkColor] 走。
 */
@Composable
internal fun Modifier.glassOuterShadow(
    cornerRadius: Dp,
    dark: Boolean,
    inkColor: Color,
    elevation: Dp = 18.dp,
): Modifier {
    val squircleEnabled = isSquircleEnabled()
    return drawWithCache {
        val radiusPx = cornerRadius.toPx()
        val blurPx = elevation.toPx()
        val offsetY = (elevation * 0.35f).toPx()
        val outline = Path().apply {
            addSquircleRect(
                width = size.width,
                height = size.height,
                cornerRadius = radiusPx,
                squircleEnabled = squircleEnabled,
            )
        }
        val androidPath = android.graphics.Path().apply {
            addRoundRect(
                0f,
                offsetY,
                size.width,
                size.height + offsetY,
                radiusPx,
                radiusPx,
                android.graphics.Path.Direction.CW,
            )
        }
        val shadowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.FILL
            color = (if (dark) Color.Black.copy(alpha = 0.42f) else inkColor.copy(alpha = 0.14f)).toArgb()
            maskFilter = android.graphics.BlurMaskFilter(blurPx, android.graphics.BlurMaskFilter.Blur.NORMAL)
        }
        onDrawBehind {
            clipPath(outline, ClipOp.Difference) {
                drawIntoCanvas { canvas ->
                    canvas.nativeCanvas.drawPath(androidPath, shadowPaint)
                }
            }
        }
    }
}

internal fun sheetGlassTopAlpha(dark: Boolean): Float = if (dark) SHEET_GLASS_TOP_DARK else SHEET_GLASS_TOP_LIGHT
internal fun sheetGlassBottomAlpha(dark: Boolean): Float = if (dark) SHEET_GLASS_BOTTOM_DARK else SHEET_GLASS_BOTTOM_LIGHT
internal fun dialogGlassTopAlpha(dark: Boolean): Float = if (dark) DIALOG_GLASS_TOP_DARK else DIALOG_GLASS_TOP_LIGHT
internal fun dialogGlassBottomAlpha(dark: Boolean): Float = if (dark) DIALOG_GLASS_BOTTOM_DARK else DIALOG_GLASS_BOTTOM_LIGHT
internal fun menuGlassTopAlpha(dark: Boolean): Float = if (dark) MENU_GLASS_TOP_DARK else MENU_GLASS_TOP_LIGHT
internal fun menuGlassBottomAlpha(dark: Boolean): Float = if (dark) MENU_GLASS_BOTTOM_DARK else MENU_GLASS_BOTTOM_LIGHT

/** 1/6 降采样录制，像素量降到 1/36，对重度磨砂视觉无损同时大幅降低首帧 GPU 填充率开销。 */
private const val POPUP_GLASS_DOWNSCALE = 6f

internal val POPUP_GLASS_BLUR_LARGE = 36.dp
internal val POPUP_GLASS_BLUR_MENU = 16.dp

// 浅色顶底：0.64 保证最差纯黑底下正文 ≥ 4.5:1（高于 CoverGlass CARD_VEIL_LIGHT=0.55），同时保持通透；
// 深色顶底：0.76 保证最差纯白底下正文 ≥ 4.5:1（高于 CoverGlass CARD_VEIL_DARK=0.75），暗封面下仍透出柔和色晕。
internal const val SHEET_GLASS_TOP_LIGHT = 0.64f
internal const val SHEET_GLASS_BOTTOM_LIGHT = 0.82f
internal const val SHEET_GLASS_TOP_DARK = 0.76f
internal const val SHEET_GLASS_BOTTOM_DARK = 0.86f

internal const val DIALOG_GLASS_TOP_LIGHT = 0.66f
internal const val DIALOG_GLASS_BOTTOM_LIGHT = 0.84f
internal const val DIALOG_GLASS_TOP_DARK = 0.76f
internal const val DIALOG_GLASS_BOTTOM_DARK = 0.86f

// 弹出菜单常直接浮在纯白设置卡上方：浅色采用更轻的 0.56~0.68 叠色与 16dp 模糊，让底下的图标与文字清晰透出磨砂轮廓。
internal const val MENU_GLASS_TOP_LIGHT = 0.56f
internal const val MENU_GLASS_BOTTOM_LIGHT = 0.68f
internal const val MENU_GLASS_TOP_DARK = 0.75f
internal const val MENU_GLASS_BOTTOM_DARK = 0.82f

internal const val GLASS_INNER_CARD_ALPHA_LIGHT = 0.84f
internal const val GLASS_INNER_CARD_ALPHA_DARK = 0.78f
internal const val GLASS_PILL_ALPHA_LIGHT = 0.78f
internal const val GLASS_PILL_ALPHA_DARK = 0.78f

private const val GLASS_RIM_TOP_LIGHT = 0.94f
private const val GLASS_RIM_BOTTOM_LIGHT = 0.32f
private const val GLASS_RIM_TOP_DARK = 0.30f
private const val GLASS_RIM_BOTTOM_DARK = 0.06f

internal fun isDarkTheme(scheme: Colors): Boolean = scheme.surface.luminance() < 0.5f
