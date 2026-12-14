package com.radium.inkwell.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.radium.inkwell.reader.api.DialogueHighlightStyle
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.render.dialogueWavePreview
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppSurface
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.SegmentedChoice
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.toArgbLong
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun DialogueColorSetting(settings: ReaderSettings, onApply: (Int?) -> Unit) {
    val theme = settings.theme
    val custom = settings.dialogueHighlightColor
    val ink = remember(theme, custom) { dialogueInk(theme, custom) }
    var editing by remember { mutableStateOf(false) }
    SettingRow(
        title = "对白颜色",
        position = SettingGroupPosition.Last,
        onClick = { editing = true },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
                Spacer(
                    Modifier.size(Dimens.iconSm)
                        .background(ink, CircleShape)
                        .border(Dimens.strokeThin, MiuixTheme.colorScheme.dividerLine, CircleShape),
                )
                Text(
                    if (custom == null) "自动" else "自定义",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        },
    )
    if (!editing || !settings.dialogueHighlight) return
    val draft = remember { PaperColorDraft((custom?.let { Color(it) } ?: ink).toArgbLong()) }
    var automatic by remember { mutableStateOf(custom == null) }
    var palette by remember { mutableStateOf(false) }
    val input = draft.color?.toInt()
    val preview = if (automatic) null else input ?: draft.palette.value.argb().toInt()
    val actual = remember(theme, preview) { dialogueInk(theme, preview) }
    val invalid = !automatic && input == null
    val similar = settings.dialogueHighlightStyle != DialogueHighlightStyle.WAVE && similarDialogueInk(actual, theme)
    AppAlertDialog(
        title = "对白颜色",
        onDismissRequest = { editing = false },
        confirmText = "应用",
        confirmEnabled = !invalid,
        bodyMaxHeight = Dimens.sheetListMaxHeight,
        closeOnConfirm = true,
        onConfirm = {
            editing = false
            if (!invalid && preview != custom) onApply(preview)
        },
    ) {
        SegmentedChoice(
            options = listOf("自动", "自定义"),
            selectedIndex = if (automatic) 0 else 1,
            onSelect = { automatic = it == 0 },
        )
        DialoguePreview(theme, settings.dialogueHighlightStyle, actual)
        Text(
            when {
                invalid -> "请输入 6 位十六进制色号"
                similar -> "与正文颜色接近，建议换色或使用叠加样式"
                automatic -> "根据纸张和正文颜色自动选色"
                preview != null && actual != Color(preview) -> "已适应当前纸色，实际显示 ${paperColorHex(actual.toArgbLong())}"
                else -> "换纸时会按需调整明暗，保留所选色号"
            },
            style = MiuixTheme.textStyles.footnote1,
            color = if (invalid) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
        if (!automatic) {
            ColorPickerControls(draft, dialogueColors, palette, onToggle = { palette = !palette })
        }
    }
}

@Composable
private fun DialoguePreview(theme: ReaderTheme, style: DialogueHighlightStyle, ink: Color) {
    val textStyle = MiuixTheme.textStyles.body1
    val body = Color(theme.textColor)
    AppSurface(
        cornerRadius = AppShapes.radiusMedium,
        modifier = Modifier.fillMaxWidth(),
        color = Color(theme.background),
        contentColor = body,
        borderColor = MiuixTheme.colorScheme.dividerLine,
    ) {
        FlowRow(Modifier.fillMaxWidth().padding(Dimens.gapM)) {
            Text("她笑着说，", style = textStyle, color = body)
            Text(
                "“明天见。”",
                modifier = if (style == DialogueHighlightStyle.COLOR) Modifier
                    else Modifier.dialogueWavePreview(textStyle.fontSize, ink),
                style = textStyle,
                color = if (style == DialogueHighlightStyle.WAVE) body else ink,
                maxLines = 1,
            )
        }
    }
}

private val dialogueColors = listOf(
    listOf("蓝色" to 0xFF0055EFL, "紫色" to 0xFF843BDEL, "玫红" to 0xFFD32376L, "红色" to 0xFFDA332AL),
    listOf("橙色" to 0xFFF07716L, "金色" to 0xFFFFC04AL, "绿色" to 0xFF008456L, "青色" to 0xFF009DAFL),
)
