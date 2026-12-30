package com.radium.inkwell.data.repo

import android.app.job.JobParameters
import android.app.job.JobService
import android.os.Build
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext

/** JobScheduler 负责网络可用约束和进程唤醒，任务本身只做一次自动同步。 */
class WebDavSyncJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null
    // 令牌只由主线程结算。系统停止后，迟到的后台结果不能再记录一次结束。
    private var activeToken: DiagnosticTrace? = null

    private fun stop(reason: String, retry: Boolean, stopReason: Int? = null) {
        activeToken?.apply {
            outcome = reason
            this["retry"] = retry
            this["stop_reason"] = stopReason
            finish()
        }
        activeToken = null
        running?.cancel()
        running = null
    }

    override fun onStartJob(params: JobParameters): Boolean {
        stop("replaced", retry = false)
        val token = DiagnosticTrace("webdav.job.end", "job")
        UsageLog.event("webdav.job.start", "trace_id" to token.id, "sync_id" to token.id)
        activeToken = token
        running = scope.launch {
            var stage = "init"
            var failure: String? = null
            val retry = try {
                val koin = GlobalContext.get()
                stage = "auto"
                val result = runAutoWebDavSync(koin, "job", token.id)
                failure = result?.let { error ->
                    syncErrorCategory(error).takeUnless { it == "other" } ?: DiagnosticTrace.category(error)
                }
                result?.let(::shouldRetryAutoWebDavSync) == true
            } catch (e: CancellationException) {
                failure = "cancelled"
                true
            } catch (_: OutOfMemoryError) {
                // runAutoWebDavSync 已覆盖正常入口，这里兜住任务边界上的最后一层分配。
                // 内存不足不应立即要求 JobScheduler 重试，避免低内存设备反复拉起进程。
                failure = "oom"
                false
            } catch (e: Exception) {
                failure = DiagnosticTrace.category(e)
                // Koin 初始化或系统网络栈短暂异常时也交给系统退避重试。
                true
            }
            withContext(Dispatchers.Main.immediate) {
                if (activeToken === token) {
                    activeToken = null
                    running = null
                    jobFinished(params, retry)
                    token.stage = stage
                    token["retry"] = retry
                    val error = failure
                    when (error) {
                        null -> token.outcome = "finished"
                        "cancelled" -> token.outcome = "cancelled"
                        else -> token.fail(error)
                    }
                    token.finish()
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stop("stopped", retry = true, stopReason = if (Build.VERSION.SDK_INT >= 31) params.stopReason else null)
        // 网络约束解除或系统回收时请求重新排队。
        return true
    }

    override fun onDestroy() {
        stop("destroyed", retry = false)
        scope.cancel()
        super.onDestroy()
    }
}
