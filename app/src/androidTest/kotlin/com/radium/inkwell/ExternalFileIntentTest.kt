package com.radium.inkwell

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.radium.inkwell.data.repo.ExternalFile
import com.radium.inkwell.data.repo.resolveExternalFile
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** 让系统匹配安装包中的真实过滤器，防止文件能解析却不出现在「用其他应用打开」里。 */
@RunWith(AndroidJUnit4::class)
class ExternalFileIntentTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Suppress("DEPRECATION")
    private fun handlers(path: String, type: String?): List<String> {
        val view = Intent(Intent.ACTION_VIEW)
            .setPackage(context.packageName)
            .setDataAndType(Uri.parse("content://attachments.test/$path"), type)
        return context.packageManager.queryIntentActivities(view, PackageManager.MATCH_DEFAULT_ONLY)
            .filter { it.activityInfo.exported }
            .map { it.activityInfo.name }
    }

    @Test fun opensByTypeEvenIfTheUriContainsOnlyAnId() {
        val types = listOf(
            "application/json", "text/json", "application/x-json", "text/plain", "text/txt",
            "application/txt", "application/epub+zip", "application/x-mobipocket-ebook",
            "application/vnd.amazon.ebook", "application/x-mobi8-ebook",
        )
        for (type in types) {
            assertEquals(type, listOf("${context.packageName}.OpenBook"), handlers("file/123", type))
        }
    }

    @Test fun displayNameFromProviderWinsOverTextMimeAndOpaquePath() = runBlocking {
        val export = File(context.cacheDir, "export").also { it.mkdirs() }
        val attachment = File.createTempFile("attachment", ".bin", export)
        try {
            fun attachmentUri(name: String) = FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", attachment, name,
            )
            val resolver = context.contentResolver
            assertEquals(ExternalFile.Source, resolver.resolveExternalFile(attachmentUri("来源.JSON"), "text/plain"))
            assertEquals(ExternalFile.Book("河岸.txt"), resolver.resolveExternalFile(attachmentUri("河岸.txt"), "*/*"))
        } finally {
            attachment.delete()
        }
    }

    @Test fun genericAndMissingTypesUseTheSuffixAndOfferOnlyOneEntry() {
        for (ext in listOf("json", "txt", "epub", "mobi", "azw", "azw3")) {
            for (type in listOf("application/octet-stream", null)) {
                val expected = listOf("${context.packageName}.OpenBook")
                assertEquals(ext, expected, handlers("Download/book.$ext", type))
                assertEquals(ext, expected, handlers("Download/book.${ext.uppercase()}", type))
                if (Build.VERSION.SDK_INT >= 31) {
                    assertEquals(ext, expected, handlers("Download/book.v2.$ext", type))
                }
            }
        }
        assertEquals(listOf("${context.packageName}.OpenBook"), handlers("Download/rules.json", "text/plain"))
        assertEquals(emptyList<String>(), handlers("Download/file.bin", "application/octet-stream"))
        assertEquals(emptyList<String>(), handlers("Download/file.json.zip", null))
        assertEquals(emptyList<String>(), handlers("Download/photo.jpg", "image/jpeg"))
    }
}
