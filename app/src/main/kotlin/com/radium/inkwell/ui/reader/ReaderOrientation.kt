package com.radium.inkwell.ui.reader

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.core.app.MultiWindowModeChangedInfo
import androidx.core.util.Consumer
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.prefs.ReaderOrientation
import com.radium.inkwell.data.prefs.ReaderPrefs
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal data class ReaderOrientationSetting(
    val selected: ReaderOrientation,
    val systemManaged: Boolean,
    val onSelect: (ReaderOrientation) -> Unit,
)

@Composable
internal fun rememberReaderOrientation(reading: Boolean): ReaderOrientationSetting {
    val activity = LocalActivity.current as? ComponentActivity
    var inMultiWindow by remember(activity) { mutableStateOf(activity?.isInMultiWindowMode == true) }
    DisposableEffect(activity) {
        val listener = Consumer<MultiWindowModeChangedInfo> { inMultiWindow = it.isInMultiWindowMode }
        activity?.addOnMultiWindowModeChangedListener(listener)
        onDispose { activity?.removeOnMultiWindowModeChangedListener(listener) }
    }
    val systemManaged = inMultiWindow || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
        LocalConfiguration.current.smallestScreenWidthDp >= 600)
    val prefs = koinInject<ReaderPrefs>()
    val selected by prefs.screenOrientation.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    if (reading && activity != null) {
        // 导航栈顶控制方向。阅读页仍在播放退场动画时，也要把方向交还给新页面。
        val previous = rememberSaveable(activity) { activity.requestedOrientation }
        DisposableEffect(activity) {
            onDispose {
                if (!activity.isChangingConfigurations && activity.requestedOrientation != previous) {
                    activity.requestedOrientation = previous
                }
            }
        }
        val requested = if (systemManaged) previous else selected.requestedOrientation
        SideEffect {
            if (activity.requestedOrientation != requested) activity.requestedOrientation = requested
        }
    }

    return ReaderOrientationSetting(selected, systemManaged) { option ->
        scope.launch { prefs.setScreenOrientation(option) }
    }
}
