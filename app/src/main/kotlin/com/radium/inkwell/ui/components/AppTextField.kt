package com.radium.inkwell.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.SearchClearButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * [SearchField] 和 [CompactTextArea] 使用 Foundation 的 [BasicTextField] 定制布局，
 * 与 Miuix [TextField] 共用主题配色。用同一个 interactionSource 跟踪输入焦点，控制描边。
 */
private class FieldStyle(
    val container: Color,
    val cursor: Color,
    val content: Color,
    val placeholder: Color,
    val focusedBorder: Color?,
    val idleBorder: Color?,
)

@Composable
private fun rememberFieldStyle(
    interactionSource: MutableInteractionSource,
    container: Color = Color.Unspecified,
    placeholder: Color = MiuixTheme.colorScheme.onSecondaryContainer,
    content: Color = MiuixTheme.colorScheme.onSurface,
    isError: Boolean = false,
): FieldStyle {
    val scheme = MiuixTheme.colorScheme
    val glass = LocalPopupGlass.current
    val focused by interactionSource.collectIsFocusedAsState()
    val effectiveContainer = if (container != Color.Unspecified) {
        container
    } else if (glass != null) {
        scheme.secondaryContainer.copy(alpha = if (glass.dark) 0.72f else 0.78f)
    } else {
        scheme.secondaryContainer
    }
    return FieldStyle(
        container = effectiveContainer,
        cursor = scheme.primary,
        content = content,
        placeholder = placeholder,
        focusedBorder = when {
            isError -> scheme.error
            focused -> scheme.primary
            else -> null
        },
        idleBorder = glass?.pillButtonBorder,
    )
}

/**
 * squircle 底 + 聚焦/报错描边。描边宽度对齐 Miuix `TextFieldDefaults.BorderWidth`（2dp）并带平滑过渡，
 * 使用 [squircleOverlayBorder] 画在内容上方，避免被底色盖住。
 */
@Composable
private fun Modifier.fieldChrome(style: FieldStyle, radius: Dp): Modifier {
    val motion = AppTheme.motionScheme
    val active = style.focusedBorder != null
    val activeWidth by animateDpAsState(
        targetValue = if (active) Dimens.strokeThick else 0.dp,
        animationSpec = if (active) motion.defaultEffectsSpec() else motion.fastEffectsSpec(),
        label = "fieldBorderWidth",
    )
    val base = squircleBackground(style.container, radius)
    val withIdle = if (style.idleBorder != null && !active) {
        base.squircleOverlayBorder(Dimens.strokeThin, style.idleBorder, radius)
    } else {
        base
    }
    val borderColor = style.focusedBorder ?: return withIdle
    return withIdle.squircleOverlayBorder(activeWidth, borderColor, radius)
}

/**
 * 紧凑搜索框：默认 40dp 高、body2 字号。顶栏/工具条等空间敏感处用它。
 *
 * 底色取 `surfaceContainerHigh`（Miuix 搜索栏读的那一档）：它坐在**页面**上，不是坐在卡片上 ——
 * 用输入框那档 `secondaryContainer` 的话，深色主题下和页面底几乎同色。两头是半高圆角的胶囊，HyperOS 的搜索栏就是这个形。
 *
 * Miuix InputField 最小高 45dp，键盘操作固定为搜索。这里保留 40dp 下限，随系统字号长高。
 * 全文搜索使用搜索键，实时筛选使用完成键。
 */
@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    onSearch: (() -> Unit)? = null,
    /**
     * 框的底色。默认「页面上的搜索栏」那一档；搜索框若坐在别的底上（阅读目录面板 —— 浅纸上浮层恰好也是
     * surfaceContainerHigh，框会整个隐身），传它所在那层的上一档，比如卡片色
     */
    containerColor: Color = Color.Unspecified,
) {
    val scheme = MiuixTheme.colorScheme
    val glass = LocalPopupGlass.current
    val resolvedContainer = when {
        containerColor != Color.Unspecified -> containerColor
        glass != null -> scheme.surfaceContainerHigh.copy(alpha = if (glass.dark) 0.72f else 0.78f)
        else -> scheme.surfaceContainerHigh
    }
    val interactionSource = remember { MutableInteractionSource() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    // 阅读弹层的搜索框坐在内卡上，自定义纸色的卡片与外层可能需要相反的字色。
    val floor = resolvedContainer.compositeOver(glass?.hardestFloor ?: scheme.background)
    val style = rememberFieldStyle(
        interactionSource,
        container = resolvedContainer,
        placeholder = AppThemes.readableOn(scheme.onSurfaceContainerHigh.compositeOver(floor), floor),
        content = AppThemes.readableOn(scheme.onSurface.compositeOver(floor), floor),
    )
    val textStyle = MiuixTheme.textStyles.body2.copy(color = style.content)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = textStyle,
        cursorBrush = SolidColor(style.cursor),
        interactionSource = interactionSource,
        keyboardOptions = KeyboardOptions(
            imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onSearch = { onSearch?.invoke() },
            onDone = {
                keyboard?.hide()
                focusManager.clearFocus()
            },
        ),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.searchFieldHeight)
            .fieldChrome(style, Dimens.searchFieldHeight / 2),
        decorationBox = { innerTextField ->
            Row(
                Modifier.padding(start = Dimens.gapM, end = Dimens.gapXS),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    AppIcons.Search,
                    contentDescription = null,
                    Modifier.size(Dimens.iconSm),
                    tint = style.placeholder,
                )
                // 上下留一点：字号大到撑高整个框时，文字别贴着边
                Box(Modifier.weight(1f).padding(horizontal = Dimens.gapS, vertical = Dimens.gapXS)) {
                    if (value.isEmpty()) {
                        Text(
                            placeholder,
                            style = textStyle,
                            color = style.placeholder,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    innerTextField()
                }
                if (value.isNotEmpty()) {
                    SearchClearButton(
                        onClick = { onValueChange("") },
                        contentDescription = "清空",
                        // 在 40dp 的行内居中放置 48dp 点击区，输入首字时搜索栏高度不变。
                        modifier = Modifier.height(Dimens.searchFieldHeight).requiredSize(Dimens.touchTarget),
                    )
                }
            }
        },
    )
}

/**
 * 紧凑单行输入框：默认 40dp 高、body2 字号，对话框/表单行内使用（坐在卡片或弹窗上，底色取输入框那档）。
 * 高度同 [SearchField] 是下限，大字号下随字号长高。
 *
 * @param label 框里左边的一个小标签（选字替换的「原文」「换成」）：两个框摞在一起时分清谁是谁，又不另占一行。
 *   几个框挨着用时标签取一样的字数 —— 中文字等宽，输入起点就天然对齐，不必给标签定宽（定宽的话大字号下会被切）
 * @param onDone 给了就是键盘右下角「完成」的动作（弹窗里等于点主按钮）；不给时「完成」只收键盘
 */
@Composable
fun CompactTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    onDone: (() -> Unit)? = null,
    readOnly: Boolean = false,
    enabled: Boolean = true,
    isError: Boolean = false,
    keyboardOptions: KeyboardOptions? = null,
) {
    val scheme = MiuixTheme.colorScheme
    val glass = LocalPopupGlass.current
    val textStyle = MiuixTheme.textStyles.body2.copy(color = scheme.onSurface)
    val cornerRadius = TextFieldDefaults.CornerRadius
    val fieldBg = if (glass != null) {
        scheme.secondaryContainer.copy(alpha = if (glass.dark) 0.72f else 0.78f)
    } else {
        scheme.secondaryContainer
    }
    val colors = TextFieldDefaults.textFieldColors(
        backgroundColor = fieldBg,
        borderColor = if (isError) scheme.error else scheme.primary,
    )
    val resolvedKeyboardOptions = when {
        keyboardOptions != null && onDone != null && keyboardOptions.imeAction == ImeAction.Unspecified ->
            keyboardOptions.copy(imeAction = ImeAction.Done)
        keyboardOptions != null -> keyboardOptions
        onDone != null -> KeyboardOptions(imeAction = ImeAction.Done)
        else -> KeyboardOptions.Default
    }
    val borderOverlay = when {
        isError -> Modifier.squircleOverlayBorder(Dimens.strokeThick, scheme.error, cornerRadius)
        glass != null -> Modifier.squircleOverlayBorder(Dimens.strokeThin, glass.pillButtonBorder, cornerRadius)
        else -> Modifier
    }
    Box(modifier.fillMaxWidth()) {
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = Dimens.compactFieldHeight)
                .then(borderOverlay)
                // 写入 semantics.text 会让空框在 Android 读屏树中变成静态 TextView。
                .semantics { if (value.isEmpty() && placeholder.isNotBlank()) contentDescription = placeholder },
            colors = colors,
            insideMargin = DpSize(Dimens.gapM, Dimens.gapXS),
            cornerRadius = cornerRadius,
            singleLine = true,
            enabled = enabled,
            readOnly = readOnly,
            textStyle = textStyle,
            keyboardOptions = resolvedKeyboardOptions,
            keyboardActions = if (onDone != null) KeyboardActions(onDone = { onDone() }) else KeyboardActions.Default,
            leadingIcon = if (label == null) null else {
                {
                    Text(
                        label,
                        style = textStyle,
                        color = scheme.onSecondaryContainer,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = Dimens.gapM),
                    )
                }
            },
        )
        // 库内 label 固定为 17sp 且会换行。提示单独排一行，尺寸和读屏焦点都交给输入框。
        if (value.isEmpty()) {
            Row(
                Modifier.matchParentSize().clearAndSetSemantics { }.padding(horizontal = Dimens.gapM),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (label != null) {
                    // 按标签实际字宽让位，字号变化时仍与输入起点对齐。
                    Text(
                        label,
                        style = textStyle,
                        color = Color.Transparent,
                        maxLines = 1,
                        modifier = Modifier.padding(end = Dimens.gapM),
                    )
                }
                Text(
                    placeholder,
                    style = textStyle,
                    color = scheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = Dimens.strokeThick), // 留出光标
                )
            }
        }
    }
}

/**
 * 多行紧凑输入：与 [CompactTextField] 同一套底色，高度取 [Dimens.textAreaMinHeight]。
 *
 * Miuix [TextField] 会把整行放在框的垂直中心。这里让提示和首行文字都靠上，支持限制可见行数。
 * 圆角走 [AppShapes.radiusLarge]（与卡片同档），不用胶囊：160dp 高的框按半高收圆角会变成两头大圆。
 */
@Composable
fun CompactTextArea(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    supportingText: String? = null,
    readOnly: Boolean = false,
    minHeight: Dp = Dimens.textAreaMinHeight,
    maxLines: Int = Int.MAX_VALUE,
    onFocusChange: ((Boolean) -> Unit)? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val style = rememberFieldStyle(interactionSource, isError = isError)
    val textStyle = MiuixTheme.textStyles.body2.copy(color = style.content)
    Column(modifier.fillMaxWidth()) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = false,
            maxLines = maxLines,
            readOnly = readOnly,
            textStyle = textStyle,
            cursorBrush = SolidColor(style.cursor),
            interactionSource = interactionSource,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = minHeight)
                .then(if (onFocusChange == null) Modifier else Modifier.onFocusChanged { onFocusChange(it.isFocused) })
                .fieldChrome(style, AppShapes.radiusLarge),
            decorationBox = { innerTextField ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = minHeight)
                        .padding(Dimens.gapM),
                    contentAlignment = Alignment.TopStart,
                ) {
                    if (value.isEmpty()) {
                        Text(placeholder, style = textStyle, color = style.placeholder)
                    }
                    innerTextField()
                }
            },
        )
        if (supportingText != null) {
            FieldSupportingText(supportingText, isError)
        }
    }
}

/**
 * 整页表单里带 label 的输入（WebDAV 地址/账号/密码、净化规则的名称/规则）：Miuix [TextField]。
 *
 * Miuix 的 label 是**浮动**的，空着时显示为框里的灰字，有内容后缩到框的上沿。
 * 它没有单独的 placeholder 槽：传了 [placeholder] 时 label 退到框外上方做标题、placeholder 进框当灰字提示
 * （例子写在 placeholder 里更有用，「https://dav.jianguoyun.com/dav/」比一行「地址」好懂）。
 *
 * 也没有 isError：报错时自己描一圈 error 色（Miuix 的描边只在聚焦时画，光换它的 borderColor 的话，
 * 焦点一离开红框就没了），[supportingText] 跟在框外。
 * 对话框 / 表单行里空间紧的仍用 [CompactTextField]。
 */
@Composable
fun AppFormField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    enabled: Boolean = true,
    isError: Boolean = false,
    supportingText: String? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: @Composable (() -> Unit)? = null,
) {
    val scheme = MiuixTheme.colorScheme
    val glass = LocalPopupGlass.current
    val fieldBg = if (glass != null) {
        scheme.secondaryContainer.copy(alpha = if (glass.dark) 0.72f else 0.78f)
    } else {
        scheme.secondaryContainer
    }
    val colors = TextFieldDefaults.textFieldColors(
        backgroundColor = fieldBg,
        borderColor = if (isError) scheme.error else scheme.primary,
    )
    Column(modifier.fillMaxWidth()) {
        if (placeholder != null) {
            Text(
                label,
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(start = Dimens.gapM, bottom = Dimens.gapXS),
            )
        }
        TextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                // 线宽对齐 Miuix 聚焦描边（2dp），用 squircleOverlayBorder 绘在内容上层确保失焦时仍可见。
                .then(
                    when {
                        isError -> Modifier.squircleOverlayBorder(Dimens.strokeThick, scheme.error, TextFieldDefaults.CornerRadius)
                        glass != null -> Modifier.squircleOverlayBorder(Dimens.strokeThin, glass.pillButtonBorder, TextFieldDefaults.CornerRadius)
                        else -> Modifier
                    },
                ),
            colors = colors,
            label = placeholder ?: label,
            // 有 placeholder 时它只是框内提示，一输入就该消失，不该浮到上沿
            useLabelAsPlaceholder = placeholder != null,
            enabled = enabled,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            trailingIcon = trailingIcon,
        )
        if (supportingText != null) {
            FieldSupportingText(supportingText, isError)
        }
    }
}

/** 字数、报错之类跟在框外，避免和正文抢框内最后一行 */
@Composable
private fun FieldSupportingText(text: String, isError: Boolean) {
    val scheme = MiuixTheme.colorScheme
    Text(
        text,
        style = MiuixTheme.textStyles.footnote1,
        color = if (isError) scheme.error else scheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(start = Dimens.gapM, top = Dimens.gapXS),
    )
}
