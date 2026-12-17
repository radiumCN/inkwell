package com.radium.inkwell.ui.settings

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.AppSurface
import com.radium.inkwell.ui.components.COVER_PALETTE
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.glassInnerCardColor
import com.radium.inkwell.ui.components.isDarkTheme
import com.radium.inkwell.ui.components.rememberCrossWindowBlurEnabled
import com.radium.inkwell.ui.components.sheetCardColor
import com.radium.inkwell.ui.components.sheetGlassBottomAlpha
import com.radium.inkwell.ui.components.sheetGlassTopAlpha
import com.radium.inkwell.ui.components.supportsGlassEffects
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 外观页的「弹层风格」选择卡：
 * - 并排两张按当前主题实时渲染的迷你场景预览卡（磨砂玻璃 vs 实色卡片），直观对比透底效果与分层；
 * - 底部提供「实时试弹」（面板 / 弹窗 / 菜单），点按直接弹出真实的 [AppBottomSheet] / [AppAlertDialog] / [AppDropdownMenu]。
 */
@Composable
internal fun PopupStyleCard(
    selected: PopupStyle,
    onSelect: (PopupStyle) -> Unit,
) {
    val scheme = MiuixTheme.colorScheme
    val supportsBlur = supportsGlassEffects()
    val systemBlurOn = if (supportsBlur) rememberCrossWindowBlurEnabled() else false
    var previewSheet by remember { mutableStateOf(false) }
    var previewDialog by remember { mutableStateOf(false) }
    var previewMenu by remember { mutableStateOf(false) }

    SettingGroup {
        Column(Modifier.padding(start = Dimens.gapM, end = Dimens.gapM, top = Dimens.gapM, bottom = Dimens.gapS)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
            ) {
                PopupStyle.entries.forEach { style ->
                    StylePreviewOption(
                        style = style,
                        selected = selected == style,
                        onClick = { onSelect(style) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            val hint = when {
                !supportsBlur -> "当前系统版本不支持实时玻璃效果，将自动使用实色卡片"
                selected.usesGlass && !systemBlurOn -> "系统已关闭窗口模糊，当前暂以实色卡片显示"
                else -> "应用于顶栏、底部面板、对话框、弹出菜单、提示胶囊与阅读菜单/设置"
            }
            Text(
                hint,
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = Dimens.gapM, start = Dimens.gapXS, end = Dimens.gapXS),
            )
        }
        HorizontalDivider(Modifier.padding(horizontal = Dimens.listHorizontal))
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Dimens.touchTarget)
                .padding(horizontal = Dimens.listHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "实时试弹",
                style = MiuixTheme.textStyles.body2,
                color = scheme.onSurfaceVariantSummary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
                PreviewTriggerChip("面板") { previewSheet = true }
                PreviewTriggerChip("弹窗") { previewDialog = true }
                Box {
                    PreviewTriggerChip("菜单") { previewMenu = true }
                    AppDropdownMenu(
                        expanded = previewMenu,
                        onDismissRequest = { previewMenu = false },
                        items = PopupStyle.entries.map { option ->
                            AppMenuItem(
                                text = option.label,
                                summary = when (option) {
                                    PopupStyle.SOFT_GLASS -> "轻透模糊、柔光与光学边光"
                                    PopupStyle.GLASS -> "半透明磨砂与边缘高光"
                                    PopupStyle.SOLID -> "不透明实色卡片"
                                },
                                selected = option == selected,
                                onClick = { onSelect(option) },
                            )
                        },
                    )
                }
            }
        }
    }

    if (previewSheet) {
        val next = PopupStyle.entries[(PopupStyle.entries.indexOf(selected) + 1) % PopupStyle.entries.size]
        AppBottomSheet(
            title = "${selected.label}预览",
            onDismissRequest = { previewSheet = false },
        ) {
            SettingGroup {
                SettingRow(
                    title = "当前风格：${selected.label}",
                    subtitle = when (selected) {
                        PopupStyle.SOFT_GLASS -> "轻透柔光底色配 Miuix 光学边缘高光，层次通透明亮"
                        PopupStyle.GLASS -> "面板透出下方页面柔和色晕，内卡提亮并带高光细边"
                        PopupStyle.SOLID -> "面板与分组卡均为清晰利落的不透明实色"
                    },
                    position = SettingGroupPosition.First,
                )
                SettingRow(
                    title = "切换为${next.label}",
                    subtitle = "关闭后再次试弹即可对比不同效果",
                    onClick = {
                        onSelect(next)
                        dismiss()
                    },
                    position = SettingGroupPosition.Last,
                )
            }
            Spacer(Modifier.height(Dimens.gapL))
        }
    }

    if (previewDialog) {
        val next = PopupStyle.entries[(PopupStyle.entries.indexOf(selected) + 1) % PopupStyle.entries.size]
        AppAlertDialog(
            title = "${selected.label}预览",
            text = when (selected) {
                PopupStyle.SOFT_GLASS -> "当前为柔光玻璃风格，顶栏、底部面板、对话框、弹出菜单、提示胶囊与阅读菜单/设置均呈现通透柔光与光学高光边。"
                PopupStyle.GLASS -> "当前为磨砂玻璃风格，顶栏、底部面板、对话框、弹出菜单、提示胶囊与阅读菜单/设置均呈现通透磨砂层次。"
                PopupStyle.SOLID -> "当前为实色卡片风格，顶栏、底部面板、对话框、弹出菜单、提示胶囊与阅读菜单/设置均以不透明实色呈现。"
            },
            confirmText = "知道了",
            dismissText = "切到${next.label}",
            closeOnConfirm = true,
            onConfirm = { previewDialog = false },
            onDismiss = {
                onSelect(next)
                previewDialog = false
            },
            onDismissRequest = { previewDialog = false },
            content = {
                val glass = LocalPopupGlass.current
                val boxColor = glass?.innerCardColor ?: MiuixTheme.colorScheme.surface
                AppSurface(
                    cornerRadius = AppShapes.radiusLarge,
                    modifier = Modifier.fillMaxWidth(),
                    color = boxColor,
                    borderColor = glass?.innerCardBorder,
                ) {
                    Column(
                        Modifier.padding(Dimens.gapM),
                        verticalArrangement = Arrangement.spacedBy(Dimens.gapXS),
                    ) {
                        Text(
                            when (selected) {
                                PopupStyle.SOFT_GLASS -> "• 轻透模糊叠加顶部柔光晕，背后色彩更通透"
                                PopupStyle.GLASS -> "• 保留背后页面柔和色晕，层次更轻盈"
                                PopupStyle.SOLID -> "• 清晰利落，高对比度无透底干扰"
                            },
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        )
                        Text(
                            when (selected) {
                                PopupStyle.SOFT_GLASS -> "• 结合 Miuix 光学折射高光边，质感更细腻"
                                PopupStyle.GLASS -> "• 静态烘焙模糊，流畅且随主题色联动"
                                PopupStyle.SOLID -> "• 零模糊计算，省电且低端机更流畅"
                            },
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceSecondary,
                        )
                    }
                }
            },
        )
    }
}

@Composable
private fun StylePreviewOption(
    style: PopupStyle,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    val tileBg = if (selected) scheme.tertiaryContainer else scheme.surface
    val borderColor = if (selected) scheme.primary else scheme.dividerLine
    val borderWidth = if (selected) Dimens.strokeThick else Dimens.strokeThin

    Column(
        modifier
            .squircleSurface(tileBg, AppShapes.radiusLarge)
            .squircleBorder(borderWidth, borderColor, AppShapes.radiusLarge)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(Dimens.gapS),
        verticalArrangement = Arrangement.spacedBy(Dimens.gapS),
    ) {
        MiniPopupScene(style = style)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                style.label,
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) scheme.onTertiaryContainer else scheme.onSurface,
                maxLines = 1,
            )
            Box(
                Modifier
                    .size(Dimens.iconSm)
                    .clip(CircleShape)
                    .then(
                        if (selected) {
                            Modifier.background(scheme.primary, CircleShape)
                        } else {
                            Modifier.border(Dimens.strokeThick, scheme.outline, CircleShape)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        AppIcons.Ok,
                        contentDescription = null,
                        modifier = Modifier.size(Dimens.gapM),
                        tint = scheme.onPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniPopupScene(style: PopupStyle) {
    val scheme = MiuixTheme.colorScheme
    val dark = isDarkTheme(scheme)
    val radius = AppShapes.radiusMedium
    val usesGlass = style.usesGlass
    val isSoft = style.isSoftGlass
    val sheetHeight = 62.dp

    Box(
        Modifier
            .fillMaxWidth()
            .height(114.dp)
            .clearAndSetSemantics { contentDescription = "${style.label}效果预览" }
            .squircleClip(radius)
            .background(scheme.surface)
            .squircleBorder(Dimens.strokeThin, scheme.dividerLine, radius),
    ) {
        // 底层：迷你书架彩封场景
        MiniBookshelfBackdrop(Modifier.fillMaxSize())

        // 浮层区域：柔光玻璃更轻透并叠顶部漫反射柔光与亮边；磨砂玻璃模糊更厚实；实色样式直接铺不透明面板底。
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(sheetHeight)
                .squircleClip(topStart = radius, topEnd = radius, bottomStart = 0.dp, bottomEnd = 0.dp),
        ) {
            if (usesGlass) {
                val blurPx = if (isSoft) 12f else 22f
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(114.dp)
                        .align(Alignment.BottomCenter)
                        .graphicsLayer {
                            if (supportsGlassEffects()) {
                                renderEffect = BlurEffect(blurPx, blurPx, TileMode.Clamp)
                            }
                        },
                ) {
                    MiniBookshelfBackdrop(Modifier.fillMaxSize())
                }
                val topAlpha = sheetGlassTopAlpha(dark, isSoft)
                val bottomAlpha = sheetGlassBottomAlpha(dark, isSoft)
                val veilTop = scheme.background.copy(alpha = topAlpha)
                val veilBottom = scheme.background.copy(alpha = bottomAlpha)
                val rim = Color.White.copy(
                    alpha = when {
                        isSoft && dark -> 0.50f
                        isSoft -> 0.98f
                        dark -> 0.34f
                        else -> 0.92f
                    },
                )
                val glow = if (isSoft) {
                    Color.White.copy(alpha = if (dark) 0.10f else 0.28f)
                } else {
                    Color.Transparent
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .drawBehind {
                            drawRect(Brush.verticalGradient(listOf(veilTop, veilBottom)))
                            if (glow.alpha > 0f) {
                                drawRect(
                                    Brush.verticalGradient(
                                        listOf(glow, Color.Transparent),
                                        endY = size.height * 0.55f,
                                    ),
                                )
                            }
                            drawRect(rim, size = size.copy(height = if (isSoft) 2.dp.toPx() else 1.5.dp.toPx()))
                        },
                )
            } else {
                Box(Modifier.fillMaxSize().background(scheme.background))
            }

            Column(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .width(20.dp)
                        .height(2.5.dp)
                        .clip(CircleShape)
                        .background(scheme.onSurface.copy(alpha = if (dark) 0.30f else 0.22f)),
                )
                val innerColor = if (usesGlass) {
                    glassInnerCardColor(scheme, scheme.background, dark, isSoft)
                } else {
                    sheetCardColor(scheme, scheme.background)
                }
                val innerBorder = if (usesGlass) {
                    Modifier.squircleBorder(
                        Dimens.strokeThin,
                        Color.White.copy(alpha = if (dark) (if (isSoft) 0.24f else 0.16f) else 0.94f),
                        AppShapes.radiusSmall,
                    )
                } else {
                    Modifier
                }
                Column(
                    Modifier
                        .fillMaxSize()
                        .squircleSurface(innerColor, AppShapes.radiusSmall)
                        .then(innerBorder)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.SpaceEvenly,
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Box(
                            Modifier
                                .weight(1f)
                                .padding(end = 10.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(scheme.onSurface.copy(alpha = 0.65f)),
                        )
                        Box(
                            Modifier
                                .width(18.dp)
                                .height(8.dp)
                                .clip(CircleShape)
                                .background(scheme.primary),
                        )
                    }
                    Box(
                        Modifier
                            .fillMaxWidth(0.55f)
                            .height(3.5.dp)
                            .clip(CircleShape)
                            .background(scheme.onSurfaceVariantSummary.copy(alpha = 0.45f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniBookshelfBackdrop(modifier: Modifier = Modifier) {
    val scheme = MiuixTheme.colorScheme
    val covers = remember(scheme.surfaceContainerHighest, scheme.secondary) {
        listOf(
            COVER_PALETTE.getOrElse(0) { scheme.surfaceContainerHighest },
            COVER_PALETTE.getOrElse(2) { scheme.secondary },
            COVER_PALETTE.getOrElse(4) { scheme.surfaceContainerHighest },
        )
    }
    val heroBg = COVER_PALETTE.getOrElse(1) { scheme.primary }
    val heroThumb = COVER_PALETTE.getOrElse(3) { scheme.secondary }

    Column(
        modifier.padding(start = 8.dp, end = 8.dp, top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(36.dp)
                .clip(AppShapes.small)
                .background(heroBg)
                .padding(horizontal = 7.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(Modifier.size(width = 16.dp, height = 22.dp).clip(AppShapes.extraSmall).background(heroThumb))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(Modifier.fillMaxWidth(0.72f).height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.78f)))
                Box(Modifier.fillMaxWidth(0.46f).height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.45f)))
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            covers.forEach { coverColor ->
                Box(
                    Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clip(AppShapes.extraSmall)
                        .background(coverColor),
                )
            }
        }
    }
}

@Composable
private fun PreviewTriggerChip(label: String, onClick: () -> Unit) {
    val scheme = MiuixTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    // 外层保底 48dp 触控区，按压压暗只画在 32dp 胶囊内（同 ChipRow）。
    Box(
        Modifier
            .heightIn(min = Dimens.touchTarget)
            .widthIn(min = Dimens.touchTarget)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .heightIn(min = Dimens.chipHeight)
                .clip(CircleShape)
                .background(scheme.tertiaryContainer, CircleShape)
                .indication(interactionSource, LocalIndication.current)
                .padding(horizontal = Dimens.gapM),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                label,
                style = MiuixTheme.textStyles.footnote1,
                fontWeight = FontWeight.SemiBold,
                color = scheme.onTertiaryContainer,
            )
        }
    }
}
