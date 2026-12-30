package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.webdav.SyncMetrics.Stage
import kotlinx.coroutines.CancellationException
import java.io.IOException
import java.io.InputStream

/**
 * Independent WebDAV sync for the multi-dimensional tag system:
 * - Official WebDAV: conditional GET/PUT on [TAG_BACKUP_PATH] with ETag concurrency control.
 * - Self-hosted WebDAV: per-device content-addressed snapshots under `inkwell/devices-v1/tags-*.json.gz`.
 */
class TagBackupSync(private val client: WebDavClient, private val metrics: SyncMetrics = SyncMetrics()) {
    data class Result(
        val synced: Boolean,
        val remoteVersion: String? = null,
    )

    suspend fun runDevices(
        device: String,
        local: suspend () -> TagBackup,
        apply: suspend (TagBackup, TagBackup) -> Boolean,
    ): Boolean {
        val devices = DeviceBackups(client, device, DeviceBackups.Kind.TAGS)
        val remote = mutableListOf<TagBackup>()
        val own = mutableListOf<Pair<String, TagBackup>>()
        metrics.measure(Stage.READ) { client.getSnapshot(TAG_BACKUP_PATH, TAG_BACKUP_MAX_BYTES) { input -> decode(input) } }
            ?.let { remote += it.value }
        metrics.measure(Stage.READ) {
            devices.prepare()
            devices.readEach(decode = { input -> decode(input) }) { file ->
                remote += file.value
                if (file.own) own += file.name to file.value
            }
        }
        repeat(3) {
            val current = metrics.measure(Stage.LOCAL) { local().canonical() }
            if (remote.isEmpty() && current.isEmpty) return false
            val merged = metrics.measure(Stage.MERGE) { TagBackupMerge.mergeAll(current, remote) }
            val needsUpload = own.none { it.second == merged }
            val encoded = if (needsUpload) TagBackupCodec.encode(merged) else null
            if (!metrics.measure(Stage.APPLY) { apply(current, merged) }) return@repeat
            if (encoded != null) {
                val published = metrics.measure(Stage.WRITE) { devices.publish(encoded) }
                metrics.measure(Stage.WRITE) { devices.prune(own.map { it.first }, published) }
            }
            return true
        }
        throw IOException("本机正在编辑标签数据，请稍后再试")
    }

    suspend fun run(
        verified: Boolean = false,
        local: suspend () -> TagBackup,
        apply: suspend (TagBackup, TagBackup) -> Boolean,
        onVerified: suspend () -> Unit = {},
    ): Result {
        var conditionsVerified = verified
        repeat(3) {
            val snapshot = metrics.measure(Stage.READ) { client.getSnapshot(TAG_BACKUP_PATH, TAG_BACKUP_MAX_BYTES) { input -> decode(input) } }
            val remote = snapshot?.value
            val current = metrics.measure(Stage.LOCAL) { local().canonical() }
            if (remote == null && current.isEmpty) {
                return Result(synced = false, remoteVersion = null)
            }
            val merged = if (remote == null) current else metrics.measure(Stage.MERGE) { TagBackupMerge.merge(current, remote) }
            if (remote != null && remote == merged) {
                if (!metrics.measure(Stage.APPLY) { apply(current, merged) }) return@repeat
                return Result(synced = true, remoteVersion = snapshot.etag?.let { "etag:$it" })
            }
            // Encode before applying locally so oversized/corrupted payloads fail atomically.
            val encoded = TagBackupCodec.encode(merged)
            if (!metrics.measure(Stage.APPLY) { apply(current, merged) }) return@repeat
            if (snapshot != null && snapshot.etag == null) {
                throw IOException("服务器未提供可靠的标签备份版本标识，已保留远端标签文件")
            }
            if (!conditionsVerified) {
                metrics.measure(Stage.WRITE) { client.verifyBackupConditions(TAG_BACKUP_PATH) }
                conditionsVerified = true
                onVerified()
            }
            try {
                val written = metrics.measure(Stage.WRITE) { client.putConditional(TAG_BACKUP_PATH, encoded, snapshot?.etag) }
                return Result(synced = true, remoteVersion = written?.let { "etag:$it" })
            } catch (e: WebDavClient.WebDavException) {
                if (e.code == 412) return@repeat
                throw e
            } catch (e: IOException) {
                val confirmed = try {
                    metrics.measure(Stage.READ) { client.getSnapshot(TAG_BACKUP_PATH, TAG_BACKUP_MAX_BYTES) { input -> input.contentEquals(encoded) } }
                        ?.takeIf { it.value }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    null
                }
                if (confirmed != null) {
                    return Result(synced = true, remoteVersion = confirmed.etag?.let { "etag:$it" })
                }
                throw e
            }
        }
        throw IOException("本机或其他设备正在编辑标签数据，请稍后再试")
    }

    private fun decode(input: InputStream): TagBackup = try {
        TagBackupCodec.decode(input)
    } catch (e: CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw IOException("标签备份太大，本机内存不足以解析，本次同步已跳过", e)
    }
}
