package com.radium.inkwell.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

/**
 * HSV 与 ARGB 的转换沿用 [android.graphics.Color]。
 */
fun argbToHsv(argb: Long): FloatArray {
    val out = FloatArray(3)
    android.graphics.Color.colorToHSV(argb.toInt(), out)
    return out
}

fun Color.toHsv(): FloatArray = argbToHsv(toArgb().toLong() and 0xFFFFFFFFL)

fun hsvToColor(h: Float, s: Float, v: Float): Color = Color(android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)))

fun Color.toArgbLong(): Long = toArgb().toLong() and 0xFFFFFFFFL
