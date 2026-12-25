package com.radium.inkwell.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppSurface
import com.radium.inkwell.ui.components.DeterminateProgressBar
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.PopupGlassStyle
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppThemes
import com.radium.inkwell.update.ReleaseNoteEntry
import com.radium.inkwell.update.UpdateInfo
import com.radium.inkwell.util.AppIconManager
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme

/*
 * 更新弹窗的三块：头部（[UpdateHero]）、更新说明（[ReleaseNotesPanel]）、下载进度（[UpdateDownloadStatus]）。
 * 关于页点「版本」看这一版的说明，用的是同一套：头部换成 [CurrentVersionHero]，说明面板原样复用。
 * 外壳仍是 AppAlertDialog（标题传 null、内容区不替我们滚动），收起、按钮、模糊背景都照旧走封装。
 *
 * 从前是 Miuix 弹窗的默认排法：居中标题 + 一整段居中的纯文本。Release 正文是给纯文本渲染写的
 * （「更新内容」一行、每条带 feat：/ fix：前缀），原样居中铺出来是一大片前缀露在外面的字，
 * 说明一长就在弹窗底下齐刷刷截断，看不出还能往下滚。
 */

/**
 * 头部：当前桌面上那款图标、「发现新版本」、从哪个版本到哪个版本、正式版还是测试版、安装包多大。
 *
 * 图标取 [AppIconManager.current]（桌面上摆着的那个），不是固定的默认款 —— 换过图标的人看见的是自己桌面上那个。
 * 裁成与 Miuix 卡片同档的平滑圆角，再描一圈细线：几款图标的底色都很浅（米白、浅灰），白弹窗上没有这圈就看不出边。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UpdateHero(currentVersion: String, info: UpdateInfo, modifier: Modifier = Modifier) {
    val scheme = MiuixTheme.colorScheme
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        HeroIcon()
        Text(
            "发现新版本",
            style = MiuixTheme.textStyles.title3,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .padding(top = Dimens.gapM)
                .semantics { heading() },
        )
        val latest = "v${info.latestVersion}"
        Row(
            Modifier
                .padding(top = Dimens.gapXS)
                // 读屏念一句完整的话，而不是「v0.4.0」「v0.5.0」两段加一个没有名字的箭头
                .clearAndSetSemantics { contentDescription = "从 v$currentVersion 更新到 $latest" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("v$currentVersion", style = MiuixTheme.textStyles.body2, color = scheme.onSurfaceVariantSummary)
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Icon(
                AppIcons.ArrowRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariantSummary,
                modifier = Modifier
                    .padding(horizontal = Dimens.gapXS)
                    .size(Dimens.iconSm)
                    .graphicsLayer { scaleX = if (rtl) -1f else 1f },
            )
            Text(
                latest,
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.Medium,
                color = LocalPopupGlass.current?.readablePrimary ?: scheme.onTertiaryContainer,
            )
        }
        FlowRow(
            Modifier.padding(top = Dimens.gapS),
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(Dimens.gapXS),
        ) {
            UpdateTag(if (info.isPrerelease) "测试版" else "正式版", accent = true)
            info.directInstall?.size?.takeIf { it > 0 }?.let { UpdateTag(formatSize(it), accent = false) }
            if (info.changelog.size > 1) {
                val countLabel = if (info.changelogTruncated) "含 ${info.changelog.size}+ 个版本" else "含 ${info.changelog.size} 个版本"
                UpdateTag(countLabel, accent = false)
            }
        }
    }
}

/**
 * 关于页点「版本」弹出的头部：和 [UpdateHero] 同一个样子（一看就是一家的），写的是这一版本身 ——
 * 「v0.5.1-beta.9 更新内容」、测试版 / 正式版、发布日期（[dateLabel] 为 null 不画）。
 */
@Composable
internal fun CurrentVersionHero(version: String, dateLabel: String?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        HeroIcon()
        Text(
            "v$version 更新内容",
            style = MiuixTheme.textStyles.title3,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .padding(top = Dimens.gapM)
                .semantics { heading() },
        )
        Row(
            Modifier.padding(top = Dimens.gapS),
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
        ) {
            // 同发版约定：版本号带 '-' 的是预发布（0.5.1-beta.9）
            UpdateTag(if ('-' in version) "测试版" else "正式版", accent = true)
            dateLabel?.let { UpdateTag(it, accent = false) }
        }
    }
}

/**
 * 头部的图标：取 [AppIconManager.current]（桌面上摆着的那个），裁成与 Miuix 卡片同档的平滑圆角，再描一圈细线 ——
 * 净白、暖纸这几款的底色都很浅，白弹窗上没有这圈就看不出边。描边叠在图标上面画：`squircleBorder` 画在内容底下，
 * 挂在图标自己身上会被不透明的图整个盖住。
 */
@Composable
private fun HeroIcon() {
    val context = LocalContext.current
    // 查组件状态是一次跨进程调用：弹窗开着时桌面图标不会变，查一次就够
    val icon = remember(context) { AppIconManager.current(context) }
    Box {
        AppIconImage(icon, Dimens.dialogHeroIcon, Modifier.squircleClip(AppShapes.radiusLarge))
        Box(
            Modifier
                .matchParentSize()
                .squircleBorder(Dimens.strokeThin, MiuixTheme.colorScheme.dividerLine, AppShapes.radiusLarge),
        )
    }
}

/** 组标题既会落在外底也会落在更新说明内卡，半透明强调底叠上去后重新校正文字对比度。 */
internal fun updateTagColors(scheme: Colors, glass: PopupGlassStyle?, accent: Boolean): Pair<Color, Color> {
    if (!accent) return (glass?.pillButtonColor ?: scheme.surface) to scheme.onSurfaceVariantSummary
    if (glass == null) return scheme.tertiaryContainer to scheme.onTertiaryContainer
    val bg = scheme.tertiaryContainer.copy(alpha = if (glass.dark) 0.85f else 0.90f)
    return bg to AppThemes.readableOn(scheme.onTertiaryContainer, bg.compositeOver(glass.hardestFloor))
}

/** 头部的「正式版」「9.2 MB」和更新说明组标题，沿用 8dp 小圆角。 */
@Composable
private fun UpdateTag(text: String, accent: Boolean) {
    val glass = LocalPopupGlass.current
    val (bg, fg) = updateTagColors(MiuixTheme.colorScheme, glass, accent)
    val edge = if (!accent && glass != null) {
        Modifier.border(Dimens.strokeThin, glass.pillButtonBorder, AppShapes.small)
    } else {
        Modifier
    }
    Text(
        text,
        style = MiuixTheme.textStyles.footnote2,
        fontWeight = FontWeight.Medium,
        color = fg,
        modifier = Modifier
            .background(bg, AppShapes.small)
            .then(edge)
            .padding(horizontal = Dimens.gapS, vertical = Dimens.gapXS),
    )
}

/**
 * 更新说明：单版时按「新功能 / 修复 / 优化」分组（[parseReleaseNotes]）；跨多版时按版本号倒序分块，
 * 每块顶部标出版本号与发布日期，下面沿用同一套分组排版。
 * 装在一块页面底色的平滑圆角面板里（弹窗底是 background，面板比它深 / 暗一档，看得出是一块「内容区」）。
 *
 * 面板自己滚，仅在还有内容的方向渐隐。遮罩只作用于正文，保留内卡底色，所有材质都无需额外取样。
 */
@Composable
internal fun ReleaseNotesPanel(
    notes: String,
    modifier: Modifier = Modifier,
    changelog: List<ReleaseNoteEntry> = emptyList(),
    truncated: Boolean = false,
    /** 说明是空的时候写什么。关于页：本地编的包没带说明，说清是这个包的事，别像是这一版没改东西 */
    emptyText: String = "暂无更新说明",
) {
    val multiVersion = changelog.size > 1
    val singleNotes = if (multiVersion) "" else changelog.firstOrNull()?.notes?.ifBlank { notes } ?: notes
    val sections = remember(singleNotes) { if (multiVersion) emptyList() else parseReleaseNotes(singleNotes) }
    val hasMixedChannel = remember(changelog) {
        multiVersion && changelog.any { it.isPrerelease } && changelog.any { !it.isPrerelease }
    }
    val glass = LocalPopupGlass.current
    val panel = glass?.innerCardColor ?: MiuixTheme.colorScheme.surface
    val scroll = rememberScrollState()
    val scrollFade = Modifier
        .graphicsLayer {
            compositingStrategy = if (scroll.canScrollBackward || scroll.canScrollForward) {
                CompositingStrategy.Offscreen
            } else {
                CompositingStrategy.Auto
            }
        }
        .drawWithCache {
            val h = Dimens.gapL.toPx().coerceAtMost(size.height / 2f)
            val strip = Size(size.width, h)
            val bottom = Offset(0f, size.height - h)
            val topFade = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), endY = h)
            val bottomFade = Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = bottom.y, endY = size.height)
            onDrawWithContent {
                drawContent()
                if (h > 0f && scroll.canScrollBackward) drawRect(topFade, size = strip, blendMode = BlendMode.DstIn)
                if (h > 0f && scroll.canScrollForward) drawRect(bottomFade, bottom, strip, blendMode = BlendMode.DstIn)
            }
        }
    AppSurface(
        cornerRadius = AppShapes.radiusLarge,
        modifier = modifier.fillMaxWidth(),
        color = panel,
        borderColor = glass?.innerCardBorder,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = Dimens.dialogBodyMaxHeight)
                .then(scrollFade)
                .pageScroll()
                .verticalScroll(scroll, overscrollEffect = null)
                .padding(Dimens.gapL),
            verticalArrangement = Arrangement.spacedBy(Dimens.gapL),
        ) {
            if (multiVersion) {
                val divider = MiuixTheme.colorScheme.dividerLine
                changelog.forEachIndexed { index, entry ->
                    if (index > 0) {
                        Box(Modifier.fillMaxWidth().height(Dimens.strokeThin).background(divider))
                    }
                    VersionNotesBlock(
                        entry = entry,
                        showStableBadge = hasMixedChannel && !entry.isPrerelease,
                        emptyText = emptyText,
                    )
                }
                if (truncated) {
                    Box(Modifier.fillMaxWidth().height(Dimens.strokeThin).background(divider))
                    Text(
                        "仅展示最近 ${changelog.size} 个版本的更新内容，更早记录可在 GitHub Releases 查看",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            } else {
                if (sections.isEmpty()) {
                    Text(
                        emptyText,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                sections.forEach { NoteGroup(it) }
            }
        }
    }
}

@Composable
private fun VersionNotesBlock(
    entry: ReleaseNoteEntry,
    showStableBadge: Boolean,
    emptyText: String,
) {
    val scheme = MiuixTheme.colorScheme
    val sections = remember(entry.notes) { parseReleaseNotes(entry.notes) }
    val dateText = remember(entry.publishedAt) { shortReleaseDateLabel(entry.publishedAt) }
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapM)) {
        Row(
            Modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) { heading() },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
        ) {
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
            ) {
                Text(
                    "v${entry.version}",
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.SemiBold,
                    color = scheme.onSurface,
                )
                if (showStableBadge) {
                    UpdateTag("正式版", accent = false)
                }
            }
            dateText?.let {
                Text(
                    it,
                    style = MiuixTheme.textStyles.footnote2,
                    color = scheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
        }
        if (sections.isEmpty()) {
            Text(
                emptyText,
                style = MiuixTheme.textStyles.body2,
                color = scheme.onSurfaceVariantSummary,
            )
        }
        sections.forEach { NoteGroup(it) }
    }
}

@Composable
private fun NoteGroup(section: NoteSection) {
    val scheme = MiuixTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
        section.title?.let {
            Box(Modifier.semantics { heading() }) { UpdateTag(it, accent = true) }
        }
        section.items.forEach { item ->
            Row {
                // 圆点用同字号的字符而不是画一个点：跟着第一行的基线走，长条目折行时也对得齐
                Text(
                    "•",
                    style = MiuixTheme.textStyles.body2,
                    color = scheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .padding(end = Dimens.gapS)
                        .clearAndSetSemantics {},
                )
                Text(
                    item,
                    style = MiuixTheme.textStyles.body2,
                    color = scheme.onSurfaceSecondary,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * 下载中：进度条 + 「正在下载 4.1 MB / 9.2 MB」（不知道包多大时只报百分比）。没成的原因用 error 色写在这里 ——
 * 弹窗是模态的，Snackbar 落在它后面看不见（见 rememberUpdateCheckState）。
 */
@Composable
internal fun UpdateDownloadStatus(downloading: Boolean, progress: Float, size: Long?, error: String?) {
    val scheme = MiuixTheme.colorScheme
    if (downloading) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
            DeterminateProgressBar(progress = progress)
            val percent = (progress * 100).toInt()
            Text(
                if (size != null && size > 0) {
                    "正在下载并校验 ${formatSize((size * progress).toLong())} / ${formatSize(size)}"
                } else {
                    "正在下载并校验… $percent%"
                },
                style = MiuixTheme.textStyles.footnote1,
                color = scheme.onSurfaceVariantSummary,
            )
        }
    }
    error?.let {
        Text(it, style = MiuixTheme.textStyles.footnote1, color = scheme.error)
    }
}
