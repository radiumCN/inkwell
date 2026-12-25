package com.radium.inkwell.update

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ServerUpdateCheckerTest {

    private lateinit var server: MockWebServer
    private lateinit var checker: ServerUpdateChecker

    @BeforeTest
    fun setUp() {
        server = MockWebServer().also { it.start() }
        checker = ServerUpdateChecker(OkHttpClient(), server.url("/").toString().removeSuffix("/"))
    }

    @AfterTest
    fun tearDown() = server.shutdown()

    private val body = """
        {"channel":"beta","version":"v0.1.0-beta.63","name":"v0.1.0-beta.63",
         "notes":"changelog here","published_at":"x","synced_at":"y","has_update":true,
         "asset":{"filename":"inkwell-v0.1.0-beta.63.apk","size":10012181,
                  "sha256":"ccb8eb91","content_type":"application/vnd.android.package-archive",
                  "download_url":"https://book-server.skylark.run/api/v1/download/beta",
                  "source_url":"https://github.com/radiumCN/inkwell/releases/tag/x"}}
    """.trimIndent()

    @Test
    fun `has_update true returns Available with directInstall, and sends v-prefixed current`() = runBlocking {
        server.enqueue(MockResponse().setBody(body))
        val avail = assertIs<CheckResult.Available>(checker.check(UpdateChannel.BETA, "0.1.0-beta.62"))
        assertEquals("0.1.0-beta.63", avail.info.latestVersion)
        assertTrue(avail.info.isPrerelease)
        assertEquals("ccb8eb91", avail.info.directInstall?.sha256)
        assertEquals(10012181L, avail.info.directInstall?.size)
        // ⚠️ current 必须补 v 前缀，渠道映射到 /beta
        assertEquals("/api/v1/update/beta?current=v0.1.0-beta.62", server.takeRequest().path)
    }

    /**
     * 服务端按 tag 字符串比，不相等就回 has_update=true。装着更新的版本时不能被「升级」回旧版：
     * 0.1.0-beta.63 比 0.1.0 旧（versionCode 100063 < 100999），推过去只会白下一个装不上的包。
     */
    @Test
    fun `has_update true but not newer is UpToDate`() {
        server.enqueue(MockResponse().setBody(body))
        runBlocking {
            assertIs<CheckResult.UpToDate>(checker.check(UpdateChannel.BETA, "0.1.0"))
        }
    }

    // 用块体（返回 Unit）：assertIs 会返回值，若做表达式体的末句会让 @Test 方法非 void，JUnit 拒收
    @Test
    fun `has_update false returns UpToDate`() {
        server.enqueue(MockResponse().setBody(body.replace("\"has_update\":true", "\"has_update\":false")))
        runBlocking {
            assertIs<CheckResult.UpToDate>(checker.check(UpdateChannel.BETA, "0.1.0-beta.63"))
        }
    }

    @Test
    fun `404 channel treated as UpToDate not error`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"no release for channel"}"""))
        assertIs<CheckResult.UpToDate>(checker.check(UpdateChannel.STABLE, "0.1.0"))
        assertEquals("/api/v1/update/stable?current=v0.1.0", server.takeRequest().path)
    }

    @Test
    fun `parses server changelog and truncation flag`() = runBlocking {
        val withChangelog = """
            {"channel":"beta","version":"v0.6.9-beta.5","name":"v0.6.9-beta.5",
             "notes":"更新内容\n\n修复：WebP","published_at":"2026-12-21T02:28:11Z","synced_at":"y","has_update":true,
             "changelog":[
               {"version":"v0.6.9-beta.5","prerelease":true,"notes":"更新内容\n\n修复：WebP","published_at":"2026-12-21T02:28:11Z"},
               {"version":"v0.6.9-beta.4","prerelease":true,"notes":"更新内容\n\n修复：朗读","published_at":"2026-12-21T01:16:21Z"}
             ],
             "changelog_truncated":true,
             "asset":{"filename":"inkwell-v0.6.9-beta.5.apk","size":10012181,
                      "sha256":"ccb8eb91","content_type":"application/vnd.android.package-archive",
                      "download_url":"https://book-server.skylark.run/api/v1/download/beta",
                      "source_url":"https://github.com/radiumCN/inkwell/releases/tag/x"}}
        """.trimIndent()
        server.enqueue(MockResponse().setBody(withChangelog))
        val avail = assertIs<CheckResult.Available>(checker.check(UpdateChannel.BETA, "0.6.9-beta.1"))
        assertEquals(listOf("0.6.9-beta.5", "0.6.9-beta.4"), avail.info.changelog.map { it.version })
        assertEquals("2026-12-21T02:28:11Z", avail.info.changelog.first().publishedAt)
        assertTrue(avail.info.changelogTruncated)
    }
}
