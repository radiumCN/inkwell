package com.radium.inkwell.data.prefs

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import android.content.Context
import android.util.AtomicFile
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.radium.inkwell.data.net.OfficialWebDav
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.util.UUID
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import com.radium.inkwell.core.util.toHex
import com.radium.inkwell.core.webdav.NATIVE_BACKUP_MAX_BYTES
import com.radium.inkwell.core.webdav.NativeBackup
import com.radium.inkwell.core.webdav.NativeBackupCodec
import com.radium.inkwell.core.webdav.WebDavCertificatePin

private val Context.webDavDataStore by preferencesDataStore(
    name = "webdav",
    // 文件损坏（写到一半被杀、存储出错）时 DataStore 抛 CorruptionException，而设置流是启动就收集的：
    // 不兜的话应用每次启动都崩，唯一的出路是清除数据 —— 连同书架数据库一起没了。退回默认值
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

enum class WebDavProvider {
    CUSTOM,
    OFFICIAL,
}

data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val lastSyncAt: Long = 0,
    /**
     * 最近一次同步失败的原因与时间（自动同步也记）。比 [lastSyncAt] 新才算「现在是坏的」——
     * 之后成功过一次就清掉（见 [WebDavPrefs.markSynced]）。
     */
    val lastSyncError: String = "",
    val lastSyncErrorAt: Long = 0,
    /** 自动同步遇到不可恢复的本机错误时，暂停到此时间。手动同步成功后清除。 */
    val autoSyncBackoffUntil: Long = 0,
    /** 自动同步：冷启动 + 退到后台时静默同步 */
    val autoSync: Boolean = true,
    val nativeSync: Boolean = true,
    val provider: WebDavProvider = WebDavProvider.CUSTOM,
    val officialEmail: String = "",
    val officialAccessToken: String = "",
    val officialRefreshToken: String = "",
    val trustedCertificate: WebDavCertificatePin? = null,
) {
    val isConfigured: Boolean get() = url.isNotBlank() && username.isNotBlank()
    val isOfficialConnected: Boolean get() = provider == WebDavProvider.OFFICIAL && isConfigured
}

class WebDavPrefs(
    private val context: Context,
    private val cipher: SecretCipher = KeystoreSecretCipher(),
) {

    private object Keys {
        val URL = stringPreferencesKey("url")
        val USERNAME = stringPreferencesKey("username")
        val PASSWORD = stringPreferencesKey("password")
        val LAST_SYNC = longPreferencesKey("last_sync")
        val LAST_SYNC_ERROR = stringPreferencesKey("last_sync_error")
        val LAST_SYNC_ERROR_AT = longPreferencesKey("last_sync_error_at")
        val AUTO_SYNC_BACKOFF_UNTIL = longPreferencesKey("auto_sync_backoff_until")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val AUTO_SYNC = androidx.datastore.preferences.core.booleanPreferencesKey("auto_sync")
        val NATIVE_SYNC = androidx.datastore.preferences.core.booleanPreferencesKey("native_sync")
        val PROVIDER = stringPreferencesKey("provider")
        val OFFICIAL_EMAIL = stringPreferencesKey("official_email")
        val OFFICIAL_ACCESS = stringPreferencesKey("official_access")
        val OFFICIAL_REFRESH = stringPreferencesKey("official_refresh")
        val SYNC_LOCAL_STAMP = longPreferencesKey("sync_local_stamp")
        // 旧同步标记可能对应缺少简体匹配词的本地快照。升级后先完整回读一次，再复用 ETag。
        val REMOTE_VERSION = stringPreferencesKey("remote_version_v2")
        val TAGS_SYNC_LOCAL_STAMP = longPreferencesKey("tags_sync_local_stamp")
        val TAGS_REMOTE_VERSION = stringPreferencesKey("tags_remote_version_v1")
        val TAGS_CONDITIONS_VERIFIED = stringPreferencesKey("tags_conditions_verified_account")
        val CERTIFICATE_ORIGIN = stringPreferencesKey("certificate_origin")
        val CERTIFICATE_SHA256 = stringPreferencesKey("certificate_sha256")
    }

    val config: Flow<WebDavConfig> = context.webDavDataStore.data.map { p ->
        val url = p[Keys.URL] ?: ""
        val provider = if (p[Keys.PROVIDER] == "official") WebDavProvider.OFFICIAL else WebDavProvider.CUSTOM
        val origin = p[Keys.CERTIFICATE_ORIGIN]
        val sha256 = p[Keys.CERTIFICATE_SHA256]
        WebDavConfig(
            url = url,
            username = p[Keys.USERNAME] ?: "",
            // 这里只解不写。迁移放在 migrateSecrets()，别在 Flow 的 map 里做副作用 ——
            // 那会在每个订阅者上各触发一次写库，还可能把自己的写又喂回自己
            password = cipher.read(p[Keys.PASSWORD] ?: "").value,
            lastSyncAt = p[Keys.LAST_SYNC] ?: 0,
            lastSyncError = p[Keys.LAST_SYNC_ERROR] ?: "",
            lastSyncErrorAt = p[Keys.LAST_SYNC_ERROR_AT] ?: 0,
            autoSyncBackoffUntil = p[Keys.AUTO_SYNC_BACKOFF_UNTIL] ?: 0,
            autoSync = p[Keys.AUTO_SYNC] ?: true,
            nativeSync = p[Keys.NATIVE_SYNC] ?: true,
            provider = provider,
            officialEmail = p[Keys.OFFICIAL_EMAIL] ?: "",
            officialAccessToken = cipher.read(p[Keys.OFFICIAL_ACCESS] ?: "").value,
            officialRefreshToken = cipher.read(p[Keys.OFFICIAL_REFRESH] ?: "").value,
            trustedCertificate = if (provider == WebDavProvider.CUSTOM && origin != null && sha256 != null) {
                WebDavCertificatePin(origin, sha256).takeIf { it.matches(url) }
            } else {
                null
            },
        )
    }
        // 解密走 Keystore（跨进程）：WebDAV 设置页在 viewModelScope（主线程）上收这条流，别让它在主线程上解
        .flowOn(Dispatchers.IO)

    /**
     * 把升级前留下的明文口令原地换成密文。启动时跑一次即可。
     *
     * 不做的话，老用户的口令会一直以明文躺在磁盘上 —— 加密对他们等于没加。
     * 已是密文、或压根没配过 WebDAV 时什么都不做（不写库，免得白白改动文件）。
     */
    suspend fun migrateSecrets() {
        val stored = context.webDavDataStore.data.first()[Keys.PASSWORD] ?: return
        if (!cipher.read(stored).needsMigration) return
        context.webDavDataStore.edit { it[Keys.PASSWORD] = cipher.encrypt(stored) }
    }

    /**
     * 官方 DAV 根从 api 主机迁到站点主机。已连上的用户 DataStore 里还是旧 URL，
     * 不改写的话冷启动同步会 404。自备盘填了别的地址不动。
     */
    suspend fun migrateOfficialDavUrl() {
        val stored = context.webDavDataStore.data.first()[Keys.URL] ?: return
        if (!OfficialWebDav.isLegacyDav(stored)) return
        context.webDavDataStore.edit {
            it[Keys.URL] = OfficialWebDav.DAV
            it.remove(Keys.AUTO_SYNC_BACKOFF_UNTIL)
        }
    }

    suspend fun setAutoSync(on: Boolean) {
        context.webDavDataStore.edit {
            it[Keys.AUTO_SYNC] = on
            it.remove(Keys.AUTO_SYNC_BACKOFF_UNTIL)
        }
    }

    suspend fun save(url: String, username: String, password: String, certificate: WebDavCertificatePin? = null) {
        require(certificate == null || certificate.matches(url)) { "证书与 WebDAV 地址不匹配" }
        // 口令加密后落盘；空口令原样存空串，别把空串也包成信封（读回来还得解一次，没意义）
        val stored = if (password.isEmpty()) "" else cipher.encrypt(password)
        context.webDavDataStore.edit { p ->
            p[Keys.URL] = url.trim()
            p[Keys.USERNAME] = username.trim()
            p[Keys.PASSWORD] = stored
            p[Keys.PROVIDER] = "custom"
            p.remove(Keys.AUTO_SYNC_BACKOFF_UNTIL)
            if (certificate == null) {
                p.remove(Keys.CERTIFICATE_ORIGIN)
                p.remove(Keys.CERTIFICATE_SHA256)
            } else {
                p[Keys.CERTIFICATE_ORIGIN] = certificate.origin
                p[Keys.CERTIFICATE_SHA256] = certificate.sha256
            }
            p.remove(Keys.OFFICIAL_EMAIL)
            p.remove(Keys.OFFICIAL_ACCESS)
            p.remove(Keys.OFFICIAL_REFRESH)
        }
    }

    suspend fun saveOfficial(
        url: String,
        username: String,
        password: String,
        email: String,
        accessToken: String,
        refreshToken: String,
    ) {
        val storedPass = if (password.isEmpty()) "" else cipher.encrypt(password)
        context.webDavDataStore.edit { p ->
            p[Keys.URL] = url.trim()
            p[Keys.USERNAME] = username.trim()
            p[Keys.PASSWORD] = storedPass
            p[Keys.PROVIDER] = "official"
            p.remove(Keys.CERTIFICATE_ORIGIN)
            p.remove(Keys.CERTIFICATE_SHA256)
            p[Keys.OFFICIAL_EMAIL] = email.trim()
            p[Keys.OFFICIAL_ACCESS] = if (accessToken.isEmpty()) "" else cipher.encrypt(accessToken)
            p[Keys.OFFICIAL_REFRESH] = if (refreshToken.isEmpty()) "" else cipher.encrypt(refreshToken)
            p.remove(Keys.AUTO_SYNC_BACKOFF_UNTIL)
        }
    }

    suspend fun saveOfficialTokens(
        username: String,
        accessToken: String,
        refreshToken: String,
        email: String? = null,
    ) {
        context.webDavDataStore.edit { p ->
            check(p[Keys.PROVIDER] == "official" && p[Keys.USERNAME] == username) { "官方账号已切换" }
            p[Keys.OFFICIAL_ACCESS] = if (accessToken.isEmpty()) "" else cipher.encrypt(accessToken)
            p[Keys.OFFICIAL_REFRESH] = if (refreshToken.isEmpty()) "" else cipher.encrypt(refreshToken)
            if (!email.isNullOrBlank()) p[Keys.OFFICIAL_EMAIL] = email.trim()
        }
    }

    /** 改用自备盘：DAV 三件套留下，官方登录态清掉 */
    suspend fun switchToCustomKeepingDav() {
        context.webDavDataStore.edit { p ->
            p[Keys.PROVIDER] = "custom"
            p.remove(Keys.AUTO_SYNC_BACKOFF_UNTIL)
            p.remove(Keys.OFFICIAL_EMAIL)
            p.remove(Keys.OFFICIAL_ACCESS)
            p.remove(Keys.OFFICIAL_REFRESH)
        }
    }

    /** 退出官方同步：连 DAV 凭据一起清，避免下一台设备误用旧应用码 */
    suspend fun disconnectOfficial() {
        context.webDavDataStore.edit { p ->
            p[Keys.URL] = ""
            p[Keys.USERNAME] = ""
            p[Keys.PASSWORD] = ""
            p[Keys.PROVIDER] = "custom"
            p.remove(Keys.AUTO_SYNC_BACKOFF_UNTIL)
            p.remove(Keys.CERTIFICATE_ORIGIN)
            p.remove(Keys.CERTIFICATE_SHA256)
            p.remove(Keys.OFFICIAL_EMAIL)
            p.remove(Keys.OFFICIAL_ACCESS)
            p.remove(Keys.OFFICIAL_REFRESH)
        }
    }

    suspend fun markSynced(at: Long) {
        context.webDavDataStore.edit {
            it[Keys.LAST_SYNC] = at
            it.remove(Keys.LAST_SYNC_ERROR)
            it.remove(Keys.LAST_SYNC_ERROR_AT)
            it.remove(Keys.AUTO_SYNC_BACKOFF_UNTIL)
        }
    }

    /**
     * 记下这次同步为什么失败。自动同步失败从前是静默的：断网、口令过期、服务器满了，
     * 用户只会在换了设备、发现进度没过来时才知道 —— 那时已经晚了好几天。
     */
    suspend fun markSyncFailed(reason: String, at: Long) {
        context.webDavDataStore.edit {
            it[Keys.LAST_SYNC_ERROR] = reason
            it[Keys.LAST_SYNC_ERROR_AT] = at
        }
    }

    /** 失败信息和自动同步退避必须一次写入，避免手动同步恰好成功时退避又被写回。 */
    suspend fun markAutoSyncFailed(reason: String, at: Long, backoffUntil: Long) {
        context.webDavDataStore.edit {
            // 自动同步释放同步锁后，手动同步可能已经成功。成功时间更新后不应再写回旧退避。
            if ((it[Keys.LAST_SYNC] ?: 0) < at) {
                it[Keys.LAST_SYNC_ERROR] = reason
                it[Keys.LAST_SYNC_ERROR_AT] = at
                it[Keys.AUTO_SYNC_BACKOFF_UNTIL] = backoffUntil
            }
        }
    }

    /**
     * 上次完整同步之后两边各自停在哪：拍本地快照时本地的「最新修改时间」[SyncMark.localStamp]，
     * 远端备份当时的版本 [SyncMark.remote]（连同是哪个地址、哪个账号 —— 换了账号，旧标记绝不能被当成「远端没变」）。
     * 自动同步据此判断两边都没动过、整次跳过，见 WebDavRepository.syncLocked。
     */
    data class SyncMark(val localStamp: Long, val remote: String?)

    suspend fun setNativeSync(enabled: Boolean) {
        context.webDavDataStore.edit {
            it[Keys.NATIVE_SYNC] = enabled
            it.remove(Keys.AUTO_SYNC_BACKOFF_UNTIL)
        }
    }

    internal data class NativeSyncBase(val snapshot: NativeBackup, val verified: Boolean)

    internal fun readNativeBase(account: String): NativeSyncBase? {
        val file = nativeState(account)
        val stream = try {
            file.openRead()
        } catch (_: FileNotFoundException) {
            return null
        }
        return stream.use {
            val flag = it.read()
            check(flag in 0..1 && file.baseFile.length() <= NATIVE_BACKUP_MAX_BYTES + 1L) { "原生同步记录异常" }
            NativeSyncBase(NativeBackupCodec.decode(it), flag == 1)
        }
    }

    internal fun saveNativeBase(account: String, snapshot: NativeBackup, verified: Boolean) {
        val bytes = NativeBackupCodec.encode(snapshot)
        val file = nativeState(account)
        val stream = file.startWrite()
        try {
            stream.write(if (verified) 1 else 0)
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    private fun nativeState(account: String): AtomicFile {
        val key = MessageDigest.getInstance("SHA-256").digest(account.toByteArray()).toHex()
        return AtomicFile(File(context.filesDir, "native-sync/$key"))
    }

    suspend fun syncMark(): SyncMark {
        val p = context.webDavDataStore.data.first()
        return SyncMark(p[Keys.SYNC_LOCAL_STAMP] ?: -1L, p[Keys.REMOTE_VERSION])
    }

    /** [remote] 为 null（服务器不给版本标记）就清掉旧的：下次照常完整同步 */
    suspend fun saveSyncMark(localStamp: Long, remote: String?) {
        context.webDavDataStore.edit {
            it[Keys.SYNC_LOCAL_STAMP] = localStamp
            if (remote != null) it[Keys.REMOTE_VERSION] = remote else it.remove(Keys.REMOTE_VERSION)
        }
    }

    suspend fun tagsSyncMark(): SyncMark {
        val p = context.webDavDataStore.data.first()
        return SyncMark(p[Keys.TAGS_SYNC_LOCAL_STAMP] ?: -1L, p[Keys.TAGS_REMOTE_VERSION])
    }

    suspend fun saveTagsSyncMark(localStamp: Long, remote: String?) {
        context.webDavDataStore.edit {
            it[Keys.TAGS_SYNC_LOCAL_STAMP] = localStamp
            if (remote != null) it[Keys.TAGS_REMOTE_VERSION] = remote else it.remove(Keys.TAGS_REMOTE_VERSION)
        }
    }

    suspend fun isTagsConditionsVerified(account: String): Boolean =
        context.webDavDataStore.data.first()[Keys.TAGS_CONDITIONS_VERIFIED] == account

    suspend fun markTagsConditionsVerified(account: String) {
        context.webDavDataStore.edit { it[Keys.TAGS_CONDITIONS_VERIFIED] = account }
    }

    /**
     * 本机的设备 id，第一次要时生成。生成放在 edit 里做：edit 是串行的，读改写不会被插队。
     * 从前是「读一次、没有就生成、再写」，阅读记录和同步同时第一次要它时会各生成一个 ——
     * 阅读时长按设备 id 分行，两个 id 就把本机的时长劈成了两台「设备」。
     */
    suspend fun deviceId(): String {
        context.webDavDataStore.data.first()[Keys.DEVICE_ID]?.let { return it }
        var id = ""
        context.webDavDataStore.edit { p ->
            id = p[Keys.DEVICE_ID] ?: UUID.randomUUID().toString().also { p[Keys.DEVICE_ID] = it }
        }
        return id
    }
}
