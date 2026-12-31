package com.radium.inkwell.ui.reader

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.radium.inkwell.ui.components.AppSlider
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.radium.inkwell.ui.components.AppIcons
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppIconButton
import com.radium.inkwell.ui.components.AppLoadingIndicator
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.EmptyState
import com.radium.inkwell.ui.components.ErrorState
import com.radium.inkwell.ui.components.FloatingGlassBar
import com.radium.inkwell.ui.components.PickerOption
import com.radium.inkwell.ui.components.SegmentedChoice
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.SheetPageHeader
import com.radium.inkwell.ui.components.SheetPages
import com.radium.inkwell.ui.components.SpinnerSettingRow
import com.radium.inkwell.ui.components.SwitchRow
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupPosition
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.sheetBottomInset
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private enum class SpeechPanel { CONTROLS, RATE, SETTINGS, VOICES }

private const val TTS_SETTINGS_ACTION = "com.android.settings.TTS_SETTINGS"
private const val MANAGE_VOICES = "系统语音设置"
private const val MISSING_VOICE_HINT = "请切换语音引擎，或在系统语音设置中添加中文音色。"
private const val NETWORK_VOICE_HINT = "联网音色可能将朗读文字发送给语音引擎的服务。"

private val speechRatePresets = listOf(4f, 5f, 6f)

@Composable
internal fun ReaderSpeechSheet(
    speech: ReaderSpeech,
    playback: State<SpeechState>,
    onDismiss: () -> Unit,
    onStop: () -> Unit,
    onRetry: () -> Unit,
) {
    // 浮层在独立宿主中显示。让控件直接订阅播放状态，避免引擎就绪后仍显示打开面板时的加载状态。
    val state by playback
    var page by remember { mutableStateOf(SpeechPanel.CONTROLS) }
    var settingsMessage by remember { mutableStateOf<String?>(null) }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val service = speech.service
        if (service != null) {
            service.retryVoice()
            settingsMessage = null
        } else {
            settingsMessage = "请重新打开朗读以检查已安装的音色。"
        }
    }
    val launch: (Intent) -> Boolean = { intent ->
        try {
            settingsLauncher.launch(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
    val manageVoices: () -> Unit = {
        val engineInstaller = (state.enginePackage ?: state.systemEngine)?.let { engine ->
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(engine)
        }
        settingsMessage = when {
            launch(Intent(TTS_SETTINGS_ACTION)) -> null
            engineInstaller != null && launch(engineInstaller) -> null
            launch(Intent(Settings.ACTION_SETTINGS)) -> "请在系统设置中搜索「文字转语音」或「文字转语音输出」。"
            else -> "无法打开系统设置，请手动搜索「文字转语音」。"
        }
    }
    val back: () -> Unit = {
        page = if (page == SpeechPanel.VOICES) SpeechPanel.SETTINGS else SpeechPanel.CONTROLS
    }
    AppBottomSheet(onDismissRequest = onDismiss, padNavigationBar = false) {
        val panelHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        SheetPages(
            page = page,
            root = SpeechPanel.CONTROLS,
            onBack = back,
            background = readerOverlayColor(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = (panelHeight * 0.65f).coerceAtMost(Dimens.sheetListMaxHeight)),
            wrapContentHeight = true,
        ) { current ->
            Column(Modifier.fillMaxWidth()) {
                if (current == SpeechPanel.CONTROLS) {
                    Box(Modifier.fillMaxWidth().height(Dimens.touchTarget)) {
                        Text(
                            "朗读",
                            modifier = Modifier.align(Alignment.Center),
                            style = MiuixTheme.textStyles.title4,
                            fontWeight = FontWeight.Medium,
                        )
                        AppIconButton(onClick = { dismiss {} }, modifier = Modifier.align(Alignment.CenterEnd)) {
                            Icon(AppIcons.ExpandMore, contentDescription = "收起朗读面板")
                        }
                    }
                } else {
                    SheetPageHeader(
                        when (current) {
                            SpeechPanel.RATE -> "朗读语速"
                            SpeechPanel.SETTINGS -> "播放设置"
                            else -> "朗读音色"
                        },
                        onBack = back,
                    )
                }
                val content = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .pageScroll()
                    .verticalScroll(rememberScrollState(), overscrollEffect = null)
                    .padding(
                        start = cardMargin(),
                        end = cardMargin(),
                        top = Dimens.gapS,
                        bottom = Dimens.gapS + sheetBottomInset(),
                    )
                Column(content, verticalArrangement = Arrangement.spacedBy(Dimens.gapS)) {
                    when (current) {
                        SpeechPanel.CONTROLS -> when (state.status) {
                            SpeechStatus.NO_VOICE -> {
                                val hasVoices = state.hasVoiceOptions
                                val hasEngines = state.engines.isNotEmpty()
                                val connectionError = state.voiceError
                                if (connectionError != null && !hasVoices) {
                                    ErrorState(
                                        title = "语音引擎暂不可用",
                                        message = settingsMessage ?: connectionError,
                                        onRetry = onRetry,
                                        secondaryLabel = if (hasEngines) "选择引擎" else MANAGE_VOICES,
                                        onSecondary = if (hasEngines) ({ page = SpeechPanel.SETTINGS }) else manageVoices,
                                    )
                                } else EmptyState(
                                    icon = AppIcons.VolumeUp,
                                    title = when {
                                        hasVoices -> "请选择朗读音色"
                                        hasEngines -> "当前引擎没有可用音色"
                                        else -> "没有可用的语音引擎"
                                    },
                                    hint = settingsMessage ?: when {
                                        hasVoices -> "可以选择当前引擎提供的音色，也可以切换引擎。"
                                        hasEngines -> MISSING_VOICE_HINT
                                        else -> "请在系统语音设置中检查已安装的引擎。"
                                    },
                                    actionLabel = when {
                                        hasVoices -> "选择音色"
                                        hasEngines -> "选择语音引擎"
                                        else -> MANAGE_VOICES
                                    },
                                    onAction = when {
                                        hasVoices -> ({ page = SpeechPanel.VOICES })
                                        hasEngines -> ({ page = SpeechPanel.SETTINGS })
                                        else -> manageVoices
                                    },
                                )
                            }
                            SpeechStatus.ERROR -> ErrorState(
                                title = "朗读已暂停",
                                message = state.error ?: "暂时无法播放",
                                onRetry = onRetry,
                            )
                            else -> SpeechTransport(state, speech)
                        }
                        SpeechPanel.RATE -> SpeechRateControl(state.rate, onChange = { speech.service?.setRate(it) })
                        SpeechPanel.SETTINGS -> ReaderGroup {
                            val systemLabel = state.engines.firstOrNull { it.packageName == state.systemEngine }?.label
                            val engineOptions = listOf(PickerOption("", "跟随系统", systemLabel)) +
                                state.engines.map { PickerOption(it.packageName, it.label) }
                            SpinnerSettingRow(
                                title = "语音引擎",
                                options = engineOptions,
                                subtitle = "首选引擎不可用时，系统可能回退",
                                selectedId = state.enginePackage.orEmpty(),
                                onSelect = { speech.service?.selectEngine(it.id.ifEmpty { null }) },
                                enabled = state.engines.isNotEmpty(),
                                position = SettingGroupPosition.First,
                            )
                            SettingRow(
                                title = "朗读音色",
                                value = state.voice?.let { selected ->
                                    val index = state.voices.indexOfFirst { it.name == selected.name }
                                    if (index < 0) "引擎默认音色" else voiceTitle(state.voices, index)
                                } ?: if (state.status == SpeechStatus.LOADING) "正在检查" else "未选择",
                                onClick = { page = SpeechPanel.VOICES },
                                position = SettingGroupPosition.Middle,
                            )
                            val timer = state.timer ?: state.savedTimer
                            SpinnerSettingRow(
                                title = "定时停止",
                                options = sleepTimers.map { minutes ->
                                    PickerOption(
                                        minutes?.toString().orEmpty(),
                                        when (minutes) {
                                            null -> "关闭"
                                            0 -> "本章结束"
                                            else -> "${minutes} 分钟"
                                        },
                                    )
                                },
                                selectedId = state.timer?.toString().orEmpty(),
                                onSelect = { speech.service?.setTimer(it.id.toIntOrNull()) },
                                position = if (timer == null) SettingGroupPosition.Last else SettingGroupPosition.Middle,
                            )
                            if (timer != null) {
                                SwitchRow(
                                    title = "下次沿用定时",
                                    subtitle = if (timer == 0) "每次朗读到本章结束时停止" else "每次开始朗读时重新计时 $timer 分钟",
                                    checked = state.savedTimer != null,
                                    onCheckedChange = { speech.service?.setRememberTimer(it) },
                                    position = SettingGroupPosition.Last,
                                )
                            }
                        }
                        SpeechPanel.VOICES -> {
                            val pending = state.pendingVoice
                            var showPending by remember(pending) { mutableStateOf(false) }
                            LaunchedEffect(pending) {
                                if (pending != null) {
                                    delay(VOICE_SWITCH_INDICATOR_DELAY_MS)
                                    showPending = true
                                }
                            }
                            if (state.hasDefaultVoice || state.voices.any { it.requiresNetwork }) {
                                ReaderGroup {
                                    SwitchRow(
                                        title = "记住联网和默认音色",
                                        subtitle = "下次朗读自动沿用所选音色。$NETWORK_VOICE_HINT",
                                        checked = state.rememberVoice,
                                        enabled = pending == null,
                                        onCheckedChange = { speech.service?.setRememberVoice(it, state.engineConnection) },
                                        position = SettingGroupPosition.Alone,
                                    )
                                }
                            }
                            ReaderGroup {
                                val defaultCount = if (state.hasDefaultVoice) 1 else 0
                                val size = state.voices.size + defaultCount + 1
                                if (state.hasDefaultVoice) {
                                    SpeechVoiceRow(
                                        choice = SpeechVoiceChoice(),
                                        state = state,
                                        showPending = showPending,
                                        title = "引擎默认音色",
                                        subtitle = "联网状态由引擎决定",
                                        position = SettingGroupPosition.First,
                                    ) { speech.service?.selectVoice(null, state.engineConnection) }
                                }
                                state.voices.forEachIndexed { index, voice ->
                                    SpeechVoiceRow(
                                        choice = SpeechVoiceChoice(voice.name),
                                        state = state,
                                        showPending = showPending,
                                        title = voiceTitle(state.voices, index),
                                        subtitle = voice.name,
                                        position = groupPosition(index + defaultCount, size),
                                    ) { speech.service?.selectVoice(voice.name, state.engineConnection) }
                                }
                                SettingRow(
                                    title = MANAGE_VOICES,
                                    subtitle = "管理已安装的引擎和音色",
                                    onClick = manageVoices,
                                    position = groupPosition(size - 1, size),
                                )
                            }
                            val message = settingsMessage ?: state.voiceError ?: when {
                                state.checkingVoiceOptions -> "正在检查音色…"
                                !state.hasVoiceOptions -> MISSING_VOICE_HINT
                                else -> null
                            }
                            if (message != null) {
                                Text(
                                    message,
                                    style = MiuixTheme.textStyles.footnote1,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                            }
                        }
                    }
                    if (current == SpeechPanel.CONTROLS) {
                        SettingRow(
                            title = "朗读语速", value = state.rate.speechRateLabel(), icon = AppIcons.PlaybackSpeed,
                            onClick = { page = SpeechPanel.RATE },
                        )
                    }
                }
                if (current == SpeechPanel.CONTROLS) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = cardMargin()),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        AppTextButton("播放设置", onClick = { page = SpeechPanel.SETTINGS })
                        AppTextButton("结束朗读", onClick = { dismiss(onStop) })
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeechRateControl(rate: Float, onChange: (Float) -> Unit) {
    var preview by remember(rate) { mutableStateOf<Float?>(null) }
    val shown = preview ?: rate
    val slower = speechRates.lastOrNull { it < shown }
    val faster = speechRates.firstOrNull { it > shown }
    val min = speechRates.first()
    val max = speechRates.last()
    ReaderGroup {
        Column(
            Modifier.fillMaxWidth().padding(Dimens.gapL),
            verticalArrangement = Arrangement.spacedBy(Dimens.gapM),
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                AppIconButton(
                    onClick = { slower?.let(onChange) },
                    enabled = slower != null,
                    backgroundColor = MiuixTheme.colorScheme.secondaryVariant,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        contentDescription = "降低语速"
                        if (slower == null) disabled()
                    },
                ) { Text("−", style = MiuixTheme.textStyles.title3) }
                Text(shown.speechRateLabel(), style = MiuixTheme.textStyles.title1, fontWeight = FontWeight.Bold)
                AppIconButton(
                    onClick = { faster?.let(onChange) },
                    enabled = faster != null,
                    backgroundColor = MiuixTheme.colorScheme.secondaryVariant,
                    modifier = Modifier.semantics(mergeDescendants = true) {
                        contentDescription = "提高语速"
                        if (faster == null) disabled()
                    },
                ) { Icon(AppIcons.Add, contentDescription = null) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(Dimens.gapXS)) {
                AppSlider(
                    modifier = Modifier.semantics { stateDescription = shown.speechRateLabel() },
                    value = shown.coerceIn(min, max),
                    valueRange = min..max,
                    steps = speechRates.size - 2,
                    onValueChange = { preview = (it * 10).roundToInt() / 10f },
                    onValueChangeFinished = {
                        preview?.let(onChange)
                        preview = null
                    },
                    height = Dimens.sliderCompact,
                    label = "朗读语速滑杆",
                )
                SpeechRateScale(min, max)
            }
            SegmentedChoice(
                options = speechRatePresets.map { "${it.toInt()}×" },
                selectedIndex = speechRatePresets.indexOf(shown),
                onSelect = { onChange(speechRatePresets[it]) },
            )
        }
    }
    Text("点按 − 或 + 微调 0.1×。实际语速由引擎决定。", style = MiuixTheme.textStyles.footnote1,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    AppTextButton("恢复 1.0×", onClick = { onChange(1f) }, enabled = rate != 1f,
        modifier = Modifier.fillMaxWidth())
}

@Composable
private fun SpeechRateScale(min: Float, max: Float) {
    val marks = listOf(min, 2f, 4f, max)
    Layout(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
        content = {
            for (mark in marks) {
                Text(
                    "${mark.toString().removeSuffix(".0")}×",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    maxLines = 1,
                )
            }
        },
    ) { measurables, constraints ->
        val labels = measurables.map { it.measure(constraints.copy(minWidth = 0)) }
        val width = constraints.maxWidth
        layout(width, labels.maxOf { it.height }) {
            labels.forEachIndexed { index, label ->
                val fraction = (marks[index] - min) / (max - min)
                val left = (fraction * width - label.width / 2f).roundToInt()
                label.placeRelative(left.coerceIn(0, width - label.width), 0)
            }
        }
    }
}

private const val VOICE_SWITCH_INDICATOR_DELAY_MS = 180L

@Composable
private fun SpeechVoiceRow(
    choice: SpeechVoiceChoice,
    state: SpeechState,
    showPending: Boolean,
    title: String,
    subtitle: String,
    position: SettingGroupPosition,
    onClick: () -> Unit,
) {
    val selected = state.voice == choice
    SettingRow(
        title = title,
        subtitle = subtitle,
        onClick = onClick.takeIf { state.canRequestVoiceChange(choice) },
        position = position,
        trailing = {
            // 勾选、等待和未选共用同一个行尾尺寸。换音色时长音色名也不会重新换行。
            Box(Modifier.size(Dimens.iconSm), contentAlignment = Alignment.Center) {
                when {
                    showPending && state.pendingVoice == choice -> AppLoadingIndicator(size = Dimens.iconSm)
                    selected -> Icon(AppIcons.Ok, contentDescription = "当前音色", tint = MiuixTheme.colorScheme.primary)
                }
            }
        },
    )
}

private fun voiceTitle(voices: List<SpeechVoice>, index: Int): String {
    val kind = if (voices[index].requiresNetwork) "联网音色" else "离线音色"
    return if (voices.size == 1) kind else "$kind ${index + 1}"
}

@Composable
private fun SpeechTransport(state: SpeechState, speech: ReaderSpeech) {
    val chapter = state.chapter
    val playing = state.status == SpeechStatus.PLAYING
    val loading = state.status == SpeechStatus.LOADING
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (chapter != null) {
            Text(chapter.title, style = MiuixTheme.textStyles.body1, textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Text(
            if (chapter == null) state.description()
            else "${state.description()} · 第 ${state.paragraphIndex + 1} / ${chapter.paragraphs.size} 段",
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(top = Dimens.gapXS, bottom = Dimens.gapS),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dimens.gapL)) {
            val canStep = chapter != null && !loading && state.status != SpeechStatus.COMPLETE
            AppIconButton(onClick = { speech.service?.step(-1) }, enabled = canStep) {
                Icon(AppIcons.Back, contentDescription = "上一段")
            }
            if (loading) {
                Box(Modifier.height(Dimens.touchTarget), contentAlignment = Alignment.Center) { AppLoadingIndicator() }
            } else {
                AppIconButton(
                    onClick = { if (playing) speech.service?.pause() else speech.service?.play() },
                    enabled = state.status != SpeechStatus.COMPLETE,
                    backgroundColor = MiuixTheme.colorScheme.primary,
                    contentColor = MiuixTheme.colorScheme.onPrimary,
                ) {
                    Icon(if (playing) AppIcons.Pause else AppIcons.Play, contentDescription = if (playing) "暂停朗读" else "继续朗读")
                }
            }
            AppIconButton(onClick = { speech.service?.step(1) }, enabled = canStep) {
                Icon(AppIcons.Back, contentDescription = "下一段", modifier = Modifier.graphicsLayer { scaleX = -1f })
            }
        }
    }
}

@Composable
internal fun MiniSpeechPlayer(
    speech: ReaderSpeech,
    state: SpeechState,
    visible: Boolean,
    onOpen: () -> Unit,
    onHeightChange: (Dp) -> Unit,
) {
    FloatingGlassBar(visible = visible, onHeightChange = onHeightChange, paper = true) { contrast ->
        val playing = state.status == SpeechStatus.PLAYING
        Row(
            Modifier.padding(horizontal = Dimens.gapM),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppTextButton(
                // 单独的标题动作，和右侧播放键各只有一个焦点。
                onClick = onOpen,
                enabled = visible,
                modifier = Modifier.weight(1f, fill = false),
                contentColor = contrast.readable(MiuixTheme.colorScheme.onSurface),
            ) {
                Column {
                    Text(
                        "${state.description()} · ${state.rate.speechRateLabel()}",
                        style = MiuixTheme.textStyles.body2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    state.chapter?.title?.takeIf { it.isNotBlank() }?.let { title ->
                        Text(
                            "$title · 第 ${state.paragraphIndex + 1} 段",
                            style = MiuixTheme.textStyles.footnote1,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            if (state.status == SpeechStatus.PLAYING || state.status == SpeechStatus.PAUSED) {
                AppIconButton(
                    onClick = { if (playing) speech.service?.pause() else speech.service?.play() },
                    enabled = visible,
                    contentColor = contrast.readable(MiuixTheme.colorScheme.onSurface),
                ) {
                    Icon(if (playing) AppIcons.Pause else AppIcons.Play, contentDescription = if (playing) "暂停朗读" else "继续朗读")
                }
            }
        }
    }
}

internal fun SpeechState.description(): String = when (status) {
    SpeechStatus.IDLE -> "朗读"
    SpeechStatus.LOADING -> "正在准备朗读…"
    SpeechStatus.PLAYING -> "正在朗读"
    SpeechStatus.PAUSED -> "朗读已暂停"
    SpeechStatus.NO_VOICE -> "需要选择音色"
    SpeechStatus.ERROR -> "朗读加载失败"
    SpeechStatus.COMPLETE -> "朗读已结束"
}
