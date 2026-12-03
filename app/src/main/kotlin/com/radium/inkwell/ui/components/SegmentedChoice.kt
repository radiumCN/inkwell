package com.radium.inkwell.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 几档里选一档的分段控件：行距「紧凑 / 标准 / 宽松」、翻页方式这类选项**固定且不多**（2~5 档）的单选。
 *
 * 常规样式用槽和实色选中块。阅读与外观设置用紧凑样式，只给选中的文字加淡强调底。
 *
 * Miuix 的 `TabRowWithContour` 长得像，但它按内容定宽、放不下就横滚，档位不会均分整行；这里每段 weight(1f)。
 * 选项多、会变（字体列表、方案列表、自动翻页的七档间隔）仍用 [ChipRow]：它能横滚，这里不能。
 *
 * 紧凑样式收小选中块，整段仍保留 [Dimens.touchTarget] 的触控高度。
 * 每一段都是单选按钮语义（[Role.RadioButton]）+ 整排 selectableGroup：读屏念「行距，标准，已选中，2/3」。
 * [selectedIndex] 为 -1（当前值不在档位里，比如同步来的自定义值）时一段都不亮。
 */
@Composable
fun SegmentedChoice(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val scheme = MiuixTheme.colorScheme
    val indication = LocalIndication.current
    val spec = AppTheme.motionScheme.defaultEffectsSpec<Color>()
    val chrome = if (compact) {
        Modifier.horizontalScroll(rememberScrollState())
            .widthIn(min = Dimens.touchTarget * options.size)
            .heightIn(min = Dimens.touchTarget)
    } else {
        Modifier.height(Dimens.touchTarget)
            .squircleBackground(scheme.surfaceContainerHighest, AppShapes.radiusMedium)
            .padding(Dimens.gapXS)
    }
    val selectedBackground = if (compact) scheme.tertiaryContainer else scheme.primary
    val selectedContent = if (compact) scheme.onTertiaryContainer else scheme.onPrimary
    val unselectedContent = if (compact) scheme.onSurfaceVariantSummary else scheme.onSurfaceContainerHighest
    Row(
        modifier
            .fillMaxWidth()
            .then(chrome)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        options.forEachIndexed { i, label ->
            val selected = i == selectedIndex
            val pressSource = remember { MutableInteractionSource() }
            val container by animateColorAsState(
                if (selected) selectedBackground else Color.Transparent,
                spec,
                label = "segmentContainer",
            )
            val content by animateColorAsState(
                if (selected) selectedContent else unselectedContent,
                spec,
                label = "segmentContent",
            )
            Box(
                Modifier
                    .weight(1f)
                    .then(
                        if (compact) Modifier.heightIn(min = Dimens.touchTarget) else Modifier
                            .fillMaxHeight().squircleSurface(container, AppShapes.radiusSmall),
                    )
                    .selectable(
                        selected = selected,
                        interactionSource = pressSource,
                        indication = if (compact) null else indication,
                        enabled = enabled,
                        onClick = { onSelect(i) },
                        role = Role.RadioButton,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                val selection = if (compact) Modifier.heightIn(min = Dimens.compactChoiceHeight)
                    .squircleSurface(container, AppShapes.radiusSmall)
                    // 触控区覆盖整段，按压底只沿文字下的小圆角选中块绘制。
                    .indication(pressSource, indication) else Modifier
                Box(selection, contentAlignment = Alignment.Center) {
                    Text(
                        label,
                        style = MiuixTheme.textStyles.body2,
                        color = content,
                        fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        maxLines = if (compact) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = if (compact) Dimens.gapS else Dimens.gapXS),
                    )
                }
            }
        }
    }
}
