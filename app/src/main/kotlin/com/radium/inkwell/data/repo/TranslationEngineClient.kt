package com.radium.inkwell.data.repo

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import com.radium.inkwell.translation.ITranslationEngine
import com.radium.inkwell.translation.TranslationEngineContract as Contract
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class TranslationEngineStatus(val message: String, val canInstall: Boolean = false) {
    UNSUPPORTED("端侧翻译需要 ARM64 设备"),
    MISSING("首次使用需要安装翻译引擎，模型可在翻译模型页自行下载", canInstall = true),
    INCOMPATIBLE("翻译引擎需要更新", canInstall = true),
    UNTRUSTED("翻译引擎签名与墨水不一致，请卸载该组件后重试"),
    READY("翻译引擎已安装"),
}

@Suppress("DEPRECATION") // Android 12 沿用 Int flags。
internal class TranslationEnginePackage(private val context: Context) {
    private val pm get() = context.packageManager
    private val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    val name = Contract.PACKAGE_NAME + if (debug) ".debug" else ""
    val service = ComponentName(name, Contract.SERVICE_NAME)
    val activation = ComponentName(name, Contract.ACTIVATION_ACTIVITY)

    fun status(): TranslationEngineStatus {
        if (!Process.is64Bit() || "arm64-v8a" !in Build.SUPPORTED_ABIS) return TranslationEngineStatus.UNSUPPORTED
        val installed = try {
            pm.getPackageInfo(name, flags)
        } catch (_: PackageManager.NameNotFoundException) {
            return TranslationEngineStatus.MISSING
        }
        if (!matchesAppSignature(installed)) return TranslationEngineStatus.UNTRUSTED
        return if (supportsProtocol(installed)) TranslationEngineStatus.READY else TranslationEngineStatus.INCOMPATIBLE
    }

    fun verify(apk: File) {
        val candidate = pm.getPackageArchiveInfo(apk.path, flags)
            ?: throw SecurityException("翻译引擎安装包无法解析")
        if (candidate.packageName != name || !matchesAppSignature(candidate)) {
            throw SecurityException("翻译引擎包名或签名校验失败")
        }
        if (!supportsProtocol(candidate)) throw SecurityException("翻译引擎版本与当前应用不兼容")
    }

    private fun matchesAppSignature(candidate: PackageInfo): Boolean {
        val expected = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
            .signingInfo?.apkContentsSigners.orEmpty().toSet()
        return expected.isNotEmpty() && candidate.signingInfo?.apkContentsSigners.orEmpty().toSet() == expected
    }

    private fun supportsProtocol(info: PackageInfo) =
        info.services.orEmpty().any {
            it.name == service.className && it.exported && it.enabled && it.permission == "$name.BIND" &&
                it.metaData?.getInt(Contract.PROTOCOL_KEY) == Contract.PROTOCOL
        } && info.activities.orEmpty().any {
            it.name == activation.className && it.exported && it.enabled && it.permission == "$name.BIND"
        }

    private companion object {
        const val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_ACTIVITIES or
            PackageManager.GET_SERVICES or PackageManager.GET_META_DATA
    }
}

internal class TranslationConnectionFailure(val reason: String, message: String) : IllegalStateException(message)

internal class TranslationEngineClient(private val app: Context, private val activity: ComponentActivity? = null) {
    val enginePackage = TranslationEnginePackage(app)
    private var binding: Connection? = null

    suspend fun connect(): ITranslationEngine = withContext(Dispatchers.Main.immediate) {
        val current = binding ?: bind() ?: run {
            // HyperOS 等系统会拒绝用跨应用绑定启动组件。由前台阅读界面打开组件后再绑定。
            if (!activate()) throw TranslationConnectionFailure("activation_failed", "无法启动翻译引擎，请在阅读界面重试")
            binding ?: bind() ?: throw TranslationConnectionFailure("bind_rejected", "系统阻止了翻译引擎启动，请重试")
        }
        try {
            withTimeoutOrNull(8_000) { current.ready.await() }
                ?: throw TranslationConnectionFailure("connect_timeout", "翻译引擎连接超时，请重试")
        } catch (error: Exception) {
            unbind(current)
            throw error
        }
    }

    suspend fun close() = withContext(Dispatchers.Main.immediate) {
        binding?.let(::unbind)
    }

    private fun bind(): Connection? {
        val status = enginePackage.status()
        if (status != TranslationEngineStatus.READY) throw TranslationConnectionFailure(status.name.lowercase(), status.message)
        val connection = Connection()
        binding = connection
        try {
            if (app.bindService(Intent().setComponent(enginePackage.service), connection, Context.BIND_AUTO_CREATE)) return connection
        } catch (error: Exception) {
            unbind(connection)
            throw error
        }
        unbind(connection)
        return null
    }

    private suspend fun activate(): Boolean {
        val host = activity ?: return false
        if (!host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return false
        val result = CompletableDeferred<Boolean>()
        val launcher = host.activityResultRegistry.register(UUID.randomUUID().toString(), ActivityResultContracts.StartActivityForResult()) {
            result.complete(it.resultCode == Activity.RESULT_OK)
        }
        return try {
            launcher.launch(Intent().setComponent(enginePackage.activation))
            // 系统确认由用户决定何时完成，阅读会话取消时再随协程结束等待。
            result.await()
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } finally {
            launcher.unregister()
        }
    }

    private fun unbind(connection: Connection) {
        if (binding != connection) return
        binding = null
        try {
            app.unbindService(connection)
        } catch (_: IllegalArgumentException) {
            // 系统可能在建立连接之前拒绝 bindService。
        }
        connection.ready.completeExceptionally(TranslationConnectionFailure("disconnected", "翻译引擎连接已断开，请重试"))
    }

    private inner class Connection : ServiceConnection {
        val ready = CompletableDeferred<ITranslationEngine>()

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            ready.complete(ITranslationEngine.Stub.asInterface(service))
        }

        override fun onServiceDisconnected(name: ComponentName) = unbind(this)
        override fun onBindingDied(name: ComponentName) = unbind(this)
        override fun onNullBinding(name: ComponentName) = unbind(this)
    }
}
