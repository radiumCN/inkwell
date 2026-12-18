package com.radium.inkwell.ui.explore

import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.barBlurActive
import com.radium.inkwell.ui.components.withMainActivity
import com.radium.inkwell.ui.theme.InkwellTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExploreSourceCapsuleAndroidTest {
    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun leavingExploreReleasesEmptySearchBackdropOnlyAfterCapsuleExits() = withMainActivity { activity ->
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var visible by mutableStateOf(true)
        var height by mutableStateOf(0.dp)
        val shown = CountDownLatch(1)
        val leaving = CountDownLatch(1)
        val released = CountDownLatch(1)
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    CompositionLocalProvider(LocalPopupStyle provides PopupStyle.SOFT_GLASS) {
                        // 无历史、无结果时，取样层只为来源胶囊保留。
                        AppScaffold(blurBars = visible || height > 0.dp, floatingToolbar = {
                            val current = visible
                            val measured = height > 0.dp
                            val sampling = barBlurActive()
                            ExploreSourceCapsule(current, "测试来源", {}, onHeightChange = { height = it })
                            SideEffect {
                                if (current && measured && sampling) shown.countDown()
                                if (!current && measured && sampling) leaving.countDown()
                                if (!current && !measured && !sampling) released.countDown()
                            }
                        }) { }
                    }
                }
            }
        }
        assertTrue("发现页未建立胶囊取样层", shown.await(10, TimeUnit.SECONDS))
        instrumentation.runOnMainSync { visible = false }
        assertTrue("胶囊退场时提前撤掉了取样层", leaving.await(10, TimeUnit.SECONDS))
        assertTrue("搜索空态仍保留胶囊高度或取样层", released.await(10, TimeUnit.SECONDS))
    }
}
