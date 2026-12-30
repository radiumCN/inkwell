package com.radium.inkwell.ui.sourcemanage

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import com.radium.inkwell.MainActivity
import com.radium.inkwell.util.AppIcon
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/** 只提升正在校验的进程优先级。目标列表由应用级单例持有，不经 Binder 传递。 */
class SourceCheckService : Service() {
    private val checker: SourceChecker by inject()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val current = checker.progress.value
        if (intent?.action == STOP && current != null && intent.identifier == current.runId.toString()) {
            checker.cancel("notification")
        }
        observer?.cancel()
        val initial = checker.progress.value
        if (initial == null) {
            finish(startId, current?.runId)
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        try {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "来源校验", NotificationManager.IMPORTANCE_LOW),
            )
            // 即使用户拒绝普通通知权限，前台服务仍须提交通知。
            startForeground(ID, notification(initial), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } catch (e: RuntimeException) {
            checker.foregroundUnavailable(e, initial.runId)
            finish(startId, initial.runId)
            return START_NOT_STICKY
        }
        UsageLog.event("source.check.foreground", "run_id" to initial.runId, "done" to initial.done, "total" to initial.total)
        observer = scope.launch {
            try {
                var lastDone = initial.done
                var lastLog = SystemClock.elapsedRealtime()
                checker.progress.collect { progress ->
                    if (progress == null) {
                        finish(startId, initial.runId)
                    } else if (progress.runId == initial.runId && progress.done != lastDone) {
                        // 大批量校验时合并通知更新。延时后重新取最新值，不把已停止的通知发回来。
                        delay(1_000)
                        val latest = checker.progress.value ?: return@collect
                        if (latest.runId != initial.runId) return@collect
                        lastDone = latest.done
                        if (manager.areNotificationsEnabled()) manager.notify(ID, notification(latest))
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastLog >= 10_000) {
                            UsageLog.event("source.check.progress", "run_id" to initial.runId, "done" to lastDone, "total" to latest.total, "failed" to latest.failed)
                            lastLog = now
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // OEM 通知服务或权限状态异常不能让校验进程一起退出。
                UsageLog.event("source.check.service_error", "run_id" to initial.runId, "error" to e.javaClass.simpleName)
                finish(startId, initial.runId)
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(progress: CheckProgress): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        // 每轮独立的 PendingIntent，上一轮延迟送达的停止动作不能取消新一轮。
        val stop = PendingIntent.getService(
            this, 0, Intent(this, SourceCheckService::class.java)
                .setAction(STOP).setIdentifier(progress.runId.toString()),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(AppIcon.DEFAULT.shape.notificationIcon)
            .setContentTitle("正在校验来源")
            .setContentText("已校验 ${progress.done} / ${progress.total} · 失效 ${progress.failed}")
            .setProgress(progress.total, progress.done, false)
            .setContentIntent(open)
            .setCategory(Notification.CATEGORY_PROGRESS)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止校验", stop).build())
            .build()
    }

    // Android 15+ 的 dataSync 后台时长配额耗尽，必须及时退出。
    override fun onTimeout(startId: Int, fgsType: Int) {
        observer?.cancel()
        checker.cancel("timeout")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun finish(startId: Int, runId: Long?) {
        runCatching {
            if (stopSelfResult(startId)) stopForeground(STOP_FOREGROUND_REMOVE)
        }.onFailure { error ->
            UsageLog.event("source.check.service_finish_failed", "run_id" to runId, "error" to error.javaClass.simpleName)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "source_check"
        const val ID = 20261216
        const val STOP = "com.radium.inkwell.STOP_SOURCE_CHECK"
    }
}
