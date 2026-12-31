package com.radium.inkwell.reader.api

/** 阅读器排版与交互设置；由 app 层从 DataStore 读取后传入 */
data class ReaderSettings(
    val fontSizeSp: Float = 18f,
    /** 章节标题相对正文的倍数（legado 的标题字号）。1.0 = 与正文同大 */
    val titleScale: Float = 1.4f,
    /** 章节标题上方的留白（dp）。null 表示使用当前页眉模式的默认值。 */
    val titleTopSpacingDp: Float? = null,
    /** 顶部挖孔区之外的排版留白（dp）。null 表示使用当前页眉模式的默认值。 */
    val headerTopSpacingDp: Float? = null,
    val fontId: String = FONT_SYSTEM,
    val lineSpacingMult: Float = 1.6f,
    val paragraphSpacingEm: Float = 0.6f,
    val marginHorizontalDp: Float = 24f,
    val marginVerticalDp: Float = 28f,
    val firstLineIndentEm: Float = DEFAULT_FIRST_LINE_INDENT_EM,
    val justify: Boolean = true,
    /** 字距（em）。0 = 字体自带的间距；中文正文稍松一点（0.05）在大屏上更透气 */
    val letterSpacingEm: Float = 0f,
    val theme: ReaderTheme = ReaderTheme.PAPER,
    val flipAnimation: FlipAnimation = FlipAnimation.COVER,
    /** null = 跟随系统 */
    val brightnessOverride: Float? = null,
    val keepScreenOn: Boolean = true,
    /** 页脚是否显示电量。 */
    val showBattery: Boolean = true,
    /** 页脚右侧的电量样式，默认仅显示图标。 */
    val batteryDisplayStyle: BatteryDisplayStyle = BatteryDisplayStyle.ICON,
    /**
     * 是否显示章节名页眉。默认开。
     */
    val showHeader: Boolean = true,
    /** 正文阅读时是否常驻顶部系统状态栏。 */
    val showStatusBar: Boolean = false,
    /** 正文下方画不画页脚。关掉后页脚那条带让给正文，「下边距」照旧；[batteryDisplayStyle] 保留。默认开。 */
    val showFooter: Boolean = true,
    /** 页眉左侧显示内容（默认章节名）。 */
    val headerLeft: PageInfoItem = PageInfoItem.CHAPTER_TITLE,
    /** 页眉右侧显示内容（默认无）。 */
    val headerRight: PageInfoItem = PageInfoItem.NONE,
    /** 页脚左侧显示内容（默认页码）。 */
    val footerLeft: PageInfoItem = PageInfoItem.PAGE,
    /** 页脚右侧显示内容（默认进度、时间与电量）。 */
    val footerRight: PageInfoItem = PageInfoItem.PROGRESS_TIME_BATTERY,
    val volumeKeyFlip: Boolean = true,
    /**
     * 翻页时震一下。**默认关** —— 读小说是连续翻页，每页都震很烦，而且费电。
     * 想要"落定"手感的人再开。
     */
    val flipHaptic: Boolean = false,
    /**
     * 滚动模式下，点屏幕左右三分之一是否跳整页。
     * **默认关** —— 滚动的主交互是上下滑；点边会丢掉当前页内偏移、整页跳走，容易误触。
     * 仿真/覆盖/平移不受这项影响（点左右翻页仍是它们的主操作）。
     */
    val scrollClickToFlip: Boolean = false,
    /**
     * 点击阅读区的九宫格分区。默认「左右分区」，与从前写死的行为一致。
     * 滚动模式只在 [scrollClickToFlip] 打开时才按它走，关着时点哪儿都是开菜单。
     */
    val tapZones: TapZones = TapZones.DEFAULT,
    /**
     * 往后预加载多少章正文（0 = 关闭）。
     * 翻到章末才去抓下一章，网络书必然卡一下；提前抓好放进缓存就没有这个停顿。
     */
    val preloadChapters: Int = 3,
    /** 在正文上双指张开 / 捏合直接调字号，不用开菜单。默认开 */
    val pinchFontSize: Boolean = true,
    /**
     * 沿屏幕右边缘竖着滑直接调亮度（视频 App 那种），不用开菜单。默认开。
     * 滚动翻页模式下不生效：上下滑在那里是翻页本身。
     */
    val edgeBrightness: Boolean = true,
    /**
     * 在线书的插图开关，默认关闭，开启后需要额外下载图片。阅读会话里此字段表示当前书籍的有效开关。
     * 书里的图解析时一律收下（见 core 的 HtmlToElements），这里只决定阅读页排不排，开关一拨就地重排、不用重抓。
     */
    val showImages: Boolean = false,
    /** 本地书无需下载图片，默认显示；与在线书的开关分别记忆。 */
    val localShowImages: Boolean = true,
    /** 当前日夜模式保存的自定义纸色，即使正在使用预设也保留。 */
    val customPaper: ReaderTheme = ReaderTheme.DEFAULT_CUSTOM,
    val bodyFontWeight: Int = FONT_WEIGHT_NORMAL,
    /** 隐藏系统状态栏时，允许章节页眉使用屏幕顶部的可用区域。 */
    val raiseHeader: Boolean = false,
    val lightweightEffects: Boolean = false,
    /** 各内置预设调过的配色。 */
    val paperPresets: Map<String, ReaderTheme> = emptyMap(),
    /** 本书在阅读器里的繁体转简体开关。 */
    val simplifyChinese: Boolean = false,
    /** 全局对白高亮。关闭时保留上次选择的样式和颜色。 */
    val dialogueHighlight: Boolean = false,
    val dialogueHighlightStyle: DialogueHighlightStyle = DialogueHighlightStyle.COLOR,
    /** 用户选择的不透明 sRGB ARGB 原色。null 表示自动，纸张适配后的颜色只用于绘制。 */
    val dialogueHighlightColor: Int? = null,
    /** 是否启用电子书 CSS 原书文字颜色（绘制期自适应纸色对比度，不触发重排）。 */
    val showBookTextColor: Boolean = true,
    /** 宽屏排版栏数（本机偏好，不参与 WebDAV 同步）。滚动和双语模式下强制单栏居中。 */
    val widePageMode: WidePageMode = WidePageMode.AUTO,
    /** 双栏对开时，章末落在奇数页是否直接在右栏顺接下一章开头（本机偏好，不参与 WebDAV 同步）。 */
    val dualPageCrossChapter: Boolean = true,
) {
    fun paperPreset(preset: ReaderTheme): ReaderTheme = paperPresets[preset.id] ?: preset

    val renderedFlipAnimation: FlipAnimation
        get() = if (lightweightEffects && flipAnimation == FlipAnimation.CURL) FlipAnimation.COVER else flipAnimation

    val hasVisibleHeader: Boolean
        get() = showHeader && (headerLeft != PageInfoItem.NONE || headerRight != PageInfoItem.NONE)
    val hasVisibleFooter: Boolean
        get() = showFooter && (footerLeft != PageInfoItem.NONE || footerRight != PageInfoItem.NONE)
    val usesRaisedHeader: Boolean get() = hasVisibleHeader && !showStatusBar && raiseHeader
    val showsTimeInChrome: Boolean
        get() = (hasVisibleHeader && (headerLeft.usesTime || headerRight.usesTime)) ||
            (hasVisibleFooter && (footerLeft.usesTime || footerRight.usesTime))
    val showsBatteryInChrome: Boolean
        get() = (hasVisibleHeader && (headerLeft.usesBattery || headerRight.usesBattery)) ||
            (hasVisibleFooter && (footerLeft.usesBattery || footerRight.usesBattery))
    val hasCustomPageInfo: Boolean
        get() = !showHeader || !showFooter || raiseHeader ||
            headerLeft != PageInfoItem.CHAPTER_TITLE ||
            headerRight != PageInfoItem.NONE ||
            footerLeft != PageInfoItem.PAGE ||
            footerRight != PageInfoItem.PROGRESS_TIME_BATTERY ||
            batteryDisplayStyle != BatteryDisplayStyle.ICON
    val effectiveHeaderTopSpacingDp: Float
        get() = headerTopSpacingDp ?: if (usesRaisedHeader) 8f else 12f
    val effectiveTitleTopSpacingDp: Float
        get() = titleTopSpacingDp ?: if (usesRaisedHeader) 0f else 12f

    companion object {
        const val DEFAULT_FIRST_LINE_INDENT_EM = 0f

        /** 字号上下限（sp）。面板的滑轨、双指缩放都夹在这个范围里 */
        const val FONT_SIZE_MIN = 12f
        const val FONT_SIZE_MAX = 32f
        const val FONT_SIZE_STEP = 0.5f

        const val FONT_WEIGHT_LIGHT = 300
        const val FONT_WEIGHT_NORMAL = 400
        const val FONT_WEIGHT_BOLD = 700
        val BODY_FONT_WEIGHTS = setOf(FONT_WEIGHT_LIGHT, FONT_WEIGHT_NORMAL, FONT_WEIGHT_BOLD)

        const val FONT_SYSTEM = "system"
        const val FONT_SERIF = "serif"
        const val FONT_SANS = "sans"
        const val FONT_MONO = "mono"

        /**
         * 用户导入字体的 id 前缀：`file:<文件名>`，文件在 app 的字体目录里（见 [FileFontRegistry]）。
         * 存文件名而不是绝对路径 —— id 会随 WebDAV 同步到别的设备，路径换台机器就是死的。
         */
        const val FONT_FILE_PREFIX = "file:"

        fun isFileFont(fontId: String): Boolean = fontId.startsWith(FONT_FILE_PREFIX)

        /** 系统预设字体；用户导入的字体另列，见 [FONT_FILE_PREFIX] */
        val FONT_PRESETS = listOf(
            FONT_SYSTEM to "默认",
            FONT_SERIF to "衬线",
            FONT_SANS to "无衬线",
            FONT_MONO to "等宽",
        )
    }
}

enum class DialogueHighlightStyle(val label: String) {
    COLOR("变色"),
    WAVE("波浪线"),
    BOTH("叠加"),
}

enum class BatteryDisplayStyle(val label: String) {
    ICON("仅图标"),
    PERCENT_INSIDE("百分比在图标内"),
    PERCENT_OUTSIDE("百分比在图标外"),
    PERCENT_ONLY("仅百分比"),
}

/** 页眉/页脚单个槽位可显示的信息项，四个槽位共享同一套选项并支持自由组合。 */
enum class PageInfoItem(
    val label: String,
    val usesTime: Boolean = false,
    val usesBattery: Boolean = false,
    val flexible: Boolean = false,
) {
    NONE("无"),
    BOOK_TITLE("书名", flexible = true),
    CHAPTER_TITLE("章节名", flexible = true),
    PAGE("页码"),
    PROGRESS("进度"),
    PAGE_AND_PROGRESS("页码与进度"),
    TIME("时间", usesTime = true),
    BATTERY("电量", usesBattery = true),
    TIME_AND_BATTERY("时间与电量", usesTime = true, usesBattery = true),
    PROGRESS_AND_TIME("进度与时间", usesTime = true),
    PROGRESS_TIME_BATTERY("进度、时间与电量", usesTime = true, usesBattery = true),
}

enum class FlipAnimation(val label: String) {
    CURL("仿真"),
    COVER("覆盖"),
    SLIDE("平移"),
    NONE("无"),
    /**
     * 上下滚动。分页与仿真/覆盖同一套（prev/cur/next），用页偏移越过内容高再翻页。
     * 页与页按正文实际高度相接，不按视口叠，避免每屏底部一道空白。
     */
    SCROLL("滚动"),
}

/** 宽屏阅读排版模式：自动在大屏/大折叠竖折痕下启用双栏，阔折叠与平板竖屏保持单栏居中版心。 */
enum class WidePageMode(val label: String) {
    AUTO("自动"),
    SINGLE("单栏"),
    DUAL("双栏"),
}

/**
 * 纸张主题。颜色用 ARGB Long，避免 reader 模块 API 依赖 Compose 类型。
 *
 * 每一款的正文对比度都 **≥ 7:1（WCAG AAA）**，不是 4.5:1 就算过 —— 阅读器上一坐就是一小时，
 * AA 那条线是给「看一眼就走」的界面定的。ReaderThemeContrastTest 会把这条线钉死，
 * 以后再加主题，配色不合格直接测试挂掉，而不是等用户读得眼睛疼。
 *
 * 页眉页脚、提示这类小字（[footerColor]、[secondaryTextColor]）弱于正文，但也得 **≥ 4.5:1（AA）**：
 * 它们是 11~12sp 的小字，比正文更吃对比度。从前页脚色是凭眼缘挑的，暖纸、夜色一档只有 3.4:1 上下。
 */
data class ReaderTheme(
    val id: String,
    /** 界面上显示的名字。从前只有 id，色块底下没字 —— 六款浅色纸缩成 48dp 圆点后根本分不出谁是谁 */
    val label: String,
    val background: Long,
    val textColor: Long,
    val titleColor: Long,
    /** 页眉章节名、页脚页码/时间，以及纸面上的提示小字。预设值都是「够 4.5:1 的前提下尽量往纸色靠」挑的 */
    val footerColor: Long,
    val isDark: Boolean = false,
) {
    val basePaperPreset: ReaderTheme?
        get() = ALL.firstOrNull { it.id == id }

    fun withPaperColors(background: Long, textColor: Long): ReaderTheme {
        val automatic = withPaperBackground(background)
        return if (automatic.textColor == textColor) automatic
        else custom(background, textColor).copy(id = id, label = label)
    }

    fun withPaperBackground(background: Long): ReaderTheme {
        if (background == this.background) return this
        // 保留预设墨色，纸色改得太深或太浅时才换成对比度足够的颜色。
        val black = 0xFF000000L
        val white = 0xFFFFFFFFL
        val fallback = if (contrastRatio(background, black) >= contrastRatio(background, white)) black else white
        fun readable(color: Long, otherwise: Long) =
            if (contrastRatio(background, color) >= MIN_SMALL_TEXT_CONTRAST) color else otherwise
        val ink = readable(textColor, fallback)
        return copy(
            background = background,
            textColor = ink,
            titleColor = readable(titleColor, ink),
            footerColor = readable(footerColor, readableBlend(ink, background, 0.3f)),
            isDark = relLuminance(background) < 0.5,
        )
    }

    /**
     * 阅读页浮层里的次要文字（面板副标题、说明、计数），即 ReaderThemeScope 的 onSurfaceVariant。
     *
     * 从前是「正文色 × 0.7 透明度」一刀切：浅纸上还行，深色纸（夜色、墨蓝、纯黑）和偏黄的宣纸、牛皮上
     * 只剩 3.9~4.2:1，小字读起来发虚。现在仍从「往纸色退三成」出发，只在不够 4.5:1 的主题上少退一点 ——
     * 够线的主题颜色与从前一模一样（半透明叠在纸上与这里的不透明混色是同一个值）。
     */
    val secondaryTextColor: Long
        get() = readableBlend(textColor, background, SECONDARY_TEXT_FADE)

    companion object {
        /** 小字（页脚、提示、面板次要文字）的对比度下限：WCAG AA */
        const val MIN_SMALL_TEXT_CONTRAST = 4.5

        /** 次要文字往纸色退多少（= 从前 0.7 透明度的另一种写法） */
        private const val SECONDARY_TEXT_FADE = 0.3f

        // ---- 浅色纸 ----
        /** 默认。微暖的米，长时间读不刺眼，也是 App 的品牌底色 */
        val PAPER = ReaderTheme("paper", "暖纸", 0xFFF5EFDC, 0xFF3A3226, 0xFF2A2418, 0xFF736A56)
        val WHITE = ReaderTheme("white", "净白", 0xFFFFFFFF, 0xFF212121, 0xFF111111, 0xFF757575)
        /** 比暖纸更黄，接近宣纸；夜里开小灯看不容易累 */
        val RICE = ReaderTheme("rice", "宣纸", 0xFFF2E8D5, 0xFF4A3F30, 0xFF362D20, 0xFF716651)
        /** 更深的旧纸色，白天强光下反光最轻 */
        val KRAFT = ReaderTheme("kraft", "牛皮", 0xFFE4D3B0, 0xFF413425, 0xFF2E2417, 0xFF675943)
        val GREEN = ReaderTheme("green", "青竹", 0xFFCCE8CF, 0xFF2E4033, 0xFF1F2E23, 0xFF506856)
        /** 中性灰，一点黄都不带 —— 有人就是觉得暖色纸「脏」 */
        val STONE = ReaderTheme("stone", "灰岩", 0xFFE9E7E2, 0xFF33302B, 0xFF23211D, 0xFF696660)
        /** 微暖的本白纸，正文墨绿灰 —— 比暖纸更素净、比净白更耐看 */
        val IVORY = ReaderTheme("ivory", "象牙", 0xFFEEECDF, 0xFF3C3A2E, 0xFF323026, 0xFF6B695D)

        // ---- 深色纸 ----
        val NIGHT = ReaderTheme("night", "夜色", 0xFF121212, 0xFFA3A3A3, 0xFFC4C4C4, 0xFF7E7E7E, isDark = true)
        /** 比夜色柔和，字偏暖 —— 纯灰在夜里发青 */
        val CHARCOAL = ReaderTheme("charcoal", "深灰", 0xFF1E1E1E, 0xFFB5AFA4, 0xFFD0CABE, 0xFF8B867D, isDark = true)
        val INKBLUE = ReaderTheme("inkblue", "墨蓝", 0xFF10151F, 0xFF8CA6C9, 0xFFA9BEDA, 0xFF6D829F, isDark = true)
        /** 真·纯黑：OLED 屏上黑像素不点亮，省电，且没有暗角 */
        val OLED = ReaderTheme("oled", "纯黑", 0xFF000000, 0xFF999999, 0xFFBBBBBB, 0xFF767676, isDark = true)
        /** 近黑底 + 中性亮灰字，不带任何色偏 —— 纯黑太硬、夜色偏暖时的中间选择 */
        val OBSIDIAN = ReaderTheme("obsidian", "曜石", 0xFF1C1C1C, 0xFFE9E9E9, 0xFFECECEC, 0xFF8D8D8D, isDark = true)

        val LIGHT = listOf(PAPER, RICE, KRAFT, GREEN, STONE, IVORY, WHITE)
        val DARK = listOf(NIGHT, CHARCOAL, INKBLUE, OBSIDIAN, OLED)
        val ALL = LIGHT + DARK

        /** 自定义纸张的 id；配色存在 ReaderPrefs 里，不在这张表上 */
        const val CUSTOM_ID = "custom"
        val DEFAULT_CUSTOM = custom(PAPER.background, PAPER.textColor)

        /**
         * 由「纸色 + 字色」推导一整套。标题比正文再深/亮一档，页眉页脚则往纸色靠 ——
         * 页码和章节名是**辅助信息**，跟正文一样重会抢戏。往纸色靠也有底线：退到不够 4.5:1 就停。
         */
        fun custom(background: Long, textColor: Long): ReaderTheme {
            val dark = relLuminance(background) < 0.5
            return ReaderTheme(
                id = CUSTOM_ID,
                label = "我的配色",
                background = background,
                textColor = textColor,
                titleColor = blend(textColor, if (dark) 0xFFFFFFFF else 0xFF000000, 0.18f),
                footerColor = readableBlend(textColor, background, 0.45f),
                isDark = dark,
            )
        }

        /** WCAG 相对亮度。自己算，免得 reader 模块为了一个亮度去依赖 Compose */
        internal fun relLuminance(argb: Long): Double {
            fun channel(c: Int): Double {
                val s = c / 255.0
                return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
            }
            val r = ((argb shr 16) and 0xFF).toInt()
            val g = ((argb shr 8) and 0xFF).toInt()
            val b = (argb and 0xFF).toInt()
            return 0.2126 * channel(r) + 0.7152 * channel(g) + 0.0722 * channel(b)
        }

        /** 正文对比度。低于 4.5 就是读不清，低于 7 就是读久了眼睛疼 */
        fun contrastRatio(bg: Long, fg: Long): Double {
            val a = relLuminance(bg)
            val b = relLuminance(fg)
            return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
        }

        private fun blend(from: Long, to: Long, t: Float): Long {
            fun mix(shift: Int): Long {
                val a = (from shr shift) and 0xFF
                val b = (to shr shift) and 0xFF
                return (a + ((b - a) * t).toLong()).coerceIn(0, 255) shl shift
            }
            return 0xFF000000L or mix(16) or mix(8) or mix(0)
        }

        /**
         * 把 [fg] 往 [bg] 退 [fade]，但对比度不低于 [minRatio]：不够线就一点点少退，直到够为止。
         * 字色本身都不够线（用户自定义了一套低对比配色）时只能原样返回字色 —— 比它更清楚的颜色就不是「这套配色」了。
         */
        internal fun readableBlend(
            fg: Long,
            bg: Long,
            fade: Float,
            minRatio: Double = MIN_SMALL_TEXT_CONTRAST,
        ): Long {
            var t = fade
            while (t > 0f) {
                val c = blend(fg, bg, t)
                if (contrastRatio(bg, c) >= minRatio) return c
                t -= 0.01f
            }
            return 0xFF000000L or (fg and 0xFFFFFF)
        }
    }
}
