package com.radium.inkwell.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** 更新渠道：稳定版只看正式 Release，测试版包含 prerelease */
enum class UpdateChannel(val label: String) {
    STABLE("稳定版"),
    BETA("测试版"),
}

/** 从 GitHub Releases 检查更新（仓库 = 本项目开源地址） */
class UpdateChecker(
    private val http: OkHttpClient = OkHttpClient(),
    private val repo: String = REPO,
) : UpdateProvider {

    @Serializable
    private data class GithubRelease(
        @SerialName("tag_name") val tagName: String,
        @SerialName("html_url") val htmlUrl: String,
        val body: String? = null,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        @SerialName("published_at") val publishedAt: String? = null,
        @SerialName("created_at") val createdAt: String? = null,
        val assets: List<Asset> = emptyList(),
    )

    @Serializable
    private data class Asset(
        val name: String,
        @SerialName("browser_download_url") val downloadUrl: String,
    )

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun check(
        channel: UpdateChannel,
        versionName: String,
    ): CheckResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url("https://api.github.com/repos/$repo/releases?per_page=$GITHUB_PAGE_SIZE")
                .header("Accept", "application/vnd.github+json")
                .build()
            val releases = http.newCall(request).execute().use { response ->
                if (response.code == 404) return@withContext CheckResult.UpToDate
                if (!response.isSuccessful) return@withContext githubFailure(response)
                json.decodeFromString<List<GithubRelease>>(response.body.string())
            }
            val published = releases.filter { !it.draft }
            var usedStableFallback = false
            val latest = when (channel) {
                UpdateChannel.BETA -> published.maxWithOrNull(::compareRelease)
                UpdateChannel.STABLE -> published.filter { !it.prerelease }.maxWithOrNull(::compareRelease)
                    ?: run {
                        usedStableFallback = true
                        fetchLatestStable() ?: return@withContext CheckResult.UpToDate
                    }
            } ?: return@withContext CheckResult.UpToDate

            val latestVersion = latest.tagName.removePrefix("v")
            if (isNewer(latestVersion, versionName)) {
                val entries = (published + latest).map { it.toEntry() }
                val selected = selectChangelog(
                    candidates = entries,
                    channel = channel,
                    currentVersion = versionName,
                    latestVersion = latestVersion,
                    limit = MAX_CHANGELOG_ENTRIES,
                    historyWindowSize = if (usedStableFallback) null else GITHUB_PAGE_SIZE,
                )
                // GitHub 不给 sha256，无法应用内校验安装 —— 走浏览器：有 APK 附件直链就下 APK，否则跳 Release 页
                val apkUrl = latest.assets.firstOrNull { it.name.endsWith(".apk") }?.downloadUrl
                CheckResult.Available(
                    UpdateInfo(
                        latestVersion = latestVersion,
                        notes = latest.body?.trim().orEmpty(),
                        isPrerelease = latest.prerelease,
                        directInstall = null,
                        browserUrl = apkUrl ?: latest.htmlUrl,
                        browserIsApk = apkUrl != null,
                        changelog = selected.entries,
                        changelogTruncated = selected.truncated || usedStableFallback,
                    )
                )
            } else {
                CheckResult.UpToDate
            }
        } catch (e: CancellationException) {
            // 离开设置页 / 新一轮检查掐掉了这一次，不是「检查失败」
            throw e
        } catch (e: Exception) {
            CheckResult.Failed(e.message ?: "网络错误")
        }
    }

    /** 前一页全是预发布导致没扫到正式版时，回退查 /releases/latest 兜底。 */
    private fun fetchLatestStable(): GithubRelease? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/$repo/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        return http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            json.decodeFromString<GithubRelease>(response.body.string()).takeIf { !it.draft }
        }
    }

    private fun compareRelease(a: GithubRelease, b: GithubRelease): Int =
        compare(a.tagName, b.tagName)

    private fun GithubRelease.toEntry(): ReleaseNoteEntry = ReleaseNoteEntry(
        version = tagName.trim().removePrefix("v"),
        notes = body?.trim().orEmpty(),
        isPrerelease = prerelease,
        publishedAt = (publishedAt ?: createdAt)?.trim()?.ifBlank { null },
    )

    private fun githubFailure(response: Response): CheckResult.Failed {
        val code = response.code
        if (code != 403 && code != 429) return CheckResult.Failed("HTTP $code", code)
        val marker = when {
            response.header("CF-Mitigated").equals("challenge", ignoreCase = true) -> "edge_challenge"
            response.header("X-GitHub-Request-Id") != null -> "github_request_id"
            else -> "unknown"
        }
        val now = Instant.now()
        val retryAfter = response.header("Retry-After")?.trim()?.let { value ->
            runCatching {
                val seconds = value.toLongOrNull()
                if (seconds != null && seconds >= 0) now.plusSeconds(seconds).toEpochMilli()
                else ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
            }.getOrNull()
        }
        val exhausted = response.header("X-RateLimit-Remaining") == "0"
        val signal = when {
            exhausted -> "remaining_zero"
            retryAfter != null -> "retry_after"
            code == 429 -> "http_429"
            else -> {
                // GitHub 的次级限流有时只有 JSON message。只读少量，只记录分类。
                val message = runCatching {
                    val body = json.parseToJsonElement(response.peekBody(4096).string()) as? JsonObject
                    (body?.get("message") as? JsonPrimitive)?.content
                }.getOrNull()
                if (message?.contains("rate limit", ignoreCase = true) == true) "api_message"
                else return CheckResult.Failed("GitHub 更新源拒绝了本次请求（HTTP $code）", code, responseMarker = marker)
            }
        }
        val reset = if (exhausted) response.header("X-RateLimit-Reset")?.toLongOrNull()?.let {
            runCatching { Instant.ofEpochSecond(it).toEpochMilli() }.getOrNull()
        } else null
        val retryAt = listOfNotNull(retryAfter, reset).maxOrNull()?.coerceAtLeast(now.toEpochMilli())
            ?: now.plusSeconds(60).toEpochMilli()
        return CheckResult.Failed("GitHub 更新请求暂时受限", code, retryAt, signal, marker)
    }

    companion object {
        const val REPO = "radiumCN/inkwell"
        const val REPO_URL = "https://github.com/radiumCN/inkwell"
        internal const val GITHUB_PAGE_SIZE = 30
        internal const val MAX_CHANGELOG_ENTRIES = 15

        internal data class SelectedChangelog(
            val entries: List<ReleaseNoteEntry>,
            val truncated: Boolean,
        )

        /**
         * 语义化版本比较，含预发布规则：主版本相同时，正式版 > 预发布版，
         * 预发布之间按标识符逐段比较（数字段按数值，字母段按字典序）。
         * 如 0.2.0-beta.1 < 0.2.0-beta.2 < 0.2.0-rc.1 < 0.2.0
         */
        fun isNewer(latest: String, current: String): Boolean =
            compare(latest, current) > 0

        internal fun baseVersion(version: String): String {
            val v = version.trim().removePrefix("v")
            val dash = v.indexOf('-')
            return if (dash < 0) v else v.substring(0, dash)
        }

        /**
         * 从候选发行列表挑出 `(currentVersion, latestVersion]` 区间内应展示的各版本说明（从新到旧）。
         *
         * - 稳定版渠道只保留正式版；
         * - 测试版渠道保留正式版与预发布版，但当某个基础版本（如 0.6.8）的正式版也在区间内时，
         *   跳过该基础版本的预发布版（0.6.8-beta.*），因为正式版说明已汇总该周期改动；
         * - 当前版本未知（"?"）时只返回最新一版，避免倒出全部历史。
         */
        internal fun selectChangelog(
            candidates: List<ReleaseNoteEntry>,
            channel: UpdateChannel,
            currentVersion: String,
            latestVersion: String,
            limit: Int = MAX_CHANGELOG_ENTRIES,
            historyWindowSize: Int? = null,
        ): SelectedChangelog {
            val current = currentVersion.trim().removePrefix("v")
            val latest = latestVersion.trim().removePrefix("v")
            val seen = HashSet<String>()
            val dedup = ArrayList<ReleaseNoteEntry>(candidates.size)
            var oldestInWindow: String? = null
            for (raw in candidates) {
                val ver = raw.version.trim().removePrefix("v")
                if (ver.isEmpty()) continue
                if (oldestInWindow == null || compare(ver, oldestInWindow) < 0) {
                    oldestInWindow = ver
                }
                if (seen.add(ver)) {
                    dedup += raw.copy(version = ver, notes = raw.notes.trim())
                }
            }
            if (current.isEmpty() || current == "?") {
                val single = dedup.firstOrNull { it.version == latest }?.let(::listOf).orEmpty()
                return SelectedChangelog(single, truncated = false)
            }
            if (!isNewer(latest, current)) {
                return SelectedChangelog(emptyList(), truncated = false)
            }

            val windowExhausted = historyWindowSize != null &&
                candidates.size >= historyWindowSize &&
                oldestInWindow != null &&
                isNewer(oldestInWindow, current)

            var filtered = dedup.filter { entry ->
                isNewer(entry.version, current) &&
                    compare(entry.version, latest) <= 0 &&
                    (channel != UpdateChannel.STABLE || !entry.isPrerelease)
            }

            if (channel == UpdateChannel.BETA) {
                val formalBases = filtered
                    .filter { !it.isPrerelease }
                    .mapTo(HashSet()) { baseVersion(it.version) }
                if (formalBases.isNotEmpty()) {
                    filtered = filtered.filter { !(it.isPrerelease && baseVersion(it.version) in formalBases) }
                }
            }

            val sorted = filtered.sortedWith { a, b -> compare(b.version, a.version) }
            val truncated = sorted.size > limit || windowExhausted
            return SelectedChangelog(sorted.take(limit), truncated)
        }

        private fun compare(a: String, b: String): Int {
            val (aMain, aPre) = split(a)
            val (bMain, bPre) = split(b)
            for (i in 0 until maxOf(aMain.size, bMain.size)) {
                val x = aMain.getOrElse(i) { 0 }
                val y = bMain.getOrElse(i) { 0 }
                if (x != y) return x.compareTo(y)
            }
            // 主版本相同：无预发布标识 = 正式版，更大
            if (aPre == null && bPre == null) return 0
            if (aPre == null) return 1
            if (bPre == null) return -1
            for (i in 0 until maxOf(aPre.size, bPre.size)) {
                val x = aPre.getOrNull(i) ?: return -1 // 段少的更小（beta < beta.1）
                val y = bPre.getOrNull(i) ?: return 1
                val xNum = x.toIntOrNull()
                val yNum = y.toIntOrNull()
                val cmp = when {
                    xNum != null && yNum != null -> xNum.compareTo(yNum)
                    xNum != null -> -1 // 数字段 < 字母段（semver 规则）
                    yNum != null -> 1
                    else -> x.compareTo(y)
                }
                if (cmp != 0) return cmp
            }
            return 0
        }

        private fun split(version: String): Pair<List<Int>, List<String>?> {
            val v = version.trim().removePrefix("v")
            val dash = v.indexOf('-')
            val main = (if (dash < 0) v else v.substring(0, dash))
                .split(".")
                .map { it.toIntOrNull() ?: 0 }
            val pre = if (dash < 0) null else v.substring(dash + 1).split(".")
            return main to pre
        }
    }
}
