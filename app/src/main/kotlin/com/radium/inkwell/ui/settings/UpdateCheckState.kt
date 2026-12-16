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
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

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
    val downloadState by downloader.state.collectAsStateWithLifecycle()
    val channel = appPrefs.updateChannelState.collectAsStateWithLifecycle().value ?: UpdateChannel.STABLE
    val source = appPrefs.updateSourceState.collectAsStateWithLifecycle().value ?: UpdateSource.GITHUB

    val currentTarget by rememberUpdatedState(source to channel)
    var denied by remember(source, channel) { mutableStateOf<CheckResult.Failed?>(null) }
    var checking by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    /** 仅用于展示本地提示（如「已取消下载」或「请先授予安装未知应用权限」），下载状态由应用级 [UpdateDownloader] 持有。 */
    var localError by remember { mutableStateOf<String?>(null) }
    var autoInstalledPath by remember { mutableStateOf<String?>(null) }

    /** 弹出 [info] 的更新弹窗；看过了，两处红点一起收（见 UpdateNotifier.markSeen） */
    fun showUpdate(info: UpdateInfo, markSeen: Boolean = true) {
        localError = null
        update = info
        if (markSeen) scope.launch { notifier.markSeen(info.latestVersion) }
    }

    fun checkUpdate(useMirror: Boolean = false) {
        // 已有进行中的后台下载或已下完待安装的包：直接回到对应版本的更新弹窗，不重复查、不重置进度。
        if (!useMirror) {
            when (val ds = downloadState) {
                is UpdateDownloadState.Downloading -> {
                    showUpdate(ds.info, markSeen = false)
                    return
                }
                is UpdateDownloadState.ReadyToInstall -> {
                    showUpdate(ds.info, markSeen = false)
                    return
                }
                is UpdateDownloadState.Failed -> {
                    showUpdate(ds.info, markSeen = false)
                    return
                }
                UpdateDownloadState.Idle -> Unit
            }
        }
        val actualSource = if (useMirror) UpdateSource.SERVER else source
        if (checking) return
        // 启动时在后台已经查到了（行上写着「可更新」、亮着红点）：直接弹那一版，不再转一圈重查
        if (!useMirror) notifier.cachedInfo(source, channel)?.let {
            showUpdate(it)
            return
        }
        denied = null
        checking = true
        scope.launch {
            // 先收「正在检查…」再发提示：提示与它无关，不该陪着挂
            val result = try {
                updateManager.check(actualSource, channel, currentVersion, trigger = if (useMirror) "fallback" else "manual")
            } finally {
                checking = false
            }
            if (currentTarget != (source to channel)) return@launch
            // 手动查到的也记一笔：书架齿轮上的红点、这一行的「可更新」跟着对上
            if (!useMirror) notifier.record(result, actualSource, channel)
            if (currentTarget != (source to channel)) return@launch
            when (result) {
                is CheckResult.Available -> showUpdate(result.info, markSeen = !useMirror)
                CheckResult.UpToDate -> messages.emit(if (useMirror) "中转服务器暂无更新版本" else "已是最新版本")
                is CheckResult.Failed -> {
                    if (actualSource == UpdateSource.GITHUB &&
                        (result.httpStatus == 403 || result.httpStatus == 429 || result.retryAt != null)
                    ) denied = result
                    else messages.emit("${actualSource.label}检查失败：${result.message}")
                }
            }
        }
    }

    fun dismissDialog() {
        update = null
        localError = null
        if (downloadState is UpdateDownloadState.Failed) {
            downloader.clearErrorOrReady()
        }
    }

    // 弹窗打开期间后台下载刚完成：自动拉起系统安装器（每份文件只自动拉起一次）。
    LaunchedEffect(downloadState, update) {
        val ready = downloadState as? UpdateDownloadState.ReadyToInstall ?: return@LaunchedEffect
        val shown = update ?: return@LaunchedEffect
        if (shown.latestVersion != ready.info.latestVersion) return@LaunchedEffect
        val key = ready.apk.absolutePath
        if (autoInstalledPath == key) return@LaunchedEffect
        autoInstalledPath = key
        if (updateManager.install(context, ready.apk)) {
            downloader.clearErrorOrReady()
            dismissDialog()
        } else {
            localError = "请先在系统里授予「安装未知应用」权限，再点一次"
        }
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
            val activeDownloading = (downloadState as? UpdateDownloadState.Downloading)
                ?.takeIf { it.info.latestVersion == info.latestVersion }
            val activeReady = (downloadState as? UpdateDownloadState.ReadyToInstall)
                ?.takeIf { it.info.latestVersion == info.latestVersion }
            val activeFailed = (downloadState as? UpdateDownloadState.Failed)
                ?.takeIf { it.info.latestVersion == info.latestVersion }
            val downloading = activeDownloading != null
            val downloadProgress = activeDownloading?.progress ?: activeFailed?.progress ?: 0f
            val displayError = localError ?: activeFailed?.message

            AppAlertDialog(
                // 下载已由应用级前台服务托管：点外面 / 返回键可安全收起弹窗继续后台下载，不丢进度。
                onDismissRequest = { dismissDialog() },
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
                        downloader.cancel("user")
                        localError = "已取消下载"
                    } else {
                        dismissDialog()
                    }
                },
                confirmLoading = downloading,
                onConfirm = {
                    when {
                        activeReady != null -> {
                            localError = null
                            if (updateManager.install(context, activeReady.apk)) {
                                downloader.clearErrorOrReady()
                                dismissDialog()
                            } else {
                                localError = "请先在系统里授予「安装未知应用」权限，再点一次"
                            }
                        }
                        direct != null -> {
                            localError = null
                            autoInstalledPath = null
                            downloader.start(info)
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
                    ReleaseNotesPanel(info.notes)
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
