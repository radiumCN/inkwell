package com.radium.inkwell.ui.webdav

import android.content.Context
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.data.repo.syncErrorCategory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.data.net.OfficialSessionExpiredException
import com.radium.inkwell.data.net.OfficialWebDav
import com.radium.inkwell.data.prefs.WebDavPrefs
import com.radium.inkwell.data.prefs.WebDavProvider
import com.radium.inkwell.data.repo.BookFileBackupItem
import com.radium.inkwell.data.repo.LocalBookBackupRepository
import com.radium.inkwell.data.repo.RestoreVersion
import com.radium.inkwell.core.webdav.WebDavClient
import com.radium.inkwell.core.webdav.WebDavCertificatePin
import com.radium.inkwell.core.webdav.WebDavQuota
import com.radium.inkwell.core.webdav.NativeBackupConflict
import com.radium.inkwell.core.webdav.NativeBackupMissing
import com.radium.inkwell.core.webdav.NativeConflictChoice
import com.radium.inkwell.core.webdav.NativeResolution
import com.radium.inkwell.core.webdav.NATIVE_BACKUP_MAX_BYTES
import com.radium.inkwell.data.repo.OfficialWebDavRepository
import com.radium.inkwell.data.repo.WebDavRepository
import com.radium.inkwell.data.repo.WebDavSyncScheduler
import com.radium.inkwell.data.repo.describeSyncError
import com.radium.inkwell.data.repo.withWebDavMemoryGuard
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.util.LocalNetworkAccess
import com.radium.inkwell.util.LocalNetworkPermissionMissing
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

data class WebDavUiState(
    /**
     * 配置读到了没有。没读到时 [provider] 只是占位的 CUSTOM：从前首帧先画出「自备 WebDAV」表单，
     * 紧接着跳回「官方同步」，整页内容换一遍。
     */
    val loaded: Boolean = false,
    val provider: WebDavProvider = WebDavProvider.CUSTOM,
    val officialConnected: Boolean = false,
    val officialEmail: String = "",
    val quota: WebDavQuota? = null,
    val quotaLoading: Boolean = false,
    val quotaAppPasswordInvalid: Boolean = false,
    val showOfficialReauth: Boolean = false,
    val bookFiles: BookFilesUiState? = null,
    val registrationOpen: Boolean = true,
    val officialDavUrl: String = OfficialWebDav.DAV,
    val email: String = "",
    val code: String = "",
    val codeWait: Int = 0,
    val url: String = "",
    val davUsername: String = "",
    val davPassword: String = "",
    val allowSelfSignedCertificate: Boolean = false,
    val trustedCertificate: WebDavCertificatePin? = null,
    val certificateCandidate: WebDavCertificatePin? = null,
    val configured: Boolean = false,
    val testing: Boolean = false,
    val syncing: Boolean = false,
    val lastSyncAt: Long = 0,
    /** 最近一次失败（比 [lastSyncAt] 新才显示），见 WebDavConfig.lastSyncError */
    val lastSyncError: String = "",
    val lastSyncErrorAt: Long = 0,
    val autoSync: Boolean = true,
    val nativeSync: Boolean = true,
    val nativeConflict: NativeBackupConflict? = null,
    val nativeMissing: Boolean = false,
    val showConnectionInfo: Boolean = false,
    val confirmSwitchToCustom: Boolean = false,
    val confirmDisconnect: Boolean = false,
    val confirmRegenerate: Boolean = false,
    /** 地址在局域网里、缺 Android 17 的局域网权限：先讲清楚为什么要「附近设备」，再弹系统授权 */
    val askLocalNetwork: Boolean = false,
) {
    val busy: Boolean get() = testing || syncing
}

data class BookFilesUiState(
    val restore: Boolean = false,
    val items: List<BookFileBackupItem> = emptyList(),
    val selected: Set<String> = emptySet(),
    val loading: Boolean = true,
    val transferring: Boolean = false,
    val error: String? = null,
    val results: Map<String, String?> = emptyMap(),
)

class WebDavViewModel(
    private val context: Context,
    private val prefs: WebDavPrefs,
    private val repo: WebDavRepository,
    private val official: OfficialWebDavRepository,
    private val localNetwork: LocalNetworkAccess,
    private val bookBackups: LocalBookBackupRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(WebDavUiState())
    val state: StateFlow<WebDavUiState> = _state.asStateFlow()

    val messages = MessageBus()

    private var authJob: Job? = null
    private var cooldownJob: Job? = null
    private var quotaJob: Job? = null
    private var bookFilesJob: Job? = null
    private var pendingNativeImport: (() -> InputStream?)? = null

    /** 授权回来要接着做的那件事（测试并保存 / 立即同步）—— 用户点的是它，不是「授权」 */
    private var afterLocalNetworkGrant: (() -> Unit)? = null

    init {
        viewModelScope.launch {
            val c = prefs.config.first()
            val provider = when {
                c.provider == WebDavProvider.OFFICIAL -> WebDavProvider.OFFICIAL
                c.isConfigured -> WebDavProvider.CUSTOM
                else -> WebDavProvider.OFFICIAL
            }
            _state.value = WebDavUiState(
                loaded = true,
                provider = provider,
                officialConnected = c.isOfficialConnected,
                officialEmail = c.officialEmail,
                url = OfficialWebDav.resolveDavUrl(c.url).takeIf { c.url.isNotBlank() }.orEmpty(),
                davUsername = c.username,
                davPassword = c.password,
                allowSelfSignedCertificate = c.trustedCertificate != null,
                trustedCertificate = c.trustedCertificate,
                configured = c.isConfigured,
                lastSyncAt = c.lastSyncAt,
                lastSyncError = c.lastSyncError,
                lastSyncErrorAt = c.lastSyncErrorAt,
                autoSync = c.autoSync,
                nativeSync = c.nativeSync,
                email = c.officialEmail,
                quotaLoading = c.isOfficialConnected,
            )
            refreshQuota()
            official.publicConfig().onSuccess { cfg ->
                _state.update {
                    it.copy(
                        registrationOpen = cfg.registrationEnabled,
                        officialDavUrl = OfficialWebDav.resolveDavUrl(cfg.webdavUrl),
                    )
                }
            }
        }
    }

    fun setProvider(provider: WebDavProvider) {
        val s = _state.value
        if (s.provider == provider || s.testing) return
        if (s.officialConnected && provider == WebDavProvider.CUSTOM) {
            _state.update { it.copy(confirmSwitchToCustom = true) }
            return
        }
        _state.update { it.copy(provider = provider, certificateCandidate = null) }
    }

    fun confirmSwitchToCustom() {
        _state.update { it.copy(confirmSwitchToCustom = false) }
        authJob?.cancel()
        quotaJob?.cancel()
        viewModelScope.launch {
            official.switchToCustomKeepingDav()
            _state.update {
                it.copy(
                    provider = WebDavProvider.CUSTOM,
                    officialConnected = false,
                    officialEmail = "",
                    quota = null,
                    quotaLoading = false,
                    quotaAppPasswordInvalid = false,
                    showOfficialReauth = false,
                    configured = it.url.isNotBlank() && it.davUsername.isNotBlank(),
                )
            }
            messages.emit("已改为自备 WebDAV")
        }
    }

    fun dismissSwitchToCustom() = _state.update { it.copy(confirmSwitchToCustom = false) }

    fun setEmail(v: String) = _state.update { it.copy(email = v) }
    fun setCode(v: String) = _state.update { it.copy(code = v) }
    fun setUrl(v: String) = _state.update {
        if (it.testing) it else it.copy(url = v, certificateCandidate = null)
    }
    fun setDavUsername(v: String) = _state.update {
        if (it.testing) it else it.copy(davUsername = v, certificateCandidate = null)
    }
    fun setDavPassword(v: String) = _state.update {
        if (it.testing) it else it.copy(davPassword = v, certificateCandidate = null)
    }
    fun setAllowSelfSignedCertificate(enabled: Boolean) = _state.update {
        if (it.busy) it else it.copy(allowSelfSignedCertificate = enabled, certificateCandidate = null)
    }

    fun setAutoSync(on: Boolean) {
        _state.update { it.copy(autoSync = on) }
        viewModelScope.launch {
            prefs.setAutoSync(on)
            WebDavSyncScheduler.refresh(context, prefs.config.first())
        }
    }

    private fun connectionError(e: Throwable): String = when (e) {
        is OfficialSessionExpiredException -> "session_expired"
        else -> syncErrorCategory(e).takeUnless { it == "other" } ?: DiagnosticTrace.category(e)
    }

    private suspend fun <T> authorize(action: String, request: suspend () -> Result<T>): Result<T> {
        val trace = DiagnosticTrace("webdav.auth", action)
        return trace.record { request().onFailure { trace.fail(connectionError(it)) } }
    }

    fun sendCode() {
        UsageLog.event("ui.click", "action" to "webdav.send_code")
        val s = _state.value
        if (s.busy || s.codeWait > 0) return
        val email = s.email.trim()
        if (email.isBlank()) {
            viewModelScope.launch { messages.emit("请填写邮箱") }
            return
        }
        runAuth {
            val result = authorize("send_code") { official.sendLoginCode(email) }
            if (result.isSuccess) {
                startCooldown()
                messages.emit("验证码已发送")
            } else {
                messages.emit(result.exceptionOrNull()?.message ?: "验证码发送失败")
            }
        }
    }

    fun submitOfficial() {
        val s = _state.value
        if (s.busy || (s.officialConnected && !s.showOfficialReauth)) return
        val reauth = s.showOfficialReauth
        UsageLog.event("ui.click", "action" to if (reauth) "webdav.reauthorize" else "webdav.connect")
        runAuth {
            val email = s.email.trim()
            val code = s.code.trim()
            val result = authorize(if (reauth) "reauthorize" else "connect") {
                if (reauth) official.reauthorizeWithCode(email, code) else official.loginWithCode(email, code)
            }
            if (result.isSuccess) {
                val c = prefs.config.first()
                _state.update {
                    it.copy(
                        officialConnected = true,
                        officialEmail = c.officialEmail,
                        url = OfficialWebDav.resolveDavUrl(c.url),
                        davUsername = c.username,
                        davPassword = c.password,
                        allowSelfSignedCertificate = false,
                        trustedCertificate = null,
                        certificateCandidate = null,
                        configured = true,
                        code = "",
                        quotaAppPasswordInvalid = false,
                        showOfficialReauth = false,
                    )
                }
                refreshQuota()
                messages.emit(if (reauth) "已重新验证官方账号" else "已开启官方同步")
            } else {
                messages.emit(result.exceptionOrNull()?.message ?: "操作失败")
            }
        }
    }

    fun dismissOfficialReauth() = _state.update {
        if (it.busy) it else it.copy(showOfficialReauth = false, code = "")
    }

    fun showConnectionInfo(show: Boolean) = _state.update { it.copy(showConnectionInfo = show) }

    fun askRegenerate() = _state.update { it.copy(confirmRegenerate = true) }
    fun dismissRegenerate() = _state.update { it.copy(confirmRegenerate = false) }

    fun regenerateAppPassword() {
        _state.update { it.copy(confirmRegenerate = false) }
        runAuth {
            val result = authorize("regenerate") { official.regenerateAppPassword() }
            if (result.isSuccess) {
                val c = prefs.config.first()
                _state.update { it.copy(davPassword = c.password) }
                refreshQuota()
                messages.emit("已生成新应用码，旧码已失效")
            } else {
                if (result.exceptionOrNull() is OfficialSessionExpiredException) {
                    _state.update { it.copy(showOfficialReauth = true, email = it.officialEmail, code = "") }
                } else {
                    messages.emit(result.exceptionOrNull()?.message ?: "生成失败")
                }
            }
        }
    }

    fun askDisconnect() = _state.update { it.copy(confirmDisconnect = true) }
    fun dismissDisconnect() = _state.update { it.copy(confirmDisconnect = false) }

    fun disconnectOfficial() {
        UsageLog.event("ui.click", "action" to "webdav.disconnect")
        _state.update { it.copy(confirmDisconnect = false) }
        quotaJob?.cancel()
        viewModelScope.launch {
            DiagnosticTrace("webdav.auth", "disconnect").record { official.disconnect() }
            _state.update {
                it.copy(
                    officialConnected = false,
                    officialEmail = "",
                    quota = null,
                    quotaLoading = false,
                    quotaAppPasswordInvalid = false,
                    showOfficialReauth = false,
                    configured = false,
                    url = "",
                    davUsername = "",
                    davPassword = "",
                    allowSelfSignedCertificate = false,
                    trustedCertificate = null,
                    certificateCandidate = null,
                    lastSyncAt = 0,
                )
            }
            messages.emit("已退出官方同步")
        }
    }

    fun testAndSave() {
        UsageLog.event("ui.click", "action" to "webdav.test_save")
        val s = _state.value
        if (s.certificateCandidate != null) return
        testAndSave(s)
    }

    fun dismissCertificate() {
        UsageLog.event("webdav.permission", "stage" to "certificate", "outcome" to "dismissed")
        _state.update { it.copy(certificateCandidate = null) }
    }

    fun confirmCertificate() {
        val s = _state.value
        val candidate = s.certificateCandidate ?: return
        if (s.allowSelfSignedCertificate && candidate.matches(s.url)) testAndSave(s, candidate)
    }

    private fun testAndSave(draft: WebDavUiState, confirmed: WebDavCertificatePin? = null) {
        val current = _state.value
        if (current.busy || current.provider != WebDavProvider.CUSTOM ||
            current.url != draft.url || current.davUsername != draft.davUsername ||
            current.davPassword != draft.davPassword ||
            current.allowSelfSignedCertificate != draft.allowSelfSignedCertificate
        ) return
        _state.update { it.copy(testing = true, certificateCandidate = null) }
        viewModelScope.launch {
            val trace = DiagnosticTrace("webdav.connection", "local_network")
            trace["confirmed"] = confirmed != null
            try {
                val url = draft.url.trim()
                if (localNetwork.isBlocked(url)) {
                    trace.outcome = "permission_required"
                    askLocalNetwork { testAndSave(draft, confirmed) }
                    return@launch
                }
                trace.stage = "certificate"
                val certificate = if (draft.allowSelfSignedCertificate && url.startsWith("https://", ignoreCase = true)) {
                    confirmed ?: repo.inspectCertificate(url)
                } else {
                    null
                }
                if (certificate != null && certificate != draft.trustedCertificate && confirmed == null) {
                    trace.outcome = "confirm_required"
                    _state.update { it.copy(certificateCandidate = certificate) }
                    return@launch
                }
                val username = draft.davUsername.trim()
                trace.stage = "test"
                repo.testConnection(url, username, draft.davPassword, certificate).getOrThrow()
                trace.stage = "save"
                prefs.save(url, username, draft.davPassword, certificate)
                _state.update {
                    it.copy(
                        configured = true,
                        provider = WebDavProvider.CUSTOM,
                        officialConnected = false,
                        officialEmail = "",
                        allowSelfSignedCertificate = certificate != null,
                        trustedCertificate = certificate,
                    )
                }
                messages.emit("连接成功，已保存")
            } catch (e: CancellationException) {
                trace.outcome = "cancelled"
                throw e
            } catch (e: Exception) {
                trace.fail(connectionError(e))
                messages.emit("连接失败：" + describeSyncError(e))
            } finally {
                trace.finish()
                _state.update { it.copy(testing = false) }
            }
        }
    }

    fun syncNow() = syncNativeNow()

    fun recreateNativeBackup() = syncNativeNow(recreateMissing = true)

    private fun syncNativeNow(resolution: NativeResolution? = null, recreateMissing: Boolean = false) {
        UsageLog.event("ui.click", "action" to "webdav.sync")
        if (_state.value.busy) return
        viewModelScope.launch {
            pendingNativeImport = null
            _state.update { it.copy(syncing = true, nativeConflict = null, nativeMissing = false) }
            val result = repo.sync(resolution = resolution, recreateMissing = recreateMissing)
            _state.update {
                it.copy(
                    syncing = false,
                    lastSyncAt = if (result.isSuccess) System.currentTimeMillis() else it.lastSyncAt,
                    lastSyncError = result.exceptionOrNull()?.let(::describeSyncError).orEmpty(),
                    lastSyncErrorAt = if (result.isFailure) System.currentTimeMillis() else 0,
                    nativeConflict = result.exceptionOrNull() as? NativeBackupConflict,
                    nativeMissing = result.exceptionOrNull() is NativeBackupMissing,
                )
            }
            // 判定放在仓库里：同步连的是**已保存**的地址，页面上的输入框可能改了还没存
            if (result.exceptionOrNull() is LocalNetworkPermissionMissing) {
                askLocalNetwork(then = { syncNativeNow(resolution, recreateMissing) })
                return@launch
            }
            refreshQuota()
            messages.emit(result.getOrElse { "同步失败：" + describeSyncError(it) })
        }
    }

    fun setNativeSync(enabled: Boolean) {
        _state.update { it.copy(nativeSync = enabled) }
        viewModelScope.launch { prefs.setNativeSync(enabled) }
    }

    fun resolveNativeConflict(choice: NativeConflictChoice) {
        val conflict = _state.value.nativeConflict ?: return
        val resolution = NativeResolution(choice, conflict.token)
        val file = pendingNativeImport
        if (file == null) syncNativeNow(resolution) else importNativeBackup(file, resolution)
    }

    fun dismissNativeConflict() {
        pendingNativeImport = null
        _state.update { it.copy(nativeConflict = null) }
    }

    fun exportNativeBackup(open: () -> OutputStream?) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(syncing = true) }
            try {
                val trace = DiagnosticTrace("webdav.backup.export", "encode")
                trace.record {
                    withWebDavMemoryGuard("原生备份导出") {
                        val data = repo.exportNativeBackup()
                        trace.stage = "write"
                        withContext(Dispatchers.IO) {
                            (open() ?: error("无法打开导出文件")).use { it.write(data) }
                        }
                    }
                }
                messages.emit("原生备份已导出")
            } catch (e: CancellationException) {
                throw e
            } catch (_: OutOfMemoryError) {
                try {
                    messages.emit("导出失败：内存不足，本次操作已跳过")
                } catch (_: Throwable) {
                }
            } catch (e: Exception) {
                messages.emit("导出失败：${describeSyncError(e)}")
            } finally {
                _state.update { it.copy(syncing = false) }
            }
        }
    }

    fun importNativeBackup(open: () -> InputStream?, resolution: NativeResolution? = null) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(syncing = true, nativeConflict = null) }
            pendingNativeImport = open
            try {
                withWebDavMemoryGuard("原生备份导入") {
                    val trace = DiagnosticTrace("webdav.backup.read", "read")
                    val bytes = trace.record {
                        withContext(Dispatchers.IO) {
                            (open() ?: error("无法读取备份文件")).use { input ->
                                val out = java.io.ByteArrayOutputStream()
                                val buf = ByteArray(8192)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    if (n > NATIVE_BACKUP_MAX_BYTES - out.size()) {
                                        trace.stage = "limit"
                                        error("原生备份超过 16 MiB")
                                    }
                                    out.write(buf, 0, n)
                                }
                                out.toByteArray()
                            }
                        }
                    }
                    repo.importNativeBackup(bytes, resolution, trace.id)
                    pendingNativeImport = null
                }
                messages.emit("原生来源、书架和阅读进度已合并")
            } catch (e: CancellationException) {
                throw e
            } catch (e: NativeBackupConflict) {
                _state.update { it.copy(nativeConflict = e) }
            } catch (_: OutOfMemoryError) {
                pendingNativeImport = null
                try {
                    messages.emit("恢复失败：内存不足，本次操作已跳过")
                } catch (_: Throwable) {
                }
            } catch (e: Exception) {
                pendingNativeImport = null
                messages.emit("恢复失败：${describeSyncError(e)}")
            } finally {
                _state.update { it.copy(syncing = false) }
            }
        }
    }

    fun refreshQuota() {
        if (!_state.value.officialConnected) return
        quotaJob?.cancel()
        _state.update { it.copy(quotaLoading = true) }
        quotaJob = viewModelScope.launch {
            val dav = repo.officialQuota()
            val result = if (dav.isSuccess && dav.getOrNull() == null) official.storageQuota() else dav
            val invalid = (dav.exceptionOrNull() as? WebDavClient.WebDavException)?.code == 401
            val quota = result.getOrNull()
            val outcome = when {
                invalid -> "invalid_app_password"
                quota != null -> "ok"
                else -> "unavailable"
            }
            UsageLog.event("webdav.quota", "outcome" to outcome)
            _state.update { it.copy(quota = quota, quotaLoading = false, quotaAppPasswordInvalid = invalid) }
        }
    }

    fun openBookFiles() {
        val s = _state.value
        if (s.busy || !s.configured) return
        loadBookFiles(restore = false)
    }

    fun closeBookFiles() {
        if (_state.value.bookFiles?.transferring == true) return
        bookFilesJob?.cancel()
        dismissLocalNetwork()
        _state.update { it.copy(bookFiles = null) }
    }

    fun loadBookFiles(restore: Boolean, syncShelf: Boolean = false) {
        val trace = DiagnosticTrace("webdav.book_files.list", "check")
        trace["restore"] = restore
        if (_state.value.bookFiles?.transferring == true) {
            trace.outcome = "busy"
            return trace.finish()
        }
        bookFilesJob?.cancel()
        _state.update { it.copy(bookFiles = BookFilesUiState(restore = restore)) }
        bookFilesJob = viewModelScope.launch {
            try {
                if (syncShelf) {
                    trace.stage = "sync"
                    repo.sync().getOrThrow()
                    updateSyncStatus()
                }
                val items = bookBackups.list(restore, trace)
                updateBookFiles { it.copy(items = items, loading = false) }
            } catch (e: CancellationException) {
                trace.outcome = "cancelled"
                throw e
            } catch (e: Exception) {
                trace.fail(connectionError(e))
                updateBookFiles { it.copy(loading = false, error = describeSyncError(e)) }
                if (e is LocalNetworkPermissionMissing) {
                    askLocalNetwork { loadBookFiles(restore, syncShelf) }
                }
            } finally {
                trace.finish()
            }
        }
    }

    fun selectBookFile(item: BookFileBackupItem) = updateBookFiles { page ->
        if (page.transferring || item.version == RestoreVersion.BLOCKED ||
            item.key in page.results && page.results[item.key] == null) {
            return@updateBookFiles page
        }
        val selection = if (item.key in page.selected) {
            page.selected - item.key
        } else {
            val otherVersions = page.items.filter { it.bookId == item.bookId }.map { it.key }
            page.selected - otherVersions.toSet() + item.key
        }
        page.copy(selected = selection)
    }

    fun selectAllBookFiles() = updateBookFiles { page ->
        if (page.transferring) return@updateBookFiles page
        val keys = page.items.filter { it.key !in page.results || page.results[it.key] != null }
            .groupBy { it.bookId }
            .values.mapNotNull { versions ->
                versions.firstOrNull { it.key in page.selected } ?: versions.singleOrNull()?.takeIf { it.canSelectAll }
            }
            .map { it.key }.toSet()
        page.copy(selected = if (keys == page.selected) emptySet() else keys)
    }

    fun transferBookFiles() {
        val page = _state.value.bookFiles ?: return
        val selection = page.items.filter { it.key in page.selected }
        if (page.loading || page.transferring || selection.isEmpty()) return
        updateBookFiles { it.copy(transferring = true, error = null) }
        bookFilesJob = viewModelScope.launch {
            try {
                bookBackups.transfer(page.restore, selection) { item, error ->
                    updateBookFiles { current ->
                        val discardedKeys = if (page.restore && error == null) {
                            current.items.filter { it.bookId == item.bookId && it.key != item.key }.map { it.key }.toSet()
                        } else {
                            emptySet()
                        }
                        current.copy(
                            items = current.items.filterNot { it.key in discardedKeys },
                            results = (current.results - discardedKeys) + (item.key to error),
                            selected = if (error == null) current.selected - item.key else current.selected,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateBookFiles { it.copy(error = describeSyncError(e)) }
                if (e is LocalNetworkPermissionMissing) askLocalNetwork(then = ::transferBookFiles)
            } finally {
                updateBookFiles { it.copy(transferring = false) }
                if (!page.restore) refreshQuota()
            }
            updateSyncStatus()
        }
    }

    fun cancelBookFileTransfer() {
        if (_state.value.bookFiles?.transferring == true) bookFilesJob?.cancel()
    }

    private suspend fun updateSyncStatus() {
        val config = prefs.config.first()
        _state.update {
            it.copy(
                lastSyncAt = config.lastSyncAt,
                nativeSync = config.nativeSync,
                lastSyncError = config.lastSyncError,
                lastSyncErrorAt = config.lastSyncErrorAt,
            )
        }
    }

    private fun updateBookFiles(update: (BookFilesUiState) -> BookFilesUiState) {
        _state.update { it.copy(bookFiles = it.bookFiles?.let(update)) }
    }

    private fun askLocalNetwork(then: () -> Unit) {
        afterLocalNetworkGrant = then
        _state.update { it.copy(testing = false, syncing = false, askLocalNetwork = true) }
    }

    /** 说明框点了「去授权」：页面接着拉起系统授权框，结果回到 [onLocalNetworkPermissionResult] */
    fun confirmLocalNetwork() = _state.update { it.copy(askLocalNetwork = false) }

    fun dismissLocalNetwork() {
        UsageLog.event("webdav.permission", "stage" to "local_network", "outcome" to "dismissed")
        afterLocalNetworkGrant = null
        _state.update { it.copy(askLocalNetwork = false) }
    }

    fun onLocalNetworkPermissionResult(granted: Boolean) {
        UsageLog.event("webdav.permission", "stage" to "local_network",
            "outcome" to if (granted) "granted" else "denied")
        val then = afterLocalNetworkGrant
        afterLocalNetworkGrant = null
        if (granted) {
            then?.invoke()
        } else {
            // 拒过一次之后系统可能不再弹框、直接回「拒绝」—— 得告诉用户去哪儿手动开
            messages.emit("没有「附近设备」权限，连不上局域网里的 WebDAV。可在系统设置 → 应用 → Inkwell → 权限里开启")
        }
    }

    private fun runAuth(block: suspend () -> Unit) {
        if (_state.value.busy) return
        authJob?.cancel()
        authJob = viewModelScope.launch {
            _state.update { it.copy(testing = true) }
            try {
                block()
            } finally {
                _state.update { it.copy(testing = false) }
            }
        }
    }

    private fun startCooldown() {
        cooldownJob?.cancel()
        cooldownJob = viewModelScope.launch {
            for (i in 60 downTo 1) {
                _state.update { it.copy(codeWait = i) }
                delay(1_000)
            }
            _state.update { it.copy(codeWait = 0) }
        }
    }
}
