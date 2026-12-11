package com.radium.inkwell.data.prefs

import android.content.pm.ActivityInfo

internal enum class ReaderOrientation(val requestedOrientation: Int, val label: String, val summary: String? = null) {
    SYSTEM(ActivityInfo.SCREEN_ORIENTATION_USER, "跟随系统", "遵循系统旋转设置"),
    PORTRAIT(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, "竖屏"),
    LANDSCAPE(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, "横屏"),
    SENSOR(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, "跟随传感器", "系统锁定时也随设备旋转"),
    REVERSE_PORTRAIT(ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT, "反向竖屏"),
    REVERSE_LANDSCAPE(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, "反向横屏"),
}
