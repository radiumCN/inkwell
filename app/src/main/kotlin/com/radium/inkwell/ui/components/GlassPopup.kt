package com.radium.inkwell.ui.components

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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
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
 *   卡片本身用 [popupGlassSurface] 根据材质对页面图层降采样并局部模糊，底层页面保持清晰不糊、仅叠极轻遮罩与顶缘高光。
 * - **跨窗口与实色降级**：不在 `AppScaffold` 内、Android 12 及以下、WebView 页、系统关闭跨窗口模糊或
 *   `enableWindowBackdrop = false`（阅读设置内菜单）时，沿用 [WindowListPopup]；支持跨窗口模糊时叠 [DialogWindowBlur]，
 *   关闭模糊时退回实色卡片。
 *
 * 正文、说明与选中项在黑白底及顶端柔光下均需达到 4.5:1。两种宿主由 [dropdownMaterial] 统一配色。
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
    // 锚点留在页面。展开到完全退场期间只锁定宿主，取样源和材质跟随实时状态。
    var active by remember { mutableStateOf(show) }
    if (show) active = true
    val currentPopupStyle = LocalPopupStyle.current
    val preferGlass = currentPopupStyle.usesGlass
    val overlayBackdrop = currentOverlayBackdrop()
    val useOverlay = remember(active) {
        active && enableWindowBackdrop && preferGlass && overlayBackdrop != null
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
            latestDismissFinished()
        }
    }

    if (useOverlay) {
        OverlayGlassDropdownPopup(
            show = show,
            active = active,
            backdrop = overlayBackdrop,
            pageColor = pageColor,
            scheme = scheme,
            textStyles = textStyles,
            items = currentItems,
            style = currentPopupStyle,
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
            // 锚点一直留在页面，只有窗口实际存在时才推算文字对比度。
            // 侧滑露出书架和设置页时，关闭的菜单无需做这些工作。退场期间窗口仍在组合中。
            val material = rememberDropdownMaterial(
                scheme, if (enableWindowBackdrop) currentPopupStyle else PopupStyle.SOLID, overlay = false,
            )
            val colors = material.dropdownColors()
            val dark = isDarkTheme(scheme)
            val glass = material.style.usesGlass
            val softGlass = material.style.isSoftGlass
            if (glass) DialogWindowBlur(visible = show)
            if (!enableWindowBackdrop) FollowHostSystemBarAppearance()
            val dismiss = LocalDismissState.current
            val surface = Modifier.squircleSurface(material.container, AppShapes.radiusPopup)
            Box(
                if (softGlass) surface.softGlassEdge(material.container, AppShapes.radiusPopup, dark)
                else surface,
            ) {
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
                if (glass && !softGlass) {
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
    backdrop: LayerBackdrop?,
    pageColor: Color,
    scheme: Colors,
    textStyles: TextStyles,
    items: List<DropdownItem>,
    style: PopupStyle,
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
    val material = rememberDropdownMaterial(
        scheme, if (backdrop == null) PopupStyle.SOLID else style, overlay = true,
    )
    val softGlass = material.style.isSoftGlass
    val dropdownColors = material.dropdownColors()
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
                LocalContentColor provides material.content,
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
                                backdrop = backdrop.takeIf { material.style.usesGlass },
                                pageColor = pageColor,
                                tintColor = material.container,
                                inkColor = scheme.onSurface,
                                topAlpha = material.topAlpha,
                                bottomAlpha = material.bottomAlpha,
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
 * 白线按普通的 SrcOver 画，避免展开时透明窗口的边缘出现暗圈。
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

internal data class DropdownMaterial(
    val style: PopupStyle,
    val container: Color,
    val topAlpha: Float,
    val bottomAlpha: Float,
    val content: Color,
    val summary: Color,
    val accent: Color,
)

/**
 * 同窗口菜单的最薄处既可能透出纯黑，也可能透出纯白并叠上顶光。实色首帧与渐变底部都在这两端之内。
 * 夜色纸张的卡色比面板亮，若顶端过薄，先用底部那档厚度保留玻璃。自定义配色仍无法兼顾时才退实色。
 * 独立窗口只模糊窗口背后的页面，菜单本身始终不透底，柔光仍需计入白光。
 */
internal fun Colors.dropdownMaterial(style: PopupStyle, overlay: Boolean): DropdownMaterial {
    val container = surfaceContainer.copy(alpha = 1f)
    val dark = isDarkTheme(this)
    val soft = style.isSoftGlass
    val bottom = if (overlay) menuGlassBottomAlpha(dark, soft) else 1f
    fun glass(top: Float): DropdownMaterial? {
        val contrast = GlassContrast.over(container.copy(alpha = top), dark, soft) ?: return null
        return DropdownMaterial(
            style, container, top, bottom,
            content = contrast.readable(onSurfaceContainer),
            summary = contrast.readable(onSurfaceVariantSummary),
            accent = contrast.readable(primary),
        )
    }
    if (style.usesGlass) {
        if (overlay) glass(menuGlassTopAlpha(dark, soft))?.let { return it }
        glass(bottom)?.let { return it }
    }
    fun solid(color: Color) = AppThemes.readableOn(color.compositeOver(container), container)
    return DropdownMaterial(
        PopupStyle.SOLID, container, 1f, 1f,
        content = solid(onSurfaceContainer),
        summary = solid(onSurfaceVariantSummary),
        accent = solid(primary),
    )
}

@Composable
private fun rememberDropdownMaterial(scheme: Colors, style: PopupStyle, overlay: Boolean): DropdownMaterial =
    // Miuix 的 Colors 原地改值，以具体槽位作 key。
    remember(
        scheme.surface, scheme.surfaceContainer, scheme.onSurfaceContainer,
        scheme.onSurfaceVariantSummary, scheme.primary, style, overlay,
    ) { scheme.dropdownMaterial(style, overlay) }

@Composable
private fun DropdownMaterial.dropdownColors() = DropdownDefaults.dropdownColors(
    contentColor = content,
    summaryColor = summary,
    containerColor = Color.Transparent,
    selectedContentColor = accent,
    selectedSummaryColor = accent,
    selectedContainerColor = Color.Transparent,
    selectedIndicatorColor = accent,
)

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
