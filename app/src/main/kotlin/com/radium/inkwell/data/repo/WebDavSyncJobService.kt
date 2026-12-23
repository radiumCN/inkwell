package com.radium.inkwell.data.repo

import android.app.job.JobParameters
import android.app.job.JobService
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
    @Volatile private var activeToken: Any? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running?.cancel()
        val token = Any()
        activeToken = token
        running = scope.launch {
            val retry = try {
                val koin = GlobalContext.get()
                runAutoWebDavSync(koin)?.let(::shouldRetryAutoWebDavSync) == true
            } catch (e: CancellationException) {
                true
            } catch (_: OutOfMemoryError) {
                // runAutoWebDavSync 已覆盖正常入口，这里兜住任务边界上的最后一层分配。
                // 内存不足不应立即要求 JobScheduler 重试，避免低内存设备反复拉起进程。
                false
            } catch (_: Exception) {
                // Koin 初始化或系统网络栈短暂异常时也交给系统退避重试。
                true
            }
            withContext(Dispatchers.Main.immediate) {
                if (activeToken === token) {
                    activeToken = null
                    running = null
                    jobFinished(params, retry)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        activeToken = null
        running?.cancel()
        running = null
        // 网络约束解除或系统回收时请求重新排队。
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
