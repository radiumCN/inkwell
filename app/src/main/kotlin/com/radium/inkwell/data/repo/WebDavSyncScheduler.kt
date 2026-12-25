package com.radium.inkwell.data.repo

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import com.radium.inkwell.data.prefs.WebDavConfig
import com.radium.inkwell.util.UsageLog

/** 将自动 WebDAV 同步交给系统调度，避免退后台后普通协程被挂起或进程被回收。 */
internal object WebDavSyncScheduler {
    private const val JOB_ID = 10_607
    private const val BACKOFF_MS = 30_000L

    internal fun shouldSchedule(config: WebDavConfig, now: Long = System.currentTimeMillis()): Boolean =
        config.isConfigured && config.autoSync && config.autoSyncBackoffUntil <= now

    internal fun shouldCancel(config: WebDavConfig, now: Long = System.currentTimeMillis()): Boolean =
        !shouldSchedule(config, now)

    /** 根据最新配置刷新系统任务，关闭或移除配置时清掉之前留下的任务。 */
    fun refresh(context: Context, config: WebDavConfig) {
        if (shouldSchedule(config)) enqueue(context, config) else cancel(context)
    }

    fun enqueue(context: Context, config: WebDavConfig) {
        if (!shouldSchedule(config)) return

        try {
            val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
            val job = JobInfo.Builder(
                JOB_ID,
                ComponentName(context, WebDavSyncJobService::class.java),
            )
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency(0L)
                .setBackoffCriteria(BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .build()
            val result = scheduler.schedule(job)
            if (result != JobScheduler.RESULT_SUCCESS) {
                UsageLog.event("webdav.sync.schedule_failed", "result" to result)
            }
        } catch (e: SecurityException) {
            // 个别 ROM 可能额外限制 JobScheduler。调度失败不能阻断 App 启动，
            // onStop 仍会保留普通协程的即时同步。
            UsageLog.event("webdav.sync.schedule_denied", "error" to e.javaClass.simpleName)
        } catch (e: RuntimeException) {
            // Builder.build() 和部分厂商的 schedule() 也可能抛运行时异常，
            // 后台同步是可选能力，不能因为调度失败杀掉应用进程。
            UsageLog.event("webdav.sync.schedule_failed", "error" to e.javaClass.simpleName)
        }
    }

    fun cancel(context: Context) {
        try {
            context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
        } catch (e: SecurityException) {
            UsageLog.event("webdav.sync.cancel_denied", "error" to e.javaClass.simpleName)
        } catch (e: RuntimeException) {
            UsageLog.event("webdav.sync.cancel_failed", "error" to e.javaClass.simpleName)
        }
    }
}
