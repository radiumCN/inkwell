package com.radium.inkwell.ui.settings

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.rememberBarBlurDeferral
import com.radium.inkwell.ui.components.AppSlider
import com.radium.inkwell.ui.components.AppSurface
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.ColorSwatchChoice
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.ReadingProgressMeter
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SegmentedChoice
import com.radium.inkwell.ui.components.SettingBlock
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.settingsCardColor
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.topBarScroll
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppThemes
import com.radium.inkwell.ui.theme.ThemeConfig
import com.radium.inkwell.ui.theme.ThemeMode
import com.radium.inkwell.ui.theme.ThemePreset
import com.radium.inkwell.ui.theme.hsvToColor
import com.radium.inkwell.ui.theme.rememberWallpaperColors
import com.radium.inkwell.ui.theme.toArgbLong
import com.radium.inkwell.ui.theme.toHsv
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun ThemeSettingsScreen(onBack: () -> Unit) {
    val prefs = koinInject<AppPrefs>()
    val scope = rememberCoroutineScope()
    // 预热好的那份：冷流配 initialValue 的话，进页先按默认画一帧，选中态与预览跟着跳一下
    val config = prefs.themeState.collectAsStateWithLifecycle().value ?: ThemeConfig()

    fun update(new: ThemeConfig) {
        scope.launch { prefs.setThemeConfig(new) }
    }

    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()
    val scroll = rememberScrollState()
    AppScaffold(
        modifier = Modifier.topBarScroll(topBarScroll),
        topBar = { AppTopBar("主题外观", topBarScroll, onBack = onBack, containerColor = pageColor) },
        containerColor = pageColor,
        deferBarBlur = rememberBarBlurDeferral(scroll),
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding.horizontalOnly())
                .pageScroll()
                .verticalScroll(scroll, overscrollEffect = null)
                .padding(
                    top = padding.calculateTopPadding() + Dimens.gapS,
                    bottom = padding.calculateBottomPadding() + Dimens.gapXXL,
                ),
        ) {
            SectionHeader("模式")
            SettingGroup {
                SettingBlock {
                    SegmentedChoice(
                        options = ThemeMode.entries.map { it.label },
                        selectedIndex = ThemeMode.entries.indexOf(config.mode),
                        onSelect = { update(config.copy(mode = ThemeMode.entries[it])) },
                    )
                }
            }

            ThemePresetSection(
                title = "日间主题",
                dark = false,
                presets = AppThemes.lightPresets,
                selectedId = config.lightPreset,
                customAccent = Color(config.customLightSeed),
                customBackground = Color(config.customLightBg),
                onSelect = { update(config.copy(lightPreset = it)) },
                onCustomChange = { seed, background ->
                    update(config.copy(customLightSeed = seed.toArgbLong(), customLightBg = background.toArgbLong()))
                },
            )

            ThemePresetSection(
                title = "夜间主题",
                dark = true,
                presets = AppThemes.darkPresets,
                selectedId = config.darkPreset,
                customAccent = Color(config.customDarkSeed),
                customBackground = Color(config.customDarkBg),
                onSelect = { update(config.copy(darkPreset = it)) },
                onCustomChange = { seed, background ->
                    update(config.copy(customDarkSeed = seed.toArgbLong(), customDarkBg = background.toArgbLong()))
                },
            )
        }
    }
}

@Composable
private fun ThemePresetSection(
    title: String,
    dark: Boolean,
    presets: List<ThemePreset>,
    selectedId: String,
    customAccent: Color,
    customBackground: Color,
    onSelect: (String) -> Unit,
    onCustomChange: (Color, Color) -> Unit,
) {
    // Android 12 起可直接用系统色阶画两色样本。选中壁纸后再用全局主题同源的 Monet 配色画完整预览。
    val wallpaper = if (selectedId == AppThemes.DYNAMIC || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        rememberWallpaperColors(dark)
    } else {
        null
    }
    val wallpaperSwatch = if (wallpaper != null) {
        wallpaper.background to wallpaper.primary
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dark) {
        colorResource(android.R.color.system_neutral1_900) to colorResource(android.R.color.system_accent1_200)
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        colorResource(android.R.color.system_neutral1_10) to colorResource(android.R.color.system_accent1_600)
    } else {
        customBackground to customAccent
    }

    SectionHeader(title)
    SettingGroup {
        Column(Modifier.padding(vertical = Dimens.gapM)) {
            PresetRow(
                presets = presets,
                wallpaper = wallpaperSwatch,
                selectedId = selectedId,
                customAccent = customAccent,
                customBg = customBackground,
                onSelect = onSelect,
            )
            if (selectedId == AppThemes.CUSTOM) {
                CustomThemeEditor(dark, customAccent, customBackground, onCustomChange)
            } else {
                val scheme = if (selectedId == AppThemes.DYNAMIC && wallpaper != null) {
                    wallpaper
                } else {
                    (presets.firstOrNull { it.id == selectedId } ?: presets.first()).scheme
                }
                SchemePreview(
                    scheme = scheme,
                    modifier = Modifier.padding(
                        start = Dimens.listHorizontal,
                        end = Dimens.listHorizontal,
                        top = Dimens.gapM,
                    ),
                )
            }
        }
    }
}

/**
 * 「跟随壁纸」+ 预设色板行 + 「自定义」入口。
 *
 * 壁纸放在最前：它是「不用挑」的那个选项，跟系统别的 App 一个颜色；挑不中意再往后看预设、最后自己调。
 */
@Composable
private fun PresetRow(
    presets: List<ThemePreset>,
    wallpaper: Pair<Color, Color>,
    selectedId: String,
    customAccent: Color,
    customBg: Color,
    onSelect: (String) -> Unit,
) {
    // 横向可滚：壁纸 + 6 个预设 + 自定义 = 8 个 52dp 色块，固定 Row 里会被挤扁或溢出屏幕
    val scroll = rememberScrollState()
    // 选中的那颗横滚进视野：进页时选中项可能在条外（上次选了最右的「自定义」），
    // 勾画在看不见的地方等于没选。同 ChipRow 的 bringSelectedIntoView
    val selectedRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(selectedId) {
        // 等这一帧排好版：新选中的那颗刚挂上 requester，还没有位置
        withFrameNanos { }
        selectedRequester.bringIntoView()
    }
    // 两侧渐隐只需覆盖色板边缘。在绘制阶段读滚动边界，不为显隐重新布局整行。
    val fade = settingsCardColor()
    Row(
        Modifier
            .drawWithCache {
                val width = Dimens.gapXL.toPx().coerceAtMost(size.width / 2f)
                val strip = Size(width, size.height)
                val right = Offset(size.width - width, 0f)
                val clear = fade.copy(alpha = 0f)
                val leftFade = Brush.horizontalGradient(listOf(fade, clear), endX = width)
                val rightFade = Brush.horizontalGradient(listOf(clear, fade), startX = right.x, endX = size.width)
                val rtl = layoutDirection == LayoutDirection.Rtl
                onDrawWithContent {
                    drawContent()
                    val showLeft = if (rtl) scroll.canScrollForward else scroll.canScrollBackward
                    val showRight = if (rtl) scroll.canScrollBackward else scroll.canScrollForward
                    if (showLeft) drawRect(leftFade, size = strip)
                    if (showRight) drawRect(rightFade, right, strip)
                }
            }
            .horizontalScroll(scroll)
            .selectableGroup()
            // 内缩放在滚动内容里：色板随内容滚到卡片边缘，而不是在内缩线上被截断
            .padding(horizontal = Dimens.listHorizontal),
        horizontalArrangement = Arrangement.spacedBy(Dimens.gapM),
    ) {
        val bring = { id: String ->
            if (selectedId == id) Modifier.bringIntoViewRequester(selectedRequester) else Modifier
        }
        ColorSwatchChoice(
            bg = wallpaper.first,
            accent = wallpaper.second,
            label = "跟随壁纸",
            selected = selectedId == AppThemes.DYNAMIC,
            onClick = { onSelect(AppThemes.DYNAMIC) },
            modifier = bring(AppThemes.DYNAMIC),
        )
        presets.forEach { preset ->
            ColorSwatchChoice(
                bg = preset.previewBg,
                accent = preset.previewAccent,
                label = preset.label,
                selected = selectedId == preset.id,
                onClick = { onSelect(preset.id) },
                modifier = bring(preset.id),
            )
        }
        ColorSwatchChoice(
            bg = customBg,
            accent = customAccent,
            label = "自定义",
            selected = selectedId == AppThemes.CUSTOM,
            onClick = { onSelect(AppThemes.CUSTOM) },
            modifier = bring(AppThemes.CUSTOM),
        )
    }
}

/**
 * 一套配色的分层迷你预览：页面底（surface）上的标题与强调按钮、一张卡片（surfaceContainer）、
 * 一行选中项（tertiaryContainer）。只预览底色与强调色的话，换主题后卡片、选中行的颜色对不上预览。
 *
 * [CustomThemeEditor] 与预设色板共用：编辑器里预览跟滑块走，预设选中谁就预览谁。
 */
@Composable
private fun SchemePreview(scheme: Colors, modifier: Modifier = Modifier) {
    val radius = AppShapes.radiusMedium
    val textStyles = MiuixTheme.textStyles
    Column(
        modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = "主题效果预览，示例书籍和阅读进度" }
            .squircleSurface(scheme.surface, radius)
            .squircleBorder(Dimens.strokeThin, MiuixTheme.colorScheme.dividerLine, radius)
            .padding(Dimens.gapM),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "小院记",
                    style = textStyles.headline2,
                    fontWeight = FontWeight.Medium,
                    color = scheme.onSurface,
                )
                Text(
                    "阅读预览 · 已读 38%",
                    style = textStyles.footnote1,
                    color = scheme.onSurfaceVariantSummary,
                )
            }
            Text(
                "继续阅读",
                Modifier
                    .background(scheme.primary, AppShapes.small)
                    .padding(horizontal = Dimens.gapM, vertical = Dimens.gapXS),
                style = textStyles.footnote1,
                color = scheme.onPrimary,
            )
        }
        ReadingProgressMeter(
            progress = 0.38f,
            color = scheme.primary,
            trackColor = scheme.surfaceContainerHighest,
            modifier = Modifier.padding(top = Dimens.gapM),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = Dimens.gapM)
                .squircleSurface(scheme.surfaceContainer, radius)
                .padding(Dimens.gapXS),
        ) {
            Text(
                "第 5 章　檐下",
                Modifier.padding(horizontal = Dimens.gapM, vertical = Dimens.listVertical),
                style = textStyles.body2,
                color = scheme.onSurfaceContainer,
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .squircleSurface(scheme.tertiaryContainer, AppShapes.radiusSmall)
                    .padding(horizontal = Dimens.gapM, vertical = Dimens.listVertical),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "第 6 章　春雨",
                    Modifier.weight(1f),
                    style = textStyles.body2,
                    color = scheme.onTertiaryContainer,
                )
                Text(
                    "在读",
                    style = textStyles.footnote1,
                    color = scheme.onTertiaryContainer,
                )
            }
        }
    }
}

/**
 * 自定义主题编辑：强调色 HSV 三滑条 + 背景（暖度 / 明度）+ 实时预览。
 * 滑动过程用本地状态，松手落库。
 */
@Composable
private fun CustomThemeEditor(
    dark: Boolean,
    seed: Color,
    background: Color,
    onChange: (seed: Color, bg: Color) -> Unit,
) {
    // 从当前颜色反解 HSV / 背景参数作为滑条初值
    val seedHsv = remember(seed) { seed.toHsv() }
    var hue by remember { androidx.compose.runtime.mutableFloatStateOf(seedHsv[0]) }
    var sat by remember { androidx.compose.runtime.mutableFloatStateOf(seedHsv[1]) }
    var value by remember { androidx.compose.runtime.mutableFloatStateOf(seedHsv[2]) }
    val bgHsv = remember(background) { background.toHsv() }
    // 背景：色相固定暖色系，用「暖度=饱和度」「明度」两个参数
    var bgWarmth by remember { androidx.compose.runtime.mutableFloatStateOf(bgHsv[1]) }
    var bgValue by remember { androidx.compose.runtime.mutableFloatStateOf(bgHsv[2]) }

    fun currentSeed() = hsvToColor(hue, sat, value)
    fun currentBg(): Color {
        val v = if (dark) bgValue.coerceIn(0f, 0.25f) else bgValue.coerceIn(0.85f, 1f)
        return hsvToColor(45f, bgWarmth.coerceIn(0f, 0.12f), v)
    }

    // 拖色相 / 明度滑块时每帧都会重组：输入没变就别重推整套配色
    val seed = currentSeed()
    val bg = currentBg()
    val previewScheme = remember(seed, bg, dark) { AppThemes.schemeFrom(seed, bg, dark) }

    AppSurface(
        cornerRadius = AppShapes.radiusMedium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Dimens.listHorizontal, end = Dimens.listHorizontal, top = Dimens.gapM),
        // 编辑器是卡里再凹一层的托盘：取页面底 surface（浅色比卡深一档、深色比卡暗一档），
        // 别用半透明色 —— 深色/自定义下会发灰发脏
        color = MiuixTheme.colorScheme.surface,
    ) {
        Column(Modifier.padding(Dimens.gapL)) {
            // 实时预览与预设色板共用 [SchemePreview]：分层画「标题 + 按钮 + 卡片行 + 选中行」，
            // 只预览底色与强调色的话，换主题后卡片、选中行的颜色对不上预览
            SchemePreview(previewScheme)

            // 拖动只更新本地预览，松手（onFinished）才落库：避免每帧写 DataStore 与全局主题抖动
            val commit = { onChange(currentSeed(), currentBg()) }
            LabeledSlider("强调色 · 色相", hue, 0f..360f, { hue = it }, commit)
            LabeledSlider("强调色 · 饱和度", sat, 0f..1f, { sat = it }, commit)
            LabeledSlider("强调色 · 明度", value, 0.2f..1f, { value = it }, commit)
            LabeledSlider("背景 · 暖度", bgWarmth, 0f..0.12f, { bgWarmth = it }, commit)
            LabeledSlider(
                if (dark) "背景 · 明度（纯黑 ↔ 深灰）" else "背景 · 明度",
                bgValue,
                if (dark) 0f..0.25f else 0.85f..1f,
                { bgValue = it }, commit,
            )
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = Dimens.gapXS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            Modifier.width(Dimens.sliderLabelWidth),
            style = MiuixTheme.textStyles.footnote2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        // 全项目最后一处裸 Slider。它和阅读菜单里的滑块本该长得一样
        AppSlider(
            value = value.coerceIn(range),
            onValueChange = onChange,
            onValueChangeFinished = onFinished,
            valueRange = range,
            modifier = Modifier.weight(1f),
            label = label,
        )
    }
}
