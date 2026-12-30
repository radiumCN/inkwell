package com.radium.inkwell.update

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.util.DiagnosticTrace
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 应用级更新下载状态：独立于设置页生命周期，退到后台或切页不断连、不丢进度。 */
sealed interface UpdateDownloadState {
    /** 发起下载时设置页选中的来源和渠道，包括仅本次改用中转服务器的情况。 */
    val target: String?
    val info: UpdateInfo?

    data object Idle : UpdateDownloadState {
        override val target: String? = null
        override val info: UpdateInfo? = null
    }

    data class Downloading(
        val runId: Long,
        override val target: String,
        override val info: UpdateInfo,
        val progress: Float,
        val resumed: Boolean = false,
        val traceId: Int = DiagnosticTrace.nextId(),
    ) : UpdateDownloadState

    data class ReadyToInstall(
        override val target: String,
        override val info: UpdateInfo,
        val apk: File,
        val traceId: Int = DiagnosticTrace.nextId(),
    ) : UpdateDownloadState

    data class Failed(
        override val target: String,
        override val info: UpdateInfo,
        val message: String,
        val progress: Float,
    ) : UpdateDownloadState

    fun forTarget(selected: String): UpdateDownloadState = if (target == selected) this else Idle
}

/**
 * 应用内更新下载控制器（应用级单例，参照 [com.radium.inkwell.ui.sourcemanage.SourceChecker]）：
 * - 下载跑在应用级协程作用域，离开设置页或退到后台时持续运行、不取消；
 * - 启动时拉起 [UpdateDownloadService]（`dataSync` 前台服务），防止 Android 15+ / ColorOS / HyperOS
 *   在应用切后台后冻结网络连接或回收进程；
 * - 遇到断网等瞬时失败时保留暂存分片，下次重试从断点续传，进度不归零。
 */
class UpdateDownloader(
    private val context: Context,
    private val updateManager: UpdateManager,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val state: StateFlow<UpdateDownloadState> = _state.asStateFlow()

    private var job: Job? = null

    @Synchronized
    fun start(info: UpdateInfo, target: String): Boolean {
        val direct = info.directInstall ?: return false
        val current = _state.value
        if (current is UpdateDownloadState.Downloading &&
            current.target == target &&
            job?.isActive == true &&
            current.info.directInstall?.sha256.equals(direct.sha256, ignoreCase = true)
        ) {
            return false
        }
        job?.cancel()
        val runId = SystemClock.elapsedRealtimeNanos()
        val traceId = DiagnosticTrace.nextId()
        val initialProgress = updateManager.resumableProgress(direct, context.cacheDir)
        _state.value = UpdateDownloadState.Downloading(
            runId = runId,
            traceId = traceId,
            target = target,
            info = info,
            progress = initialProgress,
            resumed = initialProgress > 0f,
        )
        UsageLog.event(
            "update.download.start", "trace_id" to traceId,
            "version" to info.latestVersion,
            "size" to direct.size,
            "resumed" to (initialProgress > 0f),
            "initial_pct" to (initialProgress * 100).toInt(),
        )
        val run = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            val t0 = SystemClock.elapsedRealtime()
            try {
                val apk = updateManager.downloadAndVerify(direct, context.cacheDir, traceId) { p ->
                    updateProgress(self, runId, p)
                }
                val durationMs = SystemClock.elapsedRealtime() - t0
                UsageLog.event(
                    "update.download.finish", "trace_id" to traceId,
                    "version" to info.latestVersion,
                    "duration_ms" to durationMs,
                )
                synchronized(this@UpdateDownloader) {
                    if (job === self) {
                        job = null
                        _state.value = UpdateDownloadState.ReadyToInstall(target, info, apk, traceId)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val savedProgress = updateManager.resumableProgress(direct, context.cacheDir)
                UsageLog.event(
                    "update.download.error", "trace_id" to traceId,
                    "version" to info.latestVersion,
                    "error" to if (e is SecurityException) "security" else DiagnosticTrace.category(e),
                    "saved_pct" to (savedProgress * 100).toInt(),
                )
                synchronized(this@UpdateDownloader) {
                    if (job === self) {
                        job = null
                        _state.value = UpdateDownloadState.Failed(
                            target = target,
                            info = info,
                            message = "下载失败: ${e.message?.take(80)}",
                            progress = savedProgress,
                        )
                    }
                }
            }
        }
        job = run
        run.start()
        try {
            context.startForegroundService(Intent(context, UpdateDownloadService::class.java))
        } catch (e: RuntimeException) {
            foregroundUnavailable(e)
        }
        return true
    }

    @Synchronized
    fun cancel(reason: String = "user") {
        val current = _state.value as? UpdateDownloadState.Downloading ?: return
        UsageLog.event(
            "update.download.cancel", "trace_id" to current.traceId,
            "reason" to reason,
            "version" to current.info.latestVersion,
            "pct" to (current.progress * 100).toInt(),
        )
        job?.cancel()
        job = null
        _state.value = if (reason == "timeout") {
            UpdateDownloadState.Failed(
                target = current.target,
                info = current.info,
                message = "已达到系统后台运行时限，请重新点击继续下载",
                progress = current.progress,
            )
        } else {
            UpdateDownloadState.Idle
        }
    }

    @Synchronized
    fun clearErrorOrReady(expected: UpdateDownloadState) {
        if (_state.value === expected && expected !is UpdateDownloadState.Downloading) {
            _state.value = UpdateDownloadState.Idle
        }
    }

    internal fun foregroundUnavailable(error: RuntimeException) {
        UsageLog.event("update.download.foreground_failed", "error" to DiagnosticTrace.category(error),
            "trace_id" to (_state.value as? UpdateDownloadState.Downloading)?.traceId)
    }

    @Synchronized
    private fun updateProgress(self: Job?, runId: Long, progress: Float) {
        if (job !== self) return
        val current = _state.value as? UpdateDownloadState.Downloading ?: return
        if (current.runId != runId) return
        val clamped = progress.coerceIn(0f, 1f)
        // 单调递增：避免并发/重试瞬间回调把 UI 进度条往回拉。
        val next = maxOf(current.progress, clamped)
        if (next != current.progress) {
            _state.value = current.copy(progress = next)
        }
    }
}
