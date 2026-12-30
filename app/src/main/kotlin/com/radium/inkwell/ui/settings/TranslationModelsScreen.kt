package com.radium.inkwell.ui.settings

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.radium.inkwell.data.repo.TranslationModel
import com.radium.inkwell.data.repo.TranslationModelDownload
import com.radium.inkwell.data.repo.TranslationModelDownloads
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppScaffold
import com.radium.inkwell.ui.components.rememberBarBlurDeferral
import com.radium.inkwell.ui.components.AppSnackbarHost
import com.radium.inkwell.ui.components.rememberAppSnackbarHostState
import com.radium.inkwell.ui.components.AppTopBar
import com.radium.inkwell.ui.components.CollectMessages
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.components.SectionHeader
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SettingGroupPosition
import com.radium.inkwell.ui.components.SettingRow
import com.radium.inkwell.ui.components.groupPosition
import com.radium.inkwell.ui.components.horizontalOnly
import com.radium.inkwell.ui.components.pageScroll
import com.radium.inkwell.ui.components.rememberAppTopBarScroll
import com.radium.inkwell.ui.components.settingsPageColor
import com.radium.inkwell.ui.components.topBarScroll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal fun translationModelGroups(downloaded: Set<TranslationModel>): List<Pair<String, List<TranslationModel>>> {
    val (supported, external) = TranslationModel.entries.sortedBy { it.sizeBytes }.partition { it.supportsReader }
    return listOf(
        "支持书内翻译" to supported.sortedByDescending { it in downloaded },
        "需要外部运行库" to external,
    ).filter { it.second.isNotEmpty() }
}

private data class PendingModelRemoval(val model: TranslationModel, val id: Long, val uninstall: Boolean)

@Composable
internal fun TranslationModelsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val downloads = remember(context) { TranslationModelDownloads(context) }
    val scope = rememberCoroutineScope()
    val snackbar = rememberAppSnackbarHostState()
    val messages = remember { MessageBus() }
    var states by remember { mutableStateOf<Map<TranslationModel, TranslationModelDownload>?>(null) }
    var modelGroups by remember { mutableStateOf(translationModelGroups(emptySet())) }
    var readFailed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var actingOn by remember { mutableStateOf<TranslationModel?>(null) }
    var removal by remember { mutableStateOf<PendingModelRemoval?>(null) }
    CollectMessages(messages, snackbar)

    suspend fun readDownloadStates(): Map<TranslationModel, TranslationModelDownload>? {
        val result = withContext(Dispatchers.IO) { runCatching { downloads.read() } }
        val current = result.getOrNull()
        // 进度按秒回读，只记录任务状态变化。不记录系统下载编号、目录、文件名。
        if (current == null && !readFailed) {
            UsageLog.event("translation.model.read", "error" to result.exceptionOrNull()?.let(DiagnosticTrace::category))
        } else if (current != null) {
            for (model in TranslationModel.entries) {
                val before = states?.get(model)
                val after = current[model]
                if (before?.status == after?.status && before?.id == after?.id &&
                    before?.reason == after?.reason
                ) continue
                val status = when (after?.status) {
                    null -> "missing"
                    DownloadManager.STATUS_PENDING -> "pending"
                    DownloadManager.STATUS_RUNNING -> "running"
                    DownloadManager.STATUS_PAUSED -> "paused"
                    DownloadManager.STATUS_SUCCESSFUL -> "downloaded"
                    DownloadManager.STATUS_FAILED -> "failed"
                    else -> "unknown"
                }
                UsageLog.event("translation.model.state", "model" to model.name, "status" to status,
                    "reason" to after?.reason, "initial" to (states == null))
            }
        }
        // 只在进入页面时按已下载状态排序，防止下载完成后用户指下的模型突然换位。
        if (states == null && current != null) {
            modelGroups = translationModelGroups(current.filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys)
        }
        states = current
        readFailed = current == null
        return current
    }

    LaunchedEffect(downloads, lifecycle, refresh) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                val current = readDownloadStates() ?: break
                if (current.values.none { it.active }) break
                delay(1_000)
            } while (true)
        }
    }

    fun runDownloadAction(model: TranslationModel, operation: String, onError: String, action: () -> Unit) {
        if (actingOn != null) return
        actingOn = model
        scope.launch {
            val trace = DiagnosticTrace("translation.model.action", operation)
            trace["model"] = model.name
            val result = trace.record {
                withContext(Dispatchers.IO) { runCatching(action) }.onFailure { trace.fail(it) }
            }
            if (result.isFailure) messages.emit(onError)
            // 保持该行的操作状态，直到回读系统队列，避免刚提交就闪回「下载」。
            readDownloadStates()
            actingOn = null
            refresh++
        }
    }

    fun openDownloads() {
        try {
            context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
        } catch (_: ActivityNotFoundException) {
            messages.emit("请在文件管理器打开 Download/Inkwell")
        } catch (_: SecurityException) {
            messages.emit("请在文件管理器打开 Download/Inkwell")
        }
    }

    val pageColor = settingsPageColor()
    val topBarScroll = rememberAppTopBarScroll()
    val scroll = rememberScrollState()
    AppScaffold(
        modifier = Modifier.topBarScroll(topBarScroll),
        containerColor = pageColor,
        deferBarBlur = rememberBarBlurDeferral(scroll),
        topBar = { AppTopBar("翻译模型", topBarScroll, onBack = onBack, containerColor = pageColor) },
        snackbarHost = { AppSnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding.horizontalOnly())
                .pageScroll()
                .verticalScroll(scroll, overscrollEffect = null)
                .padding(top = padding.calculateTopPadding() + Dimens.gapS, bottom = padding.calculateBottomPadding()),
        ) {
            if (readFailed) {
                SettingGroup {
                    SettingRow(
                        title = "暂时无法读取系统下载状态",
                        subtitle = "点按重试",
                        onClick = {
                            readFailed = false
                            refresh++
                        },
                        position = SettingGroupPosition.Alone,
                    )
                }
            }
            val openModel: (TranslationModel) -> Unit = { model ->
                val state = states?.get(model)
                when {
                    state?.active == true -> removal = PendingModelRemoval(model, state.id, uninstall = false)
                    state?.status == DownloadManager.STATUS_SUCCESSFUL ->
                        removal = PendingModelRemoval(model, state.id, uninstall = true)
                    else -> runDownloadAction(model, "start", "无法开始下载，请重试") { downloads.start(model) }
                }
            }
            modelGroups.forEach { (title, models) ->
                SectionHeader(title)
                SettingGroup {
                    models.forEachIndexed { index, model ->
                        TranslationModelRow(
                            model = model,
                            state = states?.get(model),
                            loaded = states != null,
                            readFailed = readFailed,
                            actingOn = actingOn,
                            position = groupPosition(index, models.size),
                            onClick = openModel,
                        )
                    }
                }
            }
            SectionHeader("文件")
            SettingGroup {
                SettingRow(
                    title = "查看系统下载",
                    subtitle = "文件保存在 Download/Inkwell。阅读器里的「翻译」会列出兼容的已下载模型",
                    onClick = ::openDownloads,
                    position = SettingGroupPosition.Alone,
                )
            }
            Spacer(Modifier.height(Dimens.gapXL))
        }
    }

    removal?.let { pending ->
        val state = states?.get(pending.model)
        val size = Formatter.formatFileSize(context, pending.model.sizeBytes)
        val confirmedAction = if (pending.uninstall) "卸载" else "取消下载"
        AppAlertDialog(
            title = if (pending.uninstall) "卸载模型？" else "取消下载？",
            text = if (pending.uninstall) "删除 ${pending.model.title} 的模型文件，释放约 $size。之后可以重新下载。"
                else pending.model.title,
            confirmText = confirmedAction,
            dismissText = "返回",
            onDismissRequest = { removal = null },
            confirmEnabled = state?.id == pending.id &&
                if (pending.uninstall) state.status == DownloadManager.STATUS_SUCCESSFUL else state.active,
            closeOnConfirm = true,
            onConfirm = {
                removal = null
                runDownloadAction(pending.model, if (pending.uninstall) "uninstall" else "cancel",
                    "无法${confirmedAction}，请重试") {
                    if (pending.uninstall) downloads.uninstall(pending.model, pending.id)
                    else downloads.cancel(pending.model, pending.id)
                }
            },
        )
    }
}

@Composable
private fun TranslationModelRow(
    model: TranslationModel,
    state: TranslationModelDownload?,
    loaded: Boolean,
    readFailed: Boolean,
    actingOn: TranslationModel?,
    position: SettingGroupPosition,
    onClick: (TranslationModel) -> Unit,
) {
    // 下载进度会轮询更新，文件总大小只随型号和系统语言变化。
    val context = LocalContext.current
    val size = remember(model, LocalConfiguration.current.locales) {
        Formatter.formatFileSize(context, model.sizeBytes)
    }
    val enabled = loaded && actingOn == null
    val detail = when (state?.reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "存储空间不足"
        DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "下载目录中已有同名文件"
        else -> "下载失败".takeIf { state?.status == DownloadManager.STATUS_FAILED }
    }
    val value = when {
        actingOn == model -> "处理中"
        readFailed -> "读取失败"
        !loaded -> "读取中"
        state?.status == DownloadManager.STATUS_PENDING -> "排队中"
        state?.status == DownloadManager.STATUS_PAUSED -> "等待继续"
        state?.status == DownloadManager.STATUS_RUNNING -> state.percent?.let { "${it}%" } ?: "下载中"
        state?.status == DownloadManager.STATUS_SUCCESSFUL -> "卸载"
        state?.status == DownloadManager.STATUS_FAILED -> "重试"
        else -> "下载"
    }
    SettingRow(
        title = model.title,
        subtitle = listOfNotNull(
            detail,
            "需 STQ 运行库，无法直接在书内使用".takeUnless { model.supportsReader },
            size, model.publisher, model.source.label, model.quantization, model.note,
        )
            .joinToString(" · "),
        onClick = if (enabled) ({ onClick(model) }) else null,
        trailing = {
            val colors = MiuixTheme.colorScheme
            Text(
                value,
                style = MiuixTheme.textStyles.body2,
                color = if (enabled && state?.active != true) colors.primary else colors.onSurfaceVariantActions,
            )
        },
        position = position,
    )
}
