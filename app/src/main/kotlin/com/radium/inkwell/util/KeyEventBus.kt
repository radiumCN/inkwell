package com.radium.inkwell.util

import android.view.KeyEvent
import com.radium.inkwell.reader.api.FlipDirection
import kotlinx.coroutines.flow.MutableSharedFlow

/** MainActivity / ReaderActivity 拦截音量键与外接键盘翻页键 → 阅读页消费。菜单/弹层打开时放行。 */
class KeyEventBus {
    @Volatile
    var volumeFlipEnabled: Boolean = false

    @Volatile
    var keyboardFlipEnabled: Boolean = false

    val flipEvents = MutableSharedFlow<FlipDirection>(extraBufferCapacity = 4)

    /** 返回 true 表示事件被消费 */
    fun onVolumeKey(isVolumeUp: Boolean): Boolean {
        if (!volumeFlipEnabled) return false
        flipEvents.tryEmit(if (isVolumeUp) FlipDirection.BACKWARD else FlipDirection.FORWARD)
        return true
    }

    /** 外接键盘方向键 / PageUp / PageDown / Space 翻页。返回 true 表示已消费。 */
    fun onKeyboardFlipKey(direction: FlipDirection): Boolean {
        if (!keyboardFlipEnabled) return false
        flipEvents.tryEmit(direction)
        return true
    }
}

/** 将外接键盘翻页按键统一映射为翻页方向，避免 MainActivity / ReaderActivity 双处维护分叉。 */
internal fun keyboardFlipDirection(keyCode: Int): FlipDirection? = when (keyCode) {
    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE -> FlipDirection.FORWARD
    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> FlipDirection.BACKWARD
    else -> null
}
