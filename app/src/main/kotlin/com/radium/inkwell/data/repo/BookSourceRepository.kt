package com.radium.inkwell.data.repo

import androidx.room3.withWriteTransaction
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.BookSourceTypes
import com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX
import com.radium.inkwell.core.source.PortableSourceImport
import com.radium.inkwell.core.source.sourceOrigin
import com.radium.inkwell.data.db.InkwellDb
import com.radium.inkwell.data.db.dao.BookSourceDao
import com.radium.inkwell.data.db.dao.BookSourceHitDao
import com.radium.inkwell.data.db.entity.BookSourceEntity
import com.radium.inkwell.data.db.entity.BookSourceListItem
import com.radium.inkwell.data.db.entity.CheckStatus
import com.radium.inkwell.data.db.entity.EnabledSourceMeta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.DecodeSequenceMode
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.lang.ref.SoftReference
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

class BookSourceRepository(
    private val dao: BookSourceDao,
    private val hitDao: BookSourceHitDao,
    private val readHealth: SourceReadHealth? = null,
    private val db: InkwellDb? = null,
) {

    /**
     * 导入会在单独协程里执行。Room 的 WAL 允许读事务在写事务提交前看到旧快照，
     * 搜索若恰好在这个窗口读取，就会把刚导入的来源当成不存在，下一次搜索才恢复。
     * 读搜索来源时经过这道屏障，确保导入事务提交后再取快照。
     */
    private val importReadGate = Mutex()
    private val importsInFlight = MutableStateFlow(0)

    private suspend fun <T> withImportWrite(block: suspend () -> T): T {
        importsInFlight.update { it + 1 }
        try {
            return importReadGate.withLock { block() }
        } finally {
            // 等锁期间也可能被取消，计数必须与上面的登记一一对应。
            importsInFlight.update { it - 1 }
        }
    }

    private suspend fun awaitImportsIdle() {
        importsInFlight.first { it == 0 }
    }

    /**
     * 读快照时在拿锁前后都检查导入计数。这样即使搜索和导入在同一帧并发启动，
     * 先排到锁的搜索也会让出读取，等写事务提交后再拿新集合。
     */
    private suspend fun <T> withImportRead(block: suspend () -> T): T {
        while (true) {
            if (importsInFlight.value > 0) {
                awaitImportsIdle()
                continue
            }
            importReadGate.lock()
            try {
                if (importsInFlight.value == 0) {
                    return block()
                }
            } finally {
                importReadGate.unlock()
            }
            awaitImportsIdle()
        }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    companion object {
        /** 「新建书源」生成的书源统一放进这个分组，和导入的书源分开管理 */
        const val CREATED_GROUP = "自建"

        /** 同站已有书源时，新建的那个 id 后面加这个（见 [addCreated]） */
        private const val CREATED_SUFFIX = "#自建"
        private val NATIVE_READING_FIELDS = listOf("baseUrl", "headers", "userAgent", "legacyUserAgent", "detail", "toc", "content")
    }

    /** 列表用投影，不含规则 JSON —— 见 [BookSourceListItem] */
    val sources: Flow<List<BookSourceListItem>> = dao.observeAll()

    data class ImportReport(
        val added: Int,
        val updated: Int,
        /** 转换阶段无法转换的书源原因 */
        val skipped: List<String>,
        /** 入库阶段失败的书源原因（正常应为空） */
        val failed: List<String> = emptyList(),
        val converted: Int = 0,
    ) {
        val imported: Int get() = added + updated

        /** 说清楚新增/更新/跳过/失败各多少，避免"看起来没反应" */
        val summary: String
            get() = buildString {
                when {
                    added > 0 && updated > 0 -> append("新增 $added 个、更新 $updated 个来源")
                    added > 0 -> append("新增 $added 个来源")
                    updated > 0 -> append("更新 $updated 个已有来源")
                    else -> append("没有可用来源")
                }
                if (converted > 0) append("；${converted} 个已转为原生 V1")
                if (failed.isNotEmpty()) append("；${failed.size} 个入库失败")
                if (skipped.isNotEmpty()) {
                    append("；跳过 ${skipped.size} 个")
                    // 按原因归类展示 Top3，便于定位（原因取冒号后的说明部分）
                    val byReason = skipped
                        .groupingBy { it.substringAfter(": ", it).take(24) }
                        .eachCount()
                        .entries.sortedByDescending { it.value }
                    append("（")
                    append(byReason.take(3).joinToString("，") { "${it.key}×${it.value}" })
                    if (byReason.size > 3) append("…")
                    append("）")
                }
            }
    }

    class ImportPreview internal constructor(
        internal val rules: List<BookSourceRule>,
        internal val portable: Map<String, BookSourceRule>,
        val added: Int,
        val updated: Int,
        val skipped: List<String>,
    ) {
        val count get() = added + updated
    }

    /**
     * 解析整份 JSON、逐条 fromJson/toJson：书源合集动辄几 MB、几千条，在主线程上跑就是几秒冻屏
     * 乃至 ANR —— 调用方是 viewModelScope（Main.immediate），所以入口自己切到 Default。
     */
    suspend fun previewImport(text: String): ImportPreview = withContext(Dispatchers.Default) {
        val (rules, skipped, portable) = parseImport(text)
        val conflicts = mutableListOf<String>()
        val unique = rules.groupBy { it.id }.values.mapNotNull { candidates ->
            if (candidates.first().nativeRevision == null) return@mapNotNull candidates.last()
            val latest = candidates.maxOf { checkNotNull(it.nativeRevision) }
            val newest = candidates.filter { it.nativeRevision == latest }
            if (newest.map { json.parseToJsonElement(it.toJson()) }.distinct().size == 1) newest.first()
            else {
                conflicts += "${newest.first().name}: 同一修订包含不同规则"
                null
            }
        }
        val activeIds = dao.getAllIds().toHashSet()
        val selected = selectImports(unique, portable)
        val updates = selected.count { it.id in activeIds }
        val duplicates = (rules.size - unique.size - conflicts.size).coerceAtLeast(0)
        ImportPreview(
            rules = unique,
            portable = portable,
            added = selected.size - updates,
            updated = updates,
            skipped = skipped + conflicts + List(duplicates) { "重复来源地址" },
        )
    }

    /** group=null 沿用规则自带分组，空串表示不分组。提交时以库里的最新分组为准。 */
    suspend fun confirmImport(preview: ImportPreview, group: String?): ImportReport = withImportWrite {
        withContext(Dispatchers.Default) {
            val write: suspend () -> ImportReport = {
                val selected = selectImports(preview.rules, preview.portable)
                val originalIds = preview.rules.mapTo(hashSetOf()) { it.id }
                val converted = selected.mapNotNullTo(hashSetOf()) { it.id.takeUnless(originalIds::contains) }
                upsertRules(selected, preview.skipped, newGroup = group?.trim(), converted = converted)
            }
            db?.withWriteTransaction { write() } ?: write()
        }
    }

    /** 迁移只取书架中真正用到的文本来源，不接受夹带的原生规则，也不替换已有来源。 */
    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    internal suspend fun previewShelfSources(text: String, missing: Set<String>): Map<String, BookSourceRule> {
        if (missing.isEmpty()) return emptyMap()
        val wanted = linkedMapOf<String, JsonObject>()
        text.byteInputStream().use { input ->
            json.decodeToSequence<kotlinx.serialization.json.JsonElement>(input, DecodeSequenceMode.ARRAY_WRAPPED)
                .forEach { item ->
                    val obj = item as? JsonObject ?: return@forEach
                    val id = (obj["bookSourceUrl"] as? JsonPrimitive)?.content ?: return@forEach
                    if (id in missing && "format" !in obj) wanted[id] = obj
                }
        }
        val (rules, _, portable) = parseImport(JsonArray(wanted.values.toList()).toString())
        val selected = selectImports(rules, portable).associateBy { it.id }
        return rules.mapNotNull { rule ->
            val candidate = selected[rule.id] ?: portable[rule.id]?.let { selected[it.id] }
            candidate?.let { rule.id to it }
        }.toMap()
    }

    /** 调用者在同一写事务内复查缺失来源、写规则并绑定书籍。 */
    internal suspend fun addShelfSources(rules: List<BookSourceRule>): Int =
        if (rules.isEmpty()) 0 else upsertRules(rules).added

    private suspend fun selectImports(
        rules: List<BookSourceRule>,
        portable: Map<String, BookSourceRule>,
    ): List<BookSourceRule> {
        if (portable.isEmpty()) return rules
        val protectedIds = dao.getAllIdsIncludingDeleted().toHashSet()
        protectedIds.addAll(db?.bookDao()?.referencedSourceIds().orEmpty())
        val explicitIds = rules.mapTo(hashSetOf()) { it.id }
        return rules.mapNotNull { rule ->
            val candidate = portable[rule.id]
            when {
                candidate == null || rule.id in protectedIds -> rule
                candidate.id in explicitIds -> null
                else -> candidate
            }
        }
    }

    private fun parseImport(text: String): Triple<List<BookSourceRule>, List<String>, Map<String, BookSourceRule>> {
        val root = json.parseToJsonElement(text.trim())
        val objs = when (root) {
            is JsonArray -> root.toList()
            else -> listOf(root)
        }
        val rules = ArrayList<BookSourceRule>()
        val skipped = ArrayList<String>()
        val portable = mutableMapOf<String, BookSourceRule>()
        objs.forEach { el ->
            val obj = el as? JsonObject
            if (obj == null) {
                skipped += "条目不是 JSON 对象"
                return@forEach
            }
            val name = ((obj["name"] ?: obj["bookSourceName"]) as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
                ?: (obj["bookSourceUrl"] as? JsonPrimitive)?.content ?: "未命名"
            if ("format" in obj) {
                val parsed = runCatching { BookSourceRule.fromJson(obj.toString()) }
                parsed.onSuccess { rules += it }.onFailure { skipped += "$name: ${it.message?.take(140)}" }
                return@forEach
            }
            // 先看原始字段：解析失败时也不要把漫画/听书源误当成默认文本灌进去
            val rawType = BookSourceTypes.parse(obj)
            if (!BookSourceTypes.isTextNovel(rawType)) {
                skipped += "$name: ${BookSourceTypes.unsupportedReason(rawType)}"
                return@forEach
            }
            val rule = runCatching { BookSourceRule.fromJson(obj.toString()) }.getOrNull()
            if (rule == null || rule.bookSourceUrl.isBlank() || rule.id.startsWith(NATIVE_SOURCE_ID_PREFIX)) {
                skipped += "$name: 解析失败或缺少 bookSourceUrl"
                return@forEach
            }
            // 解析后再挡一层：防序列化路径与手抠 JSON 不一致
            if (!BookSourceTypes.isTextNovel(rule.bookSourceType)) {
                skipped += "$name: ${BookSourceTypes.unsupportedReason(rule.bookSourceType)}"
                return@forEach
            }
            rules += rule
            val candidate = PortableSourceImport.convert(obj, rule)
            if (candidate == null) portable.remove(rule.id) else portable[rule.id] = candidate
        }
        return Triple(rules, skipped, portable)
    }

    /**
     * 批量入库：逐条构造 entity（失败只跳过该条），将预览时已去重的规则或单个新建来源一起写入。
     * 单事务避免逐条写在真机上被中断只写进第一条的问题。
     */
    private suspend fun upsertRules(
        rules: List<BookSourceRule>,
        skipped: List<String> = emptyList(),
        newGroup: String? = null,
        converted: Set<String> = emptySet(),
    ): ImportReport {
        // 只按本次涉及的 id 逐条读旧行，禁止 getAll()+json 撑爆 CursorWindow
        val existingById = rules.mapNotNull { rule ->
            loadEntity(rule.id)?.let { rule.id to it }
        }.toMap()
        val now = System.currentTimeMillis()

        val toWrite = ArrayList<BookSourceEntity>(rules.size)
        val invalidateToc = mutableSetOf<String>()
        val ignored = skipped.toMutableList()
        val failed = ArrayList<String>()
        var added = 0
        var updated = 0
        rules.forEach { rule ->
            try {
                val existing = existingById[rule.id]
                val live = existing?.takeIf { !it.deleted }
                val ruleJson = rule.toJson()
                val incomingRevision = rule.nativeRevision
                val previousRevision = existing?.let { decode(it)?.nativeRevision }
                if (existing != null && incomingRevision != null && previousRevision != null) {
                    if (incomingRevision < previousRevision) {
                        ignored += "${rule.name}: 已有更新修订"
                        return@forEach
                    }
                    if (incomingRevision == previousRevision) {
                        val same = json.parseToJsonElement(ruleJson) == json.parseToJsonElement(existing.json)
                        if (!same || live != null) {
                            ignored += "${rule.name}: " + if (same) "同一修订已存在" else "同一修订包含不同规则"
                            return@forEach
                        }
                    }
                }
                val readingChanged = if (existing != null && incomingRevision != null && previousRevision != null &&
                    incomingRevision > previousRevision) {
                    val before = json.parseToJsonElement(existing.json) as JsonObject
                    val after = json.parseToJsonElement(ruleJson) as JsonObject
                    NATIVE_READING_FIELDS.any { before[it] != after[it] }
                } else false
                // 规则没变才留着旧的校验结论；规则一变，上一版的"可用"就不能给新规则背书了
                val keepCheck = existing?.takeIf { it.json == ruleJson }
                toWrite += BookSourceEntity(
                    id = rule.id,
                    name = rule.name,
                    // 重复导入保留用户的启用/禁用与排序。墓碑（已删除的行）不算：它是「加回来」，
                    // 照新书源处理 —— 删前是禁用的，新建 / 重导进来的照样禁用，搜索、换源里都找不到它
                    enabled = live?.enabled ?: rule.enabled,
                    sortOrder = live?.sortOrder ?: 0,
                    json = ruleJson,
                    // 同一份规则原样再导一遍不算修改：盖 now 的话，这一行会带着本机的旧启停/分组
                    // 在 WebDAV 合并里赢过别的设备刚做的修改（合并按 updatedAt 做 LWW）。
                    // 墓碑被重新导入则是「加回来」，必须盖新时间戳，否则删除会在同步里赢回去。
                    updatedAt = existing
                        ?.takeIf { !it.deleted && it.json == ruleJson && it.name == rule.name }
                        ?.updatedAt
                        ?: if (incomingRevision != null && existing != null) maxOf(now, existing.updatedAt + 1) else now,
                    groupName = live?.groupName ?: newGroup ?: rule.group,
                    checkStatus = keepCheck?.checkStatus ?: CheckStatus.UNCHECKED,
                    checkMessage = keepCheck?.checkMessage.orEmpty(),
                    respondTime = keepCheck?.respondTime ?: -1,
                    checkedAt = keepCheck?.checkedAt ?: 0,
                    // 搜索测速同理：规则一变，旧规则攒下的快慢与连续失败就不作数了
                    searchMs = keepCheck?.searchMs ?: -1,
                    searchFails = keepCheck?.searchFails ?: 0,
                    searchAt = keepCheck?.searchAt ?: 0,
                    searchRetryAt = keepCheck?.searchRetryAt ?: 0,
                )
                if (readingChanged) invalidateToc += rule.id
                if (live == null) added++ else updated++
            } catch (e: Exception) {
                failed += "${rule.name}: ${e.message?.take(60)}"
            }
        }
        if (toWrite.isNotEmpty()) {
            dao.upsertAll(toWrite)
            db?.bookDao()?.let { books ->
                invalidateToc.forEach { books.invalidateTocForSource(it) }
            }
        }
        return ImportReport(added, updated, ignored, failed, toWrite.count { it.id in converted })
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = dao.setEnabled(id, enabled, System.currentTimeMillis())

    /**
     * 「新建书源」生成的书源入库，返回实际入库的那一份（id 可能加了后缀）。
     *
     * id 就是站点地址，撞上已有书源时**不能**覆盖：用户导入的同站书源会被换成自动识别的规则，
     * 搜索规则一起没了。按 Legado「同站多源」的约定加 `#自建` 后缀 —— [BookSourceRule.baseUrl]
     * 会剥掉 `#` 之后的部分，请求地址不受影响。墓碑（已删除的旧行）不算占用，直接复用。
     */
    suspend fun addCreated(rule: BookSourceRule): BookSourceRule {
        if (rule.nativeRevision != null) {
            val report = upsertRules(listOf(rule))
            check(report.added == 1) { "原生来源保存失败" }
            return rule
        }
        val site = rule.bookSourceUrl.substringBefore('#')
        var candidate = rule
        var n = 1
        while (loadEntity(candidate.id)?.takeIf { !it.deleted } != null) {
            candidate = rule.copy(bookSourceUrl = site + CREATED_SUFFIX + (if (n == 1) "" else "$n"))
            n++
        }
        upsertRules(listOf(candidate))
        return candidate
    }

    /**
     * 与 [url] 同一主机的书源（未删除）。「新建书源」先看这个站是不是已经有源了：有就直接用它打开这本书，
     * 别再生成一份重复的。只认**同主机**：`www.` 与 `m.` 往往是两套页面，PC 站的规则套不上手机站。
     */
    suspend fun findByHost(url: String): List<BookSourceRule> = withContext(Dispatchers.Default) {
        val host = url.toHttpUrlOrNull()?.host ?: return@withContext emptyList()
        dao.getAllIds()
            .filter { id -> id.startsWith(NATIVE_SOURCE_ID_PREFIX) || id.substringBefore('#').toHttpUrlOrNull()?.host == host }
            .mapNotNull { getRule(it) }
            .filter { it.baseUrl.toHttpUrlOrNull()?.host == host }
    }

    suspend fun delete(id: String) {
        dao.softDeleteById(id, System.currentTimeMillis())
        forget(listOf(id))
        // 换源记忆里指向这个源的行成了孤儿
        hitDao.deleteBySource(id)
    }

    /** 批量删除/启停：书源动辄几百个，逐条走会很慢也很吵 */
    suspend fun deleteAll(ids: Collection<String>) {
        if (ids.isEmpty()) return
        dao.softDeleteByIds(ids.toList(), System.currentTimeMillis())
        hitDao.deleteBySources(ids.toList())
        forget(ids)
    }

    suspend fun setEnabledAll(ids: Collection<String>, enabled: Boolean) {
        if (ids.isNotEmpty()) dao.setEnabledForIds(ids.toList(), enabled, System.currentTimeMillis())
    }

    suspend fun getRule(id: String): BookSourceRule? = loadEntity(id)?.takeUnless { it.deleted }?.let { entity ->
        withContext(Dispatchers.Default) { decode(entity) }
    }

    internal val candidateSearch by lazy { SourceCandidateSearch(this, hitDao) }

    /** 候选里可能带请求头和站内书号，不能交给同 ID 的新规则。 */
    internal suspend fun candidateRule(id: String, revision: Long): BookSourceRule? =
        loadEntity(id)?.takeIf { it.enabled && !it.deleted && it.updatedAt == revision }?.let { entity ->
            withContext(Dispatchers.Default) { decode(entity) }
        }

    @Volatile private var bulkRulesRequested = false

    /** 这里只填充进程内缓存。规则升级及校验仍随每次实际解码执行。 */
    suspend fun prepareExistingNativeRules() = withContext(Dispatchers.Default) {
        if (bulkRulesRequested) return@withContext
        for ((index, source) in dao.getWarmupSources(WARMUP_LIMIT).withIndex()) {
            if (index > 0 && index % 8 == 0) delay(50)
            if (bulkRulesRequested) break
            ruleAt(source.id, source.updatedAt)
        }
    }

    /** 正在搜索或阅读的调用者持有自己的引用，不会被打断。 */
    internal fun trimRules() {
        decoded.clear()
        ruleInfo.clear()
    }

    /**
     * 现存来源的登录会话标识（规则里写了登录的才有）：SourceLoginSessions.prune 拿它认出没人用的会话。
     * 走 [getRule]，和引擎拿到的是同一份规则 —— 算出来的标识差一点，就会把正用着的登录态当垃圾删掉
     */
    suspend fun loginSessionIds(): Set<String> = withContext(Dispatchers.IO) {
        dao.getLoginCandidateIds().mapNotNullTo(HashSet()) { getRule(it)?.loginSessionId }
    }

    // ---- 规则解码缓存 ----

    /**
     * 解码好的规则，按 id 记，连同解码时那一行的 updatedAt。
     *
     * 搜索、发现页、预览、换源、自动换源一进来都要「全部启用源的规则」：从前每次都逐条读库、
     * 把几千份 JSON 从头解码一遍 —— 导入两千个源后点一下搜索，要等一两秒才开始转圈，连点两下就是两遍。
     * 规则只随 updatedAt 一起变（导入改了 json 就盖 now，WebDAV 只在远端更新时写入），所以 updatedAt
     * 对得上就能直接用；启停 / 排序 / 分组也会动 updatedAt，代价只是那一条重解一次。
     *
     * 值用 SoftReference 持有：几千份规则常驻是几十 MB，内存吃紧时让 GC 收走，下次再解。
     * BookSourceRule 是不可变的 data class，各调用方共用同一个实例没有问题。
     */
    private class Decoded(val updatedAt: Long, rule: BookSourceRule) {
        val ref = SoftReference(rule)
    }
    private val decoded = ConcurrentHashMap<String, Decoded>()

    // 这里只保留轻量的标签和筛选信息。规则被 GC 回收后，来源管理仍能复用结果。
    private val ruleInfo = ConcurrentHashMap<String, SourceRuleInfo>()

    internal enum class SearchKind { SEARCHABLE, EXPLORE_ONLY, URL_ONLY }

    internal data class SourceRuleInfo(
        val updatedAt: Long,
        val searchKind: SearchKind,
        val usesNativeRules: Boolean,
        val origin: String?,
    )

    private fun cached(id: String, updatedAt: Long): BookSourceRule? =
        decoded[id]?.takeIf { it.updatedAt == updatedAt }?.ref?.get()

    private fun decode(entity: BookSourceEntity) = decode(entity.id, entity.updatedAt, entity.json)

    private fun decode(id: String, updatedAt: Long, json: String): BookSourceRule? {
        cached(id, updatedAt)?.let { return it }
        val rule = runCatching { BookSourceRule.fromJson(json) }.getOrNull() ?: return null
        rule.prepareNativeRules()
        decoded[id] = Decoded(updatedAt, rule)
        return rule
    }

    /** 按元数据里的 updatedAt 取规则：命中缓存就不读库；没命中（或行在这期间又变了）按条取最新行 */
    private suspend fun ruleAt(id: String, updatedAt: Long): BookSourceRule? {
        cached(id, updatedAt)?.let { return it }
        return loadEntity(id)?.let { decode(it) }
    }

    /**
     * 按 [items] 的顺序逐个求值，分几路并行。冷启动后的第一次没有缓存可用，几千份 JSON 串行解码要一两秒；
     * 解码吃 CPU，分到几个核上并行。结果顺序与输入一致（调用方靠它保持书源的手动顺序）。
     */
    private suspend fun <T, R> inLanes(items: List<T>, f: suspend (T) -> R): List<R> = coroutineScope {
        if (items.isEmpty()) return@coroutineScope emptyList()
        bulkRulesRequested = true
        val lanes = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val size = (items.size + lanes - 1) / lanes
        items.chunked(size).map { part -> async { part.map { f(it) } } }.awaitAll().flatten()
    }

    private fun forget(ids: Collection<String>) {
        for (id in ids) {
            decoded.remove(id)
            ruleInfo.remove(id)
        }
    }

    /**
     * 来源管理一次读取搜索能力与实际使用的规则。只有新来源或 updatedAt 变化的记录需要重新取规则。
     */
    internal suspend fun ruleInfoFor(items: List<Pair<String, Long>>): Map<String, SourceRuleInfo> =
        withContext(Dispatchers.Default) {
            val result = inLanes(items) { (id, updatedAt) ->
                val info = ruleInfo[id]?.takeIf { it.updatedAt == updatedAt }
                    ?: ruleAt(id, updatedAt)?.let { rule ->
                        val searchKind = when {
                            rule.search != null -> SearchKind.SEARCHABLE
                            rule.explore.isNotEmpty() -> SearchKind.EXPLORE_ONLY
                            else -> SearchKind.URL_ONLY
                        }
                        // 列表只需要站点。不要把登录凭据、路径或查询参数带到列表和搜索索引里。
                        val origin = rule.baseUrl.toHttpUrlOrNull()?.sourceOrigin()?.toString()?.removeSuffix("/")
                        SourceRuleInfo(updatedAt, searchKind, rule.usesNativeRules, origin).also { ruleInfo[id] = it }
                    }
                info?.let { id to it }
            }.filterNotNull().toMap()
            // 同站来源保留自建序号，其余按同站 ID 顺序编号，列表重新排序时标记不变。
            val sameSite = result.keys.groupBy { result.getValue(it).origin }
                .filter { (origin, ids) -> origin != null && ids.size > 1 }
            if (sameSite.isEmpty()) return@withContext result
            val distinct = result.toMutableMap()
            for ((origin, ids) in sameSite) {
                ids.sorted().forEachIndexed { index, id ->
                    val number = id.substringAfter(CREATED_SUFFIX, "")
                    val label = if (CREATED_SUFFIX in id && number.all(Char::isDigit)) "自建$number" else "来源 ${index + 1}"
                    distinct[id] = result.getValue(id).copy(origin = "$origin · $label")
                }
            }
            distinct
        }

    suspend fun getEntity(id: String): BookSourceEntity? = loadEntity(id)

    /** 仅批量取未命中的小规则，查询结果按原元数据顺序还原，避免每个来源都往返一次 Room。 */
    private suspend fun <R : Any> mapEnabled(
        sources: List<EnabledSourceMeta>,
        transform: (EnabledSourceMeta, BookSourceRule) -> R,
    ): List<R> = inLanes(sources.chunked(16)) { batch ->
        val missing = batch.mapNotNull { if (cached(it.id, it.updatedAt) == null) it.id else null }
        val rows = if (missing.size <= 1) emptyMap() else try {
            dao.getSmallRules(missing).associateBy { it.id }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IllegalStateException) {
            // 单次查询失败时逐条降级，保留其余能读的来源。
            emptyMap()
        }
        batch.mapNotNull { meta ->
            val row = rows[meta.id]
            val rule = if (row == null) ruleAt(meta.id, meta.updatedAt) else decode(row.id, row.updatedAt, row.json)
            rule?.let { transform(meta, it) }
        }
    }.flatten()

    suspend fun getEnabledRules(): List<BookSourceRule> = withImportRead {
        withContext(Dispatchers.Default) {
            mapEnabled(dao.getEnabledMeta()) { _, rule -> rule }
        }
    }

    /** 恢复换源结果只核对轻量元数据，命中缓存的来源不必再加载整份规则。 */
    internal suspend fun enabledRevisions(): Map<String, Long> = withImportRead {
        withContext(Dispatchers.Default) { dao.getEnabledMeta().associate { it.id to it.updatedAt } }
    }

    suspend fun singleEnabledForSearchWarmup(): BookSourceRule? = withImportRead {
        withContext(Dispatchers.Default) {
            dao.getEnabledMeta().singleOrNull()?.takeIf { it.searchRetryAt <= System.currentTimeMillis() }
                ?.let { ruleAt(it.id, it.updatedAt) }
        }
    }

    /**
     * 启用的书源，**连校验结果一起带出来**。
     *
     * [getEnabledRules] 只给 rule，把 entity 上的 checkStatus/respondTime/sortOrder 全丢了 ——
     * 自动换源要靠这些决定先试谁（校验通过的、响应快的优先占住并发名额）。
     */
    suspend fun getEnabledForSwitch(ids: Set<String>? = null): List<EnabledSource> = withImportRead {
        withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis()
            val health = readHealth?.snapshot(now).orEmpty()
            // 校验结果与测速每次现查（元数据投影），只有规则正文走解码缓存：它们改了不动 updatedAt
            val enabled = dao.getEnabledMeta()
            mapEnabled(if (ids == null) enabled else enabled.filter { it.id in ids }) { meta, rule ->
                EnabledSource(
                    rule = rule,
                    checkStatus = meta.checkStatus,
                    respondTime = meta.respondTime,
                    sortOrder = meta.sortOrder,
                    searchMs = meta.searchMs,
                    searchFails = meta.searchFails,
                    searchAt = meta.searchAt,
                    searchRetryAt = meta.searchRetryAt,
                    revision = meta.updatedAt,
                    readHealthScore = readingHealthScore(rule, health[rule.id].orEmpty(), now),
                    checkedAt = meta.checkedAt,
                )
            }
        }
    }

    data class EnabledSource(
        val rule: BookSourceRule,
        val checkStatus: Int,
        val respondTime: Long,
        val sortOrder: Int,
        /** 搜索测速，见 [BookSourceEntity.searchMs] / [BookSourceEntity.searchFails] */
        val searchMs: Long = -1,
        val searchFails: Int = 0,
        val searchAt: Long = 0,
        val searchRetryAt: Long = 0,
        val revision: Long = 0,
        val readHealthScore: Int = 0,
        val checkedAt: Long = 0,
    )

    /**
     * 写回一轮搜索测到的速度。逐条 UPDATE、不包事务：调用方只交「变化够大」的那些（见 SearchScheduling），
     * 一轮下来通常就几十条；而这个仓库不持有数据库句柄，单测靠假 DAO 跑，为它再引一个事务依赖不值。
     */
    suspend fun saveSearchStats(stats: Collection<EnabledSource>) {
        for (s in stats) dao.saveSearchStats(s.rule.id, s.searchMs, s.searchFails, s.searchAt, s.searchRetryAt, s.revision)
    }

    fun parseRule(text: String): Result<BookSourceRule> =
        runCatching { BookSourceRule.fromJson(text.trim()) }

    fun encodeRule(rule: BookSourceRule): String =
        if (rule.nativeRevision != null) {
            json.encodeToString(JsonObject.serializer(), nativeDefinition(rule))
        } else json.encodeToString(BookSourceRule.serializer(), rule)

    internal fun prepareNativeRepair(original: BookSourceRule, draftText: String): BookSourceRule {
        val revision = requireNotNull(original.nativeRevision)
        require(revision < Long.MAX_VALUE) { "来源修订号已达上限" }
        val draft = json.parseToJsonElement(draftText) as? JsonObject ?: error("规则须为一个 JSON 对象")
        val previous = nativeDefinition(original)
        require(draft["id"] == previous["id"]) { "请保留当前来源的 ID" }
        require(draft - "revision" != previous - "revision") { "规则还没有修改" }
        return parseRule(JsonObject(draft + ("revision" to JsonPrimitive(revision + 1))).toString())
            .getOrThrow().also { require(it.nativeRevision == revision + 1 && it.id == original.id) { "需要原生 V1 规则" } }
    }

    internal suspend fun saveNativeRepair(original: BookSourceRule, verified: BookSourceRule) =
        withContext(Dispatchers.Default) {
            val revision = requireNotNull(original.nativeRevision)
            require(verified.id == original.id && verified.nativeRevision == revision + 1)
            val before = nativeDefinition(original)
            val write: suspend () -> Unit = {
                val current = dao.getById(original.id)
                check(current != null && !current.deleted && json.parseToJsonElement(current.json) == before) {
                    "来源已更新或删除，请重新打开详情后再试"
                }
                val report = upsertRules(listOf(verified))
                check(report.updated == 1) { "保存修订失败" }
            }
            db?.withWriteTransaction { write() } ?: write()
        }

    private fun nativeDefinition(rule: BookSourceRule): JsonObject =
        json.decodeFromString(JsonObject.serializer(), rule.toJson())

    // ---- 校验结果 / 排序 / 分组 ----

    suspend fun saveCheck(id: String, ok: Boolean, message: String, respondMs: Long) {
        dao.saveCheck(
            id = id,
            status = if (ok) CheckStatus.OK else CheckStatus.FAILED,
            message = message,
            respondTime = if (ok) respondMs else -1,
            checkedAt = System.currentTimeMillis(),
        )
    }

    /** 置顶 / 置底：整批一个事务，见 [com.radium.inkwell.data.db.dao.BookSourceDao.moveToTop] */
    suspend fun moveToTop(ids: Collection<String>) {
        if (ids.isNotEmpty()) dao.moveToTop(ids.toList(), System.currentTimeMillis())
    }

    suspend fun moveToBottom(ids: Collection<String>) {
        if (ids.isNotEmpty()) dao.moveToBottom(ids.toList(), System.currentTimeMillis())
    }

    suspend fun setGroup(ids: Collection<String>, group: String) {
        dao.setGroupForIds(ids.toList(), group.trim(), System.currentTimeMillis())
    }

    /** 导出为 Legado 原生格式（库里存的就是原生 JSON） */
    /**
     * 自己切 IO：调用方在 viewModelScope（主线程）上。几千个源逐条读库、拼成几十 MB 的串，
     * 从前每读一条就回一次主线程，最后在主线程上 joinToString —— 全选导出会掉帧甚至 ANR。
     */
    suspend fun exportJson(ids: Collection<String>): String = withContext(Dispatchers.IO) {
        val idSet = ids.toSet()
        val items = idSet.mapNotNull { id -> loadEntity(id)?.json }
        items.joinToString(",\n", prefix = "[\n", postfix = "\n]")
    }

    private suspend fun loadEntity(id: String): BookSourceEntity? =
        try {
            dao.getById(id)
        } catch (e: CancellationException) {
            // CancellationException 本身就是 IllegalStateException 的子类：不先挑出来，取消也被下面吞成「读不出这一行」
            throw e
        } catch (_: IllegalStateException) {
            null
        }
}

private const val WARMUP_LIMIT = 32
