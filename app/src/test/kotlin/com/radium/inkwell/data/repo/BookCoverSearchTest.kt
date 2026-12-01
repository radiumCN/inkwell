package com.radium.inkwell.data.repo

import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.source.BookSourceRule
import com.radium.inkwell.core.source.SourceHttpClient
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BookCoverSearchTest {
    @Test
    fun `finds covers from search and detail without opening a directory`() = runBlocking {
        val requests = ConcurrentLinkedQueue<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            requests += path
            val body = when (path) {
                "/direct-search" -> """
                    <article><a href='/direct'>《山风》</a><span>张三</span><img src='/direct.jpg'></article>
                    <article><a href='/other'>山风</a><span>别人</span><img src='/other.jpg'></article>
                """.trimIndent()
                "/detail-search" -> "<article><a href='/detail'>山风</a><span>张三</span></article>"
                "/detail" -> "<h1>山风</h1><img src='/detail.jpg'>"
                else -> error("Unexpected request: $path")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody()).build()
        }.build()
        val engine = BookSourceEngine(SourceHttpClient(client))
        val results = mutableListOf<CoverCandidate>()
        searchBookCovers(engine, listOf(rule("direct"), rule("detail")), "山风", "张三") { results += it }
        assertEquals(setOf("/direct-search", "/detail-search", "/detail"), requests.toSet())
        assertEquals(
            setOf("direct" to "$ORIGIN/direct.jpg", "detail" to "$ORIGIN/detail.jpg"),
            results.map { it.sourceName to it.url }.toSet(),
        )
    }

    @Test
    fun `image candidates only accept HTTP addresses without embedded credentials`() {
        assertEquals("$ORIGIN/cover.png", coverHttpUrl(" $ORIGIN/cover.png "))
        assertNull(coverHttpUrl("file:///private/book.png"))
        assertNull(coverHttpUrl("https://example:password@library.example.test/cover.png"))
    }

    private fun rule(id: String) = BookSourceRule.fromJson(
        """
        {"format":"inkwell.book-source","schemaVersion":1,"id":"test.cover.$id","revision":1,
        "name":"$id","baseUrl":"$ORIGIN/",
        "search":{"request":{"url":"/$id-search","query":{"q":"{{keyword}}"}},"list":{"css":"article"},
        "fields":{"title":{"css":"a"},"url":{"css":"a","attr":"href"},
        "author":{"css":"span"},"coverUrl":{"css":"img","attr":"src"}}},
        "detail":{"fields":{"title":{"css":"h1"},"coverUrl":{"css":"img","attr":"src"}}},
        "toc":{"list":{"css":"li"},"fields":{"title":{"css":"a"},"url":{"css":"a","attr":"href"}}},
        "content":{"body":{"css":"main","read":"html"}}}
        """.trimIndent(),
    )

    private companion object {
        const val ORIGIN = "https://library.example.test"
    }
}
