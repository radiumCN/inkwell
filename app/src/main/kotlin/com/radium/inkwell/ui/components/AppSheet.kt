package com.radium.inkwell.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.layout.BottomSheetDefaults
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowBottomSheet

/** [AppBottomSheet] 内容里拿得到的收起动作 */
@Stable
interface AppSheetScope {
    /**
     * 先把面板收下去（播完退场动画），再执行 [then]、并回调 `onDismissRequest`。
     *
     * 点了选项要「收起后再办事」时用它：从前各页手写 `scope.launch { sheetState.hide(); … }`，
     * 漏写的那几处一点就把面板从组合树摘掉，退场动画被掐断、一帧之内消失。
     */
    fun dismiss(then: () -> Unit = {})
}

/**
 * 底部面板的统一出口：在 [AppScaffold] 内且应用内玻璃能力可用（Android 13+）时使用同窗口
 * [OverlayBottomSheet] 局部磨砂玻璃（上方页面保持清晰、面板内卡提亮）；其余场景退回独立窗口
 * [WindowBottomSheet]（HyperOS 的圆角上沿 + 拖动条 + 居中标题）。
 *
 * **调用方式与 M3 `ModalBottomSheet` 一样是条件组合**：`if (show) AppBottomSheet(onDismissRequest = { show = false }) { … }`。
 * 这里自己持有可见状态 —— 下滑、点蒙层、返回键、[AppSheetScope.dismiss] 都先播退场动画，播完才回调
 * [onDismissRequest]，调用方据此把它摘掉。
 *
 * [padNavigationBar] 默认在内容末尾垫一份导航栏高度，适用于短面板或带独立固定页脚的面板。
 * 列表需要滚到手势栏下面时传 false，把 [sheetBottomInset] 垫进列表的 `contentPadding` 末尾，确保最后一行能滚出来。
 * 键盘由 Miuix 自己 `imePadding()` 让开。
 *
 * **面板里怎么排**（照 Miuix 示例 App 的底部面板）：内容离面板两边 24dp（Miuix 面板默认的内边距）；列表、开关这类行
 * 一律装进卡片（[SettingGroup] / [groupedCardItem]），卡上面要标题就用 [SectionHeader]；输入框直接放在面板上。
 * 卡片颜色由这里经 [LocalCardLayer] 给到内容（实色态见 [sheetCardColor]，玻璃态见 [glassInnerCardColor]），
 * 内容里照常写 SettingGroup、groupedCardItem、SectionHeader，不用自己传色、算边距。
 *
 * @param title 居中标题（Miuix 面板自带的那一行）。要放自定义抬头（书名 + 副标题）就传 null，在内容里自己排
 * @param backgroundColor 面板底色。默认 Miuix 的 `background`（与卡片同色，浅色白、深色亮一档）；
 *   阅读器里传 readerOverlayColor()
 * @param enableWindowDim 控制窗口背后的遮罩与模糊。阅读设置的实时预览由阅读页的同窗口面板处理。
 * @param allowDismiss false 时下滑、点蒙层、返回键都关不掉（下滑会弹回原位），只有 [AppSheetScope.dismiss] 能关。
 *   给「有没保存的改动」的编辑面板用：Miuix 是先把面板动画移出屏幕、再回调关闭请求，回调里说「不」就晚了，
 *   只能事先把这条路关上。返回键要不要改成「问一句」由调用方在内容里另挂 NavigationBackHandler
 *   （内容里的比面板自己的后注册，优先拿到返回事件）
 * @param startAction 标题行左侧的动作位（HyperOS 编辑面板的「×」）。要配 [title] 才有那一行
 * @param endAction 标题行右侧的动作位（HyperOS 编辑面板的「✓」，保存 / 确定）。要配 [title] 才有那一行
 * @param dragHandleColor 顶上拖动条的颜色。只有阅读设置面板会换：拖着字号 / 亮度滑轨时面板整个让开（底色、拖动条一起淡掉），
 *   只留手上那一条，整屏正文都是预览
 */
@Composable
fun AppBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    backgroundColor: Color = MiuixTheme.colorScheme.background,
    padNavigationBar: Boolean = true,
    enableWindowDim: Boolean = true,
    allowDismiss: Boolean = true,
    startAction: (@Composable AppSheetScope.() -> Unit)? = null,
    endAction: (@Composable AppSheetScope.() -> Unit)? = null,
    dragHandleColor: Color = BottomSheetDefaults.dragHandleColor(),
    content: @Composable AppSheetScope.() -> Unit,
) {
    var show by remember { mutableStateOf(true) }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }
    val latestDismiss by rememberUpdatedState(onDismissRequest)
    val latestContent by rememberUpdatedState(content)
    val latestStartAction by rememberUpdatedState(startAction)
    val latestEndAction by rememberUpdatedState(endAction)
    val scope = remember {
        object : AppSheetScope {
            override fun dismiss(then: () -> Unit) {
                pending = then
                show = false
            }
        }
    }
    val overlayBackdrop = currentOverlayBackdrop()
    val pageColor = currentOverlayPageColor()
    val popupStyle = LocalPopupStyle.current
    val preferGlass = popupStyle.usesGlass
    val softGlass = popupStyle.isSoftGlass
    // 仅固定本次展示的 Miuix 宿主。系统切换模糊或图层撤销时，原地改材质并保留退场回调。
    val useOverlay = remember {
        preferGlass && overlayBackdrop != null && enableWindowDim && backgroundColor.alpha == 1f
    }

    val windowLayout = rememberAppWindowLayout()
    val sheetModifier = if (windowLayout.isWide) {
        modifier.widthIn(max = Dimens.sheetMaxWidth)
    } else {
        modifier
    }

    // 弹层在自己的窗口或宿主里，清掉顶栏玻璃组标记；进门也清掉取样图层，避免面板内再弹层时递归或叠层错位。
    CompositionLocalProvider(
        LocalBarButtonGroup provides null,
        LocalOverlayBackdrop provides null,
        LocalOverlayBackdropRegistry provides null,
    ) {
        if (useOverlay) {
            val scheme = MiuixTheme.colorScheme
            val textStyles = MiuixTheme.textStyles
            // Miuix 持有已注册的 surface / content。纸色可在打开后异步切换，两个槽位都要读最新值。
            val panel by rememberUpdatedState(backgroundColor)
            val page by rememberUpdatedState(pageColor)
            val dark by rememberUpdatedState(isDarkTheme(scheme))
            val soft by rememberUpdatedState(softGlass)
            val topAlpha = sheetGlassTopAlpha(dark, soft)
            val palette by rememberUpdatedState(
                if (preferGlass && overlayBackdrop != null) {
                    rememberPopupGlassPalette(scheme, panel, topAlpha, dark, soft)
                } else null,
            )
            val backdrop by rememberUpdatedState(overlayBackdrop.takeIf { palette != null })
            val bottomAlpha = if (backdrop == null) 1f else sheetGlassBottomAlpha(dark, soft)
            val glassHandleColor = remember(dark, scheme.onSurface) {
                if (dark) Color.White.copy(alpha = 0.28f) else scheme.onSurface.copy(alpha = 0.22f)
            }
            val effectiveHandleColor = if (backdrop != null && dragHandleColor == BottomSheetDefaults.dragHandleColor()) {
                glassHandleColor
            } else {
                dragHandleColor
            }
            // Miuix 在 Scaffold 的 PopupHost 重新组合这些槽位。只在声明处包主题会丢失正文和按钮配色。
            @Composable
            fun SheetSlot(action: Boolean, slot: @Composable () -> Unit) {
                val glassScheme = palette?.colors ?: scheme
                val glassStyle = palette?.style
                val cardColor = glassStyle?.innerCardColor ?: sheetCardColor(scheme, panel)
                val layer = remember(cardColor) { CardLayer(color = cardColor, margin = SHEET_MARGIN) }
                MiuixTheme(colors = glassScheme, textStyles = textStyles) {
                    CompositionLocalProvider(
                        LocalContentColor provides glassScheme.onSurface,
                        LocalCardLayer provides layer,
                        LocalPopupGlass provides glassStyle,
                        LocalSheetGlassActionStyle provides if (action) glassStyle else null,
                        LocalBarButtonGroup provides null,
                        LocalOverlayBackdrop provides null,
                        LocalOverlayBackdropRegistry provides null,
                        content = slot,
                    )
                }
            }

            OverlayBottomSheet(
                show = show,
                modifier = sheetModifier.blockTouchesBelow(),
                title = title,
                cornerRadius = AppShapes.radiusExtraLarge,
                startAction = latestStartAction?.let {
                    {
                        SheetSlot(action = true) {
                            latestStartAction?.invoke(scope)
                        }
                    }
                },
                endAction = latestEndAction?.let {
                    {
                        SheetSlot(action = true) {
                            latestEndAction?.invoke(scope)
                        }
                    }
                },
                backgroundColor = panel.copy(alpha = bottomAlpha),
                enableWindowDim = true,
                dimColor = if (backdrop == null) scheme.windowDimming else sheetGlassScrim(dark, scheme.onSurface),
                allowDismiss = allowDismiss,
                dragHandleColor = effectiveHandleColor,
                insideMargin = DpSize(0.dp, 0.dp),
                renderInRootScaffold = false,
                surface = {
                    if (isOverscroll) {
                        Modifier.background(panel.copy(alpha = bottomAlpha))
                    } else {
                        Modifier.popupGlassSurface(
                            backdrop = backdrop,
                            pageColor = page,
                            tintColor = panel,
                            inkColor = scheme.onSurface,
                            topAlpha = topAlpha,
                            bottomAlpha = bottomAlpha,
                            blurRadius = popupGlassBlurLarge(soft),
                            topCornerRadius = cornerRadius,
                            bottomCornerRadius = 0.dp,
                            dark = dark,
                            bottomDocked = true,
                            softGlass = soft,
                        )
                    }
                },
                onDismissRequest = { show = false },
                onDismissFinished = {
                    latestDismiss()
                    pending?.invoke()
                    pending = null
                },
            ) {
                SheetSlot(action = false) {
                    HideKeyboardOnDismiss(show)
                    Column(Modifier.fillMaxWidth()) {
                        latestContent(scope)
                        if (padNavigationBar) {
                            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                        }
                    }
                }
            }
        } else {
            WindowBottomSheet(
                show = show,
                modifier = sheetModifier,
                title = title,
                cornerRadius = AppShapes.radiusExtraLarge,
                startAction = startAction?.let { action -> { scope.action() } },
                endAction = endAction?.let { action -> { scope.action() } },
                backgroundColor = backgroundColor,
                enableWindowDim = enableWindowDim,
                allowDismiss = allowDismiss,
                dragHandleColor = dragHandleColor,
                // 左右边距由内容按 cardMargin() 自己留（见上面「面板里怎么排」）：输入框、卡片离面板边 24dp，
                // 卡里的行再自带 16dp。交给 Miuix 留的话，分组卡、groupedCardItem 自带的外边距会再叠一层
                insideMargin = DpSize(0.dp, 0.dp),
                onDismissRequest = { show = false },
                onDismissFinished = {
                    // 先让调用方摘掉面板，再办事：事情若是「打开另一个面板」，两个面板不会叠着同时在组合树里
                    latestDismiss()
                    pending?.invoke()
                    pending = null
                },
            ) {
                SyncDialogWindowEdgeToEdge()
                HideKeyboardOnDismiss(show)
                // 窗口遮罩同时控制背后的模糊；用户选择实色卡片时关闭跨窗口模糊。
                if (enableWindowDim && preferGlass) DialogWindowBlur(visible = show)
                val layer = CardLayer(
                    color = sheetCardColor(MiuixTheme.colorScheme, backgroundColor),
                    margin = SHEET_MARGIN,
                )
                CompositionLocalProvider(
                    LocalCardLayer provides layer,
                    LocalPopupGlass provides null,
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        scope.content()
                        if (padNavigationBar) {
                            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                        }
                    }
                }
            }
        }
    }
}

/** 面板收起一开始就同步收起键盘与焦点，避免面板先滑走、键盘滞后落下并裁切后续提示条。 */
@Composable
private fun HideKeyboardOnDismiss(show: Boolean) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    LaunchedEffect(show) {
        if (!show) {
            keyboard?.hide()
            focusManager.clearFocus(force = true)
        }
    }
}

/** 面板里内容离两边的距离：Miuix 面板默认的内边距（`BottomSheetDefaults.insideMargin`） */
private val SHEET_MARGIN = Dimens.gapXL

/**
 * 面板里分组卡的底色：要和面板底差一档，卡上的摘要小字还得 ≥ 4.5:1。
 * - App 里（面板底 `background` 与卡片色 `surfaceContainer` 同一个色）：优先取 `surfaceContainerHigh`。
 *   与面板底的对比度低于 1.08:1 时，改用 `surfaceContainerHighest`，让深色面板里的卡片也有可见的边界。
 *   没照 Miuix 示例 App 用 `secondaryContainer`：深色下它是 #434343，摘要色（半透明白）压在上面只有约 3.8:1；
 *   也没一律用 `surfaceContainerHighest`：几套深色品牌预设上它亮得过头，摘要字掉到 4.4:1。每套预设都在 `SheetCardTest` 里过一遍。
 * - 阅读器里（`ReaderThemeScope` 把浮层底和卡片分成了两档）：照旧用卡片色，与阅读设置面板里的卡一致。
 */
internal fun sheetCardColor(scheme: Colors, sheetBackground: Color): Color = when {
    sheetBackground != scheme.surfaceContainer -> scheme.surfaceContainer
    AppThemes.contrast(scheme.surfaceContainerHigh, sheetBackground) >= 1.08f -> scheme.surfaceContainerHigh
    else -> scheme.surfaceContainerHighest
}
