package com.radium.inkwell.ui.settings

import com.radium.inkwell.ui.bookshelf.rememberVisibleDuplicateCount
import com.radium.inkwell.ui.bookshelf.StandaloneDuplicateBooksSheet
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.SpinnerSettingRow
import com.radium.inkwell.data.repo.WebDavRepository
import com.radium.inkwell.data.repo.describeSyncError
import com.radium.inkwell.util.LocalNetworkPermissionMissing
import com.radium.inkwell.ui.stats.summarize
import kotlinx.coroutines.flow.flowOn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import com.radium.inkwell.core.cache.ReaderFileCaches
import com.radium.inkwell.data.repo.BookRepository
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.repo.ChapterContentCache
import com.radium.inkwell.data.repo.ReadingStatsRepository
import com.radium.inkwell.data.prefs.WebDavPrefs
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.components.PickerOption
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.topBarScroll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.rememberBarBlurDeferral
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置入口页：高频操作留在本页，细节进二级页。
 *
 * 排列：使用 → 数据 → 维护 → 版本 → 关于。检查更新主页一点即查；
 * 版本号固定页脚，不随列表长短上下漂移。
 *
 * 这里从前有一整块「隐私」分区，写着「查看隐藏书籍需要验证 / 长按书架标题后先验证指纹」。
 * 开关已搬进隐藏区内部；设置页里一个字都不提隐藏书籍。
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenReadingStats: () -> Unit,
    onOpenTagManage: () -> Unit,
    onOpenAppearance: () -> Unit,
    onOpenReading: () -> Unit,
    onOpenTranslationModels: () -> Unit,
    onOpenWebDav: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val books = koinInject<BookRepository>()
    val context = LocalContext.current
    val readingStats = koinInject<ReadingStatsRepository>()
    val webDavPrefs = koinInject<WebDavPrefs>()
    val syncConfig by webDavPrefs.config.collectAsStateWithLifecycle(initialValue = null)
    // 概览卡要的今日 / 连续 / 累计。整张表在内存里汇总，行数是「设备 × 天 × 书」，几千行而已
    val readingSummary by remember(readingStats) {
        readingStats.observeAll()
            .map { rows -> summarize(rows, LocalDate.now()) }
            .flowOn(Dispatchers.Default)
    }.collectAsStateWithLifecycle(initialValue = null)
    val webDavRepo = koinInject<WebDavRepository>()
    /** 概览卡上点了「立即同步」、还没回来 */
    var syncing by remember { mutableStateOf(false) }
    val appPrefs = koinInject<AppPrefs>()
    val scope = rememberCoroutineScope()
    val snackbar = rememberAppSnackbarHostState()
    // 提示一律走 MessageBus：emit 不挂起，转圈/「正在检查…」不必陪着提示多挂 4 秒，
    // 新提示也直接替换正在显示的那条
    val messages = remember { MessageBus() }
    CollectMessages(messages, snackbar)
    val updateCheck = rememberUpdateCheckState(messages)

    /**
     * 概览卡上的「立即同步」。跑在页面的协程作用域上：离开设置页就取消 —— 与 WebDAV 页的「立即同步」
     * 同一个取舍（那边跟着 ViewModel 走）。取消是安全的，同步本来就要扛住被进程回收（见 WebDavRepository）。
     * 局域网 NAS 缺「附近设备」权限时，授权的说明与系统弹框都在 WebDAV 页，直接把人带过去。
     */
    fun syncNow() {
        if (syncing) return
        syncing = true
        scope.launch {
            val result = webDavRepo.sync()
            syncing = false
            val error = result.exceptionOrNull()
            when {
                error is LocalNetworkPermissionMissing -> {
                    messages.emit(describeSyncError(error))
                    onOpenWebDav()
                }
                error != null -> messages.emit("同步失败：" + describeSyncError(error))
                else -> messages.emit(result.getOrDefault("同步完成"))
            }
        }
    }
    var confirmClearCache by remember { mutableStateOf(false) }
    var storage by remember { mutableStateOf<ChapterContentCache.Storage?>(null) }
    var derived by remember { mutableStateOf<ReaderFileCaches.Snapshot?>(null) }
    val cacheBytes = storage?.total?.bytes ?: -1L
    /** 正在删缓存：几千个文件要删一会儿，期间行上说一声、不许再点 */
    var clearingCache by remember { mutableStateOf(false) }
    var checkingCache by remember { mutableStateOf(false) }
    val pruneDays = appPrefs.cacheAutoPruneDaysState.collectAsStateWithLifecycle().value
        ?: AppPrefs.DEFAULT_CACHE_AUTO_PRUNE_DAYS
    val autoCheckUpdate = appPrefs.autoCheckUpdateState.collectAsStateWithLifecycle().value ?: true
    var showDuplicates by remember { mutableStateOf(false) }

    suspend fun refreshCacheSize() {
        storage = books.contentStorage()
        derived = withContext(Dispatchers.IO) { ReaderFileCaches.stats(context.cacheDir) }
    }

    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()
    val scroll = rememberLazyListState()
    AppScaffold(
        modifier = Modifier.topBarScroll(topBarScroll),
        containerColor = pageColor,
        deferBarBlur = rememberBarBlurDeferral(scroll),
        topBar = { AppTopBar("设置", topBarScroll, onBack = onBack, containerColor = pageColor) },
        snackbarHost = { AppSnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding.horizontalOnly()).pageScroll(),
            state = scroll,
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + Dimens.gapS,
                bottom = padding.calculateBottomPadding(),
            ),
            verticalArrangement = SettingsFooterArrangement,
            overscrollEffect = null,
        ) {
            item(key = "overview") {
                SettingsOverviewCard(
                    reading = readingSummary,
                    sync = syncConfig,
                    syncing = syncing,
                    onOpenStats = onOpenReadingStats,
                    onOpenWebDav = onOpenWebDav,
                    onSyncNow = ::syncNow,
                )
            }

            item(key = "reading") {
                Column {
                    SectionHeader("阅读与外观")
                    SettingGroup {
                        SettingRow(
                            title = "来源与净化",
                            icon = AppIcons.Notes,
                            onClick = onOpenReading,
                            position = SettingGroupPosition.First,
                        )
                        SettingRow(
                            title = "标签管理",
                            icon = AppIcons.Bookmark,
                            onClick = onOpenTagManage,
                            position = SettingGroupPosition.Middle,
                        )
                        SettingRow(
                            title = "外观",
                            icon = AppIcons.Background,
                            onClick = onOpenAppearance,
                            position = SettingGroupPosition.Middle,
                        )
                        SettingRow(
                            title = "翻译模型",
                            icon = AppIcons.Translate,
                            onClick = onOpenTranslationModels,
                            position = SettingGroupPosition.Last,
                        )
                    }
                }
            }

            item(key = "storage") {
                val duplicateCount = rememberVisibleDuplicateCount()
                LaunchedEffect(Unit) {
                    if (cacheBytes < 0) refreshCacheSize()
                }
                Column {
                    SectionHeader("同步与存储")
                    SettingGroup {
                        // 同步状态与「立即同步」在顶上的概览卡里，这一行只是进 WebDAV 页的入口
                        SettingRow(
                            title = "WebDAV 备份同步",
                            icon = AppIcons.UploadCloud,
                            onClick = onOpenWebDav,
                            position = SettingGroupPosition.First,
                        )
                        SpinnerSettingRow(
                            title = "自动清理已读缓存",
                            icon = AppIcons.Timer,
                            options = PRUNE_OPTIONS,
                            selectedId = pruneDays.toString(),
                            onSelect = { opt ->
                                opt.id.toIntOrNull()
                                    ?.takeIf { it in AppPrefs.CACHE_AUTO_PRUNE_DAYS_OPTIONS }
                                    ?.let { days -> scope.launch { appPrefs.setCacheAutoPruneDays(days) } }
                            },
                            position = SettingGroupPosition.Middle,
                        )
                        SettingRow(
                            title = "清除正文缓存",
                            icon = AppIcons.Delete,
                            value = when {
                                clearingCache -> "正在清除…"
                                checkingCache || cacheBytes < 0 -> "正在统计…"
                                cacheBytes == 0L -> "暂无缓存"
                                else -> formatSize(cacheBytes)
                            },
                            // 没东西可清、或正在清时不给点：从前「暂无缓存」照样能点，点了什么都不发生
                            onClick = if (cacheBytes > 0 && !clearingCache && !checkingCache) ({
                                checkingCache = true
                                scope.launch {
                                    try {
                                        storage = books.contentStorage()
                                        confirmClearCache = true
                                    } finally {
                                        checkingCache = false
                                    }
                                }
                            }) else null,
                            position = SettingGroupPosition.Middle,
                        )
                        derived?.let { usage ->
                            val bytes = usage.translations.bytes + usage.text.bytes
                            if (bytes > 0) SettingRow(
                                title = "自动管理的缓存",
                                icon = AppIcons.Folder,
                                value = formatSize(bytes),
                                subtitle = "译文 ${formatSize(usage.translations.bytes)} · TXT 索引和副本 ${formatSize(usage.text.bytes)}",
                                position = SettingGroupPosition.Middle,
                            )
                        }
                        // 书架上那张提示卡点了 ✕、或在外观里关了提示之后，从这里还能进去整理。
                        // 设置页一个字不提隐藏：只数、只整理没隐藏的书（见 rememberVisibleDuplicateCount）
                        SettingRow(
                            title = "整理重复的书",
                            icon = AppIcons.Copy,
                            value = when (duplicateCount) {
                                null -> null
                                0 -> "没有重复"
                                else -> "$duplicateCount 组"
                            },
                            onClick = if ((duplicateCount ?: 0) > 0) ({ showDuplicates = true }) else null,
                            position = SettingGroupPosition.Last,
                        )
                    }
                }
            }

            item(key = "updates") {
                Column {
                    SectionHeader("更新")
                    SettingGroup {
                        // 启动时在后台查到了新版：写「0.5.5 可更新」，没看过那一版的弹窗时再亮一个红点（同书架齿轮上那个）。
                        // 手动点击仍会重新联网确认最新版本，避免常驻进程停留在旧缓存（见 UpdateCheckState）。
                        SettingRow(
                            title = "检查更新",
                            icon = AppIcons.Update,
                            value = when {
                                updateCheck.downloadingPercent != null -> "正在下载 ${updateCheck.downloadingPercent}%"
                                updateCheck.checking -> "正在检查…"
                                updateCheck.readyVersion != null -> "${updateCheck.readyVersion} 待安装"
                                updateCheck.available != null -> "${updateCheck.available} 可更新"
                                else -> null
                            },
                            badge = updateCheck.dot && !updateCheck.checking,
                            onClick = updateCheck.check,
                            position = SettingGroupPosition.First,
                        )
                        SwitchRow(
                            title = "启动时检查更新",
                            icon = AppIcons.Refresh,
                            checked = autoCheckUpdate,
                            onCheckedChange = { on -> scope.launch { appPrefs.setAutoCheckUpdate(on) } },
                            position = SettingGroupPosition.Middle,
                        )
                        // 更新源 / 渠道从前单独占一个二级页（整页就这两行），现在直接摆在这里，点了从行上弹出选项
                        UpdateSourceRow(
                            current = updateCheck.source,
                            onPick = { picked -> scope.launch { appPrefs.setUpdateSource(picked) } },
                            icon = AppIcons.Link,
                            position = SettingGroupPosition.Middle,
                        )
                        UpdateChannelRow(
                            current = updateCheck.channel,
                            onPick = { picked -> scope.launch { appPrefs.setUpdateChannel(picked) } },
                            icon = AppIcons.Merge,
                            position = SettingGroupPosition.Last,
                        )
                    }
                }
            }

            item(key = "about") {
                SettingGroup {
                    SettingRow(
                        title = "关于",
                        icon = AppIcons.Info,
                        onClick = onOpenAbout,
                        position = SettingGroupPosition.Alone,
                    )
                }
            }

            item(key = "version") {
                Text(
                    "Inkwell  v${updateCheck.currentVersion}",
                    Modifier
                        .fillMaxWidth()
                        .padding(
                            start = Dimens.rowHorizontal,
                            end = Dimens.rowHorizontal,
                            top = Dimens.gapXL,
                            bottom = Dimens.gapXL,
                        ),
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }

    updateCheck.UpdateDialog()

    if (showDuplicates) {
        StandaloneDuplicateBooksSheet(messages = messages, onDismiss = { showDuplicates = false })
    }

    if (confirmClearCache) storage?.let { snapshot ->
        var includeProtected by remember { mutableStateOf(false) }
        val selected = if (includeProtected) snapshot.temporary + snapshot.protected else snapshot.temporary
        AppAlertDialog(
            onDismissRequest = { confirmClearCache = false },
            title = "清除正文缓存",
            text = buildString {
                if (selected.books > 0) {
                    append("将清除 ${selected.books} 本书的正文 ${formatSize(selected.text)} 和插图 ${formatSize(selected.images)}。")
                    append("书架和阅读进度会保留，再次阅读可能需要联网。")
                } else append("暂无可清除的临时正文。")
                if (snapshot.unfinished.books > 0) {
                    append("\n已跳过 ${snapshot.unfinished.books} 本有未完成任务的书。")
                }
            },
            confirmText = "清除",
            confirmEnabled = selected.bytes > 0,
            onConfirm = {
                confirmClearCache = false
                clearingCache = true
                scope.launch {
                    try {
                        val cleared = books.clearContentCache(includeProtected, snapshot)
                        refreshCacheSize()
                        messages.emit(if (cleared == selected.books) "已清除所选缓存" else "已清理 $cleared 本，跳过了有变化的书")
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        messages.emit("部分缓存未能清除，请稍后重试")
                    } finally {
                        clearingCache = false
                    }
                }
            },
        ) {
            if (snapshot.protected.books > 0) {
                SwitchRow(
                    title = "同时清除离线和旧版缓存",
                    subtitle = "${snapshot.protected.books} 本，共 ${formatSize(snapshot.protected.bytes)}",
                    checked = includeProtected,
                    onCheckedChange = { includeProtected = it },
                    position = SettingGroupPosition.Middle,
                    compact = true,
                )
            }
        }
    }
}

// Keep the version at the bottom when the sections fit within the viewport.
private object SettingsFooterArrangement : Arrangement.Vertical {
    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        var position = 0
        sizes.forEachIndexed { index, size ->
            if (index == sizes.lastIndex) position = maxOf(position, totalSize - size)
            outPositions[index] = position
            position += size
        }
    }
}

/** 自动清理已读缓存的几档（id 是天数，0 = 关闭）；与 [AppPrefs.CACHE_AUTO_PRUNE_DAYS_OPTIONS] 一致 */
private val PRUNE_OPTIONS = listOf(
    PickerOption(
        id = "0",
        label = "关闭",
        subtitle = "保留已读章节的正文缓存，可手动清除",
    ),
    PickerOption(
        id = "7",
        label = "7 天",
        subtitle = "清理当前进度之前、超过 7 天未回看的章节缓存",
    ),
    PickerOption(
        id = "14",
        label = "14 天",
        subtitle = "清理当前进度之前、超过 14 天未回看的章节缓存",
    ),
    PickerOption(
        id = "30",
        label = "30 天",
        subtitle = "清理当前进度之前、超过 30 天未回看的章节缓存",
    ),
)
