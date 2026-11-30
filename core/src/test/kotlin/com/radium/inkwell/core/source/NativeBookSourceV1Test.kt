package com.radium.inkwell.core.source

import com.radium.inkwell.core.model.ContentElement
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeBookSourceV1Test {
    @Test fun html() = replay("html", "https://library.example.test")

    @Test fun catalog() = replay("catalog", "https://catalog.example.test")

    @Test fun portableLegadoImport() = assertPortable("portable-import")

    @Test fun portableCommonLegadoImport() = assertPortable("portable-common")

    @Test fun portablePopularLegadoImport() = assertPortable("portable-popular")

    @Test fun portableOptionLegadoImport() = assertPortable("portable-options")

    @Test fun portableHtmlAllLegadoImport() = assertPortable("portable-html-all")

    @Test fun portableRewritesLegadoImport() = assertPortable("portable-rewrites")

    @Test fun portableRewritesReplay() = runBlocking {
        val sample = fixture("portable-rewrites")
        val pages = sample.getValue("pages").jsonObject
        for (converted in listOf(false, true)) MockWebServer().use { server ->
            server.start()
            val origin = server.url("/").toString().trimEnd('/')
            val raw = Json.parseToJsonElement(sample.getValue("source").toString()
                .replace("https://portable-rewrites.example.test", origin)).jsonObject
            val legacy = BookSourceRule.fromJson(raw.toString())
            val source = if (converted) assertNotNull(PortableSourceImport.convert(raw, legacy)) else legacy
            val expectedPaths = listOf("/find", "/book", "/toc", "/c/1")
            for (path in expectedPaths) server.enqueue(MockResponse().setBody(pages.text(path)))
            val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
            val search = engine.search(source, "样书 A&B", 2)
            assertEquals(listOf("样书", "另一本"), search.items.map { it.title })
            assertEquals(listOf("$origin/assets/27.png", null), search.items.map { it.coverUrl })
            val detail = engine.getDetail(source, search.items.first().bookUrl)
            val chapters = engine.getToc(source, detail.tocUrl)
            assertEquals(listOf("第一章", "第二章"), chapters.map { it.title })
            val content = engine.getContent(source, chapters.first().url)
            assertEquals(listOf("正文"), content.elements.filterIsInstance<ContentElement.Paragraph>().map { it.text })
            val requests = expectedPaths.map { assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)) }
            assertEquals(expectedPaths, requests.map { it.requestUrl?.encodedPath })
            assertEquals("POST", requests.first().method)
            assertEquals("fields=title%2Cauthor&q=%E6%A0%B7%E4%B9%A6%20A%26B&page=2", requests.first().body.readUtf8())
        }
    }

    @Test fun portableHtmlAllReplay() = runBlocking {
        val sample = fixture("portable-html-all")
        val pages = sample.getValue("pages").jsonObject
        var legacyCovers: List<String?>? = null
        for (converted in listOf(false, true)) MockWebServer().use { server ->
            server.start()
            val origin = server.url("/").toString().trimEnd('/')
            val raw = Json.parseToJsonElement(sample.getValue("source").toString()
                .replace("https://all-html.example.test", origin)).jsonObject
            val legacy = BookSourceRule.fromJson(raw.toString())
            val source = if (converted) assertNotNull(PortableSourceImport.convert(raw, legacy)) else legacy
            val order = listOf("/find", "/book", "/toc/15", "/blank", "/fragment")
            for (path in order) server.enqueue(MockResponse().setBody(pages.text(path)))
            val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
            val books = engine.search(source, "样书", 1).items
            assertEquals(2, books.size)
            assertEquals("$origin/cover/fox.jpg", books.first().coverUrl)
            val covers = books.map { it.coverUrl?.removePrefix(origin) }
            if (converted) assertEquals(legacyCovers, covers) else legacyCovers = covers
            val detail = engine.getDetail(source, books.first().bookUrl)
            assertEquals("甲\n乙", detail.intro)
            assertEquals("$origin/toc/15", detail.tocUrl)
            val chapter = engine.getToc(source, detail.tocUrl).single()
            val content = engine.getContent(source, chapter.url)
            assertEquals(listOf("保留", "丙。"), content.elements.filterIsInstance<ContentElement.Paragraph>().map { it.text })
            assertEquals(order, order.map {
                assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)).requestUrl?.encodedPath
            })
        }
    }

    @Test fun portableOptionReplay() = runBlocking {
        val sample = fixture("portable-options")
        val pages = sample.getValue("pages").jsonObject
        for (converted in listOf(false, true)) MockWebServer().use { server ->
            val requests = ConcurrentLinkedQueue<String>()
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = checkNotNull(request.requestUrl).encodedPath
                    requests += path
                    return pages[path]?.let { MockResponse().setBody(it.jsonPrimitive.content) }
                        ?: MockResponse().setResponseCode(404)
                }
            }
            server.start()
            val origin = server.url("/").toString().trimEnd('/')
            val raw = Json.parseToJsonElement(sample.getValue("source").toString()
                .replace("https://toc-options.example.test", origin)).jsonObject
            val legacy = BookSourceRule.fromJson(raw.toString())
            val source = if (converted) assertNotNull(PortableSourceImport.convert(raw, legacy)) else legacy
            val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
            val book = engine.search(source, "样书", 1).items.single()
            assertEquals("武侠\n连载", book.kind)
            val detail = engine.getDetail(source, book.bookUrl)
            assertEquals("甲\n乙", detail.author)
            val chapters = engine.getToc(source, detail.tocUrl)
            assertEquals(listOf("第一章", "第二章", "第三章"), chapters.map { it.title })
            assertEquals(listOf("甲。"), engine.getContent(source, chapters.first().url)
                .elements.filterIsInstance<ContentElement.Paragraph>().map { it.text })
            assertEquals(pages.keys.plus("/toc/missing").sorted(), requests.toList().sorted())
        }
    }

    @Test fun portablePopularReplay() = runBlocking {
        val sample = fixture("portable-popular")
        val pages = sample.getValue("pages").jsonObject
        var previous: List<ContentElement>? = null
        for (converted in listOf(false, true)) MockWebServer().use { server ->
            server.start()
            val origin = server.url("/").toString().trimEnd('/')
            val input = Json.parseToJsonElement(sample.getValue("source").toString()
                .replace("https://popular.example.test", origin)).jsonObject
            val legacy = BookSourceRule.fromJson(input.toString())
            val source = if (converted) assertNotNull(PortableSourceImport.convert(input, legacy)) else legacy
            server.enqueue(MockResponse().setBody(Buffer().write(pages.text("/search").toByteArray(charset("GBK")))))
            for (path in listOf("/book", "/toc", "/one")) server.enqueue(MockResponse().setBody(pages.text(path)))
            val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
            val result = engine.search(source, "样书 A&B", 2)
            assertTrue(result.hasMore)
            val book = result.items.single()
            assertEquals("样书", book.title)
            assertEquals("武侠\n完结", book.kind)
            assertEquals("$origin/cover.png", book.coverUrl)
            val detail = engine.getDetail(source, book.bookUrl)
            assertEquals("样书", detail.title)
            assertEquals("$origin/toc", detail.tocUrl)
            val chapters = engine.getToc(source, detail.tocUrl)
            assertEquals(listOf("第一章", "第二章"), chapters.map { it.title })
            val body = engine.getContent(source, chapters.first().url).elements
            assertTrue(body.filterIsInstance<ContentElement.Paragraph>().any { "乙。" in it.text && "广告" !in it.text })
            previous?.let { assertEquals(it, body) }
            previous = body
            val request = assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("POST", request.method)
            assertEquals("/search?mode=novel", request.path)
            assertEquals("searchkey=%D1%F9%CA%E9%20A%26B&page=2", request.body.readUtf8())
            assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("application/x-www-form-urlencoded"))
        }
    }

    @Test fun portableCommonReplay() = runBlocking {
        val sample = fixture("portable-common")
        val pages = sample.getValue("pages").jsonObject
        for (lines in listOf(false, true)) for (convert in listOf(false, true)) MockWebServer().use { server ->
            server.start()
            val origin = server.url("/").toString().trimEnd('/')
            val fixture = Json.parseToJsonElement(sample.getValue("source").toString()
                .replace("https://expanded.example.test", origin)).jsonObject
            val input = if (lines) JsonObject(fixture + ("exploreUrl" to JsonPrimitive(sample.text("exploreLines")))) else fixture
            val legacy = BookSourceRule.fromJson(input.toString())
            val source = if (convert) assertNotNull(PortableSourceImport.convert(input, legacy)) else legacy
            for (path in listOf("/search/2", "/new/2.html", "/genre/3", "/book", "/toc", "/one")) {
                server.enqueue(MockResponse().setBody(pages.text(path)))
            }
            val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
            val search = engine.search(source, "样书", 2)
            val item = search.items.single()
            assertEquals("终章", item.latestChapter)
            assertEquals("10万字", item.wordCount)
            assertEquals("样书", source.search?.checkKeyWord)
            assertTrue(search.hasMore)
            assertEquals(listOf("新书", "分区"), source.explore.map { it.name })
            for ((index, page) in listOf(2, 3).withIndex()) {
                val explored = engine.explore(source, index, page)
                assertTrue(explored.hasMore)
                assertEquals(item.bookUrl, explored.items.single().bookUrl)
            }
            val detail = engine.getDetail(source, item.bookUrl)
            val chapters = engine.getToc(source, detail.tocUrl)
            assertEquals(listOf("第一章", "第二章"), chapters.map { it.title })
            assertEquals(listOf("甲。", "乙。"), engine.getContent(source, chapters.first().url)
                .elements.filterIsInstance<ContentElement.Paragraph>().map { it.text })
            val request = assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/search/2", request.requestUrl?.encodedPath)
            assertEquals("样书", request.requestUrl?.queryParameter("kw"))
            assertEquals("zh-CN", request.getHeader("Accept-Language"))
            assertEquals("$origin/library/catalog.html", request.getHeader("Referer"))
            assertEquals(SourceHttpClient.LEGADO_UA, request.getHeader("User-Agent"))
            assertEquals("/new/2.html", assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)).path)
            assertEquals("/genre/3", assertNotNull(server.takeRequest(1, TimeUnit.SECONDS)).path)
        }
    }

    private fun assertPortable(name: String) {
        val sample = fixture(name)
        val input = sample.getValue("source").jsonObject
        val legacy = BookSourceRule.fromJson(input.toString())
        val source = assertNotNull(PortableSourceImport.convert(input, legacy))
        assertEquals(sample.getValue("expected"), Json.parseToJsonElement(source.toJson()))
        assertEquals(legacy.group, source.group)
        assertEquals(legacy.enabled, source.enabled)
        for (entry in sample.getValue("fallback").jsonArray) {
            val fallback = JsonObject(input + entry.jsonObject)
            assertNull(PortableSourceImport.convert(fallback, BookSourceRule.fromJson(fallback.toString())), "$entry")
        }
    }

    @Test fun rejectsInvalidRules() {
        val cases = fixture("rejected")
        val base = cases.getValue("base").jsonObject
        assertTrue(BookSourceRule.fromJson(base.toString()).usesNativeRules)
        for (entry in cases.getValue("cases").jsonArray.map { it.jsonObject }) {
            val excluded = entry["remove"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }.toSet()
            val source = buildJsonObject {
                base.filterKeys { it !in excluded }.forEach { (k, v) -> put(k, v) }
                entry["set"]?.jsonObject.orEmpty().forEach { (k, v) -> put(k, v) }
            }
            assertFails(entry.text("id")) { BookSourceRule.fromJson(source.toString()) }
        }
    }

    private fun replay(name: String, host: String) = runBlocking {
        for (entry in fixture(name).getValue("cases").jsonArray) {
            MockWebServer().use { server ->
                server.start()
                val origin = server.url("/").toString().trimEnd('/')
                val rule = BookSourceRule.fromJson(fixture(name).getValue("source").toString().replace(host, origin))
                assertTrue(rule.id.startsWith(NATIVE_SOURCE_ID_PREFIX))
                assertEquals(1L, rule.nativeRevision)
                assertEquals(Json.parseToJsonElement(rule.toJson()), Json.parseToJsonElement(rule.toJson().let {
                    BookSourceRule.fromJson(it).toJson()
                }))
                val example = Json.parseToJsonElement(entry.toString().replace(host, origin)).jsonObject
                val exchanges = example.getValue("exchanges").jsonArray.map { it.jsonObject }
                for (exchange in exchanges) {
                    val reply = exchange.getValue("response").jsonObject
                    val response = MockResponse().setResponseCode(reply["status"]?.jsonPrimitive?.int ?: 200)
                    reply["headers"]?.jsonObject.orEmpty().forEach { (key, value) ->
                        response.setHeader(key, value.jsonPrimitive.content)
                    }
                    server.enqueue(response.setBody(reply["body"]?.jsonPrimitive?.content.orEmpty()))
                }
                val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
                val input = example.getValue("input").jsonObject
                val expected = example.getValue("expected").jsonObject
                when (example.text("operation")) {
                    "search" -> {
                        val found = linkedMapOf<String, SearchResult>()
                        for (page in 1..exchanges.size) {
                            val result = engine.search(rule, input.text("keyword"), page)
                            val new = result.items.count { found.putIfAbsent(it.bookUrl, it) == null }
                            if (!result.hasMore || new == 0) break
                        }
                        val books = expected.getValue("books").jsonArray.map { it.jsonObject }
                        assertEquals(books.map { it.text("url") }, found.keys.toList())
                        assertEquals(books.map { it.text("title") }, found.values.map { it.title })
                        assertEquals(books.map { it["author"]?.jsonPrimitive?.content }, found.values.map { it.author })
                    }
                    "toc" -> {
                        val bookUrl = input.text("bookUrl")
                        val detail = engine.getDetail(rule, bookUrl)
                        expected["detail"]?.jsonObject?.let {
                            assertEquals(it.text("title"), detail.title)
                            assertEquals(it.text("tocUrl"), detail.tocUrl)
                        }
                        val chapters = engine.getToc(rule, detail.tocUrl, bookUrl = bookUrl)
                        val rows = expected.getValue("chapters").jsonArray.map { it.jsonObject }
                        assertEquals(rows.map { it.text("url") to it.text("title") }, chapters.map { it.url to it.title })
                    }
                    "content" -> {
                        val content = engine.getContent(rule, input.text("chapterUrl")).elements
                        val dividers = expected["dividersAt"]?.jsonArray.orEmpty().map { it.jsonPrimitive.int }
                        assertEquals(dividers, content.indices.filter { content[it] == ContentElement.Divider })
                        val actual = content.filterIsInstance<ContentElement.Paragraph>()
                        assertEquals(content.size, actual.size + dividers.size)
                        val paragraphs = expected.getValue("paragraphs").jsonArray.map { it.jsonObject }
                        assertEquals(paragraphs.map { it.text("text") }, actual.map { it.text })
                        actual.zip(paragraphs).forEach { (element, want) ->
                            val images = want.getValue("images").jsonArray.map { it.jsonObject }.map {
                                it.getValue("offsetUtf16").jsonPrimitive.int to it.text("url")
                            }
                            assertEquals(images, element.inlineImages.map { it.offset to it.image.resourceId })
                        }
                    }
                    else -> error("unknown fixture operation")
                }
                for (exchange in exchanges) {
                    val want = exchange.getValue("request").jsonObject
                    val actual = assertNotNull(server.takeRequest(1, TimeUnit.SECONDS))
                    assertEquals(want.text("method"), actual.method)
                    assertEquals(want.text("url"), actual.requestUrl.toString())
                    assertEquals(want["body"]?.jsonPrimitive?.content.orEmpty(), actual.body.readUtf8())
                    want["headers"]?.jsonObject.orEmpty().forEach { (key, value) ->
                        assertEquals(value.jsonPrimitive.content, actual.getHeader(key))
                    }
                }
                assertNull(server.takeRequest(10, TimeUnit.MILLISECONDS))
            }
        }
    }

    private fun fixture(name: String): JsonObject =
        Json.parseToJsonElement(File("../docs/book-source-v1/fixtures/$name.json").readText()).jsonObject

    private fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
}
