package com.radium.inkwell.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.edgeStroke
import top.yukonga.miuix.kmp.material.rememberTiltLightState
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.ceil

/**
 * 书架「继续阅读」和阅读记录「今天」的封面卡。玻璃态将封面铺满整张卡，整片模糊后用
 * Miuix Colored Thick 混色。实色或取样不可用时不绘制背景封面，保留前景缩略图和交互。
 *
 * 不论模糊半径多大，纯黑 / 纯白封面糊开还是那个颜色。两种玻璃统一在光晕上覆盖卡片色薄底
 * （[coverGlassVeil]），保证最坏封面下的文字对比度 ≥ 4.5:1，见 CoverGlassTest。
 *
 * 字色是主题的 onSurface（经 [LocalContentColor] 给下去，卡里的字读它）：薄底就是卡片色，字也就是卡片上的字。
 * 层级靠字号拉开，别在卡里用 onSurfaceVariantSummary —— 它是给不透明的卡片底算的，压在半透明的玻璃上对比度没保证。
 *
 * [coverTitle] 为 null（还没读过任何书）时退回实色卡：primaryContainer 底、onPrimaryContainer 字。
 * **还在查是哪本书**时传 [pending]：先画成底下没有封面的玻璃（看上去就是一张普通的卡），
 * 查到了封面淡进来；查完了确实没书才换实色卡。不分这一步的话，每次进页面卡片先按「没书」画成实色卡、
 * 下一帧再变成封面玻璃，闪一下。
 *
 * 圆角是与 Miuix 卡片同档的 squircle：外面 squircleClip 裁封面与按压反馈，玻璃本身给同一条曲线的 [squircleShape] ——
 * 边缘高光按 shape 报的圆角半径画，给直角的话高光在四个角被裁掉一截，给认不出半径的 Shape 则多出一个椭圆（见 squircleShape）。
 *
 * @param tiltHighlight 磨砂边缘高光跟随手机倾斜（Miuix `rememberTiltLightState`）。只给书架「继续阅读」这一张开。
 *   监听跟着生命周期走（退到后台就停）；系统关了动画时高光不动 —— 那个开关的意思就是「别让界面自己动」
 */
@Composable
fun CoverGlassCard(
    coverTitle: String?,
    coverModel: Any?,
    modifier: Modifier = Modifier,
    pending: Boolean = false,
    tiltHighlight: Boolean = false,
    // 书架可以直接复用前景缩略图，尚未解码时保留下方的主题底色。
    coverBackdrop: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val showCover = coverTitle != null || pending
    CoverCardSurface(
        modifier = modifier,
        fill = if (showCover) settingsCardColor() else scheme.primaryContainer,
        ink = if (showCover) scheme.onSurface else scheme.onPrimaryContainer,
        // 书架背景复用前景缩略图。没有图片或加载失败时只撤掉背景，保留前景的请求状态。
        sampleCover = showCover && (coverBackdrop == null || coverModel != null),
        tiltHighlight = tiltHighlight,
        content = content,
    ) {
        if (coverBackdrop != null) {
            coverBackdrop()
        } else {
            val reveal by animateFloatAsState(
                targetValue = if (coverTitle != null) 1f else 0f,
                animationSpec = AppTheme.motionScheme.defaultEffectsSpec(),
                label = "coverReveal",
            )
            if (coverTitle != null) {
                BookCover(
                    title = coverTitle,
                    coverModel = coverModel,
                    modifier = Modifier.fillMaxSize().graphicsLayer { alpha = reveal },
                    placeholderChars = 0,
                    contentDescription = null,
                )
            }
        }
    }
}

/**
 * 几本书的封面并排铺底的毛玻璃卡：书架上「发现 N 组重复的书」那张提示卡。
 *
 * 与 [CoverGlassCard] 共用材质，只是底下铺的是 [covers] 几张封面并排、糊开成几块颜色。
 *
 * 为什么底下要铺封面：这张卡在列表里、跟着书一起滚，下面从来没有东西经过。只给一块对页面取样的玻璃，
 * 底下就是一片页面底色，看上去就是一张白卡加一圈高光，看不出是玻璃。
 *
 * 薄底比「继续阅读」那张厚（[MOSAIC_VEIL_LIGHT] / [MOSAIC_VEIL_DARK]）：书架上一页只该有一块显眼的颜色，那是「继续阅读」；
 * 这张是提示，颜色淡得多，不和它抢。字色同 [CoverGlassCard]：onSurface 经 [LocalContentColor] 给下去，卡里的字统一一种颜色，
 * 对比度按最坏的封面在 CoverGlassTest 里钉住。
 *
 * @param covers 书名 + 封面（[BookCover] 的两个参数）。空时使用普通卡片底色。
 */
@Composable
fun CoverMosaicGlassCard(
    covers: List<Pair<String, Any?>>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    CoverCardSurface(
        modifier = modifier,
        fill = settingsCardColor(),
        ink = MiuixTheme.colorScheme.onSurface,
        sampleCover = covers.isNotEmpty(),
        mosaic = true,
        content = content,
    ) {
        Row(Modifier.fillMaxSize()) {
            covers.forEach { (title, model) ->
                BookCover(
                    title = title,
                    coverModel = model,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    placeholderChars = 0,
                    contentDescription = null,
                )
            }
        }
    }
}

/** 只在有玻璃和取样源时绘制背景。材质切换不改变前景的组合位置。 */
@Composable
private fun CoverCardSurface(
    modifier: Modifier,
    fill: Color,
    ink: Color,
    sampleCover: Boolean,
    mosaic: Boolean = false,
    tiltHighlight: Boolean = false,
    content: @Composable () -> Unit,
    backdropContent: @Composable () -> Unit,
) {
    val candidate = if (sampleCover && supportsGlassEffects()) LocalPopupStyle.current.glassMaterialOrNull() else null
    val dark = MiuixTheme.colorScheme.surface.luminance() < 0.5f
    val veil = remember(fill, ink, dark, mosaic, candidate != null) {
        if (candidate == null) null else readableCoverVeil(fill, ink, dark, mosaic)
    }
    val material = candidate.takeIf { veil != null }
    val radius = AppShapes.radiusLarge
    val surface = if (material == null) modifier.squircleSurface(fill, radius) else modifier.squircleClip(radius)
    Box(surface) {
        if (material != null && veil != null) {
            Box(Modifier.matchParentSize().coverBlurLayer(material, fill, if (dark) ColoredThickDark else ColoredThickLight)) {
                backdropContent()
            }
            val shape = remember(radius) { squircleShape(radius) }
            val edge = if (material.soft) {
                Modifier.softGlassEdge(fill, radius, dark)
            } else {
                val stroke = smallGlassStroke(dark)
                if (tiltHighlight && animationsEnabled()) {
                    Modifier.edgeStroke(shape, rememberTiltStroke(stroke))
                } else {
                    Modifier.edgeStroke(shape, stroke)
                }
            }
            Box(
                Modifier
                    .matchParentSize()
                    .then(edge)
                    .background(veil),
            )
        }
        val contentColor = if (material == null) AppThemes.readableOn(ink, fill) else ink
        CompositionLocalProvider(LocalContentColor provides contentColor, content = content)
    }
}

/**
 * 书籍详情页头部的底：玻璃态将封面放大铺满，按当前材质在小图层上模糊，
 * 再盖一道从 [coverHeaderVeil] 到页面底色的竖向渐变：封面的颜色从顶栏底下流下来，到目录开始的地方化进页面底，
 * 与下面的目录之间不留边。
 *
 * 背景和文字共用同一份计算结果，保证降级时不再取样。
 */
@Composable
internal fun CoverHeaderBackground(
    title: String,
    artwork: Painter?,
    modifier: Modifier = Modifier,
    palette: CoverHeaderPalette = rememberCoverHeaderPalette(),
) {
    val page = palette.page
    val material = palette.material
    if (material == null) {
        Box(modifier.background(page))
        return
    }
    Box(modifier) {
        Box(Modifier.matchParentSize().coverBlurLayer(material, page)) {
            // 模糊底和前景共用一份封面缩略图。
            if (artwork == null) {
                BookCover(title, null, Modifier.fillMaxSize(), placeholderChars = 0, contentDescription = null)
            } else {
                Image(artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(palette.veil, page))))
    }
}

/**
 * 封面只画进降采样图层，避免原图从半透明玻璃下透出来。内层模糊，外层混色并放大，
 * 滚动和倾斜高光不重录封面。让 Compose 跟踪内容失效，异步图片到达和淡入时仍能更新。
 */
private fun Modifier.coverBlurLayer(
    material: GlassMaterial,
    fill: Color,
    blends: List<Pair<Color, BlendMode>> = emptyList(),
) = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val sampleWidth = ceil(width / material.downscale).toInt().coerceAtLeast(1)
    val sampleHeight = ceil(height / material.downscale).toInt().coerceAtLeast(1)
    val layer = measurable.measure(Constraints.fixed(sampleWidth, sampleHeight))
    layout(width, height) {
        layer.placeWithLayer(0, 0) {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = width.toFloat() / sampleWidth
            scaleY = height.toFloat() / sampleHeight
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }
}.drawWithContent {
    drawContent()
    for ((color, mode) in blends) drawRect(color, blendMode = mode)
}.graphicsLayer {
    val radius = (material.coverRadius.toPx() / material.downscale).coerceAtLeast(1f)
    renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
}.background(fill)

/**
 * Miuix OS 4 玻璃的 Small 档边缘光：卡片、浮起来的药丸、提示胶囊这类小面都用这一档。
 * [dark] 是**玻璃本身**深不深（深色主题、或浅色主题里的深色胶囊），不是 App 在不在深色模式
 */
internal fun smallGlassStroke(dark: Boolean): EdgeStroke =
    if (dark) GlassEdgeStrokes.SmallDark else GlassEdgeStrokes.SmallLight

/**
 * 绘制时读取倾斜引起的光位变化，传感器更新只重画玻璃边缘。
 */
@Composable
private fun rememberTiltStroke(base: EdgeStroke): () -> EdgeStroke {
    val primary = rememberTiltLightState(base.primary, sensitivity = 0.15f)
    val secondary = rememberTiltLightState(base.secondary, sensitivity = 0.12f)
    return remember(base, primary, secondary) {
        { base.copy(primary = primary.value, secondary = secondary.value) }
    }
}

/** 封面玻璃卡上那层卡片色（为什么要有它见 [CoverGlassCard]） */
internal fun coverGlassVeil(card: Color, dark: Boolean, mosaic: Boolean = false): Color {
    val alpha = when {
        mosaic -> if (dark) MOSAIC_VEIL_DARK else MOSAIC_VEIL_LIGHT
        else -> if (dark) CARD_VEIL_DARK else CARD_VEIL_LIGHT
    }
    return card.copy(alpha = alpha)
}

/**
 * 维持 CoverGlassCard 的内容色。混色和柔光均画在薄底下方，纯黑到纯白已覆盖其全部取值。
 * 自定义深色背景可能比预设亮得多，按需加厚薄底。加厚到不透明仍不够时关闭背景取样。
 */
internal fun readableCoverVeil(card: Color, ink: Color, dark: Boolean, mosaic: Boolean = false): Color? {
    var veil = coverGlassVeil(card, dark, mosaic)
    while (veil.alpha < 1f) {
        if (GlassContrast.over(veil, dark, soft = false)?.readable(ink) == ink) return veil
        veil = card.copy(alpha = (veil.alpha + 0.02f).coerceAtMost(1f))
    }
    return null
}

/** 详情页头部渐变的起点（见 [CoverHeaderBackground]） */
internal fun coverHeaderVeil(page: Color, dark: Boolean): Color =
    page.copy(alpha = if (dark) HEADER_VEIL_DARK else HEADER_VEIL_LIGHT)

/** 只校正直接画在封面渐变上的字色，保留主按钮与进度条的强调色。 */
internal class CoverHeaderPalette(scheme: Colors, style: PopupStyle) {
    val page = scheme.surface
    private val dark = page.luminance() < 0.5f
    val veil = coverHeaderVeil(page, dark)
    // 详情头部的渐变没有顶部白光，最薄处的黑白两端也覆盖渐变终点的页面底色。
    private val glass = if (style.usesGlass) GlassContrast.over(veil, dark, soft = false) else null
    val material = if (glass != null) style.glassMaterialOrNull() else null
    private val contrast = glass ?: GlassContrast.solid(page)
    val title = contrast.readable(scheme.onSurface)
    val summary = contrast.readable(scheme.onSurfaceVariantSummary)
    val body = contrast.readable(scheme.onSurfaceSecondary)
    val action = contrast.readable(scheme.primary)
}

@Composable
internal fun rememberCoverHeaderPalette(): CoverHeaderPalette {
    val scheme = MiuixTheme.colorScheme
    val style = if (supportsGlassEffects()) LocalPopupStyle.current else PopupStyle.SOLID
    // Miuix 在同一个 Colors 实例上更新槽位，封面取色完成后也要刷新操作色。
    return remember(scheme, style) { derivedStateOf { CoverHeaderPalette(scheme, style) } }.value
}

// 薄底的厚度：CoverGlassTest 对所有预设和几组极端自定义配色算「最难的那套最少要多厚」，这里是往上取整后的值，
// 改薄了测试会直接报出要多少。深色主题的字是浅色、底是深色，同样压在最坏的（纯白）封面上要更厚一层才压得住；
// 头部还有半透明的摘要小字，比卡片（只有 onSurface）又厚一档
internal const val CARD_VEIL_LIGHT = 0.55f
internal const val CARD_VEIL_DARK = 0.75f
internal const val HEADER_VEIL_LIGHT = 0.8f
internal const val HEADER_VEIL_DARK = 0.85f
// 重复提示卡（CoverMosaicGlassCard）：比「继续阅读」厚一截，颜色淡下去、不和它抢（够不够读由 CoverGlassTest 钉）
internal const val MOSAIC_VEIL_LIGHT = 0.7f
internal const val MOSAIC_VEIL_DARK = 0.82f

// Miuix 示例 App 的 Colored Thick 混色（example/.../component/blend/ColorBlendToken.kt，Apache-2.0）。
// 对已模糊的小图层用对应的 Compose 混合模式，避免再取样整张卡片。
private val ColoredThickLight = listOf(
    Color(0xE6BDBDBD) to BlendMode.Overlay,
    Color(0x992B2B2B) to BlendMode.ColorDodge,
    Color(0x339C9C9C) to BlendMode.SrcOver,
)
private val ColoredThickDark = listOf(
    Color(0x667A7A7A) to BlendMode.ColorBurn,
    Color(0x33747474) to BlendMode.Overlay,
    Color(0x322B2B2B) to BlendMode.SrcOver,
)
