package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.webdav.SyncMetrics.Stage
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.io.InputStream

class NativeBackupMissing : IOException("远端原生备份已找不到，可以用本机与上次同步的数据重建。")

/** The private probe verifies actual precondition handling through proxies and third-party DAV servers. */
class NativeBackupSync(private val client: WebDavClient, private val metrics: SyncMetrics = SyncMetrics()) {
    suspend fun runDevices(
        device: String,
        initialBase: NativeBackup?,
        resolution: NativeResolution?,
        recreateMissing: Boolean = false,
        local: suspend () -> NativeBackup,
        apply: suspend (NativeBackup, NativeBackup) -> Boolean,
        saveBase: suspend (NativeBackup) -> Unit,
    ): Boolean {
        val devices = DeviceBackups(client, device, DeviceBackups.Kind.NATIVE)
        val remote = mutableListOf<NativeBackup>()
        val own = mutableListOf<Pair<String, NativeBackup>>()
        metrics.measure(Stage.READ) { client.getSnapshot(NATIVE_BACKUP_PATH, NATIVE_BACKUP_MAX_BYTES) { input -> decode(input) } }
            ?.let { remote += it.value }
        metrics.measure(Stage.READ) {
            devices.prepare()
            devices.readEach(decode = { input -> decode(input) }) { file ->
                val incoming = file.value
                remote += incoming
                if (file.own) own += file.name to incoming
            }
        }
        if (remote.isEmpty() && initialBase != null) {
            if (!recreateMissing) throw NativeBackupMissing()
            remote += initialBase
        }
        repeat(3) {
            val current = metrics.measure(Stage.LOCAL) { local() }
            if (remote.isEmpty() && current.sources.isEmpty() && current.books.isEmpty()) return false
            val merged = metrics.measure(Stage.MERGE) { mergeNativeDevices(current, remote, initialBase, resolution, metrics) }
            if (!metrics.measure(Stage.APPLY) { apply(current, merged.copy(ruleHistory = emptyMap())) }) return@repeat
            if (own.none { it.second == merged }) {
                val published = metrics.measure(Stage.WRITE) { devices.publish(NativeBackupCodec.encode(merged)) }
                metrics.measure(Stage.WRITE) { devices.prune(own.map { it.first }, published) }
            }
            saveBase(merged)
            return true
        }
        throw IOException("本机正在编辑原生数据，请稍后再试")
    }

    suspend fun run(
        initialBase: NativeBackup?,
        verified: Boolean,
        resolution: NativeResolution?,
        recreateMissing: Boolean = false,
        local: suspend () -> NativeBackup,
        apply: suspend (NativeBackup, NativeBackup) -> Boolean,
        saveBase: suspend (NativeBackup, Boolean) -> Unit,
    ): Boolean {
        var base = initialBase
        var conditionsVerified = verified
        repeat(3) {
            val snapshot = metrics.measure(Stage.READ) { client.getSnapshot(NATIVE_BACKUP_PATH, NATIVE_BACKUP_MAX_BYTES) { input -> decode(input) } }
            if (snapshot == null && base != null && !recreateMissing) throw NativeBackupMissing()
            val remote = snapshot?.value
            val current = metrics.measure(Stage.LOCAL) { local() }
            if (remote == null && base == null && current.sources.isEmpty() && current.books.isEmpty()) return false
            val merged = (remote ?: base)?.let { metrics.measure(Stage.MERGE) { NativeBackupMerge.merge(current, it, base, resolution, metrics) } } ?: current
            if (!metrics.measure(Stage.APPLY) { apply(current, merged) }) return@repeat
            if (remote != null) {
                // The local records now include these remote edits, even if the following write loses a race.
                saveBase(remote, conditionsVerified)
                base = remote
            }
            if (remote == merged) return true
            if (snapshot != null && snapshot.etag == null) {
                throw IOException("服务器未提供可靠的备份版本标识，已保留远端原生文件")
            }
            if (!conditionsVerified) {
                metrics.measure(Stage.WRITE) { client.verifyBackupConditions(NATIVE_BACKUP_PATH) }
                conditionsVerified = true
            }
            val encoded = NativeBackupCodec.encode(merged)
            try {
                metrics.measure(Stage.WRITE) { client.putConditional(NATIVE_BACKUP_PATH, encoded, snapshot?.etag) }
            } catch (e: WebDavClient.WebDavException) {
                if (e.code == 412) return@repeat
                throw e
            } catch (e: IOException) {
                val observed = try {
                    metrics.measure(Stage.READ) { client.getSnapshot(NATIVE_BACKUP_PATH, NATIVE_BACKUP_MAX_BYTES) { input -> input.contentEquals(encoded) } }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    null
                }
                if (observed?.value != true) throw e
            }
            saveBase(merged, conditionsVerified)
            return true
        }
        throw IOException("本机或其他设备正在编辑原生数据，请稍后再试")
    }

    private fun decode(input: InputStream): NativeBackup = try {
        NativeBackupCodec.decode(input)
    } catch (e: CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw IOException("原生备份太大，本机内存不足以解析，本次同步已跳过", e)
    }
}
