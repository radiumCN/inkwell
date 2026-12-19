package com.radium.inkwell.ui.nav

import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.itgsa.animation.sharedview.ViewAnimationManager
import com.itgsa.animation.sharedview.ViewAnimationExtras
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 只探测手机 ROM 声明的 SharedView 能力，不强行要求所有设备都支持一镜到底。
 *
 * 这条测试的价值在于把协议探测放进真机测试链。未支持的设备必须稳定走应用内 NavDisplay
 * 降级路径，支持的设备则把返回的 extras 留在 logcat 供视觉联调核对。
 */
@RunWith(AndroidJUnit4::class)
class SharedViewSupportDeviceTest {
    @Test
    fun sharedViewKitProbeIsSafeAndReportsDeviceContract() {
        val supportCode = runCatching { ViewAnimationManager.isViewAnimationSupported() }
            .getOrDefault(0)
        val extras = runCatching { ViewAnimationManager.getViewAnimationExtras() }
            .getOrNull()
        val bridgeSupported = SharedViewReaderBridge.isSupported()
        val packageName = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        val extrasSummary = extras?.entries
            ?.sortedBy { it.key }
            ?.joinToString { entry -> "${entry.key}=${entry.value}" }
            ?: "<none>"

        Log.i(
            TAG,
            "package=$packageName model=${android.os.Build.MODEL} sdk=${android.os.Build.VERSION.SDK_INT} " +
                "supportCode=$supportCode bridgeSupported=$bridgeSupported extras=$extrasSummary",
        )

        // Bridge 与 AAR 返回值必须一致。无论 ROM 支持与否，探测都不能让应用崩溃。
        assertEquals(supportCode > 0, bridgeSupported)
    }

    @Test
    fun sharedViewBlurCapabilityIsForwardedOnlyWhenDeclared() {
        val extras = runCatching { ViewAnimationManager.getViewAnimationExtras() }.getOrNull()
        val bundle = Bundle()
        val applied = SharedViewReaderBridge.applySupportedBlur(bundle, extras)
        val declared = extras?.containsKey(ViewAnimationExtras.EXTRA_BLUR) == true

        assertEquals(declared, applied)
        if (declared) assertEquals(true, bundle.getBoolean(ViewAnimationExtras.EXTRA_BLUR))
    }

    private companion object {
        const val TAG = "Inkwell.SharedViewProbe"
    }
}
