package com.radium.inkwell.reader.render

import com.radium.inkwell.reader.api.ReaderTheme
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 将电子书 CSS 原色适配到当前阅读纸张主题（纯 JVM，无 Compose 依赖，便于跨全套纸色单测）：
 * - 低饱和中性灰（如 `#666` / `#888` 注释灰）：走 `readableBlend`，在浅/深纸上都呈现协调的次要文字且 ≥ 4.5:1；
 * - 彩色（红/蓝/绿/棕/紫等）：在 HSL 空间保留色相，按纸张明暗调整明度（深色纸适当收敛过饱和防 OLED 刺眼），
 *   二分推进明度直至与纸底对比度 ≥ 4.5:1（WCAG AA）。
 */
object BookColorAdapter {
    const val MIN_CONTRAST = 4.5

    fun adaptTextColor(argb: Int, theme: ReaderTheme): Long {
        val alpha = (argb ushr 24) and 0xFF
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF

        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val max = maxOf(rf, gf, bf)
        val min = minOf(rf, gf, bf)
        val delta = max - min
        val l = (max + min) / 2f
        val s = if (delta == 0f) 0f else delta / (1f - abs(2f * l - 1f))

        // 无彩色/极低饱和度（灰字）：按与白底的明度柔和映射到当前纸张的次要文字色
        if (s < 0.12f || delta < 0.06f) {
            val weight = if (l > 0.55f) 0.42f else 0.28f
            return ReaderTheme.readableBlend(theme.textColor, theme.background, weight, MIN_CONTRAST)
        }

        val hue = when {
            delta == 0f -> 0f
            max == rf -> 60f * (((gf - bf) / delta) % 6f)
            max == gf -> 60f * (((bf - rf) / delta) + 2f)
            else -> 60f * (((rf - gf) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }

        val opaque = (0xFFL shl 24) or (argb.toLong() and 0xFFFFFFL)
        val clampedSat = if (theme.isDark) s.coerceIn(0.32f, 0.78f) else s.coerceIn(0.30f, 0.92f)
        if (alpha >= 245 && !theme.isDark && ReaderTheme.contrastRatio(theme.background, opaque) >= MIN_CONTRAST) {
            return opaque
        }

        // 深色纸上往亮推，浅色纸上往暗压；先检查保持当前饱和度后原明度是否已达标
        val baseCandidate = hslToArgb(hue, clampedSat, l)
        if (ReaderTheme.contrastRatio(theme.background, baseCandidate) >= MIN_CONTRAST) {
            return baseCandidate
        }

        val targetLight = theme.isDark
        var lo = if (targetLight) l else 0.04f
        var hi = if (targetLight) 0.96f else l
        var best = hslToArgb(hue, clampedSat, if (targetLight) hi else lo)
        if (ReaderTheme.contrastRatio(theme.background, best) < MIN_CONTRAST) {
            // 极端高彩度底色时退回主题墨色兜底，绝不出现不可读文字
            return theme.textColor
        }
        repeat(14) {
            val mid = (lo + hi) / 2f
            val cand = hslToArgb(hue, clampedSat, mid)
            if (ReaderTheme.contrastRatio(theme.background, cand) >= MIN_CONTRAST) {
                best = cand
                if (targetLight) hi = mid else lo = mid
            } else {
                if (targetLight) lo = mid else hi = mid
            }
        }
        return best
    }

    /** 书内超链接与弹注角标的纸张适配强调色：暖纸取雅褐、冷纸/深纸取清蓝，保证对比度 ≥ 4.5:1。 */
    fun linkAccentColor(theme: ReaderTheme): Long {
        val bgR = ((theme.background ushr 16) and 0xFF).toInt()
        val bgG = ((theme.background ushr 8) and 0xFF).toInt()
        val bgB = (theme.background and 0xFF).toInt()
        val warmPaper = !theme.isDark && (bgR - bgB) > 14
        val seed = when {
            theme.isDark -> 0xFF69A8FF.toInt()
            warmPaper -> 0xFF8A5332.toInt()
            bgG > bgR + 6 && bgG > bgB + 6 -> 0xFF1E6B47.toInt()
            else -> 0xFF1F6FEB.toInt()
        }
        return adaptTextColor(seed, theme)
    }

    private fun hslToArgb(hDeg: Float, s: Float, l: Float): Long {
        val h = ((hDeg % 360f) + 360f) % 360f
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).roundToInt().coerceIn(0, 255)
        return (0xFFL shl 24) or (r.toLong() shl 16) or (g.toLong() shl 8) or b.toLong()
    }
}
