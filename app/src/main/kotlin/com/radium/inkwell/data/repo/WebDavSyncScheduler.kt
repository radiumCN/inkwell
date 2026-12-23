package com.radium.inkwell.data.repo

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import com.radium.inkwell.util.UsageLog

/** 将自动 WebDAV 同步交给系统调度，避免退后台后普通协程被挂起或进程被回收。 */
internal object WebDavSyncScheduler {
    private const val JOB_ID = 10_607
    private const val BACKOFF_MS = 30_000L

    fun enqueue(context: Context) {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
        val job = JobInfo.Builder(
            JOB_ID,
            ComponentName(context, WebDavSyncJobService::class.java),
        )
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(0L)
            .setBackoffCriteria(BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .build()
        val result = try {
            scheduler.schedule(job)
        } catch (_: SecurityException) {
            // 个别 ROM 可能额外限制 JobScheduler。调度失败不能阻断 App 启动，
            // onStop 仍会保留普通协程的即时同步。
            UsageLog.event("webdav.sync.schedule_denied")
            return
        }
        if (result != JobScheduler.RESULT_SUCCESS) {
            UsageLog.event("webdav.sync.schedule_failed", "result" to result)
        }
    }
}
