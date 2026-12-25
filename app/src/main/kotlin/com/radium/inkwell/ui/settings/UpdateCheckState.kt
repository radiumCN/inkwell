package com.radium.inkwell.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.updateCheckTarget
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.components.NO_BROWSER_MESSAGE
import com.radium.inkwell.ui.components.openExternalLink
import com.radium.inkwell.update.CheckResult
import com.radium.inkwell.update.UpdateChannel
import com.radium.inkwell.update.UpdateDownloadState
import com.radium.inkwell.update.UpdateDownloader
import com.radium.inkwell.update.UpdateInfo
import com.radium.inkwell.update.UpdateManager
import com.radium.inkwell.update.UpdateNotifier
import com.radium.inkwell.update.UpdateSource
import com.radium.inkwell.update.sameArtifact
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** 授权页或安装器可能被系统裁剪、禁用。只有成功拉起安装器才能清除待安装状态。 */
internal fun updateInstallError(install: () -> Boolean): String? = try {
    if (install()) null else "请先在系统里授予「安装未知应用」权限，再点一次"
} catch (e: CancellationException) {
    throw e
} catch (_: RuntimeException) {
    "无法打开系统安装器或授权页面，请检查系统设置后重试"
}

/** 设置主页「检查更新」用的状态与弹窗，避免把整套下载逻辑塞进二级页。 */
internal class UpdateCheckState(
    val currentVersion: String,
    val channel: UpdateChannel,
    val source: UpdateSource,
    val checking: Boolean,
    /** 正在后台下载的进度（0..100），null 表示未在下载。 */
    val downloadingPercent: Int?,
    /** 已在后台下载校验完毕等待安装的版本号。 */
    val readyVersion: String?,
    /** 已经查到、比装着的新的那一版（启动时后台查的、或刚才手动查的），见 [UpdateNotifier.badge] */
    val available: String?,
    /** 「检查更新」那一行亮不亮红点 */
    val dot: Boolean,
    val check: () -> Unit,
    val UpdateDialog: @Composable () -> Unit,
)

/**
 * @param messages 一次性提示走调用页的 [MessageBus]。从前直接 await `showSnackbar`：它要等那条提示
 *   自己消失（约 4 秒）才返回，「正在检查…」在「已是最新版本」弹出来之后还挂着 4 秒；
 *   下载失败时更糟 —— 弹窗一直转圈、「以后再说」点不动，失败提示又压在模态弹窗后面看不见。
 */
@Composable
internal fun rememberUpdateCheckState(messages: MessageBus): UpdateCheckState {
    val context = LocalContext.current
    val updateManager = koinInject<UpdateManager>()
    val downloader = koinInject<UpdateDownloader>()
    val notifier = koinInject<UpdateNotifier>()
    val appPrefs = koinInject<AppPrefs>()
    val scope = rememberCoroutineScope()

    val currentVersion = notifier.currentVersion
    val badge by notifier.badge.collectAsStateWithLifecycle()
    val backgroundDownload by downloader.state.collectAsStateWithLifecycle()
    val channel = appPrefs.updateChannelState.collectAsStateWithLifecycle().value ?: UpdateChannel.STABLE
    val source = appPrefs.updateSourceState.collectAsStateWithLifecycle().value ?: UpdateSource.GITHUB

    val target = updateCheckTarget(source, channel)
    val downloadState = backgroundDownload.forTarget(target)
    val currentTarget by rememberUpdatedState(target)
    var denied by remember(target) { mutableStateOf<CheckResult.Failed?>(null) }
    var checking by remember(target) { mutableStateOf(false) }
    var update by remember(target) { mutableStateOf<UpdateInfo?>(null) }
    /** 仅用于展示本地提示（如「已取消下载」或「请先授予安装未知应用权限」），下载状态由应用级 [UpdateDownloader] 持有。 */
    var localError by remember(target) { mutableStateOf<String?>(null) }
    var autoInstall by remember(target) { mutableStateOf(false) }

    /** 弹出 [info] 的更新弹窗；看过了，两处红点一起收（见 UpdateNotifier.markSeen） */
    fun showUpdate(info: UpdateInfo, markSeen: Boolean = true) {
        localError = null
        update = info
        if (markSeen) scope.launch { notifier.markSeen(info.latestVersion) }
    }

    fun checkUpdate(useMirror: Boolean = false) {
        // 正在后台下载中：直接回到下载进度弹窗，不打断当前任务。
        if (!useMirror && downloadState is UpdateDownloadState.Downloading) {
            showUpdate(downloadState.info, markSeen = false)
            return
        }
        val actualSource = if (useMirror) UpdateSource.SERVER else source
        if (checking) return
        val existingDownload = if (!useMirror) downloadState else UpdateDownloadState.Idle
        // 手动点「检查更新」总是联网校验最新版本，避免进程长期保活或已有旧待装包时停留在过旧版本。
        denied = null
        checking = true
        scope.launch {
            // 先收「正在检查…」再发提示：提示与它无关，不该陪着挂
            val result = try {
                updateManager.check(actualSource, channel, currentVersion, trigger = if (useMirror) "fallback" else "manual")
            } finally {
                checking = false
            }
            if (currentTarget != target) return@launch
            // 手动查到的也记一笔：书架齿轮上的红点、这一行的「可更新」跟着对上
            if (!useMirror) notifier.record(result, actualSource, channel)
            if (currentTarget != target) return@launch
            when (result) {
                is CheckResult.Available -> {
                    if (existingDownload !is UpdateDownloadState.Idle &&
                        !existingDownload.info.sameArtifact(result.info)
                    ) {
                        downloader.clearErrorOrReady(existingDownload)
                    }
                    showUpdate(result.info, markSeen = !useMirror)
                }
                CheckResult.UpToDate -> {
                    if (existingDownload !is UpdateDownloadState.Idle) {
                        downloader.clearErrorOrReady(existingDownload)
                    }
                    messages.emit(if (useMirror) "中转服务器暂无更新版本" else "已是最新版本")
                }
                is CheckResult.Failed -> {
                    // 已有校验完成的待装包但此时断网/检查失败：仍打开已下载版本的弹窗，不挡住安装。
                    if (existingDownload is UpdateDownloadState.ReadyToInstall) {
                        showUpdate(existingDownload.info, markSeen = false)
                    } else if (actualSource == UpdateSource.GITHUB &&
                        (result.httpStatus == 403 || result.httpStatus == 429 || result.retryAt != null)
                    ) {
                        denied = result
                    } else {
                        messages.emit("${actualSource.label}检查失败：${result.message}")
                    }
                }
            }
        }
    }

    fun dismissDialog() {
        autoInstall = false
        if (downloadState is UpdateDownloadState.Failed && downloadState.info.sameArtifact(update)) {
            downloader.clearErrorOrReady(downloadState)
        }
        update = null
        localError = null
    }

    fun installReady(ready: UpdateDownloadState.ReadyToInstall) {
        if (downloader.state.value !== ready) return
        autoInstall = false
        localError = updateInstallError { updateManager.install(context, ready.apk) }
        if (localError == null) {
            downloader.clearErrorOrReady(ready)
            dismissDialog()
        }
    }

    // 只为这次「下载并安装」自动尝试一次。收起、切换渠道或从授权页返回后由用户点「立即安装」。
    LaunchedEffect(downloadState, update) {
        val ready = downloadState as? UpdateDownloadState.ReadyToInstall ?: return@LaunchedEffect
        if (autoInstall && ready.info.sameArtifact(update)) installReady(ready)
    }

    val dialog: @Composable () -> Unit = {
        denied?.let { failure ->
            val retry = failure.retryAt?.let { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date(it)) }
            AppAlertDialog(
                onDismissRequest = { denied = null },
                title = "GitHub 更新检查失败",
                text = listOfNotNull(
                    failure.message,
                    retry?.let { "可在 $it 后重试。" },
                    "也可以仅本次通过中转服务器检查${channel.label}。",
                ).joinToString("\n"),
                confirmText = "用中转服务器检查",
                dismissText = "关闭",
                closeOnConfirm = true,
                onConfirm = { checkUpdate(useMirror = true) },
            )
        }
        update?.let { info ->
            val direct = info.directInstall
            val active = downloadState.takeIf { it.info.sameArtifact(info) }
            val activeDownloading = active as? UpdateDownloadState.Downloading
            val activeReady = active as? UpdateDownloadState.ReadyToInstall
            val activeFailed = active as? UpdateDownloadState.Failed
            val downloading = activeDownloading != null
            val downloadProgress = activeDownloading?.progress ?: activeFailed?.progress ?: 0f
            val displayError = localError ?: activeFailed?.message

            AppAlertDialog(
                // 下载已由应用级前台服务托管：点外面 / 返回键可安全收起弹窗继续后台下载，不丢进度。
                onDismissRequest = { dismissDialog() },
                onDismissWhileLoading = { autoInstall = false },
                // 头部（图标、标题、版本、标签）和更新说明都由下面的 content 自己画，见 UpdateDialog.kt
                title = null,
                scrollable = false,
                confirmText = when {
                    activeReady != null -> "立即安装"
                    direct != null -> if (displayError != null) "继续下载" else "下载并安装"
                    info.browserIsApk -> "下载 APK"
                    else -> "查看 Release"
                },
                dismissText = if (downloading) "取消下载" else "以后再说",
                onDismiss = {
                    if (downloading) {
                        autoInstall = false
                        downloader.cancel("user")
                        localError = "已取消下载"
                    } else {
                        dismissDialog()
                    }
                },
                confirmLoading = downloading,
                onConfirm = {
                    when {
                        activeReady != null -> installReady(activeReady)
                        direct != null -> {
                            localError = null
                            autoInstall = downloader.start(info, target)
                        }
                        else -> {
                            // 先关弹窗：拉不起浏览器时的那句提示才不会被模态弹窗挡住
                            dismissDialog()
                            info.browserUrl?.let {
                                if (!context.openExternalLink(it)) messages.emit(NO_BROWSER_MESSAGE)
                            }
                        }
                    }
                },
                content = {
                    UpdateHero(currentVersion, info, Modifier.padding(bottom = Dimens.gapXS))
                    ReleaseNotesPanel(
                        notes = info.notes,
                        changelog = info.changelog,
                        truncated = info.changelogTruncated,
                    )
                    UpdateDownloadStatus(downloading, downloadProgress, direct?.size, displayError)
                },
            )
        }
    }

    val downloadingPct = (downloadState as? UpdateDownloadState.Downloading)?.let { (it.progress * 100).toInt() }
    val readyVersion = (downloadState as? UpdateDownloadState.ReadyToInstall)?.info?.latestVersion

    return UpdateCheckState(
        currentVersion = currentVersion,
        channel = channel,
        source = source,
        checking = checking,
        downloadingPercent = downloadingPct,
        readyVersion = readyVersion,
        available = badge.latest,
        dot = badge.dot,
        check = { checkUpdate() },
        UpdateDialog = dialog,
    )
}
