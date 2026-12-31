package com.radium.inkwell.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.util.RunLogRecorder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

class DeveloperViewModel(
    private val appPrefs: AppPrefs,
    private val recorder: RunLogRecorder,
) : ViewModel() {

    val logRecording: StateFlow<Boolean> = appPrefs.logRecording
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _summary = MutableStateFlow<RunLogRecorder.Summary?>(null)
    val summary: StateFlow<RunLogRecorder.Summary?> = _summary.asStateFlow()

    private val _clearing = MutableStateFlow(false)
    val clearing = _clearing.asStateFlow()
    private val _exporting = MutableStateFlow(false)
    val exporting: StateFlow<Boolean> = _exporting.asStateFlow()

    /** 打好的 zip，交给页面拉起系统分享 */
    private val _exportFile = MutableSharedFlow<File>(extraBufferCapacity = 1)
    val exportFile: SharedFlow<File> = _exportFile

    val messages = MessageBus()

    private var summaryJob: Job? = null

    init {
        viewModelScope.launch { recorder.recordingChanges.collect { refreshSummary() } }
    }

    fun setLogRecording(on: Boolean) {
        viewModelScope.launch {
            appPrefs.setLogRecording(on)
        }
    }

    fun export() {
        if (_exporting.value || _clearing.value) return
        _exporting.value = true
        viewModelScope.launch {
            try {
                _exportFile.emit(recorder.export())
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                messages.emit("导出失败: ${e.message?.take(60)}")
            } finally {
                _exporting.value = false
                refreshSummary()
            }
        }
    }

    fun clear() {
        if (_exporting.value || !_clearing.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val result = recorder.clear()
                messages.emit(when (result) {
                    RunLogRecorder.ClearResult.CLEARED ->
                        if (recorder.isRecording) "已清除，正在录制的这份保留" else "已清除日志"
                    RunLogRecorder.ClearResult.PARTIAL -> "部分日志未能清除，请重试"
                    RunLogRecorder.ClearResult.FAILED -> "日志清除失败，请重试"
                    RunLogRecorder.ClearResult.TIMEOUT -> "清除超时，请稍后核对剩余日志"
                })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                messages.emit("日志清除失败，请重试")
            } finally {
                _clearing.value = false
                refreshSummary()
            }
        }
    }

    fun disableDeveloperMode(onDone: () -> Unit) {
        viewModelScope.launch {
            appPrefs.setDeveloperMode(false)
            onDone()
        }
    }

    private fun refreshSummary() {
        summaryJob?.cancel()
        summaryJob = viewModelScope.launch {
            _summary.value = try {
                recorder.summary()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }
}
