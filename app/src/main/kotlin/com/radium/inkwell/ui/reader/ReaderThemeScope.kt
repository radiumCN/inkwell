package com.radium.inkwell.ui.reader

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.isDarkTheme
import com.radium.inkwell.ui.components.popupTitleColor
import com.radium.inkwell.ui.components.sheetGlassTopAlpha
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 让阅读页里的一切都跟着**阅读主题**走，而不是 App 主题。
 *
 * 割裂就是这么来的：正文是米色纸张，而底部弹出的设置面板、目录、换源全都是 App 主题的白卡灰底 ——
 * 两套配色硬拼在一起。与其在每个控件上挨个传颜色（漏一个就露馅，而且以后新加的控件必然会漏），
 * 不如**换掉这一片区域的 MiuixTheme**：从 ReaderTheme 派生一套 Colors，里头所有 Miuix 组件
 * （开关、滑块、按钮、输入框、页签、下拉菜单）和我们的封装自动就协调了。
 *
 * 三层底，各差一档（同色纸上的投影是脏灰线、压暗正文会裂出分界，所以层次只靠色阶）：
 * - `surface` = 纸本身（页面底）；
 * - `background` = 浮层：菜单顶栏/底栏、底部面板、弹窗（Miuix 的面板与弹窗默认就读 background）。
 *   必须与纸面差一档 —— 第一版设置面板就是纸色，面板的上沿等于不存在，正文直接撞进面板；
 * - `surfaceContainer` = 浮层里的分组卡。浅色是「灰底白卡」—— 卡就是纸色本身，像纸片放在托盘上；
 *   深色是「暗底亮卡」，比面板再亮一档。
 * 用法见 [readerOverlayColor] / [readerCardColor]。
 *
 * Miuix 的槽位含义与 M3 不同（`secondary` 是关着的开关轨道、`secondaryContainer` 是输入框底……，
 * 见 AppThemes.schemeFrom 的注释），这里逐个对上，漏一个，用到它的组件就在纸上露出 App 的配色。
 */
@Composable
fun ReaderThemeScope(theme: ReaderTheme, content: @Composable () -> Unit) {
    val base = MiuixTheme.colorScheme
    val style = LocalPopupStyle.current
    val scheme = remember(theme, base.primary, style) { readerHostColors(theme, base, style) }
    // colors 版的 MiuixTheme 不提供 LocalContentColor（见 InkwellTheme），这里也补上。
    MiuixTheme(colors = scheme, textStyles = MiuixTheme.textStyles) {
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
    }
}

/** 标题由 Miuix 宿主取色。面板比对话框更薄，按面板校验即可覆盖两者。 */
internal fun readerHostColors(theme: ReaderTheme, base: Colors, style: PopupStyle): Colors {
    val panel = readerColorScheme(theme, base).readerControls(onCard = false)
    if (!style.usesGlass) return panel
    val dark = isDarkTheme(panel)
    val top = sheetGlassTopAlpha(dark, style.isSoftGlass)
    val ink = popupTitleColor(panel, panel.background, top, dark, style.isSoftGlass) ?: return panel
    return panel.copy(onSurface = ink, onBackground = ink)
}

internal fun readerColorScheme(theme: ReaderTheme, base: Colors): Colors =
    with(theme) {
        val bg = Color(background)
        val fg = AppThemes.readableOn(Color(textColor), bg)
        val secondaryText = AppThemes.readableOn(Color(secondaryTextColor), bg)
        val lightPaper = bg.luminance() > 0.5f

        // 强调色：有色的纸从纸的色相里取（见 paperAccent），无色的纸沿用 App 主色。无论哪种，在这张纸上都必须看得清 ——
        // 它也当文字色用（文字按钮、链接），按正文的 4.5:1 要求，不够就往远离纸色的方向一点点推（浅纸压深、深纸提亮）。
        // 从前深色纸上干脆拿正文色顶替：看是看得清了，可选中态、开关、滑块、小标题全成了正文那一种灰白，
        // 浮层里没有任何东西是「强调」的 —— 阅读设置面板「层次感差」，一半就差在这。
        val accent = AppThemes.readableOn(paperAccent(bg, base.primary), bg)
        // 实心强调色上的字直接用纸色：上面已保证两者对比 ≥ 4.5:1
        val onAccent = bg

        // 浅纸压深、深纸提亮；档位对齐 AppThemes.schemeFrom（深色抬得更狠，否则 OLED 纯黑上看不见卡片）
        fun step(amount: Float) = if (lightPaper) bg.darken(amount) else bg.lighten(amount)
        val containerMid = step(if (lightPaper) 0.07f else 0.14f)
        val containerHighest = step(if (lightPaper) 0.16f else 0.26f)
        // 浮层：浅纸和 containerHigh 同一档；深纸只提亮 0.10，比卡（深纸的 containerHigh）暗一档
        val overlay = readerOverlayOf(bg)
        val card = readerCardOf(bg)
        val cardText = AppThemes.readableOn(Color(textColor), card)
        val cardSummary = AppThemes.readableOn(Color(secondaryTextColor), card)
        val containerHigh = if (lightPaper) overlay else card
        fun mix(from: Color, to: Color, t: Float) = Color(
            red = from.red + (to.red - from.red) * t,
            green = from.green + (to.green - from.green) * t,
            blue = from.blue + (to.blue - from.blue) * t,
        )
        val softAccent = mix(card, accent, 0.20f)
        // 报错色按**纸**的深浅取，不跟 App 走：App 浅色、纸是夜色时，App 的 error 是深红，
        // 压在深色纸上几乎看不见（自定义纸张的对比度警告就是这么糊掉的）
        val error = if (lightPaper) Color(0xFFDC2626) else Color(0xFFF87171)
        val onError = if (lightPaper) Color.White else Color(0xFF450A0A)
        val switchOff = mix(card, cardText, 0.20f)
        val disabledAccent = mix(card, accent, 0.38f)
        val selection = mix(card, accent, 0.24f)

        base.copy(
            primary = accent,
            onPrimary = onAccent,
            primaryVariant = accent,
            onPrimaryVariant = mix(accent, bg, 0.55f),
            error = error,
            onError = onError,
            errorContainer = mix(card, error, 0.12f),
            onErrorContainer = mix(error, fg, 0.5f),
            disabledPrimary = disabledAccent,
            disabledOnPrimary = mix(disabledAccent, onAccent, 0.38f),
            disabledPrimaryButton = disabledAccent,
            disabledOnPrimaryButton = mix(disabledAccent, onAccent, 0.6f),
            disabledPrimarySlider = disabledAccent,
            primaryContainer = selection,
            onPrimaryContainer = AppThemes.readableOn(fg, selection),
            secondary = switchOff,
            onSecondary = if (lightPaper) Color.White else fg,
            secondaryVariant = containerHighest,
            onSecondaryVariant = AppThemes.readableOn(fg, containerHighest),
            disabledSecondary = mix(card, switchOff, 0.5f),
            disabledOnSecondary = mix(card, fg, 0.38f),
            disabledSecondaryVariant = mix(card, containerHighest, 0.6f),
            disabledOnSecondaryVariant = mix(card, fg, 0.38f),
            secondaryContainer = containerMid,
            onSecondaryContainer = AppThemes.readableOn(secondaryText, containerMid),
            secondaryContainerVariant = containerMid,
            onSecondaryContainerVariant = AppThemes.readableOn(secondaryText, containerMid),
            tertiaryContainer = softAccent,
            onTertiaryContainer = AppThemes.readableOn(accent, softAccent),
            tertiaryContainerVariant = softAccent,
            background = overlay,
            onBackground = AppThemes.readableOn(Color(textColor), overlay),
            onBackgroundVariant = AppThemes.readableOn(Color(secondaryTextColor), overlay),
            surface = bg,
            onSurface = fg,
            surfaceVariant = containerMid,
            onSurfaceSecondary = mix(fg, bg, 0.15f),
            onSurfaceVariantSummary = secondaryText,
            onSurfaceVariantActions = secondaryText,
            disabledOnSurface = mix(fg, bg, 0.6f),
            surfaceContainer = card,
            onSurfaceContainer = cardText,
            onSurfaceContainerVariant = cardSummary,
            surfaceContainerHigh = containerHigh,
            onSurfaceContainerHigh = AppThemes.readableOn(secondaryText, containerHigh),
            // 分段按钮未选中的那几段、进度条轨道：与卡在两种纸上都差得开
            surfaceContainerHighest = containerHighest,
            onSurfaceContainerHighest = AppThemes.readableOn(fg, containerHighest),
            outline = fg.copy(alpha = 0.35f),
            dividerLine = fg.copy(alpha = 0.18f),
            windowDimming = Color.Black.copy(alpha = 0.4f),
            sliderKeyPoint = accent.copy(alpha = 0.3f),
            sliderKeyPointForeground = accent,
            sliderBackground = fg.copy(alpha = 0.12f),
        )
    }

/** Miuix 的标题、摘要和文字按钮读取通用槽位。自定义纸色下，面板和卡片可能需要相反的字色。 */
internal fun Colors.readerControls(onCard: Boolean): Colors {
    val layer = if (onCard) surfaceContainer else background
    val text = if (onCard) onSurfaceContainer else onBackground
    val summary = if (onCard) onSurfaceContainerVariant else onBackgroundVariant
    val accent = AppThemes.readableOn(primary, layer)
    return copy(
        // BasicComponent 的行标题读 onBackground，普通文字读 onSurface。
        background = layer,
        onBackground = text,
        onBackgroundVariant = summary,
        onSurface = text,
        onSurfaceVariantSummary = summary,
        onSurfaceVariantActions = summary,
        primary = accent,
        onPrimary = AppThemes.readableOn(onPrimary, accent),
        error = AppThemes.readableOn(error, layer),
        // 页签在面板上直接画字，卡内的选项则有自己的选中底。
        onTertiaryContainer = if (onCard) AppThemes.readableOn(accent, tertiaryContainer) else accent,
    )
}

/**
 * 阅读页浮层的底：菜单顶栏、底部面板、设置面板（[ReaderThemeScope] 里的 `background`）。必须与纸面差一档 ——
 * 第一版设置面板就是纸色，又去掉了蒙层，面板的上沿等于不存在：正文直接撞进面板、最后一行被拦腰截断，
 * 连面板的圆角都看不见（纸色上的纸色）。差了这一档，圆角上沿就是浮层的边。
 */
@Composable
@ReadOnlyComposable
internal fun readerOverlayColor(): Color = MiuixTheme.colorScheme.background

/**
 * [paper] 这张纸上的浮层色（[ReaderThemeScope] 的 `background`）：浅纸压深一档（和它的 `surfaceContainerHigh` 同一档），
 * 深纸提亮一档（比卡暗：深纸的卡是提亮 0.18 的 `surfaceContainerHigh`）。
 * 抽成纯函数是为了 JVM 单测能挨款纸算玻璃上的对比度（ReaderGlassTest）
 */
internal fun readerOverlayOf(paper: Color): Color =
    if (paper.luminance() > 0.5f) paper.darken(READER_OVERLAY_STEP) else paper.lighten(READER_OVERLAY_STEP)

private const val READER_OVERLAY_STEP = 0.10f

internal fun readerCardOf(paper: Color): Color =
    if (paper.luminance() > 0.5f) paper else paper.lighten(0.18f)

/**
 * 浮层强调色会跟随纸张的色相，用在正文里容易与旁白混在一起（尤其是墨蓝纸）。
 * 自动优先蓝色，和正文太近就选色差更大的暖色。用户原色单独保存，只在纸上难读时修正明暗。
 */
internal fun dialogueInk(theme: ReaderTheme, custom: Int?): Color {
    val paper = Color(theme.background)
    if (custom != null) return AppThemes.readableOn(Color(custom), paper)

    val black = AppThemes.contrast(paper, Color.Black)
    val white = AppThemes.contrast(paper, Color.White)
    val darkInk = black >= white
    val minimum = if (maxOf(black, white) >= 7f) 7f else 4.5f
    val blue = AppThemes.readableOn(if (darkInk) Color(0xFF0055EF) else Color(0xFF42C9FF), paper, minimum)
    val body = Color(theme.textColor)
    val distance = inkDistance(blue, body)
    if (distance >= MIN_INK_DISTANCE) return blue
    val warm = AppThemes.readableOn(if (darkInk) Color(0xFFBB0053) else Color(0xFFFFC04A), paper, minimum)
    return if (inkDistance(warm, body) > distance) warm else blue
}

/** 等亮度的蓝字和红字也能辨认。用 Oklab 色差评估与旁白的区别，独立于纸面明暗对比度。 */
private fun inkDistance(a: Color, b: Color): Float {
    val first = a.convert(ColorSpaces.Oklab)
    val second = b.convert(ColorSpaces.Oklab)
    val dl = first.red - second.red
    val da = first.green - second.green
    val db = first.blue - second.blue
    return dl * dl + da * da + db * db
}

private const val MIN_INK_DISTANCE = 0.15f * 0.15f

internal fun similarDialogueInk(ink: Color, theme: ReaderTheme): Boolean =
    inkDistance(ink, Color(theme.textColor)) < MIN_INK_DISTANCE

/**
 * 设置面板里的分组卡（[ReaderThemeScope] 里的 `surfaceContainer`）。与 App 设置页同一个思路：
 * 浅色是「灰底白卡」、深色是「暗底亮卡」。卡里未选中的分段按钮是 `surfaceContainerHighest`，在两种纸上都与卡差得开。
 */
@Composable
@ReadOnlyComposable
internal fun readerCardColor(): Color = MiuixTheme.colorScheme.surfaceContainer

/**
 * 阅读浮层的强调色**跟着纸走**：有颜色的纸取纸的色相，压成一个够浓的强调色；无色的纸（净白、灰岩、夜色、纯黑……）
 * 才沿用 App 主色 [appAccent]。结果还要过一道 [AppThemes.readableOn]，这里只管色相。
 *
 * 从前一律用 App 主色。App 默认换成 HyperOS 蓝之后，象牙纸的设置面板上，选中的分段是一块深蓝、选中的 chip
 * 是蓝混米色的一层灰、滑块又是另一种淡蓝，三种蓝压在暖色纸上，被指出「主题颜色不一致」。
 * 无色的纸配蓝没有冲突（HyperOS 自己就是白底配蓝），所以只换有色的那几款。
 *
 * - 黄到橙这一段（米、象牙、牛皮，色相 15°~70°）统一取 [WARM_ACCENT_HUE] 的褐色：照纸的色相取，
 *   45° 上下压浓了是发绿的土黄，难看；褐色才是这几款纸上读着顺眼的那一种「墨」。
 * - 其余（青竹、墨蓝、自定义的粉纸……）直接用纸的色相。
 * - 浓度、明度按纸的深浅各取一档：浅纸上是压深的浓色，深纸上是提亮的柔色（对齐 App 深色预设的强调色）。
 */
internal fun paperAccent(paper: Color, appAccent: Color): Color {
    val max = maxOf(paper.red, paper.green, paper.blue)
    val min = minOf(paper.red, paper.green, paper.blue)
    val saturation = if (max <= 0f) 0f else (max - min) / max
    if (saturation < NEUTRAL_PAPER_SATURATION) return appAccent
    val hue = hueOf(paper.red, paper.green, paper.blue, max, min)
    val accentHue = if (hue in WARM_PAPER_HUES) WARM_ACCENT_HUE else hue
    return if (paper.luminance() > 0.5f) {
        Color.hsv(accentHue, LIGHT_PAPER_ACCENT_SATURATION, LIGHT_PAPER_ACCENT_VALUE)
    } else {
        Color.hsv(accentHue, DARK_PAPER_ACCENT_SATURATION, DARK_PAPER_ACCENT_VALUE)
    }
}

/** RGB → 色相（0~360°）。不走 android.graphics.Color：那是 Android 桩，JVM 单测里调不了 */
private fun hueOf(r: Float, g: Float, b: Float, max: Float, min: Float): Float {
    val delta = max - min
    if (delta <= 0f) return 0f
    val h = when (max) {
        r -> ((g - b) / delta).mod(6f)
        g -> (b - r) / delta + 2f
        else -> (r - g) / delta + 4f
    }
    return h * 60f
}

/** 纸的 HSV 饱和度低于它就算「无色」：灰岩（0.03）是暖灰但几乎无色，象牙（0.06）已经看得出米色 */
private const val NEUTRAL_PAPER_SATURATION = 0.05f
private val WARM_PAPER_HUES = 15f..70f
private const val WARM_ACCENT_HUE = 30f
private const val LIGHT_PAPER_ACCENT_SATURATION = 0.6f
private const val LIGHT_PAPER_ACCENT_VALUE = 0.5f
private const val DARK_PAPER_ACCENT_SATURATION = 0.45f
private const val DARK_PAPER_ACCENT_VALUE = 0.85f

private fun Color.darken(amount: Float): Color =
    Color(
        red = (red * (1 - amount)).coerceIn(0f, 1f),
        green = (green * (1 - amount)).coerceIn(0f, 1f),
        blue = (blue * (1 - amount)).coerceIn(0f, 1f),
        alpha = alpha,
    )

private fun Color.lighten(amount: Float): Color =
    Color(
        red = (red + (1 - red) * amount).coerceIn(0f, 1f),
        green = (green + (1 - green) * amount).coerceIn(0f, 1f),
        blue = (blue + (1 - blue) * amount).coerceIn(0f, 1f),
        alpha = alpha,
    )
