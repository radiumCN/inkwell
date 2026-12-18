package com.radium.inkwell.ui.components

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.settings.updateTagColors
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.theme.Colors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 封面毛玻璃上的字读不读得清。
 *
 * 糊得再狠，一张几乎纯色的封面糊开还是那个颜色，所以按**最坏的封面**算：浅色主题的字是深色，最坏是一张纯黑封面；
 * 深色主题反过来是纯白。只算薄底叠在封面上，不算 Colored Thick 混色 —— 那组混色在浅色下只会把黑往亮处提、
 * 深色下只会把白往暗处压，都是帮字的，不算它是往保守里算。
 */
class CoverGlassTest {

    @Test
    fun `自定义深色背景的白封面与黑封面在柔光和磨砂下保留内容色`() {
        val custom = AppThemes.schemeFrom(Color(0xFF9E9E9E), Color(0xFF404040), dark = true)
        for ((scheme, dark) in schemes + (custom to true)) {
            for (mosaic in listOf(false, true)) {
                val card = scheme.surfaceContainer
                val veil = assertNotNull(readableCoverVeil(card, scheme.onSurface, dark, mosaic))
                if (scheme === custom && !mosaic) assertTrue(veil.alpha > CARD_VEIL_DARK)
                for (soft in listOf(true, false)) for (cover in listOf(Color.Black, Color.White)) {
                    val under = if (soft) Color.White.copy(alpha = softGlowAlpha(dark)).compositeOver(cover) else cover
                    assertTrue(contrast(scheme.onSurface, veil.compositeOver(under)) >= 4.5f)
                }
            }
        }
        assertNull(readableCoverVeil(Color.Gray, Color.Gray, dark = true))
    }

    private fun contrast(a: Color, b: Color): Float {
        val l1 = maxOf(a.luminance(), b.luminance()) + 0.05f
        val l2 = minOf(a.luminance(), b.luminance()) + 0.05f
        return l1 / l2
    }

    /** 半透明前景叠到不透明底色上的实际颜色（sRGB 里混，和 Compose 画出来的一样） */
    private fun over(fg: Color, bg: Color): Color = Color(
        red = fg.red * fg.alpha + bg.red * (1 - fg.alpha),
        green = fg.green * fg.alpha + bg.green * (1 - fg.alpha),
        blue = fg.blue * fg.alpha + bg.blue * (1 - fg.alpha),
    )

    private fun worstCover(dark: Boolean) = if (dark) Color.White else Color.Black

    @Test
    fun `默认书封上半透明书名与每种底色的对比度不低于 4 点 5`() {
        COVER_PALETTE.forEach { color ->
            assertTrue(contrast(over(COVER_TITLE_INK, color), color) >= 4.5f, "书封底色 $color")
        }
    }

    /** 预设 + 几组极端的自定义配色（与 AppThemesTest 同一批） */
    private val schemes = buildList {
        AppThemes.lightPresets.forEach { add(it.scheme to false) }
        AppThemes.darkPresets.forEach { add(it.scheme to true) }
        listOf(
            Triple(Color(0xFF92400E), Color(0xFFFFFBEB), false),
            Triple(Color(0xFF2B3A55), Color(0xFFFFFFFF), false),
            Triple(Color(0xFFE8A33D), Color(0xFF17140F), true),
            Triple(Color(0xFF9E9E9E), Color(0xFF000000), true),
            Triple(Color(0xFF00BCD4), Color(0xFFF0FDFF), false),
        ).forEach { (seed, bg, dark) -> add(AppThemes.schemeFrom(seed, bg, dark) to dark) }
    }

    /** [text] 压在「[base] 色以 alpha 叠在最坏封面上」的底上，够不够 4.5:1 */
    private fun readable(text: Color, base: Color, alpha: Float, dark: Boolean): Boolean {
        val bg = over(base.copy(alpha = alpha), worstCover(dark))
        return contrast(over(text, bg), bg) >= 4.5f
    }

    /** 这套配色里，薄底最少要多厚这几种字才都读得清（二分到千分之一） */
    private fun minAlpha(base: Color, texts: List<Color>, dark: Boolean): Float {
        var lo = 0f
        var hi = 1f
        repeat(10) {
            val mid = (lo + hi) / 2
            if (texts.all { readable(it, base, mid, dark) }) hi = mid else lo = mid
        }
        return hi
    }

    /** 浅色、深色各自最难的那套配色要多厚；常量必须不比它薄。失败信息里直接报出要改成多少 */
    private fun assertVeil(name: String, light: Float, dark: Float, need: (Colors, Boolean) -> Float) {
        for ((isDark, actual) in listOf(false to light, true to dark)) {
            val worst = schemes.filter { it.second == isDark }.maxOf { (s, d) -> need(s, d) }
            assertTrue(
                actual >= worst,
                "$name（${if (isDark) "深色" else "浅色"}）薄底 $actual 不够，最难的配色要 ${"%.3f".format(worst)}",
            )
        }
    }

    @Test
    fun `封面卡和详情头图区分两种玻璃且实色不分配材质`() {
        assertNull(PopupStyle.SOLID.glassMaterialOrNull())
        val soft = assertNotNull(PopupStyle.SOFT_GLASS.glassMaterialOrNull())
        val frosted = assertNotNull(PopupStyle.GLASS.glassMaterialOrNull())
        assertTrue(soft.soft && !frosted.soft)
        assertEquals(14.dp, soft.coverRadius)
        assertEquals(20.dp, frosted.coverRadius)
        assertTrue(soft.coverRadius < frosted.coverRadius)
    }

    @Test
    fun `玻璃卡上的字压在最坏的封面上也够 4点5 比 1`() {
        assertVeil("玻璃卡正文", CARD_VEIL_LIGHT, CARD_VEIL_DARK) { s, dark ->
            minAlpha(s.surfaceContainer, listOf(s.onSurface), dark)
        }
        // coverGlassVeil 用的就是这两个常量
        schemes.forEach { (s, dark) ->
            assertTrue(readable(s.onSurface, s.surfaceContainer, coverGlassVeil(s.surfaceContainer, dark).alpha, dark))
        }
    }

    @Test
    fun `重复提示卡上的字压在最坏的封面上也够 4点5 比 1`() {
        // 几张封面并排糊开，最坏同单张封面：浅色主题一片纯黑、深色一片纯白。卡里只有 onSurface 一种字色
        assertVeil("重复提示卡", MOSAIC_VEIL_LIGHT, MOSAIC_VEIL_DARK) { s, dark ->
            minAlpha(s.surfaceContainer, listOf(s.onSurface), dark)
        }
        schemes.forEach { (s, dark) ->
            val veil = coverGlassVeil(s.surfaceContainer, dark, mosaic = true)
            assertTrue(veil.alpha > coverGlassVeil(s.surfaceContainer, dark).alpha)
            assertTrue(readable(s.onSurface, s.surfaceContainer, veil.alpha, dark))
        }
    }

    @Test
    fun `详情页头部最淡的小字压在最坏的封面上也够 4点5 比 1`() {
        // 书名 onSurface、作者与章数 onSurfaceVariantSummary、简介 onSurfaceSecondary
        assertVeil("详情页头部", HEADER_VEIL_LIGHT, HEADER_VEIL_DARK) { s, dark ->
            minAlpha(s.surface, listOf(s.onSurface, s.onSurfaceVariantSummary, s.onSurfaceSecondary), dark)
        }
        schemes.forEach { (s, dark) ->
            val alpha = coverHeaderVeil(s.surface, dark).alpha
            listOf(s.onSurface, s.onSurfaceVariantSummary, s.onSurfaceSecondary).forEach {
                assertTrue(readable(it, s.surface, alpha, dark))
            }
        }
    }

    @Test
    fun `详情页在自定义纸色和极端封面间校正标题摘要简介与取色按钮`() {
        val pages = listOf(0xFF404040, 0xFF777777, 0xFFA0A0A0)
        for (page in pages) {
            val scheme = AppThemes.schemeFrom(Color.Gray, Color(page), dark = true)
            for (style in PopupStyle.entries) {
                val palette = CoverHeaderPalette(scheme, style)
                val glass = style.usesGlass && page != 0xFF777777
                assertTrue((palette.material != null) == glass, "详情背景 page=$page style=$style")
                val surfaces = if (glass) {
                    listOf(palette.page, over(palette.veil, Color.White), over(palette.veil, Color.Black))
                } else listOf(palette.page)
                for (bg in surfaces) {
                    for (ink in listOf(palette.title, palette.summary, palette.body, palette.action)) {
                        assertTrue(contrast(over(ink, bg), bg) >= 4.5f, "详情文字 $style page=$page ink=$ink bg=$bg")
                    }
                }
            }
        }
    }

    @Test
    fun `详情封面取色后透明操作按钮在三种风格下仍可读`() {
        schemes.forEach { (s, dark) ->
            PopupStyle.entries.forEach { style ->
                val floor = if (style.usesGlass) over(coverHeaderVeil(s.surface, dark), worstCover(dark)) else s.surface
                listOf(s.primary, Color.Gray, s.surface).forEach { primary ->
                    val color = CoverHeaderPalette(s.copy(primary = primary), style).action
                    assertTrue(contrast(color, floor) >= 4.5f, "详情文字按钮 $style dark=$dark primary=$primary")
                }
            }
        }
    }

    @Test
    fun `毛玻璃提示胶囊上的正文与操作键压在最坏的页面上也够 4点5 比 1`() {
        // 胶囊色是 onSecondaryVariant（浅色主题近黑、深色主题近白），最坏的页面内容是和它反着的那一片纯色。
        // 正文定了叠多厚；操作键的颜色是按这块最坏的底现推的（AppSnackbar），推完也得够
        for (isDark in listOf(false, true)) {
            val worst = schemes.filter { it.second == isDark }.maxOf { (s, _) ->
                val container = s.onSecondaryVariant
                val under = if (container.luminance() < 0.5f) Color.White else Color.Black
                var lo = 0f
                var hi = 1f
                repeat(10) {
                    val mid = (lo + hi) / 2
                    if (contrast(s.secondaryVariant, over(container.copy(alpha = mid), under)) >= 4.5f) hi = mid else lo = mid
                }
                hi
            }
            assertTrue(
                SNACKBAR_GLASS_ALPHA >= worst,
                "提示胶囊正文（${if (isDark) "深色" else "浅色"}）叠色 $SNACKBAR_GLASS_ALPHA 不够，最难的配色要 ${"%.3f".format(worst)}",
            )
        }
        schemes.forEach { (s, dark) ->
            val floor = assertNotNull(snackbarGlassContrast(s.onSecondaryVariant)).floor
            val action = AppThemes.readableOn(s.primary, floor)
            assertTrue(contrast(s.secondaryVariant, floor) >= 4.5f, "提示胶囊正文对比不足 dark=$dark")
            assertTrue(contrast(action, floor) >= 4.5f, "提示胶囊操作键推不到 4.5:1 dark=$dark action=$action")
        }
    }

    @Test
    fun `多选操作条与顶栏玻璃按钮上正文和删除键压在最坏的页面上也够 4点5 比 1`() {
        // 操作条浮在列表上（书架网格里一排封面），最坏同封面玻璃卡：浅色下面一片纯黑、深色下面一片纯白。
        // 正文 onSurface 由薄底保证；「删除」的 error 红有的配色放在不透明的卡片上都不到 4.5:1，加厚薄底救不回来，
        // 所以是按这块最坏的底现推的（同提示胶囊的操作键），推完也得够。
        // 同一块玻璃（FloatingGlassBar）还托着书架的隐藏区胶囊：「无法上锁」那行说明色也是现推的。
        // 顶栏的玻璃圆按钮 / 胶囊（BarButtonGroup）也是这块玻璃、读同一层薄底：图标是 onSurface，
        // 最坏是书籍详情页头部那张纯黑的封面从圆底下透上来
        assertVeil("多选操作条 / 顶栏玻璃按钮", TOOLBAR_VEIL_LIGHT, TOOLBAR_VEIL_DARK) { s, dark ->
            minAlpha(s.surfaceContainer, listOf(s.onSurface), dark)
        }
        schemes.forEach { (s, dark) ->
            val floor = assertNotNull(toolbarGlassContrast(s.surfaceContainer, dark)).floor
            val delete = AppThemes.readableOn(s.error, floor)
            val summary = AppThemes.readableOn(s.onSurfaceVariantSummary, floor)
            assertTrue(contrast(delete, floor) >= 4.5f, "操作条删除键推不到 4.5:1 dark=$dark")
            assertTrue(contrast(summary, floor) >= 4.5f, "隐藏区胶囊说明字推不到 4.5:1 dark=$dark")
            assertTrue(contrast(s.onSurface, floor) >= 4.5f, "操作条正文对比不足 dark=$dark")
        }
    }

    @Test
    fun `独立窗口对话框与底部面板的文字在不透明主题底色上保留对比度`() {
        schemes.forEach { (s, dark) ->
            assertEquals(1f, s.background.alpha)
            listOf(s.onSurface, s.onSurfaceSecondary, s.onSurfaceVariantSummary).forEach { color ->
                assertTrue(contrast(over(color, s.background), s.background) >= 4.5f, "独立窗口文字对比不足 dark=$dark")
            }
        }
    }

    @Test
    fun `同窗口磨砂弹层（面板、对话框、菜单）在最差背景下文字与操作色均够 4点5 比 1`() {
        val cases = listOf(
            Triple("磨砂底部面板", SHEET_GLASS_TOP_LIGHT, SHEET_GLASS_TOP_DARK),
            Triple("磨砂对话框", DIALOG_GLASS_TOP_LIGHT, DIALOG_GLASS_TOP_DARK),
            Triple("磨砂弹出菜单", MENU_GLASS_TOP_LIGHT, MENU_GLASS_TOP_DARK),
        )
        cases.forEach { (name, lightAlpha, darkAlpha) ->
            assertVeil(name, lightAlpha, darkAlpha) { s, dark ->
                val base = if (name == "磨砂弹出菜单") s.surfaceContainer else s.background
                minAlpha(base, listOf(s.onSurface), dark)
            }
            schemes.forEach { (s, dark) ->
                val base = if (name == "磨砂弹出菜单") s.surfaceContainer else s.background
                val alpha = if (dark) darkAlpha else lightAlpha
                val floor = overlayGlassFloor(base, alpha, dark)
                val palette = assertNotNull(popupGlassPalette(s, base, alpha, dark))
                val adjusted = palette.colors
                val style = palette.style
                listOf(
                    Triple("正文", adjusted.onSurface, 4.5f),
                    Triple("副文", adjusted.onSurfaceSecondary, 4.5f),
                    Triple("摘要", adjusted.onSurfaceVariantSummary, 4.5f),
                    Triple("分组标题", adjusted.onBackgroundVariant, 4.5f),
                    Triple("文字按钮", style.readablePrimary, GLASS_ACCENT_MIN_CONTRAST),
                    Triple("危险操作", adjusted.error, 4.5f),
                ).forEach { (slot, color, minRatio) ->
                    assertTrue(
                        contrast(over(color, floor), floor) >= minRatio,
                        "$name $slot 对比度不足 dark=$dark floor=$floor color=$color min=$minRatio",
                    )
                }
            }
        }
    }

    @Test
    fun `磨砂弹层内卡与玻璃次按钮在最差底色上文字对比度够 4点5 比 1`() {
        schemes.forEach { (s, dark) ->
            val topAlpha = sheetGlassTopAlpha(dark)
            val sheetFloor = overlayGlassFloor(s.background, topAlpha, dark)
            val sheetPalette = assertNotNull(popupGlassPalette(s, s.background, topAlpha, dark))
            val style = sheetPalette.style
            val cardFloor = over(style.innerCardColor, sheetFloor)
            val adjusted = sheetPalette.colors
            assertTrue(
                contrast(over(adjusted.onSurface, cardFloor), cardFloor) >= 4.5f,
                "玻璃内卡正文对比不足 dark=$dark",
            )
            assertTrue(
                contrast(over(adjusted.onSurfaceVariantSummary, cardFloor), cardFloor) >= 4.5f,
                "玻璃内卡摘要对比不足 dark=$dark",
            )
            val dialogTopAlpha = dialogGlassTopAlpha(dark)
            val dialogFloor = overlayGlassFloor(s.background, dialogTopAlpha, dark)
            val dialogPalette = assertNotNull(popupGlassPalette(s, s.background, dialogTopAlpha, dark))
            val dialogStyle = dialogPalette.style
            val pillFloor = over(dialogStyle.pillButtonColor, dialogFloor)
            val dialogAdjusted = dialogPalette.colors
            assertTrue(
                contrast(over(dialogAdjusted.onSurface, pillFloor), pillFloor) >= 4.5f,
                "玻璃次按钮对比不足 dark=$dark",
            )
        }
    }

    @Test
    fun `柔光玻璃弹层（面板、对话框、菜单）与内卡在最差背景下文字与操作色均达标`() {
        val cases = listOf(
            Triple("柔光底部面板", SOFT_SHEET_GLASS_TOP_LIGHT, SOFT_SHEET_GLASS_TOP_DARK),
            Triple("柔光对话框", SOFT_DIALOG_GLASS_TOP_LIGHT, SOFT_DIALOG_GLASS_TOP_DARK),
            Triple("柔光弹出菜单", SOFT_MENU_GLASS_TOP_LIGHT, SOFT_MENU_GLASS_TOP_DARK),
        )
        cases.forEach { (name, lightAlpha, darkAlpha) ->
            schemes.forEach { (s, dark) ->
                val base = if (name == "柔光弹出菜单") s.surfaceContainer else s.background
                val alpha = if (dark) darkAlpha else lightAlpha
                val floor = overlayGlassFloor(base, alpha, dark, soft = true)
                val palette = assertNotNull(popupGlassPalette(s, base, alpha, dark, soft = true))
                val adjusted = palette.colors
                val style = palette.style
                val cardFloor = over(style.innerCardColor, floor)
                listOf(
                    Triple("正文", adjusted.onSurface, 4.5f),
                    Triple("副文", adjusted.onSurfaceSecondary, 4.5f),
                    Triple("摘要", adjusted.onSurfaceVariantSummary, 4.5f),
                    Triple("分组标题", adjusted.onBackgroundVariant, 4.5f),
                    Triple("文字按钮", style.readablePrimary, GLASS_ACCENT_MIN_CONTRAST),
                    Triple("危险操作", adjusted.error, 4.5f),
                ).forEach { (slot, color, minRatio) ->
                    assertTrue(
                        contrast(over(color, floor), floor) >= minRatio,
                        "$name $slot 对比度不足 dark=$dark floor=$floor color=$color min=$minRatio",
                    )
                    assertTrue(
                        contrast(over(color, cardFloor), cardFloor) >= minRatio,
                        "$name 内卡 $slot 对比度不足 dark=$dark cardFloor=$cardFloor color=$color min=$minRatio",
                    )
                }
            }
        }
    }

    @Test
    fun `更新标签在实色和最差玻璃外底及说明内卡上可读`() {
        schemes.forEach { (s, dark) ->
            PopupStyle.entries.forEach { style ->
                val soft = style.isSoftGlass
                val alpha = dialogGlassTopAlpha(dark, soft)
                val palette = if (style.usesGlass) assertNotNull(popupGlassPalette(s, s.background, alpha, dark, soft)) else null
                val glass = palette?.style
                val scheme = palette?.colors ?: s
                val veil = over(s.background.copy(alpha = alpha), worstCover(dark))
                val dialog = when {
                    glass == null -> s.background
                    soft && dark -> Color.White.copy(alpha = softGlowAlpha(dark)).compositeOver(veil)
                    else -> veil
                }
                val panel = glass?.innerCardColor?.compositeOver(dialog) ?: s.surface
                for (accent in listOf(false, true)) {
                    val (bg, fg) = updateTagColors(scheme, glass, accent)
                    for (under in listOf(dialog, panel)) {
                        val floor = bg.compositeOver(under)
                        assertTrue(contrast(over(fg, floor), floor) >= 4.5f, "更新标签 $style dark=$dark accent=$accent")
                    }
                }
            }
        }
    }

    @Test
    fun `柔光玻璃提示胶囊与悬浮提示条在最差页面上正文和操作键均够 4点5 比 1`() {
        schemes.forEach { (s, dark) ->
            val snackFloor = assertNotNull(snackbarGlassContrast(s.onSecondaryVariant, soft = true)).floor
            val snackText = AppThemes.readableOn(s.secondaryVariant, snackFloor)
            val snackAction = AppThemes.readableOn(s.primary, snackFloor)
            assertTrue(contrast(snackText, snackFloor) >= 4.5f, "柔光提示胶囊正文对比不足 dark=$dark")
            assertTrue(contrast(snackAction, snackFloor) >= 4.5f, "柔光提示胶囊操作键对比不足 dark=$dark")

            val barFloor = assertNotNull(toolbarGlassContrast(s.surfaceContainer, dark, soft = true)).floor
            val barDelete = AppThemes.readableOn(s.error, barFloor)
            val barSummary = AppThemes.readableOn(s.onSurfaceVariantSummary, barFloor)
            assertTrue(contrast(s.onSurface, barFloor) >= 4.5f, "柔光悬浮条正文对比不足 dark=$dark")
            assertTrue(contrast(barDelete, barFloor) >= 4.5f, "柔光悬浮条删除键对比不足 dark=$dark")
            assertTrue(contrast(barSummary, barFloor) >= 4.5f, "柔光悬浮条说明字对比不足 dark=$dark")
        }
    }

    @Test
    fun `玻璃的 squircle 形状把圆角半径交给边缘高光`() {
        // miuix-blur 的边缘高光只从 CornerBasedShape 读圆角半径，认不出的 Shape 按短边的一半画 ——
        // 卡片中间多出一个胶囊形的椭圆（0.5.1-beta.1 的「继续阅读」卡）
        val shape = assertIs<CornerBasedShape>(squircleShape(16.dp))
        val size = Size(900f, 400f)
        val density = Density(3f)
        assertEquals(48f, shape.topStart.toPx(size, density))
        assertEquals(48f, shape.bottomEnd.toPx(size, density))
    }

    @Test
    fun `默认封面书名按视觉宽度截断，纯英文书名不再过早截断且不切破代理对`() {
        assertEquals("冬夜渡口", defaultCoverLabel("冬夜渡口长灯", 4))
        assertEquals("Benchmark", defaultCoverLabel("Benchmark", 8))
        assertEquals("Be", defaultCoverLabel("Benchmark", 1))
        assertEquals("Benc", defaultCoverLabel("Benchmark", 2))
        assertEquals("📖书", defaultCoverLabel("📖书名很长", 2))
    }
}
