package com.radium.inkwell.core.source

import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.webdav.nativeTextHash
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
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeBookSourceV1Test {
    @Test fun html() = replay("html", "https://library.example.test")

    @Test fun catalog() = replay("catalog", "https://catalog.example.test")

    @Test fun aiGenerated() = replay("ai-generated", "https://ai-books.example.test")

    @Test fun samePageDetailAndTocSharesOneResponse() = runBlocking {
        val source = BookSourceRule.fromJson(fixture("html").getValue("source").toString())
        var requests = 0
        val engine = nativeEngine {
            requests++
            "<h1>同页样书</h1><ul class='catalog'><li><a href='c1'>第一章</a></li></ul>"
        }
        val bookUrl = "https://library.example.test/books/title"
        val detail = engine.getDetail(source, bookUrl)
        val chapters = engine.getToc(source, detail.tocUrl, bookUrl)
        assertEquals(2, requests)
        requests = 0
        assertEquals(detail to chapters, engine.getNativeDetailAndToc(source, bookUrl))
        assertEquals(1, requests)
    }

    @Test fun sharedPageFallsBackWhenItContainsNoChapters() = runBlocking {
        val source = BookSourceRule.fromJson(fixture("html").getValue("source").toString())
        var requests = 0
        val engine = nativeEngine {
            requests++
            if (requests == 1) "<h1>同页样书</h1>"
            else "<ul class='catalog'><li><a href='c1'>第一章</a></li></ul>"
        }
        val (detail, chapters) = engine.getNativeDetailAndToc(source, "https://library.example.test/books/title")
        assertEquals("同页样书", detail.title)
        assertEquals(listOf("第一章"), chapters.map { it.title })
        assertEquals(2, requests)
    }

    @Test fun limitReportsUnfetchedTocPagesButAllowsCycleAtLimit() = runBlocking {
        val source = BookSourceRule.fromJson(fixture("html").getValue("source").toString())
        var requests = 0
        var stopAtLimit = false
        val engine = nativeEngine { address ->
            val page = address.substringAfterLast('/').toInt()
            requests++
            val next = if (page == 200 && stopAtLimit) "1#top" else "${page + 1}"
            "<ul class='catalog'><li><a href='/chapter/$page'>第$page 章</a></li></ul><a class='next' href='$next'>下页</a>"
        }
        val url = "https://library.example.test/toc/1"
        val error = assertFailsWith<SourceException> { engine.getToc(source, url) }
        assertTrue(error.message.orEmpty().contains("目录分页超过 200 页"))
        assertEquals(200, requests)
        stopAtLimit = true
        assertEquals(200, engine.getToc(source, url).size)
        assertEquals(400, requests)
    }

    @Test fun limitReportsUnfetchedContentButAllowsNextChapterAtLimit() = runBlocking {
        val source = BookSourceRule.fromJson(fixture("html").getValue("source").toString())
        var requests = 0
        val engine = nativeEngine { address ->
            val page = address.substringAfterLast('/').toInt()
            requests++
            "<main><p>正文 $page</p></main><a class='next' href='${page + 1}'>下页</a>"
        }
        val origin = "https://library.example.test"
        val error = assertFailsWith<SourceException> { engine.getContent(source, "$origin/chapter/1") }
        assertTrue(error.message.orEmpty().contains("正文分页超过 16 页"))
        assertEquals(16, requests)
        val complete = engine.getContent(source, "$origin/chapter/1", setOf("$origin/chapter/17"))
        assertEquals(16, complete.elements.size)
        assertEquals(32, requests)
    }

    @Test fun globalSelectionMatchesSimplifiedTextOnBothSourceFormats() = runBlocking {
        val origin = "https://library.example.test"
        val native = BookSourceRule.fromJson(fixture("html").getValue("source").toString())
        val legacy = BookSourceRule(bookSourceUrl = origin, ruleContent = ContentRuleSet(content = "main@html"))
        val rule = PurifyRule("一双草鞋", "布鞋", isRegex = false, matchSimplified = true)
        val engine = nativeEngine(
            userRules = listOf(rule),
            projectSimplified = { text -> Purifier.TextProjection(text.replace('雙', '双').replace('門', '门')) { it } },
        ) { "<main><p>門前有一雙草鞋。</p></main>" }
        for (source in listOf(legacy, native)) {
            val elements = engine.getContent(source, "$origin/chapter/1").elements
            assertEquals("門前有布鞋。", (elements.single() as ContentElement.Paragraph).text)
        }
    }

    private fun nativeEngine(
        userRules: List<PurifyRule> = emptyList(),
        projectSimplified: ((String) -> Purifier.TextProjection)? = null,
        body: (String) -> String,
    ): BookSourceEngine {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body(request.url.toString()).toResponseBody()).build()
        }.build()
        return BookSourceEngine(
            SourceHttpClient(http),
            globalPurify = { _, _ -> userRules },
            projectSimplified = projectSimplified,
        )
    }

    @Test fun portableLegadoImport() = assertPortable("portable-import")

    @Test fun multiLinkTocStaysLegadoWhileIndexedNextConverts() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val input = fixture("portable-import").getValue("source").jsonObject
            val toc = input.getValue("ruleToc").jsonObject
            val raw = JsonObject(input + mapOf(
                "bookSourceUrl" to JsonPrimitive(server.url("/").toString()),
                "ruleToc" to JsonObject(toc + ("nextTocUrl" to JsonPrimitive("@css:.pages a@href"))),
            ))
            val legacy = BookSourceRule.fromJson(raw.toString())
            assertNull(PortableSourceImport.convert(raw, legacy))

            val pages = mapOf(
                "/toc" to "<ol class='chapter'><li><a href='/c/2'>第二章</a></li></ol>" +
                    "<nav class='pages'><a href='/toc'>当前页</a><a class='next' href='/toc/2'>下一页</a></nav>",
                "/toc/2" to "<ol class='chapter'><li><a href='/c/1'>第一章</a></li></ol>",
            )
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    pages[request.requestUrl?.encodedPath]?.let { MockResponse().setBody(it) }
                        ?: MockResponse().setResponseCode(404)
            }
            val engine = BookSourceEngine(SourceHttpClient(allowPrivateNetwork = true))
            val address = server.url("/toc").toString()
            assertEquals(listOf("第一章", "第二章"), engine.getToc(legacy, address).map { it.title })

            val indexed = JsonObject(raw + ("ruleToc" to toc))
            val indexedLegacy = BookSourceRule.fromJson(indexed.toString())
            val native = assertNotNull(PortableSourceImport.convert(indexed, indexedLegacy))
            assertEquals(engine.getToc(indexedLegacy, address), engine.getToc(native, address))

            val definition = Json.parseToJsonElement(native.toJson()).jsonObject
            val oldNext = JsonObject(mapOf("css" to JsonPrimitive(".pages a"), "attr" to JsonPrimitive("href")))
            val oldToc = JsonObject(definition.getValue("toc").jsonObject + ("next" to oldNext))
            val previous = JsonObject(definition + ("toc" to oldToc))
            val restored = BookSourceRule.fromJson(previous.toString())
            assertEquals(native.id, restored.id)
            assertEquals(listOf("第一章", "第二章"), engine.getToc(restored, address).map { it.title })

            val authored = BookSourceRule.fromJson(JsonObject(previous + ("id" to JsonPrimitive("tests.native-next"))).toString())
            assertEquals(listOf("第二章"), engine.getToc(authored, address).map { it.title })
        }
    }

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
                when (val operation = example.text("operation")) {
                    "search", "discover" -> {
                        val found = linkedMapOf<String, SearchResult>()
                        for (page in 1..exchanges.size) {
                            val result = if (operation == "discover") {
                                engine.explore(rule, input.getValue("index").jsonPrimitive.int, page)
                            } else {
                                engine.search(rule, input.text("keyword"), page)
                            }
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
                        val (detail, chapters) = engine.getNativeDetailAndToc(rule, bookUrl)
                        expected["detail"]?.jsonObject?.let {
                            assertEquals(it.text("title"), detail.title)
                            assertEquals(it.text("tocUrl"), detail.tocUrl)
                        }
                        val rows = expected.getValue("chapters").jsonArray.map { it.jsonObject }
                        assertEquals(rows.indices.toList(), chapters.map { it.index })
                        assertEquals(rows.map { it.text("url") to it.text("title") }, chapters.map { it.url to it.title })
                    }
                    "content" -> {
                        val content = engine.getContent(rule, input.text("chapterUrl")).elements
                        assertEquals(expected.text("textHash"), nativeTextHash(input.text("chapterTitle"), content))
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
