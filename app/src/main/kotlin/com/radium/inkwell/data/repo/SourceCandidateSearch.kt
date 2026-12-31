package com.radium.inkwell.data.repo

import androidx.annotation.MainThread
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX
import com.radium.inkwell.core.source.SearchResult
import com.radium.inkwell.core.source.SourceVariables
import com.radium.inkwell.data.db.dao.BookSourceHitDao
import com.radium.inkwell.data.db.entity.BookEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 手动换源只跑最近一次请求。收起面板、换源成功和回书架都只解除观察，再进来接上同一轮。
 * 换书发起新搜索时取消旧任务，已经跑通的来源随书保存在本机，进程重建也只补搜缺的部分。
 */
internal class SourceCandidateSearch(
    private val sources: BookSourceRepository,
    private val hits: BookSourceHitDao,
) {
    data class Progress(
        val results: List<SearchResult> = emptyList(),
        val done: Int = 0,
        val total: Int = 0,
        val searching: Boolean = true,
        val error: Boolean = false,
        val cancelled: Boolean = false,
    )

    data class Session(val revisions: Map<String, Long>, val progress: StateFlow<Progress>, val taskId: Int)

    private data class Key(val bookId: String, val title: String, val revisions: Map<String, Long>)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var taskId = 0
    private var key: Key? = null
    private var progress = MutableStateFlow(Progress())

    @MainThread
    suspend fun open(
        engine: BookSourceEngine, book: BookEntity, currentName: String?, force: Boolean,
    ): Session {
        val native = book.sourceId?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true
        val revisions = sources.enabledRevisions().filterKeys { it.startsWith(NATIVE_SOURCE_ID_PREFIX) == native }
        val requested = Key(book.id, book.title, revisions)
        if (!force && requested == key && job?.isActive == true && !progress.value.error) {
            return Session(revisions, progress, taskId)
        }
        job?.cancel()
        val state = MutableStateFlow(Progress())
        progress = state
        key = requested
        val task = DiagnosticTrace("reader.source.search.task.end", "search")
        taskId = task.id
        UsageLog.event("reader.source.search.task.start", "trace_id" to task.id, "book" to UsageLog.reference(book.id),
            "sources" to revisions.size, "force" to force)
        job = scope.launch {
            try {
                search(engine, book, currentName, revisions, force, state)
            } catch (e: CancellationException) {
                task.outcome = "cancelled"
                throw e
            } catch (e: Exception) {
                task.fail(e)
                state.value = state.value.copy(searching = false, error = true)
            } finally {
                // 其他阅读窗口发起了新一轮时，旧面板也要停止显示进度。
                val result = state.value
                task["done"] = result.done
                task["total"] = result.total
                task["candidates"] = result.results.size
                task.finish()
                state.value = result.copy(searching = false, cancelled = task.outcome == "cancelled")
            }
            // 短时间内再开面板直接回放，包括超时的进度。之后释放整份结果，按库中有效期重新核对。
            delay(REPLAY_MS)
            if (progress === state) {
                key = null
                progress = MutableStateFlow(Progress())
            }
        }
        return Session(revisions, state, task.id)
    }

    /** 登录和切线路不改来源版本，但原来的详情地址、请求变量可能已失效。 */
    @MainThread
    suspend fun invalidate(sourceId: String) {
        if (key?.revisions?.containsKey(sourceId) == true) {
            job?.cancel()
            // 另一个窗口可能还开着旧面板，先撤下旧线路的候选，再丢弃这轮搜索。
            val previous = progress.value
            progress.value = previous.copy(
                results = previous.results.filterNot { it.sourceId == sourceId },
                searching = false, cancelled = previous.searching || previous.cancelled,
            )
            key = null
            progress = MutableStateFlow(Progress())
        }
        hits.deleteBySource(sourceId)
    }

    private suspend fun search(
        engine: BookSourceEngine,
        book: BookEntity,
        currentName: String?,
        revisions: Map<String, Long>,
        force: Boolean,
        state: MutableStateFlow<Progress>,
    ) {
        val candidates = linkedMapOf<String, SearchResult>()
        val pending = revisions.keys.toMutableSet()
        val prior = withContext(Dispatchers.Default) {
            val rows = try {
                hits.getByBook(book.id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            val now = System.currentTimeMillis()
            if (!force) for (row in rows.sortedBy { it.checkedAt }) {
                if (row.sourceId !in revisions || row.sourceRevision != revisions[row.sourceId] ||
                    row.queryTitle != book.title || now - row.checkedAt !in 0..CACHE_MS) continue
                if (row.hit) {
                    val url = row.bookUrl?.takeIf { it.isNotBlank() } ?: continue
                    val json = row.candidateJson ?: continue
                    val saved = runCatching { Json.decodeFromString<Candidate>(json) }.getOrNull() ?: continue
                    candidates[row.sourceId] = saved.result(row.sourceId, url)
                }
                pending.remove(row.sourceId)
            }
            rows.associate { it.sourceId to it.hit }
        }
        var done = revisions.size - pending.size
        val current = book.sourceId
        if (current != null && current in revisions && current !in candidates &&
            currentName != null && !book.bookUrl.isNullOrBlank()
        ) {
            // 第一次搜时跳过当前源。把能读的原来源也记下来，切走后可直接切回。
            val original = SearchResult(
                book.title, book.bookUrl, book.author, latestChapter = book.latestChapterTitle,
                sourceId = current, sourceName = currentName, variables = SourceVariables.decode(book.variable),
            )
            candidates[current] = original
            if (pending.remove(current)) done++
            remember(book, current, revisions.getValue(current), original)
        } else if (current != null) pending.remove(current)
        fun publish(total: Int) {
            state.value = Progress(candidates.values.toList(), done, total, searching = done < total)
        }
        publish(done + pending.size)
        if (pending.isEmpty()) return
        val enabled = sources.getEnabledForSwitch(pending).filter { it.revision == revisions[it.rule.id] }
        val rules = AutoSourceSwitcher.rank(enabled, exclude = current, bookHits = prior)
        val total = done + rules.size
        publish(total)
        coroutineScope {
            val queue = rules.iterator()
            var publishJob: Job? = null
            repeat(minOf(AutoSourceSwitcher.CONCURRENCY, rules.size)) {
                launch {
                    while (queue.hasNext()) {
                        ensureActive()
                        val rule = queue.next()
                        val items = try {
                            withTimeoutOrNull(SEARCH_TIMEOUT_MS) { engine.search(rule, book.title).items }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        ensureActive()
                        // 失败和超时无从判断有没有这本书，不能把它记成未命中。
                        if (items != null) {
                            val match = items.firstOrNull { TitleMatch.matches(it.title, book.title) }
                            remember(book, rule.id, revisions.getValue(rule.id), match)
                            ensureActive()
                            if (match != null) candidates[rule.id] = match
                        }
                        done++
                        if (done == total) {
                            publishJob?.cancel()
                            publish(total)
                        } else if (publishJob?.isActive != true) {
                            publishJob = launch {
                                delay(PUBLISH_MS)
                                publish(total)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun remember(book: BookEntity, id: String, revision: Long, match: SearchResult?) {
        try {
            val json = match?.let {
                withContext(Dispatchers.Default) {
                    Json.encodeToString(Candidate(it.title, it.author, it.latestChapter, it.sourceName, it.variables))
                }
            }
            // 大脚本可能把整页塞进变量。超大候选只留在这一轮，避免读库时撑爆 CursorWindow。
            val fits = (json?.length ?: 0) + match?.bookUrl.orEmpty().length <= MAX_ENTRY_CHARS
            hits.record(
                book.id, id, match != null, match?.bookUrl?.takeIf { fits }, System.currentTimeMillis(),
                book.title, revision, json?.takeIf { fits },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 写缓存失败不影响本轮选源。
        }
    }

    @Serializable
    private data class Candidate(
        val title: String,
        val author: String?,
        val latest: String?,
        val name: String,
        val variables: Map<String, String>,
    ) {
        fun result(id: String, url: String) = SearchResult(
            title, url, author, latestChapter = latest, sourceId = id, sourceName = name, variables = variables,
        )
    }

    private companion object {
        const val REPLAY_MS = 5 * 60_000L
        const val CACHE_MS = 24 * 60 * 60_000L
        const val MAX_ENTRY_CHARS = 64 * 1024
        const val SEARCH_TIMEOUT_MS = 30_000L
        const val PUBLISH_MS = 250L
    }
}
