package com.radium.inkwell.ui.reader

import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.LocalBarBackdrop
import com.radium.inkwell.ui.components.LocalBarButtonGroup
import com.radium.inkwell.ui.components.LocalOverlayBackdrop
import com.radium.inkwell.ui.components.LocalOverlayBackdropRegistry
import com.radium.inkwell.ui.components.LocalOverlayPageColor
import com.radium.inkwell.ui.components.blockTouchesBelow
import com.radium.inkwell.ui.components.sheetBottomInset
import com.radium.inkwell.util.UsageLog
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.text.TextStyle
import com.radium.inkwell.ui.theme.AppTheme
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.layout.BottomSheetDefaults
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.mutableFloatStateOf
import top.yukonga.miuix.kmp.squircle.squircleClip
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.foundation.indication
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import com.radium.inkwell.ui.components.AppFilterChip
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppDropdownMenu
import com.radium.inkwell.ui.components.AppMenuItem
import com.radium.inkwell.ui.components.AppSlider
import com.radium.inkwell.ui.components.AppTextButton
import androidx.compose.animation.AnimatedVisibility
import com.radium.inkwell.ui.components.SheetPageHeader
import com.radium.inkwell.ui.components.SheetPages
import com.radium.inkwell.ui.components.expandEnter
import com.radium.inkwell.ui.components.expandExit
import com.radium.inkwell.ui.components.bottomBarEnter
import com.radium.inkwell.ui.components.bottomBarExit
import com.radium.inkwell.ui.components.scrimEnter
import com.radium.inkwell.ui.components.scrimExit
import com.radium.inkwell.ui.components.topBarEnter
import com.radium.inkwell.ui.components.topBarExit
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.ui.components.SwitchRow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.radium.inkwell.ui.components.CardLayer
import com.radium.inkwell.ui.components.ChipRow
import com.radium.inkwell.ui.components.LocalCardLayer
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.recordGlassBackdrop
import com.radium.inkwell.ui.components.rememberGlassBackdrop
import com.radium.inkwell.ui.components.softGlassEdge
import com.radium.inkwell.ui.components.IconLabelButton
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SettingCard
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.PickerOption
import com.radium.inkwell.ui.components.SpinnerSettingRow
import com.radium.inkwell.reader.api.BatteryDisplayStyle
import com.radium.inkwell.reader.api.DialogueHighlightStyle
import com.radium.inkwell.reader.api.FlipAnimation
import com.radium.inkwell.reader.api.FlipDirection
import com.radium.inkwell.reader.api.PageInfoItem
import com.radium.inkwell.reader.api.ReaderSettings
import com.radium.inkwell.reader.api.ReaderTheme
import com.radium.inkwell.reader.api.TapAction
import com.radium.inkwell.reader.api.TapZones
import com.radium.inkwell.reader.api.WidePageMode
import com.radium.inkwell.ui.components.rememberAppWindowLayout
import com.radium.inkwell.ui.components.squircleOverlayBorder
import com.radium.inkwell.reader.flip.FLIP_SLOP_DP
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.radium.inkwell.ui.components.AppTextTabs
import com.radium.inkwell.ui.components.SegmentedChoice
import com.radium.inkwell.ui.theme.AppShapes
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Surface
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import com.radium.inkwell.ui.components.pageScroll
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.LocalContentColor
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.MutableInteractionSource
import com.radium.inkwell.ui.components.sinkOnPress
import com.radium.inkwell.data.prefs.BookTocRule
import com.radium.inkwell.data.prefs.ReaderOrientation
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch

@Composable
internal fun ReaderMenu(
    visible: Boolean,
    chapterHandoff: State<Float>?,
    session: ReaderSessionUi,
    overlay: ReaderOverlayUi,
    pageUi: ReaderPageUi,
    bookmarks: ReaderBookmarksUi,
    toc: StateFlow<List<TocItem>>,
    tocRule: StateFlow<BookTocRule>,
    onApplyTocRule: suspend (BookTocRule) -> Unit,
    onExit: () -> Unit,
    onGotoChapter: (Int) -> Unit,
    onGotoTocEntry: (TocItem) -> Unit,
    onShowTextSearch: () -> Unit,
    onSeekPercent: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onUpdateSettings: (ReaderSettings) -> Unit,
    onPreviewSettings: (ReaderSettings) -> Unit,
    onCommitSettings: () -> Unit,
    onSelectPaper: (String) -> Unit,
    onPaperColorChange: (ReaderTheme) -> Unit,
    onSetTextSelection: (Boolean) -> Unit,
    onSetSimplifiedChinese: (Boolean) -> Unit,
    orientation: ReaderOrientationSetting,
    typography: TypographyActions,
    onSearchSources: () -> Unit,
    onRefreshChapter: () -> Unit,
    onTranslateBook: () -> Unit,
    onReadAloud: () -> Unit,
    speechActive: Boolean,
    onDismiss: () -> Unit,
    onSwipePage: (FlipDirection) -> Unit,
    onReaderSheetOpen: (Boolean) -> Unit,
    /** 录着翻页区的图层（见 ReaderScreen）：菜单的几条栏对它取样做毛玻璃。null 时退回实色栏 */
    pageBackdrop: LayerBackdrop? = null,
) {
    var showToc by remember { mutableStateOf(false) }
    var tocBackdropStarted by remember { mutableStateOf(false) }
    var openBookmarks by remember { mutableStateOf(false) }
    fun openToc(bookmarkTab: Boolean) {
        openBookmarks = bookmarkTab
        tocBackdropStarted = true
        showToc = true
    }
    var showSettings by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf<SettingsSlider?>(null) }
    var showMore by remember { mutableStateOf(false) }
    val scrollMode = session.settings.flipAnimation == FlipAnimation.SCROLL
    val motion = AppTheme.motionScheme
    val settingsShown by animateFloatAsState(
        targetValue = if (dragging == null) 1f else 0f,
        animationSpec = if (dragging == null) motion.defaultEffectsSpec() else motion.fastEffectsSpec(),
        label = "readerSettingsShown",
    )

    // 菜单现在常驻组合（为了能播退场动画），所以关菜单时得把面板一起收掉 ——
    // 否则下次呼出菜单，上回没关的目录会自己冒出来
    LaunchedEffect(visible) {
        if (!visible) {
            showToc = false
            tocBackdropStarted = false
            showSettings = false
            dragging = null
            showMore = false
        }
    }
    LaunchedEffect(showToc, showSettings) {
        onReaderSheetOpen(showToc || showSettings)
    }

    // 菜单这一层靠**色阶 + 毛玻璃**跟纸面分开，不靠阴影和蒙层：
    // - 从前顶栏、底栏与纸同色，只隔一根发丝线，看着像页面上下多了两行字，而不是盖上来的一层。
    // - 也别回到投影 / 压暗：同色纸上 4~8dp 的投影就是一道脏灰线；压暗正文会把米色纸压成灰绿，
    //   在顶栏底边裂出一道生硬的分界（两条都实测过）。纸书里书签和纸页之间也没有阴影。
    // 顶底栏与设置面板共用纸色浮层底，玻璃态从正文取样。
    // 贴边栏仅朝正文的一侧有圆角，柔光高光与底色使用同一轮廓。
    val scheme = rememberReaderControls(onCard = false)
    val barColor = scheme.background
    val menuPopupStyle = if (pageBackdrop != null) LocalPopupStyle.current else PopupStyle.SOLID
    val glass = if (!menuPopupStyle.usesGlass) null else remember(scheme, menuPopupStyle) {
        scheme.readerBarGlassColors(soft = menuPopupStyle.isSoftGlass)
    }
    val bars = glass ?: scheme
    val paperInk = Color(session.settings.theme.textColor)
    val barDark = barColor.luminance() < 0.5f
    val topBarCorner = READER_TOP_BAR_CORNER
    val bottomBarCorner = AppShapes.radiusExtraLarge
    val topBarShape = remember(topBarCorner) {
        com.radium.inkwell.ui.components.squircleShape(0.dp, 0.dp, topBarCorner, topBarCorner)
    }
    val bottomBarShape = remember(bottomBarCorner) {
        com.radium.inkwell.ui.components.squircleShape(bottomBarCorner, bottomBarCorner, 0.dp, 0.dp)
    }
    val tocMenuBackdrop = if (visible && tocBackdropStarted && menuPopupStyle.usesGlass) {
        rememberGlassBackdrop()
    } else null
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val windowLayout = rememberAppWindowLayout()
    val wideScreen = windowLayout.isWide
    val floatingBottomShape = remember(bottomBarCorner) {
        com.radium.inkwell.ui.components.squircleShape(bottomBarCorner)
    }

    // 菜单从前是硬出硬消（直接 if (visible) 组合/移除）。现在顶栏从上滑入、底栏从下滑入、
    // 整层淡入 —— 让人看得出这是「盖上来的一层」，而不是页面突然换了个样子。
    // 退场比入场快（帮手里退场取 fast* 档）：用户已经决定关掉了，界面还慢悠悠淡出会像没反应。
    AnimatedVisibility(
        visible = visible,
        enter = scrimEnter(),
        exit = scrimExit(),
    ) {
        val density = LocalDensity.current
        val slopPx = with(density) { FLIP_SLOP_DP.dp.toPx() }
        // 实色铺在玻璃下方。取样层还没就绪或设备没有画出模糊时，页眉页脚也不会透过栏与标题叠字。
        @Composable
        fun barBackground(shape: Shape, corner: Dp, topDocked: Boolean): Modifier {
            val base = Modifier.background(barColor, shape)
            if (glass == null) return base
            val blurred = base.readerGlass(pageBackdrop, shape, barColor)
            return if (menuPopupStyle.isSoftGlass) {
                blurred.clip(shape).softGlassEdge(
                    tint = barColor,
                    radius = if (topDocked) 0.dp else corner,
                    bottomRadius = if (topDocked) corner else 0.dp,
                    dark = barDark,
                    compact = false,
                )
            } else {
                blurred.readerDockedDrawerEdge(topDocked, corner, paperInk, barDark)
            }
        }
        val topBarBackground = barBackground(topBarShape, topBarCorner, topDocked = true)
        val bottomBarBackground = if (wideScreen) {
            val base = Modifier.background(barColor, floatingBottomShape)
            if (glass == null) base
            else {
                val blurred = base.readerGlass(pageBackdrop, floatingBottomShape, barColor)
                if (menuPopupStyle.isSoftGlass) {
                    blurred.clip(floatingBottomShape).softGlassEdge(
                        tint = barColor,
                        radius = bottomBarCorner,
                        bottomRadius = bottomBarCorner,
                        dark = barDark,
                        compact = false,
                    )
                } else {
                    blurred.squircleOverlayBorder(
                        width = Dimens.strokeThin,
                        color = (if (barDark) Color.White else paperInk).copy(alpha = if (barDark) 0.14f else 0.10f),
                        cornerRadius = bottomBarCorner,
                    )
                }
            }
        } else {
            barBackground(bottomBarShape, bottomBarCorner, topDocked = false)
        }
        val surfaceColor = Color.Transparent
        // 目录关闭后菜单还在，录制节点随菜单释放，同一轮再开目录时可直接复用。
        Box(Modifier.fillMaxSize().recordGlassBackdrop(tocMenuBackdrop)) {
            // 翻页模式的透明底层：点一下关菜单，横划收起并翻页。连续滚动由正文直接处理。
            // 顶栏和底部面板挂了 blockTouchesBelow，落在它们身上的触摸到此为止，不会漏到这一层。
            // 无涟漪：这是块半屏的空白。目录/设置/换源开着时不拦截，否则跟面板里的列表抢手势。
            // visible 已是 false 时也不挂 —— 退场动画还在播若仍吃手势，关完会短暂翻不了页。
            Box(
                Modifier
                    .fillMaxSize()
                    .menuBodyGesture(
                        enabled = visible &&
                            !scrollMode &&
                            !showToc &&
                            !showSettings &&
                            overlay.sourceCandidates == null,
                        slopPx = slopPx,
                        onTap = onDismiss,
                        onFlip = onSwipePage,
                    ),
            )
            val topInsets = readerMenuTopInsets()
            // 上移模式用外层的淡入淡出，整条栏的背景铺到屏幕顶边。
            val topBarMotion = if (chapterHandoff == null) {
                Modifier.animateEnterExit(topBarEnter(), topBarExit())
            } else Modifier
            Column(Modifier.fillMaxSize().graphicsLayer { alpha = settingsShown }) {
                Surface(
                    color = surfaceColor,
                    contentColor = bars.onSurface,
                    modifier = topBarMotion
                        .blockTouchesBelow()
                        .then(topBarBackground),
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(topInsets)
                            // 与 App 的窄顶栏同高（AppToolbar），左右同样只留 gapXS（48dp 的图标按钮自带一圈可点区）
                            .height(Dimens.toolbarHeight)
                            .padding(horizontal = Dimens.gapXS),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 与全应用的 BackButton 同一个箭头（Miuix 细线 Back），只是读屏名字不同；它不自动镜像，RTL 下自己翻
                        AppIconButton(onClick = onExit) {
                            Icon(
                                AppIcons.Back,
                                contentDescription = "退出阅读",
                                modifier = if (rtl) Modifier.graphicsLayer { scaleX = -1f } else Modifier,
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                session.bookTitle,
                                style = MiuixTheme.textStyles.headline2,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                if (pageUi.epubSection != pageUi.leftEpubSection) pageUi.rightChapterTitle else pageUi.chapterTitle,
                                modifier = if (chapterHandoff == null) Modifier else Modifier.graphicsLayer {
                                    alpha = (2f * chapterHandoff.value - 1f).coerceIn(0f, 1f)
                                },
                                style = MiuixTheme.textStyles.footnote1,
                                // 次要文字走纸张主题的摘要色（够 4.5:1），不再手写 0.65 透明度
                                color = bars.onSurfaceVariantSummary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (overlay.refreshingChapter || overlay.chapterRefreshFailed) {
                                Text(
                                    if (overlay.refreshingChapter) "正在重新获取本章…" else "获取失败，原内容已保留 · 更多中重试",
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = bars.onSurfaceVariantSummary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        AppIconButton(
                            onClick = { if (bookmarks.hasBookmark) openToc(true) else bookmarks.onAdd() },
                            enabled = bookmarks.hasBookmark || bookmarks.canAdd,
                            contentColor = if (bookmarks.hasBookmark) bars.primary else bars.onSurface,
                        ) {
                            Icon(
                                if (bookmarks.hasBookmark) AppIcons.BookmarkSelected else AppIcons.Bookmark,
                                contentDescription = if (bookmarks.hasBookmark) "查看书签" else "添加书签",
                            )
                        }
                        AppIconButton(
                            onClick = onShowTextSearch,
                            enabled = pageUi.page != null && !overlay.changingSource && !overlay.autoChanging,
                        ) {
                            Icon(AppIcons.Search, contentDescription = "查找正文")
                        }
                        Box {
                            AppIconButton(onClick = { showMore = true }) {
                                Icon(AppIcons.More, contentDescription = "更多阅读操作")
                            }
                            AppDropdownMenu(
                                expanded = showMore,
                                onDismissRequest = { showMore = false },
                                items = buildList {
                                    add(
                                        AppMenuItem(
                                            text = "整本翻译",
                                            enabled = !pageUi.loading && pageUi.page != null &&
                                                !overlay.changingSource && !overlay.autoChanging,
                                            onClick = onTranslateBook,
                                        ),
                                    )
                                    if (session.isNetBook) {
                                        add(
                                            AppMenuItem(
                                                text = when {
                                                    overlay.refreshingChapter -> "正在重新获取本章…"
                                                    overlay.chapterRefreshFailed -> "重试获取本章"
                                                    else -> "重新获取本章"
                                                },
                                                summary = "从当前来源获取最新内容",
                                                enabled = !overlay.refreshingChapter && !overlay.changingSource &&
                                                    !overlay.autoChanging && !pageUi.loading && pageUi.page != null,
                                                onClick = onRefreshChapter,
                                            ),
                                        )
                                    }
                                },
                            )
                        }
                    }
                }

                Spacer(Modifier.weight(1f))

                if (!showToc && !showSettings && !showMore) {
                    CompositionLocalProvider(LocalBarBackdrop provides pageBackdrop) {
                        ReaderBookmarkSnackbar(bookmarks)
                    }
                }

                // 底栏：手机贴边圆角抽屉；宽屏（阔折叠/大折叠/平板）收拢为居中悬浮玻璃控制条（限宽 560dp）。
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (wideScreen) {
                                Modifier
                                    .navigationBarsPadding()
                                    .padding(horizontal = Dimens.gapL, vertical = Dimens.gapS)
                            } else Modifier,
                        ),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Surface(
                        color = surfaceColor,
                        contentColor = bars.onSurface,
                        modifier = Modifier
                            .animateEnterExit(bottomBarEnter(), bottomBarExit())
                            .then(
                                if (wideScreen) Modifier.widthIn(max = Dimens.sheetMaxWidth).fillMaxWidth()
                                else Modifier.fillMaxWidth(),
                            )
                            .blockTouchesBelow()
                            .then(bottomBarBackground),
                    ) {
                        Column(
                            Modifier
                                .then(if (wideScreen) Modifier else Modifier.navigationBarsPadding())
                                .padding(horizontal = Dimens.gapS, vertical = Dimens.gapXS),
                        ) {
                            ChapterProgress(
                                scheme = bars,
                                pageUi = pageUi,
                                chapterCount = session.chapterCount,
                                onGotoChapter = onGotoChapter,
                                onSeekPercent = onSeekPercent,
                                onSeekFinished = onSeekFinished,
                            )
                            MenuActions(
                                session = session,
                                readAloudEnabled = speechActive || (!pageUi.loading && pageUi.page != null),
                                onShowToc = { openToc(false) },
                                onSearchSources = onSearchSources,
                                onReadAloud = onReadAloud,
                                onShowSettings = { showSettings = true },
                            )
                        }
                    }
                }
            }
        }
    }

    if (showToc) {
        val tocItems by toc.collectAsStateWithLifecycle()
        val rule by tocRule.collectAsStateWithLifecycle()
        ReaderTocSheet(
            bookmarks = bookmarks.copy(onOpen = { showToc = false; bookmarks.onOpen(it); onDismiss() }),
            openBookmarks = openBookmarks,
            rule = rule,
            toc = tocItems,
            chapterCount = pageUi.epubSection?.count ?: session.chapterCount,
            epubIndex = pageUi.epubSection?.entry?.key,
            simplifyChinese = session.settings.simplifyChinese,
            current = pageUi.chapterIndex,
            position = pageUi.tocPosition,
            showCacheState = session.isNetBook,
            pageBackdrop = pageBackdrop.takeIf { tocMenuBackdrop != null },
            menuBackdrop = tocMenuBackdrop,
            onDismiss = { showToc = false },
            // 目录跳章立即关菜单，不等面板退场，以免延迟翻到目标章。
            onSelect = { showToc = false; onGotoTocEntry(it); onDismiss() },
            onApplyRule = onApplyTocRule,
        )
    }

    if (showSettings) {
        // 不压暗正文：面板只占半屏，上面露出来的正文就是排版的实时预览；隔着一层黑看，行距字距勉强看得出，
        // 纸色和亮度根本没法判断。底与菜单的浮层同色（readerOverlayColor，与纸面差一档 —— 同色的话面板上沿等于不存在）。
        // 导航栏高度由固定页签统一留出（见 TypographyPanel），这里不再垫。
        //
        // 手上正拖着哪条滑轨提到这一层：面板底色、拖动条都跟着它变。
        // 拖着字号 / 亮度时面板让开 —— 底色和拖动条淡掉，只剩手上那一条（见 TypographyPanel）。
        // 二级页的标题行（‹ 和页名）不用面板自己的那一行：它得跟着页面一起滑进来（见 SheetPages）
        var page by remember { mutableStateOf(SettingsPage.Main) }
        val overlayColor = readerOverlayColor()
        val handleColor = BottomSheetDefaults.dragHandleColor()
        val textStyles = MiuixTheme.textStyles
        var sheetOpen by remember { mutableStateOf(true) }
        val sheetColor = overlayColor.copy(alpha = overlayColor.alpha * settingsShown)
        // 浮层在独立宿主里组合，显示期间从 State 读取最新设置。
        val currentSession by rememberUpdatedState(session)
        val currentPageUi by rememberUpdatedState(pageUi)
        val paperColor = Color(currentSession.settings.theme.background)
        val inkColor = Color(currentSession.settings.theme.textColor)
        val settingsGlass = if (!menuPopupStyle.usesGlass) {
            null
        } else {
            remember(scheme, menuPopupStyle) {
                readerSettingsGlass(scheme, soft = menuPopupStyle.isSoftGlass)
            }
        }
        // 拖滑轨期间冻结重烘焙，避免每像素拖动反复重绘模糊层；松手或点选纸色/排版项后自动同步一次。
        var backdropRevision by remember {
            mutableStateOf<Any>(Triple(currentSession.settings.theme, currentPageUi.page, currentPageUi.layout))
        }
        if (dragging == null) {
            val nextRevision = Triple(currentSession.settings.theme, currentPageUi.page, currentPageUi.layout)
            if (backdropRevision != nextRevision) backdropRevision = nextRevision
        }
        val sheetScheme = settingsGlass?.sheetScheme ?: scheme
        val sheetPopupGlass = settingsGlass?.popupStyle?.let { style ->
            if (settingsShown >= 0.999f) {
                style
            } else {
                style.copy(innerCardBorder = style.innerCardBorder.copy(alpha = style.innerCardBorder.alpha * settingsShown))
            }
        }
        val glassHandle = if (settingsGlass != null) {
            if (settingsGlass.dark) Color.White.copy(alpha = 0.28f) else inkColor.copy(alpha = 0.22f)
        } else {
            handleColor
        }
        OverlayBottomSheet(
            show = sheetOpen,
            modifier = (if (wideScreen) Modifier.widthIn(max = Dimens.sheetMaxWidth) else Modifier).blockTouchesBelow(),
            onDismissRequest = { sheetOpen = false },
            onDismissFinished = {
                showSettings = false
                dragging = null
            },
            cornerRadius = AppShapes.radiusExtraLarge,
            insideMargin = DpSize.Zero,
            enableWindowDim = false,
            renderInRootScaffold = false,
            dragHandleColor = glassHandle.copy(alpha = glassHandle.alpha * settingsShown),
            surface = {
                if (isOverscroll) {
                    Modifier.background(
                        if (settingsGlass != null) {
                            overlayColor.copy(alpha = settingsGlass.bottomAlpha * settingsShown)
                        } else {
                            sheetColor
                        },
                    )
                } else {
                    Modifier.readerSettingsSurface(
                        backdrop = pageBackdrop,
                        paperColor = paperColor,
                        overlayColor = overlayColor,
                        inkColor = inkColor,
                        shown = { settingsShown },
                        radius = cornerRadius,
                        glass = settingsGlass,
                        contentRevision = backdropRevision,
                    )
                }
            },
        ) {
            // Overlay 的内容在 Scaffold 的宿主里组合，显式带上阅读主题的颜色，并清空宿主取样引用防嵌套错位。
            MiuixTheme(colors = sheetScheme, textStyles = textStyles) {
                CompositionLocalProvider(
                    LocalContentColor provides sheetScheme.onSurface,
                    LocalCardLayer provides CardLayer(sheetPopupGlass?.innerCardColor ?: sheetScheme.surfaceContainer, Dimens.gapXL),
                    LocalPopupStyle provides if (settingsGlass == null) PopupStyle.SOLID else menuPopupStyle,
                    LocalPopupGlass provides sheetPopupGlass,
                    LocalBarBackdrop provides null,
                    LocalBarButtonGroup provides null,
                    LocalOverlayBackdrop provides null,
                    LocalOverlayBackdropRegistry provides null,
                    LocalOverlayPageColor provides Color.Unspecified,
                ) {
                    TypographyPanel(
                        page = page,
                        onOpen = { page = it },
                        dragging = dragging,
                        onDragging = { dragging = it },
                        shown = settingsShown,
                        pageBackdrop = pageBackdrop.takeIf { settingsGlass != null },
                        settings = currentSession.settings,
                        isNetBook = currentSession.isNetBook,
                        onUpdate = onUpdateSettings,
                        onPreview = onPreviewSettings,
                        onCommit = onCommitSettings,
                        onSelectPaper = onSelectPaper,
                        onPaperColorChange = onPaperColorChange,
                        textSelectionEnabled = currentSession.textSelectionEnabled,
                        onTextSelectionChange = onSetTextSelection,
                        onSimplifiedChineseChange = onSetSimplifiedChinese,
                        orientation = orientation,
                        typography = typography,
                    )
                }
            }
        }
    }

}

/**
 * 底栏「上一章 / 下一章」。不用按钮：按钮自带底色与最小高度，夹在滑块两边像两张小卡片，
 * 整行高度被它们钉死。文字链 + [Dimens.touchTarget] 保触控，视觉跟轨对齐。
 */
@Composable
private fun ChapterTextAction(
    label: String,
    enabled: Boolean,
    color: Color,
    onClick: () -> Unit,
) {
    AppTextButton(
        text = label,
        onClick = onClick,
        enabled = enabled,
        contentPadding = PaddingValues(horizontal = Dimens.gapXS),
        contentColor = color,
    )
}

/**
 * 章节进度：上一章 / 细轨滑块 / 下一章，下面一行「本章第几页 · 全书百分比」。
 *
 * 从前只有一根轨：看不出读到这一章的哪儿、全书的哪儿；拖的时候也没有数字，松手前不知道会落在哪一页。
 * 拖动是实时跳页的（见 ReaderViewModel.seekToPercent），这行字跟着页码一起变。
 *
 * 不写「第几章」：那是目录里的序号，书源目录里混着公告、卷名时，跟章节标题自己的编号对不上 ——
 * 标题写着第 2383 章，这里却说第 2395 章。全书百分比与页脚同一个算法（[bookProgressPercent]）。
 */
@Composable
private fun ChapterProgress(
    scheme: Colors,
    pageUi: ReaderPageUi,
    chapterCount: Int,
    onGotoChapter: (Int) -> Unit,
    onSeekPercent: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val section = pageUi.epubSection
    val previous = if (section != null) section.previousKey else (pageUi.chapterIndex - 1).takeIf { it >= 0 }
    val next = if (section != null) section.nextKey else (pageUi.chapterIndex + 1).takeIf { it < chapterCount }
    val pages = pageUi.displayPageCount
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChapterTextAction(
                label = "上一章",
                enabled = previous != null,
                color = scheme.onSurface,
                onClick = { previous?.let(onGotoChapter) },
            )
            if (pages == 1 && pageUi.pendingChapterProgress == null) {
                Text(
                    "本章 1 页",
                    style = MiuixTheme.textStyles.body2,
                    color = scheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f),
                )
            } else {
                AppSlider(
                    value = pageUi.pendingChapterProgress
                        ?: if (pages > 1) pageUi.displayPageIndex.toFloat() / (pages - 1) else 0f,
                    onValueChange = onSeekPercent,
                    onValueChangeFinished = onSeekFinished,
                    label = "章内进度",
                    enabled = pages > 1 || pageUi.pendingChapterProgress != null,
                    activeColor = scheme.primary,
                    height = Dimens.sliderCompact,
                    modifier = Modifier.weight(1f).padding(horizontal = Dimens.gapS),
                )
            }
            ChapterTextAction(
                label = "下一章",
                enabled = next != null,
                color = scheme.onSurface,
                onClick = { next?.let(onGotoChapter) },
            )
        }
        Text(
            progressLabel(pageUi, chapterCount),
            style = MiuixTheme.textStyles.footnote1,
            color = scheme.onSurfaceVariantSummary,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = Dimens.gapXS),
        )
    }
}

private fun progressLabel(page: ReaderPageUi, chapterCount: Int): String = buildString {
    if (page.pendingChapterProgress == null && page.displayPageCount > 1) {
        append("本章 ${page.displayPageIndex + 1} / ${page.displayPageCount} 页 · ")
    }
    append("全书 ${"%.1f".format(bookProgressPercent(page, chapterCount))}%")
}

/**
 * 底部操作条。图标配上文字：从前是四个光秃秃的图标，新用户得挨个点了才知道是什么。
 *
 * 四个动作同一种样式（图标在上、字在下）、平分宽度。曾把「设置」做成实心主按钮突出它，可那是
 * 图标在左、字在右的另一种排法，一排四个里只有它横着，看着像拼错了 —— 宁可四个一样。
 * 本地书的换源保留占位并禁用，位置不跳。
 */
@Composable
private fun MenuActions(
    session: ReaderSessionUi,
    readAloudEnabled: Boolean,
    onShowToc: () -> Unit,
    onSearchSources: () -> Unit,
    onReadAloud: () -> Unit,
    onShowSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BarAction(
            icon = AppIcons.ListView,
            label = "目录",
            onClick = { UsageLog.event("ui.click", "action" to "reader.toc"); onShowToc() },
            modifier = Modifier.weight(1f),
        )
        BarAction(
            icon = AppIcons.Replace,
            label = "换源",
            onClick = { UsageLog.event("ui.click", "action" to "reader.source"); onSearchSources() },
            enabled = session.isNetBook,
            modifier = Modifier.weight(1f),
        )
        BarAction(
            icon = AppIcons.VolumeUp,
            label = "朗读",
            onClick = { UsageLog.event("ui.click", "action" to "reader.read_aloud"); onReadAloud() },
            enabled = readAloudEnabled,
            modifier = Modifier.weight(1f),
        )
        BarAction(
            icon = AppIcons.Tune,
            label = "设置",
            onClick = { UsageLog.event("ui.click", "action" to "reader.settings"); onShowSettings() },
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 操作条上的一个动作：图标在上、字在下（[IconLabelButton]，多选态的底部操作条也是它）。四格均分整条宽，左右不再加内边距。
 *
 * 四个图标都取 Miuix 图标集（目录 ListView、换源 Replace、朗读 VolumeUp、设置 Tune）：
 * 同一排里混两套线宽一眼就看得出，所以要换就整排一起换。
 */
@Composable
private fun BarAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    IconLabelButton(
        icon = icon,
        label = label,
        onClick = onClick,
        contentColor = LocalContentColor.current,
        modifier = modifier,
        enabled = enabled,
        contentPadding = PaddingValues(vertical = Dimens.gapXS),
    )
}

// ---------- 阅读设置面板 ----------

private val LINE_SPACING_OPTIONS = listOf(
    "紧凑" to 1.4f,
    "标准" to 1.6f,
    "宽松" to 1.9f,
)

/** 段与段之间的空（em，按正文字号算）。0 = 段落之间只靠首行缩进区分 */
private val PARA_SPACING_OPTIONS = listOf(
    "无" to 0f,
    "紧凑" to 0.3f,
    "标准" to 0.6f,
    "宽松" to 1.0f,
)

/** 首行缩进（字），「无」使正文段首顶格。 */
private val INDENT_OPTIONS = listOf(
    "无" to 0f,
    "1 字" to 1f,
    "2 字" to 2f,
)

/** 章节标题相对正文的倍数。1.0 = 与正文同大（有人不喜欢标题占地方） */
private val TITLE_SCALE_OPTIONS = listOf(
    "小" to 1.0f,
    "标准" to 1.4f,
    "大" to 1.8f,
)

/** 章节标题上方留白（dp）。0 = 标题直接贴着正文顶 */
private val TITLE_TOP_OPTIONS = listOf(
    "无" to 0f,
    "小" to 12f,
    "标准" to 24f,
    "大" to 48f,
)

/**
 * 阅读设置面板：一级页 + 三个二级页（排版 / 翻页 / 更多），**全在这一个面板里**。
 *
 * - **一级页**放最常调、要边看边调的：亮度、字号、行距、纸张、字体，一屏放下；底下三个入口进二级页（见 [MainPage]）。
 *   从前是四个页签：页签只是把设置分成四堆，最常调的和一年调一次的都得先挑对页签；「排版」「版式」两个近义词更是猜不出哪页放什么。
 * - **二级页**整页从右推进来（[SheetPages]，和整页转场同一套几何，侧滑返回跟手），第一行是它自己的标题行：
 *   左边 ‹ 返回、中间页名（[SheetPageHeader]），系统返回键也是先回一级。
 *   二级页还在这个面板里、正文照样露在上面 —— 段距、边距这些细节也是边调边看，不用进单独的设置页。
 * - **面板定高**：各页铺满同一个定高的容器，二级页 = 标题行 + 内容，进出二级页面板总高不变、不跳。
 * - **拖滑块时面板让开**（[dragging]）：手按在字号或亮度滑轨上拖起来，面板底色、拖动条和别的设置项一起淡掉，
 *   只剩手上那一条浮在原位，整屏正文都是预览；松手回来。HyperOS 控制中心拖亮度就是这样。
 *
 * 层次靠三档色阶拉开（见 ReaderThemeScope）：面板本身与纸面差一档（[readerOverlayColor]），
 * 设置项收进分组卡（[ReaderGroup]，[readerCardColor]），紧凑选项的选中项用随纸色的淡强调底。
 *
 * **只占半屏、不压暗正文**：调排版要看得见效果。从前面板固定 560dp 高、底下还压着一层黑，
 * 改行距字距时正文被盖住大半，纸色和亮度隔着蒙层更是没法判断。现在上面露出来的正文就是实时预览。
 */
@Composable
private fun TypographyPanel(
    page: SettingsPage,
    onOpen: (SettingsPage) -> Unit,
    dragging: SettingsSlider?,
    onDragging: (SettingsSlider?) -> Unit,
    shown: Float,
    pageBackdrop: LayerBackdrop?,
    settings: ReaderSettings,
    isNetBook: Boolean,
    onUpdate: (ReaderSettings) -> Unit,
    onPreview: (ReaderSettings) -> Unit,
    onCommit: () -> Unit,
    onSelectPaper: (String) -> Unit,
    onPaperColorChange: (ReaderTheme) -> Unit,
    textSelectionEnabled: Boolean,
    onTextSelectionChange: (Boolean) -> Unit,
    onSimplifiedChineseChange: (Boolean) -> Unit,
    orientation: ReaderOrientationSetting,
    typography: TypographyActions,
) {
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    // 字体和导入共用一行后，限高内就能放下常用项和页签。各页等高，切换时正文预览留在原位。
    val pageHeight = (windowHeight * PANEL_HEIGHT_FRACTION + Dimens.touchTarget).coerceAtMost(Dimens.sheetListMaxHeight)
    val back = { onOpen(SettingsPage.Main) }
    // SheetPages 会卸下被替换的页，两个长页各自保留滚动位置。
    val typesetScroll = rememberLazyListState()
    val moreScroll = rememberLazyListState()

    val bottomInset = sheetBottomInset()
    Column(
        Modifier
            .fillMaxWidth()
            .height(pageHeight + bottomInset),
    ) {
        val overlay = readerOverlayColor()
        val glassActive = LocalPopupGlass.current != null
        val fadeBackground = if (glassActive) null else overlay
        SheetPages(
            page = page,
            root = SettingsPage.Main,
            onBack = back,
            background = overlay,
            modifier = Modifier.fillMaxWidth().weight(1f),
        ) { current ->
            Column(Modifier.fillMaxSize()) {
                current.title?.let { title ->
                    Box(Modifier.fillMaxWidth()) {
                        SheetPageHeader(title, onBack = back)
                        if (current == SettingsPage.Typeset) {
                            AppTextButton(
                                if (typography.bookLayoutEnabled) "重置本书" else "重置通用",
                                onClick = { typography.onAdjust { resetTypography() } },
                                modifier = Modifier.align(Alignment.CenterEnd),
                            )
                        }
                    }
                }
                val viewport = Modifier.fillMaxWidth().weight(1f)
                val margin = cardMargin()
                if (current == SettingsPage.Typeset || current == SettingsPage.More) {
                    val scroll = if (current == SettingsPage.Typeset) typesetScroll else moreScroll
                    LazyColumn(
                        modifier = viewport.settingsFade(scroll, fadeBackground).pageScroll(),
                        state = scroll,
                        contentPadding = PaddingValues(start = margin, end = margin, top = Dimens.gapS, bottom = Dimens.gapM),
                        verticalArrangement = Arrangement.spacedBy(Dimens.gapM),
                        overscrollEffect = null,
                    ) {
                        if (current == SettingsPage.Typeset) {
                            typesetTab(settings, typography)
                        } else {
                            moreTab(
                                settings, isNetBook, onUpdate, typography.onAdjust,
                                textSelectionEnabled, onTextSelectionChange, onSimplifiedChineseChange, orientation,
                            )
                        }
                    }
                } else {
                    val scroll = rememberScrollState()
                    Column(
                        viewport.settingsFade(scroll, if (current == SettingsPage.Main) null else fadeBackground).pageScroll()
                            .verticalScroll(scroll, overscrollEffect = null)
                            .padding(horizontal = margin)
                            .padding(
                                top = if (current == SettingsPage.Main) 0.dp else Dimens.gapS,
                                bottom = if (current == SettingsPage.Main) Dimens.gapXS else Dimens.gapM,
                            ),
                        verticalArrangement = Arrangement.spacedBy(Dimens.gapM),
                    ) {
                        if (current == SettingsPage.Main) {
                            MainPage(
                                settings = settings,
                                onUpdate = onUpdate,
                                onPreview = onPreview,
                                onCommit = onCommit,
                                onSelectPaper = onSelectPaper,
                                onPaperColorChange = onPaperColorChange,
                                typography = typography,
                                dragging = dragging,
                                onDragging = onDragging,
                                shown = shown,
                                pageBackdrop = pageBackdrop,
                            )
                        } else {
                            FlipTab(settings, onUpdate)
                        }
                    }
                }
            }
        }
        SettingsTabs(
            page = page,
            onOpen = onOpen,
            shown = shown,
            enabled = dragging == null,
            modifier = Modifier.padding(
                start = cardMargin(), end = cardMargin(), top = Dimens.gapXS,
                bottom = Dimens.gapS + bottomInset,
            ),
        )
    }
}

/**
 * 二级页视口在标题下，已越过玻璃带，可直接叠两条面板色渐变。
 * 常用页上沿有玻璃，拖动时还会露出正文，保留隔离的透明蒙版。
 */
private fun Modifier.settingsFade(scroll: ScrollableState, background: Color?): Modifier {
    val opaque = background?.alpha == 1f
    val viewport = if (opaque) this else graphicsLayer {
        compositingStrategy = if (scroll.canScrollBackward || scroll.canScrollForward) {
            CompositingStrategy.Offscreen
        } else {
            CompositingStrategy.Auto
        }
    }
    return viewport.drawWithCache {
        val height = Dimens.gapL.toPx().coerceAtMost(size.height / 2f)
        val strip = Size(size.width, height)
        val bottom = Offset(0f, size.height - height)
        val mode = if (opaque) BlendMode.SrcOver else BlendMode.DstIn
        val edge = background?.takeIf { opaque } ?: Color.Transparent
        val inside = if (opaque) edge.copy(alpha = 0f) else Color.Black
        val topFade = Brush.verticalGradient(listOf(edge, inside), endY = height)
        val bottomFade = Brush.verticalGradient(listOf(inside, edge), startY = bottom.y, endY = size.height)
        onDrawWithContent {
            drawContent()
            if (height > 0f && scroll.canScrollBackward) drawRect(topFade, size = strip, blendMode = mode)
            if (height > 0f && scroll.canScrollForward) drawRect(bottomFade, bottom, strip, blendMode = mode)
        }
    }
}

/**
 * 设置面板里的一张分组卡：标题在卡外，用次要文字色（不跟选中态抢强调色）；内容在卡里（底色见 [readerCardColor]）。
 * 卡内的行自己带内边距（[ReaderRow] / [ReaderBlock] / 分组 [SwitchRow]），首末行的按压反馈贴合 [SettingCard] 的边缘。
 *
 * @param trailing 标题行尾的文字按钮（如「存为方案」），按钮的字右边对齐卡里的字
 * @param color 卡片底色。只有一级页会换：拖着字号 / 亮度时卡片淡掉（见 [MainPage]）
 */
@Composable
internal fun ReaderGroup(
    title: String? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    color: Color = LocalPopupGlass.current?.innerCardColor ?: readerCardColor(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column {
        if (title != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(
                        start = Dimens.listHorizontal,
                        end = if (trailing != null) Dimens.listHorizontal - Dimens.gapM else Dimens.listHorizontal,
                        bottom = if (trailing != null) 0.dp else Dimens.gapS,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MiuixTheme.textStyles.body2,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                trailing?.invoke(this)
            }
        }
        val card = rememberReaderControls(onCard = true)
        MiuixTheme(colors = card, textStyles = MiuixTheme.textStyles) {
            CompositionLocalProvider(LocalContentColor provides card.onSurface) {
                SettingCard(color = color, content = content)
            }
        }
    }
}

/** Miuix 会原地更新 Colors，预览新纸色时还要跟踪各颜色槽位的变化。 */
@Composable
private fun rememberReaderControls(onCard: Boolean): Colors {
    val colors = MiuixTheme.colorScheme
    return remember(colors, onCard) { derivedStateOf { colors.readerControls(onCard) } }.value
}

/** 纸色标题和调整配色同一行，行尾动作与下方的「导入字体」对齐。 */
@Composable
private fun ReaderCardSectionHeader(
    title: String,
    actions: @Composable RowScope.() -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.touchTarget)
            .padding(start = Dimens.listHorizontal, end = Dimens.listHorizontal - Dimens.gapM),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MiuixTheme.textStyles.body2,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        actions()
    }
}

/**
 * 卡里一行：标签在左、控件在右；放不下就退成标签在上、控件在下。
 *
 * 从前每一项都是「一行小标题 + 一排 chip」上下摞着：高度翻倍，眼睛还得在标题和选项之间来回跳。
 * 分段按钮按 [slots] 个触控目标宽估算，随字号放大。给行距读数留足一列，切换预设时选项不会跳动。
 */
@Composable
internal fun ReaderRow(
    label: String,
    slots: Int,
    verticalPadding: Dp = Dimens.gapS,
    horizontalPadding: Dp = Dimens.listHorizontal,
    labelValue: String? = null,
    content: @Composable () -> Unit,
) {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    ReaderControlRow(
        label, labelValue, verticalPadding, horizontalPadding,
        labelWidth = Dimens.settingLabelWidth * scale,
        controlWidth = Dimens.touchTarget * slots * scale,
        content = content,
    )
}

@Composable
private fun ReaderControlRow(
    label: String,
    labelValue: String?,
    verticalPadding: Dp,
    horizontalPadding: Dp,
    labelWidth: Dp,
    controlWidth: Dp,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
    ) {
        val labelText: @Composable (Modifier) -> Unit = { m ->
            Row(m.semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
                Text(label, style = MiuixTheme.textStyles.body2, modifier = Modifier.alignByBaseline())
                if (labelValue != null) {
                    Text(
                        labelValue,
                        modifier = Modifier.alignByBaseline(),
                        style = MiuixTheme.textStyles.body2,
                        fontWeight = FontWeight.Medium,
                        color = LocalPopupGlass.current?.readablePrimary ?: MiuixTheme.colorScheme.primary,
                    )
                }
            }
        }
        val available = maxWidth - controlWidth
        if (available >= labelWidth) {
            val width = Dimens.settingLabelWidth.coerceIn(labelWidth, available)
            Row(verticalAlignment = Alignment.CenterVertically) {
                labelText(Modifier.width(width))
                Box(Modifier.weight(1f)) { content() }
            }
        } else {
            Column(Modifier.padding(vertical = Dimens.gapXS), verticalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
                labelText(Modifier)
                content()
            }
        }
    }
}

/** 卡里没有标签的一整块（chip 条、九宫格、色板），左右与 [ReaderRow] 同一个内缩 */
@Composable
private fun ReaderBlock(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimens.listHorizontal, vertical = Dimens.gapS),
    ) { content() }
}

/** 几档里选一档：标签 + 分段按钮。档位值是浮点，按 [tolerance] 认当前在哪一档 */
@Composable
private fun SegmentRow(
    label: String,
    options: List<Pair<String, Float>>,
    value: Float,
    tolerance: Float,
    verticalPadding: Dp = Dimens.gapS,
    customValue: String? = null,
    onSelect: (Float) -> Unit,
) {
    val selected = options.indexOfFirst { kotlin.math.abs(it.second - value) < tolerance }
    ReaderRow(
        label, slots = options.size, verticalPadding = verticalPadding,
        labelValue = customValue.takeIf { selected < 0 },
    ) {
        SegmentedChoice(
            compact = true,
            options = options.map { it.first },
            selectedIndex = selected,
            onSelect = { onSelect(options[it].second) },
        )
    }
}

/**
 * 常用页：亮度、字号、行距和纸张、字体分成两组。
 *
 * - 第一张卡：亮度、字号两条**拉满宽的滑轨**（[BrightnessRow]、[FontSizeRow]）+ 行距。
 * - 第二张卡：纸张色板 + 字体条，都是一点就换（字体条见 [FontSection]）。
 * - 页签固定在滚动区下方（[SettingsTabs]）。
 *
 * [dragging] 不为 null（手正拖着某条滑轨）时，别的一概淡掉、卡片底色也淡掉，只有那一行自己铺一块卡片底、浮在原位。
 * [onPreview] / [onCommit]：连续拖动的滑块拖着时只预览、松手才落库（见 ReaderViewModel.previewSettings）；点一下就定的项走 [onUpdate]。
 */
@Composable
private fun MainPage(
    settings: ReaderSettings,
    onUpdate: (ReaderSettings) -> Unit,
    onPreview: (ReaderSettings) -> Unit,
    onCommit: () -> Unit,
    onSelectPaper: (String) -> Unit,
    onPaperColorChange: (ReaderTheme) -> Unit,
    typography: TypographyActions,
    dragging: SettingsSlider?,
    onDragging: (SettingsSlider?) -> Unit,
    shown: Float,
    pageBackdrop: LayerBackdrop?,
) {
    // 松手后 dragging 立刻变回 null，面板却还在淡回来：留住刚才拖的是哪一条，淡回来的这段它别跟着闪没
    var active by remember { mutableStateOf<SettingsSlider?>(null) }
    if (dragging != null && active != dragging) active = dragging
    val solidCard = readerCardColor()
    val card = LocalPopupGlass.current?.innerCardColor ?: solidCard
    val paperColor = Color(settings.theme.background)
    val inkColor = Color(settings.theme.textColor)
    val darkPaper = settings.theme.isDark
    ReaderGroup(color = card.copy(alpha = card.alpha * shown)) {
        ReaderSettingsSlider(pageBackdrop, paperColor, inkColor, solidCard, shown, active == SettingsSlider.Brightness, darkPaper) {
            BrightnessRow(
                settings = settings,
                onPreview = onPreview,
                onCommit = onCommit,
                onDragging = { onDragging(if (it) SettingsSlider.Brightness else null) },
            )
        }
        ReaderSettingsSlider(pageBackdrop, paperColor, inkColor, solidCard, shown, active == SettingsSlider.FontSize, darkPaper) {
            FontSizeRow(
                settings = settings,
                onAdjust = typography.onAdjust,
                onPreview = onPreview,
                onCommit = onCommit,
                onDragging = { onDragging(if (it) SettingsSlider.FontSize else null) },
            )
        }
        Box(Modifier.alpha(shown)) {
            // 排版页能微调到预设之间。此时保留真实读数，不把最近的一档当成选中项。
            SegmentRow(
                "行距", LINE_SPACING_OPTIONS, settings.lineSpacingMult, 0.001f,
                verticalPadding = Dimens.gapXS,
                customValue = String.format(LocalLocale.current.platformLocale, "%.2f×", settings.lineSpacingMult),
            ) {
                typography.onAdjust { copy(lineSpacingMult = it) }
            }
        }
    }

    // 纸张和字体同一张卡：都是「点一下就换、当场看效果」的，不用两个小标题各占一行
    Box(Modifier.alpha(shown)) {
        ReaderGroup {
            Column(Modifier.padding(bottom = Dimens.gapXS)) {
                val theme = settings.theme
                val basePreset = theme.basePaperPreset
                ReaderCardSectionHeader("纸色") {
                    if (basePreset != null && theme != basePreset) {
                        AppTextButton("恢复默认", onClick = { onPaperColorChange(basePreset) })
                    }
                    if (basePreset != null || theme.id == ReaderTheme.CUSTOM_ID) {
                        PaperColorEditor(
                            theme = theme,
                            onChange = onPaperColorChange,
                        )
                    }
                }
                ThemeSwatches(settings, onSelectPaper)
                HorizontalDivider(
                    Modifier.padding(start = Dimens.listHorizontal, end = Dimens.listHorizontal, top = Dimens.gapS),
                )
                FontSection(
                    settings = settings,
                    actions = typography,
                    onSelect = { onUpdate(settings.copy(fontId = it)) },
                )
            }
        }
    }

}

/** 两条滑轨共用起止位置。太阳图标和字号按钮各占一格，行尾按「系统」胶囊的字宽预留。 */
@Composable
private fun SettingsSliderRow(
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    readout: @Composable () -> Unit,
    slider: @Composable RowScope.() -> Unit,
) {
    val labelSize = MiuixTheme.textStyles.body2.fontSize
    val readoutWidth = with(LocalDensity.current) { labelSize.toDp() * 2 } + Dimens.gapM * 2
    Row(
        Modifier.fillMaxWidth().padding(start = Dimens.gapS, end = Dimens.listHorizontal, top = Dimens.gapXS),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(Dimens.touchTarget), contentAlignment = Alignment.Center) { leading() }
        slider()
        Box(Modifier.size(Dimens.touchTarget), contentAlignment = Alignment.Center) { trailing() }
        Box(Modifier.widthIn(min = readoutWidth), contentAlignment = Alignment.Center) { readout() }
    }
}

/**
 * 亮度：小太阳 · 滑轨 · 大太阳 · 「系统」。
 *
 * - 两头的太阳就是标签（不再占一列 80dp 的「亮度」），滑轨因此拉满整行，同样一拖调得更细。图标只是标签，不可点。
 * - 跟随系统时滑轨照样能拖，一拖就接管（「系统」自动熄掉）；从前跟随系统时滑轨是禁用的，得先点掉「系统」才拖得动，
 *   而禁用的滑轨看着和能拖的差不多，拖了没反应。跟随系统时滑轨换成禁用色，表示它此刻不管事，
 *   位置停在系统此刻的亮度上（[systemBrightnessLevel]）—— 一拖从那儿接手，不会先跳到一半亮度。
 * - 再点「系统」切回手动时回到这次面板里最后拖到的位置。
 */
@Composable
private fun BrightnessRow(
    settings: ReaderSettings,
    onPreview: (ReaderSettings) -> Unit,
    onCommit: () -> Unit,
    onDragging: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val following = settings.brightnessOverride == null
    var systemLevel by remember(context, following) {
        mutableFloatStateOf(settings.brightnessOverride ?: systemBrightnessLevel(context) ?: HALF_BRIGHTNESS)
    }
    DisposableEffect(context, following) {
        if (!following) return@DisposableEffect onDispose { }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                systemBrightnessLevel(context)?.let { systemLevel = it }
            }
        }
        val resolver = context.contentResolver
        resolver.registerContentObserver(Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, observer)
        onDispose { resolver.unregisterContentObserver(observer) }
    }
    var manual by remember { mutableFloatStateOf(settings.brightnessOverride ?: systemLevel) }
    val scheme = MiuixTheme.colorScheme
    SettingsSliderRow(
        leading = { Icon(AppIcons.Brightness, contentDescription = null, modifier = Modifier.size(Dimens.iconSm)) },
        trailing = { Icon(AppIcons.Brightness, contentDescription = null, modifier = Modifier.size(Dimens.iconMd)) },
        readout = {
            AppFilterChip(
                selected = following,
                onClick = {
                    // 先解除窗口亮度覆盖，再保存，和拖动亮度走同一条预览路径。
                    onPreview(settings.copy(brightnessOverride = if (following) manual else null))
                    onCommit()
                },
                label = "系统",
            )
        },
    ) {
        AppSlider(
            value = settings.brightnessOverride ?: systemLevel,
            onValueChange = { v ->
                manual = v.coerceIn(MIN_BRIGHTNESS, 1f)
                onPreview(settings.copy(brightnessOverride = manual))
            },
            onValueChangeFinished = onCommit,
            label = "亮度",
            activeColor = if (following) scheme.disabledPrimarySlider else null,
            inactiveColor = if (following) scheme.disabledSecondary else null,
            modifier = Modifier
                .weight(1f)
                .reportDragging(onDragging),
        )
    }
}

/**
 * 字号：小 A · 分档滑轨 · 大 A · 当前字号。
 *
 * 从 16 调到 24 一拖就到（每过一档轻震一下，旁边的数字跟着变）。要微调就点两头的 A，一次一档，
 * 到头（[ReaderSettings.FONT_SIZE_MIN] / [ReaderSettings.FONT_SIZE_MAX]）的那一头变灰。
 * 拖着时每过一档预览一次（正文重排一次），松手落盘 —— 和亮度滑轨一样不在拖动中写 DataStore。
 * 「A」读屏只会念成「A」，两头补上说清用途的名字。
 */
@Composable
private fun FontSizeRow(
    settings: ReaderSettings,
    onAdjust: (ReaderSettings.() -> ReaderSettings) -> Unit,
    onPreview: (ReaderSettings) -> Unit,
    onCommit: () -> Unit,
    onDragging: (Boolean) -> Unit,
) {
    val min = ReaderSettings.FONT_SIZE_MIN
    val max = ReaderSettings.FONT_SIZE_MAX
    val step = ReaderSettings.FONT_SIZE_STEP
    var pendingSize by remember { mutableStateOf<Float?>(null) }
    val size = pendingSize ?: settings.fontSizeSp
    val previewSize by rememberUpdatedState<(Float) -> Unit> { sp ->
        onPreview(settings.copy(fontSizeSp = sp))
    }
    LaunchedEffect(Unit) {
        // 滑杆立即跟手。分页合并快速经过的档位，松手时再同步提交最后一档。
        snapshotFlow { pendingSize }.filterNotNull().collect { sp ->
            previewSize(sp)
            delay(FONT_PREVIEW_INTERVAL_MS)
        }
    }
    SettingsSliderRow(
        leading = {
            FontSizeEnd(
                text = "A",
                style = MiuixTheme.textStyles.footnote1,
                description = "字号减小",
                enabled = size > min,
                onClick = { onAdjust { copy(fontSizeSp = (fontSizeSp - step).coerceAtLeast(min)) } },
            )
        },
        trailing = {
            FontSizeEnd(
                text = "A",
                style = MiuixTheme.textStyles.title3,
                description = "字号增大",
                enabled = size < max,
                onClick = { onAdjust { copy(fontSizeSp = (fontSizeSp + step).coerceAtMost(max)) } },
            )
        },
        readout = {
            Text(
                size.toString().removeSuffix(".0"),
                modifier = Modifier.clearAndSetSemantics {},
                style = MiuixTheme.textStyles.body1.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Medium,
            )
        },
    ) {
        AppSlider(
            value = size,
            valueRange = min..max,
            steps = ((max - min) / step).toInt() - 1,
            onValueChange = { v ->
                pendingSize = (v / step).roundToInt() * step
            },
            onValueChangeFinished = {
                pendingSize?.let(previewSize)
                onCommit()
                pendingSize = null
            },
            label = "字号",
            hapticEffect = SliderDefaults.SliderHapticEffect.Step,
            modifier = Modifier
                .weight(1f)
                .reportDragging(onDragging),
        )
    }
}

private const val FONT_PREVIEW_INTERVAL_MS = 48L

/** 排版微调按钮：带读屏标签，并保留完整触控区域。 */
@Composable
private fun FontSizeEnd(
    text: String,
    style: TextStyle,
    description: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val color = MiuixTheme.colorScheme.onSurface
    Box(
        Modifier
            .size(Dimens.touchTarget)
            .squircleClip(AppShapes.radiusMedium)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = style,
            fontWeight = FontWeight.Medium,
            color = if (enabled) color else color.copy(alpha = color.alpha * DISABLED_CONTENT_ALPHA),
        )
    }
}

/**
 * 页签固定在面板底部，切换时只推进上方内容。
 */
@Composable
private fun SettingsTabs(
    page: SettingsPage,
    onOpen: (SettingsPage) -> Unit,
    shown: Float,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val pages = SettingsPage.entries
    Column(modifier.alpha(shown).fillMaxWidth()) {
        HorizontalDivider()
        AppTextTabs(
            labels = pages.map { it.title ?: "常用" },
            selectedIndex = page.ordinal,
            onSelect = { onOpen(pages[it]) },
            fillWidth = true,
            enabled = enabled,
        )
    }
}

/**
 * 手指按在这条滑轨上、**真拖起来**（过了 touch slop）时报 true，抬手报 false；只点一下不报 —— 点按不该让整个面板闪一下。
 * 只在 Initial 阶段旁观、不消费，滑轨自己的拖动照常。被掐（面板收起）时也报一次 false，别把面板留在「让开」的样子。
 */
@Composable
private fun Modifier.reportDragging(onDragging: (Boolean) -> Unit): Modifier {
    val latest by rememberUpdatedState(onDragging)
    return pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var dragging = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                        .firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) break
                    if (!dragging && (change.position - down.position).getDistance() > viewConfiguration.touchSlop) {
                        dragging = true
                        latest(true)
                    }
                }
            } finally {
                if (dragging) latest(false)
            }
        }
    }
}

private fun LazyListScope.settingsGroup(
    title: String,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    item(key = title) { ReaderGroup(title, trailing = trailing, content = content) }
}

private fun pageInfoBarSummary(
    enabled: Boolean,
    left: PageInfoItem,
    right: PageInfoItem,
    hiddenSummary: String,
): String {
    if (!enabled) return hiddenSummary
    val parts = listOf(left, right).filter { it != PageInfoItem.NONE }.map { it.label }
    return if (parts.isEmpty()) "左右均为空，已自动隐藏" else parts.joinToString(" · ")
}

/**
 * 排版页（二级）：先确认作用范围和方案，再按正文、段落、页面边距和章标题微调。
 */
private fun LazyListScope.typesetTab(
    settings: ReaderSettings,
    typography: TypographyActions,
) {
    val onAdjust = typography.onAdjust
    item(key = "排版方案") {
        var schemesExpanded by rememberSaveable { mutableStateOf(false) }
        val currentScheme = typography.schemes.firstOrNull { it.matches(settings) }
        ReaderGroup {
            ReaderRow("排版范围", slots = 2, verticalPadding = Dimens.gapXS) {
                SegmentedChoice(
                    compact = true,
                    options = listOf("通用", "仅本书"),
                    selectedIndex = if (typography.bookLayoutEnabled) 1 else 0,
                    onSelect = { index ->
                        val bookOnly = index == 1
                        if (bookOnly != typography.bookLayoutEnabled) typography.onSetBookLayoutEnabled(bookOnly)
                    },
                )
            }
            SettingRow(
                title = "排版方案",
                trailing = {
                    Row(
                        Modifier.semantics { stateDescription = if (schemesExpanded) "已展开" else "已收起" },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                    ) {
                        val color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                        Text(
                            currentScheme?.name ?: "自定义",
                            modifier = Modifier.weight(1f, fill = false),
                            style = MiuixTheme.textStyles.body2,
                            color = color,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            AppIcons.ArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(Dimens.iconMd).graphicsLayer { rotationZ = if (schemesExpanded) -90f else 90f },
                            tint = color,
                        )
                    }
                },
                onClick = { schemesExpanded = !schemesExpanded },
                position = SettingGroupPosition.Last,
            )
        }
        AnimatedVisibility(visible = schemesExpanded, enter = expandEnter(), exit = expandExit()) {
            Box(Modifier.padding(top = Dimens.gapM)) { LayoutSchemeSection(settings, typography) }
        }
    }

    settingsGroup("正文") {
        LayoutNumberRow(
            "字号", settings, onAdjust, ReaderSettings::fontSizeSp,
            ReaderSettings.FONT_SIZE_MIN..ReaderSettings.FONT_SIZE_MAX, ReaderSettings.FONT_SIZE_STEP, "sp", 1,
        ) { copy(fontSizeSp = it) }
        LayoutNumberRow("行距", settings, onAdjust, ReaderSettings::lineSpacingMult, 1.2f..2.2f, 0.05f, "倍", 2) {
            copy(lineSpacingMult = it)
        }

        val fileFont = ReaderSettings.isFileFont(settings.fontId)
        val weights = if (fileFont) {
            listOf(ReaderSettings.FONT_WEIGHT_NORMAL, ReaderSettings.FONT_WEIGHT_BOLD)
        } else {
            ReaderSettings.BODY_FONT_WEIGHTS.sorted()
        }
        ReaderRow("字重", slots = weights.size, verticalPadding = Dimens.gapXS) {
            SegmentedChoice(
                compact = true,
                options = if (fileFont) listOf("常规", "偏粗") else listOf("偏细", "常规", "偏粗"),
                selectedIndex = weights.indexOf(settings.bodyFontWeight).takeIf { it >= 0 }
                    ?: weights.indexOf(ReaderSettings.FONT_WEIGHT_NORMAL),
                onSelect = { index -> onAdjust { copy(bodyFontWeight = weights[index]) } },
            )
        }
        LayoutNumberRow("字距", settings, onAdjust, ReaderSettings::letterSpacingEm, 0f..0.15f, 0.01f, "em", 2) {
            copy(letterSpacingEm = it)
        }
    }

    settingsGroup("段落") {
        SegmentRow("段距", PARA_SPACING_OPTIONS, settings.paragraphSpacingEm, 0.05f) {
            onAdjust { copy(paragraphSpacingEm = it) }
        }
        SegmentRow("首行缩进", INDENT_OPTIONS, settings.firstLineIndentEm, 0.05f) {
            onAdjust { copy(firstLineIndentEm = it) }
        }
        SwitchRow(
            compact = true,
            title = "两端对齐",
            subtitle = "正文按两侧边距对齐，段落末行自然留白",
            checked = settings.justify,
            onCheckedChange = { onAdjust { copy(justify = it) } },
            position = SettingGroupPosition.Last,
        )
    }

    settingsGroup("页面边距") {
        LayoutNumberRow("头部留白", settings, onAdjust, ReaderSettings::effectiveHeaderTopSpacingDp, -48f..48f, 1f, "dp") {
            copy(headerTopSpacingDp = it)
        }
        LayoutNumberRow("下边距", settings, onAdjust, ReaderSettings::marginVerticalDp, 0f..48f, 1f, "dp") {
            copy(marginVerticalDp = it)
        }
        LayoutNumberRow("左右边距", settings, onAdjust, ReaderSettings::marginHorizontalDp, 8f..48f, 1f, "dp") {
            copy(marginHorizontalDp = it)
        }
        ReaderBlock {
            Text(
                "关闭页眉和系统状态栏时，负的头部留白可能使摄像头挖孔遮住正文。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }

    settingsGroup("章标题") {
        SegmentRow("字号", TITLE_SCALE_OPTIONS, settings.titleScale, 0.05f) {
            onAdjust { copy(titleScale = it) }
        }
        SegmentRow("上间距", TITLE_TOP_OPTIONS, settings.effectiveTitleTopSpacingDp, 1f) {
            onAdjust { copy(titleTopSpacingDp = it) }
        }
    }

}

internal fun ReaderSettings.resetTypography(): ReaderSettings {
    val defaults = ReaderSettings()
    return copy(
        fontSizeSp = defaults.fontSizeSp,
        bodyFontWeight = defaults.bodyFontWeight,
        lineSpacingMult = defaults.lineSpacingMult,
        paragraphSpacingEm = defaults.paragraphSpacingEm,
        firstLineIndentEm = defaults.firstLineIndentEm,
        justify = defaults.justify,
        titleScale = defaults.titleScale,
        letterSpacingEm = defaults.letterSpacingEm,
        headerTopSpacingDp = defaults.headerTopSpacingDp,
        titleTopSpacingDp = defaults.titleTopSpacingDp,
        marginVerticalDp = defaults.marginVerticalDp,
        marginHorizontalDp = defaults.marginHorizontalDp,
    )
}

@Composable
private fun LayoutNumberRow(
    label: String,
    settings: ReaderSettings,
    onAdjust: (ReaderSettings.() -> ReaderSettings) -> Unit,
    read: (ReaderSettings) -> Float,
    range: ClosedFloatingPointRange<Float>,
    step: Float,
    unit: String,
    decimals: Int = 0,
    write: ReaderSettings.(Float) -> ReaderSettings,
) {
    val value = read(settings)
    fun adjust(delta: Float) = onAdjust {
        val next = ((read(this) + delta) * 100).roundToInt() / 100f
        write(next.coerceIn(range.start, range.endInclusive))
    }
    // 加减键只占两个固定触控区。大字号下只放大标签和中间的数值，窄屏优先让出标签列的空白。
    val style = MiuixTheme.textStyles.body1
    val labelSize = MiuixTheme.textStyles.body2.fontSize
    val density = LocalDensity.current
    ReaderControlRow(
        label, labelValue = null, verticalPadding = 0.dp, horizontalPadding = Dimens.listHorizontal,
        labelWidth = with(density) { labelSize.toDp() * label.length } + Dimens.gapS,
        controlWidth = Dimens.touchTarget * 2 + with(density) { style.fontSize.toDp() * 4 },
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FontSizeEnd("−", style, "减小$label", value > range.start) { adjust(-step) }
            Text(
                text = String.format(LocalLocale.current.platformLocale, "%.${decimals}f %s", value, unit),
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                style = style,
            )
            FontSizeEnd("+", style, "增大$label", value < range.endInclusive) { adjust(step) }
        }
    }
}

@Composable
private fun FlipTab(
    settings: ReaderSettings,
    onUpdate: (ReaderSettings) -> Unit,
) {
    val scrollMode = settings.flipAnimation == FlipAnimation.SCROLL
    var zonesExpanded by rememberSaveable { mutableStateOf(false) }
    ReaderGroup {
        SpinnerSettingRow(
            title = "翻页方式",
            options = FlipAnimation.entries.map { PickerOption(it.name, it.label) },
            selectedId = settings.flipAnimation.name,
            onSelect = { option -> onUpdate(settings.copy(flipAnimation = FlipAnimation.valueOf(option.id))) },
            position = SettingGroupPosition.First,
            enablePopupBackdrop = false,
        )
        ReaderRow("宽屏排版", slots = WidePageMode.entries.size) {
            SegmentedChoice(
                compact = true,
                options = WidePageMode.entries.map { it.label },
                selectedIndex = WidePageMode.entries.indexOf(settings.widePageMode),
                onSelect = { idx -> onUpdate(settings.copy(widePageMode = WidePageMode.entries[idx])) },
            )
        }
        if (!scrollMode && settings.widePageMode != WidePageMode.SINGLE) {
            SwitchRow(
                compact = true,
                title = "双栏章末续接",
                subtitle = "章末单页时，右栏直接显示下一章开头",
                checked = settings.dualPageCrossChapter,
                onCheckedChange = { onUpdate(settings.copy(dualPageCrossChapter = it)) },
                position = SettingGroupPosition.Last,
            )
        }
        if (scrollMode) {
            Text(
                "滚动翻页在宽屏下始终保持单栏居中版心",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = Dimens.listHorizontal, vertical = Dimens.gapXS),
            )
        }
    }

    ReaderGroup("操作方式") {
        if (scrollMode) {
            SwitchRow(
                compact = true,
                title = "点击翻页",
                subtitle = "打开后按下面的点击区域翻页；默认关，点击只唤出菜单",
                checked = settings.scrollClickToFlip,
                onCheckedChange = { onUpdate(settings.copy(scrollClickToFlip = it)) },
                position = SettingGroupPosition.Alone,
            )
        } else {
            SettingRow(
                title = "点击区域",
                trailing = {
                    val scheme = MiuixTheme.colorScheme
                    Row(
                        Modifier.semantics { stateDescription = if (zonesExpanded) "已展开" else "已收起" },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
                    ) {
                        if (!zonesExpanded) TapZonePreview(settings.tapZones)
                        Text(
                            TapZones.Preset.entries.firstOrNull { it.zones == settings.tapZones }?.label ?: "自定义",
                            style = MiuixTheme.textStyles.body2,
                            color = scheme.onSurfaceVariantSummary,
                        )
                        Icon(
                            AppIcons.ArrowRight,
                            contentDescription = null,
                            modifier = Modifier.size(Dimens.iconMd).graphicsLayer { rotationZ = if (zonesExpanded) -90f else 90f },
                            tint = scheme.onSurfaceVariantSummary,
                        )
                    }
                },
                onClick = { zonesExpanded = !zonesExpanded },
                position = SettingGroupPosition.First,
            )
            if (zonesExpanded) {
                ReaderBlock { TapZoneEditor(settings.tapZones) { onUpdate(settings.copy(tapZones = it)) } }
            }
            SwitchRow(
                compact = true,
                title = "音量键翻页",
                checked = settings.volumeKeyFlip,
                onCheckedChange = { onUpdate(settings.copy(volumeKeyFlip = it)) },
                position = SettingGroupPosition.Middle,
            )
            SwitchRow(
                compact = true,
                title = "翻页震动",
                subtitle = "翻过一页时轻震一下。连续翻页会一直震，默认关",
                checked = settings.flipHaptic,
                onCheckedChange = { onUpdate(settings.copy(flipHaptic = it)) },
                position = SettingGroupPosition.Last,
            )
        }
    }

    if (scrollMode && settings.scrollClickToFlip) {
        ReaderGroup("点击区域") {
            ReaderBlock { TapZoneEditor(settings.tapZones) { onUpdate(settings.copy(tapZones = it)) } }
        }
    }

}

/**
 * 点击区域：上面一排预设，下面是代表整块阅读区的九宫格，点一格就在
 * 上一页 → 下一页 → 菜单 → 无动作 之间轮换。正中那格固定是菜单，画出来但不可点（见 [TapZones]）。
 *
 * 轮换而不是每格弹选择面板：编辑器本身就在底部面板里，再叠一层面板，关两次才回得到正文。
 * 四个状态靠格子里的字和底色区分，轮一圈就回来，点错了接着点即可。
 */
@Composable
private fun TapZoneEditor(zones: TapZones, onChange: (TapZones) -> Unit) {
    val presets = TapZones.Preset.entries
    val presetIndex = presets.indexOfFirst { it.zones == zones }
    Column {
        // 改过任何一格、跟哪个预设都对不上时，补一个选中的「自定义」，让人知道当前不是预设而不是什么都没选
        ChipRow(
            options = presets.map { it.label } + if (presetIndex < 0) listOf("自定义") else emptyList(),
            selectedIndex = if (presetIndex < 0) presets.size else presetIndex,
            onSelect = { i -> presets.getOrNull(i)?.let { onChange(it.zones) } },
        )
        Column(
            Modifier
                .fillMaxWidth()
                .padding(top = Dimens.gapS),
            verticalArrangement = Arrangement.spacedBy(Dimens.gapXS),
        ) {
            for (row in 0..2) {
                Row(horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
                    for (col in 0..2) {
                        val index = row * 3 + col
                        TapZoneCell(
                            action = zones.at(col, row),
                            position = TAP_ZONE_POSITIONS[index],
                            // 正中锁死为菜单
                            onClick = if (index == TapZones.CENTER) null else {
                                { onChange(zones.with(index, zones.at(col, row).next())) }
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TapZonePreview(zones: TapZones) {
    val scheme = MiuixTheme.colorScheme
    Spacer(
        Modifier.size(Dimens.iconMd).drawBehind {
            val gap = Dimens.strokeThin.toPx()
            val cell = (size.width - gap * 2) / 3
            for (row in 0..2) for (col in 0..2) {
                drawRect(
                    scheme.tapZoneBackground(zones.at(col, row)),
                    topLeft = Offset(col * (cell + gap), row * (cell + gap)),
                    size = Size(cell, cell),
                )
            }
        },
    )
}

// 预览和编辑器共用纸色。深色纸的中性槽可能与卡片同色，上一页和菜单直接用正文色叠加。
private fun Colors.tapZoneBackground(action: TapAction): Color = when (action) {
    TapAction.PREV -> onSurface.copy(alpha = 0.14f)
    TapAction.NEXT -> primaryContainer
    TapAction.MENU -> onSurface.copy(alpha = 0.06f)
    TapAction.NONE -> Color.Transparent
}

@Composable
private fun TapZoneCell(
    action: TapAction,
    position: String,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val scheme = MiuixTheme.colorScheme
    val container = scheme.tapZoneBackground(action)
    val content = when (action) {
        TapAction.PREV, TapAction.MENU -> scheme.onSurface
        TapAction.NEXT -> scheme.onPrimaryContainer
        TapAction.NONE -> scheme.onSurfaceVariantSummary
    }
    Box(
        modifier
            .heightIn(min = Dimens.touchTarget)
            // 和分段按钮的浮块同一档圆角、同一种 squircle 弯法
            .squircleSurface(container, AppShapes.radiusSmall)
            .then(
                if (action == TapAction.NONE) {
                    Modifier.squircleBorder(Dimens.strokeThin, scheme.dividerLine, AppShapes.radiusSmall)
                } else {
                    Modifier
                }
            )
            .then(
                if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier
            )
            // 读屏得知道是哪一格、现在是什么、点了会怎样；只念格子里的「下一页」分不清九格。
            // 用 clearAndSet 把格子里的 Text 吞掉：只加 contentDescription 的话，可点格会念两遍动作名，
            // 不可点的正中格还会拆成「格子 + 文字」两个焦点。clickable 在它外层，按钮角色与点击不受影响
            .clearAndSetSemantics {
                contentDescription = if (onClick != null) "${position}：${action.label}，点按切换"
                else "${position}：${action.label}，固定"
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(action.label, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.Medium, color = content)
    }
}

/** 轮换顺序：两个翻页方向挨着，最常用的改法（左右互换、全改下一页）点一两下就到 */
private fun TapAction.next(): TapAction = when (this) {
    TapAction.PREV -> TapAction.NEXT
    TapAction.NEXT -> TapAction.MENU
    TapAction.MENU -> TapAction.NONE
    TapAction.NONE -> TapAction.PREV
}

private val TAP_ZONE_POSITIONS = listOf(
    "左上", "正上", "右上",
    "左侧", "正中", "右侧",
    "左下", "正下", "右下",
)

@Composable
private fun DialogueStyleRow(
    selected: DialogueHighlightStyle,
    enabled: Boolean,
    onStyle: (DialogueHighlightStyle) -> Unit,
) {
    val styles = DialogueHighlightStyle.entries
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // 标签移到上方仍放不下三个等宽选项时，避免把「波浪线」拆成两行。
        val labelSize = MiuixTheme.textStyles.body2.fontSize
        val optionWidth = with(LocalDensity.current) { labelSize.toDp() * 3 } + Dimens.gapS * 2
        if (maxWidth - Dimens.listHorizontal * 2 < maxOf(optionWidth, Dimens.touchTarget) * styles.size) {
            SpinnerSettingRow(
                title = "样式",
                options = styles.map { PickerOption(it.name, it.label) },
                selectedId = selected.name,
                onSelect = { onStyle(DialogueHighlightStyle.valueOf(it.id)) },
                position = SettingGroupPosition.Middle,
                enabled = enabled,
                enablePopupBackdrop = false,
            )
        } else {
            ReaderRow("样式", slots = 4, verticalPadding = Dimens.gapXS) {
                SegmentedChoice(
                    compact = true,
                    options = styles.map { it.label },
                    selectedIndex = styles.indexOf(selected),
                    onSelect = { onStyle(styles[it]) },
                    enabled = enabled,
                )
            }
        }
    }
}

private fun LazyListScope.moreTab(
    settings: ReaderSettings,
    isNetBook: Boolean,
    onUpdate: (ReaderSettings) -> Unit,
    onAdjust: (ReaderSettings.() -> ReaderSettings) -> Unit,
    textSelectionEnabled: Boolean,
    onTextSelectionChange: (Boolean) -> Unit,
    onSimplifiedChineseChange: (Boolean) -> Unit,
    orientation: ReaderOrientationSetting,
) {
    settingsGroup("文字") {
        SwitchRow(
            compact = true,
            title = "繁体转简体",
            subtitle = "将本书正文和章标题显示为简体中文",
            checked = settings.simplifyChinese,
            onCheckedChange = onSimplifiedChineseChange,
            position = SettingGroupPosition.First,
        )
        SwitchRow(
            compact = true,
            title = "对白高亮",
            subtitle = "突出显示引号内的文字",
            checked = settings.dialogueHighlight,
            onCheckedChange = { onUpdate(settings.copy(dialogueHighlight = it)) },
            position = SettingGroupPosition.Middle,
        )
        AnimatedVisibility(visible = settings.dialogueHighlight, enter = expandEnter(), exit = expandExit()) {
            val selected = settings.dialogueHighlightStyle
            val onStyle = { style: DialogueHighlightStyle -> onUpdate(settings.copy(dialogueHighlightStyle = style)) }
            Column(Modifier.fillMaxWidth()) {
                DialogueStyleRow(selected, settings.dialogueHighlight, onStyle)
                DialogueColorSetting(settings) { onUpdate(settings.copy(dialogueHighlightColor = it)) }
            }
        }
        SwitchRow(
            compact = true,
            title = "原书文字颜色",
            subtitle = "保留电子书 CSS 标注的彩色文字，并按当前纸色自动调整对比度",
            checked = settings.showBookTextColor,
            onCheckedChange = { onUpdate(settings.copy(showBookTextColor = it)) },
            position = SettingGroupPosition.Last,
        )
    }
    settingsGroup("性能") {
        SwitchRow(
            compact = true,
            title = "轻量显示",
            subtitle = "关闭控件模糊，仿真翻页暂用覆盖效果",
            checked = settings.lightweightEffects,
            onCheckedChange = { onUpdate(settings.copy(lightweightEffects = it)) },
            position = SettingGroupPosition.Alone,
        )
    }
    settingsGroup("显示") {
        SpinnerSettingRow(
            title = "屏幕方向",
            subtitle = if (orientation.systemManaged) "当前窗口由系统管理方向" else null,
            options = ReaderOrientation.entries.map { PickerOption(it.name, it.label, it.summary) },
            selectedId = orientation.selected.name,
            onSelect = { orientation.onSelect(ReaderOrientation.valueOf(it.id)) },
            position = SettingGroupPosition.First,
            enabled = !orientation.systemManaged,
            enablePopupBackdrop = false,
        )
        SwitchRow(
            compact = true,
            title = "阅读时显示系统状态栏",
            checked = settings.showStatusBar,
            onCheckedChange = { onUpdate(settings.copy(showStatusBar = it)) },
            position = SettingGroupPosition.Middle,
        )
        SwitchRow(
            compact = true,
            title = "阅读时保持屏幕常亮",
            checked = settings.keepScreenOn,
            onCheckedChange = { onUpdate(settings.copy(keepScreenOn = it)) },
            position = SettingGroupPosition.Last,
        )
    }

    val pageInfoOptions = PageInfoItem.entries.map { PickerOption(it.name, it.label) }
    val headerSummary = pageInfoBarSummary(settings.showHeader, settings.headerLeft, settings.headerRight, "已隐藏，正文向上多排一行左右")
    val footerSummary = pageInfoBarSummary(settings.showFooter, settings.footerLeft, settings.footerRight, "已隐藏，正文向下多排一行左右")
    settingsGroup(
        title = "页眉页脚",
        trailing = if (settings.hasCustomPageInfo) {
            {
                AppTextButton(
                    "恢复默认",
                    onClick = {
                        onUpdate(
                            settings.copy(
                                showHeader = true,
                                showFooter = true,
                                raiseHeader = false,
                                showBattery = true,
                                headerLeft = PageInfoItem.CHAPTER_TITLE,
                                headerRight = PageInfoItem.NONE,
                                footerLeft = PageInfoItem.PAGE,
                                footerRight = PageInfoItem.PROGRESS_TIME_BATTERY,
                                batteryDisplayStyle = BatteryDisplayStyle.ICON,
                            ),
                        )
                    },
                )
            }
        } else null,
    ) {
        SwitchRow(
            compact = true,
            title = "显示页眉",
            subtitle = headerSummary,
            checked = settings.showHeader,
            onCheckedChange = { onUpdate(settings.copy(showHeader = it)) },
            position = SettingGroupPosition.First,
        )
        if (settings.showHeader) {
            SpinnerSettingRow(
                title = "页眉位置",
                options = listOf(PickerOption("aboveText", "正文上方"), PickerOption("statusBar", "状态栏区域")),
                selectedId = if (settings.raiseHeader) "statusBar" else "aboveText",
                onSelect = { option -> onAdjust { copy(raiseHeader = option.id == "statusBar") } },
                position = SettingGroupPosition.Middle,
                enablePopupBackdrop = false,
            )
            if (settings.raiseHeader && settings.showStatusBar) {
                ReaderBlock {
                    Text(
                        "隐藏系统状态栏后，页眉会移到状态栏区域。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
            SpinnerSettingRow(
                title = "页眉左侧",
                options = pageInfoOptions,
                selectedId = settings.headerLeft.name,
                onSelect = { onUpdate(settings.copy(headerLeft = PageInfoItem.valueOf(it.id))) },
                position = SettingGroupPosition.Middle,
                enablePopupBackdrop = false,
            )
            SpinnerSettingRow(
                title = "页眉右侧",
                options = pageInfoOptions,
                selectedId = settings.headerRight.name,
                onSelect = { onUpdate(settings.copy(headerRight = PageInfoItem.valueOf(it.id))) },
                position = SettingGroupPosition.Middle,
                enablePopupBackdrop = false,
            )
        }
        SwitchRow(
            compact = true,
            title = "显示页脚",
            subtitle = footerSummary,
            checked = settings.showFooter,
            onCheckedChange = { onUpdate(settings.copy(showFooter = it)) },
            position = if (settings.showFooter || settings.showsBatteryInChrome) SettingGroupPosition.Middle else SettingGroupPosition.Last,
        )
        if (settings.showFooter) {
            SpinnerSettingRow(
                title = "页脚左侧",
                options = pageInfoOptions,
                selectedId = settings.footerLeft.name,
                onSelect = { onUpdate(settings.copy(footerLeft = PageInfoItem.valueOf(it.id))) },
                position = SettingGroupPosition.Middle,
                enablePopupBackdrop = false,
            )
            SpinnerSettingRow(
                title = "页脚右侧",
                options = pageInfoOptions,
                selectedId = settings.footerRight.name,
                onSelect = { onUpdate(settings.copy(footerRight = PageInfoItem.valueOf(it.id))) },
                position = if (settings.showsBatteryInChrome) SettingGroupPosition.Middle else SettingGroupPosition.Last,
                enablePopupBackdrop = false,
            )
        }
        if (settings.showsBatteryInChrome) {
            SpinnerSettingRow(
                title = "电量样式",
                options = BatteryDisplayStyle.entries.map { PickerOption(it.name, it.label) },
                selectedId = settings.batteryDisplayStyle.name,
                onSelect = { onUpdate(settings.copy(batteryDisplayStyle = BatteryDisplayStyle.valueOf(it.id))) },
                position = SettingGroupPosition.Last,
                enablePopupBackdrop = false,
                optionIcon = { option, modifier ->
                    val scheme = MiuixTheme.colorScheme
                    Box(
                        modifier.widthIn(min = Dimens.readerBatteryPreviewMinWidth).clearAndSetSemantics {},
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        BatteryIndicator(
                            level = 75,
                            style = BatteryDisplayStyle.valueOf(option.id),
                            color = scheme.onSurfaceContainer,
                            background = scheme.surfaceContainer,
                        )
                    }
                },
            )
        }
    }

    settingsGroup("操作手势") {
        SwitchRow(
            compact = true,
            title = "长按选字",
            subtitle = if (textSelectionEnabled) {
                "长按正文后可拖动两端手柄，精确选择要复制或替换的文字"
            } else {
                "已关闭。翻页时手指停顿久了不会再误触选中"
            },
            checked = textSelectionEnabled,
            onCheckedChange = onTextSelectionChange,
            position = SettingGroupPosition.First,
        )
        SwitchRow(
            compact = true,
            title = "双指缩放调字号",
            subtitle = "不用开菜单，在正文上双指张开、捏合",
            checked = settings.pinchFontSize,
            onCheckedChange = { onUpdate(settings.copy(pinchFontSize = it)) },
            position = SettingGroupPosition.Middle,
        )
        SwitchRow(
            compact = true,
            title = "右边缘上下滑调亮度",
            subtitle = "沿屏幕右边缘竖着滑，往上亮、往下暗。滚动翻页时不可用",
            checked = settings.edgeBrightness,
            onCheckedChange = { onUpdate(settings.copy(edgeBrightness = it)) },
            position = SettingGroupPosition.Last,
        )
    }

    // 本地书和在线书分别保存图片设置。
    settingsGroup("内容加载") {
        SwitchRow(
            compact = true,
            title = "正文显示图片",
            subtitle = if (isNetBook) {
                if (settings.showImages) "在线书图片需要下载，会使用流量。长按图片可以看大图"
                else "当前只显示文字。打开后显示在线书插图，会使用流量"
            } else {
                if (settings.showImages) "显示本地书插图，长按图片可以看大图"
                else "当前只显示文字。打开后显示本地书插图"
            },
            checked = settings.showImages,
            onCheckedChange = { onUpdate(settings.copy(showImages = it)) },
            position = SettingGroupPosition.First,
        )
        SpinnerSettingRow(
            title = "预加载章节",
            options = PRELOAD_OPTIONS.map { PickerOption(it.toString(), if (it == 0) "关闭" else "$it 章") },
            selectedId = settings.preloadChapters.toString(),
            onSelect = { option -> onUpdate(settings.copy(preloadChapters = option.id.toInt())) },
            position = SettingGroupPosition.Last,
            enablePopupBackdrop = false,
        )
    }
}

/**
 * 纸张主题选择。
 *
 * 预设和末尾的自定义色块一起横向滚动。
 *
 * **色块底下带名字**：浅色纸缩成圆点后，「暖纸/宣纸/牛皮/灰岩」肉眼几乎分不出，
 * 光靠颜色选主题等于抽奖。名字也顺带修好了读屏 —— 从前 contentDescription 是 id，
 * TalkBack 会念出英文的 "paper"。
 */
@Composable
private fun ThemeSwatches(
    settings: ReaderSettings,
    onSelect: (String) -> Unit,
) {
    val custom = if (settings.theme.id == ReaderTheme.CUSTOM_ID) settings.theme else settings.customPaper
    val themes = ReaderTheme.ALL.map { settings.paperPreset(it) } + custom
    val selected = themes.indexOfFirst { it.id == settings.theme.id }
    // 打开时让夜色、自定义等靠后的纸色直接可见。只定位横向列表，避免把窄屏上的整个面板拉到底部。
    val scroll = rememberLazyListState(initialFirstVisibleItemIndex = (selected - 2).coerceAtLeast(0))
    LazyRow(
        modifier = Modifier.fillMaxWidth().selectableGroup(),
        state = scroll,
        contentPadding = PaddingValues(horizontal = Dimens.listHorizontal),
        horizontalArrangement = Arrangement.spacedBy(Dimens.gapS),
    ) {
        items(themes.size, key = { themes[it].id }) { index ->
            val theme = themes[index]
            ThemeSwatch(
                theme = theme,
                selected = index == selected,
                onClick = { onSelect(theme.id) },
            )
        }
    }
}

@Composable
private fun ThemeSwatch(theme: ReaderTheme, selected: Boolean, onClick: () -> Unit) {
    // 按下色块微微沉下去（见 sinkOnPress）
    val press = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier.selectable(
            selected = selected,
            interactionSource = press,
            indication = null,
            role = Role.RadioButton,
            onClick = onClick,
        ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dimens.gapXS),
    ) {
        Box(
            Modifier
                .size(Dimens.swatch)
                .sinkOnPress(press)
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            val scheme = MiuixTheme.colorScheme
            Box(
                Modifier.matchParentSize()
                    .clip(CircleShape)
                    .background(Color(theme.background))
                    .indication(press, LocalIndication.current)
                    .border(
                        width = if (selected) Dimens.strokeThick else Dimens.strokeThin,
                        color = if (selected) scheme.primary else scheme.dividerLine,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "文",
                    color = Color(theme.textColor),
                    style = MiuixTheme.textStyles.body2,
                )
            }
            // 勾放在圆外沿，选中后仍能比较每款纸的字色和底色。
            if (selected) {
                Icon(
                    AppIcons.Ok,
                    contentDescription = null,
                    modifier = Modifier.align(Alignment.BottomEnd)
                        .size(Dimens.iconSm + Dimens.strokeThick * 2)
                        .background(readerCardColor(), CircleShape)
                        .padding(Dimens.strokeThick)
                        .background(scheme.primary, CircleShape)
                        .padding(Dimens.strokeThick),
                    tint = scheme.onPrimary,
                )
            }
        }
        Text(
            theme.label,
            style = MiuixTheme.textStyles.footnote2,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) MiuixTheme.colorScheme.primary
            else MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}

/** 阅读设置面板的一级页与三个二级页。[title] 是二级页标题行上的页名，也是一级页入口上的字；一级页没有标题 */
private enum class SettingsPage(val title: String?) {
    Main(null),
    Typeset("排版"),
    Flip("翻页"),
    More("更多"),
}

/** 一级页上拖起来会让面板让开的两条滑轨 */
private enum class SettingsSlider { Brightness, FontSize }

/** 到头不可点的字号 A 的透明度，同 AppIconButton 等封装的禁用态 */
private const val DISABLED_CONTENT_ALPHA = 0.38f

/** 短屏按窗口高度限制内容区，固定页签另算。 */
private const val PANEL_HEIGHT_FRACTION = 0.52f

/** 阅读顶栏贴边圆角抽屉的下沿圆角；底栏与设置/目录面板统一用 AppShapes.radiusExtraLarge（28dp） */
private val READER_TOP_BAR_CORNER = 22.dp

/** 预取多少章正文。给多了只是白耗流量：读者不会一口气跳着读十章 */
private val PRELOAD_OPTIONS = listOf(0, 1, 3, 5, 10)
