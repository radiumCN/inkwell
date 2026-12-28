package com.radium.inkwell.util

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.annotation.DrawableRes
import com.radium.inkwell.R

/**
 * 桌面图标的图形。声明顺序就是设置面板里的顺序，图标和通知图形由 tools/gen_launcher_icons.py 生成。
 *
 * [key] 是资源名里的那一段（`ic_launcher_fg_<key>_<纸色>`），清单和单测按它对。
 */
enum class IconShape(
    val key: String,
    val label: String,
    val description: String,
    @DrawableRes val notificationIcon: Int,
) {
    GLASS("glass", "叠页", "两页纸错落相叠，前页透出后页的颜色", R.drawable.ic_stat_inkwell_glass),
    BOOK("book", "展页", "书页展开，书脊留下一道细光", R.drawable.ic_stat_inkwell_book),
    CURL("curl", "卷角", "书签垂在页首，右下角轻轻卷起", R.drawable.ic_stat_inkwell_curl),
    INK("ink", "墨池", "一滴墨落入浅浅的玻璃盏", R.drawable.ic_stat_inkwell_ink),
}

/**
 * 桌面图标的纸色：取阅读器的纸张（暖纸、净白、青竹、墨蓝、夜色），各配一个强调色 —— 选图标像选纸。
 *
 * [paper] 是四种图形共用的纸张背景，[accent] 用于设置面板里纸色色板中央的圆点。
 */
enum class IconPaper(
    val key: String,
    val label: String,
    @DrawableRes val paper: Int,
    @DrawableRes val accent: Int,
) {
    PAPER("paper", "暖纸", R.drawable.ic_launcher_bg_paper, R.drawable.ic_launcher_accent_paper),
    WHITE("white", "净白", R.drawable.ic_launcher_bg_white, R.drawable.ic_launcher_accent_white),
    BAMBOO("bamboo", "青竹", R.drawable.ic_launcher_bg_bamboo, R.drawable.ic_launcher_accent_bamboo),
    INKBLUE("inkblue", "墨蓝", R.drawable.ic_launcher_bg_inkblue, R.drawable.ic_launcher_accent_inkblue),
    NIGHT("night", "夜色", R.drawable.ic_launcher_bg_night, R.drawable.ic_launcher_accent_night),
}

/**
 * 可切换的桌面图标：[IconShape] × [IconPaper] 的每一种组合，一共 20 个。
 *
 * Android 不允许运行时改 `android:icon` —— 图标是装机时由 PackageManager 解析的静态资源。
 * 唯一的正路是给同一个 Activity 挂多个 `activity-alias`，每个 alias 带自己的图标，
 * 然后在运行时启用其中一个、禁用其余（见 [AppIconManager]）。所以图形和纸色虽然分开选，落到桌面上是一个组合一个 alias。
 *
 * [component] 是**清单里 alias 的名字，一旦发布就不能再改** —— 它被写进了用户桌面上的
 * 快捷方式里。改名等于把人家已经摆好的图标弄失效。枚举名和资源名可以随便重构，这个不行。
 * 默认的 `.IconClassic` 对应叠页 · 暖纸。其余入口沿用原纸色，旧名字不一定对应现在的图形，
 * 例如 `.IconMarkWhite` 现在是卷角 · 净白。清单与这张表对不对得上，由 AppIconManifestTest 钉着。
 */
enum class AppIcon(
    val shape: IconShape,
    val paper: IconPaper,
    val component: String,
    @DrawableRes val foreground: Int,
) {
    GLASS_PAPER(IconShape.GLASS, IconPaper.PAPER, ".IconClassic", R.drawable.ic_launcher_fg_glass_paper),
    GLASS_WHITE(IconShape.GLASS, IconPaper.WHITE, ".IconGlassWhite", R.drawable.ic_launcher_fg_glass_white),
    GLASS_BAMBOO(IconShape.GLASS, IconPaper.BAMBOO, ".IconGlassBamboo", R.drawable.ic_launcher_fg_glass_bamboo),
    GLASS_INKBLUE(IconShape.GLASS, IconPaper.INKBLUE, ".IconGlassInkBlue", R.drawable.ic_launcher_fg_glass_inkblue),
    GLASS_NIGHT(IconShape.GLASS, IconPaper.NIGHT, ".IconGlassNight", R.drawable.ic_launcher_fg_glass_night),
    BOOK_PAPER(IconShape.BOOK, IconPaper.PAPER, ".IconBook", R.drawable.ic_launcher_fg_book_paper),
    BOOK_WHITE(IconShape.BOOK, IconPaper.WHITE, ".IconTurnWhite", R.drawable.ic_launcher_fg_book_white),
    BOOK_BAMBOO(IconShape.BOOK, IconPaper.BAMBOO, ".IconTurnBamboo", R.drawable.ic_launcher_fg_book_bamboo),
    BOOK_INKBLUE(IconShape.BOOK, IconPaper.INKBLUE, ".IconTurnInkBlue", R.drawable.ic_launcher_fg_book_inkblue),
    BOOK_NIGHT(IconShape.BOOK, IconPaper.NIGHT, ".IconTurnNight", R.drawable.ic_launcher_fg_book_night),
    CURL_PAPER(IconShape.CURL, IconPaper.PAPER, ".IconLine", R.drawable.ic_launcher_fg_curl_paper),
    CURL_WHITE(IconShape.CURL, IconPaper.WHITE, ".IconMarkWhite", R.drawable.ic_launcher_fg_curl_white),
    CURL_BAMBOO(IconShape.CURL, IconPaper.BAMBOO, ".IconMarkBamboo", R.drawable.ic_launcher_fg_curl_bamboo),
    CURL_INKBLUE(IconShape.CURL, IconPaper.INKBLUE, ".IconMarkInkBlue", R.drawable.ic_launcher_fg_curl_inkblue),
    CURL_NIGHT(IconShape.CURL, IconPaper.NIGHT, ".IconNight", R.drawable.ic_launcher_fg_curl_night),
    INK_PAPER(IconShape.INK, IconPaper.PAPER, ".IconInk", R.drawable.ic_launcher_fg_ink_paper),
    INK_WHITE(IconShape.INK, IconPaper.WHITE, ".IconParaWhite", R.drawable.ic_launcher_fg_ink_white),
    INK_BAMBOO(IconShape.INK, IconPaper.BAMBOO, ".IconParaBamboo", R.drawable.ic_launcher_fg_ink_bamboo),
    INK_INKBLUE(IconShape.INK, IconPaper.INKBLUE, ".IconParaInkBlue", R.drawable.ic_launcher_fg_ink_inkblue),
    INK_NIGHT(IconShape.INK, IconPaper.NIGHT, ".IconParaNight", R.drawable.ic_launcher_fg_ink_night),
    ;

    @get:DrawableRes
    val background: Int
        get() = paper.paper

    /** 设置行上显示的名字，如「叠页 · 暖纸」 */
    val label: String
        get() = "${shape.label} · ${paper.label}"

    companion object {
        val DEFAULT = GLASS_PAPER

        fun of(shape: IconShape, paper: IconPaper): AppIcon = entries.first { it.shape == shape && it.paper == paper }
    }
}

object AppIconManager {

    // 清单中的相对 alias 名按 namespace 展开。调试包只有 applicationId 带 .debug，组件类名不带。
    private const val ALIAS_NAMESPACE = "com.radium.inkwell"

    private fun componentOf(context: Context, icon: AppIcon) =
        ComponentName(context, ALIAS_NAMESPACE + icon.component)

    /**
     * 当前生效的图标。
     *
     * 以 PackageManager 的组件状态为准，而不是我们自己存的偏好 —— 用户可能是从旧版本升上来的
     * （那时还没有这个功能，组件状态全是 DEFAULT），或者刚清过数据。偏好和系统真实状态不一致时，
     * 系统说了算：桌面上摆着的是哪个，界面里就该勾哪个。
     */
    fun current(context: Context): AppIcon {
        val pm = context.packageManager
        val enabled = AppIcon.entries.firstOrNull {
            pm.getComponentEnabledSetting(componentOf(context, it)) ==
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        }
        // 谁都没被显式启用 = 还没切过，走清单里 android:enabled 的默认值
        return enabled ?: AppIcon.DEFAULT
    }

    /** 系统媒体卡片用实际启用的 alias 图标，保留自适应图标的图形、纸色和系统蒙版。 */
    fun drawable(context: Context, icon: AppIcon): Drawable = try {
        context.packageManager.getActivityIcon(componentOf(context, icon))
    } catch (_: PackageManager.NameNotFoundException) {
        context.applicationInfo.loadIcon(context.packageManager)
    }

    /**
     * 切换图标。
     *
     * Android 13 起一次批量提交。Android 12 先启用新的入口，再关掉其余仍启用的入口，
     * 保证 Launcher 始终能找到应用，也避免为本来就禁用的入口逐个发通知。
     *
     * DONT_KILL_APP 保留进程。系统仍可能在禁用当前入口时结束它启动的 Activity，回到桌面。
     */
    fun apply(context: Context, icon: AppIcon) {
        if (current(context) == icon) return
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            pm.setComponentEnabledSetting(
                componentOf(context, icon), PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP,
            )
            AppIcon.entries.filter { it != icon }.forEach { other ->
                val component = componentOf(context, other)
                val state = pm.getComponentEnabledSetting(component)
                if (state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                    (other == AppIcon.DEFAULT && state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                ) {
                    pm.setComponentEnabledSetting(
                        component, PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP,
                    )
                }
            }
            return
        }
        pm.setComponentEnabledSettings(
            AppIcon.entries.map {
                PackageManager.ComponentEnabledSetting(
                    componentOf(context, it),
                    if (it == icon) {
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    } else {
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    },
                    PackageManager.DONT_KILL_APP,
                )
            },
        )
    }
}
