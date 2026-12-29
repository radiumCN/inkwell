package com.radium.inkwell.data.repo

import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.ContentRuleSet
import com.radium.inkwell.core.source.TocRuleSet
import com.radium.inkwell.data.db.dao.BookSourceDao
import com.radium.inkwell.data.db.dao.WarmupSource
import com.radium.inkwell.data.db.dao.SourcePayload
import com.radium.inkwell.data.db.dao.BookSourceHitDao
import com.radium.inkwell.data.db.entity.BookSourceEntity
import com.radium.inkwell.data.db.entity.BookSourceHitEntity
import com.radium.inkwell.data.db.entity.BookSourceListItem
import com.radium.inkwell.data.db.entity.CheckStatus
import com.radium.inkwell.data.db.entity.EnabledSourceMeta
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class BookSourceImportTest {

    @Test
    fun `shelf preview selects only requested text rules without saving anything`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        val text = """[
            {"bookSourceUrl":"https://wanted.invalid","bookSourceName":"甲","bookSourceType":0},
            {"bookSourceUrl":"https://other.invalid","bookSourceName":"乙","bookSourceType":0},
            {"bookSourceUrl":"https://audio.invalid","bookSourceName":"丙","bookSourceType":1}
        ]"""
        val result = repo.previewShelfSources(text, setOf("https://wanted.invalid", "https://audio.invalid"))
        assertEquals(setOf("https://wanted.invalid"), result.keys)
        assertTrue(dao.store.isEmpty())
        assertEquals(1, repo.addShelfSources(result.values.toList()))
        assertEquals("甲", dao.store.values.single().name)
    }

    @Test
    fun `native imports keep raw format and reject conflicting revisions`() = runTest {
        fun source(revision: Int, name: String) = """
            {"format":"inkwell.book-source","schemaVersion":1,"id":"tests.source","revision":$revision,
            "name":"$name","baseUrl":"https://example.test/",
            "toc":{"list":{"css":"li"},"fields":{"title":{"css":"a"},"url":{"css":"a","attr":"href"}}},
            "content":{"body":{"css":"main","read":"html"}}}
        """.trimIndent()
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        val first = repo.confirmImport(repo.previewImport(source(1, "初版")), null)
        assertEquals(1, first.added)
        val id = dao.store.keys.single()
        val original = dao.store.getValue(id)
        assertTrue("inkwell.book-source" in original.json)
        assertEquals(1L, repo.getRule(id)?.nativeRevision)

        val conflicting = repo.confirmImport(repo.previewImport(source(1, "冲突")), null)
        assertEquals(0, conflicting.imported)
        assertEquals(original, dao.store.getValue(id))
        val latest = repo.confirmImport(repo.previewImport(source(2, "更新")), null)
        assertEquals(1, latest.updated)
        assertEquals(2L, repo.getRule(id)?.nativeRevision)
        assertEquals(0, repo.confirmImport(repo.previewImport(source(1, "初版")), null).imported)
        assertTrue("inkwell.book-source" in repo.exportJson(listOf(id)))
    }

    @Test
    fun `native repair advances revision on the same source and keeps current user settings`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(nativeSource())
        val id = dao.store.keys.single()
        val original = checkNotNull(repo.getRule(id))
        val draft = repo.prepareNativeRepair(original, nativeSource(revision = 99, selector = "article"))
        assertEquals(2L, draft.nativeRevision)
        assertEquals(id, draft.id)
        assertEquals(1L, repo.getRule(id)?.nativeRevision)

        // 试读期间调整的用户设置应保留，旧规则的校验和测速则失效。
        val current = dao.store.getValue(id).copy(
            enabled = false, groupName = "收藏", sortOrder = 12, checkStatus = CheckStatus.OK, searchMs = 42,
        )
        dao.store[id] = current
        repo.saveNativeRepair(original, draft)
        assertEquals(listOf(id), dao.store.keys.toList())
        assertEquals(2L, repo.getRule(id)?.nativeRevision)
        val saved = dao.store.getValue(id)
        assertEquals(current.copy(
            json = draft.toJson(), updatedAt = saved.updatedAt, checkStatus = CheckStatus.UNCHECKED, searchMs = -1,
        ), saved)
        assertTrue(saved.updatedAt > current.updatedAt)
    }

    @Test
    fun `native repair rejects no-op and identity change and loses to a concurrent import`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(nativeSource())
        val id = dao.store.keys.single()
        val original = checkNotNull(repo.getRule(id))
        assertFailsWith<IllegalArgumentException> { repo.prepareNativeRepair(original, nativeSource(revision = 90)) }
        assertFailsWith<IllegalArgumentException> { repo.prepareNativeRepair(original, nativeSource(id = "other")) }
        val verified = repo.prepareNativeRepair(original, nativeSource(selector = "article"))

        repo.importSources(nativeSource(revision = 2, selector = "section"))
        val imported = dao.store.getValue(id)
        assertFailsWith<IllegalStateException> { repo.saveNativeRepair(original, verified) }
        assertEquals(imported, dao.store.getValue(id))
    }

    private fun nativeSource(revision: Int = 1, id: String = "tests.repair", selector: String = "main") = """
        {"format":"inkwell.book-source","schemaVersion":1,"id":"$id","revision":$revision,
        "name":"试读来源","baseUrl":"https://example.test/",
        "toc":{"list":{"css":"li"},"fields":{"title":{"css":"a"},"url":{"css":"a","attr":"href"}}},
        "content":{"body":{"css":"$selector","read":"html"}}}
    """.trimIndent()

    @Test
    fun `new portable imports use V1 while existing Legado sources keep their ID`() = checkPortableImport("portable-import")

    @Test
    fun `sources with portable forms preserve an existing Legado ID`() = checkPortableImport("portable-popular")

    @Test
    fun `sources with option pagination preserve an existing Legado ID`() = checkPortableImport("portable-options")

    @Test
    fun `sources with complete HTML extraction preserve an existing Legado ID`() = checkPortableImport("portable-html-all")

    @Test
    fun `sources with portable rewrites preserve an existing Legado ID`() = checkPortableImport("portable-rewrites")

    private fun checkPortableImport(fixture: String) = runTest {
        val sample = Json.parseToJsonElement(File("../docs/book-source-v1/fixtures/$fixture.json").readText()).jsonObject
        val input = sample.getValue("source").jsonObject
        val legacy = BookSourceRule.fromJson(input.toString())
        val legacyId = legacy.id
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        val preview = repo.previewImport(input.toString())
        assertEquals(1, preview.added)
        val result = repo.confirmImport(preview, null)
        assertEquals(1, result.converted)
        val nativeId = dao.store.keys.single()
        assertEquals(sample.getValue("expected"), Json.parseToJsonElement(dao.store.getValue(nativeId).json))
        assertEquals(legacy.enabled, dao.store.getValue(nativeId).enabled)
        assertEquals(legacy.group, dao.store.getValue(nativeId).groupName)
        assertEquals(0, repo.importSources(input.toString()).imported)

        val legacyDao = FakeDao()
        val legacyRepo = BookSourceRepository(legacyDao, FakeHitDao())
        val fallback = JsonObject(input + ("loginUrl" to JsonPrimitive("https://example.test/login")))
        // Preview may be stale by the time the user confirms.
        val stalePreview = legacyRepo.previewImport(input.toString())
        assertEquals(0, legacyRepo.importSources(fallback.toString()).converted)
        assertEquals(0, legacyRepo.confirmImport(stalePreview, null).converted)
        assertEquals(listOf(legacyId), legacyDao.store.keys.toList())
        assertEquals(null, legacyRepo.getRule(legacyId)?.nativeRevision)
    }

    @Test
    fun `warmup bounds reads and yields to the complete foreground search`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repeat(2000) { index ->
            val rule = BookSourceRule("https://example.invalid/$index")
            dao.store[rule.id] = BookSourceEntity(
                id = rule.id, name = "$index", json = rule.toJson(), updatedAt = 1,
                enabled = index < 200, searchAt = index.toLong(),
            )
        }
        repo.prepareExistingNativeRules()
        assertEquals(32, dao.getByIdCalls)
        repo.prepareExistingNativeRules()
        assertEquals(32, dao.getByIdCalls)
        assertEquals(200, repo.getEnabledRules().size)
        repo.trimRules()
        val reads = dao.getByIdCalls
        repo.prepareExistingNativeRules()
        assertEquals(reads, dao.getByIdCalls)
        val batches = dao.batchCalls
        assertEquals(200, repo.getEnabledRules().size)
        assertEquals(reads, dao.getByIdCalls)
        assertEquals(batches + 13, dao.batchCalls)
    }

    @Test
    fun `batch order and single large rule fallback survive a failed query`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repeat(4) { i ->
            val rule = BookSourceRule("https://example.invalid/$i", bookSourceComment = if (i == 1) "长".repeat(12000) else "")
            dao.store[rule.id] = BookSourceEntity(rule.id, name = "$i", json = rule.toJson(), updatedAt = 1L)
        }
        assertEquals(dao.store.keys.toList(), repo.getEnabledRules().map { it.id })
        assertEquals(1, dao.getByIdCalls)
        assertEquals(1, dao.batchCalls)
        repo.trimRules()
        dao.failBatch = true
        assertEquals(dao.store.keys.toList(), repo.getEnabledForSwitch().map { it.rule.id })
        assertEquals(5, dao.getByIdCalls)
    }

    @Test
    fun sameSiteLabelsHideCredentialsAndKeepCreatedSourcesDistinct() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        val rules = listOf(
            BookSourceRule("https://user:secret@example.invalid:8443/a?key=hidden"),
            BookSourceRule("https://example.invalid:8443/b#自建2"),
        )
        for (rule in rules) {
            dao.store[rule.id] = BookSourceEntity(id = rule.id, name = "同站", json = rule.toJson(), updatedAt = 42)
        }
        val keys = rules.map { it.id to 42L }
        val info = repo.ruleInfoFor(keys)
        assertEquals(2, info.size)
        assertEquals("https://example.invalid:8443 · 自建2", info.getValue(rules.last().id).origin)
        assertTrue(info.getValue(rules.first().id).origin!!.matches(Regex("https://example[.]invalid:8443 · 来源 [12]")))
        assertEquals(info, repo.ruleInfoFor(keys.reversed()))
        assertEquals("https://example.invalid:8443", repo.ruleInfoFor(keys.take(1)).getValue(rules.first().id).origin)
    }

    @Test
    fun `startup preparation warms current rows without writing source data`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        val rule = BookSourceRule(
            "https://example.invalid#existing",
            ruleToc = TocRuleSet("a.chapter", "text", "href"),
            ruleContent = ContentRuleSet("main@html"),
        )
        val existing = BookSourceEntity(
            id = rule.id, name = "测试书源", json = rule.toJson(), updatedAt = 42, groupName = "我的分组",
        )
        val deleted = existing.copy(id = "https://example.invalid#deleted", deleted = true)
        dao.store[existing.id] = existing
        dao.store[deleted.id] = deleted

        repo.prepareExistingNativeRules()
        val cached = repo.getEnabledRules().single()
        assertEquals(rule.id, cached.id)
        val initialInfo = repo.ruleInfoFor(listOf(existing.id to existing.updatedAt)).getValue(existing.id)
        assertEquals(true, initialInfo.usesNativeRules)
        assertEquals("https://example.invalid", initialInfo.origin)
        assertEquals(1, dao.getByIdCalls)
        assertEquals(mapOf(existing.id to existing, deleted.id to deleted), dao.store)
        assertEquals(0, dao.upsertAllCalls + dao.singleUpsertCalls)

        val updatedRule = rule.copy(ruleContent = ContentRuleSet("@js:result"))
        dao.store[existing.id] = existing.copy(json = updatedRule.toJson(), updatedAt = 43)
        assertEquals(updatedRule, repo.getEnabledRules().single())
        val updatedInfo = repo.ruleInfoFor(listOf(existing.id to 43L)).getValue(existing.id)
        assertEquals(false, updatedInfo.usesNativeRules)
    }

    /** 内存版 DAO：记录 upsertAll 被调用的次数，验证单事务批量写 */
    private class FakeDao : BookSourceDao {
        val store = linkedMapOf<String, BookSourceEntity>()
        var upsertAllCalls = 0
        var singleUpsertCalls = 0
        var getByIdCalls = 0
        var batchCalls = 0
        var failBatch = false
        var upsertAllStarted: CompletableDeferred<Unit>? = null
        var releaseUpsertAll: CompletableDeferred<Unit>? = null
        @Volatile var importCommitted = true

        private fun BookSourceEntity.toListItem() = BookSourceListItem(
            id = id, name = name, enabled = enabled, sortOrder = sortOrder,
            updatedAt = updatedAt, groupName = groupName, checkStatus = checkStatus,
            checkMessage = checkMessage, respondTime = respondTime, checkedAt = checkedAt,
            deleted = deleted,
        )

        override fun observeAll(): Flow<List<BookSourceListItem>> =
            flowOf(store.values.filter { !it.deleted }.map { it.toListItem() })
        override suspend fun getWarmupSources(count: Int) =
            store.values.filter { it.enabled && !it.deleted }.sortedByDescending { it.searchAt }
                .take(count).map { WarmupSource(it.id, it.updatedAt) }

        override suspend fun getEnabledMeta(): List<EnabledSourceMeta> {
            check(importCommitted) { "搜索在书源导入提交前读取了来源快照" }
            return store.values.filter { it.enabled && !it.deleted }.map {
                EnabledSourceMeta(
                    id = it.id, updatedAt = it.updatedAt, checkStatus = it.checkStatus,
                    respondTime = it.respondTime, sortOrder = it.sortOrder,
                    searchMs = it.searchMs, searchFails = it.searchFails,
                    searchAt = it.searchAt, searchRetryAt = it.searchRetryAt,
                )
            }
        }
        override suspend fun getSmallRules(ids: List<String>): List<SourcePayload> = synchronized(store) {
            check(ids.size <= 16)
            batchCalls++
            check(!failBatch)
            ids.mapNotNull { store[it] }.filter { (it.id + it.json).encodeToByteArray().size <= 32768 }
                .reversed().map { SourcePayload(it.id, it.updatedAt, it.json) }
        }

        override suspend fun getById(id: String) = synchronized(store) { store[id].also { getByIdCalls++ } }
        override suspend fun upsert(source: BookSourceEntity) {
            singleUpsertCalls++; store[source.id] = source
        }
        override suspend fun upsertAll(sources: List<BookSourceEntity>) {
            upsertAllCalls++
            upsertAllStarted?.complete(Unit)
            releaseUpsertAll?.await()
            sources.forEach { store[it.id] = it }
            importCommitted = true
        }
        override suspend fun getAllIds() = store.values.filter { !it.deleted }.map { it.id }
        override suspend fun getAllIdsIncludingDeleted() = store.keys.toList()
        override suspend fun getLoginCandidateIds() = store.values.filter { !it.deleted && "\"login" in it.json }.map { it.id }
        override suspend fun setEnabled(id: String, enabled: Boolean, now: Long) {}
        // 软删除：打标记而不是移除 —— 墓碑得留着，否则 WebDAV 同步会把删掉的源拉回来
        override suspend fun softDeleteById(id: String, now: Long) {
            store[id]?.let { store[id] = it.copy(deleted = true, updatedAt = now) }
        }
        override suspend fun softDeleteByIds(ids: List<String>, now: Long) {
            ids.forEach { id -> store[id]?.let { store[id] = it.copy(deleted = true, updatedAt = now) } }
        }
        override suspend fun setEnabledForIds(ids: List<String>, enabled: Boolean, now: Long) {
            ids.forEach { id -> store[id]?.let { store[id] = it.copy(enabled = enabled, updatedAt = now) } }
        }

        override suspend fun saveCheck(
            id: String, status: Int, message: String, respondTime: Long, checkedAt: Long,
        ) {
            store[id]?.let {
                store[id] = it.copy(
                    checkStatus = status, checkMessage = message,
                    respondTime = respondTime, checkedAt = checkedAt,
                )
            }
        }

        override suspend fun saveSearchStats(id: String, searchMs: Long, searchFails: Int, searchAt: Long, searchRetryAt: Long, revision: Long) {
            store[id]?.takeIf { it.updatedAt == revision && it.searchAt <= searchAt && !it.deleted }?.let {
                store[id] = it.copy(searchMs = searchMs, searchFails = searchFails, searchAt = searchAt, searchRetryAt = searchRetryAt)
            }
        }

        override suspend fun setSortOrder(id: String, sortOrder: Int, now: Long) {
            store[id]?.let { store[id] = it.copy(sortOrder = sortOrder, updatedAt = now) }
        }

        override suspend fun setGroupForIds(ids: List<String>, group: String, now: Long) {
            ids.forEach { id -> store[id]?.let { store[id] = it.copy(groupName = group, updatedAt = now) } }
        }

        override suspend fun minSortOrder() = store.values.minOfOrNull { it.sortOrder }
        override suspend fun maxSortOrder() = store.values.maxOfOrNull { it.sortOrder }
        override suspend fun lastChangeAt() = store.values.maxOfOrNull { it.updatedAt } ?: 0L
    }

    private suspend fun BookSourceRepository.importSources(text: String) =
        confirmImport(previewImport(text), group = null)

    private val legadoArray = """
    [
      ${legadoSource("站A", "https://a.com")},
      ${legadoSource("站B", "https://b.com")},
      ${legadoSource("站C重复", "https://b.com")},
      ${legadoSource("站D", "https://d.com")}
    ]
    """.trimIndent()

    // These tests exercise legacy IDs and updates. A source-specific rate limit requires Legado.
    private fun legadoSource(name: String, url: String) = """
    {
      "bookSourceUrl": "$url",
      "bookSourceName": "$name",
      "concurrentRate": "1/1000",
      "searchUrl": "/s?q={{key}}",
      "ruleSearch": { "bookList": "class.item", "name": "tag.h3@text", "bookUrl": "tag.a@href" },
      "ruleToc": { "chapterList": "tag.dd@tag.a", "chapterName": "text", "chapterUrl": "href" },
      "ruleContent": { "content": "id.content@html" }
    }
    """.trimIndent()

    /** 换源记忆的内存版：这里只关心删源时有没有把指向它的行一起清掉 */
    private class FakeHitDao : BookSourceHitDao {
        val store = mutableListOf<BookSourceHitEntity>()
        override suspend fun getByBook(bookId: String) = store.filter { it.bookId == bookId }
        override suspend fun record(
            bookId: String, sourceId: String, hit: Boolean, bookUrl: String?, checkedAt: Long,
            queryTitle: String, sourceRevision: Long, candidateJson: String?,
        ) = upsert(BookSourceHitEntity(bookId, sourceId, hit, bookUrl, checkedAt, queryTitle, sourceRevision, candidateJson))
        fun upsert(hit: BookSourceHitEntity) {
            store.removeAll { it.bookId == hit.bookId && it.sourceId == hit.sourceId }
            store += hit
        }
        override suspend fun deleteByBook(bookId: String) { store.removeAll { it.bookId == bookId } }
        override suspend fun deleteBySource(sourceId: String) { store.removeAll { it.sourceId == sourceId } }
        override suspend fun deleteBySources(sourceIds: List<String>) {
            store.removeAll { it.sourceId in sourceIds }
        }
    }

    @Test
    fun `batch import writes all sources in a single transaction`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        val report = repo.importSources(legadoArray)

        // 4 个源，站B/站C 撞同一域名 id → 去重后 3 个
        assertEquals(3, dao.store.size)
        assertEquals("站C重复", dao.store.getValue("https://b.com").name)
        assertEquals(listOf("重复来源地址"), report.skipped)
        assertEquals(3, report.added)
        assertEquals(0, report.failed.size)
        // 关键：批量写只调一次 upsertAll，而非逐条 upsert
        assertEquals(1, dao.upsertAllCalls)
        assertEquals(0, dao.singleUpsertCalls)
    }

    @Test
    fun `freshly imported enabled sources are available to the first search snapshot`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())

        repo.importSources(legadoArray)

        // 搜索页第一次提交时会直接读取启用来源快照，不能依赖第二次搜索或后台预热才看见新来源。
        val firstSnapshot = repo.getEnabledForSwitch()
        assertEquals(setOf("https://a.com", "https://b.com", "https://d.com"), firstSnapshot.map { it.rule.id }.toSet())
        assertTrue(firstSnapshot.all { it.rule.search != null })

        // 第二次读取应保持同一来源集合，避免把“第二次正常”误当成缓存建立的必经步骤。
        val secondSnapshot = repo.getEnabledForSwitch()
        assertEquals(firstSnapshot.map { it.rule.id }, secondSnapshot.map { it.rule.id })
    }

    @Test
    fun `first search snapshot waits for an import transaction to commit`() = runTest {
        val dao = FakeDao().apply {
            upsertAllStarted = CompletableDeferred()
            releaseUpsertAll = CompletableDeferred()
            importCommitted = false
        }
        val repo = BookSourceRepository(dao, FakeHitDao())

        val importing = async(start = CoroutineStart.UNDISPATCHED) { repo.importSources(legadoArray) }
        dao.upsertAllStarted!!.await()

        // 导入尚未提交时，搜索不能拍到旧的空来源快照。
        val firstSearchSnapshot = async(start = CoroutineStart.UNDISPATCHED) { repo.getEnabledForSwitch() }

        dao.releaseUpsertAll!!.complete(Unit)
        importing.await()
        assertEquals(
            setOf("https://a.com", "https://b.com", "https://d.com"),
            firstSearchSnapshot.await().map { it.rule.id }.toSet(),
        )
    }

    @Test
    fun `re-import reports updates and keeps user enabled state`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(legadoArray)
        // 用户禁用站A（id = bookSourceUrl）
        dao.store["https://a.com"] = dao.store["https://a.com"]!!.copy(enabled = false)

        val report = repo.importSources(legadoArray)
        assertEquals(0, report.added)
        assertEquals(3, report.updated)
        assertTrue(report.summary.contains("更新"))
        // 禁用状态保留
        assertEquals(false, dao.store["https://a.com"]!!.enabled)
    }

    private fun groupedSource(group: String, search: String = "/s?q={{key}}") = """
    {
      "bookSourceUrl": "https://g.com",
      "bookSourceName": "分组站",
      "bookSourceGroup": "$group",
      "searchUrl": "$search",
      "ruleSearch": { "bookList": "class.item", "name": "tag.h3@text", "bookUrl": "tag.a@href" }
    }
    """.trimIndent()

    @Test
    fun `预览只读，确认只给新增来源指定分组并保留更新项的最新分组`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        val first = groupedSource("玄幻")
        val second = groupedSource("言情").replace("https://g.com", "https://new.com")
        repo.importSources(first)

        val preview = repo.previewImport("[${groupedSource("合集新分组")},$second,$second,null]")
        assertEquals(1, preview.added)
        assertEquals(1, preview.updated)
        assertEquals(2, preview.skipped.size)
        assertEquals(listOf("https://g.com"), dao.store.keys.toList())
        assertEquals(1, dao.upsertAllCalls)

        repo.setGroup(listOf("https://g.com"), "本机分组")
        val result = repo.confirmImport(preview, "待验证")
        assertEquals(1, result.added)
        assertEquals(1, result.updated)
        assertEquals("本机分组", dao.store.getValue("https://g.com").groupName)
        assertEquals("待验证", dao.store.getValue("https://new.com").groupName)
        assertEquals(2, dao.upsertAllCalls)
    }

    @Test
    fun `预览将墓碑算作新增，确认时可以明确不分组`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        val source = groupedSource("作者分组")
        repo.importSources(source)
        dao.softDeleteById("https://g.com", 100)

        val preview = repo.previewImport(source)
        assertEquals(1, preview.added)
        assertEquals(0, preview.updated)
        val result = repo.confirmImport(preview, "")
        assertEquals(1, result.added)
        assertEquals("", dao.store.getValue("https://g.com").groupName)
        assertEquals(false, dao.store.getValue("https://g.com").deleted)
    }

    /**
     * 同一份规则原样再导一遍不是「修改」—— 盖了新时间戳，这一行就会带着本机的旧启停/分组
     * 在 WebDAV 合并（按 updatedAt 做 LWW）里赢过别的设备刚做的修改。
     */
    @Test
    fun `原样重导不刷新 updatedAt，规则变了才刷新`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(groupedSource("玄幻"))
        dao.store["https://g.com"] = dao.store["https://g.com"]!!.copy(updatedAt = 1_000)

        repo.importSources(groupedSource("玄幻"))
        assertEquals(1_000, dao.store["https://g.com"]!!.updatedAt)

        repo.importSources(groupedSource("玄幻", search = "/search?q={{key}}"))
        assertTrue(dao.store["https://g.com"]!!.updatedAt > 1_000)
    }

    /** 搜索测速跟校验结论同一套规矩：规则没变就留着，规则一变旧规则的快慢就不作数了 */
    @Test
    fun `原样重导保留搜索测速，规则变了清零`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(groupedSource("玄幻"))
        dao.saveSearchStats("https://g.com", 1_200, 1, 100, 200, dao.store.getValue("https://g.com").updatedAt)

        repo.importSources(groupedSource("玄幻"))
        assertEquals(1_200, dao.store["https://g.com"]!!.searchMs)
        assertEquals(1, dao.store["https://g.com"]!!.searchFails)
        assertEquals(200L, dao.store["https://g.com"]!!.searchRetryAt)

        repo.importSources(groupedSource("玄幻", search = "/search?q={{key}}"))
        assertEquals(-1, dao.store["https://g.com"]!!.searchMs)
        assertEquals(0, dao.store["https://g.com"]!!.searchFails)
        assertEquals(0L, dao.store["https://g.com"]!!.searchAt)
    }

    @Test
    fun `墓碑被重新导入算加回来，要盖新时间戳`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(groupedSource("玄幻"))
        repo.delete("https://g.com")
        dao.store["https://g.com"] = dao.store["https://g.com"]!!.copy(updatedAt = 1_000)

        repo.importSources(groupedSource("玄幻"))
        val row = dao.store["https://g.com"]!!
        assertEquals(false, row.deleted)
        assertTrue(row.updatedAt > 1_000)
    }

    @Test
    fun `确认重导时保留现有分组，包括沿用首次导入的分组`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(groupedSource("玄幻"))

        // 与确认页一致，合集改分组也不会挪动已存在的来源。
        repo.importSources(groupedSource("都市"))
        assertEquals("玄幻", dao.store["https://g.com"]!!.groupName)

        // 用户自己整理成「常用」：再导哪一版都不该被冲掉
        repo.setGroup(listOf("https://g.com"), "常用")
        repo.importSources(groupedSource("言情"))
        assertEquals("常用", dao.store["https://g.com"]!!.groupName)
    }

    /** 非小说书源（音频/漫画/文件/视频）按 bookSourceType 过滤，计入 skipped，不入库 */
    @Test
    fun `非小说书源被过滤掉`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        val audio = """
            {"bookSourceUrl":"https://audio.com","bookSourceName":"听书站","bookSourceType":1,
             "searchUrl":"/s","ruleSearch":{"bookList":"class.i","name":"tag.h3@text","bookUrl":"tag.a@href"}}
        """.trimIndent()
        val manga = """
            {"bookSourceUrl":"https://manga.com","bookSourceName":"漫画站","bookSourceType":2,
             "searchUrl":"/s","ruleSearch":{"bookList":"class.i","name":"tag.h3@text","bookUrl":"tag.a@href"}}
        """.trimIndent()
        val file = """
            {"bookSourceUrl":"https://file.com","bookSourceName":"网盘站","bookSourceType":3,
             "searchUrl":"/s","ruleSearch":{"bookList":"class.i","name":"tag.h3@text","bookUrl":"tag.a@href"}}
        """.trimIndent()
        val video = """
            {"bookSourceUrl":"https://video.com","bookSourceName":"影视站","bookSourceType":"4",
             "searchUrl":"/s","ruleSearch":{"bookList":"class.i","name":"tag.h3@text","bookUrl":"tag.a@href"}}
        """.trimIndent()
        val report = repo.importSources(
            "[" + LEGADO_SRC + "," + audio + "," + manga + "," + file + "," + video + "]"
        )
        assertEquals(1, report.added)
        assertEquals(4, report.skipped.size)
        assertTrue(report.skipped.any { it.contains("音频源不支持") })
        assertTrue(report.skipped.any { it.contains("漫画源不支持") })
        assertTrue(report.skipped.any { it.contains("文件源不支持") })
        assertTrue(report.skipped.any { it.contains("视频源不支持") })
        assertEquals(1, dao.store.size)
    }

    private companion object {
        const val LEGADO_SRC2 = """
        {
          "bookSourceUrl": "https://re2.example.com",
          "bookSourceName": "重转站2",
          "searchUrl": "/s?q={{key}}",
          "ruleSearch": { "bookList": "class.list@tag.li", "name": "tag.h3@text", "bookUrl": "tag.a@href" },
          "ruleToc": { "chapterList": "id.c@tag.a", "chapterName": "text", "chapterUrl": "href" },
          "ruleContent": { "content": "id.txt@html" }
        }
        """

        const val LEGADO_SRC = """
        {
          "bookSourceUrl": "https://re.example.com",
          "bookSourceName": "重转站",
          "searchUrl": "/s?q={{key}}",
          "ruleSearch": { "bookList": "class.list@tag.li", "name": "tag.h3@text", "bookUrl": "tag.a@href" },
          "ruleToc": { "chapterList": "id.c@tag.a", "chapterName": "text", "chapterUrl": "href" },
          "ruleContent": { "content": "id.txt@html" }
        }
        """
    }

    /**
     * 书源动辄几百个，逐条删会很慢；批量删除/启停走单条 SQL。
     *
     * 删除是**软删除**：行留下、打 deleted 标记。从前是真删，于是「删过」这件事在
     * WebDAV 同步里无从表达 —— 本地行没了、远端还在，合并就把它当成「别的设备新加的」
     * 补回来，用户删一次它回来一次。行留着才有地方记这件事。
     */
    @Test
    fun `批量删除打墓碑而不是真删行`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources("[" + LEGADO_SRC + "," + LEGADO_SRC2 + "]")
        assertEquals(2, dao.store.size)

        val ids = dao.store.keys.toList()
        repo.setEnabledAll(ids, false)
        assertTrue(dao.store.values.none { it.enabled })

        repo.deleteAll(listOf(ids[0]))

        // 行还在（墓碑），但被标记为已删除
        assertEquals(2, dao.store.size, "软删除不该真的移除行")
        assertTrue(dao.store[ids[0]]!!.deleted, "删掉的那个要有墓碑")
        assertTrue(!dao.store[ids[1]]!!.deleted, "没删的不该被误伤")
        // updatedAt 必须一起更新，否则远端那份旧副本会比墓碑还「新」，删除又被覆盖回来
        assertTrue(dao.store[ids[0]]!!.updatedAt > 0, "打墓碑要同时更新 updatedAt")
    }

    /**
     * 换源记忆按 sourceId 存，源没了那些行就是孤儿：读不到、删不掉、只会越攒越多。
     * 删源和清记忆必须成对。
     */
    @Test
    fun `删源时一并清掉指向它的换源记忆`() = runTest {
        val hits = FakeHitDao()
        val repo = BookSourceRepository(FakeDao(), hits)
        hits.upsert(BookSourceHitEntity("book1", "srcA", hit = true, checkedAt = 0))
        hits.upsert(BookSourceHitEntity("book1", "srcB", hit = false, checkedAt = 0))

        repo.delete("srcA")

        assertEquals(listOf("srcB"), hits.store.map { it.sourceId })
    }

    /** 批量删走的是另一条 SQL，同样得清 */
    @Test
    fun `批量删源时一并清掉换源记忆`() = runTest {
        val hits = FakeHitDao()
        val repo = BookSourceRepository(FakeDao(), hits)
        hits.upsert(BookSourceHitEntity("book1", "srcA", hit = true, checkedAt = 0))
        hits.upsert(BookSourceHitEntity("book2", "srcB", hit = true, checkedAt = 0))
        hits.upsert(BookSourceHitEntity("book1", "srcC", hit = true, checkedAt = 0))

        repo.deleteAll(listOf("srcA", "srcB"))

        assertEquals(listOf("srcC"), hits.store.map { it.sourceId })
    }

    /**
     * 搜索、发现页、换源每次都要全部启用源的规则：updatedAt 没变就用解好的那份，不再逐条读库重解。
     * 规则变了（updatedAt 跟着变）只重解那一条。
     */
    @Test
    fun `启用源的规则按 updatedAt 缓存，变了的那条才重新解码`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(legadoArray)

        val first = repo.getEnabledRules().associateBy { it.bookSourceUrl }
        val reads = dao.getByIdCalls
        val batches = dao.batchCalls
        val second = repo.getEnabledRules().associateBy { it.bookSourceUrl }
        // 没有任何一行变过：不读库，拿到的就是同一批实例
        assertEquals(reads, dao.getByIdCalls)
        assertEquals(batches, dao.batchCalls)
        first.forEach { (id, rule) -> assertSame(rule, second[id]) }

        val a = dao.store["https://a.com"]!!
        val changed = legadoSource("站A改名", "https://a.com")
        dao.store[a.id] = a.copy(
            json = repo.parseRule(changed).getOrThrow().let(repo::encodeRule),
            updatedAt = a.updatedAt + 1,
        )
        val third = repo.getEnabledRules().associateBy { it.bookSourceUrl }
        assertEquals("站A改名", third["https://a.com"]!!.bookSourceName)
        assertNotSame(first["https://a.com"], third["https://a.com"])
        // 只有变了的那条读了库
        assertEquals(reads + 1, dao.getByIdCalls)
        assertSame(first["https://d.com"], third["https://d.com"])
    }

    /** 校验结果、测速改了不动 updatedAt：它们不能跟着规则一起被缓存住，自动换源靠它们挑源 */
    @Test
    fun `换源取的校验结果每次现查，不被规则缓存挡住`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(legadoArray)
        repo.getEnabledForSwitch()

        repo.saveCheck("https://a.com", ok = true, message = "", respondMs = 321)
        val a = repo.getEnabledForSwitch().single { it.rule.bookSourceUrl == "https://a.com" }
        assertEquals(CheckStatus.OK, a.checkStatus)
        assertEquals(321L, a.respondTime)
    }

    // ---- 新建书源 ----

    private fun created(url: String) = com.radium.inkwell.core.source.BookSourceRule(
        bookSourceUrl = url,
        bookSourceName = "自建",
        bookSourceGroup = BookSourceRepository.CREATED_GROUP,
        ruleToc = com.radium.inkwell.core.source.TocRuleSet(chapterList = "@css:#list dd a", chapterName = "text", chapterUrl = "href"),
        ruleContent = com.radium.inkwell.core.source.ContentRuleSet(content = "@css:#content@html"),
    )

    /** 同站已有导入的书源：新建的那个加后缀另存，导入的那个（连同它的搜索规则）原样不动 */
    @Test
    fun `新建书源撞上同站书源时加后缀，不覆盖`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(legadoArray)

        val first = repo.addCreated(created("https://a.com"))
        assertEquals("https://a.com#自建", first.id)
        val second = repo.addCreated(created("https://a.com"))
        assertEquals("https://a.com#自建2", second.id)

        assertTrue(repo.getRule("https://a.com")!!.search != null, "导入的来源被覆盖了")
        assertEquals("自建", dao.store.getValue("https://a.com#自建").groupName)
        // 后缀不进请求地址
        assertEquals("https://a.com", first.baseUrl)
    }

    /** 删掉的书源只剩墓碑，不算占用：直接用站点地址，删除在同步里也不会赢回去（新时间戳） */
    @Test
    fun `新建书源可以复用已删除书源的地址`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(legadoArray)
        repo.delete("https://a.com")

        val saved = repo.addCreated(created("https://a.com"))
        assertEquals("https://a.com", saved.id)
        assertTrue(!dao.store.getValue("https://a.com").deleted)
    }

    /** 按网址找已有书源只认同一主机：m. 与 www. 往往是两套页面，规则套不上 */
    @Test
    fun `按主机找已有书源`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(legadoArray)
        repo.addCreated(created("https://a.com"))

        val found = repo.findByHost("https://a.com/book/1/").map { it.id }
        assertEquals(listOf("https://a.com", "https://a.com#自建"), found)
        assertTrue(repo.findByHost("https://m.a.com/book/1/").isEmpty())
        assertTrue(repo.findByHost("不是网址").isEmpty())
    }

    /** 删掉的书源若是禁用的，复用它地址的新书源不能跟着禁用：否则新建的源搜索、换源里都找不到它，也没有任何提示 */
    @Test
    fun `复用已删除书源地址的新书源是启用的`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(legadoArray)
        repo.setEnabledAll(listOf("https://a.com"), false)
        repo.moveToTop(listOf("https://a.com"))
        repo.delete("https://a.com")

        repo.addCreated(created("https://a.com"))
        val row = dao.store.getValue("https://a.com")
        assertTrue(row.enabled)
        assertEquals(0, row.sortOrder)
    }

    /** 「仅发现页」得真有发现页：新建的书源既不能搜索也没有发现页，标成仅发现，用户会去发现页里找它；它是「无搜索」 */
    @Test
    fun `没有发现页的书源不算仅发现页`() = runTest {
        val dao = FakeDao()
        val repo = BookSourceRepository(dao, FakeHitDao())
        repo.importSources(
            """{"bookSourceUrl":"https://e.com","bookSourceName":"发现源","exploreUrl":"玄幻::/xh/{{page}}",
               "ruleExplore":{"bookList":"class.item","name":"tag.h3@text","bookUrl":"tag.a@href"}}""",
        )
        repo.addCreated(created("https://x.com"))
        val items = dao.store.values.map { it.id to it.updatedAt }
        val info = repo.ruleInfoFor(items)
        assertEquals(BookSourceRepository.SearchKind.EXPLORE_ONLY, info.getValue("https://e.com").searchKind)
        assertEquals(BookSourceRepository.SearchKind.URL_ONLY, info.getValue("https://x.com").searchKind)
    }
}
