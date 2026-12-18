package com.radium.inkwell.core.parser.epub

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 纯 JVM 的 CSS 颜色解析器：支持 Hex（3/4/6/8 位）、rgb/rgba、hsl/hsla 与 148 个标准 CSS 命名色。
 * 同时提供基准黑字过滤，避免 90% 出版社 EPUB 在 body/p 上写的 `color: #000` 覆盖阅读器纸张墨色。
 */
internal object CssColor {

    /** 解析为不透明或半透明 sRGB ARGB；无法识别或为 inherit/currentColor 时返回 null。 */
    fun parse(raw: String?): Int? {
        val text = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (text == "inherit" || text == "initial" || text == "unset" || text == "currentcolor" || text == "transparent") {
            return null
        }
        if (text.startsWith('#')) return parseHex(text.substring(1))
        if (text.startsWith("rgb(") || text.startsWith("rgba(")) return parseRgb(text)
        if (text.startsWith("hsl(") || text.startsWith("hsla(")) return parseHsl(text)
        return NAMED[text]
    }

    /**
     * 判定该颜色是否为出版社常用的「默认正文黑/近黑」（低饱和度且极暗）。
     * 这种颜色在 `body` 或普通正文上并非有意彩字，保留它只会在暖纸/青竹/深色纸上破坏主题墨色。
     * 中灰/浅灰（如 `#666`/`#888` 注释/编者按）与任何有明显色相的彩色都会放行。
     */
    fun isDefaultDocumentBlack(argb: Int): Boolean {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        return max <= 0x45 && (max - min) <= 14
    }

    private fun parseHex(hex: String): Int? = when (hex.length) {
        3 -> {
            val r = hex[0].hexNibble() ?: return null
            val g = hex[1].hexNibble() ?: return null
            val b = hex[2].hexNibble() ?: return null
            argb(0xFF, r * 17, g * 17, b * 17)
        }
        4 -> {
            val r = hex[0].hexNibble() ?: return null
            val g = hex[1].hexNibble() ?: return null
            val b = hex[2].hexNibble() ?: return null
            val a = hex[3].hexNibble() ?: return null
            if (a == 0) null else argb(a * 17, r * 17, g * 17, b * 17)
        }
        6 -> {
            val rgb = hex.toIntOrNull(16) ?: return null
            (0xFF shl 24) or rgb
        }
        8 -> {
            val rgba = hex.toLongOrNull(16) ?: return null
            val a = (rgba and 0xFFL).toInt()
            if (a == 0) null else (a shl 24) or ((rgba ushr 8) and 0xFFFFFFL).toInt()
        }
        else -> null
    }

    private fun parseRgb(text: String): Int? {
        val inner = text.substringAfter('(').substringBeforeLast(')', "").trim()
        if (inner.isEmpty()) return null
        val slashParts = inner.split('/', limit = 2)
        val channels = slashParts[0].trim().split(FUNC_SEP).filter { it.isNotEmpty() }
        if (channels.size != 3 && channels.size != 4) return null
        val r = parseRgbChannel(channels[0]) ?: return null
        val g = parseRgbChannel(channels[1]) ?: return null
        val b = parseRgbChannel(channels[2]) ?: return null
        val alphaRaw = when {
            slashParts.size == 2 -> slashParts[1].trim()
            channels.size == 4 -> channels[3]
            else -> null
        }
        val a = if (alphaRaw == null) 255 else parseAlpha(alphaRaw) ?: return null
        if (a <= 12) return null
        return argb(a, r, g, b)
    }

    private fun parseHsl(text: String): Int? {
        val inner = text.substringAfter('(').substringBeforeLast(')', "").trim()
        if (inner.isEmpty()) return null
        val slashParts = inner.split('/', limit = 2)
        val parts = slashParts[0].trim().split(FUNC_SEP).filter { it.isNotEmpty() }
        if (parts.size != 3 && parts.size != 4) return null
        val hDeg = parseHueDegrees(parts[0]) ?: return null
        val s = parsePercent(parts[1]) ?: return null
        val l = parsePercent(parts[2]) ?: return null
        val alphaRaw = when {
            slashParts.size == 2 -> slashParts[1].trim()
            parts.size == 4 -> parts[3]
            else -> null
        }
        val a = if (alphaRaw == null) 255 else parseAlpha(alphaRaw) ?: return null
        if (a <= 12) return null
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
        return argb(
            a,
            ((r1 + m) * 255f).roundToInt().coerceIn(0, 255),
            ((g1 + m) * 255f).roundToInt().coerceIn(0, 255),
            ((b1 + m) * 255f).roundToInt().coerceIn(0, 255),
        )
    }

    private fun parseRgbChannel(token: String): Int? {
        return if (token.endsWith('%')) {
            val p = token.dropLast(1).toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            (p * 2.55f).roundToInt().coerceIn(0, 255)
        } else {
            val v = token.toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            v.roundToInt().coerceIn(0, 255)
        }
    }

    private fun parsePercent(token: String): Float? {
        if (!token.endsWith('%')) return null
        return token.dropLast(1).toFloatOrNull()?.takeIf { it.isFinite() }?.div(100f)?.coerceIn(0f, 1f)
    }

    private fun parseHueDegrees(token: String): Float? = when {
        token.endsWith("deg") -> token.dropLast(3).toFloatOrNull()
        token.endsWith("turn") -> token.dropLast(4).toFloatOrNull()?.times(360f)
        token.endsWith("rad") -> token.dropLast(3).toFloatOrNull()?.times(180f / Math.PI.toFloat())
        token.endsWith("grad") -> token.dropLast(4).toFloatOrNull()?.times(0.9f)
        else -> token.toFloatOrNull()
    }?.takeIf { it.isFinite() }

    private fun parseAlpha(token: String): Int? {
        val ratio = if (token.endsWith('%')) {
            token.dropLast(1).toFloatOrNull()?.div(100f)
        } else {
            token.toFloatOrNull()
        } ?: return null
        if (!ratio.isFinite()) return null
        return (ratio.coerceIn(0f, 1f) * 255f).roundToInt()
    }

    private fun Char.hexNibble(): Int? = when (this) {
        in '0'..'9' -> this - '0'
        in 'a'..'f' -> this - 'a' + 10
        in 'A'..'F' -> this - 'A' + 10
        else -> null
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private val FUNC_SEP = Regex("""[\s,]+""")

    private val NAMED = mapOf(
        "aliceblue" to 0xFFF0F8FF.toInt(), "antiquewhite" to 0xFFFAEBD7.toInt(), "aqua" to 0xFF00FFFF.toInt(),
        "aquamarine" to 0xFF7FFFD4.toInt(), "azure" to 0xFFF0FFFF.toInt(), "beige" to 0xFFF5F5DC.toInt(),
        "bisque" to 0xFFFFE4C4.toInt(), "black" to 0xFF000000.toInt(), "blanchedalmond" to 0xFFFFEBCD.toInt(),
        "blue" to 0xFF0000FF.toInt(), "blueviolet" to 0xFF8A2BE2.toInt(), "brown" to 0xFFA52A2A.toInt(),
        "burlywood" to 0xFFDEB887.toInt(), "cadetblue" to 0xFF5F9EA0.toInt(), "chartreuse" to 0xFF7FFF00.toInt(),
        "chocolate" to 0xFFD2691E.toInt(), "coral" to 0xFFFF7F50.toInt(), "cornflowerblue" to 0xFF6495ED.toInt(),
        "cornsilk" to 0xFFFFF8DC.toInt(), "crimson" to 0xFFDC143C.toInt(), "cyan" to 0xFF00FFFF.toInt(),
        "darkblue" to 0xFF00008B.toInt(), "darkcyan" to 0xFF008B8B.toInt(), "darkgoldenrod" to 0xFFB8860B.toInt(),
        "darkgray" to 0xFFA9A9A9.toInt(), "darkgreen" to 0xFF006400.toInt(), "darkgrey" to 0xFFA9A9A9.toInt(),
        "darkkhaki" to 0xFFBDB76B.toInt(), "darkmagenta" to 0xFF8B008B.toInt(), "darkolivegreen" to 0xFF556B2F.toInt(),
        "darkorange" to 0xFFFF8C00.toInt(), "darkorchid" to 0xFF9932CC.toInt(), "darkred" to 0xFF8B0000.toInt(),
        "darksalmon" to 0xFFE9967A.toInt(), "darkseagreen" to 0xFF8FBC8F.toInt(), "darkslateblue" to 0xFF483D8B.toInt(),
        "darkslategray" to 0xFF2F4F4F.toInt(), "darkslategrey" to 0xFF2F4F4F.toInt(), "darkturquoise" to 0xFF00CED1.toInt(),
        "darkviolet" to 0xFF9400D3.toInt(), "deeppink" to 0xFFFF1493.toInt(), "deepskyblue" to 0xFF00BFFF.toInt(),
        "dimgray" to 0xFF696969.toInt(), "dimgrey" to 0xFF696969.toInt(), "dodgerblue" to 0xFF1E90FF.toInt(),
        "firebrick" to 0xFFB22222.toInt(), "floralwhite" to 0xFFFFFAF0.toInt(), "forestgreen" to 0xFF228B22.toInt(),
        "fuchsia" to 0xFFFF00FF.toInt(), "gainsboro" to 0xFFDCDCDC.toInt(), "ghostwhite" to 0xFFF8F8FF.toInt(),
        "gold" to 0xFFFFD700.toInt(), "goldenrod" to 0xFFDAA520.toInt(), "gray" to 0xFF808080.toInt(),
        "green" to 0xFF008000.toInt(), "greenyellow" to 0xFFADFF2F.toInt(), "grey" to 0xFF808080.toInt(),
        "honeydew" to 0xFFF0FFF0.toInt(), "hotpink" to 0xFFFF69B4.toInt(), "indianred" to 0xFFCD5C5C.toInt(),
        "indigo" to 0xFF4B0082.toInt(), "ivory" to 0xFFFFFFF0.toInt(), "khaki" to 0xFFF0E68C.toInt(),
        "lavender" to 0xFFE6E6FA.toInt(), "lavenderblush" to 0xFFFFF0F5.toInt(), "lawngreen" to 0xFF7CFC00.toInt(),
        "lemonchiffon" to 0xFFFFFACD.toInt(), "lightblue" to 0xFFADD8E6.toInt(), "lightcoral" to 0xFFF08080.toInt(),
        "lightcyan" to 0xFFE0FFFF.toInt(), "lightgoldenrodyellow" to 0xFFFAFAD2.toInt(), "lightgray" to 0xFFD3D3D3.toInt(),
        "lightgreen" to 0xFF90EE90.toInt(), "lightgrey" to 0xFFD3D3D3.toInt(), "lightpink" to 0xFFFFB6C1.toInt(),
        "lightsalmon" to 0xFFFFA07A.toInt(), "lightseagreen" to 0xFF20B2AA.toInt(), "lightskyblue" to 0xFF87CEFA.toInt(),
        "lightslategray" to 0xFF778899.toInt(), "lightslategrey" to 0xFF778899.toInt(), "lightsteelblue" to 0xFFB0C4DE.toInt(),
        "lightyellow" to 0xFFFFFFE0.toInt(), "lime" to 0xFF00FF00.toInt(), "limegreen" to 0xFF32CD32.toInt(),
        "linen" to 0xFFFAF0E6.toInt(), "magenta" to 0xFFFF00FF.toInt(), "maroon" to 0xFF800000.toInt(),
        "mediumaquamarine" to 0xFF66CDAA.toInt(), "mediumblue" to 0xFF0000CD.toInt(), "mediumorchid" to 0xFFBA55D3.toInt(),
        "mediumpurple" to 0xFF9370DB.toInt(), "mediumseagreen" to 0xFF3CB371.toInt(), "mediumslateblue" to 0xFF7B68EE.toInt(),
        "mediumspringgreen" to 0xFF00FA9A.toInt(), "mediumturquoise" to 0xFF48D1CC.toInt(), "mediumvioletred" to 0xFFC71585.toInt(),
        "midnightblue" to 0xFF191970.toInt(), "mintcream" to 0xFFF5FFFA.toInt(), "mistyrose" to 0xFFFFE4E1.toInt(),
        "moccasin" to 0xFFFFE4B5.toInt(), "navajowhite" to 0xFFFFDEAD.toInt(), "navy" to 0xFF000080.toInt(),
        "oldlace" to 0xFFFDF5E6.toInt(), "olive" to 0xFF808000.toInt(), "olivedrab" to 0xFF6B8E23.toInt(),
        "orange" to 0xFFFFA500.toInt(), "orangered" to 0xFFFF4500.toInt(), "orchid" to 0xFFDA70D6.toInt(),
        "palegoldenrod" to 0xFFEEE8AA.toInt(), "palegreen" to 0xFF98FB98.toInt(), "paleturquoise" to 0xFFAFEEEE.toInt(),
        "palevioletred" to 0xFFDB7093.toInt(), "papayawhip" to 0xFFFFEFD5.toInt(), "peachpuff" to 0xFFFFDAB9.toInt(),
        "peru" to 0xFFCD853F.toInt(), "pink" to 0xFFFFC0CB.toInt(), "plum" to 0xFFDDA0DD.toInt(),
        "powderblue" to 0xFFB0E0E6.toInt(), "purple" to 0xFF800080.toInt(), "rebeccapurple" to 0xFF663399.toInt(),
        "red" to 0xFFFF0000.toInt(), "rosybrown" to 0xFFBC8F8F.toInt(), "royalblue" to 0xFF4169E1.toInt(),
        "saddlebrown" to 0xFF8B4513.toInt(), "salmon" to 0xFFFA8072.toInt(), "sandybrown" to 0xFFF4A460.toInt(),
        "seagreen" to 0xFF2E8B57.toInt(), "seashell" to 0xFFFFF5EE.toInt(), "sienna" to 0xFFA0522D.toInt(),
        "silver" to 0xFFC0C0C0.toInt(), "skyblue" to 0xFF87CEEB.toInt(), "slateblue" to 0xFF6A5ACD.toInt(),
        "slategray" to 0xFF708090.toInt(), "slategrey" to 0xFF708090.toInt(), "snow" to 0xFFFFFAFA.toInt(),
        "springgreen" to 0xFF00FF7F.toInt(), "steelblue" to 0xFF4682B4.toInt(), "tan" to 0xFFD2B48C.toInt(),
        "teal" to 0xFF008080.toInt(), "thistle" to 0xFFD8BFD8.toInt(), "tomato" to 0xFFFF6347.toInt(),
        "turquoise" to 0xFF40E0D0.toInt(), "violet" to 0xFFEE82EE.toInt(), "wheat" to 0xFFF5DEB3.toInt(),
        "white" to 0xFFFFFFFF.toInt(), "whitesmoke" to 0xFFF5F5F5.toInt(), "yellow" to 0xFFFFFF00.toInt(),
        "yellowgreen" to 0xFF9ACD32.toInt(),
    )
}
