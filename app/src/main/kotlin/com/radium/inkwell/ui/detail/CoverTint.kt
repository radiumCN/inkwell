package com.radium.inkwell.ui.detail

import android.content.Context
import android.util.LruCache
import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.radium.inkwell.ui.components.LocalPageSettled
import com.radium.inkwell.ui.theme.AppTheme
import com.radium.inkwell.ui.theme.AppThemes
import com.radium.inkwell.ui.theme.hsvToColor
import com.radium.inkwell.ui.theme.toHsv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 从封面像素里挑一个强调色。整张图几乎没有颜色（黑白封面、灰底默认封面、纯文字封面）就给 null，
 * 详情页照 App 主题走 —— 硬从灰图里挑出来的「强调色」是一种脏灰。
 *
 * 不取平均色：封面的平均色几乎总是泥褐色。按色相分 12 桶，每个像素按「饱和度 × 明度」加权投票，
 * 取得票最多的那一桶、再取桶内的加权平均 —— 也就是封面上「最鲜明、面积又不小」的那种颜色。
 */
internal fun pickCoverSeed(pixels: IntArray): Int? {
    if (pixels.isEmpty()) return null
    val weight = FloatArray(HUE_BUCKETS)
    val red = FloatArray(HUE_BUCKETS)
    val green = FloatArray(HUE_BUCKETS)
    val blue = FloatArray(HUE_BUCKETS)
    for (p in pixels) {
        if ((p ushr 24) < 128) continue
        val r = ((p shr 16) and 0xFF) / 255f
        val g = ((p shr 8) and 0xFF) / 255f
        val b = (p and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val delta = max - min
        val s = if (max == 0f) 0f else delta / max
        // 太暗的像素色相不可靠；低饱和的是灰
        if (max < MIN_VALUE || s < MIN_SATURATION) continue
        val h = when (max) {
            r -> 60f * (((g - b) / delta) % 6f)
            g -> 60f * ((b - r) / delta + 2f)
            else -> 60f * ((r - g) / delta + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val bucket = (h / (360f / HUE_BUCKETS)).toInt().coerceIn(0, HUE_BUCKETS - 1)
        val w = s * max
        weight[bucket] += w
        red[bucket] += r * w
        green[bucket] += g * w
        blue[bucket] += b * w
    }
    val best = weight.indices.maxBy { weight[it] }
    // 有颜色的部分太小（一张灰封面上一行红字）就不算：那点颜色撑不起一整页
    if (weight[best] < pixels.size * MIN_COLORED_SHARE) return null
    val w = weight[best]
    fun channel(sum: Float) = (sum / w * 255f).toInt().coerceIn(0, 255)
    return (0xFF shl 24) or (channel(red[best]) shl 16) or (channel(green[best]) shl 8) or channel(blue[best])
}

/**
 * 把封面色压进能当强调色用的范围。强调色在页面上要当字色用（「定位当前章」这类文字按钮），
 * 浅色主题上太亮的黄、深色主题上太暗的蓝都读不清：浅色压低明度、深色抬高明度，饱和度掐掉两头。
 */
internal fun seedForTheme(seed: Color, dark: Boolean): Color {
    val (h, s, v) = seed.toHsv()
    return if (dark) {
        hsvToColor(h, s.coerceIn(0.25f, 0.7f), v.coerceIn(0.6f, 0.9f))
    } else {
        hsvToColor(h, s.coerceIn(0.35f, 0.85f), v.coerceIn(0.3f, 0.5f))
    }
}

/** 缓存封面取色结果（含「灰图/无主色」的 null 命中），避免每次进详情都二次软解并触发 24 帧取色动画风暴。 */
private data class CachedCoverSeed(val color: Color?)

private val coverSeedCache = LruCache<Any, CachedCoverSeed>(64)

/** 后台预热封面取色（如长按书封弹菜单时），点「书籍详情」后首帧即可命中缓存。 */
internal suspend fun prefetchCoverSeed(context: Context, coverModel: Any?): Color? {
    if (coverModel == null) return null
    coverSeedCache.get(coverModel)?.let { return it.color }
    return withContext(Dispatchers.IO) {
        val request = ImageRequest.Builder(context)
            .data(coverModel)
            .size(SAMPLE_PX)
            .allowHardware(false)
            .build()
        val bitmap = try {
            (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return@withContext null
        val picked = withContext(Dispatchers.Default) {
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            pickCoverSeed(pixels)?.let(::Color)
        }
        coverSeedCache.put(coverModel, CachedCoverSeed(picked))
        picked
    }
}

/** 封面的强调色；还没取到 / 没有封面 / 封面是灰的都是 null */
@Composable
internal fun rememberCoverSeed(coverModel: Any?): Color? {
    val context = LocalPlatformContext.current
    val cached = remember(coverModel) { coverModel?.let(coverSeedCache::get) }
    var seed by remember(coverModel) { mutableStateOf(cached?.color) }
    LaunchedEffect(coverModel) {
        if (coverModel == null || cached != null) return@LaunchedEffect
        seed = prefetchCoverSeed(context, coverModel)
    }
    return seed
}

/**
 * 用封面色给这一页换强调色：primary 一族（按钮、选中章节、文字按钮）跟着封面走，
 * 底色、卡片、文字这些 surface 一族**原样沿用** App 主题。
 *
 * 120Hz 滑入保护：若首帧已命中取色缓存则直接生效（零动画帧）；若异步取色在转场途中返回，
 * 等 [LocalPageSettled] 落定后再开启颜色过渡，避免 6 路 `animateColorAsState` 在滑入期逐帧触发
 * `AppScaffold` 的 `LayerBackdrop` 全页重绘。
 */
@Composable
internal fun CoverTintedTheme(bookId: String?, seed: Color?, content: @Composable () -> Unit) {
    val base = MiuixTheme.colorScheme
    // 书行未到时不初始化动画。首次收到这本书就能用预热色作为初值，同一本书换封面仍可过渡。
    // 只重置配色，保留内容的组合位置和滚动状态。
    val colors = if (bookId == null) base else key(bookId) { rememberCoverColors(base, seed) }
    MiuixTheme(colors = colors, textStyles = MiuixTheme.textStyles) {
        CompositionLocalProvider(LocalContentColor provides base.onSurface, content = content)
    }
}

@Composable
private fun rememberCoverColors(base: Colors, seed: Color?): Colors {
    val card = base.surfaceContainer
    val dark = base.surface.luminance() < 0.5f
    val settled = LocalPageSettled.current
    val initialSeed = remember { seed }
    var allowDynamicSeed by remember { mutableStateOf(settled || initialSeed != null) }
    if (settled && !allowDynamicSeed) allowDynamicSeed = true
    val activeSeed = if (allowDynamicSeed) seed else initialSeed

    val target = remember(activeSeed, card, dark) {
        activeSeed?.let { AppThemes.schemeFrom(seedForTheme(it, dark), card, dark) }
    }
    val spec = AppTheme.motionScheme.defaultEffectsSpec<Color>()
    val primary by animateColorAsState(target?.primary ?: base.primary, spec, label = "coverPrimary")
    val onPrimary by animateColorAsState(target?.onPrimary ?: base.onPrimary, spec, label = "coverOnPrimary")
    val container by animateColorAsState(target?.primaryContainer ?: base.primaryContainer, spec, label = "coverContainer")
    val onContainer by animateColorAsState(target?.onPrimaryContainer ?: base.onPrimaryContainer, spec, label = "coverOnContainer")
    val tertiary by animateColorAsState(target?.tertiaryContainer ?: base.tertiaryContainer, spec, label = "coverTertiary")
    val onTertiary by animateColorAsState(target?.onTertiaryContainer ?: base.onTertiaryContainer, spec, label = "coverOnTertiary")

    return remember(
        base.primary, base.onPrimary, base.surface, card,
        primary, onPrimary, container, onContainer, tertiary, onTertiary,
        target?.disabledPrimary, target?.disabledOnPrimary,
        target?.disabledPrimaryButton, target?.disabledOnPrimaryButton, target?.disabledPrimarySlider,
    ) {
        base.copy(
            primary = primary,
            onPrimary = onPrimary,
            primaryVariant = primary,
            primaryContainer = container,
            onPrimaryContainer = onContainer,
            tertiaryContainer = tertiary,
            onTertiaryContainer = onTertiary,
            tertiaryContainerVariant = tertiary,
            disabledPrimary = target?.disabledPrimary ?: base.disabledPrimary,
            disabledOnPrimary = target?.disabledOnPrimary ?: base.disabledOnPrimary,
            disabledPrimaryButton = target?.disabledPrimaryButton ?: base.disabledPrimaryButton,
            disabledOnPrimaryButton = target?.disabledOnPrimaryButton ?: base.disabledOnPrimaryButton,
            disabledPrimarySlider = target?.disabledPrimarySlider ?: base.disabledPrimarySlider,
            sliderKeyPoint = primary.copy(alpha = 0.3f),
            sliderKeyPointForeground = primary,
        )
    }
}

private const val HUE_BUCKETS = 12
private const val MIN_VALUE = 0.15f
private const val MIN_SATURATION = 0.2f
/** 「有颜色」的像素按权重至少要占这么多，才算这张封面有主色 */
private const val MIN_COLORED_SHARE = 0.04f
private const val SAMPLE_PX = 32
