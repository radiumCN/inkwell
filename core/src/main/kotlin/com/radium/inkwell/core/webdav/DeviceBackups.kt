package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.util.toHex
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** 自备 WebDAV 上每次上传使用含内容摘要的新文件名，确认写入后才清理本设备的前一份。 */
internal class DeviceBackups(
    private val client: WebDavClient,
    device: String,
    private val kind: Kind,
) {
    enum class Kind(val prefix: String, val limit: Int) {
        LEGACY("backup", 32 * 1024 * 1024),
        NATIVE("native", NATIVE_BACKUP_MAX_BYTES),
    }

    data class Snapshot(val name: String, val own: Boolean, val bytes: ByteArray)

    private val owner = device.toByteArray().backupDigest()
    private val pattern = Regex(kind.prefix + "-([a-f0-9]{64})-([a-f0-9]{64})-[a-f0-9]{32}\\.json\\.gz")

    suspend fun prepare() {
        client.mkcol(DIRECTORY)
    }

    suspend fun readEach(consume: suspend (Snapshot) -> Unit) {
        for (name in client.deviceBackupNames(DIRECTORY)) {
            val match = pattern.matchEntire(name) ?: continue
            val bytes = client.getSnapshot("$DIRECTORY/$name", kind.limit)?.bytes ?: continue
            val (_, writer, digest) = match.groupValues
            // 正在上传的文件也可能已经能在目录里看到，只有正文完整时才能参与合并。
            if (bytes.backupDigest() == digest) consume(Snapshot(name, writer == owner, bytes))
        }
    }

    suspend fun publish(bytes: ByteArray): String {
        if (bytes.size > kind.limit) throw IOException("设备备份超过允许的大小")
        val generation = UUID.randomUUID().toString().replace("-", "")
        val name = "${kind.prefix}-$owner-${bytes.backupDigest()}-$generation.json.gz"
        val path = "$DIRECTORY/$name"
        try {
            client.put(path, bytes, "application/gzip")
        } catch (e: WebDavClient.WebDavException) {
            throw e
        } catch (e: IOException) {
            if (!confirmed(path, bytes)) throw e
            return name
        }
        if (!confirmed(path, bytes)) throw IOException("设备备份尚未确认写入，请稍后重试")
        return name
    }

    suspend fun prune(ownNames: List<String>, keep: String) {
        for (name in ownNames) {
            if (name != keep) client.deleteDeviceBackup("$DIRECTORY/$name")
        }
    }

    private suspend fun confirmed(path: String, bytes: ByteArray): Boolean =
        client.getSnapshot(path, kind.limit)?.bytes?.contentEquals(bytes) == true

    private companion object {
        const val DIRECTORY = "inkwell/devices-v1"
    }
}

internal fun ByteArray.backupDigest(): String = MessageDigest.getInstance("SHA-256").digest(this).toHex()
