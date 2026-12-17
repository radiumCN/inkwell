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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurDefaults
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.progressiveTextureBlur
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.material.EdgeStroke
import top.yukonga.miuix.kmp.material.GlassEdgeStrokes
import top.yukonga.miuix.kmp.material.edgeStroke
import top.yukonga.miuix.kmp.material.rememberTiltLightState
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 封面毛玻璃卡：这本书的封面放大铺满整张卡，上面盖一层 HyperOS 的玻璃。用于书架「继续阅读」和阅读记录「今天」。
 *
 * 一层一层往上（Miuix 示例 App 模糊页「Texture Blur」那一节的做法）：
 * 1. **封面**：[BookCover] 裁切铺满，录进这张卡自己的图层。没封面 / 抓不下来时是按书名取色的默认封面，
 *    糊开是一整片那个颜色，每本书照样有自己的色。
 * 2. **玻璃**：整片一样糊（[CARD_BLUR_RADIUS]，示例「Texture Blur」的 100），**不渐变**。混色用示例的
 *    Colored Thick，边缘高光用它的 Small Container 那档。0.5.1-beta.2 之前这里是渐进模糊（顶上糊、底边透出
 *    封面原图），被指出「这个卡片不需要渐变，直接用模糊」—— 渐变只给顶栏和详情页头部。
 * 3. **薄底**：一层卡片色（[coverGlassVeil]）。糊得再狠，一张几乎纯黑 / 纯白的封面糊开还是那个颜色，
 *    压上 Colored Thick 也只是提亮或压暗一点：深色封面上的黑字、白封面上的白字照样读不清。
 *    字永远压在「封面 + 至少这么多卡片色」上；对比度在 CoverGlassTest 里按最坏的封面
 *    （浅色主题纯黑、深色主题纯白）钉住 ≥ 4.5:1。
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
 * @param tiltHighlight 边缘高光跟着手机倾斜移动（Miuix `rememberTiltLight`，陀螺仪驱动，示例 App 的 Texture Blur
 *   默认就开着）。只给书架「继续阅读」这一张开。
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
    val card = scheme.surfaceContainer
    if (!showCover || !supportsGlassEffects()) {
        val fill = if (showCover) card else scheme.primaryContainer
        val ink = if (showCover) scheme.onSurface else scheme.onPrimaryContainer
        Box(modifier.squircleSurface(fill, AppShapes.radiusLarge)) {
            CompositionLocalProvider(LocalContentColor provides ink, content = content)
        }
        return
    }
    val dark = scheme.surface.luminance() < 0.5f
    val shape = remember { squircleShape(AppShapes.radiusLarge) }
    val stroke = smallGlassStroke(dark)
    val tiltedStroke = if (tiltHighlight && animationsEnabled()) rememberTiltStroke(stroke) else null
    Box(modifier.squircleClip(AppShapes.radiusLarge)) {
        // 书架自绘背景在无图或加载失败时为空。只替换底层，避免重建前景缩略图并重复请求失败图片。
        val backdrop = if (coverBackdrop != null && coverModel == null) null else rememberGlassBackdrop(card)
        val surface = if (backdrop == null) {
            Modifier
        } else {
            Box(Modifier.matchParentSize().layerBackdrop(backdrop)) {
                if (coverBackdrop != null) {
                    // 自绘背景与前景共用淡入策略，此处不用再启动第二个动画。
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
            Modifier.textureBlur(
                backdrop = backdrop,
                shape = shape,
                blurRadius = CARD_BLUR_RADIUS,
                colors = BlurDefaults.blurColors(blendColors = if (dark) ColoredThickDark else ColoredThickLight),
            )
        }
        Box(
            surface
                .matchParentSize()
                .then(if (tiltedStroke != null) Modifier.edgeStroke(shape, tiltedStroke) else Modifier.edgeStroke(shape, stroke))
                // 薄底画在玻璃「里面」（玻璃节点的内容）：边缘高光画在内容之上，不会被这层底盖暗
                .background(if (backdrop == null) card else coverGlassVeil(card, dark)),
        )
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
    }
}

/**
 * 几本书的封面并排铺底的毛玻璃卡：书架上「发现 N 组重复的书」那张提示卡。
 *
 * 做法与 [CoverGlassCard] 同一家（封面录进卡自己的图层 → 整片糊 [CARD_BLUR_RADIUS] + Colored Thick 混色 + 边缘高光 → 一层卡片色薄底），
 * 只是底下铺的是 [covers] 几张封面并排、糊开成几块颜色 —— 一眼认得出是哪几本书重复了。
 *
 * 为什么底下要铺封面：这张卡在列表里、跟着书一起滚，下面从来没有东西经过。只给一块对页面取样的玻璃，
 * 底下就是一片页面底色，看上去就是一张白卡加一圈高光，看不出是玻璃。
 *
 * 薄底比「继续阅读」那张厚（[MOSAIC_VEIL_LIGHT] / [MOSAIC_VEIL_DARK]）：书架上一页只该有一块显眼的颜色，那是「继续阅读」；
 * 这张是提示，颜色淡得多，不和它抢。字色同 [CoverGlassCard]：onSurface 经 [LocalContentColor] 给下去，卡里的字统一一种颜色，
 * 对比度按最坏的封面在 CoverGlassTest 里钉住。
 *
 * @param covers 书名 + 封面（[BookCover] 的两个参数）。空的话就是一块没铺封面的玻璃
 */
@Composable
fun CoverMosaicGlassCard(
    covers: List<Pair<String, Any?>>,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val card = scheme.surfaceContainer
    val backdrop = rememberGlassBackdrop(card)
    if (backdrop == null) {
        Box(modifier.squircleSurface(card, AppShapes.radiusLarge)) {
            CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
        }
        return
    }
    val dark = scheme.surface.luminance() < 0.5f
    val colors = BlurDefaults.blurColors(blendColors = if (dark) ColoredThickDark else ColoredThickLight)
    val shape = remember { squircleShape(AppShapes.radiusLarge) }
    Box(modifier.squircleClip(AppShapes.radiusLarge)) {
        Box(Modifier.matchParentSize().layerBackdrop(backdrop)) {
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
        Box(
            Modifier
                .matchParentSize()
                .textureBlur(
                    backdrop = backdrop,
                    shape = shape,
                    blurRadius = CARD_BLUR_RADIUS,
                    colors = colors,
                )
                .edgeStroke(shape, smallGlassStroke(dark))
                .background(card.copy(alpha = if (dark) MOSAIC_VEIL_DARK else MOSAIC_VEIL_LIGHT)),
        )
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
    }
}

/**
 * 书籍详情页头部的底：封面放大铺满，渐进模糊（顶上最糊、往下渐清 —— 示例 App「Progressive Blur」那一节的
 * Top、半径 20、不混色），
 * 再盖一道从 [coverHeaderVeil] 到页面底色的竖向渐变：封面的颜色从顶栏底下流下来，到目录开始的地方化进页面底，
 * 与下面的目录之间不留边。
 *
 * 头部的字有好几种颜色（书名 onSurface、作者与章数 onSurfaceVariantSummary、简介 onSurfaceSecondary），
 * 所以渐变的起点比卡片的薄底厚：最淡的那种小字压在最坏的封面上也够 4.5:1（CoverGlassTest）。
 * 起点就在最顶上（顶栏底下），往下只会更厚，字所在的地方都不比它薄。
 */
@Composable
fun CoverHeaderBackground(title: String, artwork: Painter?, modifier: Modifier = Modifier) {
    val page = MiuixTheme.colorScheme.surface
    if (!supportsGlassEffects()) {
        Box(modifier.background(page))
        return
    }
    val dark = page.luminance() < 0.5f
    val veil = coverHeaderVeil(page, dark)
    val bakedLayer = rememberGraphicsLayer()
    val bakedState = remember(title, artwork, page, dark) {
        object {
            var size: IntSize = IntSize.Zero
            var baked: Boolean = false
        }
    }
    // 静态单次烘焙 1/6 降采样模糊头图：不再在 AppScaffold 的 LayerBackdrop 内嵌套第二层实时 progressiveTextureBlur，
    // 彻底消除 120Hz 进场与滚动期间的嵌套双遍 GPU 模糊开销。
    Box(modifier) {
        Box(
            Modifier
                .matchParentSize()
                .headerBlurLayer()
                .drawWithContent {
                    val targetSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
                    if (!bakedState.baked || bakedState.size != targetSize) {
                        val radiusPx = (HEADER_BLUR_RADIUS / HEADER_BLUR_SCALE).dp.toPx().coerceAtLeast(1f)
                        bakedLayer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
                        bakedLayer.record(size = targetSize) {
                            drawRect(page)
                            this@drawWithContent.drawContent()
                        }
                        bakedState.size = targetSize
                        bakedState.baked = true
                    }
                    drawLayer(bakedLayer)
                },
        ) {
            // 模糊底和前景共用一份封面缩略图。
            if (artwork == null) {
                BookCover(title, null, Modifier.fillMaxSize(), placeholderChars = 0, contentDescription = null)
            } else {
                Image(artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(veil, page))))
    }
}

/** 头图是静态模糊底。在小图层上取样后放大，正文、前景封面和顶栏仍按屏幕分辨率绘制。 */
private fun Modifier.headerBlurLayer() = layout { measurable, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val sampleWidth = ((width + HEADER_BLUR_SCALE - 1) / HEADER_BLUR_SCALE).coerceAtLeast(1)
    val sampleHeight = ((height + HEADER_BLUR_SCALE - 1) / HEADER_BLUR_SCALE).coerceAtLeast(1)
    val layer = measurable.measure(Constraints.fixed(sampleWidth, sampleHeight))
    layout(width, height) {
        layer.placeWithLayer(0, 0) {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = width.toFloat() / sampleWidth
            scaleY = height.toFloat() / sampleHeight
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }
}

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
internal fun coverGlassVeil(card: Color, dark: Boolean): Color =
    card.copy(alpha = if (dark) CARD_VEIL_DARK else CARD_VEIL_LIGHT)

/** 详情页头部渐变的起点（见 [CoverHeaderBackground]） */
internal fun coverHeaderVeil(page: Color, dark: Boolean): Color =
    page.copy(alpha = if (dark) HEADER_VEIL_DARK else HEADER_VEIL_LIGHT)

/** dp（miuix-blur 按 dp 收半径，上限 100）。把封面化成大块颜色。 */
private const val CARD_BLUR_RADIUS = 100f

/**
 * 示例「Progressive Blur」的 20。头部比卡片大好几倍、封面放大到整屏宽，半径小也认不出字和细节，
 * 只剩大块的明暗；往下渐清时是「封面慢慢显出来」。
 */
private const val HEADER_BLUR_RADIUS = 20f
private const val HEADER_BLUR_SCALE = 4

// 薄底的厚度：CoverGlassTest 对所有预设和几组极端自定义配色算「最难的那套最少要多厚」，这里是往上取整后的值，
// 改薄了测试会直接报出要多少。深色主题的字是浅色、底是深色，同样压在最坏的（纯白）封面上要更厚一层才压得住；
// 头部还有半透明的摘要小字，比卡片（只有 onSurface）又厚一档
internal const val CARD_VEIL_LIGHT = 0.55f
internal const val CARD_VEIL_DARK = 0.75f
internal const val HEADER_VEIL_LIGHT = 0.8f
// 重复提示卡（CoverMosaicGlassCard）：比「继续阅读」厚一截，颜色淡下去、不和它抢（够不够读由 CoverGlassTest 钉）
internal const val MOSAIC_VEIL_LIGHT = 0.7f
internal const val MOSAIC_VEIL_DARK = 0.82f
internal const val HEADER_VEIL_DARK = 0.85f

// Miuix 示例 App 的 Colored Thick 混色（example/.../component/blend/ColorBlendToken.kt，Apache-2.0）。
// 库里只有混合模式，没有这几组成品参数，照抄过来
internal val ColoredThickLight = listOf(
    BlendColorEntry(Color(0xE6BDBDBD), BlurBlendMode.Overlay),
    BlendColorEntry(Color(0x992B2B2B), BlurBlendMode.ColorDodge),
    BlendColorEntry(Color(0x339C9C9C), BlurBlendMode.SrcOver),
)
internal val ColoredThickDark = listOf(
    BlendColorEntry(Color(0x667A7A7A), BlurBlendMode.ColorBurn),
    BlendColorEntry(Color(0x33747474), BlurBlendMode.Overlay),
    BlendColorEntry(Color(0x322B2B2B), BlurBlendMode.SrcOver),
)
