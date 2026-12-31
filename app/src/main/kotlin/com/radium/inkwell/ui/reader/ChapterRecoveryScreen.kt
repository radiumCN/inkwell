package com.radium.inkwell.ui.reader

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.data.repo.AutoSourceSwitcher
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SecondaryButton
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 目标章节尚未出页时也能看清失败位置。跟随 ReaderThemeScope 的纸色和强调色。 */
@Composable
internal fun ChapterRecoveryScreen(
    title: String,
    failure: ChapterFailure,
    overlay: ReaderOverlayUi,
    onStop: () -> Unit,
    onRetry: () -> Unit,
    onChoose: () -> Unit,
    onExit: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val deadline = overlay.autoChangeDeadline
    val committing = overlay.changingSource
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.union(readerMenuTopInsets())),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Dimens.screenPadding, vertical = Dimens.gapS),
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapL),
        ) {
            Text(
                title, modifier = Modifier.weight(1f), color = colors.onSurfaceVariantSummary,
                style = styles.footnote1, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (failure.title.isNotBlank()) {
                Text(
                    failure.title, modifier = Modifier.weight(1f), color = colors.onSurfaceVariantSummary,
                    style = styles.footnote1, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                )
            }
        }
        Column(
            Modifier.weight(1f).widthIn(max = Dimens.contentMaxWidth).fillMaxWidth()
                .verticalScroll(rememberScrollState()).padding(Dimens.gapXL),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            when {
                committing -> AppLoadingIndicator(color = colors.primary)
                deadline != null -> SourceCountdown(deadline)
                else -> Icon(AppIcons.Report, null, Modifier.size(Dimens.iconXL), tint = colors.primary)
            }
            val heading = when {
                committing -> "正在切换来源"
                deadline != null -> "正在自动换源"
                else -> "章节加载失败"
            }
            Text(
                heading, Modifier.padding(top = Dimens.gapL), style = styles.title3,
                fontWeight = FontWeight.Medium, color = colors.onSurface, textAlign = TextAlign.Center,
            )
            Text(
                failure.reason, Modifier.padding(top = Dimens.gapS), style = styles.body2,
                color = colors.onSurfaceVariantSummary, textAlign = TextAlign.Center,
            )
            val status = when {
                committing -> null
                deadline != null -> "已尝试 ${overlay.autoChangeDone} 个来源"
                else -> failure.status
            }
            if (status != null) {
                Text(
                    status, Modifier.padding(top = Dimens.gapXS), style = styles.body2,
                    color = colors.onSurfaceVariantSummary, textAlign = TextAlign.Center,
                )
            }
            if (!committing) {
                Spacer(Modifier.height(Dimens.gapXL))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Dimens.gapM, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(Dimens.gapS),
                ) {
                    val label = when {
                        deadline != null -> "停止搜索"
                        failure.action == ChapterAction.SHOW_IMAGES -> "开启图片"
                        failure.action == ChapterAction.SHOW_ORIGINAL -> "查看原文"
                        else -> "重试本章"
                    }
                    val actionSize = Modifier.widthIn(min = Dimens.readerRecoveryButtonMinWidth)
                        .heightIn(min = Dimens.touchTarget)
                    SecondaryButton(
                        text = label, onClick = if (deadline != null) onStop else onRetry,
                        modifier = actionSize,
                    )
                    PrimaryButton("手动换源", onClick = onChoose, modifier = actionSize)
                }
                Spacer(Modifier.height(Dimens.gapS))
                AppTextButton("退出阅读", onClick = onExit)
            }
        }
    }
}

/** 圆环表示本轮剩余时间，不按用户启用的几千个来源计算百分比。只让这里每秒重组。 */
@Composable
private fun SourceCountdown(deadline: Long) {
    fun remaining() = (deadline - SystemClock.uptimeMillis()).coerceAtLeast(0L)
    val millis by produceState(remaining(), deadline) {
        while (true) {
            val left = remaining()
            value = left
            if (left == 0L) break
            delay((left - 1L) % 1000L + 1L)
        }
    }
    val seconds = (millis + 999L) / 1000L
    val size = Dimens.dialogHeroIcon
    val color = MiuixTheme.colorScheme.primary
    Box(
        Modifier.defaultMinSize(size, size).clearAndSetSemantics { contentDescription = "搜索剩余 $seconds 秒" },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.matchParentSize()) {
            val width = Dimens.progressMeter.toPx()
            val diameter = this.size.minDimension - width
            val bounds = Size(diameter, diameter)
            val corner = center - Offset(diameter / 2, diameter / 2)
            drawCircle(color.copy(alpha = 0.16f), radius = diameter / 2, style = Stroke(width))
            drawArc(
                color, -90f, 360f * millis / AutoSourceSwitcher.PROBE_TIMEOUT_MS, false,
                topLeft = corner, size = bounds, style = Stroke(width, cap = StrokeCap.Round),
            )
        }
        Text(
            "${seconds}秒", Modifier.padding(Dimens.gapM), style = MiuixTheme.textStyles.body1,
            fontWeight = FontWeight.Medium, color = color,
        )
    }
}
