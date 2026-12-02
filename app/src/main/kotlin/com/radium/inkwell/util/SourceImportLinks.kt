package com.radium.inkwell.util

import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val sharedSourcePath = Regex("""/sources/[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}\.json""")

internal class PendingSourceLinks {
    private val urls = mutableStateListOf<String>()
    val first get() = urls.firstOrNull()

    fun add(url: String) {
        if (url !in urls) urls.add(url)
    }

    fun handled(url: String) {
        if (first == url) urls.removeAt(0)
    }

    fun snapshot() = ArrayList(urls)
}

internal fun parseSourceImportUrl(raw: String): HttpUrl? {
    val url = raw.trim()
    if (url.length !in 1..2048 || (!url.startsWith("https://", ignoreCase = true) &&
        !url.startsWith("http://", ignoreCase = true))
    ) return null
    return url.toHttpUrlOrNull()?.takeIf {
        it.username.isEmpty() && it.password.isEmpty() && it.fragment == null
    }
}

private fun HttpUrl.isSharedSourceFile() = isHttps && query == null && sharedSourcePath.matches(encodedPath)

internal fun sourceUrlFromDeepLink(uri: Uri): String? {
    if (uri.scheme != "inkwell" || uri.encodedAuthority != "import" || uri.encodedPath != "/book-source") return null
    val raw = uri.getQueryParameters("url").singleOrNull() ?: return null
    return parseSourceImportUrl(raw)?.takeIf { it.isSharedSourceFile() }?.toString()
}

internal fun isTrustedSourceImport(url: String, origin: String): Boolean {
    if (origin.isEmpty() || !url.startsWith("$origin/")) return false
    return parseSourceImportUrl(url)?.isSharedSourceFile() == true
}
