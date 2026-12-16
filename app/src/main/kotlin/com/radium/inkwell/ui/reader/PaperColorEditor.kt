package com.radium.inkwell.ui.reader

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppSurface
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.CompactTextField
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalDialogConfirm
import com.radium.inkwell.ui.components.SegmentedChoice
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppThemes
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun PaperColorEditor(theme: ReaderTheme, onChange: (ReaderTheme) -> Unit) {
    var editing by remember(theme.id) { mutableStateOf(false) }
    AppTextButton("调整配色", onClick = { editing = true })
    if (editing) {
        PaperColorDialog(
            theme = theme,
            onDismiss = { editing = false },
            onApply = { background, text ->
                editing = false
                if (background != theme.background || text != theme.textColor) {
                    onChange(theme.basePaperPreset?.withPaperColors(background, text) ?: ReaderTheme.custom(background, text))
                }
            },
        )
    }
}

private enum class PaperColorTarget(val label: String) {
    Background("背景色"),
    Text("文字颜色"),
}

internal class PaperColorDraft(initial: Long) {
    var input by mutableStateOf(paperColorHex(initial))
        private set
    val palette = mutableStateOf(PaperPaletteColor.from(initial))
    val color: Long? get() = parsePaperColor(input)

    fun updateInput(value: String) {
        input = value
        color?.let { palette.value = PaperPaletteColor.from(it, palette.value.hue) }
    }

    fun pick(value: PaperPaletteColor) {
        palette.value = value
        input = paperColorHex(value.argb())
    }
}

@Composable
private fun PaperColorDialog(
    theme: ReaderTheme,
    onDismiss: () -> Unit,
    onApply: (background: Long, text: Long) -> Unit,
) {
    val backgroundDraft = remember { PaperColorDraft(theme.background) }
    val textDraft = remember { PaperColorDraft(theme.textColor) }
    var target by remember { mutableStateOf(PaperColorTarget.Background) }
    var paletteSelected by remember { mutableStateOf(true) }
    val draft = if (target == PaperColorTarget.Background) backgroundDraft else textDraft
    val backgroundColor = backgroundDraft.color
    val textColor = textDraft.color
    val background = backgroundColor ?: backgroundDraft.palette.value.argb()
    val text = textColor ?: textDraft.palette.value.argb()
    val ratio = ReaderTheme.contrastRatio(background, text)
    val invalidTarget = when {
        draft.color == null -> target
        backgroundColor == null -> PaperColorTarget.Background
        textColor == null -> PaperColorTarget.Text
        else -> null
    }
    val contrast = paperTextContrast(ratio)
    val canApply = invalidTarget == null && contrast != PaperTextContrast.Unreadable
    val choices = if (target == PaperColorTarget.Background) backgroundColorChoices else textColorChoices

    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = "阅读配色",
        confirmText = "应用",
        confirmEnabled = canApply,
        bodyMaxHeight = Dimens.sheetListMaxHeight,
        closeOnConfirm = true,
        onConfirm = {
            if (canApply) onApply(background, text)
        },
    ) {
        SegmentedChoice(
            options = PaperColorTarget.entries.map { it.label },
            selectedIndex = target.ordinal,
            onSelect = { target = PaperColorTarget.entries[it] },
        )
        ColorPickerControls(draft, choices, paletteSelected, onToggle = { paletteSelected = !paletteSelected })
        AppSurface(
            cornerRadius = AppShapes.radiusMedium,
            modifier = Modifier.fillMaxWidth(),
            color = Color(background),
            contentColor = Color(text),
            borderColor = MiuixTheme.colorScheme.dividerLine,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(Dimens.gapM),
                horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "阅读预览",
                    modifier = Modifier.weight(1f),
                    style = MiuixTheme.textStyles.body1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // 调色和输入时共用一行反馈，提示变化不影响弹窗高度。
                Text(
                    when {
                        invalidTarget != null -> "${invalidTarget.label}需 6 位色号"
                        contrast == PaperTextContrast.Unreadable -> "文字对比度须达 4.5:1"
                        contrast == PaperTextContrast.Low -> "文字对比度较低"
                        else -> "对比度 %.1f:1".format(ratio)
                    },
                    color = if (invalidTarget != null || contrast != PaperTextContrast.Good) AppThemes.readableOn(MiuixTheme.colorScheme.error, Color(background))
                        else Color(text),
                    style = MiuixTheme.textStyles.footnote1,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun ColorPickerControls(
    draft: PaperColorDraft,
    choices: List<List<Pair<String, Long>>>,
    paletteSelected: Boolean,
    onToggle: () -> Unit,
) {
    if (paletteSelected) {
        PaperPalette(draft.palette, onPick = draft::pick)
    } else {
        PaperQuickColors(choices, draft.color) { draft.updateInput(paperColorHex(it)) }
    }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompactTextField(
            value = draft.input,
            onValueChange = draft::updateInput,
            modifier = Modifier.weight(1f),
            label = "色号",
            placeholder = "#RRGGBB",
            onDone = LocalDialogConfirm.current,
            isError = draft.color == null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
        )
        AppTextButton(
            if (paletteSelected) "快捷色" else "调色盘",
            onClick = onToggle,
        )
    }
}

@Composable
private fun PaperQuickColors(choices: List<List<Pair<String, Long>>>, color: Long?, onPick: (Long) -> Unit) {
    val indication = LocalIndication.current
    Column(
        Modifier.fillMaxWidth().selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(Dimens.gapS),
    ) {
        for (row in choices) {
            Row(Modifier.fillMaxWidth()) {
                for ((name, argb) in row) {
                    val fill = Color(argb)
                    val selected = color == argb
                    val pressSource = remember { MutableInteractionSource() }
                    Column(
                        Modifier.weight(1f).selectable(
                            selected = selected,
                            interactionSource = pressSource,
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { onPick(argb) },
                        ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Dimens.gapXS),
                    ) {
                        Box(
                            Modifier.size(Dimens.swatch)
                                .clip(CircleShape)
                                .background(fill, CircleShape)
                                .indication(pressSource, indication)
                                .border(
                                    if (selected) Dimens.strokeThick else Dimens.strokeThin,
                                    if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.dividerLine,
                                    CircleShape,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (selected) Icon(
                                AppIcons.Ok, null,
                                Modifier.size(Dimens.iconSm),
                                tint = AppThemes.readableOn(Color.Black, fill),
                            )
                        }
                        Text(name, style = MiuixTheme.textStyles.footnote2)
                    }
                }
            }
        }
    }
}

internal enum class PaperTextContrast { Unreadable, Low, Good }

internal fun paperTextContrast(ratio: Double): PaperTextContrast = when {
    ratio < ReaderTheme.MIN_SMALL_TEXT_CONTRAST -> PaperTextContrast.Unreadable
    ratio < 7.0 -> PaperTextContrast.Low
    else -> PaperTextContrast.Good
}

internal fun parsePaperColor(input: String): Long? {
    val hex = input.trim().removePrefix("#")
    if (hex.length != 6 || hex.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) return null
    return 0xFF000000L or hex.toLong(16)
}

internal fun paperColorHex(argb: Long): String =
    "#" + (argb and 0xFFFFFFL).toString(16).padStart(6, '0').uppercase()

private val backgroundColorChoices = listOf(
    listOf("净白" to ReaderTheme.WHITE.background, "暖纸" to ReaderTheme.PAPER.background,
        "青竹" to ReaderTheme.GREEN.background, "灰岩" to ReaderTheme.STONE.background),
    listOf("牛皮" to ReaderTheme.KRAFT.background, "深灰" to ReaderTheme.CHARCOAL.background,
        "墨蓝" to ReaderTheme.INKBLUE.background, "夜色" to ReaderTheme.NIGHT.background),
)

private val textColorChoices = listOf(
    listOf("墨黑" to 0xFF212121L, "暖棕" to 0xFF3A3226L, "深蓝" to 0xFF243D58L, "深绿" to 0xFF2E4033L),
    listOf("纯白" to 0xFFFFFFFFL, "暖白" to 0xFFF5EFDDL, "浅灰" to 0xFFC4C4C4L, "浅蓝" to 0xFFBDD5EFL),
)
