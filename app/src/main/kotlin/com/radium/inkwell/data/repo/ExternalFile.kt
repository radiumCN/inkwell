package com.radium.inkwell.data.repo

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun localBookMimeTypes() = arrayOf(
    "text/plain", "application/epub+zip", "application/octet-stream",
    "application/x-mobipocket-ebook", "application/vnd.amazon.ebook", "application/x-mobi",
)

internal sealed interface ExternalFile {
    data object Source : ExternalFile
    data class Book(val displayName: String) : ExternalFile
}

internal fun ContentResolver.queryDisplayName(uri: Uri): String? =
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
    }

/** 某些提供方只支持 DISPLAY_NAME，或只允许打开流。元数据查询失败不能阻止读取。 */
internal fun ContentResolver.importEntry(uri: Uri, fallback: FolderBook? = null): FolderBook {
    var name: String? = null
    var size = 0L
    var modified: Long? = null
    try {
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    fun number(column: String) = c.getColumnIndex(column).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
                    name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(c::getString)
                    size = number(OpenableColumns.SIZE) ?: 0
                    modified = number(Document.COLUMN_LAST_MODIFIED)
                }
            }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // 下方退回单列查询。
    }
    fun optional(query: () -> String?) = try {
        query()?.trim()?.takeIf { it.isNotEmpty() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) { null }
    val display = name?.trim()?.takeIf { it.isNotEmpty() } ?: optional { queryDisplayName(uri) } ?: fallback?.name
    val resolved = identifyExternalFile(display, uri.lastPathSegment, null) { optional { getType(uri) } }
    val fileName = (resolved as? ExternalFile.Book)?.displayName
        ?: display ?: uri.lastPathSegment?.substringAfterLast('/') ?: "未命名文件"
    // 仅系统外部存储提供方的文档 ID 可解释为相对路径，其他提供方的 ID 是不透明的。
    val folder = fallback?.folder ?: if (uri.authority == "com.android.externalstorage.documents") {
        uri.documentIdOrNull()?.substringAfter(':', "")?.substringBeforeLast('/', "")?.replace("/", " / ").orEmpty()
    } else ""
    return FolderBook(
        uri, fileName, folder, size.takeIf { it > 0 } ?: fallback?.size ?: 0,
        FolderBooks.formatOf(fileName).orEmpty(), modified ?: fallback?.lastModified,
    )
}

internal fun Uri.documentIdOrNull(): String? = runCatching { DocumentsContract.getDocumentId(this) }.getOrNull()

/** 只查元数据。正文复制和来源预览各走原有的导入流程，不能把整份文件存进返回栈。 */
internal suspend fun ContentResolver.resolveExternalFile(uri: Uri, mimeType: String?): ExternalFile? =
    withContext(Dispatchers.IO) {
        require(uri.scheme == ContentResolver.SCHEME_CONTENT)
        val name = try {
            queryDisplayName(uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            throw e
        } catch (_: Exception) {
            // 部分提供方允许打开流，但不支持查询文件名。
            null
        }
        identifyExternalFile(name, uri.lastPathSegment, mimeType) { getType(uri) }
    }

/**
 * 聊天附件可能统一标成 text/plain 或二进制，优先相信文件名。URI 有时只有文档编号，
 * 也可能把包含目录的整条路径编码在最后一段。只有缺后缀时才允许用 MIME 补全。
 */
internal fun identifyExternalFile(
    displayName: String?,
    lastPathSegment: String?,
    mimeType: String?,
    providerType: () -> String? = { null },
): ExternalFile? {
    val name = displayName?.trim()?.takeIf { it.isNotEmpty() }
    val pathName = lastPathSegment?.substringAfterLast('/')?.trim()
    for (candidate in listOfNotNull(name, pathName)) {
        val ext = candidate.substringAfterLast('.', "").lowercase()
        if (ext == "json") return ExternalFile.Source
        if (localBookTypeForExtension(ext) != null) return ExternalFile.Book(candidate)
        if (ext.isNotEmpty()) return null
    }
    return when (val inferred = extensionForMimeType(mimeType) ?: extensionForMimeType(providerType())) {
        null -> null
        "json" -> ExternalFile.Source
        else -> ExternalFile.Book("${name ?: "导入书籍"}.$inferred")
    }
}

private fun extensionForMimeType(mimeType: String?) = when (mimeType?.substringBefore(';')?.trim()?.lowercase()) {
    "application/json", "application/x-json", "text/json" -> "json"
    "text/plain", "text/txt", "application/txt" -> "txt"
    "application/epub+zip" -> "epub"
    "application/x-mobipocket-ebook" -> "mobi"
    "application/vnd.amazon.ebook", "application/x-mobi8-ebook" -> "azw3"
    else -> null
}
