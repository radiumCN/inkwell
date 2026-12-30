package com.radium.inkwell.data.repo

import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.core.webdav.SyncMetrics
import java.io.IOException

import com.radium.inkwell.core.source.BookSourceTypes
import com.radium.inkwell.core.webdav.BackupBook
import com.radium.inkwell.core.webdav.BackupSync
import com.radium.inkwell.core.webdav.BackupMerger
import com.radium.inkwell.core.webdav.BackupPayload
import com.radium.inkwell.core.webdav.BackupReplaceRule
import com.radium.inkwell.core.webdav.BackupSource
import com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX
import com.radium.inkwell.core.webdav.WebDavClient
import com.radium.inkwell.core.webdav.WebDavCertificatePin
import com.radium.inkwell.core.webdav.inspectWebDavCertificate
import com.radium.inkwell.core.webdav.WebDavQuota
import com.radium.inkwell.core.webdav.BackupBookTag
import com.radium.inkwell.core.webdav.BackupTag
import com.radium.inkwell.core.webdav.BackupTagGroup
import com.radium.inkwell.core.webdav.NativeBackup
import com.radium.inkwell.core.webdav.NativeBackupBook
import com.radium.inkwell.core.webdav.NativeBackupCodec
import com.radium.inkwell.core.webdav.NativeBackupConflict
import com.radium.inkwell.core.webdav.NativeBackupMerge
import com.radium.inkwell.core.webdav.NativeBackupMissing
import com.radium.inkwell.core.webdav.NativeBackupSync
import com.radium.inkwell.core.webdav.NativeReadingAnchor
import com.radium.inkwell.core.webdav.NativeResolution
import com.radium.inkwell.core.webdav.TAG_BACKUP_PATH
import com.radium.inkwell.core.webdav.TagBackup
import com.radium.inkwell.core.webdav.TagBackupSync
import com.radium.inkwell.core.webdav.clearDeletedProgress
import com.radium.inkwell.core.webdav.containsOutOfMemoryError
import com.radium.inkwell.core.webdav.isBackupLimitExceeded
import com.radium.inkwell.core.webdav.nativeTextHash
import androidx.room3.withReadTransaction
import androidx.room3.withWriteTransaction
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.dao.BookDao
import com.radium.inkwell.data.db.dao.BookSourceDao
import com.radium.inkwell.data.db.dao.ChapterDao
import com.radium.inkwell.data.db.dao.TagDao
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookSourceEntity
import com.radium.inkwell.data.db.entity.BookTagEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ReplaceRuleEntity
import com.radium.inkwell.data.db.entity.TagEntity
import com.radium.inkwell.data.db.entity.TagGroupEntity
import com.radium.inkwell.data.net.OfficialWebDav
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.prefs.ReaderPrefs
import com.radium.inkwell.data.prefs.WebDavConfig
import com.radium.inkwell.data.prefs.WebDavProvider
import com.radium.inkwell.data.prefs.WebDavPrefs
import com.radium.inkwell.data.prefs.exportForBackup
import com.radium.inkwell.data.prefs.importFromBackup
import com.radium.inkwell.util.LocalNetworkAccess
import com.radium.inkwell.util.LocalNetworkPermissionMissing
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.time.TimeSource

class WebDavRepository(
    private val db: InkwellDb,
    private val bookDao: BookDao,
    private val chapterDao: ChapterDao,
    private val sourceDao: BookSourceDao,
    private val cache: ChapterContentCache,
    private val prefs: WebDavPrefs,
    private val readerPrefs: ReaderPrefs,
    private val appPrefs: AppPrefs,
    private val replaceRules: ReplaceRuleRepository,
    private val localNetwork: LocalNetworkAccess,
    private val bookRepo: BookRepository,
    /**
     * 共用应用的 HTTP 客户端（WebDavClient 在它上面派生自己的超时）。从前每次同步都 new 一个
     * OkHttpClient：连接池、线程池、TLS 会话全是新的，退到后台一次就重新握一次手。
     */
    private val http: okhttp3.OkHttpClient,
    private val readingStats: ReadingStatsRepository,
    private val tagDao: TagDao = db.tagDao(),
) {
    private companion object {
        const val DIR = "inkwell"
        const val BACKUP = "inkwell/backup.json.gz"
        const val MANUAL_NATIVE_BASE = "\u0000manual"
        const val UP_TO_DATE = "已是最新"
        private val backupJson = Json { ignoreUnknownKeys = true; isLenient = true }
    }

    /**
     * 同一时刻只跑一次同步。入口有三个（冷启动、退到后台、设置页手点），彼此不知情：
     * 启动即进设置页点「立即同步」就是两次 merge 加两次 PUT 并行 —— 后 PUT 的那份
     * 基于更旧的本地快照，会把前一份刚合并进来的远端更新又盖回去。
     */
    private val syncMutex = Mutex()

    suspend fun inspectCertificate(url: String): WebDavCertificatePin = inspectWebDavCertificate(url, http)

    suspend fun testConnection(
        url: String,
        username: String,
        password: String,
        certificate: WebDavCertificatePin? = null,
    ): Result<Unit> = WebDavClient(url, username, password, http, certificate).check()

    /**
     * 双向同步：GET 远端 → 字段级 LWW 合并 → 写回本地 → PUT 合并结果。
     *
     * @param auto 自动同步（冷启动、退到后台）。两边都没动过就整次跳过，见 [syncLocked]；
     *   设置页手点的「立即同步」照常完整走一遍 —— 那是用户明说要同步。
     */
    suspend fun sync(
        auto: Boolean = false,
        resolution: NativeResolution? = null,
        recreateMissing: Boolean = false,
    ): Result<String> = sync(auto, config = null, resolution, recreateMissing)

    internal suspend fun syncAuto(syncId: Int) = sync(auto = true, config = null, syncId = syncId)

    private suspend fun sync(
        auto: Boolean,
        config: WebDavConfig?,
        resolution: NativeResolution? = null,
        recreateMissing: Boolean = false,
        syncId: Int = DiagnosticTrace.nextId(),
    ): Result<String> {
        val started = TimeSource.Monotonic.markNow()
        var outcome = "cancelled"
        var errorCategory: String? = null
        try {
            // 编解码、解析书源和双向合并都在 IO 执行，手动同步由主线程发起。
            val message = withContext(Dispatchers.IO) {
                syncMutex.withLock {
                    val target = config ?: prefs.config.first()
                    val legacy = try {
                        syncPart(syncId, "books") { syncLocked(auto, target, it) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (config != null || e.containsOutOfMemoryError()) throw e
                        // A broken old file must not prevent recovery of the independent native file.
                        try {
                            if (target.nativeSync) syncPart(syncId, "native") {
                                syncNative(target, resolution, recreateMissing, it)
                            }
                        } catch (native: Exception) {
                            if (native is CancellationException) throw native
                            if (native is NativeBackupConflict || native is NativeBackupMissing) throw native
                            e.addSuppressed(native)
                        }
                        throw e
                    }
                    val nativeSynced = config == null && target.nativeSync && syncPart(syncId, "native") {
                        syncNative(target, resolution, recreateMissing, it)
                    }
                    val tagsSynced = config == null && syncPart(syncId, "tags") { syncTags(auto, target, it) }
                    when {
                        nativeSynced -> "$legacy · 原生来源已同步"
                        tagsSynced && legacy == UP_TO_DATE -> "同步完成"
                        else -> legacy
                    }
                }
            }
            outcome = if (message == UP_TO_DATE) "up_to_date" else "ok"
            return Result.success(message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            outcome = "failed"
            errorCategory = "memory"
            val failure = IOException("备份同步时内存不足，本次同步已跳过", e)
            val failedAt = System.currentTimeMillis()
            ignoreFailure {
                if (auto) {
                    prefs.markAutoSyncFailed(
                        describeSyncError(failure), failedAt, failedAt + AUTO_SYNC_OOM_BACKOFF_MS,
                    )
                } else {
                    prefs.markSyncFailed(describeSyncError(failure), failedAt)
                }
            }
            return Result.failure(failure)
        } catch (e: Exception) {
            outcome = "failed"
            val outOfMemory = e.containsOutOfMemoryError()
            val limitExceeded = e.isBackupLimitExceeded()
            errorCategory = when {
                outOfMemory -> "memory"
                limitExceeded -> "limit"
                else -> syncErrorCategory(e)
            }
            // 记录失败本身出错时，仍把原来的失败交还给设置页。
            val failedAt = System.currentTimeMillis()
            ignoreFailure {
                if (auto && (outOfMemory || limitExceeded)) {
                    prefs.markAutoSyncFailed(
                        describeSyncError(e), failedAt, failedAt + AUTO_SYNC_OOM_BACKOFF_MS,
                    )
                } else {
                    prefs.markSyncFailed(describeSyncError(e), failedAt)
                }
            }
            return Result.failure(e)
        } finally {
            val trigger = when {
                auto -> "auto"
                config != null -> "before_book_backup"
                else -> "manual"
            }
            ignoreFailure {
                UsageLog.event(
                    "webdav.sync.result", "sync_id" to syncId, "trigger" to trigger, "outcome" to outcome,
                    "duration_ms" to started.elapsedNow().inWholeMilliseconds, "error_category" to errorCategory,
                )
            }
        }
    }

    private inline fun ignoreFailure(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
        }
    }

    private inline fun <T> syncPart(syncId: Int, part: String, action: (SyncMetrics) -> T): T {
        // 只在这次合并期间保留至多三本的最后一次选择。选择不代表写入成功。
        val choices = linkedMapOf<String, String>()
        val metrics = SyncMetrics { id, decision ->
            if (choices.size < 3 || id in choices) choices[id] = decision
        }
        val started = TimeSource.Monotonic.markNow()
        var outcome = "failed"
        var category: String? = null
        try {
            val result = action(metrics)
            outcome = "ok"
            return result
        } catch (e: CancellationException) {
            outcome = "cancelled"
            throw e
        } catch (e: Exception) {
            category = when (e) {
                is NativeBackupConflict -> "source_conflict"
                is NativeBackupMissing -> "backup_missing"
                else -> syncErrorCategory(e)
            }
            throw e
        } finally {
            ignoreFailure {
                UsageLog.event("webdav.sync.part", "sync_id" to syncId, "part" to part, "outcome" to outcome,
                    "last_stage" to metrics.lastStage?.name?.lowercase(), "error_category" to category,
                    "duration_ms" to started.elapsedNow().inWholeMilliseconds, "conflicts" to metrics.conflicts,
                    *SyncMetrics.Stage.entries.map { it.name.lowercase() + "_ms" to metrics.millis(it) }.toTypedArray())
                if (metrics.replicaMerges > 0) {
                    UsageLog.event("webdav.sync.replicas", "sync_id" to syncId, "part" to part,
                        "merges" to metrics.replicaMerges, "merge_ms" to metrics.replicaMergeMillis)
                }
                if (metrics.progress.isNotEmpty()) {
                    UsageLog.event("webdav.sync.progress", "sync_id" to syncId, "part" to part,
                        *metrics.progress.toList().toTypedArray())
                }
                for ((id, decision) in choices) {
                    UsageLog.event("webdav.sync.choice", "sync_id" to syncId, "part" to part,
                        "book" to UsageLog.reference(id), "decision" to decision)
                }
            }
        }
    }

    private suspend fun syncLocked(auto: Boolean, config: WebDavConfig, metrics: SyncMetrics): String {
        val url = if (OfficialWebDav.isLegacyDav(config.url)) OfficialWebDav.DAV else config.url
        val client = clientFor(config, url)
        val official = OfficialWebDav.resolveDavUrl(url) == OfficialWebDav.DAV
        // 版本标记连同是哪个地址、哪个账号一起记：换了账号，旧标记不能被当成「远端没变」
        // 升级后的第一次同步要为已有简体规则创建独立备份，即使主文件没有变化。
        val account = "rules-v1\u0000" + url + "\u0000" + config.username + "\u0000"

        // 两边都没动过就整次跳过。自动同步的常态是「切出 App 时什么都没改」：从前每次都整份下载、
        // 合并、再整份上传 —— 几千个书源的备份就是每切一次后台几 MB 的上下行。
        // 本地：「最新修改时间」与上次拍快照时记下的**相等**（见 [localChangeAt]）；
        // 远端：版本标记（ETag / Last-Modified）与上次同步后记下的一致。任何一样拿不准都当动过，照常完整同步。
        if (auto && official) {
            val mark = prefs.syncMark()
            if (mark.remote != null && localChangeAt() == mark.localStamp) {
                val remoteNow = metrics.read { remoteVersion(client) }?.let { account + it }
                if (remoteNow == mark.remote) {
                    prefs.markSynced(System.currentTimeMillis())
                    return UP_TO_DATE
                }
            }
        }

        // 先建目录再读：首次同步时 inkwell/ 还不存在，直接 GET 备份文件，
        // 坚果云对「父目录不存在」回的是 409 而不是 404 —— 同步就一次都成不了。
        // MKCOL 是幂等的（已存在返回 405，客户端当成功）。
        client.mkcol(DIR)

        var localStamp = 0L
        var applied = 0
        val local: suspend () -> BackupPayload = {
            // 每次冲突重试都重新拍快照；先记修改标记，期间落库的新修改留给下次同步。
            localStamp = localChangeAt()
            buildLocalPayload()
        }
        val apply: suspend (BackupMerger.MergeResult) -> Unit = { merged -> applied += applyToLocal(merged) }
        val sync = BackupSync(client, ::validateLegacyBackup, metrics)
        val result = if (official) sync.run(BACKUP, local, apply)
        else sync.runDevices(BACKUP, "android:" + prefs.deviceId(), local, apply)
        prefs.markSynced(System.currentTimeMillis())
        prefs.saveSyncMark(localStamp, result.remoteVersion?.let { account + it })
        return if (applied > 0) "同步完成，合并了 $applied 项远端更新" else "同步完成"
    }

    internal suspend fun bookFilesClient(syncShelf: Boolean = false): WebDavClient {
        val config = prefs.config.first()
        val url = if (OfficialWebDav.isLegacyDav(config.url)) OfficialWebDav.DAV else config.url
        if (syncShelf) sync(auto = false, config).getOrThrow()
        return clientFor(config, url)
    }

    private fun davAccount(config: WebDavConfig): String =
        OfficialWebDav.resolveDavUrl(config.url).trimEnd('/') + "\u0000" + config.username

    private suspend fun syncNative(
        config: WebDavConfig, resolution: NativeResolution?, recreateMissing: Boolean, metrics: SyncMetrics,
    ): Boolean {
        val url = OfficialWebDav.resolveDavUrl(config.url)
        val client = clientFor(config, url)
        val account = davAccount(config)
        val base = prefs.readNativeBase(account)
        client.mkcol(DIR)
        val sync = NativeBackupSync(client, metrics)
        if (url != OfficialWebDav.DAV) {
            return sync.runDevices(
                device = "android:" + prefs.deviceId(),
                initialBase = base?.snapshot,
                resolution = resolution,
                recreateMissing = recreateMissing,
                local = { buildNativeBackup(localAnchorBase()) },
                apply = ::applyNativeBackup,
                saveBase = { prefs.saveNativeBase(account, it, false) },
            )
        }
        return sync.run(
            initialBase = base?.snapshot,
            verified = base?.verified == true,
            resolution = resolution,
            recreateMissing = recreateMissing,
            local = { buildNativeBackup(localAnchorBase()) },
            apply = ::applyNativeBackup,
            saveBase = { snapshot, verified -> prefs.saveNativeBase(account, snapshot, verified) },
        )
    }

    private suspend fun syncTags(auto: Boolean, config: WebDavConfig, metrics: SyncMetrics): Boolean {
        val url = OfficialWebDav.resolveDavUrl(config.url)
        val client = clientFor(config, url)
        val official = url == OfficialWebDav.DAV
        // 旧标记可能包含尚未上传的编辑。只更新本地标记前缀，让升级后的首次同步重新核对远端。
        val account = "tags-snapshot-v1\u0000" + url + "\u0000" + config.username + "\u0000"

        if (auto && official) {
            val mark = prefs.tagsSyncMark()
            if (mark.remote?.startsWith(account) == true && tagDao.lastChangeAt() == mark.localStamp) {
                val remoteNow = metrics.read { remoteTagVersion(client) }?.let { account + it }
                if (remoteNow == mark.remote) return false
            }
        }

        client.mkcol(DIR)
        val sync = TagBackupSync(client, metrics)
        // 分组、标签和关联需来自同一个数据库快照。网络操作在事务外执行。
        suspend fun localSnapshot() = db.withReadTransaction { buildTagBackup() }
        if (!official) {
            return sync.runDevices(
                device = "android:" + prefs.deviceId(),
                local = ::localSnapshot,
                apply = ::applyTagBackup,
            )
        }
        var syncedStamp = 0L
        var appliedRemote = false
        val davAcc = davAccount(config)
        val result = sync.run(
            verified = prefs.isTagsConditionsVerified(davAcc),
            local = ::localSnapshot,
            apply = { before, merged ->
                val applied = applyTagBackup(before, merged)
                if (applied) {
                    if (before != merged) appliedRemote = true
                    // 与 TagDao.lastChangeAt 同口径，只标记本次快照，排除上传期间的编辑。
                    syncedStamp = maxOf(
                        merged.groups.maxOfOrNull { it.updatedAt } ?: 0L,
                        merged.tags.maxOfOrNull { it.updatedAt } ?: 0L,
                        merged.bookTags.maxOfOrNull { it.updatedAt } ?: 0L,
                    )
                }
                applied
            },
            onVerified = { prefs.markTagsConditionsVerified(davAcc) },
        )
        if (result.synced) {
            prefs.saveTagsSyncMark(syncedStamp, result.remoteVersion?.let { account + it })
        }
        return appliedRemote
    }

    private suspend fun remoteTagVersion(client: WebDavClient): String? =
        try {
            client.version(TAG_BACKUP_PATH)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    internal suspend fun buildTagBackup(): TagBackup = TagBackup(
        groups = tagDao.getAllGroupsIncludingDeleted().map {
            BackupTagGroup(
                id = it.id,
                name = it.name,
                sortOrder = it.sortOrder,
                updatedAt = it.updatedAt,
                deleted = it.deleted,
            )
        },
        tags = tagDao.getAllTagsIncludingDeleted().map {
            BackupTag(
                id = it.id,
                groupId = it.groupId,
                name = it.name,
                sortOrder = it.sortOrder,
                updatedAt = it.updatedAt,
                deleted = it.deleted,
            )
        },
        bookTags = tagDao.getAllBookTagsIncludingDeleted().map {
            BackupBookTag(
                bookId = it.bookId,
                tagId = it.tagId,
                deleted = it.deleted,
                updatedAt = it.updatedAt,
            )
        },
    ).canonical()

    internal suspend fun applyTagBackup(before: TagBackup, merged: TagBackup): Boolean {
        if (before == merged) return true
        val oldGroups = before.groups.associateBy { it.id }
        val oldTags = before.tags.associateBy { it.id }
        val oldEdges = before.bookTags.associateBy { it.bookId to it.tagId }
        val changedGroups = merged.groups.filter { oldGroups[it.id] != it }
        val changedTags = merged.tags.filter { oldTags[it.id] != it }
        val changedEdges = merged.bookTags.filter { oldEdges[it.bookId to it.tagId] != it }
        return db.withWriteTransaction {
            if (buildTagBackup() != before) return@withWriteTransaction false
            if (changedGroups.isNotEmpty()) {
                tagDao.upsertGroups(
                    changedGroups.map {
                        TagGroupEntity(
                            id = it.id,
                            name = it.name,
                            sortOrder = it.sortOrder,
                            updatedAt = it.updatedAt,
                            deleted = it.deleted,
                        )
                    },
                )
            }
            if (changedTags.isNotEmpty()) {
                tagDao.upsertTags(
                    changedTags.map {
                        TagEntity(
                            id = it.id,
                            groupId = it.groupId,
                            name = it.name,
                            sortOrder = it.sortOrder,
                            updatedAt = it.updatedAt,
                            deleted = it.deleted,
                        )
                    },
                )
            }
            if (changedEdges.isNotEmpty()) {
                tagDao.upsertBookTags(
                    changedEdges.map {
                        BookTagEntity(
                            bookId = it.bookId,
                            tagId = it.tagId,
                            deleted = it.deleted,
                            updatedAt = it.updatedAt,
                        )
                    },
                )
            }
            true
        }
    }

    suspend fun exportNativeBackup(): ByteArray = withWebDavMemoryGuard("原生备份导出") {
        withContext(Dispatchers.IO) {
            syncMutex.withLock { NativeBackupCodec.encode(buildNativeBackup(localAnchorBase())) }
        }
    }

    suspend fun importNativeBackup(
        bytes: ByteArray, resolution: NativeResolution? = null, traceId: Int = DiagnosticTrace.nextId(),
    ) {
        val trace = DiagnosticTrace("webdav.backup.import", "lock", traceId)
        trace["resolving"] = resolution != null
        try {
            withWebDavMemoryGuard("原生备份导入") {
                withContext(Dispatchers.IO) {
                    syncMutex.withLock {
                        trace.stage = "decode"
                        val remote = NativeBackupCodec.decode(bytes)
                        trace.stage = "snapshot"
                        val local = buildNativeBackup(localAnchorBase())
                        trace.stage = "merge"
                        val merged = NativeBackupMerge.merge(local, remote, resolution = resolution)
                        trace.stage = "apply"
                        check(applyNativeBackup(local, merged)) { "本机数据刚发生变化，请重试导入" }
                        trace.stage = "save_base"
                        prefs.saveNativeBase(MANUAL_NATIVE_BASE, merged, false)
                    }
                }
            }
        } catch (e: CancellationException) {
            trace.outcome = "cancelled"
            throw e
        } catch (e: NativeBackupConflict) {
            trace.outcome = "conflict"
            throw e
        } catch (e: Exception) {
            trace.fail(when {
                e.containsOutOfMemoryError() -> "memory"
                e.isBackupLimitExceeded() -> "limit"
                else -> DiagnosticTrace.category(e)
            })
            throw e
        } finally {
            trace.finish()
        }
    }

    internal suspend fun nativeAnchor(
        book: BookEntity,
        onReadFailure: (Exception) -> Unit = {},
    ): NativeReadingAnchor? = withContext(Dispatchers.IO) {
        if (book.pendingChapterTitle != null || book.readAt <= 0 ||
            book.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) != true
        ) return@withContext null
        book.nativeChapterUrl?.let { return@withContext NativeReadingAnchor(it, book.nativeTextHash) }
        val synced = try {
            localAnchorBase()?.books?.firstOrNull {
                it.book.id == book.id && it.book.readAt == book.readAt && it.book.sourceId == book.sourceId &&
                    it.book.bookUrl == book.bookUrl && it.book.readCharOffset == book.readCharOffset
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onReadFailure(e)
            null
        }
        // 基线也包含本机刚迁入、从未取过目录的书，缺少 URL 时仍由迁入章名定位。
        // 真正接收的无 URL 进度由 applyNativeBackup 在书行中显式记录空串。
        synced?.anchor
    }

    private suspend fun localAnchorBase(): NativeBackup? {
        val config = prefs.config.first()
        val synced = if (config.isConfigured) prefs.readNativeBase(davAccount(config))?.snapshot else null
        val restored = prefs.readNativeBase(MANUAL_NATIVE_BASE)?.snapshot
        if (restored == null) return synced
        if (synced == null) return restored
        val books = (synced.books + restored.books).groupBy { it.book.id }.values
            .map { records -> records.maxBy { it.book.readAt } }
        return synced.copy(books = books)
    }

    private suspend fun buildNativeBackup(base: NativeBackup?, includeAnchors: Boolean = true): NativeBackup {
        val sources = sourceDao.getAllIdsIncludingDeleted().asSequence().filter { it.startsWith(NATIVE_SOURCE_ID_PREFIX) }
            .toList().mapNotNull { sourceDao.getById(it)?.toBackupSource() }.sortedBy { it.id }
        val oldBooks = base?.books?.associateBy { it.book.id }.orEmpty()
        val books = bookDao.getAll().filter {
            it.type == BookType.NET && it.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true &&
                (it.inShelf || it.deleted || it.removedFromShelf)
        }.map { entry ->
            val book = entry.toBackupBook()
            if (!includeAnchors || book.deleted || book.pendingChapterTitle != null) return@map NativeBackupBook(book)
            val old = oldBooks[book.id]?.takeIf { it.book.readAt == book.readAt && it.book.sourceId == book.sourceId &&
                it.book.bookUrl == book.bookUrl && it.book.readCharOffset == book.readCharOffset }
            val chapter = chapterDao.get(book.id, book.readChapterIndex)
            val anchor = when {
                book.readAt <= 0 -> null
                entry.nativeChapterUrl != null -> entry.nativeChapterUrl.takeIf { it.isNotEmpty() }
                    ?.let { NativeReadingAnchor(it, entry.nativeTextHash) }
                old?.anchor != null -> old.anchor
                else -> chapter?.url?.let {
                    val hash = if (replaceRules.purifyForBook(book.id).isEmpty()) {
                        cache.readEntry(book.id, it)?.takeIf { cached -> cached.lossless }?.content?.elements
                            ?.let { elements -> nativeTextHash(chapter.title, elements) }
                    } else null
                    NativeReadingAnchor(it, hash)
                }
            }
            NativeBackupBook(book, anchor)
        }.sortedBy { it.book.id }
        return NativeBackup(sources = sources, books = books)
    }

    internal suspend fun applyNativeBackup(before: NativeBackup, merged: NativeBackup): Boolean {
        if (before == merged) return true
        val sources = before.sources.associateBy { it.id }
        val books = before.books.associateBy { it.book.id }
        val changedBooks = merged.books.filter { books[it.book.id] != it }
        val changedRules = merged.sources.mapNotNullTo(hashSetOf()) { source ->
            source.id.takeIf { sources[it]?.let { old -> old.json != source.json } == true }
        }
        val invalidate = linkedSetOf<String>()
        val deletedCovers = mutableListOf<String>()
        val applied = db.withWriteTransaction {
            val now = buildNativeBackup(null, includeAnchors = false)
            if (now.sources != before.sources || now.books.map { it.book } != before.books.map { it.book }) {
                return@withWriteTransaction false
            }
            if (changedRules.isNotEmpty()) {
                bookDao.getAll().filter { it.sourceId in changedRules }.forEach { invalidate += it.id }
            }
            for (source in merged.sources) {
                if (source == sources[source.id]) continue
                val entity = sourceDao.getById(source.id)
                sourceDao.upsert(
                    (entity?.takeIf { it.json == source.json }
                        ?: BookSourceEntity(id = source.id, name = source.name, json = source.json, updatedAt = source.updatedAt))
                        .copy(name = source.name, enabled = source.enabled, sortOrder = source.sortOrder,
                            json = source.json,
                            updatedAt = if (entity != null && entity.json != source.json) {
                                maxOf(entity.updatedAt + 1, source.updatedAt)
                            } else source.updatedAt, groupName = source.groupName,
                            deleted = source.deleted),
                )
            }
            for (record in changedBooks) {
                val book = record.book
                val existing = bookDao.getById(book.id)
                check(existing == null || existing.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true) {
                    "原生备份与旧书架有重复的书籍 ID"
                }
                val sameBinding = existing != null && existing.sourceId == book.sourceId && existing.bookUrl == book.bookUrl
                val beforeRecord = books[book.id]
                val keepAnchor = sameBinding && !existing.deleted && beforeRecord?.anchor == record.anchor &&
                    existing.readAt == book.readAt && existing.readChapterIndex == book.readChapterIndex &&
                    existing.readCharOffset == book.readCharOffset && existing.pendingChapterTitle == book.pendingChapterTitle
                if (existing != null && (!sameBinding || book.deleted)) invalidate += book.id
                if (book.deleted) {
                    existing?.customCoverPath?.let(deletedCovers::add)
                    if (existing?.deleted == false) db.bookmarkDao().deleteByBook(book.id)
                }
                // The directory address is derived locally for an existing binding. A later sync must not
                // restore an obsolete remote address while refresh is pending or after it has succeeded.
                val tocUrl = if (sameBinding) existing.tocUrl else book.tocUrl
                val updated = (existing?.clearDeletedProgress() ?: BookEntity(id = book.id, type = BookType.NET, title = book.title,
                    addedAt = book.addedAt, updatedAt = book.updatedAt)).copy(
                    title = book.title, author = book.author, intro = book.intro, coverPath = book.coverUrl,
                    customCoverPath = existing?.customCoverPath.takeUnless { book.deleted },
                    customTitle = existing?.customTitle.takeUnless { book.deleted },
                    customAuthor = book.customAuthor, rating = book.rating.coerceIn(0, 10),
                    sourceId = book.sourceId, bookUrl = book.bookUrl, tocUrl = tocUrl,
                    totalChapters = book.totalChapters, readChapterIndex = book.readChapterIndex,
                    readCharOffset = book.readCharOffset, readAt = book.readAt, addedAt = book.addedAt,
                    pendingChapterTitle = book.pendingChapterTitle.takeIf { record.anchor == null },
                    // 迁入的章名等待首刷目录对齐。此时写入空 URL 会绕过按章名匹配。
                    nativeChapterUrl = when {
                        record.anchor == null && book.pendingChapterTitle != null -> null
                        keepAnchor -> existing.nativeChapterUrl
                        else -> record.anchor?.chapterUrl.orEmpty().takeIf { book.readAt > 0 }
                    },
                    nativeTextHash = if (keepAnchor) existing.nativeTextHash
                        else record.anchor?.textHash?.takeIf { book.readAt > 0 },
                    updatedAt = book.updatedAt, groupName = book.groupName, hidden = book.hidden,
                    deleted = book.deleted, removedFromShelf = book.removedFromShelf,
                    inShelf = !book.deleted && !book.removedFromShelf,
                ).clearDeletedProgress()
                if (updated != existing) bookDao.upsert(updated)
            }
            changedRules.forEach { bookDao.invalidateTocForSource(it) }
            invalidate.forEach { chapterDao.deleteByBook(it) }
            true
        }
        if (applied) {
            invalidate.forEach { cache.clear(it) }
            deletedCovers.forEach { bookRepo.deleteCustomCover(it) }
        }
        return applied
    }

    suspend fun officialQuota(): Result<WebDavQuota?> = try {
        val config = prefs.config.first()
        check(config.isOfficialConnected) { "请先连接官方同步" }
        Result.success(clientFor(config, OfficialWebDav.resolveDavUrl(config.url)).quota())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private suspend fun clientFor(config: WebDavConfig, url: String): WebDavClient {
        check(config.isConfigured) { "尚未配置 WebDAV" }
        if (localNetwork.isBlocked(url)) throw LocalNetworkPermissionMissing()
        val certificate = config.trustedCertificate.takeIf { config.provider == WebDavProvider.CUSTOM }
        return WebDavClient(url, config.username, config.password, http, certificate)
    }

    /**
     * 本地会进备份的东西最近一次改动的时间：书架（含进度）、书源、净化规则、两份设置、阅读时长。
     *
     * 当「版本」用，按相等比（见 [syncLocked]）：任何一笔新写入，时间戳只要比现有的都新，这个值就变。
     * 盲区只剩系统时间被往回调之后的写入（新时间戳比已有的旧）—— 那种情况等时间走过来，或下一次手动同步。
     * 合并时写进本地的远端改动也会让它变：拉过远端更新的下一次自动同步会再完整走一遍，之后就稳定了。
     */
    private suspend fun localChangeAt(): Long = maxOf(
        maxOf(bookDao.lastChangeAt(), sourceDao.lastChangeAt()),
        replaceRules.lastChangeAt(),
        maxOf(appPrefs.updatedAt(), readerPrefs.updatedAt()),
        readingStats.lastChangeAt(),
    )

    /** 远端备份的版本标记；读不到（服务器不支持 HEAD、网络抖一下）就是 null，调用方当「动过」处理 */
    private suspend fun remoteVersion(client: WebDavClient): String? =
        try {
            client.version(BACKUP)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private fun validateLegacyBackup(remote: BackupPayload) {
        require(remote.books.all { book ->
            book.localFileUpdatedAt == 0L ||
                (book.localFileUpdatedAt in 1 until Long.MAX_VALUE &&
                    book.type in BookType.LOCAL_TXT..BookType.LOCAL_MOBI &&
                    LOCAL_FILE_HASH.matches(book.localFileHash.orEmpty()))
        }) { "本地书文件版本信息无效" }
        require(remote.sources.none { source ->
            source.id.startsWith(NATIVE_SOURCE_ID_PREFIX) ||
                runCatching {
                    (backupJson.parseToJsonElement(source.json) as? JsonObject)?.get("format") ==
                        JsonPrimitive("inkwell.book-source")
                }.getOrNull() == true
        } && remote.books.none { it.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true }) {
            "旧备份包含原生来源"
        }
    }

    private suspend fun buildLocalPayload(): BackupPayload {
        val allBooks = bookDao.getAll()
        val nativeBookIds = allBooks.asSequence().filter { it.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true }
            .map { it.id }.toHashSet()
        val readerSettings = readerPrefs.exportForBackup()
        return BackupPayload(
            deviceId = prefs.deviceId(),
            exportedAt = System.currentTimeMillis(),
            // 试读未上架不进备份：从没成为用户书架上的书，同步出去只会在别的设备
            // 冒出一本看不见的书，或在用户点「不加入」之后变成凭空墓碑。
            // 墓碑仍要带走（inShelf 可能是 false —— 删过又试读过），合并靠它表达「删过」。
            books = allBooks.filter {
                it.id !in nativeBookIds && it.type != BookType.LOCAL_SERIES && (it.inShelf || it.deleted || it.removedFromShelf)
            }.map { it.toBackupBook() },
            // 逐条取完整行：SELECT * 全表会把大 JSON 塞进 CursorWindow（~2MB）直接闪退。
            // 单行超大读不出来就跳过这一条（远端那份照旧留在合并结果里）；取消照常往外抛
            sources = sourceDao.getAllIdsIncludingDeleted().filterNot { it.startsWith(NATIVE_SOURCE_ID_PREFIX) }.mapNotNull { id ->
                try {
                    sourceDao.getById(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }.map { s ->
                BackupSource(
                    id = s.id, name = s.name, enabled = s.enabled,
                    json = if (s.deleted) "{}" else s.json,
                    updatedAt = s.updatedAt,
                    sortOrder = s.sortOrder,
                    groupName = s.groupName,
                    deleted = s.deleted,
                )
            },
            replaceRules = replaceRules.getAll().filterNot { it.bookId in nativeBookIds }.map { r ->
                BackupReplaceRule(
                    id = r.id, name = r.name, pattern = if (r.matchSimplified) "" else r.pattern, replacement = r.replacement,
                    isRegex = r.isRegex, scope = r.scope, bookId = r.bookId, enabled = r.enabled,
                    sortOrder = r.sortOrder, updatedAt = r.updatedAt, deleted = r.deleted,
                    simplifiedPattern = r.pattern.takeIf { r.matchSimplified },
                )
            },
            readerSettings = readerSettings.copy(bookLayouts = readerSettings.bookLayouts.filterKeys { it !in nativeBookIds }),
            appSettings = appPrefs.exportForBackup(),
            readingStats = readingStats.exportForBackup().filterNot { it.bookId in nativeBookIds },
        )
    }

    private suspend fun applyToLocal(merged: BackupMerger.MergeResult): Int {
        // 另一台设备换过源的书：sourceId / bookUrl 跟本地对不上。目录表不进备份，本地留着的
        // 还是**旧源**的章节 URL，拿去配新源的规则抓正文必失败 → 触发自动换源 → 又换到第三个源、
        // updatedAt 刷新 → 下次同步反过来盖掉对面 —— 两台设备来回乒乒。本地换源
        // （NetBookRepository.changeSource）是「清目录 + 清缓存 + 改书行」一起做的，远端来的
        // 换源也得走同一条路：目录清空后，阅读页「目录为空则先拉一次」自然接管。
        // 缓存是文件 IO，放事务外先做（按这一刻的行判断，尽力而为）；目录删除跟书行更新同一事务、按事务里的最新行判断。
        val resourced = merged.changedBooks.filter { b ->
            val existing = bookDao.getById(b.id) ?: return@filter false
            // 书源不会被采纳（本地在快照之后又读过/换过源，见 applySyncedBook）就谈不上换源
            applySyncedBook(existing, b).sourceChanged
        }.map { it.id }
        if (resourced.isNotEmpty()) {
            withContext(Dispatchers.IO) { resourced.forEach { cache.clear(it) } }
        }
        // 事务内记录要清理的最新路径，包含同步期间刚恢复的本地文件。
        val remotelyDeleted = mutableListOf<BookEntity>()

        // 几十条逐行写 + 三张表：中途被杀不留半套。远端设置的导入是 DataStore，在事务外。
        val appliedRows = db.withWriteTransaction {
            var n = applyBooks(merged, remotelyDeleted)
            n += applySources(merged)
            merged.changedReplaceRules.forEach { r ->
                // 快照后用户刚禁用、编辑或删除的规则不能被旧合并结果盖掉。
                applySyncedRule(replaceRules.getById(r.id), r)?.let {
                    replaceRules.upsertAll(listOf(it))
                    n++
                }
            }
            n
        }
        if (remotelyDeleted.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                // 和本地删书同一条路：路径限定在应用自己的目录里，同步来的行改不了删哪
                remotelyDeleted.forEach { bookRepo.deleteLocalFiles(it) }
            }
        }
        var appliedSettings = 0
        merged.readerSettings?.let { if (readerPrefs.importFromBackup(it)) appliedSettings++ }
        // 别的设备的阅读时长、本机清数据前记下的时长。不计入「合并了几项更新」：那是给人看书架变化的
        readingStats.applySynced(merged.changedReadingStats)
        merged.appSettings?.let { if (appPrefs.importFromBackup(it)) appliedSettings++ }
        return appliedRows + appliedSettings
    }

    /** @return 真正写了库的书目数。合并结果里「变了」的条目，到了事务里按最新行可能一条都不采纳 */
    private suspend fun applyBooks(
        merged: BackupMerger.MergeResult,
        remotelyDeleted: MutableList<BookEntity>,
    ): Int {
        var applied = 0
        merged.changedBooks.forEach { b ->
            val existing = bookDao.getById(b.id)
            if (existing != null) {
                // 拿事务里的最新行裁决：本地在拍快照之后又改过（时间戳已经比合并结果新），那一块就保留本地的
                // 占位也可能带有同步来的进度。只要没有本机正文、目录和书签，便可整体接收新版。
                val emptyPlaceholder = existing.localPath.isNullOrBlank() &&
                    b.hasDifferentLocalFile(existing.localFileHash, existing.localFileUpdatedAt) &&
                    bookDao.hasNoChaptersOrBookmarks(b.id)
                val synced = applySyncedBook(existing, b, emptyPlaceholder)
                if (synced.deletedRemotely) {
                    remotelyDeleted += existing
                    db.bookmarkDao().deleteByBook(b.id)
                }
                if (synced.sourceChanged || synced.deletedRemotely) chapterDao.deleteByBook(b.id)
                // 一个字段都没变就别写：整表 Flow 白重发一轮，还会把这条算进「合并了 N 项」
                if (synced.entity != existing) {
                    bookDao.update(synced.entity)
                    applied++
                }
            } else {
                // 远端新增：本地占位（本地书缺文件时详情页提示重新导入；网络书可直接读）
                bookDao.upsert(b.toSyncedBook())
                applied++
            }
        }
        return applied
    }

    private suspend fun applySources(merged: BackupMerger.MergeResult): Int {
        var applied = 0
        merged.changedSources.forEach { s ->
            // 与来源导入一致：远端若带了漫画/听书/视频源，别写进只跑小说引擎的本地库
            if (!isTextNovelSourceJson(s.json)) return@forEach
            // 本地测速和校验只适用于当前这份规则。规则相同的启停/分组改动保留它们。
            val existing = sourceDao.getById(s.id)
            // 同 applyBooks：本地在拍快照之后又改过（启停/分组/删除），保留本地的
            if (existing != null && s.updatedAt <= existing.updatedAt) return@forEach
            sourceDao.upsert(
                (existing?.takeIf { it.json == s.json }
                    ?: BookSourceEntity(id = s.id, name = s.name, json = s.json, updatedAt = s.updatedAt))
                    .copy(
                        name = s.name, enabled = s.enabled, sortOrder = s.sortOrder,
                        json = s.json, updatedAt = s.updatedAt, groupName = s.groupName,
                        deleted = s.deleted,
                    )
            )
            applied++
        }
        return applied
    }

    /** 备份里的书源 JSON 是否为小说源；解析失败按「不是小说」丢掉，避免脏数据进库 */
    private fun isTextNovelSourceJson(json: String): Boolean = runCatching {
        val root = backupJson.parseToJsonElement(json)
        val obj = root as? JsonObject ?: root.jsonObject
        BookSourceTypes.isTextNovel(BookSourceTypes.parse(obj))
    }.getOrDefault(false)
}

private fun BookSourceEntity.toBackupSource() = BackupSource(
    id = id, name = name, enabled = enabled, json = json, updatedAt = updatedAt,
    sortOrder = sortOrder, groupName = groupName, deleted = deleted,
)

internal fun BookEntity.toBackupBook() = BackupBook(
    id = id, type = type, title = title, author = author, intro = intro,
    coverUrl = coverPath?.takeIf { type == BookType.NET },
    localFileHash = localFileHash?.takeIf { type != BookType.NET },
    localFileUpdatedAt = if (type != BookType.NET) localFileUpdatedAt else 0,
    sourceId = sourceId, bookUrl = bookUrl, tocUrl = tocUrl, totalChapters = totalChapters,
    readChapterIndex = readChapterIndex, readCharOffset = readCharOffset, readAt = readAt,
    pendingChapterTitle = pendingChapterTitle.takeIf { type == BookType.NET },
    addedAt = addedAt, updatedAt = updatedAt, groupName = groupName, hidden = hidden,
    deleted = deleted, removedFromShelf = removedFromShelf,
    customAuthor = customAuthor, rating = rating.coerceIn(0, 10),
).clearDeletedProgress()

/**
 * 远端封面只对网络书采纳 —— 与导出侧 `buildLocalPayload` 的约定一致：本地书的封面是本机路径，
 * 导出时永远给 null。本地书却带着一个「封面」，只可能是被改过的备份；而本地书的 coverPath
 * 会被当成本机文件读、删，不能让备份往里填路径。
 */
private fun remoteCover(b: BackupBook): String? = b.coverUrl?.takeIf { b.type == BookType.NET }

/** 远端首次同步到本机的书行。墓碑也要落地，避免下次同步恢复已删除的书。 */
internal fun BackupBook.toSyncedBook() = BookEntity(
    id = id, type = type, title = title, author = author,
    intro = intro, coverPath = remoteCover(this),
    localFileHash = localFileHash?.takeIf { type != BookType.NET },
    localFileUpdatedAt = if (type != BookType.NET) localFileUpdatedAt else 0,
    sourceId = sourceId, bookUrl = bookUrl, tocUrl = tocUrl, totalChapters = totalChapters,
    readChapterIndex = readChapterIndex, readCharOffset = readCharOffset, readAt = readAt,
    pendingChapterTitle = pendingChapterTitle.takeIf { type == BookType.NET },
    addedAt = if (addedAt > 0) addedAt else System.currentTimeMillis(), updatedAt = updatedAt,
    groupName = groupName, hidden = hidden,
    deleted = deleted, inShelf = !deleted && !removedFromShelf, removedFromShelf = removedFromShelf,
    customAuthor = customAuthor.takeUnless { deleted },
    rating = if (deleted) 0 else rating.coerceIn(0, 10),
).clearDeletedProgress()

/** 同步来的一条书目落到本机已有书行上的结果 */
internal data class SyncedBook(
    val entity: BookEntity,
    /** 采纳了另一个源：本机目录与正文缓存都还是旧源的，要清掉，阅读页会按新源重新拉目录 */
    val sourceChanged: Boolean,
    /** 远端删掉了：本机目录跟着清，书文件/封面/缓存由调用方在事务外清 */
    val deletedRemotely: Boolean,
)

/**
 * 合并结果里的一条书目怎么落到本机**最新**的那一行上（调用方在写事务里重读后传进来）。
 *
 * 与 BackupMerger.mergeBook 一致，分别裁决元数据、文件版本与进度，保留拍快照之后的本机修改。
 * 本地书只有空占位能跟随远端换文件，有实体内容的书需留给用户确认替换并迁移书签。
 *
 * 抽成纯函数是为了能脱离 Room 单测。
 */
internal fun applySyncedBook(existing: BookEntity, b: BackupBook, emptyPlaceholder: Boolean = false): SyncedBook {
    // readAt is an epoch-millisecond LWW value. Long.MAX_VALUE has no
    // representable successor, so accepting it would make every later local
    // progress save fail. Reject malformed/imported input before the caller's
    // write transaction can persist a poisoned row.
    require(b.readAt in 0 until Long.MAX_VALUE) { "invalid reading progress timestamp" }
    // 本机这一行只是试读（预览直读落的库，不进备份），远端却是一本真正在架上的书：别的设备把它加上了书架，
    // 这台只是之后点开看了一眼。试读行的 updatedAt 是点开那一刻盖的，按 LWW 它永远比远端新 ——
    // 这本书在这台设备上就一直看不见，每次同步还都报「合并了 1 项远端更新」。
    // 试读不算用户对「在不在架」表过态，在架状态与元数据直接听远端的。
    val previewOnly = !existing.inShelf && !existing.deleted && !existing.removedFromShelf && !b.deleted
    val takeMeta = previewOnly || b.updatedAt > existing.updatedAt
    val sameSource = existing.sourceId == b.sourceId && existing.bookUrl == b.bookUrl
    // 彻底删除及再次加入时，文件身份和墓碑一同按 updatedAt 裁决。
    val file = when {
        existing.type !in BookType.LOCAL_TXT..BookType.LOCAL_MOBI ||
            b.type !in BookType.LOCAL_TXT..BookType.LOCAL_MOBI -> null
        existing.deleted || b.deleted -> if (takeMeta) b else existing.toBackupBook()
        !emptyPlaceholder && b.hasDifferentLocalFile(existing.localFileHash, existing.localFileUpdatedAt) ->
            existing.toBackupBook()
        else -> BackupMerger.mergeLocalFile(existing.toBackupBook(), b)
    }
    // 书源身份跟进度绑在一起裁：章号只在记下它的那个源的目录里有意义，不能拿 A 源的章号配 B 源的目录。
    // 两边源不同时 readAt 新的一边整体胜出，打平随元数据（理由见 BackupMerger.mergeBook）
    val takePosition = if (existing.deleted || b.deleted) {
        takeMeta
    } else if (file != null) {
        file.readAt != existing.readAt || file.readChapterIndex != existing.readChapterIndex ||
            file.readCharOffset != existing.readCharOffset
    } else if (sameSource) {
        b.readAt > existing.readAt
    } else {
        b.readAt > existing.readAt || (b.readAt == existing.readAt && takeMeta)
    }
    val sourceChanged = existing.type == BookType.NET && !sameSource && takePosition
    val deletedRemotely = b.deleted && !existing.deleted && b.updatedAt > existing.updatedAt
    // 同一个源时 tocUrl 照旧随元数据；不同源时整套地址都跟着进度那一边
    val identityFromRemote = if (sameSource) takeMeta else takePosition

    val meta = if (takeMeta) {
        existing.clearDeletedProgress().copy(
            updatedAt = b.updatedAt,
            groupName = b.groupName, hidden = b.hidden,
            deleted = b.deleted,
            // 备份里的都是真正上过架的书（或墓碑）。本地若还是试读行，
            // 被远端一份活书盖过来时必须上架，否则书架上永远看不见。
            inShelf = !b.deleted && !b.removedFromShelf,
            removedFromShelf = b.removedFromShelf,
            customAuthor = if (b.deleted) null else b.customAuthor,
            rating = if (b.deleted) 0 else b.rating.coerceIn(0, 10),
        )
    } else {
        existing
    }
    val content = file ?: b.takeIf { takeMeta }
    val progress = file ?: b.takeIf { takePosition }
    // 删除后原文件会在事务外清理。旧墓碑也可能留着路径，重新上架时不能当作本机仍有文件。
    val clearPaths = file != null && takeMeta && (existing.deleted || b.deleted)
    val entity = meta.copy(
        type = file?.type ?: meta.type,
        title = content?.title ?: meta.title,
        author = content?.author ?: meta.author,
        intro = if (content != null) content.intro else meta.intro,
        sourceId = if (identityFromRemote) b.sourceId else existing.sourceId,
        bookUrl = if (identityFromRemote) b.bookUrl else existing.bookUrl,
        tocUrl = if (identityFromRemote) b.tocUrl else existing.tocUrl,
        // 只补空，不覆盖：本地书这一列是有效的本机文件路径，
        // 而远端对本地书永远给 null —— 拿 null 盖上去等于把封面弄丢。
        localPath = existing.localPath.takeUnless { clearPaths },
        coverPath = existing.coverPath.takeUnless { clearPaths } ?: remoteCover(b),
        latestChapterTitle = existing.latestChapterTitle.takeUnless { clearPaths || emptyPlaceholder },
        customCoverPath = existing.customCoverPath.takeUnless { meta.deleted },
        customTitle = existing.customTitle.takeUnless { meta.deleted },
        localFileHash = when {
            file != null -> file.localFileHash
            existing.type == BookType.NET -> existing.localFileHash
            else -> existing.localFileHash ?: b.localFileHash
        },
        localFileUpdatedAt = when {
            file != null -> file.localFileUpdatedAt
            existing.type == BookType.NET -> existing.localFileUpdatedAt
            else -> maxOf(existing.localFileUpdatedAt, b.localFileUpdatedAt)
        },
        totalChapters = when {
            file != null -> file.totalChapters
            sameSource -> maxOf(existing.totalChapters, b.totalChapters)
            // 换了源就按新源的章节数来，旧源的更大值对新目录没有意义
            takePosition -> b.totalChapters
            // 反过来也一样：留在本机这个源上，就别拿另一个源的章数来比大小
            else -> existing.totalChapters
        },
        readChapterIndex = progress?.readChapterIndex ?: existing.readChapterIndex,
        readCharOffset = progress?.readCharOffset ?: existing.readCharOffset,
        readAt = progress?.readAt ?: existing.readAt,
        nativeChapterUrl = existing.nativeChapterUrl.takeUnless { takePosition },
        pendingChapterTitle = if (takePosition) b.pendingChapterTitle.takeIf { b.type == BookType.NET }
            else existing.pendingChapterTitle,
        nativeTextHash = existing.nativeTextHash.takeUnless { takePosition },
    ).clearDeletedProgress()
    return SyncedBook(entity, sourceChanged, deletedRemotely)
}

/** 写事务内重读后的规则裁决；null 表示最新本地行胜出、不必写库。 */
internal fun applySyncedRule(existing: ReplaceRuleEntity?, r: BackupReplaceRule): ReplaceRuleEntity? {
    val simplified = r.simplifiedPattern
    if (existing != null && existing.updatedAt >= r.updatedAt) {
        if (existing.updatedAt == r.updatedAt && existing.pattern.isEmpty() &&
            !existing.matchSimplified && !simplified.isNullOrEmpty()
        ) {
            return existing.copy(pattern = simplified, matchSimplified = true)
        }
        return null
    }
    return ReplaceRuleEntity(
        id = r.id, name = r.name, pattern = simplified ?: r.pattern, replacement = r.replacement,
        isRegex = r.isRegex, scope = r.scope, bookId = r.bookId, enabled = r.enabled,
        sortOrder = r.sortOrder, updatedAt = r.updatedAt, deleted = r.deleted,
        matchSimplified = simplified != null,
    )
}
