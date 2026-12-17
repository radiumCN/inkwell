package com.radium.inkwell.ui.components

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.theme.Colors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * 封面毛玻璃上的字读不读得清。
 *
 * 糊得再狠，一张几乎纯色的封面糊开还是那个颜色，所以按**最坏的封面**算：浅色主题的字是深色，最坏是一张纯黑封面；
 * 深色主题反过来是纯白。只算薄底叠在封面上，不算 Colored Thick 混色 —— 那组混色在浅色下只会把黑往亮处提、
 * 深色下只会把白往暗处压，都是帮字的，不算它是往保守里算。
 */
class CoverGlassTest {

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
    }

    @Test
    fun `详情页头部最淡的小字压在最坏的封面上也够 4点5 比 1`() {
        // 书名 onSurface、作者与章数 onSurfaceVariantSummary、简介 onSurfaceSecondary
        assertVeil("详情页头部", HEADER_VEIL_LIGHT, HEADER_VEIL_DARK) { s, dark ->
            minAlpha(s.surface, listOf(s.onSurface, s.onSurfaceVariantSummary, s.onSurfaceSecondary), dark)
        }
        schemes.forEach { (s, dark) ->
            val alpha = coverHeaderVeil(s.surface, dark).alpha
            assertTrue(readable(s.onSurfaceVariantSummary, s.surface, alpha, dark))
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
            val floor = snackbarGlassFloor(s.onSecondaryVariant)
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
            val floor = toolbarGlassFloor(s.surfaceContainer, dark)
            val delete = AppThemes.readableOn(s.error, floor)
            val summary = AppThemes.readableOn(s.onSurfaceVariantSummary, floor)
            assertTrue(contrast(delete, floor) >= 4.5f, "操作条删除键推不到 4.5:1 dark=$dark")
            assertTrue(contrast(summary, floor) >= 4.5f, "隐藏区胶囊说明字推不到 4.5:1 dark=$dark")
            assertTrue(contrast(s.onSurface, floor) >= 4.5f, "操作条正文对比不足 dark=$dark")
        }
    }

    @Test
    fun `毛玻璃弹出列表上的正文、说明和选中项压在最坏的页面上也够 4点5 比 1`() {
        // 正文不靠推：叠色厚度本身就要让 onSurfaceContainer 够 4.5:1（推正文会把它推成纯黑 / 纯白，和说明字分不出层级）
        assertVeil("弹出列表", POPUP_GLASS_ALPHA_LIGHT, POPUP_GLASS_ALPHA_DARK) { s, dark ->
            minAlpha(s.surfaceContainer, listOf(s.onSurfaceContainer), dark)
        }
        // 说明小字按 4.5:1、选中项强调色按 UI 档 3.0:1 在最坏的底上现推（GlassDropdownPopup），推完必须达标
        schemes.forEach { (s, dark) ->
            val floor = popupGlassFloor(s.surfaceContainer, dark)
            listOf(
                Triple("正文", s.onSurfaceContainer, 4.5f),
                Triple("说明", s.onSurfaceVariantSummary, 4.5f),
                Triple("选中项", s.primary, GLASS_ACCENT_MIN_CONTRAST),
            ).forEach { (name, color, minRatio) ->
                val pushed = AppThemes.readableOn(color, floor, minRatio = minRatio)
                assertTrue(contrast(pushed, floor) >= minRatio, "弹出列表$name 推不到 $minRatio:1 dark=$dark")
            }
        }
    }

    @Test
    fun `对话框与底部面板的文字在玻璃底色上保留对比度`() {
        assertVeil("弹层正文", POPUP_PANEL_ALPHA, POPUP_PANEL_ALPHA) { s, dark ->
            minAlpha(s.background, listOf(s.onSurface, s.onSurfaceSecondary, s.onSurfaceVariantSummary), dark)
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
                val adjusted = glassAdjustedScheme(s, base, alpha, dark)
                val style = popupGlassStyle(s, base, alpha, dark)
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
            val style = popupGlassStyle(s, s.background, topAlpha, dark)
            val cardFloor = over(style.innerCardColor, sheetFloor)
            val adjusted = glassAdjustedScheme(s, s.background, topAlpha, dark)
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
            val dialogStyle = popupGlassStyle(s, s.background, dialogTopAlpha, dark)
            val pillFloor = over(dialogStyle.pillButtonColor, dialogFloor)
            val dialogAdjusted = glassAdjustedScheme(s, s.background, dialogTopAlpha, dark)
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
                val floor = overlayGlassFloor(base, alpha, dark)
                val adjusted = glassAdjustedScheme(s, base, alpha, dark, soft = true)
                val style = popupGlassStyle(s, base, alpha, dark, soft = true)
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
    fun `柔光玻璃提示胶囊与悬浮提示条在最差页面上正文和操作键均够 4点5 比 1`() {
        schemes.forEach { (s, dark) ->
            val snackFloor = snackbarGlassFloor(s.onSecondaryVariant, soft = true)
            val snackText = AppThemes.readableOn(s.secondaryVariant, snackFloor)
            val snackAction = AppThemes.readableOn(s.primary, snackFloor)
            assertTrue(contrast(snackText, snackFloor) >= 4.5f, "柔光提示胶囊正文对比不足 dark=$dark")
            assertTrue(contrast(snackAction, snackFloor) >= 4.5f, "柔光提示胶囊操作键对比不足 dark=$dark")

            val barFloor = toolbarGlassFloor(s.surfaceContainer, dark, soft = true)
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
