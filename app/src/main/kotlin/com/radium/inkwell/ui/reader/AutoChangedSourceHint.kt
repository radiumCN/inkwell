package com.radium.inkwell.ui.reader

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.VerticalDivider
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 自动换源之后浮在纸面底部的提示胶囊：换源图标 +「已换到书源「xx」」｜ 撤销。须在 [ReaderThemeScope] 里用。
 *
 * 从前是顶部一块实色的 12dp 圆角条，三处不对：阅读页里浮起来的东西（选字药丸、菜单栏）都是玻璃，只有它是贴上去的色块；
 * 离屏幕顶边只留 4dp、不让挖孔，摄像头正落在条子中间，还压住页眉和章首的大标题 —— 自动换源多半就停在章首
 * （读不出来的正是这一章）；说明字 13sp，「撤销」「知道了」两颗按钮 14sp 加粗，比消息本身还抢眼。
 *
 * 现在和 App 里的提示胶囊（AppSnackbar）、发现页的书源胶囊同一个样子：随文案收窄的玻璃胶囊（和选字药丸同一种玻璃，
 * 不投影），调用方把它放在页脚那行上面 —— 页码、进度、时间照样露着，「撤销」在拇指区。
 * 只留「撤销」一个动作：「知道了」和到点自己收起是一回事，去掉后强调色只剩真正要紧的那一个。
 *
 * 书源名太长时只截书源名（「」里面截），后引号和「撤销」始终露全。
 */
@Composable
internal fun AutoChangedSourceHint(
    sourceName: String,
    onUndo: () -> Unit,
    /** 录着翻页区的图层（见 ReaderScreen）；null 时退回实色底 */
    pageBackdrop: LayerBackdrop?,
    modifier: Modifier = Modifier,
) {
    ReaderActionHint("撤销", onUndo, pageBackdrop, modifier) { compact ->
        val style = MiuixTheme.textStyles.body2
        Text(if (compact) "已换到「" else "已换到来源「", style = style, maxLines = 1)
        Text(
            sourceName, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        Text("」", style = style, maxLines = 1)
    }
}

@Composable
internal fun GlobalRuleSavedHint(onRefresh: () -> Unit, pageBackdrop: LayerBackdrop?) {
    ReaderActionHint("重新获取本章", onRefresh, pageBackdrop) {
        Text("已保存全局规则", style = MiuixTheme.textStyles.body2)
    }
}

@Composable
private fun ReaderActionHint(
    actionLabel: String,
    onAction: () -> Unit,
    pageBackdrop: LayerBackdrop?,
    modifier: Modifier = Modifier,
    message: @Composable RowScope.(compact: Boolean) -> Unit,
) = BoxWithConstraints(modifier) {
    // 同行至少给来源名留两个字。放不下时动作独占一行，保留来源名和后引号。
    val em = with(LocalDensity.current) { MiuixTheme.textStyles.body2.fontSize.toDp() }
    val decoration = Dimens.gapL + Dimens.gapXS + Dimens.iconSm + Dimens.gapS + Dimens.gapM * 3
    val compact = maxWidth < em * (9 + actionLabel.length) + decoration
    val announcement = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
    ReaderGlassToolbar(pageBackdrop, AppShapes.radiusExtraLarge) { colors ->
        if (compact) {
            Column(
                Modifier.padding(horizontal = Dimens.gapM).padding(top = Dimens.gapS),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(announcement, verticalAlignment = Alignment.CenterVertically) { message(true) }
                AppTextButton(actionLabel, onClick = onAction, contentColor = colors.action)
            }
            return@ReaderGlassToolbar
        }
        Row(
            Modifier.padding(
                start = Dimens.gapL,
                end = Dimens.gapXS,
                top = Dimens.gapXS,
                bottom = Dimens.gapXS,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                AppIcons.Replace,
                contentDescription = null,
                tint = colors.content,
                modifier = Modifier.size(Dimens.iconSm),
            )
            Spacer(Modifier.width(Dimens.gapS))
            // 内容变化时一次性播报消息，保留操作按钮自己的读屏焦点。
            Row(
                Modifier.weight(1f, fill = false).then(announcement),
                verticalAlignment = Alignment.CenterVertically,
            ) { message(false) }
            VerticalDivider(
                Modifier
                    .padding(start = Dimens.gapM)
                    .height(Dimens.iconSm),
            )
            AppTextButton(actionLabel, onClick = onAction, contentColor = colors.action)
        }
    }
}
