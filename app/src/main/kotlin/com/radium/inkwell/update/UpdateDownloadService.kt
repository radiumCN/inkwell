package com.radium.inkwell.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.radium.inkwell.MainActivity
import com.radium.inkwell.util.AppIcon
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * 更新下载保活前台服务（`dataSync`）：
 * 让应用切到后台时维持网络连接不被系统冻结，并在通知栏展示下载进度与「取消下载」出口。
 */
class UpdateDownloadService : Service() {
    private val downloader: UpdateDownloader by inject()
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private var observer: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current = downloader.state.value as? UpdateDownloadState.Downloading
        if (intent?.action == STOP && current != null && intent.identifier == current.runId.toString()) {
            downloader.cancel("notification")
        }
        observer?.cancel()
        val initial = downloader.state.value as? UpdateDownloadState.Downloading
        if (initial == null) {
            finish(startId)
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        try {
            manager.cancel(READY_ID)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "应用更新", NotificationManager.IMPORTANCE_LOW),
            )
            startForeground(ID, progressNotification(initial), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: RuntimeException) {
            downloader.foregroundUnavailable(e)
            finish(startId)
            return START_NOT_STICKY
        }
        UsageLog.event("update.download.foreground", "version" to initial.info.latestVersion)
        observer = scope.launch {
            var lastPct = (initial.progress * 100).toInt()
            downloader.state.collect { state ->
                when (state) {
                    is UpdateDownloadState.Downloading -> {
                        if (state.runId != initial.runId) {
                            lastPct = (state.progress * 100).toInt()
                            if (manager.areNotificationsEnabled()) {
                                manager.notify(ID, progressNotification(state))
                            }
                            return@collect
                        }
                        val pct = (state.progress * 100).toInt()
                        if (pct != lastPct) {
                            // 合并高频进度刷新，减少系统通知栏压力。
                            delay(500)
                            val latest = downloader.state.value as? UpdateDownloadState.Downloading ?: return@collect
                            val latestPct = (latest.progress * 100).toInt()
                            if (latestPct != lastPct) {
                                lastPct = latestPct
                                if (manager.areNotificationsEnabled()) {
                                    manager.notify(ID, progressNotification(latest))
                                }
                            }
                        }
                    }
                    is UpdateDownloadState.ReadyToInstall -> {
                        val inBackground = !ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                        finish(startId)
                        if (inBackground && manager.areNotificationsEnabled()) {
                            manager.notify(READY_ID, readyNotification(state.info))
                        }
                    }
                    UpdateDownloadState.Idle,
                    is UpdateDownloadState.Failed -> finish(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun progressNotification(state: UpdateDownloadState.Downloading): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, UpdateDownloadService::class.java)
                .setAction(STOP).setIdentifier(state.runId.toString()),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val pct = (state.progress * 100).toInt().coerceIn(0, 100)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(AppIcon.DEFAULT.shape.notificationIcon)
            .setContentTitle("正在下载 Inkwell v${state.info.latestVersion}")
            .setContentText("已下载 $pct%")
            .setProgress(100, pct, pct == 0)
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "取消下载", stop).build())
            .build()
    }

    private fun readyNotification(info: UpdateInfo): Notification {
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(AppIcon.DEFAULT.shape.notificationIcon)
            .setContentTitle("Inkwell v${info.latestVersion} 已下载完成")
            .setContentText("点按返回应用继续安装")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        observer?.cancel()
        downloader.cancel("timeout")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun finish(startId: Int) {
        observer?.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    companion object {
        private const val CHANNEL = "update_download"
        private const val ID = 4102
        private const val READY_ID = 4103
        private const val STOP = "com.radium.inkwell.action.STOP_UPDATE_DOWNLOAD"
    }
}
