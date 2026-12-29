package com.radium.inkwell.ui.sourcemanage

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.SourceFetchBudgets
import com.radium.inkwell.core.source.withSourceFetchBudget
import com.radium.inkwell.data.repo.BookSourceRepository
import com.radium.inkwell.data.repo.NetBookRepository
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger

/** 校验比搜索更重，按应用堆上限、物理内存和 CPU 并发上限控制响应体、DOM 和目录列表的内存峰值。 */
internal const val SOURCE_CHECK_WORKER_LIMIT = 3
internal const val SOURCE_CHECK_LOW_MEMORY_WORKER_LIMIT = 1
internal const val SOURCE_CHECK_MAX_TRANSIENT_RETRIES = 1
internal const val SOURCE_CHECK_RETRY_DELAY_MS = 350L
private const val HIGH_MEMORY_DEVICE_MB = 8 * 1024
private const val HIGH_PERFORMANCE_MEMORY_CLASS_MB = 512
private const val HIGH_PERFORMANCE_CPU_COUNT = 8

internal fun sourceCheckWorkerCount(
    targetCount: Int,
    memoryClassMb: Int = 512,
    lowRamDevice: Boolean = false,
    totalMemoryMb: Long? = null,
    availableProcessors: Int = Runtime.getRuntime().availableProcessors(),
    lowMemory: Boolean = false,
): Int {
    val cpuLimit = when {
        availableProcessors <= 2 -> 1
        availableProcessors < HIGH_PERFORMANCE_CPU_COUNT -> 2
        else -> SOURCE_CHECK_WORKER_LIMIT
    }
    val highPerformance = memoryClassMb >= HIGH_PERFORMANCE_MEMORY_CLASS_MB &&
        (totalMemoryMb ?: 0L) >= HIGH_MEMORY_DEVICE_MB &&
        availableProcessors >= HIGH_PERFORMANCE_CPU_COUNT
    val memoryLimit = when {
        lowRamDevice || lowMemory -> SOURCE_CHECK_LOW_MEMORY_WORKER_LIMIT
        memoryClassMb <= 256 && (totalMemoryMb ?: 0L) < HIGH_MEMORY_DEVICE_MB -> SOURCE_CHECK_LOW_MEMORY_WORKER_LIMIT
        highPerformance -> SOURCE_CHECK_WORKER_LIMIT
        else -> 2
    }
    return minOf(targetCount, memoryLimit, cpuLimit, SOURCE_CHECK_WORKER_LIMIT).coerceAtLeast(1)
}

internal fun uniqueSourceCheckTargets(targets: List<String>): List<String> = targets.distinct()

internal suspend fun <T> isolateSourceCheck(
    block: suspend () -> T,
    fallback: (Exception) -> T,
): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    fallback(e)
}

/**
 * 书源校验，挂在**应用级**作用域上（DI 单例），不随书源管理页的 ViewModel 走。
 *
 * 从前校验跑在 viewModelScope 里：几千个源、每个几秒、6 路并发，一轮要一小时往上，
 * 中途退出书源管理页（NavEntry 出栈、ViewModel 清掉）校验就被取消，已经跑完的一半白跑。
 * 现在离开页面照跑，回来接着看进度、照常能停；结果本来就逐条落库，页面不在也不丢。
 *
 * 用户启动时同步请求 [SourceCheckService]，让系统知道退到后台仍在抓取数据。
 * 队列只活在进程里，强行停止后保留已落库的结果，不自动重跑。
 * 选项也放在这里：一次会话里改过的关键词、超时，下次进页还在。
 */
class SourceChecker(
    private val context: Context,
    private val sourceRepo: BookSourceRepository,
    private val netBookRepo: NetBookRepository,
    private val engine: BookSourceEngine,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activityManager = context.getSystemService(ActivityManager::class.java)
    private val memoryClassMb: Int = activityManager?.memoryClass ?: 512
    private val lowRamDevice: Boolean = activityManager?.isLowRamDevice == true
    private val totalMemoryMb: Long?

    init {
        val info = ActivityManager.MemoryInfo()
        if (activityManager != null) {
            activityManager.getMemoryInfo(info)
            totalMemoryMb = (info.totalMem / (1024L * 1024L)).takeIf { it > 0 }
        } else {
            totalMemoryMb = null
        }
    }

    /** lowMemory 是系统当前状态，每轮开始前重新读取，避免上轮缓存的状态决定本轮并发。 */
    private fun isSystemLowMemory(): Boolean {
        val manager = activityManager ?: return false
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return info.lowMemory
    }

    private val _progress = MutableStateFlow<CheckProgress?>(null)
    /** 校验进度；null = 没在校验 */
    val progress: StateFlow<CheckProgress?> = _progress.asStateFlow()

    private val _options = MutableStateFlow(CheckOptions())
    val options: StateFlow<CheckOptions> = _options.asStateFlow()

    fun setOptions(o: CheckOptions) {
        _options.value = o
    }

    private val _finished = MutableSharedFlow<String>(extraBufferCapacity = 1)
    /** 校验总结与服务异常提示。页面不在时结果仍逐条落库。 */
    val finished: SharedFlow<String> = _finished

    /** 当前这一轮。只有它能写 [_progress]：停了再立刻重开时，旧那轮还在收尾，别让它把新一轮的进度清掉 */
    private var job: Job? = null

    @Synchronized
    fun cancel(reason: String = "user") {
        val current = _progress.value ?: return
        UsageLog.event("source.check.stop", "reason" to reason, "done" to current.done, "total" to current.total)
        job?.cancel()
        job = null
        _progress.value = null
        if (reason == "timeout") {
            _finished.tryEmit("已达到系统后台运行时限，已保存 ${current.done} 个来源的校验结果")
        }
    }

    internal fun foregroundUnavailable(error: RuntimeException) {
        UsageLog.event("source.check.foreground_failed", "error" to error.javaClass.simpleName)
        _finished.tryEmit("后台校验服务无法启动，请保持应用在前台")
    }

    /**
     * 校验书源：跑真实的 搜索 → 详情 → 目录 → 正文 冒烟。
     *
     * 只校验搜索是不够的 —— 「搜得到但读不了」的书源一样是废的，那正是最常见的坏法。
     * 结果**落库**：几百个源校验一轮好几分钟，只存内存的话退出页面就没了，
     * 用户根本没机会拿它做后续处理（筛选失效、按响应速度排序、批量禁用）。
     *
     * @return false = 上一轮还在跑，这次没开
     */
    @Synchronized
    fun start(targets: List<String>): Boolean {
        if (job?.isActive == true) return false
        val uniqueTargets = uniqueSourceCheckTargets(targets)
        if (uniqueTargets.isEmpty()) return true
        val opts = _options.value
        val runId = SystemClock.elapsedRealtimeNanos()
        val lowMemory = isSystemLowMemory()
        val processorCount = Runtime.getRuntime().availableProcessors()
        val workerCount = sourceCheckWorkerCount(
            targetCount = uniqueTargets.size,
            memoryClassMb = memoryClassMb,
            lowRamDevice = lowRamDevice,
            totalMemoryMb = totalMemoryMb,
            availableProcessors = processorCount,
            lowMemory = lowMemory,
        )
        _progress.value = CheckProgress(runId, 0, uniqueTargets.size, workerCount, pending = uniqueTargets.toSet())
        UsageLog.event(
            "source.check.start",
            "total" to uniqueTargets.size,
            "workers" to workerCount,
            "memory_class_mb" to memoryClassMb,
            "physical_memory_mb" to (totalMemoryMb ?: 0L),
            "processors" to processorCount,
            "low_memory" to lowMemory,
        )
        // LAZY：先把 job 记好再开跑，协程里拿它跟自己比才有意义
        val run = scope.launch(start = CoroutineStart.LAZY) {
            val self = coroutineContext[Job]
            // 计数和两张名单（正在跑的、还没出结果的）一起改、一起发：后台作用域是多线程的，
            // 分开的几个原子量拼不出一致的一帧（页面上会出现「done 涨了、那一行还在转圈」）
            val lock = this@SourceChecker
            val running = HashSet<String>()
            val pending = HashSet(uniqueTargets)
            val queue = ArrayDeque(uniqueTargets)
            var done = 0
            var bad = 0
            val saveFailed = AtomicInteger()
            fun publishLocked() {
                if (job === self) {
                    _progress.value = CheckProgress(
                        runId, done, uniqueTargets.size, workerCount, bad, running.toSet(), pending.toSet(),
                    )
                }
            }
            try {
                coroutineScope {
                    repeat(workerCount) {
                        launch {
                            while (true) {
                                val id = synchronized(queue) { queue.pollFirst() } ?: break
                                var check: SourceCheck? = null
                                try {
                                    synchronized(lock) {
                                        running += id
                                        publishLocked()
                                    }
                                    val result = safeCheckOne(id, opts)
                                    check = result
                                    try {
                                        sourceRepo.saveCheck(id, result.ok, result.message, result.respondMs)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        saveFailed.incrementAndGet()
                                        UsageLog.event(
                                            "source.check.save_failed",
                                            "error" to e.javaClass.simpleName,
                                        )
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    // 单源异常只能判该源失败，不能取消整轮校验。
                                    check = SourceCheck(false, "来源检验出错", respondMs = -1)
                                    UsageLog.event(
                                        "source.check.item_failed",
                                        "error" to e.javaClass.simpleName,
                                    )
                                } finally {
                                    synchronized(lock) {
                                        running -= id
                                        check?.let { result ->
                                            pending -= id
                                            done++
                                            if (!result.ok) bad++
                                        }
                                        publishLocked()
                                    }
                                }
                            }
                        }
                    }
                }
                // 按这一轮的实际结果计数：从前数的是列表流里的 checkStatus，最后几条 saveCheck
                // 还没回流到 sources 时就少算了失效数
                synchronized(lock) {
                    if (job === self) {
                        UsageLog.event(
                            "source.check.end",
                            "total" to done,
                            "failed" to bad,
                            "saveFailed" to saveFailed.get(),
                        )
                        val savedSuffix = if (saveFailed.get() == 0) "" else "，${saveFailed.get()} 个结果未保存"
                        _finished.tryEmit("校验完成：可用 ${uniqueTargets.size - bad}，失效 $bad$savedSuffix")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                // 内存已经不足时不能把它当成普通单源失败继续调度，否则下一源很可能再次分配失败。
                // 让这一轮安全结束并保留已经落库的结果，避免 Error 逃出根协程导致进程崩溃。
                UsageLog.event("source.check.oom", "done" to done)
                if (job === self) _finished.tryEmit("校验因内存不足中断，已保存 $done 个来源的结果")
            } catch (e: StackOverflowError) {
                UsageLog.event("source.check.stack_overflow", "done" to done)
                if (job === self) _finished.tryEmit("校验规则递归过深，已保存 $done 个来源的结果")
            } catch (e: Exception) {
                // 调度层异常也不能成为未处理的根协程异常，已完成结果仍然保留。
                UsageLog.event("source.check.error", "error" to e.javaClass.simpleName, "done" to done)
                if (job === self) _finished.tryEmit("校验中断，已保存 $done 个来源的结果")
            } finally {
                synchronized(lock) {
                    if (job === self) _progress.value = null
                }
            }
        }
        job = run
        try {
            context.startForegroundService(Intent(context, SourceCheckService::class.java))
        } catch (e: RuntimeException) {
            foregroundUnavailable(e)
        }
        run.start()
        return true
    }

    private suspend fun safeCheckOne(id: String, opts: CheckOptions): SourceCheck = isolateSourceCheck(
        block = {
            withSourceFetchBudget(SourceFetchBudgets.validation) {
                var attempt = 0
                var result = checkOne(id, opts)
                while (!result.ok && result.retryable && attempt < SOURCE_CHECK_MAX_TRANSIENT_RETRIES) {
                    attempt++
                    UsageLog.event("source.check.retry", "attempt" to attempt)
                    delay(SOURCE_CHECK_RETRY_DELAY_MS)
                    result = checkOne(id, opts)
                }
                result.copy(retryable = false)
            }
        },
        fallback = { e ->
            UsageLog.event("source.check.item_failed", "error" to e.javaClass.simpleName)
            SourceCheck(false, "来源规则出错", respondMs = -1)
        },
    )

    /**
     * 校验一个书源。两处刻意放宽，从前它们会把好书源判死：
     * 1. 只探第一章。可第一章常常是「作品相关」「防盗公告」这类没有正文的东西 ——
     *    正文抓不到不是书源坏了。所以再探一章中间的，两章都空才判失败。
     * 2. 要求正文 ≥100 字，否则失败。短章节（序章、过渡章）本来就不到 100 字。
     *    现在只要**非空**就算通过，偏短则照常可用、附带提示。
     */
    private suspend fun checkOne(id: String, opts: CheckOptions): SourceCheck {
        val rule = sourceRepo.getRule(id) ?: return SourceCheck(false, "来源规则损坏")
        if (rule.search == null) {
            // 「新建书源」生成的源连发现页也没有：说「仅发现页」就是错的，用户会去发现页里找它
            val what = if (rule.explore.isEmpty()) "无搜索规则，按网址加书" else "仅发现页"
            // 耗时记 -1（没测）而不是 0：从前的 0 让「按响应速度」把这些搜不了的源排在了最前面
            return SourceCheck(true, "$what${CheckMessages.SEARCH_SKIPPED}", respondMs = -1)
        }
        val startedAt = System.currentTimeMillis()
        // 走到哪一步了：失败原因前面写上它（「详情页被拒」「正文超时」）。超时是外层 withTimeout 掐断的，
        // 掐断时停在哪一步也只有靠它知道
        var step = CheckStep.SEARCH
        // 来源自己指定了校验词就用它（同阅读的 getCheckKeyword：来源的优先于校验设置里的）：
        // 只收某一类书、按分类名搜的站，拿通用的词去搜必然「搜索无结果」，好好的源被判失效
        val keyword = rule.search?.checkKeyWord?.trim()?.takeIf { it.isNotEmpty() } ?: opts.keyword
        return runCatching {
            withTimeout(opts.timeoutMs) {
                val hit = engine.search(rule, keyword).items.firstOrNull()
                    ?: throw CheckFailed("搜索无结果")
                if (!opts.checkDetail && !opts.checkToc && !opts.checkContent) {
                    return@withTimeout ok(chars = -1, startedAt)
                }

                step = CheckStep.DETAIL
                val (detail, toc) = netBookRepo.fetchDetailAndToc(
                    rule, hit.bookUrl, hit.variables, trackReadHealth = false, validation = true,
                ) {
                    step = CheckStep.TOC
                }
                if (!opts.checkToc && !opts.checkContent) return@withTimeout ok(chars = -1, startedAt)
                if (toc.isEmpty()) throw CheckFailed("目录为空")
                if (!opts.checkContent) return@withTimeout ok(chars = -1, startedAt)

                step = CheckStep.CONTENT
                val probes = listOfNotNull(
                    toc.first(),
                    toc.getOrNull(toc.size / 2).takeIf { toc.size > 1 },
                )
                // 正文探测只需要识别附近的章节地址，没必要把超大目录的所有 URL 再复制进 HashSet。
                val urls = HashSet<String>(MAX_VALIDATION_CHAPTER_URLS + probes.size).apply {
                    toc.asSequence().take(MAX_VALIDATION_CHAPTER_URLS).forEach { add(it.url) }
                    probes.forEach { add(it.url) }
                }
                var best = 0
                var lastError: Throwable? = null
                for (chapter in probes) {
                    val chars = runCatching {
                        engine.getContent(
                            rule, chapter.url, urls, chapter.variable,
                            chapterTitle = chapter.title, chapterIndex = chapter.index,
                            bookUrl = hit.bookUrl, bookTitle = detail.title.ifBlank { hit.title },
                            variables = detail.variables,
                        )
                            .elements
                            .filterIsInstance<ContentElement.Paragraph>()
                            .sumOf { it.text.length }
                    }.getOrElse {
                        // 取消（含外层 withTimeout 到点）必须放出去给外层那段判定：吞在这里的话，
                        // 超时的源会被写成「正文为空」而不是超时，用户取消校验也会被记成失效。
                        if (it is CancellationException) throw it
                        lastError = it
                        0
                    }
                    if (chars > best) best = chars
                    if (best >= SHORT_CONTENT_CHARS) break
                }
                // 两章都抓不到：有报错就拿报错归类（「正文被拒」「正文超时」），没报错才是真的空
                if (best == 0) throw (lastError ?: CheckFailed("正文为空"))
                ok(best, startedAt)
            }
        }.getOrElse {
            // 用户点「取消校验」时，在飞的这些源抛的是 CancellationException。把它当成判定结果
            // 记下来的话，一次取消就能把几十个好书源写成"失效"，而校验一轮要好几分钟、
            // 结果又是落库的 —— 用户得重跑一遍才能洗掉。取消不是判定结果，原样抛出去。
            // 但 withTimeout 的 TimeoutCancellationException 是判定结果（这个源太慢），要留下。
            if (it is CancellationException && it !is TimeoutCancellationException) throw it
            // 从前存的是异常原文截 60 字（「Timed out waiting for 60000 ms」「HTTP 403: https://…」），
            // 现在归类说人话、带上哪一步，见 CheckMessages
            val message = if (it is CheckFailed) it.message.orEmpty() else CheckMessages.failure(step, it)
            SourceCheck(
                false,
                message,
                System.currentTimeMillis() - startedAt,
                retryable = when {
                    it is TimeoutCancellationException -> false
                    it is CheckFailed -> CheckMessages.isRetryableValidationMiss(it.message.orEmpty())
                    else -> CheckMessages.isTransient(it)
                },
            )
        }
    }

    /**
     * 章数不再记：那是拿关键词随手搜到的第一本书的章数，跟书源好坏无关。
     * [chars] 是探到的正文字数，-1 = 没校验正文。
     */
    private fun ok(chars: Int, startedAt: Long): SourceCheck {
        val ms = System.currentTimeMillis() - startedAt
        return SourceCheck(true, CheckMessages.ok(ms, shortContent = chars in 1 until SHORT_CONTENT_CHARS), ms)
    }

    /** 校验自己下的结论（搜索无结果、目录为空、正文为空）：原样当失败原因，不再归类、不加步骤 */
    private class CheckFailed(message: String) : Exception(message)

    private companion object {
        /** 正文探测的地址集合上限，避免异常大目录再复制一份完整 URL 集合。 */
        const val MAX_VALIDATION_CHAPTER_URLS = 512
        /** 低于此字数只提示"正文偏短"，不判失败 —— 序章、过渡章本来就短 */
        const val SHORT_CONTENT_CHARS = 100
    }
}
