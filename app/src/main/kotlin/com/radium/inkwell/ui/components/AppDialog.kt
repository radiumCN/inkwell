package com.radium.inkwell.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * 确认 / 表单弹窗的统一出口：在 [AppScaffold] 内且开启玻璃效果（Android 13+ 与系统模糊开启）时使用同窗口
 * [OverlayDialog] 局部磨砂玻璃浮卡（背景清晰不糊、提亮次按钮与内块）；其余场景退回独立窗口 [WindowDialog]
 * （HyperOS 的居中标题弹窗，窄屏贴底、宽屏居中），标题 → 正文/内容 → 等宽「次要 | 主要」两块实心按钮。
 *
 * **调用方式不变**：调用方照旧 `if (show) AppAlertDialog(onDismissRequest = { show = false }, …)`。
 * Miuix 的弹窗是 `show` 驱动、自带退场动画的；若调用方一关就把它从组合树摘掉，退场动画会被掐断。
 * 所以这里自己持有可见状态：取消 / 点外面 / 返回键先把弹窗收下去，**动画播完**（`onDismissFinished`）
 * 才回调 [onDismiss]（默认即 [onDismissRequest]）。
 *
 * 确认键默认是例外，[onConfirm] 立刻回调、不自动收起：带 [confirmLoading] 的弹窗要留在原地转圈
 * （保存 WebDAV、导入中），收不收由调用方决定。点了就走的表单传 [closeOnConfirm]，确认也先收再回调。
 *
 * **收起一开始就把键盘一起收**：输入框不失焦，键盘会一直留到弹窗窗口销毁 —— 弹窗先降下去、键盘后脚才落，
 * 两段动画（被指出「割裂」）。弹窗贴在键盘上，键盘一落就带着它一起下去。内容里的输入框想让键盘「完成」
 * 等于点确认（同样先收再回调），`onDone = LocalDialogConfirm.current`。
 *
 * [confirmLoading] 期间次按钮的意思也变了：不是「关弹窗」而是「取消这次操作」（更新弹窗的「取消下载」）——
 * 点了立刻回调 [onDismiss]、弹窗留着，下载停了还要接着显示「重试」。要在加载中禁掉次按钮，调用方自己传
 * [dismissEnabled] = false（新建书源的「重新识别」就是这么做的）。
 *
 * 一旦开始收起，两个按钮都不再响应：从前点了「不加入」、退场动画还没播完时再点「加入」，
 * 两条路先后都跑 —— 刚加进书架的书又被「不加入」那条删掉。
 *
 * 页面不要再手搓居中 Surface 冒充弹层。从几项里选一个走原位弹出的列表（[SpinnerSettingRow] /
 * [AppDropdownMenu]），不走对话框。
 *
 * @param title null 时不画 Miuix 自带的居中标题行，由 [content] 自己画头部（更新弹窗：图标 + 标题 + 版本）
 * @param scrollable false 时内容区不替调用方滚动、也不限高 —— 内容里自己有滚动区时传（更新弹窗的更新说明要自己的
 *   边缘渐隐）。外面再套一层滚动的话，里面那层会量出无限高直接崩
 * @param closeOnConfirm 点确认先把弹窗收下去（键盘一起落），退场动画播完才回调 [onConfirm]（选字替换）。
 *   调用方在 [onConfirm] 里把弹窗摘掉的话，不开它就是「弹窗一下没了、键盘后脚才落」
 */
@Composable
fun AppAlertDialog(
    onDismissRequest: () -> Unit,
    title: String?,
    confirmText: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    dismissText: String? = "取消",
    onDismiss: (() -> Unit)? = onDismissRequest,
    confirmEnabled: Boolean = true,
    confirmLoading: Boolean = false,
    dismissEnabled: Boolean = true,
    text: String? = null,
    scrollable: Boolean = true,
    closeOnConfirm: Boolean = false,
    bodyMaxHeight: Dp = Dimens.dialogBodyMaxHeight,
    content: @Composable (ColumnScope.() -> Unit)? = null,
) {
    var show by remember { mutableStateOf(true) }
    // 取消键与「点外面 / 返回键」可能是两个不同的回调（「稍后再说」要记一笔，点外面不记），
    // closeOnConfirm 时确认键也是一条：收起时记下这次走的是哪条，动画播完再调。取的是重组后最新的那个回调
    var exit by remember { mutableStateOf(DialogExit.Request) }
    val latestRequest by rememberUpdatedState(onDismissRequest)
    val latestCancel by rememberUpdatedState(onDismiss ?: onDismissRequest)
    val latestConfirm by rememberUpdatedState(onConfirm)
    val canConfirm by rememberUpdatedState(confirmEnabled && !confirmLoading)
    val closesOnConfirm by rememberUpdatedState(closeOnConfirm)
    val latestConfirmText by rememberUpdatedState(confirmText)
    val latestDismissText by rememberUpdatedState(dismissText)
    val latestConfirmEnabled by rememberUpdatedState(confirmEnabled)
    val latestConfirmLoading by rememberUpdatedState(confirmLoading)
    val latestDismissEnabled by rememberUpdatedState(dismissEnabled)
    val latestText by rememberUpdatedState(text)
    val latestContent by rememberUpdatedState(content)
    // 确认键和内容里的「完成」键（LocalDialogConfirm）走同一条：收起中、禁用、加载中都吞掉
    val confirm: () -> Unit = remember {
        {
            when {
                !show || !canConfirm -> Unit
                closesOnConfirm -> {
                    exit = DialogExit.Confirm
                    show = false
                }
                else -> latestConfirm()
            }
        }
    }
    val overlayBackdrop = currentOverlayBackdrop()
    val pageColor = currentOverlayPageColor()
    val currentStyle = LocalPopupStyle.current
    val popupStyle = remember { currentStyle }
    val preferGlass = popupStyle.usesGlass
    val softGlass = popupStyle.isSoftGlass
    val useOverlayGlass = preferGlass && overlayBackdrop != null && rememberCrossWindowBlurEnabled()

    // 同 AppBottomSheet：声明在顶栏 actions 里的弹窗别继承顶栏玻璃组，同时清掉取样图层防止嵌套叠层。
    CompositionLocalProvider(
        LocalBarButtonGroup provides null,
        LocalOverlayBackdrop provides null,
        LocalOverlayBackdropRegistry provides null,
    ) {
        if (useOverlayGlass) {
            val backdrop = overlayBackdrop
            val scheme = MiuixTheme.colorScheme
            val textStyles = MiuixTheme.textStyles
            val panelColor = scheme.background
            val dark = isDarkTheme(scheme)
            val topAlpha = dialogGlassTopAlpha(dark, softGlass)
            val bottomAlpha = dialogGlassBottomAlpha(dark, softGlass)
            val glassScheme = remember(
                scheme.primary,
                scheme.surface,
                scheme.background,
                scheme.onSurface,
                scheme.onSurfaceSecondary,
                scheme.onSurfaceVariantSummary,
                scheme.onBackgroundVariant,
                scheme.error,
                panelColor,
                topAlpha,
                dark,
                softGlass,
            ) {
                glassAdjustedScheme(scheme, panelColor, topAlpha, dark, softGlass)
            }
            val glassStyle = remember(
                scheme.primary,
                scheme.surfaceContainer,
                scheme.surfaceContainerHigh,
                scheme.surfaceContainerHighest,
                panelColor,
                topAlpha,
                dark,
                softGlass,
            ) {
                popupGlassStyle(scheme, panelColor, topAlpha, dark, softGlass)
            }
            val dialogLayer = remember(glassStyle.innerCardColor) {
                CardLayer(color = glassStyle.innerCardColor, margin = 0.dp)
            }
            OverlayDialog(
                show = show,
                modifier = modifier.blockTouchesBelow(),
                title = title,
                titleColor = glassScheme.onSurface,
                cornerRadius = AppShapes.radiusDialog,
                backgroundColor = panelColor.copy(alpha = bottomAlpha),
                enableWindowDim = true,
                dimColor = dialogGlassScrim(dark, scheme.onSurface),
                renderInRootScaffold = false,
                surface = {
                    Modifier.popupGlassSurface(
                        backdrop = backdrop,
                        pageColor = pageColor,
                        tintColor = panelColor,
                        inkColor = scheme.onSurface,
                        topAlpha = topAlpha,
                        bottomAlpha = bottomAlpha,
                        blurRadius = popupGlassBlurLarge(softGlass),
                        topCornerRadius = cornerRadius,
                        bottomCornerRadius = cornerRadius,
                        dark = dark,
                        softGlass = softGlass,
                    )
                },
                onDismissRequest = { if (!latestConfirmLoading && latestDismissEnabled) show = false },
                onDismissFinished = {
                    when (exit) {
                        DialogExit.Request -> latestRequest()
                        DialogExit.Cancel -> latestCancel()
                        DialogExit.Confirm -> latestConfirm()
                    }
                },
            ) {
                MiuixTheme(colors = glassScheme, textStyles = textStyles) {
                    CompositionLocalProvider(
                        LocalContentColor provides glassScheme.onSurface,
                        LocalCardLayer provides dialogLayer,
                        LocalPopupGlass provides glassStyle,
                        LocalBarButtonGroup provides null,
                        LocalOverlayBackdrop provides null,
                        LocalOverlayBackdropRegistry provides null,
                    ) {
                        DialogBodyContent(
                            show = show,
                            text = latestText,
                            scrollable = scrollable,
                            bodyMaxHeight = bodyMaxHeight,
                            confirmText = latestConfirmText,
                            dismissText = latestDismissText,
                            confirmEnabled = latestConfirmEnabled,
                            confirmLoading = latestConfirmLoading,
                            dismissEnabled = latestDismissEnabled,
                            confirm = confirm,
                            onCancelClick = {
                                when {
                                    !show -> Unit
                                    latestConfirmLoading -> latestCancel()
                                    else -> {
                                        exit = DialogExit.Cancel
                                        show = false
                                    }
                                }
                            },
                            content = latestContent,
                        )
                    }
                }
            }
        } else {
            WindowDialog(
                show = show,
                modifier = modifier,
                title = title,
                cornerRadius = AppShapes.radiusDialog,
                backgroundColor = if (preferGlass) {
                    popupPanelColor(MiuixTheme.colorScheme.background)
                } else {
                    MiuixTheme.colorScheme.background
                },
                // 加载中、或调用方禁了取消（加入书架落库中）时，不让点外面 / 返回键把它关掉 ——
                // 否则保存到一半弹窗没了，结果提示落在别的页面上。取消键灰着，外面那条路也得一起关
                onDismissRequest = { if (!latestConfirmLoading && latestDismissEnabled) show = false },
                onDismissFinished = {
                    when (exit) {
                        DialogExit.Request -> latestRequest()
                        DialogExit.Cancel -> latestCancel()
                        DialogExit.Confirm -> latestConfirm()
                    }
                },
            ) {
                if (preferGlass) DialogWindowBlur(visible = show)
                CompositionLocalProvider(LocalPopupGlass provides null) {
                    DialogBodyContent(
                        show = show,
                        text = latestText,
                        scrollable = scrollable,
                        bodyMaxHeight = bodyMaxHeight,
                        confirmText = latestConfirmText,
                        dismissText = latestDismissText,
                        confirmEnabled = latestConfirmEnabled,
                        confirmLoading = latestConfirmLoading,
                        dismissEnabled = latestDismissEnabled,
                        confirm = confirm,
                        onCancelClick = {
                            when {
                                !show -> Unit
                                latestConfirmLoading -> latestCancel()
                                else -> {
                                    exit = DialogExit.Cancel
                                    show = false
                                }
                            }
                        },
                        content = latestContent,
                    )
                }
            }
        }
    }
}

@Composable
private fun DialogBodyContent(
    show: Boolean,
    text: String?,
    scrollable: Boolean,
    bodyMaxHeight: Dp,
    confirmText: String,
    dismissText: String?,
    confirmEnabled: Boolean,
    confirmLoading: Boolean,
    dismissEnabled: Boolean,
    confirm: () -> Unit,
    onCancelClick: () -> Unit,
    content: @Composable (ColumnScope.() -> Unit)?,
) {
    // 放在弹窗内容里：键盘和焦点是弹窗所在窗口的。
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    LaunchedEffect(show) {
        if (!show) {
            keyboard?.hide()
            focusManager.clearFocus(force = true)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        if (text != null || content != null) {
            val bodyScroll = rememberScrollState()
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(
                        if (scrollable) {
                            // 键盘展开或字号较大时，先给页脚留足高度，余下的正文在弹窗内滚动。
                            Modifier.weight(1f, fill = false)
                                .heightIn(max = bodyMaxHeight)
                                .pageScroll()
                                .verticalScroll(bodyScroll, overscrollEffect = null)
                        } else {
                            Modifier
                        },
                    ),
                verticalArrangement = Arrangement.spacedBy(Dimens.gapM),
            ) {
                if (text != null) {
                    // 字号/颜色照 Miuix 弹窗的 summary：居中、body1、onSurfaceSecondary
                    Text(
                        text,
                        modifier = Modifier.fillMaxWidth(),
                        style = MiuixTheme.textStyles.body1,
                        color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
                if (content != null) {
                    CompositionLocalProvider(LocalDialogConfirm provides confirm) { content() }
                }
            }
            Spacer(Modifier.height(Dimens.gapXL))
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapM),
        ) {
            if (dismissText != null) {
                SecondaryButton(
                    text = dismissText,
                    // 收起中的点击只吞掉、不把按钮置灰：置灰的话两个按钮会在退场动画里闪一下禁用色
                    onClick = onCancelClick,
                    enabled = dismissEnabled,
                    modifier = Modifier.weight(1f),
                )
            }
            PrimaryButton(
                text = confirmText,
                onClick = confirm,
                enabled = confirmEnabled,
                loading = confirmLoading,
                modifier = if (dismissText != null) Modifier.weight(1f) else Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 弹窗是怎么收起来的：动画播完按它回调 */
private enum class DialogExit { Request, Cancel, Confirm }

/**
 * [AppAlertDialog] 内容里的「点确认」：和确认键同一条路（禁用、加载中、收起中都不响应；[closeOnConfirm] 时先收再回调）。
 * 给输入框的键盘「完成」用：`CompactTextField(onDone = LocalDialogConfirm.current)`。弹窗外面读到的是空操作
 */
val LocalDialogConfirm = staticCompositionLocalOf<() -> Unit> { {} }
