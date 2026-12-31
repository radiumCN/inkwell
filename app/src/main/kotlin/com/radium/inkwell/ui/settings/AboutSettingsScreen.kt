package com.radium.inkwell.ui.settings

import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.polls.ReaderPollViewModel
import com.radium.inkwell.ui.polls.ReaderPollHost
import org.koin.compose.viewmodel.koinViewModel
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.SectionHeader
import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.components.NO_BROWSER_MESSAGE
import com.radium.inkwell.ui.components.rememberExternalLinkOpener
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.update.BundledReleaseNotes
import com.radium.inkwell.update.UpdateChecker
import com.radium.inkwell.update.loadBundledReleaseNotes
import com.radium.inkwell.ui.components.AppAlertDialog
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.rememberBarBlurDeferral
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import com.radium.inkwell.ui.components.AppToolbar
import com.radium.inkwell.ui.components.BackButton
import com.radium.inkwell.ui.components.FlowBackground
import com.radium.inkwell.ui.components.ToolbarTitle
import com.radium.inkwell.ui.components.headerBarColor
import com.radium.inkwell.ui.theme.AppShapes
import com.radium.inkwell.util.AppIconManager
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.round

/** 网页版 / 官网，与 README 里的 book.skylark.run 同一处 */
private const val SITE_URL = "https://book.skylark.run"

/**
 * 连点头部的版本号几下打开开发者模式（同系统设置的 7 下）；从第 [DEV_TAPS_HINT_FROM] 下起提示还差几下。
 * 从前连点的是「应用信息」里的「版本」行，那一行现在点开是这一版的更新内容，两件事不抢同一次点击。
 */
private const val DEV_TAPS = 7
private const val DEV_TAPS_HINT_FROM = 3
/** 两下之间超过这个间隔就从头数：隔了半天又点一下，不该接着上次的数 */
private const val DEV_TAP_WINDOW_MS = 1500L

/**
 * 关于页。头部展示流动的彩色底、当前桌面图标、应用名和版本。
 *
 * 顶栏因此用窄栏 [AppToolbar] 而不是大标题栏：头部本身就是这一页的「标题」，再压一行 32sp 的「关于」是重复。
 * 玻璃顶栏随头部滚动逐渐叠上页面底色。没有取样层时保持不透明，两种情况下标题都随滚动淡入。
 */
@Composable
fun AboutSettingsScreen(
    onBack: () -> Unit,
    onOpenFeedback: () -> Unit,
    onOpenDisclaimer: () -> Unit,
    onOpenDeveloper: () -> Unit,
) {
    val context = LocalContext.current
    val appPrefs = koinInject<AppPrefs>()
    val scope = rememberCoroutineScope()
    val developerMode = appPrefs.developerModeState.collectAsStateWithLifecycle().value ?: false
    val messages = remember { MessageBus() }
    // 官网、源码地址：先问一句再跳去浏览器（见 rememberExternalLinkOpener）
    val links = rememberExternalLinkOpener { messages.emit(NO_BROWSER_MESSAGE) }
    val snackbar = rememberAppSnackbarHostState()
    CollectMessages(messages, snackbar)
    val polls: ReaderPollViewModel = koinViewModel()
    val invite by polls.invitation.collectAsStateWithLifecycle()
    ReaderPollHost(polls, true, snackbar)
    var versionTaps by remember { mutableIntStateOf(0) }
    var lastTapAt by remember { mutableLongStateOf(0L) }
    val currentVersion = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "?"
    }
    val onVersionTap: () -> Unit = {
        if (developerMode) {
            messages.emit("已处于开发者模式")
        } else {
            val now = SystemClock.uptimeMillis()
            versionTaps = if (now - lastTapAt > DEV_TAP_WINDOW_MS) 1 else versionTaps + 1
            lastTapAt = now
            val left = DEV_TAPS - versionTaps
            when {
                left <= 0 -> {
                    versionTaps = 0
                    scope.launch { appPrefs.setDeveloperMode(true) }
                    messages.emit("已开启开发者模式")
                }
                versionTaps >= DEV_TAPS_HINT_FROM ->
                    messages.emit("再点 $left 次进入开发者模式")
            }
        }
    }
    // 这一版的更新说明（随安装包带的，见 BundledReleaseNotes）。外层 null = 还在读；读完了 notes 为 null = 这个包没带
    val bundledNotes by produceState<NotesLoad?>(null, context) {
        value = NotesLoad(loadBundledReleaseNotes(context.assets))
    }
    var showNotes by remember { mutableStateOf(false) }
    var showRewardCode by rememberSaveable { mutableStateOf(false) }

    val pageColor = settingsPageColor()
    val scroll = rememberScrollState()
    var heroHeight by remember { mutableIntStateOf(0) }
    var barHeight by remember { mutableIntStateOf(0) }
    var overscrollOffset by remember { mutableFloatStateOf(0f) }
    // 头部滚上去了多少：0 = 停在顶部，1 = 头部底边到了栏底边（整个头部都在栏下面了）
    val collapse by remember {
        derivedStateOf {
            val range = heroHeight - barHeight
            if (range <= 0) 0f else (scroll.value.toFloat() / range).coerceIn(0f, 1f)
        }
    }
    AppScaffold(
        containerColor = pageColor,
        deferBarBlur = rememberBarBlurDeferral(scroll),
        maxContentWidth = androidx.compose.ui.unit.Dp.Unspecified,
        topBar = {
            AppToolbar(
                modifier = Modifier.onSizeChanged { barHeight = it.height },
                navigationIcon = { BackButton(onClick = onBack) },
                containerColor = headerBarColor(pageColor, pageColor.copy(alpha = collapse)) { scroll.value == 0 },
            ) {
                // 标题等头部快滚完了才出来：头部里的应用名还看得见时，栏上再写一个「关于」是两个标题
                ToolbarTitle("关于", Modifier.graphicsLayer { alpha = ((collapse - 0.6f) / 0.4f).coerceIn(0f, 1f) })
            }
        },
        snackbarHost = { AppSnackbarHost(snackbar) },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding.horizontalOnly()).clipToBounds()) {
            if (heroHeight > 0) {
                AboutHeroBackground(
                    pageColor = pageColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .wrapContentHeight(Alignment.Top, unbounded = true)
                        .height(with(LocalDensity.current) { heroHeight.toDp() })
                        .graphicsLayer {
                            // 下拉时从屏幕顶部拉长背景，底边随头部移动。常规滚动时背景跟随头部上移。
                            val offset = round(overscrollOffset)
                            transformOrigin = TransformOrigin(0.5f, 0f)
                            translationY = offset.coerceAtMost(0f) - scroll.value
                            scaleY = 1f + offset.coerceAtLeast(0f) / size.height
                        },
                )
            }
            Column(
                Modifier
                    .fillMaxSize()
                    .pageScroll { overscrollOffset = it }
                    .verticalScroll(scroll, overscrollEffect = null)
                    .padding(bottom = padding.calculateBottomPadding()),
            ) {
                AboutHero(
                    version = currentVersion,
                    topInset = padding.calculateTopPadding(),
                    onVersionTap = onVersionTap,
                    modifier = Modifier.onSizeChanged { heroHeight = it.height },
                )
                SectionHeader("支持")
                SettingGroup {
                    SettingRow(
                        title = "意见反馈",
                        onClick = onOpenFeedback,
                        position = SettingGroupPosition.First,
                    )
                    SettingRow(
                        title = "赞赏开发者",
                        value = "微信",
                        onClick = { showRewardCode = true },
                        position = SettingGroupPosition.Middle,
                    )
                    SettingRow(
                        title = "用户协议与免责声明",
                        onClick = onOpenDisclaimer,
                        position = if (developerMode) SettingGroupPosition.Middle else SettingGroupPosition.Last,
                    )
                    if (developerMode) {
                        SettingRow(
                            title = "开发者选项",
                            onClick = onOpenDeveloper,
                            position = SettingGroupPosition.Last,
                        )
                    }
                }
                SectionHeader("读者投票")
                SettingGroup {
                    val current = invite.poll
                    SwitchRow("接收读者投票邀请", checked = invite.enabled, onCheckedChange = polls::enable,
                        position = if (current == null) SettingGroupPosition.Alone else SettingGroupPosition.First)
                    if (current != null) {
                        SettingRow("参与本期读者投票", onClick = { polls.open(current.id) }, position = SettingGroupPosition.Last)
                    }
                }
                SectionHeader("应用信息")
                SettingGroup {
                    // 行尾带 ›，点开就是这一版改了什么（从前点了只在数「再点 N 次进入开发者模式」）
                    SettingRow(
                        title = "本版更新内容",
                        value = "v$currentVersion",
                        onClick = { showNotes = true },
                        position = SettingGroupPosition.First,
                    )
                    SettingRow(
                        title = "源码许可",
                        value = "MITNC-1.1",
                        onClick = { links.open("${UpdateChecker.REPO_URL}/blob/main/LICENSE") },
                        position = SettingGroupPosition.Middle,
                    )
                    SettingRow(
                        title = "官网（web）",
                        value = SITE_URL,
                        onClick = { links.open(SITE_URL) },
                        position = SettingGroupPosition.Middle,
                    )
                    SettingRow(
                        title = "源码地址",
                        value = UpdateChecker.REPO_URL,
                        onClick = { links.open(UpdateChecker.REPO_URL) },
                        position = SettingGroupPosition.Last,
                    )
                }
                Spacer(Modifier.height(Dimens.gapXL))
            }
        }
    }

    if (showRewardCode) {
        RewardCodeDialog(
            onDismiss = { showRewardCode = false },
            onSave = {
                showRewardCode = false
                scope.launch {
                    val saved = saveRewardCodeToGallery(context)
                    messages.emit(if (saved) "已保存到相册，可用微信「扫一扫」识别" else "保存失败，请稍后重试")
                }
            },
        )
    }

    if (showNotes) {
        val load = bundledNotes
        // 和「发现新版本」弹窗同一套排法：头部 + 分组的说明面板 + 一个按钮
        AppAlertDialog(
            onDismissRequest = { showNotes = false },
            title = null,
            confirmText = "知道了",
            dismissText = null,
            closeOnConfirm = true,
            onConfirm = { showNotes = false },
            scrollable = false,
            content = {
                CurrentVersionHero(
                    version = currentVersion,
                    dateLabel = releaseDateLabel(load?.notes?.date),
                    modifier = Modifier.padding(bottom = Dimens.gapXS),
                )
                ReleaseNotesPanel(
                    notes = load?.notes?.notes.orEmpty(),
                    // 还在读（几毫秒）就先空着，别闪一下「没有说明」
                    emptyText = if (load == null) "" else "这个安装包没有附带更新说明",
                )
            },
        )
    }
}

/** 读随包说明的结果；[notes] 为 null = 这个包没带（本地编的） */
private class NotesLoad(val notes: BundledReleaseNotes?)

@Composable
private fun AboutHeroBackground(pageColor: Color, modifier: Modifier = Modifier) {
    Box(modifier) {
        FlowBackground(baseColor = pageColor, modifier = Modifier.matchParentSize())
        Box(
            Modifier
                .matchParentSize()
                .background(Brush.verticalGradient(0.55f to pageColor.copy(alpha = 0f), 1f to pageColor)),
        )
    }
}

/**
 * 关于页头部：HyperOS 流动彩色底（[FlowBackground]）上放当前桌面图标、应用名、版本，底边化进页面底色。
 *
 * 图标取 [AppIconManager.current]（桌面上摆着的那款），裁成平滑圆角。
 */
@Composable
private fun AboutHero(
    version: String,
    topInset: Dp,
    /** 连点版本号进开发者模式（见 [DEV_TAPS]） */
    onVersionTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val icon = remember(context) { AppIconManager.current(context) }
    Column(
        modifier
            .fillMaxWidth()
            // 下边距比从前少一截：版本号那行撑到了触控下限 48dp，多出来的高度从这里还回去
            .padding(top = topInset + Dimens.gapXXL, bottom = Dimens.gapXXL + Dimens.gapS),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AppIconImage(
            icon = icon,
            size = Dimens.aboutHeroIcon,
            modifier = Modifier.squircleClip(AppShapes.radiusExtraLarge),
        )
        Text(
            "Inkwell",
            style = MiuixTheme.textStyles.title1,
            fontWeight = FontWeight.Bold,
            color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.padding(top = Dimens.gapM),
        )
        // 连点进开发者模式的地方。不给按压反馈：这是个彩蛋，点一下就闪一块灰反倒像坏了；
        // 可点区撑到触控下限，读屏照样念得到、点得到
        Box(
            Modifier
                .heightIn(min = Dimens.touchTarget)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onVersionTap,
                )
                .padding(horizontal = Dimens.gapM),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "v$version",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
