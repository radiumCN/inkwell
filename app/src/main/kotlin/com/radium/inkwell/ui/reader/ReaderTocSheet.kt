package com.radium.inkwell.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.BookTocRule
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppTabContent
import com.radium.inkwell.ui.components.AppTextTabs
import com.radium.inkwell.ui.components.CardLayer
import com.radium.inkwell.ui.components.CardViewport
import com.radium.inkwell.ui.components.ChapterListItem
import com.radium.inkwell.ui.components.ContentListDefaults
import com.radium.inkwell.ui.components.ContentListItem
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.FastScroller
import com.radium.inkwell.ui.components.LocalBarBackdrop
import com.radium.inkwell.ui.components.LocalBarButtonGroup
import com.radium.inkwell.ui.components.LocalCardLayer
import com.radium.inkwell.ui.components.LocalOverlayBackdrop
import com.radium.inkwell.ui.components.LocalOverlayBackdropRegistry
import com.radium.inkwell.ui.components.LocalOverlayPageColor
import com.radium.inkwell.ui.components.LocalPopupGlass
import com.radium.inkwell.ui.components.LocalPopupStyle
import com.radium.inkwell.ui.components.PopupGlassStyle
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.PrimaryButton
import com.radium.inkwell.ui.components.SearchField
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SettingFootnote
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SheetPageHeader
import com.radium.inkwell.ui.components.SheetPages
import com.radium.inkwell.ui.components.TocOrderButton
import com.radium.inkwell.ui.components.blockTouchesBelow
import com.radium.inkwell.ui.components.bottomBarEnter
import com.radium.inkwell.ui.components.bottomBarExit
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.GlassContrast
import com.radium.inkwell.ui.components.glassInnerCardColor
import com.radium.inkwell.ui.components.groupedCardItem
import com.radium.inkwell.ui.components.highlightMatches
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.popupGlassStyle
import com.radium.inkwell.ui.components.popupPanelAlpha
import com.radium.inkwell.ui.components.rememberAnimatorDurationScale
import com.radium.inkwell.ui.components.settingsCardColor
import com.radium.inkwell.ui.components.sheetBottomInset
import com.radium.inkwell.ui.components.sheetCardColor
import com.radium.inkwell.ui.components.softGlassEdge
import com.radium.inkwell.data.source.IcuChineseConverter
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import com.radium.inkwell.ui.theme.AppThemes
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun ReaderTocSheet(
    rule: BookTocRule,
    toc: List<TocItem>,
    chapterCount: Int,
    simplifyChinese: Boolean,
    current: Int,
    position: TocReadingPosition?,
    showCacheState: Boolean,
    bookmarks: ReaderBookmarksUi,
    openBookmarks: Boolean,
    pageBackdrop: LayerBackdrop?,
    menuBackdrop: LayerBackdrop?,
    onDismiss: () -> Unit,
    onSelect: (TocItem) -> Unit,
    onApplyRule: suspend (BookTocRule) -> Unit,
) {
    val appPrefs = koinInject<AppPrefs>()
    val reversed = appPrefs.tocReversedState.collectAsStateWithLifecycle().value ?: false
    val scope = rememberCoroutineScope()
    var tab by remember { mutableIntStateOf(if (openBookmarks) 1 else 0) }
    // 直达书签时不扫描、转换整本目录。首次切到目录后保留其数据和滚动位置。
    var tocStarted by remember { mutableStateOf(!openBookmarks) }
    val entries = if (tocStarted) toc else emptyList()
    val bookmarkState = remember { BookmarkListState() }
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(rule) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val back: () -> Unit = { if (!saving) editing = false }

    val needsVolumes = editing || rule != BookTocRule.ORIGINAL
    val hasHierarchy = needsVolumes && remember(entries) { entries.any { it.depth > 0 } }
    val parseVolumes = needsVolumes && !hasHierarchy
    val rawTitles = remember(entries, parseVolumes, simplifyChinese) {
        if (parseVolumes || simplifyChinese) entries.map(TocItem::title) else emptyList()
    }
    val converter = koinInject<IcuChineseConverter>()
    // 缓存标记变化不会重新转整本目录。仅替换展示文字，跳章仍使用原目录项。
    val simplifiedTitles = if (simplifyChinese && rawTitles.isNotEmpty()) key(rawTitles) {
        produceState<List<String>?>(null) {
            value = withContext(Dispatchers.Default) {
                rawTitles.map { title ->
                    ensureActive()
                    converter.toSimplified(title)
                }
            }
        }.value
    } else null
    val titles = simplifiedTitles ?: rawTitles
    val volumes = remember(titles, parseVolumes) { if (parseVolumes) tocVolumes(titles) else emptyList() }
    val hasVolumes = remember(volumes) { volumes.any { it != null } }
    val currentIndex = remember(entries, current, position) { currentTocIndex(entries, current, position) }
    val currentKey = entries.getOrNull(currentIndex)?.key

    // SheetPages 会卸下被盖住的一级页，搜索和滚动状态留在面板上。
    var query by remember { mutableStateOf("") }
    val matchQuery = query.trim()
    val simplifiedQuery = remember(matchQuery, simplifiedTitles != null) {
        if (simplifiedTitles != null && matchQuery.isNotEmpty()) converter.toSimplified(matchQuery) else matchQuery
    }
    val searchCurrentKey = currentKey.takeIf { matchQuery.isNotEmpty() }
    val repeatedTitles = remember(entries) { repeatedTocTitles(entries) }
    val shown = remember(entries, volumes, rule, reversed, matchQuery, simplifiedTitles, simplifiedQuery, searchCurrentKey) {
        displayToc(entries, volumes, rule, reversed, matchQuery, simplifiedTitles, simplifiedQuery, searchCurrentKey, repeatedTitles)
    }
    // 仅非搜索态使用定位。卷标题与章节共用一行，倒序只需换算原目录下标。
    val currentPos = if (currentIndex >= 0 && reversed) entries.lastIndex - currentIndex else currentIndex
    val firstRow = (currentPos - TOC_ROWS_ABOVE_CURRENT).coerceAtLeast(0)
    val rowHeightPx = with(LocalDensity.current) { Dimens.touchTarget.roundToPx() }
    val listState = key(tocStarted) {
        rememberLazyListState(initialFirstVisibleItemIndex = firstRow)
    }
    val motionScale = rememberAnimatorDurationScale()
    val stageOpening = !openBookmarks && motionScale >= 1f
    val firstListLayout = remember(listState) { CompletableDeferred<Unit>() }
    val openingRows = remember {
        mutableIntStateOf(if (stageOpening && shown.size > TOC_OPEN_NEXT_ROWS) TOC_OPEN_INITIAL_ROWS else TOC_OPEN_ALL_ROWS)
    }
    LaunchedEffect(stageOpening, listState) {
        if (stageOpening && openingRows.intValue != TOC_OPEN_ALL_ROWS) {
            firstListLayout.await()
            withFrameNanos { }
            openingRows.intValue = TOC_OPEN_NEXT_ROWS
            withFrameNanos { }
        }
        openingRows.intValue = TOC_OPEN_ALL_ROWS
        // 横屏或大字分卷时前面三项可能已经占满视口。只纠正首开时仍未滑动的列表。
        if (currentPos > 0) {
            firstListLayout.await()
            withFrameNanos { }
            if (listState.firstVisibleItemIndex == firstRow && listState.firstVisibleItemScrollOffset == 0 &&
                !listState.isScrollInProgress && !listState.currentChapterVisible(currentPos)
            ) {
                listState.requestScrollToItem(currentPos, listState.tocScrollOffset(rowHeightPx))
            }
        }
    }
    var lastOrder by remember(tocStarted) { mutableStateOf(reversed to matchQuery) }
    LaunchedEffect(reversed, matchQuery) {
        val order = reversed to matchQuery
        if (order == lastOrder) return@LaunchedEffect
        val reordered = order.first != lastOrder.first
        lastOrder = order
        if (!reordered && matchQuery.isEmpty() && currentPos >= 0) {
            listState.requestScrollToItem(currentPos, listState.tocScrollOffset(rowHeightPx))
        } else listState.requestScrollToItem(0)
    }

    val colors = MiuixTheme.colorScheme
    val style = LocalPopupStyle.current
    val hasBackdrop = pageBackdrop != null
    val material = remember(colors, style, hasBackdrop) {
        derivedStateOf { colors.readerTocMaterial(style, hasBackdrop) }
    }.value
    val header = material.scheme
    ReaderTocPanel(
        pageBackdrop = pageBackdrop,
        menuBackdrop = menuBackdrop,
        material = material,
        allowDismiss = !saving, onDismiss = onDismiss,
    ) {
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val panelHeight = (windowHeight * TOC_MAX_HEIGHT_FRACTION).coerceAtMost(
            Dimens.sheetListMaxHeight + Dimens.touchTarget + Dimens.searchFieldHeight + Dimens.gapXL + sheetBottomInset(),
        )
        SheetPages(
            page = editing,
            root = false,
            onBack = back,
            background = readerOverlayColor(),
            // 两页同高，进出时窗口边缘固定，只滑里面的页面。
            modifier = Modifier.fillMaxWidth().height(panelHeight),
        ) { rulesPage ->
            if (rulesPage) {
                val preview = remember(toc, volumes, draft, currentIndex, simplifiedTitles) {
                    previewToc(toc, volumes, draft, currentIndex, simplifiedTitles)
                }
                TocRuleEditor(
                    draft = draft,
                    canOrganize = !hasHierarchy,
                    preview = preview,
                    previewNote = when {
                        hasHierarchy -> "此目录已有层级，沿用原目录结构"
                        draft != BookTocRule.ORIGINAL && !hasVolumes -> "当前目录没有可整理的卷名"
                        else -> null
                    },
                    saving = saving,
                    saveFailed = saveFailed,
                    onBack = back,
                    onChoose = {
                        draft = it
                        saveFailed = false
                    },
                    onApply = {
                        if (!saving) {
                            if (draft == rule) {
                                back()
                            } else {
                                val toSave = draft
                                saving = true
                                saveFailed = false
                                scope.launch {
                                    try {
                                        onApplyRule(toSave)
                                        // 显示规则可能增减卷标题的高度。回到原来可见的那一章，丢弃旧行内偏移。
                                        listState.requestScrollToItem(listState.firstVisibleItemIndex)
                                        editing = false
                                    } catch (_: IOException) {
                                        saveFailed = true
                                    } finally {
                                        saving = false
                                    }
                                }
                            }
                        }
                    },
                )
            } else {
                val inlineSummary = with(LocalDensity.current) {
                    LocalWindowInfo.current.containerSize.width.toDp() >= 380.dp && fontScale <= 1.1f
                }
                val summary = if (matchQuery.isEmpty()) "共 ${toc.size} 项" else "找到 ${shown.size} 项"
                val cached = if (tab == 0 && showCacheState && matchQuery.isEmpty()) {
                    remember(toc) { toc.count { it.cached } }
                } else null
                Column {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = cardMargin()),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AppTextTabs(
                            labels = listOf("目录", "书签"),
                            selectedIndex = tab,
                            onSelect = {
                                focus.clearFocus()
                                keyboard?.hide()
                                if (it == 0) tocStarted = true
                                tab = it
                            },
                        )
                        if (tab == 0) {
                            if (inlineSummary) {
                                TocSummary(summary, cached, header.onSurfaceVariantSummary, Modifier.weight(1f))
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            AppIconButton(
                                onClick = {
                                    focus.clearFocus()
                                    keyboard?.hide()
                                    draft = rule
                                    saveFailed = false
                                    editing = true
                                },
                                modifier = Modifier.semantics { stateDescription = rule.label },
                                enabled = toc.isNotEmpty(),
                                contentColor = if (rule == BookTocRule.ORIGINAL) header.onSurface else header.primary,
                            ) {
                                Icon(AppIcons.Tune, contentDescription = "目录规则")
                            }
                            TocOrderButton(
                                reversed = reversed,
                                onToggle = { scope.launch { appPrefs.setTocReversed(!reversed) } },
                            )
                        } else {
                            BookmarkAddAction(bookmarks, header.primary, Modifier.weight(1f))
                        }
                    }
                    if (tab == 0 && !inlineSummary) {
                        Text(
                            if (cached == null) summary else "$summary · 已缓存 $cached 章",
                            style = MiuixTheme.textStyles.footnote1,
                            color = header.onSurfaceVariantSummary,
                            modifier = Modifier.padding(horizontal = cardMargin() + Dimens.listHorizontal),
                        )
                    }
                    AppTabContent(tab, Modifier.weight(1f), label = "readerTocTab") { page ->
                        if (page == 1) {
                            ReaderBookmarkList(bookmarks, bookmarkState, header.onSurfaceVariantSummary)
                        } else {
                            TocList(
                                chapterCount = chapterCount,
                                shown = shown,
                                listState = listState,
                                query = query,
                                matchQuery = matchQuery,
                                simplifiedQuery = simplifiedQuery,
                                onQueryChange = { query = it },
                                current = current,
                                currentKey = currentKey,
                                currentPos = currentPos,
                                openingRows = openingRows,
                                stageOpening = stageOpening && matchQuery.isEmpty(),
                                animate = motionScale != 0f,
                                onListMeasured = { firstListLayout.complete(Unit) },
                                showCacheState = showCacheState,
                                onSelect = onSelect,
                            )
                        }
                    }
                }
            }
        }
    }
}

internal data class ReaderTocMaterial(
    val style: PopupStyle,
    val scheme: Colors,
    val glass: PopupGlassStyle?,
)

internal fun Colors.readerTocMaterial(style: PopupStyle, hasBackdrop: Boolean): ReaderTocMaterial {
    val solid = readerControls(onCard = false)
    val fallback = ReaderTocMaterial(PopupStyle.SOLID, solid, null)
    if (!style.usesGlass || !hasBackdrop) return fallback
    val soft = style.isSoftGlass
    val dark = surface.luminance() <= 0.5f
    val alpha = popupPanelAlpha(style)
    val sheets = readerPanelSurfaces(background, alpha, Color.Black, Color.White, dark, soft)
    val card = glassInnerCardColor(solid, background, dark, soft)
    val cards = sheets.map { card.compositeOver(it) } + sheetCardColor(solid, background)
    val contrast = GlassContrast.across(sheets + cards) ?: return fallback
    val cardContrast = GlassContrast.across(cards) ?: return fallback
    val accent = contrast.readable(solid.primary)
    val title = contrast.readable(solid.onSurface)
    val summary = contrast.readable(solid.onSurfaceVariantSummary)
    val controls = solid.copy(
        primary = accent,
        onPrimary = AppThemes.readableOn(solid.onPrimary, accent),
        onTertiaryContainer = accent,
        onSurface = title,
        onBackground = title,
        onBackgroundVariant = summary,
        onSurfaceVariantSummary = summary,
        onSurfaceVariantActions = summary,
        onSurfaceContainer = cardContrast.readable(solid.onSurfaceContainer),
        onSurfaceContainerVariant = cardContrast.readable(solid.onSurfaceContainerVariant),
    )
    return ReaderTocMaterial(style, controls, popupGlassStyle(controls, background, dark, soft, contrast))
}

@Composable
private fun ReaderTocPanel(
    pageBackdrop: LayerBackdrop?,
    menuBackdrop: LayerBackdrop?,
    material: ReaderTocMaterial,
    allowDismiss: Boolean,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    var open by remember { mutableStateOf(true) }
    var dismissRequested by remember { mutableStateOf(false) }
    var retireBody by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val scheme = material.scheme
    val textStyles = MiuixTheme.textStyles
    val background = scheme.background
    val sheetColor = background.copy(alpha = popupPanelAlpha(material.style))
    val layer = remember(material) {
        CardLayer(material.glass?.innerCardColor ?: sheetCardColor(scheme, background), Dimens.gapXL)
    }
    val latestContent by rememberUpdatedState(content)
    val latestDismiss by rememberUpdatedState(onDismiss)
    val dimColor = scheme.windowDimming
    val scrim = remember { mutableStateOf<State<Color>?>(null) }
    val motion = AppTheme.motionScheme
    val fallbackOpacity = if (material.style.usesGlass && dimColor.alpha == 0f) {
        animateFloatAsState(
            targetValue = if (open) 1f else 0f,
            animationSpec = if (open) motion.defaultEffectsSpec() else motion.fastEffectsSpec(),
            label = "tocBackdrop",
        )
    } else null
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    ReaderTocBackdrop(
        opacity = {
            if (dimColor.alpha > 0f) ((scrim.value?.value?.alpha ?: 0f) / dimColor.alpha).coerceIn(0f, 1f)
            else fallbackOpacity?.value ?: 0f
        },
        pageBackdrop = pageBackdrop,
        menuBackdrop = menuBackdrop,
        style = material.style,
    )
    OverlayBottomSheet(
        show = open,
        modifier = Modifier.blockTouchesBelow(),
        backgroundColor = sheetColor,
        cornerRadius = AppShapes.radiusExtraLarge,
        insideMargin = DpSize.Zero,
        enableWindowDim = true,
        dimColor = dimColor,
        allowDismiss = allowDismiss,
        renderInRootScaffold = false,
        surface = {
            val currentScrim = scrimColor
            SideEffect { scrim.value = currentScrim }
            val surface = Modifier.squircleSurface(
                sheetColor, topStart = cornerRadius, topEnd = cornerRadius, bottomStart = 0.dp, bottomEnd = 0.dp,
            )
            // 取样在遮罩后单独合成，面板只画纸色与光学边，避免二次模糊。
            if (material.style.isSoftGlass && !isOverscroll) {
                surface.softGlassEdge(
                    tint = background, radius = cornerRadius, dark = scheme.surface.luminance() <= 0.5f,
                    bottomRadius = 0.dp, compact = false,
                )
            } else surface
        },
        onDismissRequest = {
            if (!dismissRequested) {
                dismissRequested = true
                keyboard?.hide()
                focusManager.clearFocus(force = true)
                if (dimColor.alpha > 0f && scrim.value?.value?.alpha == 0f) {
                    // 返回和下滑已把面板送出屏幕。先卸列表，再拆浮层宿主，分开这两次释放。
                    retireBody = true
                    scope.launch {
                        repeat(2) { withFrameNanos { } }
                        latestDismiss()
                    }
                } else {
                    open = false
                }
            }
        },
        onDismissFinished = { latestDismiss() },
    ) {
        if (!retireBody) {
            MiuixTheme(colors = scheme, textStyles = textStyles) {
                CompositionLocalProvider(
                    LocalContentColor provides scheme.onSurface,
                    LocalCardLayer provides layer,
                    LocalPopupStyle provides material.style,
                    LocalPopupGlass provides material.glass,
                    LocalBarBackdrop provides null,
                    LocalBarButtonGroup provides null,
                    LocalOverlayBackdrop provides null,
                    LocalOverlayBackdropRegistry provides null,
                    LocalOverlayPageColor provides Color.Unspecified,
                ) {
                    latestContent()
                }
            }
        }
    }
}

@Composable
private fun TocRuleEditor(
    draft: BookTocRule,
    canOrganize: Boolean,
    preview: List<TocDisplayRow>,
    previewNote: String?,
    saving: Boolean,
    saveFailed: Boolean,
    onBack: () -> Unit,
    onChoose: (BookTocRule) -> Unit,
    onApply: () -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        SheetPageHeader("目录规则", onBack = onBack)
        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .pageScroll()
                .verticalScroll(rememberScrollState(), overscrollEffect = null),
        ) {
            SettingFootnote("仅对当前书籍生效")
            SettingGroup(Modifier.selectableGroup()) {
                BookTocRule.entries.forEach { option ->
                    val selected = option == draft
                    ContentListItem(
                        selected = selected,
                        onClick = { onChoose(option) },
                        enabled = !saving && (canOrganize || option == BookTocRule.ORIGINAL),
                        contentPadding = ContentListDefaults.MediaPadding,
                        supportingContent = { Text(option.summary, style = ContentListDefaults.supportingStyle) },
                        trailingContent = if (selected) {
                            { Icon(AppIcons.Ok, contentDescription = null, modifier = Modifier.size(Dimens.iconSm)) }
                        } else null,
                    ) {
                        Text(option.label, style = ContentListDefaults.titleStyle)
                    }
                }
            }
            SectionHeader("预览")
            previewNote?.let { SettingFootnote(it) }
            if (preview.isNotEmpty()) {
                SettingGroup {
                    preview.forEach { row ->
                        row.volumeHeading?.let { TocVolumeHeading(it) }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = Dimens.touchTarget)
                                .padding(horizontal = Dimens.listHorizontal, vertical = Dimens.gapS),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(row.title, style = MiuixTheme.textStyles.body2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (saveFailed) SettingFootnote("保存失败，请重试", color = MiuixTheme.colorScheme.error)
        PrimaryButton(
            text = "应用",
            onClick = onApply,
            loading = saving,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = cardMargin())
                .padding(top = Dimens.gapS, bottom = sheetBottomInset() + Dimens.gapM),
        )
    }
}

private val BookTocRule.label: String
    get() = when (this) {
        BookTocRule.ORIGINAL -> "原样显示"
        BookTocRule.GROUP_VOLUMES -> "按卷分组"
        BookTocRule.HIDE_VOLUME -> "隐藏卷名"
    }

private val BookTocRule.summary: String
    get() = when (this) {
        BookTocRule.ORIGINAL -> "保留原始标题和层级"
        BookTocRule.GROUP_VOLUMES -> "同一卷集中显示，章名去掉卷前缀"
        BookTocRule.HIDE_VOLUME -> "去掉卷前缀，章节继续平铺"
    }

@Composable
private fun TocVolumeHeading(title: String, query: String = "") {
    val colors = MiuixTheme.colorScheme
    val text = remember(title, query, colors.primary) { highlightMatches(title, query, colors.primary) }
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.gapXXL)
            .padding(horizontal = Dimens.listHorizontal, vertical = Dimens.gapXS),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text,
            modifier = Modifier.semantics { heading() },
            style = MiuixTheme.textStyles.footnote1,
            fontWeight = FontWeight.Medium,
            color = colors.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private const val TOC_MAX_HEIGHT_FRACTION = 0.78f
private const val TOC_OPEN_INITIAL_ROWS = 3
private const val TOC_OPEN_NEXT_ROWS = 5
private const val TOC_OPEN_ALL_ROWS = Int.MAX_VALUE

@Composable
private fun TocList(
    chapterCount: Int,
    shown: List<TocDisplayRow>,
    listState: LazyListState,
    query: String,
    matchQuery: String,
    simplifiedQuery: String,
    onQueryChange: (String) -> Unit,
    current: Int,
    currentKey: Int?,
    currentPos: Int,
    openingRows: IntState,
    stageOpening: Boolean,
    animate: Boolean,
    onListMeasured: () -> Unit,
    showCacheState: Boolean,
    onSelect: (TocItem) -> Unit,
) {
    val scope = rememberCoroutineScope()

    fun highlightIn(title: String): String =
        if (title.contains(matchQuery, ignoreCase = true)) matchQuery else simplifiedQuery

    Column {
        // SearchField 默认的底是 surfaceContainerHigh（「页面上的搜索栏」那一档）；浅色纸上浮层恰好也是这一档，
        // 框会整个隐身。这里换成面板里的卡片色 —— 搜索框与下面的目录卡同一层，浅纸深纸都浮得起来。
        // 左右与目录卡对齐（面板里的卡离两边 cardMargin）
        SearchField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = "搜索章节",
            containerColor = settingsCardColor(),
            modifier = Modifier.padding(horizontal = cardMargin(), vertical = Dimens.gapXS),
        )
        if (shown.isEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = Dimens.gapXXL, bottom = Dimens.gapXXL + sheetBottomInset()),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (matchQuery.isEmpty()) "还没有章节" else "没有匹配的章节",
                    style = MiuixTheme.textStyles.body1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        } else {
            // 导航栏高度垫在列表末尾、也加进高度上限：列表一直铺到屏幕底、滚到手势条下面，看得见的条数不变。
            // 章节拼成一张卡（同详情页的目录），不再一章一张小卡、行间留缝
            val bottomInset = sheetBottomInset()
            val canStage = stageOpening && shown.size > TOC_OPEN_NEXT_ROWS
            val opening by remember(openingRows) {
                derivedStateOf(structuralEqualityPolicy()) { openingRows.intValue != TOC_OPEN_ALL_ROWS }
            }
            val currentOffscreen by remember(listState, currentPos) {
                derivedStateOf(structuralEqualityPolicy()) {
                    listState.layoutInfo.visibleItemsInfo.isNotEmpty() && !listState.currentChapterVisible(currentPos)
                }
            }
            val locatorVisible = matchQuery.isEmpty() && currentPos >= 0 && currentOffscreen && (!canStage || !opening)
            val locatorTransition = remember { MutableTransitionState(false) }
            locatorTransition.targetState = locatorVisible
            var locatorHeight by remember { mutableStateOf(Dimens.touchTarget) }
            // 退场结束后再撤去末尾留白。滚动和动画期间只用胶囊的实际高度。
            val listBottom = if (locatorVisible || locatorTransition.currentState || !locatorTransition.isIdle) {
                bottomInset + locatorHeight + Dimens.gapM + Dimens.gapS
            } else bottomInset
            val cachedDot = MiuixTheme.colorScheme.primary
            val readDot = MiuixTheme.colorScheme.onSurfaceVariantSummary
            Box(
                Modifier
                    .heightIn(max = Dimens.sheetListMaxHeight + bottomInset)
                    // 和搜索框之间的缝垫在视口外面：从前在列表的 contentPadding.top 里，一滚就跟着内容滚走，
                    // 章名直接顶到搜索框底下。先限高再垫，整块的高度上限不变，面板不因此变高
                    .padding(top = Dimens.gapS),
            ) {
                // 视口裁成卡的圆上角：一滚，顶上切过的是中间的行，不裁的话卡顶是一刀直线（见 CardViewport）。
                // 快速滚动条和「定位当前章」留在视口外面，别被裁掉
                CardViewport {
                    LazyColumn(
                        state = listState,
                        // HyperOS 的回弹 + 到头轻震；主题自带的那份关掉，免得叠成双倍（见 pageScroll）
                        modifier = Modifier
                            .then(if (canStage) Modifier.openingTocViewport(openingRows) else Modifier)
                            .onSizeChanged { onListMeasured() }
                            .pageScroll(),
                        contentPadding = PaddingValues(bottom = listBottom),
                        overscrollEffect = null,
                    ) {
                        itemsIndexed(shown, key = { _, row -> row.item.key }) { i, row ->
                            val item = row.item
                            val read = item.index < current
                            // 卷标题附在首章的同一个列表项里，定位和快滚仍使用真实章节的位置。
                            val heading = row.volumeHeading
                            TocChapterGroup(
                                Modifier.groupedCardItem(i, shown.size),
                                heading,
                                heading?.let(::highlightIn).orEmpty(),
                            ) { rowModifier ->
                                ChapterListItem(
                                    title = row.title,
                                    selected = item.key == currentKey,
                                    read = read,
                                    modifier = rowModifier,
                                    highlight = highlightIn(row.title),
                                    onClick = { onSelect(item) },
                                    titleIndent = Dimens.gapM * item.depth.coerceIn(0, 4),
                                    trailingContent = if (showCacheState && item.cached) {
                                        {
                                            Box(
                                                Modifier
                                                    .size(Dimens.gapS)
                                                    .semantics { contentDescription = "已缓存" }
                                                    .background(if (read) readDot else cachedDot, CircleShape),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                )
                            }
                        }
                    }
                }
                FastScroller(
                    state = listState,
                    itemCount = shown.size,
                    label = { shown.getOrNull(it)?.title.orEmpty() },
                    detail = { row ->
                        val index = shown.getOrNull(row)?.item?.index ?: -1
                        "全书 ${tocChapterPercent(index, chapterCount)}%"
                    },
                    contentPadding = PaddingValues(bottom = bottomInset),
                    modifier = Modifier.matchParentSize(),
                )
                val rowHeightPx = with(LocalDensity.current) { Dimens.touchTarget.roundToPx() }
                CurrentChapterPill(
                    visibility = locatorTransition,
                    listState = listState,
                    currentPos = currentPos,
                    onHeightChange = { locatorHeight = it },
                    onClick = {
                        scope.launch {
                            val offset = listState.tocScrollOffset(rowHeightPx)
                            if (animate) listState.animateScrollToItem(currentPos, offset)
                            else listState.scrollToItem(currentPos, offset)
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = bottomInset + Dimens.gapM),
                )
            }
        }
    }
}

/** 面板总高由 SheetPages 固定。屏幕外的列表逐帧增加测量高度。 */
private fun Modifier.openingTocViewport(openingRows: IntState): Modifier = layout { measurable, constraints ->
    val rows = openingRows.intValue
    val cap = if (rows == TOC_OPEN_ALL_ROWS) constraints.maxHeight else (Dimens.touchTarget * rows).roundToPx()
    val maxHeight = cap.coerceIn(constraints.minHeight, constraints.maxHeight)
    val list = measurable.measure(constraints.copy(maxHeight = maxHeight))
    layout(list.width, list.height) { list.placeRelative(0, 0) }
}

@Composable
private fun TocChapterGroup(
    modifier: Modifier,
    heading: String?,
    highlight: String,
    chapter: @Composable (Modifier) -> Unit,
) {
    if (heading == null) {
        chapter(modifier)
    } else {
        Column(modifier) {
            TocVolumeHeading(heading, highlight)
            chapter(Modifier)
        }
    }
}

/** 总数和缓存说明共用页签旁的剩余空间，不挤压两侧的操作。 */
@Composable
private fun TocSummary(text: String, cachedCount: Int?, color: Color, modifier: Modifier) {
    val style = MiuixTheme.textStyles.footnote1
    Column(modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (cachedCount != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.padding(end = Dimens.gapXS).size(Dimens.gapS)
                        .background(MiuixTheme.colorScheme.primary, CircleShape),
                )
                Text("已缓存 $cachedCount 章", style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * 「定位当前章」：在读那章滚出视野时浮出来。实心强调色胶囊（和阅读设置面板里实心的选中段同一种「强调」），
 * 压在章节卡上也分得出来；箭头指在读那章在上面还是下面。高度保底触控下限。
 */
@Composable
private fun CurrentChapterPill(
    visibility: MutableTransitionState<Boolean>,
    listState: LazyListState,
    currentPos: Int,
    onHeightChange: (Dp) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visibleState = visibility,
        modifier = modifier,
        enter = bottomBarEnter(),
        exit = bottomBarExit(),
    ) {
        val scheme = MiuixTheme.colorScheme
        val density = LocalDensity.current
        val above by remember(listState, currentPos) {
            derivedStateOf(structuralEqualityPolicy()) { currentPos < listState.firstVisibleItemIndex }
        }
        Row(
            Modifier
                .onSizeChanged { onHeightChange(with(density) { it.height.toDp() }) }
                .heightIn(min = Dimens.touchTarget)
                .squircleSurface(scheme.primary, Dimens.touchTarget / 2)
                .clickable(enabled = visibility.targetState, role = Role.Button, onClick = onClick)
                .padding(horizontal = Dimens.gapL),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Dimens.gapXS),
        ) {
            Icon(
                if (above) AppIcons.ExpandLess else AppIcons.ExpandMore,
                contentDescription = null,
                tint = scheme.onPrimary,
                modifier = Modifier.size(Dimens.iconSm),
            )
            Text(
                "定位当前章",
                style = MiuixTheme.textStyles.body2,
                fontWeight = FontWeight.Medium,
                color = scheme.onPrimary,
            )
        }
    }
}

private fun LazyListState.currentChapterVisible(currentPos: Int): Boolean {
    val layout = layoutInfo
    // 极矮视口中定位胶囊本身可能占满剩余高度，在读项已顶到首行就应收起胶囊。
    val end = (layout.viewportEndOffset - layout.afterContentPadding).coerceAtLeast(1)
    return layout.visibleItemsInfo.any { it.index == currentPos && it.offset < end }
}

private fun LazyListState.tocScrollOffset(rowHeightPx: Int): Int {
    val layout = layoutInfo
    return tocScrollOffset(layout.viewportEndOffset - layout.afterContentPadding, rowHeightPx)
}

/** 直接锚定在读项，负偏移给前文留空间。键盘或横屏压缩视口时优先显示在读项。 */
internal fun tocScrollOffset(usableHeightPx: Int, rowHeightPx: Int): Int =
    -minOf((usableHeightPx - rowHeightPx).coerceAtLeast(0) / 2, rowHeightPx * TOC_ROWS_ABOVE_CURRENT)

private const val TOC_ROWS_ABOVE_CURRENT = 3
