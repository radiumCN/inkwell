package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.webdav.SyncMetrics.Stage
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException

/**
 * 一次可重试的读、合并、条件写入。放在纯 JVM 层，用两个客户端交错请求验证，
 * 不把多设备竞争留给真机上的偶然时序。服务器仍需正确实现 HTTP 条件请求。
 */
class BackupSync(
    private val client: WebDavClient,
    private val validateRemote: (BackupPayload) -> Unit = {},
    private val metrics: SyncMetrics = SyncMetrics(),
) {
    data class Result(val remoteVersion: String?)

    suspend fun run(
        path: String,
        local: suspend () -> BackupPayload,
        apply: suspend (BackupMerger.MergeResult) -> Unit,
    ): Result = syncFile(path, local, apply) { current, remote -> restoreSimplifiedRules(path, current, remote) }

    private suspend fun restoreSimplifiedRules(
        path: String,
        current: BackupPayload,
        remote: BackupPayload?,
    ): BackupPayload? {
        val localRules = current.replaceRules
        val remoteRules = remote?.replaceRules.orEmpty()
        if (localRules.none { it.pattern.isEmpty() } && remoteRules.none { it.pattern.isEmpty() }) {
            return remote
        }

        // 旧设备改写主备份时只保留空 pattern。单独保存已知的简体匹配词，启停和删除仍由主备份决定。
        fun rulesOnly(rules: List<BackupReplaceRule>) = BackupPayload(
            deviceId = current.deviceId, exportedAt = current.exportedAt, replaceRules = rules,
        )
        val known = BackupMerger.merge(
            rulesOnly(localRules.filter { it.simplifiedPattern != null }),
            rulesOnly(remoteRules.filter { it.simplifiedPattern != null }),
        ).replaceRules
        val termsFile = path.removeSuffix(".json.gz") + "-simplified-rules-v1.json.gz"
        var saved = known
        syncFile(termsFile, { rulesOnly(known) }, { saved = it.replaceRules })
        val byId = saved.associateBy { it.id }
        if (byId.isEmpty()) return remote

        fun restore(rule: BackupReplaceRule): BackupReplaceRule {
            if (rule.pattern.isNotEmpty() || rule.simplifiedPattern != null) return rule
            return byId[rule.id]?.simplifiedPattern?.let { rule.copy(simplifiedPattern = it) } ?: rule
        }
        // 本机也可能刚从旧版升级，仅有占位记录。作为远端候选交给正常合并，保留本机变更检测。
        val restoredLocal = localRules.mapNotNull { rule -> restore(rule).takeIf { it !== rule } }
        val restoredRemote = remoteRules.map(::restore)
        if (restoredLocal.isEmpty() && restoredRemote == remoteRules) return remote
        val recovered = BackupMerger.merge(rulesOnly(restoredLocal), rulesOnly(restoredRemote)).replaceRules
        return remote?.copy(replaceRules = recovered) ?: rulesOnly(recovered)
    }

    private class PreparedSync(
        val etag: String?,
        val hasSnapshot: Boolean,
        val payload: BackupPayload,
        val merged: BackupMerger.MergeResult?,
        val unchanged: Boolean,
    )

    private suspend fun prepareSyncStep(
        path: String,
        local: suspend () -> BackupPayload,
        prepareRemote: suspend (BackupPayload, BackupPayload?) -> BackupPayload?,
    ): PreparedSync {
        val snapshot = metrics.measure(Stage.READ) { client.getSnapshot(path, LEGACY_BACKUP_MAX_BYTES) { input -> decode(input) } }
        val remote = snapshot?.value
        val current = metrics.measure(Stage.LOCAL) { local() }
        val merged = prepareRemote(current, remote)?.let { metrics.measure(Stage.MERGE) { BackupMerger.merge(current, it, metrics) } }
        val payload = if (merged == null) current else current.withMerge(merged)
        val unchanged = remote != null && sameContent(payload, remote)
        return PreparedSync(
            etag = snapshot?.etag,
            hasSnapshot = snapshot != null,
            payload = payload,
            merged = merged,
            unchanged = unchanged,
        )
    }

    private suspend fun syncFile(
        path: String,
        local: suspend () -> BackupPayload,
        apply: suspend (BackupMerger.MergeResult) -> Unit,
        prepareRemote: suspend (BackupPayload, BackupPayload?) -> BackupPayload? = { _, remote -> remote },
    ): Result {
        repeat(3) {
            // remote 与 current 在 prepareSyncStep 返回后即离开栈帧，编码前可先被 GC 回收。
            val prepared = prepareSyncStep(path, local, prepareRemote)
            if (prepared.unchanged) {
                if (prepared.merged != null) metrics.measure(Stage.APPLY) { apply(prepared.merged) }
                return Result(prepared.etag?.let { "etag:$it" })
            }
            // 编码先于本地 apply：超大/损坏载荷必须在任何本地写入前失败，避免「同步失败但本机已半合并」。
            val encoded = BackupCodec.encode(prepared.payload)
            val hadMerge = prepared.merged != null
            if (prepared.merged != null) metrics.measure(Stage.APPLY) { apply(prepared.merged) }
            // 只有同一次下载提供了可靠的版本标识，才允许覆盖远端文件。
            if (prepared.hasSnapshot && prepared.etag == null) {
                throw IOException("服务器未提供可靠的备份版本标识，已读取远端更新，但未覆盖上传；请检查 WebDAV 服务的 ETag 支持")
            }
            try {
                val written = metrics.measure(Stage.WRITE) { client.putConditional(path, encoded, prepared.etag) }
                return Result(written?.let { "etag:$it" })
            } catch (e: WebDavClient.WebDavException) {
                if (e.code != 412) throw e
                // 对面抢先写入：重新下载，再拍本地快照。上一轮已采纳的更新也会参与合并。
            } catch (e: IOException) {
                // 响应可以在服务器提交后丢失。只读回确认，下一次同步再决定是否需要写入。
                val confirmed = try {
                    metrics.measure(Stage.READ) { client.getSnapshot(path, LEGACY_BACKUP_MAX_BYTES) { input -> input.contentEquals(encoded) } }
                        ?.takeIf { it.value }
                } catch (_: IOException) {
                    null
                }
                if (confirmed != null) return Result(confirmed.etag?.let { "etag:$it" })
                val localStatus = if (!hadMerge) "本机数据已保留" else "已下载的更新已合并到本机"
                throw IOException("服务器上的备份写入尚未确认，$localStatus。下次同步会重新读取服务器备份", e)
            }
        }
        throw IOException("其他设备正在更新备份，本次同步未完成，请稍后重试")
    }

    suspend fun runDevices(
        path: String,
        device: String,
        local: suspend () -> BackupPayload,
        apply: suspend (BackupMerger.MergeResult) -> Unit,
    ): Result {
        val devices = DeviceBackups(client, device, DeviceBackups.Kind.LEGACY)
        var remote = metrics.measure(Stage.READ) { client.getSnapshot(path, DeviceBackups.Kind.LEGACY.limit) { input -> decode(input) } }
            ?.value
        val own = mutableListOf<Pair<String, BackupPayload>>()
        metrics.measure(Stage.READ) {
            devices.prepare()
            devices.readEach(decode = { input -> decode(input) }) { file ->
                val incoming = file.value
                if (file.own) own += file.name to incoming
                val previous = remote
                remote = if (previous == null) incoming else metrics.mergeReplica {
                    previous.withMerge(BackupMerger.merge(previous, incoming))
                }
            }
        }
        val current = metrics.measure(Stage.LOCAL) { local() }
        val merged = remote?.let { metrics.measure(Stage.MERGE) { BackupMerger.merge(current, it, metrics) } }
        val payload = if (merged == null) current else current.withMerge(merged)
        val needsPublish = own.none { sameContent(payload, it.second) }
        // 设备快照同样先编码再 apply，超限时不能把只在本机合并的结果留下来却没发布出去。
        val encoded = if (needsPublish) BackupCodec.encode(payload) else null
        if (merged != null) metrics.measure(Stage.APPLY) { apply(merged) }
        if (needsPublish) {
            val published = metrics.measure(Stage.WRITE) { devices.publish(checkNotNull(encoded)) }
            metrics.measure(Stage.WRITE) { devices.prune(own.map { it.first }, published) }
        }
        return Result(null)
    }

    private fun decode(input: InputStream): BackupPayload = try {
        BackupCodec.decode(input).also(validateRemote)
    } catch (e: CancellationException) {
        throw e
    } catch (e: OutOfMemoryError) {
        throw IOException("远端备份太大，本机内存不足以解析，本次同步已跳过", e)
    } catch (e: Exception) {
        if (e.containsOutOfMemoryError()) {
            throw IOException("远端备份太大，本机内存不足以解析，本次同步已跳过", e)
        }
        if (e.isBackupLimitExceeded()) throw e
        // 损坏与未来版本都保留，方便恢复或升级后重试。
        throw IOException("远端备份无法读取，已保留原文件，请检查备份或升级应用后重试", e)
    }

    private fun BackupPayload.withMerge(merged: BackupMerger.MergeResult) = copy(
        books = merged.books, sources = merged.sources,
        replaceRules = merged.replaceRules, rssSources = merged.rssSources,
        readerSettings = merged.mergedReaderSettings, appSettings = merged.mergedAppSettings,
        readingStats = merged.readingStats,
    )

    private fun sameContent(a: BackupPayload, b: BackupPayload): Boolean =
        a.version == b.version &&
            a.books.associateBy { it.id } == b.books.associateBy { it.id } &&
            a.sources.associateBy { it.id } == b.sources.associateBy { it.id } &&
            a.replaceRules.associateBy { it.id } == b.replaceRules.associateBy { it.id } &&
            a.rssSources.associateBy { it.id } == b.rssSources.associateBy { it.id } &&
            a.readerSettings == b.readerSettings && a.appSettings == b.appSettings &&
            a.readingStats.associateBy { it.key } == b.readingStats.associateBy { it.key }
}
