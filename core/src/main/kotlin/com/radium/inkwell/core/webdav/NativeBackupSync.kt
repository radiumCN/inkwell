package com.radium.inkwell.core.webdav

import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.util.UUID

class NativeBackupMissing : IOException("远端原生备份已找不到，可以用本机与上次同步的数据重建。")

/** The private probe verifies actual precondition handling through proxies and third-party DAV servers. */
class NativeBackupSync(private val client: WebDavClient) {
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
            val snapshot = client.getSnapshot(NATIVE_BACKUP_PATH, NATIVE_BACKUP_MAX_BYTES)
            if (snapshot == null && base != null && !recreateMissing) throw NativeBackupMissing()
            val remote = snapshot?.let { NativeBackupCodec.decode(it.bytes) }
            val current = local()
            if (remote == null && base == null && current.sources.isEmpty() && current.books.isEmpty()) return false
            val merged = (remote ?: base)?.let { NativeBackupMerge.merge(current, it, base, resolution) } ?: current
            if (!apply(current, merged)) return@repeat
            if (remote != null) {
                // The local records now include these remote edits, even if the following write loses a race.
                saveBase(remote, conditionsVerified)
                base = remote
            }
            if (remote == merged) return true
            if (snapshot != null && snapshot.etag == null) {
                throw IOException("服务器未提供强 ETag，已保留远端原生文件")
            }
            if (!conditionsVerified) {
                verifyConditions()
                conditionsVerified = true
            }
            val encoded = NativeBackupCodec.encode(merged)
            try {
                client.putConditional(NATIVE_BACKUP_PATH, encoded, snapshot?.etag)
            } catch (e: WebDavClient.WebDavException) {
                if (e.code == 412) return@repeat
                throw e
            } catch (e: IOException) {
                val observed = try {
                    client.getSnapshot(NATIVE_BACKUP_PATH, NATIVE_BACKUP_MAX_BYTES)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    null
                }
                if (observed?.bytes?.contentEquals(encoded) != true) throw e
            }
            saveBase(merged, conditionsVerified)
            return true
        }
        throw IOException("本机或其他设备正在编辑原生数据，请稍后再试")
    }

    private suspend fun verifyConditions() {
        val probe = "inkwell/.native-probe-${UUID.randomUUID()}.bin"
        val value = byteArrayOf(11)
        val rejected = byteArrayOf(22)
        try {
            client.putConditional(probe, value, null)
            expect412 { client.putConditional(probe, rejected, null) }
            val snapshot = client.getSnapshot(probe, 16)
            if (snapshot?.etag == null) throw IOException("WebDAV 没有提供强 ETag，原生同步仅可读取")
            expect412 { client.putConditional(probe, rejected, "\"not-${UUID.randomUUID()}\"") }
            if (client.getSnapshot(probe, 16)?.bytes?.contentEquals(value) != true) {
                throw IOException("WebDAV 忽略了条件写入，已停止上传原生备份")
            }
        } finally {
            try {
                client.deleteProbe(probe)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                // A probe name cannot overlap a snapshot. A cleanup failure must not mask the upload error.
            }
        }
    }

    private suspend fun expect412(operation: suspend () -> Unit) {
        try {
            operation()
        } catch (e: WebDavClient.WebDavException) {
            if (e.code == 412) return
            throw e
        }
        throw IOException("WebDAV 未拒绝冲突写入，已停止上传原生备份")
    }
}
