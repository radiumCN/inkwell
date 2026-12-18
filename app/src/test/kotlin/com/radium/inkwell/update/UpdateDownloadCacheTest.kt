package com.radium.inkwell.update

import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class UpdateDownloadCacheTest {
    @get:Rule val temp = TemporaryFolder()

    private val installer = UpdateInstaller(OkHttpClient()) { file ->
        when (file.name) {
            "untrusted.apk" -> throw SecurityException()
            "unreadable.apk" -> throw IOException()
        }
    }

    private fun File.apk(name: String, content: String = "build1", modified: Long = 10_000L): File =
        resolve(name).apply {
            writeText(content)
            assertTrue(setLastModified(modified))
        }

    @Test
    fun `only a verified copy of the installed build predating installation is removed`() = runBlocking {
        val cache = temp.newFolder("cache")
        val dir = cache.resolve("updates").apply { mkdir() }
        val base = temp.root.apk("base.apk")
        val duplicate = dir.apk("inkwell.apk")
        val retained = listOf(
            base,
            dir.apk("pending.apk", modified = 30_000L),
            dir.apk("different-build.apk", content = "build2"),
            dir.apk("untrusted.apk"),
            dir.apk("unreadable.apk"),
            dir.apk("update-123.apk", content = "part"),
            dir.apk("metadata"),
            dir.resolve("subdir").apply { mkdir() }.apk("nested.apk"),
            cache.resolve("translation-engine/updates").apply { mkdirs() }.apk("engine.apk"),
        )
        installer.pruneDownloads(cache) { UpdateInstaller.InstalledApk(base, installedAt = 20_000L) }
        assertFalse(duplicate.exists())
        retained.forEach { assertTrue(it.isFile, it.name) }
        assertEquals("build2", dir.resolve("different-build.apk").readText())
    }

    @Test
    fun `an absent engine or inaccessible installed package keeps the download`() = runBlocking {
        val cache = temp.newFolder("translation-engine")
        val pending = cache.resolve("updates").apply { mkdir() }.apk("inkwell-translation-engine.apk")
        installer.pruneDownloads(cache) { null }
        assertTrue(pending.isFile)
        installer.pruneDownloads(cache) { UpdateInstaller.InstalledApk(temp.root.resolve("missing"), 20_000L) }
        assertTrue(pending.isFile)
    }

    @Test
    fun `only stale private partials are removed without querying installed packages`() = runBlocking {
        val cache = temp.newFolder("cache")
        val day = 86_400_000L
        installer.pruneDownloads(cache) { error("Empty cache") }
        assertTrue(cache.listFiles().orEmpty().isEmpty())
        val dir = cache.resolve("update-staging").apply { mkdir() }
        val expired = File.createTempFile("update-", ".apk", dir).apply { assertTrue(setLastModified(day)) }
        val fresh = dir.apk("update-1234.apk", modified = day + 10_000)
        val unrelated = dir.apk("update-unrelated.apk")
        val folder = dir.resolve("update-4567.apk").apply { mkdir() }
        assertTrue(folder.setLastModified(day))
        installer.pruneDownloads(cache, now = day * 2) { error("No completed downloads") }
        assertFalse(expired.exists())
        assertTrue(fresh.isFile)
        assertTrue(unrelated.isFile)
        assertTrue(folder.isDirectory)
    }
}
