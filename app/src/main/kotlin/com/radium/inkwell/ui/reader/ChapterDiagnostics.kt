package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.source.ChapterPurifiedException
import com.radium.inkwell.core.source.EmptyChapterException
import com.radium.inkwell.core.source.PurifyRuleExport
import com.radium.inkwell.core.source.PurifyTimeoutException
import com.radium.inkwell.core.source.SourceException
import com.radium.inkwell.core.source.SourceHttpClient.HttpStatusException
import com.radium.inkwell.core.source.SourceLoginException
import com.radium.inkwell.core.source.UnsupportedRuleException
import com.radium.inkwell.util.UsageLog
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import kotlinx.coroutines.TimeoutCancellationException

internal val chapterLoadSequence = AtomicInteger()

internal class MissingReadingSourceException : IllegalStateException("来源不存在，请换源后阅读")

/** 记录最终删空。朗读继续沿用空章处理，静态页删空后渲染回退成功无需记录。 */
internal fun tracePurifyDeletion(
    error: Throwable,
    bookRef: String,
    chapter: Int,
    operation: String,
    loadId: Int? = null,
    switchId: Int? = null,
    batchId: Int? = null,
) {
    val failure = generateSequence(error) { it.cause }.take(8).filterIsInstance<ChapterPurifiedException>()
        .firstOrNull() ?: return
    // 多次删空时按执行顺序只记首次和最终一次，每条不超过 UsageLog 的 12 个字段。
    for (deletion in listOf(failure.firstDeletion, failure.lastDeletion).distinct()) {
        val origin = deletion?.origin
        UsageLog.event(
            "reader.chapter.purify.empty",
            "book" to bookRef, "chapter" to chapter,
            when {
                batchId != null -> "batch_id" to batchId
                switchId != null -> "switch_id" to switchId
                else -> "load_id" to loadId
            }, "operation" to operation,
            "stage" to failure.stage.name.lowercase(), "rule_scope" to origin?.scope?.name?.lowercase(),
            "rule_step" to deletion?.step, "rule_count" to failure.ruleCount, "rule_row" to origin?.row,
            "rule_ref" to origin?.let { UsageLog.ruleReference(PurifyRuleExport.legadoId(it.id)) },
            "chars_before" to deletion?.before, "chars_after" to deletion?.after,
        )
    }
}

/** 与搜索诊断一样穿透有限层包装。只记录稳定类别和 HTTP 状态码，不记录异常文案或混淆类名。 */
internal fun chapterFailureCategory(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    val http = causes.filterIsInstance<HttpStatusException>().firstOrNull()
    return when {
        causes.any { it is MissingReadingSourceException } -> "source_missing"
        http != null -> if (http.code in 100..599) "http_${http.code}" else "http"
        causes.any { it is ContentTimeoutException } -> "chapter_timeout"
        causes.any { it is SocketTimeoutException } -> "network_timeout"
        causes.any { it is TimeoutCancellationException } -> "timeout"
        causes.any { it is UnknownHostException || it is SocketException || it is SSLException } -> "network"
        causes.any { it is ChapterPurifiedException } -> "user_purified"
        causes.any { it is EmptyChapterException } -> "empty_chapter"
        causes.any { it is ImageOnlyChapterException } -> "image_only"
        causes.any { it is PurifyTimeoutException } -> "purify_timeout"
        causes.any { it is SourceLoginException } -> "source_login"
        causes.any { it is SourceException || it is UnsupportedRuleException } -> "source_rule"
        causes.any { it is IOException } -> "io"
        else -> "other"
    }
}
