package com.radium.inkwell.ui.settings

import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.SectionHeader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.ui.bookshelf.BookshelfLayout
import com.radium.inkwell.ui.bookshelf.ShelfColumns
import com.radium.inkwell.ui.components.expandEnter
import com.radium.inkwell.ui.components.expandExit
import androidx.compose.animation.AnimatedVisibility
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.topBarScroll
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.PopupStyle
import com.radium.inkwell.ui.components.SpinnerSettingRow
import com.radium.inkwell.ui.components.PickerOption
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.util.AppIcon
import com.radium.inkwell.util.AppIconManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import com.radium.inkwell.ui.components.AppScaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun AppearanceSettingsScreen(
    onBack: () -> Unit,
    onOpenTheme: () -> Unit,
) {
    val context = LocalContext.current
    val appPrefs = koinInject<AppPrefs>()
    val scope = rememberCoroutineScope()
    val snackbar = rememberAppSnackbarHostState()
    // 提示走 MessageBus：新提示替换正在显示的那条，而不是排在它后面等 4 秒
    val messages = remember { MessageBus() }
    CollectMessages(messages, snackbar)
    // 读预热好的那份，第一帧就是真值（见 AppPrefs 的「设置页读的预热版」）
    val confirmExit = appPrefs.confirmExitState.collectAsStateWithLifecycle().value ?: false
    val themeMode = appPrefs.themeState.collectAsStateWithLifecycle().value?.mode
    val exploreEnabled = appPrefs.exploreEnabledState.collectAsStateWithLifecycle().value ?: true
    val duplicateHint = appPrefs.duplicateHintEnabledState.collectAsStateWithLifecycle().value ?: true
    val bookshelfLayout = appPrefs.bookshelfLayoutState.collectAsStateWithLifecycle().value ?: BookshelfLayout.GRID
    val bookshelfColumns = appPrefs.bookshelfColumnsState.collectAsStateWithLifecycle().value ?: ShelfColumns.DEFAULT
    val bookshelfListShowCover = appPrefs.bookshelfListShowCoverState.collectAsStateWithLifecycle().value ?: true
    val bookshelfShowSortEntry = appPrefs.bookshelfShowSortEntryState.collectAsStateWithLifecycle().value ?: true
    val popupStyle = appPrefs.popupStyleState.collectAsStateWithLifecycle().value ?: PopupStyle.GLASS
    var appIcon by remember(context) { mutableStateOf<AppIcon?>(null) }
    var showIconPicker by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        // 查桌面 alias 要逐个访问 PackageManager，让页面首帧先画出来。
        appIcon = withContext(Dispatchers.IO) { AppIconManager.current(context) }
    }

    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()
    AppScaffold(
        modifier = Modifier.topBarScroll(topBarScroll),
        containerColor = pageColor,
        topBar = { AppTopBar("外观", topBarScroll, onBack = onBack, containerColor = pageColor) },
        snackbarHost = { AppSnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                // 顶栏、导航栏的高度都垫在滚动内容首尾：内容能滚到玻璃顶栏和手势条下面（见 AppScaffold）
                .padding(padding.horizontalOnly())
                .pageScroll()
                .verticalScroll(rememberScrollState(), overscrollEffect = null)
                .padding(top = padding.calculateTopPadding() + Dimens.gapS, bottom = padding.calculateBottomPadding()),
        ) {
            SectionHeader("应用")
            SettingGroup {
                SettingRow(
                    title = "主题外观",
                    trailing = {
                        themeMode?.let { mode ->
                            AppearanceValue(mode.label) {
                                Spacer(Modifier.size(Dimens.iconSm).background(MiuixTheme.colorScheme.primary, CircleShape))
                            }
                        }
                    },
                    onClick = onOpenTheme,
                    position = SettingGroupPosition.First,
                )
                SettingRow(
                    title = "应用图标",
                    trailing = {
                        appIcon?.let { icon ->
                            AppearanceValue(icon.label) {
                                AppIconImage(icon, Dimens.iconMd, Modifier.squircleClip(AppShapes.radiusSmall))
                            }
                        }
                    },
                    onClick = if (appIcon != null) ({ showIconPicker = true }) else null,
                    position = SettingGroupPosition.Middle,
                )
                SwitchRow(
                    title = "退出前确认",
                    subtitle = "在书架首页返回桌面前询问一次",
                    checked = confirmExit,
                    onCheckedChange = { on -> scope.launch { appPrefs.setConfirmExit(on) } },
                    position = SettingGroupPosition.Last,
                    compact = true,
                )
            }
            SectionHeader("弹层风格")
            PopupStyleCard(
                selected = popupStyle,
                onSelect = { style -> scope.launch { appPrefs.setPopupStyle(style) } },
            )
            SectionHeader("搜索")
            SettingGroup {
                SwitchRow(
                    title = "显示「发现」入口",
                    subtitle = "有可用的发现来源时，在搜索页显示",
                    checked = exploreEnabled,
                    onCheckedChange = { on -> scope.launch { appPrefs.setExploreEnabled(on) } },
                    position = SettingGroupPosition.Alone,
                    compact = true,
                )
            }
            SectionHeader("书架")
            SettingGroup {
                SpinnerSettingRow(
                    title = "书架显示",
                    options = BookshelfLayout.entries.map {
                        PickerOption(
                            id = it.name,
                            label = it.label,
                            subtitle = when (it) {
                                BookshelfLayout.GRID -> "封面网格，一屏多本书"
                                BookshelfLayout.LIST -> "小封面 + 书名作者与最新章"
                            },
                        )
                    },
                    selectedId = bookshelfLayout.name,
                    onSelect = { opt ->
                        runCatching { BookshelfLayout.valueOf(opt.id) }.getOrNull()?.let { picked ->
                            scope.launch { appPrefs.setBookshelfLayout(picked) }
                        }
                    },
                    position = SettingGroupPosition.First,
                )
                // 每行几本只对网格有意义：切到列表就收起
                AnimatedVisibility(
                    visible = bookshelfLayout == BookshelfLayout.GRID,
                    enter = expandEnter(),
                    exit = expandExit(),
                ) {
                    SpinnerSettingRow(
                        title = "每行本数",
                        subtitle = "双指捏合可调整，宽屏会自动多排",
                        options = ShelfColumns.OPTIONS.map { PickerOption(id = it.toString(), label = "$it 本") },
                        selectedId = bookshelfColumns.toString(),
                        onSelect = { picked -> scope.launch { appPrefs.setBookshelfColumns(picked.id.toInt()) } },
                        position = SettingGroupPosition.Middle,
                    )
                }
                // 无封面开关只对列表模式有意义：切回网格就收起
                AnimatedVisibility(
                    visible = bookshelfLayout == BookshelfLayout.LIST,
                    enter = expandEnter(),
                    exit = expandExit(),
                ) {
                    SwitchRow(
                        title = "列表显示封面",
                        subtitle = "关闭后隐藏左侧封面缩略图，释放空间展示更多书名与标签",
                        checked = bookshelfListShowCover,
                        onCheckedChange = { on -> scope.launch { appPrefs.setBookshelfListShowCover(on) } },
                        position = SettingGroupPosition.Middle,
                        compact = true,
                    )
                }
                SwitchRow(
                    title = "顶栏显示排序入口",
                    subtitle = "在书架顶栏胶囊中显示排序按钮，关闭后保持简洁顶栏",
                    checked = bookshelfShowSortEntry,
                    onCheckedChange = { on -> scope.launch { appPrefs.setBookshelfShowSortEntry(on) } },
                    position = SettingGroupPosition.Middle,
                    compact = true,
                )
                // 关掉只是书架上不再出那张提示卡；「设置 → 同步与存储 → 整理重复的书」照样能进去
                SwitchRow(
                    title = "提示重复的书",
                    subtitle = "同一本书在书架上有好几份时，书架顶上提示整理",
                    checked = duplicateHint,
                    onCheckedChange = { on -> scope.launch { appPrefs.setDuplicateHintEnabled(on) } },
                    position = SettingGroupPosition.Last,
                    compact = true,
                )
            }
            Spacer(Modifier.height(Dimens.gapXL))
        }
    }

    val selectedIcon = appIcon
    if (showIconPicker && selectedIcon != null) {
        AppIconSheet(
            selected = selectedIcon,
            onSelect = { picked ->
                showIconPicker = false
                if (picked != selectedIcon) {
                    AppIconManager.apply(context, picked)
                    appIcon = picked
                    messages.emit("已换成「${picked.label}」，桌面图标稍后刷新")
                }
            },
            onDismiss = { showIconPicker = false },
        )
    }
}

@Composable
private fun AppearanceValue(label: String, preview: @Composable () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
        if (LocalDensity.current.fontScale <= 1f) preview()
        Text(label, style = MiuixTheme.textStyles.body2, color = colors.onSurfaceVariantSummary)
        SettingsChevron(colors.onSurfaceVariantActions)
    }
}
