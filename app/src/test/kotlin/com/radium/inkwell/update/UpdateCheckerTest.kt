package com.radium.inkwell.update

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class UpdateCheckerTest {

    @Test
    fun `newer versions detected`() {
        assertTrue(UpdateChecker.isNewer("0.2.0", "0.1.0"))
        assertTrue(UpdateChecker.isNewer("1.0.0", "0.9.9"))
        assertTrue(UpdateChecker.isNewer("0.1.1", "0.1.0"))
        assertTrue(UpdateChecker.isNewer("v0.2.0", "0.1.9"))
        assertTrue(UpdateChecker.isNewer("0.1.0.1", "0.1.0"))
    }

    @Test
    fun `equal or older versions ignored`() {
        assertFalse(UpdateChecker.isNewer("0.1.0", "0.1.0"))
        assertFalse(UpdateChecker.isNewer("0.1.0", "0.2.0"))
        assertFalse(UpdateChecker.isNewer("0.9.9", "1.0.0"))
    }

    @Test
    fun `prerelease is older than same release`() {
        // semver：预发布 < 正式版
        assertFalse(UpdateChecker.isNewer("0.2.0-beta.1", "0.2.0"))
        assertTrue(UpdateChecker.isNewer("0.2.0", "0.2.0-beta.1"))
        assertTrue(UpdateChecker.isNewer("0.2.0-beta.1", "0.1.0"))
    }

    @Test
    fun `prerelease identifiers compare segment-wise`() {
        assertTrue(UpdateChecker.isNewer("0.2.0-beta.2", "0.2.0-beta.1"))
        assertTrue(UpdateChecker.isNewer("0.2.0-rc.1", "0.2.0-beta.2"))
        assertTrue(UpdateChecker.isNewer("0.2.0-beta.1", "0.2.0-beta"))
        assertFalse(UpdateChecker.isNewer("0.2.0-beta.1", "0.2.0-beta.1"))
    }

    @Test
    fun `selectChangelog collects intermediate beta releases newest first`() {
        val candidates = listOf(
            ReleaseNoteEntry("0.6.9-beta.5", "b5", isPrerelease = true),
            ReleaseNoteEntry("0.6.9-beta.4", "b4", isPrerelease = true),
            ReleaseNoteEntry("0.6.9-beta.3", "b3", isPrerelease = true),
            ReleaseNoteEntry("0.6.9-beta.2", "b2", isPrerelease = true),
            ReleaseNoteEntry("0.6.9-beta.1", "b1", isPrerelease = true),
        )
        val selected = UpdateChecker.selectChangelog(
            candidates = candidates,
            channel = UpdateChannel.BETA,
            currentVersion = "0.6.9-beta.1",
            latestVersion = "0.6.9-beta.5",
        )
        assertFalse(selected.truncated)
        assertEquals(
            listOf("0.6.9-beta.5", "0.6.9-beta.4", "0.6.9-beta.3", "0.6.9-beta.2"),
            selected.entries.map { it.version },
        )
    }

    @Test
    fun `selectChangelog skips betas covered by a formal release in range and filters stable`() {
        val candidates = listOf(
            ReleaseNoteEntry("0.6.9-beta.2", "0.6.9 b2", isPrerelease = true),
            ReleaseNoteEntry("0.6.9-beta.1", "0.6.9 b1", isPrerelease = true),
            ReleaseNoteEntry("0.6.8", "0.6.8 formal", isPrerelease = false),
            ReleaseNoteEntry("0.6.8-beta.6", "0.6.8 b6", isPrerelease = true),
            ReleaseNoteEntry("0.6.8-beta.4", "0.6.8 b4", isPrerelease = true),
            ReleaseNoteEntry("0.6.7", "0.6.7 formal", isPrerelease = false),
        )
        val betaCross = UpdateChecker.selectChangelog(
            candidates = candidates,
            channel = UpdateChannel.BETA,
            currentVersion = "0.6.8-beta.3",
            latestVersion = "0.6.9-beta.2",
        )
        assertEquals(
            listOf("0.6.9-beta.2", "0.6.9-beta.1", "0.6.8"),
            betaCross.entries.map { it.version },
        )

        val stableCross = UpdateChecker.selectChangelog(
            candidates = candidates,
            channel = UpdateChannel.STABLE,
            currentVersion = "0.6.6",
            latestVersion = "0.6.8",
        )
        assertEquals(listOf("0.6.8", "0.6.7"), stableCross.entries.map { it.version })
    }

    @Test
    fun `selectChangelog handles unknown current version and truncation`() {
        val candidates = (1..30).map { i ->
            ReleaseNoteEntry("0.6.9-beta.$i", "note $i", isPrerelease = true)
        }
        val unknown = UpdateChecker.selectChangelog(
            candidates = candidates,
            channel = UpdateChannel.BETA,
            currentVersion = "?",
            latestVersion = "0.6.9-beta.30",
        )
        assertFalse(unknown.truncated)
        assertEquals(listOf("0.6.9-beta.30"), unknown.entries.map { it.version })

        val capped = UpdateChecker.selectChangelog(
            candidates = candidates,
            channel = UpdateChannel.BETA,
            currentVersion = "0.6.9-beta.1",
            latestVersion = "0.6.9-beta.30",
            limit = 5,
            historyWindowSize = 30,
        )
        assertTrue(capped.truncated)
        assertEquals(
            listOf("0.6.9-beta.30", "0.6.9-beta.29", "0.6.9-beta.28", "0.6.9-beta.27", "0.6.9-beta.26"),
            capped.entries.map { it.version },
        )
    }

    @Test
    fun `github checker aggregates intermediate releases and falls back to latest for stable`() = runBlocking {
        val requested = mutableListOf<String>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            requested += req.url.encodedPath
            val json = when (req.url.encodedPath) {
                "/repos/radiumCN/inkwell/releases" -> """
                    [
                      {"tag_name":"v0.6.9-beta.3","html_url":"https://gh/b3","body":"更新内容\n\n优化：分段","prerelease":true,"published_at":"2026-12-20T13:54:43Z","assets":[]},
                      {"tag_name":"v0.6.9-beta.2","html_url":"https://gh/b2","body":"更新内容\n\n修复：TTS","prerelease":true,"published_at":"2026-12-20T12:46:08Z","assets":[]},
                      {"tag_name":"v0.6.9-beta.1","html_url":"https://gh/b1","body":"更新内容\n\n修复：签名","prerelease":true,"published_at":"2026-12-19T15:29:42Z","assets":[]}
                    ]
                """.trimIndent()
                "/repos/radiumCN/inkwell/releases/latest" -> """
                    {"tag_name":"v0.6.8","html_url":"https://gh/068","body":"更新内容\n\n修复：正式版","prerelease":false,"published_at":"2026-12-19T00:00:00Z","assets":[]}
                """.trimIndent()
                else -> "[]"
            }
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(json.toResponseBody()).build()
        }.build()

        val checker = UpdateChecker(http)
        val beta = assertIs<CheckResult.Available>(checker.check(UpdateChannel.BETA, "0.6.9-beta.1"))
        assertEquals("0.6.9-beta.3", beta.info.latestVersion)
        assertEquals(listOf("0.6.9-beta.3", "0.6.9-beta.2"), beta.info.changelog.map { it.version })
        assertEquals("2026-12-20T13:54:43Z", beta.info.changelog.first().publishedAt)

        requested.clear()
        val stable = assertIs<CheckResult.Available>(checker.check(UpdateChannel.STABLE, "0.6.7"))
        assertEquals("0.6.8", stable.info.latestVersion)
        assertEquals(listOf("0.6.8"), stable.info.changelog.map { it.version })
        assertTrue(stable.info.changelogTruncated)
        assertEquals(
            listOf("/repos/radiumCN/inkwell/releases", "/repos/radiumCN/inkwell/releases/latest"),
            requested,
        )
    }
}
