package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.source.EmptyChapterException
import com.radium.inkwell.core.source.ChapterPurifiedException
import com.radium.inkwell.core.source.PurifyTimeoutException
import com.radium.inkwell.core.source.SourceException
import com.radium.inkwell.core.source.SourceHttpClient.HttpStatusException
import com.radium.inkwell.core.source.SourceLoginException
import com.radium.inkwell.core.source.UnsupportedRuleException
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.TimeoutCancellationException

/** 与搜索诊断一样穿透有限层包装。只记录稳定类别和 HTTP 状态码，不记录异常文案或混淆类名。 */
internal fun chapterFailureCategory(error: Throwable): String {
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    val http = causes.filterIsInstance<HttpStatusException>().firstOrNull()
    return when {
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
