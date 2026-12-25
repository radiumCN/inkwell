package com.radium.inkwell.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.theme.AppShapes
import kotlin.math.abs
import kotlin.math.ceil
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.material.GlassStyles
import top.yukonga.miuix.kmp.material.ShaderBrushCache
import top.yukonga.miuix.kmp.material.drawGlassEdge
import top.yukonga.miuix.kmp.material.drawGlassRim
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.squircle.addSquircleRect
import top.yukonga.miuix.kmp.squircle.isSquircleEnabled
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.Colors

/**
 * 弹层视觉风格：全站底部面板、对话框、弹出选择菜单与阅读设置面板统一跟随此设置。
 * - [SOFT_GLASS]：Miuix 柔光通透玻璃（轻透模糊 + 漫反射柔光 + AGSL 光学折射边光，同窗口能力可用时保持玻璃）；
 * - [GLASS]：同窗口 1/6 降采样烘焙磨砂玻璃（同窗口能力可用时保持玻璃）；
 * - [SOLID]：纯实色卡片风格，不启用实时模糊。
 *
 * 系统关闭跨窗口模糊时，独立窗口弹层自动使用实色窗口，同窗口弹层仍可使用上面两档材质。
 */
enum class PopupStyle(val label: String) {
    SOFT_GLASS("柔光玻璃"),
    GLASS("磨砂玻璃"),
    SOLID("实色卡片"),
    ;

    val usesGlass: Boolean get() = this != SOLID
    val isSoftGlass: Boolean get() = this == SOFT_GLASS
}

/** 经设备能力、系统开关与当前页面约束解析后的有效材质。 */
internal val LocalPopupStyle = compositionLocalOf { PopupStyle.SOLID }

/**
 * 同窗口弹层（[AppBottomSheet]、[AppAlertDialog]、[AppDropdownMenu]）取样的页面图层。
 *
 * 由 [AppScaffold] 复用它已经为顶栏录制的 [LayerBackdrop] 提供：不开第二份录制层，平时滑动零额外开销。
 * 弹层若声明在 `AppScaffold` 外部（页面尾部的兄弟节点），经 [ScreenOverlayHost] 的 [OverlayBackdropRegistry]
 * 拿到同一页的图层并渲染到该页顶部的 [MiuixPopupUtils.MiuixPopupHost]。
 * 弹层进门后会把两处都清成 null，嵌套在面板里的第二层弹窗 / 下拉菜单退回独立窗口（`Window*`）叠在上面。
 * null 时（Android 12 及以下、WebView 页或阅读页未注册）直接走原有 `Window*` 路径。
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
    /** 弹层外底和内卡中最影响文字对比度的底色，供在其上继续叠色的组件使用。 */
    val hardestFloor: Color,
    val readablePrimary: Color,
    /** 弹层调对比度前的原始 error 语义色，供红色标签胶囊等叠加底色/描边保留鲜明色相。 */
    val rawError: Color,
    val innerCardColor: Color,
    val innerCardBorder: Color,
    val pillButtonColor: Color,
    val pillButtonBorder: Color,
    val actionCircleColor: Color,
    val actionCircleBorder: Color,
)

internal val LocalPopupGlass = staticCompositionLocalOf<PopupGlassStyle?> { null }

/** 玻璃底部面板标题栏的图标按钮样式标记：仅由 [AppIconButton] 消费，文字按钮或空槽不会画出孤立玻璃圆。 */
internal val LocalSheetGlassActionStyle = staticCompositionLocalOf<PopupGlassStyle?> { null }

/**
 * 沿 squircle 轮廓在**内容之后**描边：Miuix 的 `Modifier.squircleBorder` 画在内容底下（`onDrawBehind`），
 * 挂在 `Card` / `Button` / `TextField` 外层时会被组件自身的实心或半透明填充盖住；
 * 此修饰符用 `onDrawWithContent { drawContent(); drawPath(...) }`，保证细边清晰浮在最上层。
 */
@Composable
internal fun Modifier.squircleOverlayBorder(
    width: Dp,
    color: Color,
    cornerRadius: Dp,
): Modifier {
    val squircleEnabled = isSquircleEnabled()
    return drawWithCache {
        val strokePx = width.toPx()
        val inset = strokePx / 2f
        val innerW = (size.width - strokePx).coerceAtLeast(0f)
        val innerH = (size.height - strokePx).coerceAtLeast(0f)
        val innerR = (cornerRadius.toPx() - inset).coerceAtLeast(0f)
        val path = Path().apply {
            if (innerW > 0f && innerH > 0f) {
                addSquircleRect(
                    width = innerW,
                    height = innerH,
                    cornerRadius = innerR,
                    squircleEnabled = squircleEnabled,
                )
            }
        }
        val stroke = Stroke(width = strokePx)
        onDrawWithContent {
            drawContent()
            if (color.alpha > 0f && strokePx > 0f && innerW > 0f && innerH > 0f) {
                translate(inset, inset) {
                    drawPath(path, color, style = stroke)
                }
            }
        }
    }
}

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
    backdrop: LayerBackdrop?,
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
    softGlass: Boolean = false,
    opacity: () -> Float = { 1f },
    contentRevision: Any? = null,
): Modifier {
    // 已显示的同窗口浮层不能因降级而更换宿主，否则 Miuix 无法完成退场回调。
    val clipped = squircleClip(
        topStart = topCornerRadius, topEnd = topCornerRadius,
        bottomStart = bottomCornerRadius, bottomEnd = bottomCornerRadius,
    )
    if (backdrop == null) return clipped.background(tintColor)
    val rawSample = rememberGraphicsLayer()
    val bakedSample = rememberGraphicsLayer()
    var anchorOffset by remember { mutableStateOf(Offset.Unspecified) }
    val squircleEnabled = isSquircleEnabled()
    val downscale = glassMaterial(softGlass).downscale
    val rimTop = Color.White.copy(
        alpha = when {
            softGlass && dark -> SOFT_GLASS_RIM_TOP_DARK
            softGlass -> SOFT_GLASS_RIM_TOP_LIGHT
            dark -> GLASS_RIM_TOP_DARK
            else -> GLASS_RIM_TOP_LIGHT
        },
    )
    val rimBottom = if (bottomCornerRadius == 0.dp) {
        Color.Transparent
    } else {
        Color.White.copy(
            alpha = when {
                softGlass && dark -> SOFT_GLASS_RIM_BOTTOM_DARK
                softGlass -> SOFT_GLASS_RIM_BOTTOM_LIGHT
                dark -> GLASS_RIM_BOTTOM_DARK
                else -> GLASS_RIM_BOTTOM_LIGHT
            },
        )
    }
    val useMiuixOpticalRim = softGlass && isRenderEffectSupported()
    val opticalEdge = if (useMiuixOpticalRim) {
        Modifier.softGlassEdge(
            tintColor, topCornerRadius, dark, bottomCornerRadius,
            glow = false, compact = topCornerRadius <= AppShapes.radiusPopup, opacity = opacity,
        )
    } else {
        Modifier
    }

    return clipped
        .then(opticalEdge)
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
            val softGlowBrush = if (softGlass) softGlowBrush(dark, size.height) else null
            val topR = topCornerRadius.toPx()
            val bottomR = bottomCornerRadius.toPx()
            val outline = Path().apply {
                addSquircleRect(
                    width = size.width,
                    height = size.height,
                    topLeft = topR,
                    topRight = topR,
                    bottomRight = bottomR,
                    bottomLeft = bottomR,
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
            val outerEdgeColor = if (dark) {
                if (softGlass) Color.White.copy(alpha = 0.14f) else Color.Transparent
            } else {
                inkColor.copy(alpha = if (softGlass) 0.08f else 0.12f)
            }
            val outerEdgeStroke = Stroke(width = Dimens.strokeThin.toPx())
            val sampleBlurPx = blurRadius.toPx() / downscale
            val fillPage = if (pageColor != Color.Unspecified) pageColor else tintColor
            var recordedSize = IntSize.Zero
            var recordedRevision: Any? = null

            onDrawWithContent {
                val alpha = opacity().coerceIn(0f, 1f)
                if (alpha == 0f) {
                    drawContent()
                    return@onDrawWithContent
                }
                val backdropCoords = backdrop.backdropCoordinates
                val cachedOffset = anchorOffset
                val canSample = backdropCoords?.isAttached == true &&
                    backdropCoords.size.width > 0 && backdropCoords.size.height > 0 &&
                    size.width > 0f && size.height > 0f &&
                    (bottomDocked || cachedOffset != Offset.Unspecified)
                if (canSample) {
                    val bSize = backdropCoords.size
                    if (recordedSize != bSize || recordedRevision != contentRevision) {
                        val sampleSize = IntSize(
                            ceil(bSize.width / downscale).toInt().coerceAtLeast(1),
                            ceil(bSize.height / downscale).toInt().coerceAtLeast(1),
                        )
                        rawSample.renderEffect = BlurEffect(sampleBlurPx, sampleBlurPx, TileMode.Clamp)
                        rawSample.record(density = this, layoutDirection = layoutDirection, size = sampleSize) {
                            drawRect(fillPage)
                            scale(1f / downscale, 1f / downscale, pivot = Offset.Zero) {
                                drawLayer(backdrop.graphicsLayer)
                            }
                        }
                        // 将带 RenderEffect 的图层烘焙进无滤镜的静态离屏层，后续子控件交互或滚动不再重复跑模糊着色器。
                        bakedSample.compositingStrategy = CompositingStrategy.Offscreen
                        bakedSample.record(density = this, layoutDirection = layoutDirection, size = sampleSize) {
                            drawLayer(rawSample)
                        }
                        recordedSize = bSize
                        recordedRevision = contentRevision
                    }
                    val offset = if (bottomDocked) {
                        Offset(
                            x = ((bSize.width - size.width) / 2f).coerceAtLeast(0f),
                            y = (bSize.height - size.height).coerceAtLeast(0f),
                        )
                    } else {
                        cachedOffset
                    }
                    bakedSample.alpha = alpha
                    translate(-offset.x, -offset.y) {
                        scale(downscale, downscale, pivot = Offset.Zero) {
                            drawLayer(bakedSample)
                        }
                    }
                    drawRect(veilBrush, alpha = alpha)
                    if (softGlowBrush != null) {
                        drawRect(softGlowBrush, alpha = alpha)
                    }
                } else {
                    drawRect(tintColor, alpha = alpha)
                }
                drawContent()
                if (!useMiuixOpticalRim) {
                    drawPath(outline, rimBrush, alpha = alpha, style = rimStroke)
                }
                if (outerEdgeColor.alpha > 0f) {
                    drawPath(outline, outerEdgeColor, alpha = alpha, style = outerEdgeStroke)
                }
            }
        }
}

/** 玻璃弹层的最差底色：顶部最薄那一层 [topAlpha] 压在反色纯底（浅色纯黑、深色纯白）上。 */
internal fun overlayGlassFloor(baseColor: Color, topAlpha: Float, dark: Boolean, soft: Boolean = false): Color {
    val under = if (dark) Color.White else Color.Black
    val veil = baseColor.copy(alpha = topAlpha).compositeOver(under)
    // 柔光弹层在薄底上方叠白光，深色主题的最坏情况还要算上顶部最大亮度。
    return if (soft && dark) Color.White.copy(alpha = softGlowAlpha(dark)).compositeOver(veil) else veil
}

private fun popupContrast(scheme: Colors, panel: Color, topAlpha: Float, dark: Boolean, soft: Boolean) =
    GlassContrast.over(panel.copy(alpha = topAlpha), dark, soft, glassInnerCardColor(scheme, panel, dark, soft))

/** 阅读器的内置标题在宿主上绘制。兼顾内卡、顶端柔光、黑白取样及降级时的原色面板。 */
internal fun popupTitleColor(
    scheme: Colors,
    panel: Color,
    topAlpha: Float,
    dark: Boolean,
    soft: Boolean,
): Color? = popupContrast(scheme, panel, topAlpha, dark, soft)?.readable(scheme.onSurface)

internal class PopupGlassPalette(val colors: Colors, val style: PopupGlassStyle)

/** Miuix 会原地更新 Colors。面板和对话框一起跟踪所有读取的槽位，避免纸色变化后内卡仍用旧色。 */
@Composable
internal fun rememberPopupGlassPalette(
    scheme: Colors,
    panel: Color,
    topAlpha: Float,
    dark: Boolean,
    soft: Boolean,
): PopupGlassPalette? = remember(scheme, panel, topAlpha, dark, soft) {
    derivedStateOf { popupGlassPalette(scheme, panel, topAlpha, dark, soft) }
}.value

internal fun popupGlassPalette(
    scheme: Colors,
    panel: Color,
    topAlpha: Float,
    dark: Boolean,
    soft: Boolean = false,
): PopupGlassPalette? {
    val contrast = popupContrast(scheme, panel, topAlpha, dark, soft) ?: return null
    return PopupGlassPalette(
        glassAdjustedScheme(scheme, contrast),
        popupGlassStyle(scheme, panel, dark, soft, contrast),
    )
}

/** 主题槽位、文字按钮和内卡共用同一组对比度边界，实心按钮保留原来的强调色。 */
private fun glassAdjustedScheme(scheme: Colors, contrast: GlassContrast): Colors {
    fun readable(color: Color) = contrast.readable(color)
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
        onSurfaceVariantActions = summary,
        onSurfaceContainer = readable(scheme.onSurfaceContainer),
        onSurfaceContainerVariant = readable(scheme.onSurfaceContainerVariant),
        onBackgroundVariant = bgVariant,
        error = error,
    )
}

/**
 * 磨砂/柔光玻璃弹层内的提亮卡片与玻璃按钮样式：
 * - 浅色：在透色玻璃底上铺一层半透明卡片色（磨砂 84% / 柔光 70%），配白色细高光边；
 * - 深色：取比面板底亮一档的半透明内卡（[sheetCardColor] 磨砂 78% / 柔光 64%），配柔和白边。
 * 内卡叠加在玻璃最差底色上后，卡片正文与摘要小字的对比度均在 `SheetCardTest` / `CoverGlassTest` 中锁死 ≥ 4.5:1。
 */
internal fun popupGlassStyle(
    scheme: Colors,
    panelColor: Color,
    dark: Boolean,
    soft: Boolean,
    contrast: GlassContrast,
): PopupGlassStyle {
    val innerCard = glassInnerCardColor(scheme, panelColor, dark, soft)
    return PopupGlassStyle(
        dark = dark,
        hardestFloor = contrast.floor,
        readablePrimary = contrast.readable(scheme.primary),
        rawError = scheme.error,
        innerCardColor = innerCard,
        innerCardBorder = Color.White.copy(
            alpha = when {
                soft && dark -> 0.22f
                soft -> 0.94f
                dark -> 0.14f
                else -> 0.88f
            },
        ),
        pillButtonColor = if (dark) {
            sheetCardColor(scheme, panelColor).copy(alpha = if (soft) SOFT_GLASS_PILL_ALPHA_DARK else GLASS_PILL_ALPHA_DARK)
        } else {
            sheetCardColor(scheme, panelColor).copy(alpha = if (soft) SOFT_GLASS_PILL_ALPHA_LIGHT else GLASS_PILL_ALPHA_LIGHT)
        },
        pillButtonBorder = if (dark) {
            Color.White.copy(alpha = if (soft) 0.22f else 0.16f)
        } else {
            if (soft) Color.White.copy(alpha = 0.85f) else scheme.onSurface.copy(alpha = 0.08f)
        },
        actionCircleColor = if (dark) {
            Color.White.copy(alpha = if (soft) 0.16f else 0.12f)
        } else {
            Color.White.copy(alpha = if (soft) 0.64f else 0.72f)
        },
        actionCircleBorder = Color.White.copy(alpha = if (dark) (if (soft) 0.26f else 0.18f) else 0.94f),
    )
}

/** 玻璃面板里内卡（[SettingGroup] / [CardViewport] / 对话框选项块）的底色。 */
internal fun glassInnerCardColor(
    scheme: Colors,
    panelColor: Color,
    dark: Boolean,
    soft: Boolean = false,
): Color =
    if (dark) {
        sheetCardColor(scheme, panelColor).copy(alpha = if (soft) SOFT_GLASS_INNER_CARD_ALPHA_DARK else GLASS_INNER_CARD_ALPHA_DARK)
    } else {
        scheme.surfaceContainer.copy(alpha = if (soft) SOFT_GLASS_INNER_CARD_ALPHA_LIGHT else GLASS_INNER_CARD_ALPHA_LIGHT)
    }

/** 面板 / 对话框 / 弹出菜单各自在玻璃态下的背景压暗：随主题墨色保持底层清晰，只给层级分隔。 */
internal fun sheetGlassScrim(dark: Boolean, inkColor: Color): Color =
    if (dark) Color.Black.copy(alpha = 0.18f) else inkColor.copy(alpha = 0.06f)

internal fun dialogGlassScrim(dark: Boolean, inkColor: Color): Color =
    if (dark) Color.Black.copy(alpha = 0.34f) else inkColor.copy(alpha = 0.12f)

internal fun menuGlassScrim(dark: Boolean, inkColor: Color): Color =
    if (dark) Color.Black.copy(alpha = 0.16f) else inkColor.copy(alpha = 0.07f)

internal fun sheetGlassTopAlpha(dark: Boolean, soft: Boolean = false): Float = when {
    soft && dark -> SOFT_SHEET_GLASS_TOP_DARK
    soft -> SOFT_SHEET_GLASS_TOP_LIGHT
    dark -> SHEET_GLASS_TOP_DARK
    else -> SHEET_GLASS_TOP_LIGHT
}

internal fun sheetGlassBottomAlpha(dark: Boolean, soft: Boolean = false): Float = when {
    soft && dark -> SOFT_SHEET_GLASS_BOTTOM_DARK
    soft -> SOFT_SHEET_GLASS_BOTTOM_LIGHT
    dark -> SHEET_GLASS_BOTTOM_DARK
    else -> SHEET_GLASS_BOTTOM_LIGHT
}

internal fun dialogGlassTopAlpha(dark: Boolean, soft: Boolean = false): Float = when {
    soft && dark -> SOFT_DIALOG_GLASS_TOP_DARK
    soft -> SOFT_DIALOG_GLASS_TOP_LIGHT
    dark -> DIALOG_GLASS_TOP_DARK
    else -> DIALOG_GLASS_TOP_LIGHT
}

internal fun dialogGlassBottomAlpha(dark: Boolean, soft: Boolean = false): Float = when {
    soft && dark -> SOFT_DIALOG_GLASS_BOTTOM_DARK
    soft -> SOFT_DIALOG_GLASS_BOTTOM_LIGHT
    dark -> DIALOG_GLASS_BOTTOM_DARK
    else -> DIALOG_GLASS_BOTTOM_LIGHT
}

internal fun menuGlassTopAlpha(dark: Boolean, soft: Boolean = false): Float = when {
    soft && dark -> SOFT_MENU_GLASS_TOP_DARK
    soft -> SOFT_MENU_GLASS_TOP_LIGHT
    dark -> MENU_GLASS_TOP_DARK
    else -> MENU_GLASS_TOP_LIGHT
}

internal fun menuGlassBottomAlpha(dark: Boolean, soft: Boolean = false): Float = when {
    soft && dark -> SOFT_MENU_GLASS_BOTTOM_DARK
    soft -> SOFT_MENU_GLASS_BOTTOM_LIGHT
    dark -> MENU_GLASS_BOTTOM_DARK
    else -> MENU_GLASS_BOTTOM_LIGHT
}

internal fun popupGlassBlurLarge(soft: Boolean = false): Dp =
    glassMaterial(soft).panelBlur

internal fun popupGlassBlurMenu(soft: Boolean = false): Dp =
    glassMaterial(soft).menuBlur

internal fun softGlowAlpha(dark: Boolean): Float =
    if (dark) SOFT_GLASS_GLOW_DARK else SOFT_GLASS_GLOW_LIGHT

private fun softGlowBrush(dark: Boolean, height: Float): Brush {
    val glow = Color.White.copy(alpha = softGlowAlpha(dark))
    return Brush.verticalGradient(
        colors = listOf(glow, glow.copy(alpha = glow.alpha * 0.25f), Color.Transparent),
        endY = (height * 0.52f).coerceAtLeast(1f),
    )
}

/** 由调用方裁剪实际卡片轮廓。已有取样层自行叠加柔光时只补光学边缘。 */
@Composable
internal fun Modifier.softGlassEdge(
    tint: Color,
    radius: Dp,
    dark: Boolean,
    bottomRadius: Dp = radius,
    glow: Boolean = true,
    compact: Boolean = true,
    opacity: () -> Float = { 1f },
): Modifier {
    if (!isRenderEffectSupported()) return this
    val rimCache = remember { ShaderBrushCache() }
    val edgeCache = remember { ShaderBrushCache() }
    val shape = remember(radius, bottomRadius) {
        GlassShape(topStart = radius, topEnd = radius, bottomStart = bottomRadius, bottomEnd = bottomRadius)
    }
    val style = remember(dark, compact) {
        val light = if (compact) GlassStyles.CommonSmallRegular else GlassStyles.CommonMediumRegularLowLight
        GlassStyles.forTheme(dark, light, GlassStyles.CommonMediumRegularDark)
    }
    val edge = remember(dark, compact) {
        if (compact) GlassEdgeStrokes.forTheme(dark, GlassEdgeStrokes.SmallLight, GlassEdgeStrokes.SmallDark)
        else GlassEdgeStrokes.forTheme(dark, GlassEdgeStrokes.BigLight, GlassEdgeStrokes.BigDark)
    }
    return drawWithCache {
        val brush = if (glow) softGlowBrush(dark, size.height) else null
        onDrawWithContent {
            val alpha = opacity().coerceIn(0f, 1f)
            if (brush != null) drawRect(brush, alpha = alpha)
            drawContent()
            if (alpha > 0f) {
                drawGlassRim(shape, style, tint, alpha * (if (dark) 0.90f else 0.95f), rimCache)
                drawGlassEdge(shape, edge, style, tint, alpha * (if (dark) 0.85f else 0.92f), edgeCache)
            }
        }
    }
}

// 浅色顶底：0.72/0.74 兼顾磨砂通透与高保真主题蓝/柔和灰摘要层级，最差纯黑底下仍 ≥ 4.5:1；
// 深色顶底：0.76 保证最差纯白底下正文 ≥ 4.5:1（高于 CoverGlass CARD_VEIL_DARK=0.75），暗封面下仍透出柔和色晕。
internal const val SHEET_GLASS_TOP_LIGHT = 0.72f
internal const val SHEET_GLASS_BOTTOM_LIGHT = 0.84f
internal const val SHEET_GLASS_TOP_DARK = 0.76f
internal const val SHEET_GLASS_BOTTOM_DARK = 0.86f

internal const val DIALOG_GLASS_TOP_LIGHT = 0.74f
internal const val DIALOG_GLASS_BOTTOM_LIGHT = 0.86f
internal const val DIALOG_GLASS_TOP_DARK = 0.76f
internal const val DIALOG_GLASS_BOTTOM_DARK = 0.86f

// 弹出菜单：浅色 0.80~0.86 与深色 0.82~0.88 既保留 16dp 磨砂透底轮廓，又避免 readableOn 把主题蓝压黑、把摘要灰压成正文黑。
internal const val MENU_GLASS_TOP_LIGHT = 0.80f
internal const val MENU_GLASS_BOTTOM_LIGHT = 0.86f
internal const val MENU_GLASS_TOP_DARK = 0.82f
internal const val MENU_GLASS_BOTTOM_DARK = 0.88f

// 柔光玻璃：在保持最差底色下所有主题正文 ≥ 4.5:1 的前提下，较磨砂玻璃更轻透并叠加 AGSL 光学边缘高光与顶部漫反射柔光。
internal const val SOFT_SHEET_GLASS_TOP_LIGHT = 0.64f
internal const val SOFT_SHEET_GLASS_BOTTOM_LIGHT = 0.76f
internal const val SOFT_SHEET_GLASS_TOP_DARK = 0.72f
internal const val SOFT_SHEET_GLASS_BOTTOM_DARK = 0.82f

internal const val SOFT_DIALOG_GLASS_TOP_LIGHT = 0.66f
internal const val SOFT_DIALOG_GLASS_BOTTOM_LIGHT = 0.78f
internal const val SOFT_DIALOG_GLASS_TOP_DARK = 0.72f
internal const val SOFT_DIALOG_GLASS_BOTTOM_DARK = 0.82f

internal const val SOFT_MENU_GLASS_TOP_LIGHT = 0.70f
internal const val SOFT_MENU_GLASS_BOTTOM_LIGHT = 0.78f
internal const val SOFT_MENU_GLASS_TOP_DARK = 0.74f
internal const val SOFT_MENU_GLASS_BOTTOM_DARK = 0.82f

internal const val GLASS_INNER_CARD_ALPHA_LIGHT = 0.84f
internal const val GLASS_INNER_CARD_ALPHA_DARK = 0.78f
internal const val GLASS_PILL_ALPHA_LIGHT = 0.78f
internal const val GLASS_PILL_ALPHA_DARK = 0.78f

internal const val SOFT_GLASS_INNER_CARD_ALPHA_LIGHT = 0.72f
internal const val SOFT_GLASS_INNER_CARD_ALPHA_DARK = 0.68f
internal const val SOFT_GLASS_PILL_ALPHA_LIGHT = 0.68f
internal const val SOFT_GLASS_PILL_ALPHA_DARK = 0.68f

private const val GLASS_RIM_TOP_LIGHT = 0.94f
private const val GLASS_RIM_BOTTOM_LIGHT = 0.32f
private const val GLASS_RIM_TOP_DARK = 0.30f
private const val GLASS_RIM_BOTTOM_DARK = 0.06f

private const val SOFT_GLASS_RIM_TOP_LIGHT = 0.98f
private const val SOFT_GLASS_RIM_BOTTOM_LIGHT = 0.48f
private const val SOFT_GLASS_RIM_TOP_DARK = 0.42f
private const val SOFT_GLASS_RIM_BOTTOM_DARK = 0.14f
private const val SOFT_GLASS_GLOW_LIGHT = 0.24f
private const val SOFT_GLASS_GLOW_DARK = 0.08f

/** 玻璃上的文字按钮与正文共用最低对比度。实心控件继续使用主题主色。 */
internal const val GLASS_ACCENT_MIN_CONTRAST = 4.5f

internal fun isDarkTheme(scheme: Colors): Boolean = scheme.surface.luminance() < 0.5f
