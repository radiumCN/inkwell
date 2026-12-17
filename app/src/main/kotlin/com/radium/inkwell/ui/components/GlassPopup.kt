package com.radium.inkwell.ui.components

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.round
import androidx.compose.ui.unit.roundToIntRect
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.ui.theme.AppTheme
import com.radium.inkwell.ui.theme.AppThemes
import java.util.function.Consumer
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.DropdownDefaults
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.ListPopupDefaults
import top.yukonga.miuix.kmp.basic.PopupPositionProvider
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.squircle.addSquircleRect
import top.yukonga.miuix.kmp.squircle.isSquircleEnabled
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.LocalDismissState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.TextStyles
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils
import top.yukonga.miuix.kmp.window.WindowListPopup

/**
 * 锚在某个按钮 / 某一行上的弹出列表，**毛玻璃**版：[AppDropdownMenu] 和 [SpinnerSettingRow] 都从这里弹。
 *
 * - **同窗口局部磨砂（首选，Android 13+ 且位于 [AppScaffold] 内）**：经 [MiuixPopupUtils.PopupLayout]
 *   渲染到 `Scaffold` 顶部的同窗口宿主，沿用 [ListPopupDefaults.DropdownPositionProvider] 锚点定位，
 *   卡片本身用 [popupGlassSurface] 对页面图层做 1/4 降采样局部模糊，底层页面保持清晰不糊、仅叠极轻遮罩与顶缘高光。
 * - **跨窗口与实色降级**：不在 `AppScaffold` 内、Android 12 及以下、WebView 页、系统关闭模糊或
 *   `enableWindowBackdrop = false`（阅读设置内菜单）时，沿用 [WindowListPopup]；支持跨窗口模糊时叠 [DialogWindowBlur]，
 *   关闭模糊时退回实色卡片。
 *
 * 字读不读得清按**最坏的页面**算（同 CoverGlassTest 里的玻璃卡）：浅色主题卡片下面一片纯黑、深色主题一片纯白。
 * 叠色厚度保证正文够 4.5:1；说明小字和选中项的强调色在这块最坏的底上现推（[AppThemes.readableOn]）。
 *
 * 用法与 Miuix 弹层一样：**和锚点放进同一个父布局**，弹层按那个父布局的位置定位、靠右对齐（[PopupPositionProvider.Align.End]）。
 * 点了某项先轻震、执行它的 onClick，再收起（收起走 [onDismissRequest]，退场动画播完调 [onDismissFinished]）。
 */
@Composable
internal fun GlassDropdownPopup(
    show: Boolean,
    items: List<DropdownItem>,
    onDismissRequest: () -> Unit,
    enableWindowBackdrop: Boolean = true,
    onDismissFinished: () -> Unit = {},
) {
    // 锚点一直留在页面，只有在展开或退场动画期间才监听系统模糊开关、选择同窗口/跨窗口路径。
    var active by remember { mutableStateOf(show) }
    if (show) active = true
    val currentPopupStyle = LocalPopupStyle.current
    val preferGlass = currentPopupStyle.usesGlass
    val overlayBackdrop = currentOverlayBackdrop()
    val canQueryBlur = active && enableWindowBackdrop && preferGlass && overlayBackdrop != null
    val overlayGlassNow = canQueryBlur && rememberCrossWindowBlurEnabled()
    var latchedOverlayGlass by remember { mutableStateOf(false) }
    var latchedSoftGlass by remember { mutableStateOf(false) }
    var latchedBackdrop by remember { mutableStateOf<LayerBackdrop?>(null) }
    if (show) {
        latchedOverlayGlass = overlayGlassNow
        latchedSoftGlass = currentPopupStyle.isSoftGlass
        latchedBackdrop = if (overlayGlassNow) overlayBackdrop else null
    }

    val scheme = MiuixTheme.colorScheme
    val textStyles = MiuixTheme.textStyles
    val pageColor = currentOverlayPageColor()
    val contentColor = LocalContentColor.current
    val haptic = LocalHapticFeedback.current
    val currentItems by rememberUpdatedState(items)
    val latestDismissRequest by rememberUpdatedState(onDismissRequest)
    val latestDismissFinished by rememberUpdatedState(onDismissFinished)
    val finishDismiss: () -> Unit = remember {
        {
            active = false
            latchedBackdrop = null
            latestDismissFinished()
        }
    }

    val activeBackdrop = if (latchedOverlayGlass) (overlayBackdrop ?: latchedBackdrop) else null
    if (latchedOverlayGlass && activeBackdrop != null) {
        OverlayGlassDropdownPopup(
            show = show,
            active = active,
            backdrop = activeBackdrop,
            pageColor = pageColor,
            scheme = scheme,
            textStyles = textStyles,
            items = currentItems,
            softGlass = latchedSoftGlass,
            onDismissRequest = { latestDismissRequest() },
            onDismissFinished = finishDismiss,
            onItemClick = { i ->
                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                currentItems.getOrNull(i)?.onClick?.invoke()
                latestDismissRequest()
            },
        )
        return
    }

    TransparentPopupBackground(base = scheme, textStyles = textStyles, contentColor = contentColor) {
        WindowListPopup(
            show = show,
            alignment = PopupPositionProvider.Align.End,
            enableWindowDim = enableWindowBackdrop,
            onDismissRequest = onDismissRequest,
            onDismissFinished = finishDismiss,
        ) {
            // 锚点一直留在页面，只有窗口实际存在时才监听系统模糊开关、推算文字对比度。
            // 侧滑露出书架和设置页时，关闭的菜单无需做这些工作。退场期间窗口仍在组合中。
            val glass = enableWindowBackdrop && preferGlass && rememberCrossWindowBlurEnabled()
            val dark = scheme.surface.luminance() < 0.5f
            val container = scheme.surfaceContainer
            val floor = if (glass) popupGlassFloor(container, dark) else container
            // Miuix 的 Colors 原地改值，以具体槽位作 key。
            val content = remember(scheme.onSurfaceContainer, floor) { AppThemes.readableOn(scheme.onSurfaceContainer, floor) }
            val summary = remember(scheme.onSurfaceVariantSummary, floor) { AppThemes.readableOn(scheme.onSurfaceVariantSummary, floor) }
            val accent = remember(scheme.primary, floor) { AppThemes.readableOn(scheme.primary, floor, minRatio = GLASS_ACCENT_MIN_CONTRAST) }
            val colors = DropdownDefaults.dropdownColors(
                contentColor = content,
                summaryColor = summary,
                containerColor = Color.Transparent,
                selectedContentColor = accent,
                selectedSummaryColor = accent,
                selectedContainerColor = Color.Transparent,
                selectedIndicatorColor = accent,
            )
            val cardColor = if (glass) container.copy(alpha = popupGlassAlpha(dark)) else container
            if (glass) DialogWindowBlur(visible = show)
            if (!enableWindowBackdrop) FollowHostSystemBarAppearance()
            val dismiss = LocalDismissState.current
            Box(Modifier.squircleSurface(cardColor, AppShapes.radiusPopup)) {
                ListPopupColumn {
                    items.forEachIndexed { index, item ->
                        DropdownImpl(
                            item = item,
                            optionSize = items.size,
                            isSelected = item.selected,
                            index = index,
                            dropdownColors = colors,
                            enabled = item.enabled,
                            onSelectedIndexChange = { i ->
                                haptic.performHapticFeedback(HapticFeedbackType.Confirm)
                                currentItems.getOrNull(i)?.onClick?.invoke()
                                dismiss?.invoke()
                            },
                        )
                    }
                }
                if (glass) {
                    GlassRim(dark, Modifier.matchParentSize())
                } else if (!enableWindowBackdrop) {
                    Box(
                        Modifier.matchParentSize()
                            .squircleBorder(Dimens.strokeThin, scheme.dividerLine, AppShapes.radiusPopup),
                    )
                }
            }
        }
    }
}

/**
 * 同窗口局部磨砂弹出菜单：不经过 Miuix 内置 16dp 实底卡片，直接把 [popupGlassSurface] 放进
 * `Scaffold` 顶部的 [MiuixPopupUtils.PopupLayout]，保留锚点定位、RTL 镜像、返回键关闭与春簧进退场。
 */
@Composable
private fun OverlayGlassDropdownPopup(
    show: Boolean,
    active: Boolean,
    backdrop: LayerBackdrop,
    pageColor: Color,
    scheme: Colors,
    textStyles: TextStyles,
    items: List<DropdownItem>,
    softGlass: Boolean = false,
    onDismissRequest: () -> Unit,
    onDismissFinished: () -> Unit,
    onItemClick: (Int) -> Unit,
) {
    var parentBounds by remember { mutableStateOf(IntRect.Zero) }
    // 与锚点放进同一个父 Box，测量父容器在窗口中的位置供 ContextMenuPositionProvider 定位。
    Box(
        Modifier.onGloballyPositioned { coords ->
            val anchor = coords.parentLayoutCoordinates ?: coords
            parentBounds = anchor.boundsInWindow().roundToIntRect()
        },
    )
    if (!active) return

    val visibleState = remember { mutableStateOf(true) }
    val scaleProgress = remember { Animatable(0f) }
    val effectsProgress = remember { Animatable(0f) }
    val spatialEnterSpec = AppTheme.motionScheme.defaultSpatialSpec<Float>()
    val spatialExitSpec = AppTheme.motionScheme.fastSpatialSpec<Float>()
    val effectsEnterSpec = AppTheme.motionScheme.defaultEffectsSpec<Float>()
    val effectsExitSpec = AppTheme.motionScheme.fastEffectsSpec<Float>()
    val latestDismissRequest by rememberUpdatedState(onDismissRequest)
    val latestDismissFinished by rememberUpdatedState(onDismissFinished)
    val latestItems by rememberUpdatedState(items)
    val latestOnItemClick by rememberUpdatedState(onItemClick)

    LaunchedEffect(show) {
        if (show) {
            visibleState.value = true
            coroutineScope {
                launch { scaleProgress.animateTo(1f, spatialEnterSpec) }
                launch { effectsProgress.animateTo(1f, effectsEnterSpec) }
            }
        } else {
            coroutineScope {
                launch { scaleProgress.animateTo(0f, spatialExitSpec) }
                launch { effectsProgress.animateTo(0f, effectsExitSpec) }
            }
            visibleState.value = false
            latestDismissFinished()
        }
    }

    val dark = isDarkTheme(scheme)
    val topAlpha = menuGlassTopAlpha(dark, softGlass)
    val bottomAlpha = menuGlassBottomAlpha(dark, softGlass)
    val container = scheme.surfaceContainer
    val floor = overlayGlassFloor(container, topAlpha, dark)
    val contentColor = remember(scheme.onSurfaceContainer, floor) {
        val opaque = if (scheme.onSurfaceContainer.alpha < 1f) scheme.onSurfaceContainer.compositeOver(floor) else scheme.onSurfaceContainer
        AppThemes.readableOn(opaque, floor)
    }
    val summaryColor = remember(scheme.onSurfaceVariantSummary, floor) {
        val opaque = if (scheme.onSurfaceVariantSummary.alpha < 1f) scheme.onSurfaceVariantSummary.compositeOver(floor) else scheme.onSurfaceVariantSummary
        AppThemes.readableOn(opaque, floor)
    }
    // 对齐 Miuix DropdownDefaults.dropdownColors()：无通栏选中色带，以鲜明主题蓝字与勾选标识标示当前项。
    val accentColor = remember(scheme.primary, floor) {
        AppThemes.readableOn(scheme.primary, floor, minRatio = GLASS_ACCENT_MIN_CONTRAST)
    }
    val dropdownColors = DropdownDefaults.dropdownColors(
        contentColor = contentColor,
        summaryColor = summaryColor,
        containerColor = Color.Transparent,
        selectedContentColor = accentColor,
        selectedSummaryColor = accentColor,
        selectedContainerColor = Color.Transparent,
        selectedIndicatorColor = accentColor,
    )
    val scrimBase = menuGlassScrim(dark, scheme.onSurface)

    MiuixPopupUtils.PopupLayout(
        visible = visibleState,
        enterTransition = EnterTransition.None,
        exitTransition = ExitTransition.None,
        enableWindowDim = false,
        enableBackHandler = false,
        dimEnterTransition = null,
        dimExitTransition = null,
        renderInRootScaffold = false,
    ) {
        BackHandler(enabled = show) { latestDismissRequest() }
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val windowSize = LocalWindowInfo.current.containerSize
        val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
        // 与 WindowListPopup 保持一致的 8dp 锚点垂直间距，不再把系统栏高度混进 popupMargin：
        // Miuix 的 PopupPositionProvider 把 popupMargin 用作「菜单与锚点的空隙」，系统栏与挖孔应扣在 displayBounds 上。
        val positionProvider = ListPopupDefaults.DropdownPositionProvider
        val margins = positionProvider.getMargins()
        var hostOrigin by remember { mutableStateOf(IntOffset.Zero) }
        var hostSize by remember { mutableStateOf(IntSize.Zero) }
        var popupSize by remember { mutableStateOf(IntSize.Zero) }

        val popupMargin = with(density) {
            IntRect(
                left = margins.calculateLeftPadding(layoutDirection).roundToPx(),
                top = margins.calculateTopPadding().roundToPx(),
                right = margins.calculateRightPadding(layoutDirection).roundToPx(),
                bottom = margins.calculateBottomPadding().roundToPx(),
            )
        }
        val anchorInHost = IntRect(
            left = parentBounds.left - hostOrigin.x,
            top = parentBounds.top - hostOrigin.y,
            right = parentBounds.right - hostOrigin.x,
            bottom = parentBounds.bottom - hostOrigin.y,
        )
        val displayBounds = with(density) {
            overlayDropdownDisplayBounds(
                hostOrigin = hostOrigin,
                hostSize = hostSize,
                windowSize = windowSize,
                safeLeft = safeInsets.getLeft(this, layoutDirection),
                safeTop = safeInsets.getTop(this),
                safeRight = safeInsets.getRight(this, layoutDirection),
                safeBottom = safeInsets.getBottom(this),
                edgeHorizontal = Dimens.gapM.roundToPx(),
            )
        }
        val positioned = parentBounds != IntRect.Zero &&
            hostSize.width > 0 && hostSize.height > 0 &&
            popupSize.width > 0 && popupSize.height > 0
        val offset = if (positioned) {
            positionProvider.calculatePosition(
                anchorBounds = anchorInHost,
                windowBounds = displayBounds,
                layoutDirection = layoutDirection,
                popupContentSize = popupSize,
                popupMargin = popupMargin,
                alignment = PopupPositionProvider.Align.End,
            )
        } else {
            IntOffset.Zero
        }
        val maxPopupHeight = with(density) {
            val available = (displayBounds.height - popupMargin.top - popupMargin.bottom).coerceAtLeast(0)
            if (available > 0) available.toDp() else Dp.Unspecified
        }
        val pivotX = if (positioned) {
            val anchorCenterX = (anchorInHost.left + anchorInHost.right) / 2f
            ((anchorCenterX - offset.x) / popupSize.width.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }
        val pivotY = if (positioned && offset.y + popupSize.height <= anchorInHost.top + 8) 1f else 0f

        MiuixTheme(colors = scheme, textStyles = textStyles) {
            CompositionLocalProvider(
                LocalContentColor provides contentColor,
                LocalDismissState provides { latestDismissRequest() },
                LocalOverlayBackdrop provides null,
                LocalOverlayBackdropRegistry provides null,
                LocalBarButtonGroup provides null,
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .onGloballyPositioned { coords ->
                            hostOrigin = coords.positionInWindow().round()
                            hostSize = coords.size
                        }
                        // 在绘制阶段读取动画进度，开合期间零重组。
                        .drawBehind {
                            val a = scrimBase.alpha * effectsProgress.value.coerceIn(0f, 1f)
                            if (a > 0f) drawRect(scrimBase.copy(alpha = a))
                        }
                        .pointerInput(Unit) {
                            detectTapGestures { latestDismissRequest() }
                        },
                ) {
                    Box(
                        Modifier
                            .offset { offset }
                            .onSizeChanged { popupSize = it }
                            .graphicsLayer {
                                val fade = effectsProgress.value.coerceIn(0f, 1f)
                                val scaleVal = scaleProgress.value.coerceIn(0f, 1.05f)
                                alpha = if (positioned) fade else 0f
                                val s = 0.86f + 0.14f * scaleVal
                                scaleX = s
                                scaleY = s
                                transformOrigin = TransformOrigin(pivotX, pivotY)
                            }
                            .widthIn(min = ListPopupDefaults.MinWidth)
                            .then(if (maxPopupHeight != Dp.Unspecified) Modifier.heightIn(max = maxPopupHeight) else Modifier)
                            .blockTouchesBelow()
                            .popupGlassSurface(
                                backdrop = backdrop,
                                pageColor = pageColor,
                                tintColor = container,
                                inkColor = scheme.onSurface,
                                topAlpha = topAlpha,
                                bottomAlpha = bottomAlpha,
                                blurRadius = popupGlassBlurMenu(softGlass),
                                topCornerRadius = AppShapes.radiusPopup,
                                bottomCornerRadius = AppShapes.radiusPopup,
                                dark = dark,
                                softGlass = softGlass,
                            ),
                    ) {
                        ListPopupColumn {
                            latestItems.forEachIndexed { index, item ->
                                DropdownImpl(
                                    item = item,
                                    optionSize = latestItems.size,
                                    isSelected = item.selected,
                                    index = index,
                                    dropdownColors = dropdownColors,
                                    enabled = item.enabled,
                                    onSelectedIndexChange = { i -> latestOnItemClick(i) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FollowHostSystemBarAppearance() {
    val host = LocalActivity.current?.window ?: return
    val view = LocalView.current
    val popup = (view.parent as? DialogWindowProvider)?.window ?: return
    SideEffect {
        // 正文还露在弹层后面，系统栏图标继续随阅读页的纸色取深浅。
        val hostBars = WindowCompat.getInsetsController(host, host.decorView)
        WindowCompat.getInsetsController(popup, view).apply {
            isAppearanceLightStatusBars = hostBars.isAppearanceLightStatusBars
            isAppearanceLightNavigationBars = hostBars.isAppearanceLightNavigationBars
        }
    }
}

/**
 * 玻璃卡片的边：一道白色细线，上亮下淡，呼应顶栏玻璃圆和底部胶囊的边缘高光。
 * 这里用竖向渐变画顶光。描边和卡片都沿 [AppShapes.radiusPopup] 的连续圆角绘制。
 * 画在卡片的内容里（在 Miuix 展开动画的裁切以内），展开时跟着卡片一起长出来。线一半落在裁切外面，粗档画出来是一道细线。
 *
 * **这里用 SrcOver 混合**。Plus 边缘高光要求底下不透明 ——
 * 主窗口里的玻璃底下是页面，没事；弹层是自己的透明窗口，卡片只有 [POPUP_GLASS_ALPHA_LIGHT] 那么厚，
 * Plus 把高光那一圈的**透明度**也加满了，透出窗口底下的黑：beta.5 借 `drawBackdrop` 画成一圈纯黑，
 * beta.6 直接画着色器，那一圈成了「卡片叠在黑底上」的灰，中间剩一块直角的亮矩形（真机截图量过：亮块 242 = 卡片叠在页面上，灰圈 217 = 卡片叠在纯黑上）。
 * 白线按普通的 SrcOver 画，只会提亮，不会把卡片变不透明。
 */
@Composable
private fun GlassRim(dark: Boolean, modifier: Modifier) {
    val top = Color.White.copy(alpha = if (dark) POPUP_RIM_TOP_ALPHA_DARK else POPUP_RIM_TOP_ALPHA_LIGHT)
    val bottom = Color.White.copy(alpha = if (dark) POPUP_RIM_BOTTOM_ALPHA_DARK else POPUP_RIM_BOTTOM_ALPHA_LIGHT)
    val squircleEnabled = isSquircleEnabled()
    Box(
        modifier.drawWithCache {
            val outline = Path().apply {
                addSquircleRect(
                    width = size.width,
                    height = size.height,
                    cornerRadius = AppShapes.radiusPopup.toPx(),
                    squircleEnabled = squircleEnabled,
                )
            }
            val stroke = Stroke(width = Dimens.strokeThick.toPx())
            val brush = Brush.verticalGradient(listOf(top, bottom))
            onDrawBehind { drawPath(outline, brush, style = stroke) }
        },
    )
}

/**
 * Miuix 的 `ListPopupContent` 从 `surfaceContainer` 画固定 16dp 的底。
 * 底色交给内容层绘制，窗口依然沿用 Miuix 的定位和展开动画。
 * colors 版的 MiuixTheme 不提供 LocalContentColor（见 ReaderThemeScope），照外层的补上。
 */
@Composable
private fun TransparentPopupBackground(
    base: Colors,
    textStyles: TextStyles,
    contentColor: Color,
    dimColor: Color = base.windowDimming,
    content: @Composable () -> Unit,
) {
    MiuixTheme(
        colors = base.copy(surfaceContainer = Color.Transparent, windowDimming = dimColor),
        textStyles = textStyles,
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor, content = content)
    }
}

/** 大面积的弹层使用较厚的底色。用户选择实色卡片或系统关闭跨窗口模糊时，直接使用主题底色。 */
@Composable
internal fun popupPanelColor(color: Color): Color =
    if (LocalPopupStyle.current.usesGlass && rememberCrossWindowBlurEnabled() && color.alpha == 1f) {
        color.copy(alpha = POPUP_PANEL_ALPHA)
    } else {
        color
    }

internal const val POPUP_PANEL_ALPHA = 0.94f

/**
 * 应用启用玻璃效果后，再跟随系统跨窗口模糊开关。省电模式、开发者选项会随时关掉它。
 * 弹层据此决定玻璃还是实色：没有模糊垫着的半透明卡片是读不了的
 */
@Composable
internal fun rememberCrossWindowBlurEnabled(): Boolean {
    if (!supportsGlassEffects()) return false
    val context = LocalContext.current
    val windowManager = remember(context) { context.getSystemService(WindowManager::class.java) }
    var enabled by remember(windowManager) { mutableStateOf(windowManager?.isCrossWindowBlurEnabled == true) }
    DisposableEffect(windowManager) {
        if (windowManager == null) return@DisposableEffect onDispose { }
        val listener = Consumer<Boolean> { enabled = it }
        windowManager.addCrossWindowBlurEnabledListener(listener)
        onDispose { windowManager.removeCrossWindowBlurEnabledListener(listener) }
    }
    return enabled
}

internal fun popupGlassAlpha(dark: Boolean): Float = if (dark) POPUP_GLASS_ALPHA_DARK else POPUP_GLASS_ALPHA_LIGHT

/**
 * 玻璃卡片最坏时的底色：卡片色按 [popupGlassAlpha] 叠在和字反着的一片纯色上（浅色主题纯黑、深色主题纯白）。
 * 卡片上各种字的颜色都按它推、对比度也按它测（CoverGlassTest）
 */
internal fun popupGlassFloor(container: Color, dark: Boolean): Color {
    val under = if (dark) Color.White else Color.Black
    val a = popupGlassAlpha(dark)
    return Color(
        red = container.red * a + under.red * (1 - a),
        green = container.green * a + under.green * (1 - a),
        blue = container.blue * a + under.blue * (1 - a),
    )
}

// 卡片叠多厚：CoverGlassTest 按所有预设和几组极端配色算「正文最少要多厚」，这里往上取整。
// 再薄的话说明小字、选中项要推得太狠，和正文分不出层级
internal const val POPUP_GLASS_ALPHA_LIGHT = 0.85f
internal const val POPUP_GLASS_ALPHA_DARK = 0.85f

/**
 * 卡片边那道线的上下两头：上头亮（顶光照着的那条边），往下渐渐淡下去。浅色下卡片本身就白，线只是把边磨亮一点；
 * 深色下靠它分出卡片的轮廓。平均下来和从前那道匀称的线（浅 0.6 / 深 0.14）差不多亮
 */
/**
 * 计算同窗口锚点菜单在宿主坐标系里的可用边界：把窗口级系统栏 / 挖孔留白折算到宿主局部坐标，
 * 再给左右两侧补一点屏幕安全边距，避免靠边网格书封的菜单直接贴在 x=0 上。
 */
internal fun overlayDropdownDisplayBounds(
    hostOrigin: IntOffset,
    hostSize: IntSize,
    windowSize: IntSize,
    safeLeft: Int,
    safeTop: Int,
    safeRight: Int,
    safeBottom: Int,
    edgeHorizontal: Int,
): IntRect {
    if (hostSize.width <= 0 || hostSize.height <= 0) return IntRect.Zero
    val winW = windowSize.width.takeIf { it > 0 } ?: (hostOrigin.x + hostSize.width)
    val winH = windowSize.height.takeIf { it > 0 } ?: (hostOrigin.y + hostSize.height)
    val insetLeft = (safeLeft - hostOrigin.x).coerceAtLeast(0)
    val insetTop = (safeTop - hostOrigin.y).coerceAtLeast(0)
    val insetRight = (safeRight - (winW - hostOrigin.x - hostSize.width)).coerceAtLeast(0)
    val insetBottom = (safeBottom - (winH - hostOrigin.y - hostSize.height)).coerceAtLeast(0)
    val left = (insetLeft + edgeHorizontal).coerceAtMost(hostSize.width)
    val right = (hostSize.width - insetRight - edgeHorizontal).coerceAtLeast(left)
    val top = insetTop.coerceAtMost(hostSize.height)
    val bottom = (hostSize.height - insetBottom).coerceAtLeast(top)
    return IntRect(left = left, top = top, right = right, bottom = bottom)
}

private const val POPUP_RIM_TOP_ALPHA_LIGHT = 0.9f
private const val POPUP_RIM_BOTTOM_ALPHA_LIGHT = 0.35f
private const val POPUP_RIM_TOP_ALPHA_DARK = 0.24f
private const val POPUP_RIM_BOTTOM_ALPHA_DARK = 0.06f
