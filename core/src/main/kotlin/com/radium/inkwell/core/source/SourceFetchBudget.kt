package com.radium.inkwell.core.source

import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withContext

/**
 * Per-operation response limits. Normal reading keeps the regular HTTP budget,
 * while bulk source validation uses a smaller budget so several rule pages do
 * not retain large byte arrays and parsed strings at the same time.
 */
data class SourceFetchBudget(val maxBodyBytes: Long)

object SourceFetchBudgets {
    /** Four MiB is enough for a validation page and leaves room for parsing copies. */
    val validation = SourceFetchBudget(4L * 1024 * 1024)
}

/** Limits used by bulk source validation so one broken source cannot retain an
 * unbounded directory while several checks are in flight. */
data class SourceTocLimits(
    val maxPages: Int,
    val maxChapters: Int,
    val maxConcurrency: Int,
    /** 校验只需要有效的章节样本，正常阅读仍需完整目录。 */
    val allowPartialToc: Boolean = false,
)

object SourceValidationLimits {
    val toc = SourceTocLimits(maxPages = 32, maxChapters = 512, maxConcurrency = 1, allowPartialToc = true)
}

class SourceFetchBudgetContext(val budget: SourceFetchBudget) : CoroutineContext.Element {
    companion object Key : CoroutineContext.Key<SourceFetchBudgetContext>

    override val key: CoroutineContext.Key<SourceFetchBudgetContext> get() = Key
}

suspend fun <T> withSourceFetchBudget(
    budget: SourceFetchBudget,
    block: suspend () -> T,
): T = withContext(SourceFetchBudgetContext(budget)) { block() }
