package com.radium.inkwell.data.repo

import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.SearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class CoverCandidate(val url: String, val title: String, val author: String?, val sourceName: String)

internal suspend fun searchBookCovers(
    engine: BookSourceEngine,
    sources: List<BookSourceRule>,
    keyword: String,
    author: String,
    onSourceFinished: (List<CoverCandidate>) -> Unit,
) = coroutineScope {
    val limiter = Semaphore(AutoSourceSwitcher.CONCURRENCY)
    for (source in sources) launch {
        val covers = limiter.withPermit {
            withTimeoutOrNull(COVER_SEARCH_TIMEOUT_MS) {
                sourceCovers(engine, source, keyword, author)
            }.orEmpty()
        }
        ensureActive()
        onSourceFinished(covers)
    }
}

private suspend fun sourceCovers(
    engine: BookSourceEngine,
    source: BookSourceRule,
    keyword: String,
    author: String,
): List<CoverCandidate> {
    val hits = try {
        engine.search(source, keyword).items
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return emptyList()
    }
    val matches = hits.filter { TitleMatch.matches(it.title, keyword) && TitleMatch.authorMatches(it.author, author) }
    fun candidate(hit: SearchResult, url: String) = CoverCandidate(url, hit.title, hit.author, source.name)
    val direct = matches.mapNotNull { hit -> coverHttpUrl(hit.coverUrl)?.let { candidate(hit, it) } }
    if (direct.isNotEmpty()) return direct
    // 有的来源只在详情页给封面。找到一张就交给用户选，不为封面请求目录或正文。
    for (hit in matches) {
        val url = try {
            coverHttpUrl(engine.getDetail(source, hit.bookUrl, hit.variables).coverUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (url != null) return listOf(candidate(hit, url))
    }
    return emptyList()
}

internal fun coverHttpUrl(url: String?): String? = url?.trim()?.toHttpUrlOrNull()
    ?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
    ?.toString()

private const val COVER_SEARCH_TIMEOUT_MS = 15_000L
