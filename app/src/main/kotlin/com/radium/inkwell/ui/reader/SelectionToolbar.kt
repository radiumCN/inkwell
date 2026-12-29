package com.radium.inkwell.ui.reader

import com.radium.inkwell.ui.components.AppIcons
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.BatchAction
import com.radium.inkwell.ui.components.slideActions
import top.yukonga.miuix.kmp.theme.MiuixTheme
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.radium.inkwell.reader.render.SelectionEnd
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.IconLabelButton
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.glass.GlassFloatingToolbarDefaults

/**
 * 选中文字后的操作条：底部居中的一颗玻璃药丸（[ReaderGlassToolbar]），图标在上字在下
 * （[IconLabelButton]，同阅读菜单的操作条）。
 *
 * 从前是四个光图标（复制 / 净化 / 替换 / 关闭）：「净化」和「替换」两个图标长得像，得猜；「净化」做的就是删，
 * 提示里也写「已删除」，所以改叫「删除」。关闭键去掉了：点空白、返回键本来就取消选区。
 * 从前药丸上方还把选中的字用一行小字再写一遍，直接画在纸上、没有底，和下面几行正文叠成一片 ——
 * 选中的字在纸上已经高亮了，不用再写。
 *
 * 「替换」弹 [ReplaceTextDialog]（App 统一的输入弹窗），不再原地换成一块贴底的表单。
 *
 * 药丸的底取浮层色（[readerOverlayColor]）而不是卡片色：它直接压在纸面上，
 * 而浅色纸的卡片色就是纸本身 —— 用卡片色等于纸上放一张看不见的纸。
 * 也不投影：同色纸上的阴影是一道脏灰线，层次只靠色阶（见 ReaderThemeScope）。
 * 给了 [pageBackdrop] 时和阅读菜单一样使用同一套纸色玻璃：浮层色只叠八成，底下的正文隐约透出来，
 * 再描一圈边缘高光（浅色纸用亮模式那档、深色纸用暗模式那档）。
 *
 * 调用方把工具条放在页脚上方，挡住选区手柄时向上避让。
 *
 * 选区跨了段（[canPurify] = false）时保留复制、翻译和书签：净化规则逐段匹配，带换行的原文删不掉也换不了，
 * 留着两个按钮点了只会建出一条永远不生效的规则。
 *
 * @param replacePreview 原文 → 本章的命中数与预览，见 [ReplaceTextDialog]
 * @param onReplace (原文, 换成, 是否适用于全部书籍)；换成为空就是删掉
 */
@Composable
internal fun SelectionToolbar(
    selectedText: String,
    canPurify: Boolean,
    onCopy: () -> Unit,
    onTranslate: () -> Unit,
    onBookmark: () -> Unit,
    onStepBoundary: (SelectionEnd, Boolean) -> Boolean,
    onPurify: () -> Unit,
    onReplace: (find: String, replacement: String, allBooks: Boolean) -> Unit,
    replacePreview: (String) -> ReplacePreview?,
    modifier: Modifier = Modifier,
    /** 录着翻页区的图层（见 ReaderScreen）；null 时退回实色底 */
    pageBackdrop: LayerBackdrop? = null,
) {
    var replacing by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // 按两个汉字的真实缩放宽度计算。单段仍可从「更多」访问删改，跨段只有三项。
        val labelWidth = with(LocalDensity.current) { MiuixTheme.textStyles.footnote1.fontSize.toDp() * 2 }
        val available = maxWidth - Dimens.gapXS * 2
        val normalWidth = maxOf(Dimens.touchTarget, labelWidth + Dimens.gapM * 2 + Dimens.gapXS)
        val compact = canPurify && available < normalWidth * 5
        var expanded by remember(compact) { mutableStateOf(false) }
        val copy = BatchAction(AppIcons.Copy, "复制", onCopy)
        val more = BatchAction(AppIcons.More, "更多", { expanded = true })
        val actions = buildList {
            add(copy)
            add(BatchAction(AppIcons.Translate, "翻译", onTranslate))
            add(BatchAction(AppIcons.AddBookmark, "书签", onBookmark))
            if (compact) {
                add(more)
            } else if (canPurify) {
                // 删除会直接生效，不能因为拖过它就修改正文。
                add(BatchAction(AppIcons.Clear, "删除", onPurify, allowSlide = false))
                add(BatchAction(AppIcons.Replace, "替换", { replacing = true }))
            }
        }

        val tight = compact || available < normalWidth * actions.size
        val padding = PaddingValues(horizontal = if (tight) Dimens.gapXS else Dimens.gapM, vertical = Dimens.gapXS)
        val width = if (tight) maxOf(Dimens.touchTarget, labelWidth + Dimens.gapM) else normalWidth
        val columns = when {
            available >= width * actions.size -> actions.size
            available >= width * 2 -> 2
            else -> 1
        }
        val radius = if (columns < actions.size) AppShapes.radiusExtraLarge else GlassFloatingToolbarDefaults.CornerRadius
        val slot = Modifier.width(width)
        // 保持在原有焦点上，读屏可浏览选区并从操作菜单调整两端。
        val copySlot = slot.semantics {
            stateDescription = "已选择：$selectedText"
            customActions = listOf(
                CustomAccessibilityAction("起点向前移动一个字符") { onStepBoundary(SelectionEnd.START, false) },
                CustomAccessibilityAction("起点向后移动一个字符") { onStepBoundary(SelectionEnd.START, true) },
                CustomAccessibilityAction("终点向前移动一个字符") { onStepBoundary(SelectionEnd.END, false) },
                CustomAccessibilityAction("终点向后移动一个字符") { onStepBoundary(SelectionEnd.END, true) },
            )
        }
        ReaderGlassToolbar(pageBackdrop, radius) { colors ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                actions.chunked(columns).forEach { row ->
                    Row(Modifier.slideActions(row, Dimens.gapXS).padding(horizontal = Dimens.gapXS)) {
                        row.forEach { action ->
                            Box {
                                IconLabelButton(
                                    action.icon, action.label, action.onClick,
                                    modifier = if (action === copy) copySlot else slot,
                                    contentColor = colors.content, contentPadding = padding,
                                )
                                if (action === more) {
                                    AppDropdownMenu(
                                        expanded = expanded,
                                        onDismissRequest = { expanded = false },
                                        items = listOf(
                                            AppMenuItem("删除", onClick = onPurify),
                                            AppMenuItem("替换", onClick = { replacing = true }),
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (replacing) {
        ReplaceTextDialog(
            initial = selectedText,
            preview = replacePreview,
            onConfirm = { find, to, allBooks ->
                replacing = false
                onReplace(find, to, allBooks)
            },
            // 取消回到药丸，选区还在（还能复制、直接删）
            onDismiss = { replacing = false },
        )
    }
}
