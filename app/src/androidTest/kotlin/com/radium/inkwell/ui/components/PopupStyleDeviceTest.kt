package com.radium.inkwell.ui.components

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.ui.settings.PopupStyleCard
import com.radium.inkwell.ui.theme.InkwellTheme
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import top.yukonga.miuix.kmp.basic.Text

@RunWith(AndroidJUnit4::class)
class PopupStyleDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test
    fun realPreviewCanReopenAfterEveryMaterialChange() = withMainActivity { activity ->
        var selected by mutableStateOf(PopupStyle.SOFT_GLASS)
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    ProvidePopupStyle(selected) {
                        AppScaffold { padding ->
                            Box(Modifier.padding(padding)) {
                                PopupStyleCard(selected, onSelect = { selected = it })
                            }
                        }
                    }
                }
            }
        }
        // 磨砂切到实色会撤掉整个页面图层。若退场丢失回调，下一次点击无法再次打开。
        for (next in listOf(PopupStyle.GLASS, PopupStyle.SOLID, PopupStyle.SOFT_GLASS)) {
            click("面板")
            click("切换为${next.label}")
            await(next.label) { selected == next }
        }
        click("弹窗")
        click("切到磨砂玻璃")
        await("切换对话框") { selected == PopupStyle.GLASS }
        click("菜单")
        click("不透明实色卡片")
        await("同窗口菜单") { selected == PopupStyle.SOLID }
        click("菜单")
        click("轻透模糊、柔光与光学边光")
        await("独立窗口菜单") { selected == PopupStyle.SOFT_GLASS }
    }

    @Test
    fun narrowLargeTextWrapsStyleNamesAndKeepsPreviewButtonsOnOneLine() = withMainActivity { activity ->
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    val density = Density(LocalDensity.current.density, fontScale = 1.35f)
                    CompositionLocalProvider(LocalDensity provides density) {
                        Box(Modifier.requiredWidth(320.dp)) {
                            PopupStyleCard(PopupStyle.SOLID, onSelect = {})
                        }
                    }
                }
            }
        }
        fun textHeight(label: String): Int {
            val bounds = Rect()
            find(label)?.getBoundsInScreen(bounds)
            return bounds.height()
        }
        val labels = PopupStyle.entries.map { it.label }
        val buttons = listOf("面板", "弹窗", "菜单")
        await("材质选项与试弹按钮已显示") { (buttons + labels).all { textHeight(it) > 0 } }
        val heights = (buttons + labels).associateWith(::textHeight)
        val line = heights.getValue("面板")
        for (button in buttons) {
            assertTrue("按钮应保持单行 $heights", heights.getValue(button) in (line - 1)..(line + 1))
        }
        for (label in labels) {
            assertTrue("材质名应分两行 $heights", heights.getValue(label) > line * 1.5f)
        }
    }

    @Test
    fun previewExplainsTheFallbackWithoutChangingSelection() = withMainActivity { activity ->
        var selected by mutableStateOf(PopupStyle.SOFT_GLASS)
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    CompositionLocalProvider(
                        LocalPopupStyle provides PopupStyle.SOLID,
                        LocalCrossWindowBlurEnabled provides true,
                    ) {
                        AppScaffold { padding ->
                            Box(Modifier.padding(padding)) {
                                PopupStyleCard(selected, onSelect = { selected = it })
                            }
                        }
                    }
                }
            }
        }
        click("面板")
        await("预览展示实际材质") {
            find("当前风格：实色卡片") != null &&
                find("已选择柔光玻璃。当前无法使用应用内玻璃效果，暂时显示实色卡片。") != null
        }
        assertEquals(PopupStyle.SOFT_GLASS, selected)
        click("切换为磨砂玻璃")
        await("保留原来选择的切换顺序") { selected == PopupStyle.GLASS }
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun losingBackdropDoesNotRecreateOrStrandAnOpenSheet() = withMainActivity { activity ->
        var enabled by mutableStateOf(true)
        var visible by mutableStateOf(true)
        val mounts = AtomicInteger()
        val callbacks = AtomicInteger()
        instrumentation.runOnMainSync {
            activity.setContent {
                InkwellTheme {
                    val effective = if (enabled) PopupStyle.SOFT_GLASS else PopupStyle.SOLID
                    CompositionLocalProvider(LocalPopupStyle provides effective) {
                        AppScaffold {
                            if (visible) {
                                AppBottomSheet(title = "材质", onDismissRequest = { visible = false }) {
                                    DisposableEffect(Unit) {
                                        mounts.incrementAndGet()
                                        onDispose { }
                                    }
                                    Text(if (LocalPopupGlass.current == null) "已降级" else "已取样")
                                    AppTextButton(text = "退场", onClick = {
                                        dismiss { callbacks.incrementAndGet() }
                                    })
                                }
                            }
                        }
                    }
                }
            }
        }
        await("初始取样") { find("已取样") != null }
        instrumentation.runOnMainSync { enabled = false }
        await("撤掉取样") { find("已降级") != null }
        instrumentation.runOnMainSync { enabled = true }
        await("恢复取样") { find("已取样") != null }
        click("退场")
        instrumentation.runOnMainSync { enabled = false }
        await("完成退场") { !visible && callbacks.get() == 1 }
        assertEquals(1, mounts.get())
    }

    // Compose 暴露虚拟子节点，系统按文字搜索不会遍历所有虚拟节点。
    private fun find(label: String): AccessibilityNodeInfo? {
        fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser && node.text?.toString() == label) return node
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: continue
                visit(child)?.let { return it }
            }
            return null
        }
        return instrumentation.uiAutomation.rootInActiveWindow?.let(::visit)
    }

    private fun click(label: String) {
        await("点击 $label") {
            val node = find(label) ?: return@await false
            generateSequence(node) { it.parent }.firstOrNull { it.isClickable && it.isEnabled }
                ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
    }

    private fun await(description: String, ready: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (!ready()) {
            check(SystemClock.uptimeMillis() < deadline) { "等待超时 $description" }
            SystemClock.sleep(80)
        }
    }
}
