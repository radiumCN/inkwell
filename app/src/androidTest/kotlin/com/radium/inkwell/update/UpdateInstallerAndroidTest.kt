package com.radium.inkwell.update

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.data.repo.sha256
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UpdateInstallerAndroidTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun downloadedApkIsVerifiedByAndroidPackageManager() = runBlocking {
        val installed = File(context.applicationInfo.sourceDir)
        val hash = installed.sha256()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(
                    installed.source().buffer().asResponseBody(
                        "application/vnd.android.package-archive".toMediaType(), installed.length(),
                    ),
                )
                .build()
        }.build()
        val installer = UpdateInstaller(http, authenticity = InstalledAppAuthenticity(context))
        val cache = Files.createTempDirectory(context.cacheDir.toPath(), "update-test-").toFile()
        try {
            val update = DirectInstall("https://update.invalid/inkwell.apk", hash, installed.length(), "inkwell.apk")
            val downloaded = installer.downloadAndVerify(update, cache) {}
            assertEquals(hash, downloaded.sha256())
            // 模拟下载后已成功安装，使用真实包管理器和签名核对重复文件。
            assertTrue(downloaded.setLastModified(10_000L))
            installer.pruneInstalledDownloads(context, cache)
            assertFalse(downloaded.exists())
            assertTrue(installed.isFile)
        } finally {
            cache.deleteRecursively()
        }
    }

    @Test
    fun rejectsAnotherPackageEvenWhenSignedWithTheSameDebugKey() {
        val unrelatedApk = File(instrumentation.context.applicationInfo.sourceDir)
        val error = assertThrows(SecurityException::class.java) {
            InstalledAppAuthenticity(context).verify(unrelatedApk)
        }
        assertEquals("安装包不是 Inkwell（${instrumentation.context.packageName}），已删除、未安装", error.message)
    }
}
