package com.radium.inkwell.update

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.data.repo.TranslationEngineClient
import com.radium.inkwell.data.repo.TranslationEngineInstaller
import com.radium.inkwell.data.repo.TranslationEnginePackage
import com.radium.inkwell.data.repo.TranslationEngineStatus
import com.radium.inkwell.data.repo.sha256
import com.radium.inkwell.translation.TranslationEngineContract as Contract
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TranslationEngineAndroidTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = File(context.cacheDir, "translation-engine-test")

    @Test
    fun mainApkIsRejectedAsEngineEvenWithTheSameSignature() {
        assertThrows(SecurityException::class.java) {
            TranslationEnginePackage(context).verify(File(context.applicationInfo.sourceDir))
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun downloadsAndAuthenticatesEngineFromReleaseAsset() = runBlocking {
        val apk = File(fixtures, "engine.apk")
        assumeTrue(apk.isFile)
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val filename = "inkwell-translation-engine-v$version.apk.bin"
        val metadata = """{"assets":[{"name":"$filename","size":${apk.length()},"digest":"sha256:${apk.sha256()}"}]}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = when (request.url.host) {
                "api.github.com" -> {
                    assertTrue(request.url.encodedPath.endsWith("/releases/tags/v$version"))
                    metadata.toResponseBody("application/json".toMediaType())
                }
                "github.com" -> {
                    assertEquals(filename, request.url.pathSegments.last())
                    apk.source().buffer().asResponseBody(contentType = null, contentLength = apk.length())
                }
                else -> error("Unexpected download host")
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
        }.build()
        val downloaded = TranslationEngineInstaller(context, client).download {}
        try {
            assertEquals(apk.sha256(), downloaded.sha256())
            val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", downloaded)
            assertEquals("content", uri.scheme)
        } finally {
            downloaded.delete()
        }
    }

    @Test
    fun runsGgufThroughTheSignedBoundService() = runBlocking {
        val model = File(fixtures, "fixture.gguf")
        assumeTrue(model.isFile)
        val client = TranslationEngineClient(context)
        assertEquals(TranslationEngineStatus.READY, client.enginePackage.status())
        try {
            val engine = client.connect()
            val output = withContext(Dispatchers.IO) {
                ParcelFileDescriptor.open(model, ParcelFileDescriptor.MODE_READ_ONLY).use {
                    engine.translate(it, 1, "Once upon a time", 16)
                }
            }
            assertNull(output.getString(Contract.ERROR))
            assertTrue(output.getInt(Contract.TOKENS) > 0)
        } finally {
            client.close()
        }
    }
}
