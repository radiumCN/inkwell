package com.radium.inkwell.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 主按钮：Miuix 实心强调色按钮（`buttonColorsPrimary`），带加载态。
 *
 * 加载指示用 [AppLoadingIndicator]（钉 [Dimens.buttonSpinner]），叠在文字上而不是替换文字 ——
 * 按钮宽度也就不会跟着内容一起跳。
 *
 * 按压反馈是 Miuix 主题提供的 `LocalIndication`（HyperOS 那种按下压暗），不用自己传。
 */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        minHeight = Dimens.buttonMinHeight,
        colors = ButtonDefaults.buttonColorsPrimary(),
        modifier = modifier,
    ) {
        ButtonContent(text, loading)
    }
}

/**
 * 次按钮：Miuix 默认的浅灰实心按钮（`buttonColors`，底是 `secondaryVariant`）；
 * 在磨砂玻璃对话框内自动切换为提亮半透玻璃胶囊配细亮边。
 *
 * 对话框里与 [PrimaryButton] 并排使用，分别对应取消和确认。
 */
@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
) {
    val glass = LocalPopupGlass.current
    val colors = if (glass != null) {
        ButtonDefaults.buttonColors(
            color = glass.pillButtonColor,
            disabledColor = glass.pillButtonColor.copy(alpha = glass.pillButtonColor.alpha * DISABLED_ALPHA),
            contentColor = MiuixTheme.colorScheme.onSurface,
            disabledContentColor = MiuixTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA),
        )
    } else {
        ButtonDefaults.buttonColors()
    }
    val decorated = if (glass != null) {
        modifier.squircleOverlayBorder(Dimens.strokeThin, glass.pillButtonBorder, ButtonDefaults.CornerRadius)
    } else {
        modifier
    }
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        minHeight = Dimens.buttonMinHeight,
        colors = colors,
        modifier = decorated,
    ) {
        ButtonContent(text, loading)
    }
}

/**
 * 图标按钮。包一层的理由有两个：
 *
 * - **触控下限**：Miuix `IconButton` 默认 40×40dp，低于 48dp（[Dimens.touchTarget]）。这里把最小尺寸抬上去，
 *   按压的圆底也跟着大一圈 —— 可点区与看得见的反馈是同一块，不会出现「点在圆外也触发」。
 * - **禁用态**：Miuix 的图标按钮禁用时只是不响应，图标颜色不变，看不出它点不了。这里把内容色压到 38%。
 *
 * @param contentColor 图标色。默认沿用外层（顶栏上是 onSurface）；阅读器浮层、删除这类要换色的地方传
 *
 * **放在顶栏里时自动变成玻璃圆**：[AppTopBar] / [AppToolbar] 把导航位、动作位包进 [BarButtonGroup]，
 * 组里的它画成一格（[BarButtonSlot]：一枚 40dp 的玻璃圆，几个挨着就合成一条胶囊，按下整组微缩）。
 * 页面照旧写 `AppIconButton`，别在顶栏里自己给它套底色、套圆。别处（面板标题行、阅读器浮层、行尾）不受影响
 */
@Composable
fun AppIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = Color.Unspecified,
    backgroundColor: Color = Color.Unspecified,
    content: @Composable () -> Unit,
) {
    val base = if (contentColor.isSpecified()) contentColor else LocalContentColor.current
    val tint = if (enabled) base else base.copy(alpha = base.alpha * DISABLED_ALPHA)
    val group = LocalBarButtonGroup.current
    if (group != null) {
        BarButtonSlot(group, onClick, modifier, enabled, tint, backgroundColor, content)
        return
    }
    val sheetGlassAction = LocalSheetGlassActionStyle.current
    if (sheetGlassAction != null && backgroundColor == Color.Unspecified) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(Dimens.barButton)
                    .clip(CircleShape)
                    .background(sheetGlassAction.actionCircleColor)
                    .border(Dimens.strokeThin, sheetGlassAction.actionCircleBorder, CircleShape),
            )
            IconButton(
                onClick = onClick,
                modifier = modifier,
                enabled = enabled,
                backgroundColor = Color.Unspecified,
                minWidth = Dimens.touchTarget,
                minHeight = Dimens.touchTarget,
            ) {
                CompositionLocalProvider(LocalContentColor provides tint, content = content)
            }
        }
        return
    }
    IconButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        backgroundColor = backgroundColor,
        minWidth = Dimens.touchTarget,
        minHeight = Dimens.touchTarget,
    ) {
        CompositionLocalProvider(LocalContentColor provides tint, content = content)
    }
}

/**
 * 顶栏返回键。
 *
 * 二十来个页面从前一字不差地重复「IconButton + ArrowBack + contentDescription 返回」，
 * 抄漏一处就少一个读屏名字。收成一个组件后，无障碍名称和 RTL 镜像只有一个地方能写错。
 * 图标用 Miuix 的 [AppIcons.Back]（HyperOS 那条细线箭头），它不会自动镜像，RTL 下这里自己翻。
 * 在顶栏里是一枚玻璃圆（见 [AppIconButton]）；面板二级页标题行（`SheetPageHeader`）里的还是光秃秃的箭头
 */
@Composable
fun BackButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    AppIconButton(onClick = onClick, modifier = modifier) {
        Icon(
            AppIcons.Back,
            contentDescription = "返回",
            modifier = if (rtl) Modifier.graphicsLayer { scaleX = -1f } else Modifier,
        )
    }
}

/**
 * 行内文字按钮（展开/收起、撤销、停止校验、书籍行尾的「加入」）：强调色文字、无底色，按下时压一层 Miuix 反馈。
 *
 * 用 Miuix [Button] 的内容槽容纳多行文字、图标和加载提示。正常和禁用时底色都透明，
 * 触控区至少 [Dimens.touchTarget]，文字放大时由内容撑高。
 *
 * @param contentColor 文字色。默认强调色；危险操作（停止、删除）传 `error`
 */
@Composable
fun AppTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = Dimens.gapM),
    contentColor: Color = LocalPopupGlass.current?.readablePrimary ?: MiuixTheme.colorScheme.primary,
    content: @Composable RowScope.() -> Unit,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        cornerRadius = AppShapes.radiusMedium,
        minWidth = Dimens.touchTarget,
        minHeight = Dimens.touchTarget,
        insideMargin = contentPadding,
        colors = ButtonDefaults.buttonColors(
            color = Color.Transparent,
            disabledColor = Color.Transparent,
            contentColor = contentColor,
            disabledContentColor = contentColor.copy(alpha = contentColor.alpha * DISABLED_ALPHA),
        ),
        content = content,
    )
}

/**
 * [AppTextButton] 的纯文字版：字是 body2 + Medium，颜色跟按钮的内容色走。绝大多数文字按钮就是这样一行字 ——
 * 从前十几处各自手写同一行 `Text(…, body2, Medium)`，书源管理页还另起了个私有帮手，改一处字重就得改十几处。
 * 字号要不一样的（欢迎页那行小字链接、简介的「展开」）仍用带 content 的那个。
 */
@Composable
fun AppTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = Dimens.gapM),
    contentColor: Color = LocalPopupGlass.current?.readablePrimary ?: MiuixTheme.colorScheme.primary,
) {
    AppTextButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        contentPadding = contentPadding,
        contentColor = contentColor,
    ) {
        Text(text, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.Medium)
    }
}

/**
 * 转圈叠在文字上，而不是替换文字 —— 按钮宽度也就不会跟着内容一起跳。
 * 加载中的按钮是禁用的，所以不需要把文字藏起来防误点。
 */
@Composable
private fun ButtonContent(text: String, loading: Boolean) {
    Box(contentAlignment = Alignment.Center) {
        // 文字始终占位，撑住按钮的宽度；加载时让位给转圈
        Text(
            text,
            style = MiuixTheme.textStyles.button,
            color = if (loading) Color.Transparent else LocalContentColor.current,
            maxLines = 1,
        )
        if (loading) {
            AppLoadingIndicator(
                color = LocalContentColor.current,
                size = Dimens.buttonSpinner,
            )
        }
    }
}

/** 图标和文字按钮禁用时保留原有不透明度的 38%。 */
private const val DISABLED_ALPHA = 0.38f

private fun Color.isSpecified(): Boolean = this != Color.Unspecified
