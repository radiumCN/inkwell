package com.radium.inkwell.ui.polls

import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.data.repo.PollInvitation
import com.radium.inkwell.data.repo.ReaderPoll
import com.radium.inkwell.data.repo.ReaderPollRepository
import com.radium.inkwell.ui.components.MessageBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException

internal class ReaderPollViewModel(private val repo: ReaderPollRepository) : ViewModel() {
    val invitation = repo.invitation.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PollInvitation())
    val messages = MessageBus()
    var panel by mutableStateOf<ReaderPoll?>(null)
        private set
    private var draftId: Long? = null
    private var opening: Job? = null
    var closeRequested by mutableStateOf(false)
        private set
    var option by mutableStateOf<Int?>(null)
    var note by mutableStateOf("")
    var pending by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set

    suspend fun refreshWhileVisible() {
        while (true) {
            val wait = try { repo.refresh() } catch (_: IOException) { 60_000L }
            delay(wait)
        }
    }

    fun shown(id: Long) { viewModelScope.launch { repo.markShown(id) } }

    suspend fun notifyUnconfirmedVote() {
        try {
            if (repo.consumeUnconfirmedNotice()) messages.emit("本期投票已结束，提交结果未能确认")
        } catch (_: IOException) {
            // 本机未记下提示状态，下次回到书架时可再尝试。
        }
    }

    fun enable(value: Boolean) {
        if (!value) dismiss()
        viewModelScope.launch { repo.setEnabled(value) }
    }

    fun open(id: Long) {
        if (busy) return
        busy = true
        opening = viewModelScope.launch {
            try {
                repo.refresh(force = true)
                val state = repo.invitation.first()
                val current = state.poll
                if (current == null || current.id != id) {
                    if (!state.unconfirmedNotice) messages.emit("本期投票已结束")
                    return@launch
                }
                if (draftId != id) {
                    option = null
                    note = ""
                    draftId = id
                }
                state.pending?.let {
                    option = it.option
                    note = it.note
                }
                pending = state.pending != null
                repo.markShown(id)
                repo.markOpened(id)
                error = ""
                panel = current
            } catch (e: IOException) {
                messages.emit("暂时无法获取投票，请稍后重试")
            } finally { busy = false }
        }
    }

    fun dismiss() {
        panel = null
        closeRequested = false
        error = ""
    }

    fun leaveScreen() {
        opening?.cancel()
        dismiss()
    }

    fun skip() {
        val id = panel?.id ?: return
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                repo.finish(id)
                draftId = null
                closeRequested = panel != null
            } catch (_: IOException) {
                error = "暂时无法保存，请重试"
            } finally {
                busy = false
            }
        }
    }

    fun submit() {
        val current = panel ?: return
        val answer = option ?: return
        if (busy) return
        busy = true
        error = ""
        viewModelScope.launch {
            try {
                pending = true
                when (repo.submit(current.id, answer, note)) {
                    200, 201 -> complete("已收到，谢谢你")
                    409 -> complete("本期已有投票记录")
                    410 -> complete("本期投票已结束")
                    422 -> { pending = false; error = "答案无效，请检查后重试" }
                    429 -> error = "提交过于频繁，请稍后重试"
                    else -> error = "暂时无法确认提交，可重试"
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "暂时无法确认提交，可重试" }
            finally { busy = false }
        }
    }

    private fun complete(message: String) {
        draftId = null
        closeRequested = panel != null
        messages.emit(message)
    }
}
