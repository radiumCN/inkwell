package com.radium.inkwell.data.repo

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.textOrNull
import com.radium.inkwell.data.db.entity.CheckStatus
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.NATIVE_SOURCE_ID_PREFIX
import com.radium.inkwell.core.source.RemoteBookDetail
import com.radium.inkwell.core.source.RemoteChapter
import com.radium.inkwell.core.source.SearchResult
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 自动换源：在其他书源里找一个**真的能把当前这一章读出来**的。
 *
 * 判据是端到端跑通，而不是"搜得到书名"：
 *   搜索 → 书名(可选作者)匹配 → 详情 → 目录 → **把当前章的正文抓下来**
 * 少一环都不算数。只验到目录就切的话，切过去照样白屏 —— 那正是自动换源要消灭的场景，
 * 结果自己又制造一遍。
 *
 * 选谁：**并发跑，谁第一个整条链路跑通就用谁**，不比较质量、不等所有源回来。
 * 这天然偏向快的源 —— "书源网络很差"本身就是要解决的问题之一，让慢的源自己出局最省事。
 */
class AutoSourceSwitcher(
    private val sourceRepo: BookSourceRepository,
    private val engine: BookSourceEngine,
) {

    /** 已经取到的目录和正文只交给胜出的这一次换源，避免再跑一遍相同的网络请求。 */
    data class Probe(
        val result: SearchResult,
        val rule: BookSourceRule,
        val revision: Long,
        val detail: RemoteBookDetail,
        val toc: List<RemoteChapter>,
        val chapterUrl: String,
        val content: ChapterContent,
    )

    /** 要找的那一章。带上标题是为了在新源的目录里按标题对齐，而不是傻按序号 —— 各源章节数常有出入 */
    data class Target(val chapterIndex: Int, val chapterTitle: String?)

    enum class ProbeStage { SEARCH, DETAIL, DETAIL_TOC, TOC, BODY, REVISION }

    /**
     * @param workerScope 本轮换源的作用域。超时只等结果，不把慢脚本的取消收尾算进界面等待时间。
     * @param exclude 当前源；它已经证明自己不行了，不必再试
     * @param onProgress (已回来的源数, 总数)，用于界面上显示进度
     * @return 第一个跑通的源；一个都没有则 null
     */
    suspend fun findWorkingSource(
        workerScope: CoroutineScope,
        title: String,
        author: String,
        exclude: String?,
        target: Target,
        checkAuthor: Boolean,
        bookHits: Map<String, Boolean> = emptyMap(),
        onRejected: (sourceId: String, stage: ProbeStage, error: Exception?) -> Unit = { _, _, _ -> },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Probe? {
        val native = exclude?.startsWith(NATIVE_SOURCE_ID_PREFIX) == true
        val (candidates, revisions) = withContext(Dispatchers.Default) {
            // 与手动候选、最终入库的来源类型约束相同，不能让不允许切换的来源抢先胜出。
            val enabled = sourceRepo.getEnabledForSwitch().filter { (it.rule.nativeRevision != null) == native }
            rank(enabled, exclude, bookHits) to enabled.associate { it.rule.id to it.revision }
        }
        onProgress(0, candidates.size)
        if (candidates.isEmpty()) return null
        val next = AtomicInteger()
        var done = 0
        // 只开固定数量的探测任务。首个成功即取消其余请求，个别任务退出也不会一直等待缺少的回报。
        val results = channelFlow<Probe?> {
            repeat(minOf(CONCURRENCY, candidates.size)) {
                launch(Dispatchers.Default) {
                    while (isActive) {
                        val rule = candidates.getOrNull(next.getAndIncrement()) ?: break
                        var stage = ProbeStage.SEARCH
                        var failure: Exception? = null
                        val hit = try {
                            probe(rule, revisions.getValue(rule.id), title, author, target, checkAuthor) { stage = it }
                        } catch (e: TimeoutCancellationException) {
                            // 单条规则的内部请求超时，继续试下一个。整轮超时或转手动则立即退出。
                            ensureActive()
                            failure = e
                            null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failure = e
                            null
                        }
                        ensureActive()
                        if (hit == null) onRejected(rule.id, stage, failure)
                        send(hit)
                        if (hit != null) break
                    }
                }
            }
        }.produceIn(workerScope)
        try {
            for (hit in results) {
                onProgress(++done, candidates.size)
                if (hit != null) return hit
            }
            return null
        } finally {
            // 首个可用结果、超时和手动接管都停止派发。其余任务只做收尾，不再碰阅读状态。
            results.cancel()
        }
    }

    /** 端到端跑一遍。任何一环没过就返回 null —— 抛异常也一样，调用方按「这个源不行」吞掉（取消除外）。 */
    private suspend fun probe(
        rule: BookSourceRule,
        revision: Long,
        title: String,
        author: String,
        target: Target,
        checkAuthor: Boolean,
        onStage: (ProbeStage) -> Unit,
    ): Probe? {
        val hit = engine.search(rule, title).items
            .firstOrNull {
                TitleMatch.matches(it.title, title) &&
                    (!checkAuthor || TitleMatch.authorMatches(it.author, author))
            }
            ?: return null

        // 搜索那步存下的变量（签名用的请求头之类）交回去，同手动换源
        val (detail, toc) = if (rule.nativeRevision != null) {
            onStage(ProbeStage.DETAIL_TOC)
            engine.getNativeDetailAndToc(rule, hit.bookUrl)
        } else {
            onStage(ProbeStage.DETAIL)
            val info = engine.getDetail(rule, hit.bookUrl, hit.variables)
            onStage(ProbeStage.TOC)
            info to engine.getToc(
                rule, info.tocUrl.ifBlank { hit.bookUrl },
                bookUrl = hit.bookUrl, bookTitle = info.title.ifBlank { hit.title },
                bookAuthor = info.author ?: hit.author.orEmpty(),
                variables = info.variables,
            )
        }
        if (toc.isEmpty()) return null

        // 在新源的目录里定位"同一章"：剥标点后按标题对齐（与手动换源同一套），对不上再按序号夹取
        val chapter = target.chapterTitle
            ?.let { want ->
                TitleMatch.alignChapter(
                    want, target.chapterIndex, toc,
                    titleOf = { it.title },
                    indexOf = { it.index },
                )
            }
            ?: toc[target.chapterIndex.coerceIn(0, toc.lastIndex)]

        // 最后这一步才是重点：正文真的抓得下来吗
        onStage(ProbeStage.BODY)
        val content = engine.getContent(
            source = rule,
            chapterUrl = chapter.url,
            otherChapterUrls = toc.asSequence().map { it.url }.toSet(),
            chapterVariable = chapter.variable,
            chapterTitle = chapter.title,
            chapterIndex = chapter.index,
            bookUrl = hit.bookUrl,
            bookTitle = detail.title.ifBlank { hit.title },
            // 探测要和真读时同一条路：详情页存的书级变量不交回去，靠它拼地址的源会被误判成抓不下来
            variables = detail.variables,
        )
        // 只有图没有字的不算抓到（正文里的图照收以后，拿图片当正文防抓取的站会只交回一串图）
        if (content.elements.none { it.textOrNull != null }) return null
        // 探测期间被编辑或停用的来源不能抢先结束整轮，继续等待其他可用来源。
        onStage(ProbeStage.REVISION)
        if (sourceRepo.candidateRule(rule.id, revision) == null) return null

        return Probe(hit, rule, revision, detail, toc, chapter.url, ChapterContent(content.elements))
    }

    companion object {
        /**
         * 试源的顺序。**校验过的书源数据在这儿终于派上用场了** —— 先试校验通过的、响应快的，
         * 让最可能赢的源占住那几个并发名额。（Legado 没有这份数据，只能按库里的原顺序硬试。）
         *
         * 校验失败的排最后，而**不是直接剔除**：校验结果会过期（站点当时抽风、后来恢复），
         * 而这里已经是"读不了书"的兜底路径，宁可多试一个也不要空手而归。
         */
        internal fun rank(
            sources: List<BookSourceRepository.EnabledSource>,
            exclude: String?,
            bookHits: Map<String, Boolean> = emptyMap(),
        ): List<BookSourceRule> = sources
            // 没有搜索规则的源找不到书；当前源已经证明自己不行了
            .filter { it.rule.search != null && it.rule.id != exclude }
            .sortedWith(
                compareBy(
                    { hitRank(bookHits[it.rule.id]) },
                    { -it.readHealthScore },
                    { statusRank(it.checkStatus) },
                    { respondTimeKey(it.respondTime) },
                    { it.sortOrder },
                )
            )
            .map { it.rule }

        /**
         * 搜索命中里挑「先打开 / 先加入」的源。
         *
         * 同一本书多个源时，代表条目从前是「谁先搜回来谁排前」或「谁带了字数」——
         * 那个源常常是慢站或已失效，详情页和「加入」就会一直转圈。
         * 先看最近实际打开和阅读的结果，再用历史校验状态与响应耗时打破平局。
         * 这些源都已经搜到这本书，不再套 [hitRank]。
         *
         * 库里没有元数据的源按未校验、未测速处理，而不是当成最快。
         */
        internal fun rankSearchResults(
            results: List<SearchResult>,
            sources: List<BookSourceRepository.EnabledSource>,
        ): List<SearchResult> =
            if (results.size <= 1) results else rankSearchResults(results, sources.associateBy { it.rule.id })

        /**
         * 同上，书源已经按 id 建好表的。搜索一轮要给几百本书各排一次：从前每排一本都把全部启用的书源
         * （几百上千个）重建一遍表，每 250ms 发布一次就是几十万次插入，白白拖慢列表刷新。
         */
        internal fun rankSearchResults(
            results: List<SearchResult>,
            byId: Map<String, BookSourceRepository.EnabledSource>,
        ): List<SearchResult> {
            if (results.size <= 1) return results
            return results.sortedWith(
                compareBy(
                    { -(byId[it.sourceId]?.readHealthScore ?: 0) },
                    { statusRank(byId[it.sourceId]?.checkStatus ?: CheckStatus.UNCHECKED) },
                    { respondTimeKey(byId[it.sourceId]?.respondTime ?: -1L) },
                    { byId[it.sourceId]?.sortOrder ?: Int.MAX_VALUE },
                ),
            )
        }

        /**
         * 按书维度的信号**压在全局健康度之前**：一个又快又健康、但根本没有这本书的源，
         * 对这次换源毫无用处 —— checkStatus/respondTime 回答的是"源活着吗、快吗"，
         * 回答不了"有没有**这本书**"。
         *
         * 搜过但没有的（false）只垫底、**不剔除**，同 [statusRank] 那套理由：站点会上新书，
         * 而且用户点换源本就是想看全部候选，凭空少几个源只会让人纳闷。
         */
        private fun hitRank(hit: Boolean?) = when (hit) {
            true -> 0
            null -> 1 // 没搜过，居中
            false -> 2 // 搜索跑通了、确实没这本书
        }

        private fun statusRank(status: Int) = when (status) {
            CheckStatus.OK -> 0
            CheckStatus.UNCHECKED -> 1
            else -> 2 // FAILED
        }

        /** 没测过耗时的排在测过的后面，而不是当成 0 排最前 */
        private fun respondTimeKey(respondTime: Long) =
            if (respondTime > 0) respondTime else Long.MAX_VALUE

        /** 与换源搜索同样限流：几百个源一起发请求只会集体超时或被站点限流 */
        const val CONCURRENCY = 8

        /**
         * 整轮探测共用一个等待上限，避免上百个来源按每批 40 秒累加。手动换源不受此限制。
         */
        const val PROBE_TIMEOUT_MS = 40_000L
    }
}
