package com.radium.inkwell.core.webdav

import com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * WebDAV 备份载荷：书架元数据 + 阅读进度 + 书源 + 净化规则 + 应用/阅读设置。
 * 不含书籍文件与正文缓存 —— 本地书的文件不上传，换设备要重新导入。
 *
 * 老版本的备份文件没有后加的字段，反序列化时按默认值补上（ignoreUnknownKeys + 默认值），
 * 所以新旧版本可以共用同一个 backup.json.gz，不需要迁移。
 */
@Serializable
data class BackupPayload(
    val version: Int = 2,
    val deviceId: String,
    val exportedAt: Long,
    val books: List<BackupBook> = emptyList(),
    val sources: List<BackupSource> = emptyList(),
    val replaceRules: List<BackupReplaceRule> = emptyList(),
    /** 仅透传旧版的远端订阅。改写共享文件或合并多台旧设备的快照时，保留它们的规则和删除记录。 */
    val rssSources: List<BackupRssSource> = emptyList(),
    /** 阅读排版设置；整块 LWW */
    val readerSettings: BackupSettings? = null,
    /** 应用设置（主题、更新渠道…）；整块 LWW */
    val appSettings: BackupSettings? = null,
    /** 阅读时长，按「设备 + 日期 + 书」一行。合并规则见 [BackupReadingStat] */
    val readingStats: List<BackupReadingStat> = emptyList(),
)

/**
 * 某台设备某一天在某本书上读了多久（毫秒）。
 *
 * 时长是**累加量**，不能像别的字段那样 LWW：两台设备同一天各读了半小时，LWW 只会留下一边的半小时。
 * 所以按设备拆行 —— 每台设备只往自己那几行上加，从不碰别人的行；合并时同一行取较大值
 * （同一台设备上它只增不减，较大的就是较新的），总时长 = 各设备的行加起来。
 * 这是计数器的标准做法（G-Counter）：怎么合、合几次、谁先谁后，结果都一样。
 *
 * [day] 是记录那台设备本地时区的日期（epochDay）。书删了行也留着：读过的时间不会因为删书就没读过。
 */
@Serializable
data class BackupReadingStat(
    val deviceId: String,
    val day: Long,
    val bookId: String,
    val millis: Long,
) {
    val key: Triple<String, Long, String> get() = Triple(deviceId, day, bookId)
}

/**
 * 一组设置的快照。
 *
 * 用 Map<String,String> 而不是强类型：BackupPayload 在 core，而阅读设置的类型定义在 reader 模块，
 * core 不该反过来依赖它。键与取值语义由 app 层负责，读到不认识的键直接忽略 —— 老版本
 * 也就能安全地读新版本写的备份。
 *
 * 整块 LWW（而非逐字段）：设置项之间常有关联（比如自定义配色的几个色值），
 * 逐字段合并会拼出一套谁都没设过的配色。阅读设置与应用设置各有自己的时间戳，互不牵连。
 */
@Serializable
data class BackupSettings(
    val updatedAt: Long = 0,
    val values: Map<String, String> = emptyMap(),
    val bookLayouts: Map<String, BackupBookLayout> = emptyMap(),
)

@Serializable
data class BackupBookLayout(val updatedAt: Long, val value: String)

@Serializable
data class BackupRssSource(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val json: String,
    val sourceJson: String = "",
    val updatedAt: Long = 0,
    /** 软删除墓碑，语义见 [BackupBook.deleted] */
    val deleted: Boolean = false,
    /** null 表示旧备份没有提供；空字符串才是用户主动清空分组。 */
    val groupName: String? = null,
    val sortOrder: Int? = null,
    val icon: String? = null,
    val converterVersion: Int? = null,
)

/** 同一修订的默认值可能由旧客户端导入时补上，优先保留另一端已有的元数据。 */
private fun mergeBackupRssSource(local: BackupRssSource, remote: BackupRssSource): BackupRssSource {
    val (newer, older) = if (remote.updatedAt > local.updatedAt) remote to local else local to remote
    val sameRevision = newer.updatedAt == older.updatedAt &&
        newer.name == older.name && newer.enabled == older.enabled &&
        newer.json == older.json && newer.sourceJson == older.sourceJson && newer.deleted == older.deleted

    fun <T> mergeField(current: T?, fallback: T?, default: T): T? = when {
        current == null -> fallback
        sameRevision && current == default && fallback != null -> fallback
        else -> current
    }

    // 新版明确写下的清空操作（时间戳较新）仍由新版胜出。
    return newer.copy(
        groupName = mergeField(newer.groupName, older.groupName, ""),
        sortOrder = mergeField(newer.sortOrder, older.sortOrder, 0),
        icon = mergeField(newer.icon, older.icon, ""),
        converterVersion = mergeField(newer.converterVersion, older.converterVersion, 0),
    )
}

@Serializable
data class BackupReplaceRule(
    val id: String,
    val name: String,
    val pattern: String,
    val replacement: String = "",
    val isRegex: Boolean = true,
    val scope: String = "",
    /** 只对这一本书生效；空 = 通用规则 */
    val bookId: String = "",
    val enabled: Boolean = true,
    val sortOrder: Int = 0,
    val updatedAt: Long = 0,
    /** 软删除墓碑，语义见 [BackupBook.deleted] */
    val deleted: Boolean = false,
    /** 简体匹配规则的查询。旧客户端读到的 [pattern] 为空，规则会被跳过。 */
    val simplifiedPattern: String? = null,
)

@Serializable
@OptIn(ExperimentalSerializationApi::class)
data class BackupBook(
    val id: String,
    val type: Int,
    val title: String,
    val author: String = "",
    val intro: String? = null,
    /**
     * 封面地址，**只带网络书的**。本地书的封面存的是本机绝对路径，换台设备就是条死路径，
     * 而封面文件本身并不上传（见文件头「不含书籍文件」）。
     *
     * 从前整个封面信息都不进备份，于是同步过去的书架整片是灰色占位块 —— 网络书的封面
     * 明明是个跨设备就能用的 URL，却在导出这一步被丢掉了，联网也救不回来：库里没地址可请求。
     *
     * 老备份没有这个键 → 默认 null，读起来就是「这条没带封面」，不影响。
     */
    val coverUrl: String? = null,
    val localFileHash: String? = null,
    val sourceId: String? = null,
    val bookUrl: String? = null,
    val tocUrl: String? = null,
    val totalChapters: Int = 0,
    val readChapterIndex: Int = 0,
    val readCharOffset: Int = 0,
    val readAt: Long = 0,
    val addedAt: Long = 0,
    val updatedAt: Long = 0,
    /** 书架分组 */
    val groupName: String = "",
    /** 从书架隐藏（不是删除） */
    val hidden: Boolean = false,
    /**
     * 软删除墓碑。为真表示「这条被删了」，而不是「本地没有」。
     *
     * 没有它的话，删除在多设备间根本留不住：合并是「并集」，本地删掉的东西远端还在，
     * 下次同步就被当成「别的设备新加的」原样补回来。
     *
     * 是否删除按 updatedAt 裁决。墓碑不携带阅读位置，也不能把旧位置带给重新加入的书。
     *
     * 老备份没有这个键 → 默认 false，读起来还是活的，不影响。
     */
    val deleted: Boolean = false,
    /** 主动移出书架；保留阅读记录，不触发远端文件删除。 */
    val removedFromShelf: Boolean = false,
    /** 自定义显示作者；旧备份缺字段按 null 处理，不覆盖原始 author 查重键。 */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val customAuthor: String? = null,
    /** 个人评分（0 = 未评分，1..10 = 0.5..5.0 星）；旧备份缺字段按 0 处理。 */
    val rating: Int = 0,
    /** 迁入后尚未首刷目录。空串也需要补详情变量，旧备份缺字段按 null 处理。 */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val pendingChapterTitle: String? = null,
    /** 更换本地文件的时间。旧备份和从未替换过的书都按 0 处理。 */
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val localFileUpdatedAt: Long = 0,
) {
    /** 旧备份可能没有哈希，沿用原来的补全逻辑；已换过文件时，未知版本不能再直接套用进度。 */
    fun hasDifferentLocalFile(hash: String?, fileUpdatedAt: Long): Boolean =
        type in 0..2 && localFileHash != hash &&
            (localFileHash != null && hash != null || localFileUpdatedAt > 0 || fileUpdatedAt > 0)
}

/** 兼容仍在墓碑中保留位置的旧备份。 */
fun BackupBook.clearDeletedProgress(): BackupBook = if (!deleted) this else copy(
    readChapterIndex = 0, readCharOffset = 0, readAt = 0, pendingChapterTitle = null,
    customAuthor = null, rating = 0,
)

/** 旧版书源软删除墓碑无需携带完整规则正文；保留合法空对象兼容老版本小说源校验。 */
fun BackupSource.clearDeletedJson(): BackupSource =
    if (!deleted || json == "{}" || id.startsWith(NATIVE_SOURCE_ID_PREFIX)) this else copy(json = "{}")

@Serializable
data class BackupSource(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val json: String,
    val updatedAt: Long = 0,
    val sortOrder: Int = 0,
    /** 书源分组；老备份没有此键 → 默认空，不影响读取 */
    val groupName: String = "",
    /** 软删除墓碑，语义见 [BackupBook.deleted] */
    val deleted: Boolean = false,
)

/** 旧版 WebDAV 主备份和自备盘 legacy 快照共用的 gzip 压缩上限。 */
const val LEGACY_BACKUP_MAX_BYTES = 32 * 1024 * 1024
private const val LEGACY_BACKUP_DECODED_LIMIT = 64 * 1024 * 1024

object BackupCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun encode(payload: BackupPayload): ByteArray = withBackupEncodeMemoryGuard {
        encodeBackupGzip(
            rawLimit = LEGACY_BACKUP_DECODED_LIMIT,
            rawLimitMessage = "旧备份解压后超过 64 MiB",
            compressedLimit = LEGACY_BACKUP_MAX_BYTES,
            compressedLimitMessage = "旧备份超过 32 MiB",
        ) { output -> json.encodeToStream(BackupPayload.serializer(), payload, output) }
    }

    fun decode(bytes: ByteArray): BackupPayload {
        if (bytes.size > LEGACY_BACKUP_MAX_BYTES) throw BackupLimitExceededException("旧备份超过 32 MiB")
        return decode(bytes.inputStream())
    }

    /** Decodes a bounded compressed response without materializing its compressed bytes. */
    @OptIn(ExperimentalSerializationApi::class)
    internal fun decode(input: InputStream): BackupPayload = withBackupDecodeMemoryGuard {
        GZIPInputStream(input).use { gzip ->
            val raw = LimitedBackupInputStream(
                gzip, LEGACY_BACKUP_DECODED_LIMIT,
                "旧备份解压后超过 64 MiB",
                throwIllegalArgument = true,
            )
            json.decodeFromStream(BackupPayload.serializer(), raw).also {
                raw.drainBackupStream()
                require(it.version in 1..2) { "远端备份版本不受支持，请升级应用后再同步" }
            }
        }
    }
}

/**
 * 流式编码仍可能在对象图、GZIP 缓冲或最终压缩结果分配时触发 [OutOfMemoryError]。
 * 自动同步需要把它降级成可记录、可退避的同步失败。
 */
internal inline fun <T> withBackupEncodeMemoryGuard(block: () -> T): T = try {
    block()
} catch (e: OutOfMemoryError) {
    throw java.io.IOException("备份编码时内存不足，本次同步已跳过", e)
}

internal inline fun <T> withBackupDecodeMemoryGuard(block: () -> T): T = try {
    block()
} catch (e: OutOfMemoryError) {
    throw java.io.IOException("备份解码时内存不足，本次同步已跳过", e)
}

/**
 * 字段级 Last-Write-Wins 合并：
 * 同一本书进度取 readAt 较大者、元数据取 updatedAt 较大者；书源按 updatedAt。
 * 例外是书的**书源身份**：它跟进度绑成一体按 readAt 裁，章号不能脱离记下它的那个源（见 [mergeBook]）。
 *
 * **删除靠软删除墓碑表达**（`deleted = true` + 新的 updatedAt），而不是「从列表里消失」。
 * 从前是纯并集、不认墓碑，于是删除在多设备间根本留不住 —— 本地删掉的书源远端还在，
 * 下次同步就被当成「别的设备新加的」补回来，用户删一次它回来一次。
 *
 * 注意合并这里**没有为删除写任何特例**：删除就是一次普通的 updatedAt 更新，
 * 现有的 LWW 自然裁决。真正要小心的是「本地无 + 远端有」这一支 ——
 * 它仍然表示「远端新增」，因为本地压根没见过这条；已删除的东西在本地是**有行的**
 * （带 deleted 标记），不会走到那一支。
 */
object BackupMerger {

    data class MergeResult(
        val books: List<BackupBook>,
        val sources: List<BackupSource>,
        val replaceRules: List<BackupReplaceRule>,
        val rssSources: List<BackupRssSource>,
        /** 合并后与本地不同的条目（需要写回本地库） */
        val changedBooks: List<BackupBook>,
        val changedSources: List<BackupSource>,
        val changedReplaceRules: List<BackupReplaceRule>,
        /** 远端更新（需要写回本地）；null = 本地的更新或一样新 */
        val readerSettings: BackupSettings?,
        val appSettings: BackupSettings?,
        /** 合并后的全部阅读时长行，与其中比本地大（需要写回本地）的那些 */
        val readingStats: List<BackupReadingStat> = emptyList(),
        val changedReadingStats: List<BackupReadingStat> = emptyList(),
        /** 合并后要上传的设置（取较新的那份） */
        val mergedReaderSettings: BackupSettings?,
        val mergedAppSettings: BackupSettings?,
    )

    fun merge(local: BackupPayload, remote: BackupPayload): MergeResult = merge(local, remote, null)

    internal fun merge(local: BackupPayload, remote: BackupPayload, metrics: SyncMetrics?): MergeResult {
        val localBooks = local.books.associateBy { it.id }
        val remoteBooks = remote.books.associateBy { it.id }
        val mergedBooks = (localBooks.keys + remoteBooks.keys).map { id ->
            val l = localBooks[id]
            val r = remoteBooks[id]
            when {
                l == null -> r!!
                r == null -> l
                else -> mergeBook(l, r, metrics)
            }.clearDeletedProgress()
        }
        val changedBooks = mergedBooks.filter { it != localBooks[it.id] }

        val localSources = local.sources.associateBy { it.id }
        val remoteSources = remote.sources.associateBy { it.id }
        val mergedSources = (localSources.keys + remoteSources.keys).map { id ->
            val l = localSources[id]
            val r = remoteSources[id]
            when {
                l == null -> r!!
                r == null -> l
                else -> if (r.updatedAt > l.updatedAt) r else l
            }.clearDeletedJson()
        }
        val changedSources = mergedSources.filter { it != localSources[it.id] }

        val localRules = local.replaceRules.associateBy { it.id }
        val remoteRules = remote.replaceRules.associateBy { it.id }
        val mergedRules = (localRules.keys + remoteRules.keys).map { id ->
            val l = localRules[id] ?: return@map remoteRules.getValue(id)
            val r = remoteRules[id] ?: return@map l
            val (winner, other) = if (r.updatedAt > l.updatedAt) r to l else l to r
            // 任一端都可能只保存了旧版占位记录。启停、删除等字段仍以胜出记录为准。
            if (winner.pattern.isEmpty() && winner.simplifiedPattern == null && other.simplifiedPattern != null) {
                winner.copy(simplifiedPattern = other.simplifiedPattern)
            } else winner
        }
        val changedRules = mergedRules.filter { it != localRules[it.id] }

        val localRss = local.rssSources.associateBy { it.id }
        val remoteRss = remote.rssSources.associateBy { it.id }
        val mergedRss = (localRss.keys + remoteRss.keys).map { id ->
            val l = localRss[id]
            val r = remoteRss[id]
            when {
                l == null -> r!!
                r == null -> l
                else -> mergeBackupRssSource(l, r)
            }
        }

        val localStats = local.readingStats.associateBy { it.key }
        val mergedStats = mergeReadingStats(local.readingStats, remote.readingStats)
        val changedStats = mergedStats.filter { it != localStats[it.key] }

        val readerWinner = mergeReaderSettings(local.readerSettings, remote.readerSettings)
        val appWinner = newer(local.appSettings, remote.appSettings)

        return MergeResult(
            books = mergedBooks,
            sources = mergedSources,
            replaceRules = mergedRules,
            rssSources = mergedRss,
            changedBooks = changedBooks,
            changedSources = changedSources,
            changedReplaceRules = changedRules,
            // 只有远端确实更新时才回写本地；否则别拿一份等价的设置去覆盖用户当前的
            readerSettings = readerWinner?.takeIf { it != local.readerSettings },
            appSettings = remote.appSettings
                ?.takeIf { it === appWinner && it != local.appSettings },
            mergedReaderSettings = readerWinner,
            mergedAppSettings = appWinner,
            readingStats = mergedStats,
            changedReadingStats = changedStats,
        )
    }

    /** 同一行（设备 + 日期 + 书）取较大值；只有一边有的原样保留。理由见 [BackupReadingStat] */
    fun mergeReadingStats(
        local: List<BackupReadingStat>,
        remote: List<BackupReadingStat>,
    ): List<BackupReadingStat> {
        val merged = LinkedHashMap<Triple<String, Long, String>, BackupReadingStat>(local.size + remote.size)
        (local + remote).forEach { row ->
            val existing = merged[row.key]
            if (existing == null || row.millis > existing.millis) merged[row.key] = row
        }
        return merged.values.toList()
    }

    /** 整块 LWW；时间戳相同时本地优先（免得每次同步都来回覆盖） */
    private fun newer(local: BackupSettings?, remote: BackupSettings?): BackupSettings? = when {
        local == null -> remote
        remote == null -> local
        remote.updatedAt > local.updatedAt -> remote
        else -> local
    }

    private fun mergeReaderSettings(local: BackupSettings?, remote: BackupSettings?): BackupSettings? {
        if (local == null || remote == null) return local ?: remote
        val shared = checkNotNull(newer(local, remote))
        val bookLayouts = local.bookLayouts.toMutableMap()
        remote.bookLayouts.forEach { (bookId, incoming) ->
            val existing = bookLayouts[bookId]
            if (existing == null || incoming.updatedAt > existing.updatedAt) bookLayouts[bookId] = incoming
        }
        return shared.copy(bookLayouts = bookLayouts)
    }

    /**
     * 一本书两边都有时怎么合。元数据（书名/分组/隐藏/删除）按 updatedAt，进度按 readAt。
     *
     * **书源身份（sourceId/bookUrl/tocUrl/章数）跟着进度走，不跟着元数据走**：章号只在记下它的那个源的
     * 目录里有意义。从前书源随元数据按 updatedAt 裁、进度按 readAt 裁，两边换过源时就能拼出
     * 「新源 + 旧源的章号」—— A 换源（新源前面多 3 章公告，进度对齐成 103）后同步，B 拿到了新源，
     * 进度却因 readAt 打平留在自己的 100：落后 3 章，下次同步还把这个错位推回给 A。
     *
     * 两边源不同时，就把「书源 + 进度」当一个整体：readAt 新的一边整体胜出（换源本身会盖 readAt，
     * 见 NetBookRepository.changeSource），打平时随元数据的裁决。选这个而不是「一律取元数据那边的进度」：
     * 后者在另一台设备换源之后、同步之前还在旧源上往下读的情况下，会把这段新进度整个丢掉；
     * 而整体取 readAt 新的一边，最坏也只是换源被撤回、书停在旧源上 —— 章号和源始终对得上，
     * 旧源真读不了时自动换源会按章节标题再对齐一次。
     */
    private fun mergeBook(l: BackupBook, r: BackupBook, metrics: SyncMetrics?): BackupBook {
        val meta = if (r.updatedAt > l.updatedAt) r else l
        if (l.deleted || r.deleted) {
            metrics?.position(l, r, meta)
            return meta
        }
        mergeLocalFile(l, r)?.let { file ->
            metrics?.position(l, r, file, file = true)
            return meta.copy(
                type = file.type, title = file.title, author = file.author, intro = file.intro,
                localFileHash = file.localFileHash, localFileUpdatedAt = file.localFileUpdatedAt,
                totalChapters = file.totalChapters, readChapterIndex = file.readChapterIndex,
                readCharOffset = file.readCharOffset, readAt = file.readAt,
                pendingChapterTitle = file.pendingChapterTitle,
            )
        }
        // 封面不走 LWW，走「谁有算谁的」：它不是用户改得动的状态，null 只意味着
        // 「这台机器还没拿到」。按 LWW 裁的话，接收端只要读过一次书（updatedAt 一更新），
        // 本地那条空封面就会一直赢下去，封面永远补不回来。
        val coverUrl = meta.coverUrl ?: l.coverUrl ?: r.coverUrl
        val localFileHash = meta.localFileHash ?: l.localFileHash ?: r.localFileHash
        if (sameSource(l, r)) {
            val progress = if (r.readAt > l.readAt) r else l
            metrics?.position(l, r, progress)
            return meta.copy(
                readChapterIndex = progress.readChapterIndex,
                readCharOffset = progress.readCharOffset,
                readAt = progress.readAt,
                pendingChapterTitle = progress.pendingChapterTitle,
                coverUrl = coverUrl,
                localFileHash = localFileHash,
                localFileUpdatedAt = maxOf(l.localFileUpdatedAt, r.localFileUpdatedAt),
            )
        }
        val position = when {
            r.readAt > l.readAt -> r
            l.readAt > r.readAt -> l
            // 打平多半是老版本换源（那时不盖 readAt）：此时只有 updatedAt 记着「换过源」这件事
            else -> meta
        }
        metrics?.position(l, r, position)
        return meta.copy(
            sourceId = position.sourceId,
            bookUrl = position.bookUrl,
            tocUrl = position.tocUrl,
            // 章数是那个源的目录的章数；拿另一个源的去比大小没有意义
            totalChapters = position.totalChapters,
            readChapterIndex = position.readChapterIndex,
            readCharOffset = position.readCharOffset,
            readAt = position.readAt,
            pendingChapterTitle = position.pendingChapterTitle,
            coverUrl = coverUrl,
            localFileHash = localFileHash,
        )
    }

    /**
     * 只裁决本地文件、目录与阅读位置，分组等元数据仍按 updatedAt 单独合并。
     * 云端合并和落库前重读都走这里。null 表示沿用旧备份或网络书的普通合并规则。
     */
    fun mergeLocalFile(l: BackupBook, r: BackupBook): BackupBook? {
        if (l.deleted || r.deleted || l.type !in 0..2 || r.type !in 0..2) return null
        val different = l.hasDifferentLocalFile(r.localFileHash, r.localFileUpdatedAt)
        if (!different && l.localFileUpdatedAt == 0L && r.localFileUpdatedAt == 0L) return null

        // 同毫秒替换不同文件时按哈希固定裁决。旧客户端会丢弃版本时间，还可能把新版哈希
        // 和旧版进度拼到一起，因此只有一端带版本时间时，即使哈希相同也必须采用它的整套位置。
        val file = if (compareValuesBy(l, r, { it.localFileUpdatedAt }, { it.localFileHash }) < 0) r else l
        if (different || l.localFileUpdatedAt == 0L || r.localFileUpdatedAt == 0L) return file

        // 两端确实是相同新版，继续阅读优先。自动映射不刷新 readAt，打平时跟较新的映射走；
        // 两个时间戳都相同也要让不同设备得到相同位置。
        val order = compareValuesBy(
            l, r, { it.readAt }, { it.localFileUpdatedAt }, { it.readChapterIndex }, { it.readCharOffset },
        )
        val progress = if (order < 0) r else l
        return if (progress === file) file else file.copy(
            readChapterIndex = progress.readChapterIndex,
            readCharOffset = progress.readCharOffset,
            readAt = progress.readAt,
        )
    }

    /** 两份记录是不是同一个书源上的同一本书（本地书两边都是 null，也算同一个） */
    fun sameSource(a: BackupBook, b: BackupBook): Boolean =
        a.sourceId == b.sourceId && a.bookUrl == b.bookUrl
}
