package com.radium.inkwell.ui.nav

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.ExternalFile
import com.radium.inkwell.data.repo.LocalImportResult
import com.radium.inkwell.data.repo.resolveExternalFile
import com.radium.inkwell.ui.bookshelf.LocalUpdateController
import com.radium.inkwell.ui.bookshelf.LocalUpdateSheet
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.MessageBus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun ExternalFileImport(
    request: Intent,
    onSource: (Uri) -> Unit,
    onDismiss: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val uri = checkNotNull(request.data)
    val resolver = LocalContext.current.contentResolver
    var name by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(request) {
        try {
            when (val file = resolver.resolveExternalFile(uri, request.type)) {
                ExternalFile.Source -> onSource(uri)
                is ExternalFile.Book -> name = file.displayName
                null -> failure = "请选择 JSON 来源文件或 TXT、EPUB、MOBI、AZW、AZW3 书籍文件。"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failure = "无法读取该文件，请从文件管理器重新打开。"
        }
    }

    if (failure != null) {
        AppAlertDialog(
            title = "无法打开文件",
            text = failure,
            onDismissRequest = onDismiss,
            confirmText = "知道了",
            dismissText = null,
            closeOnConfirm = true,
            onConfirm = onDismiss,
        )
        return
    }
    // 确定是书后再弹窗，避免来源文件也闪过「导入到书架」。
    val displayName = name ?: return
    val books = koinInject<BookRepository>()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var reviewing by remember { mutableStateOf(false) }
    val open by rememberUpdatedState(onOpen)
    val close by rememberUpdatedState(onDismiss)
    suspend fun openVisibleBook(id: String) {
        // 导入或替换与打开之间仍可能收到同步来的删除、隐藏。
        val book = try {
            books.getBook(id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (book != null && !book.hidden && !book.deleted && book.inShelf) open(id)
        else failure = "无法打开这本书"
    }
    val updates = remember(scope, books) {
        LocalUpdateController(scope, books, MessageBus(), onClose = { close() }, afterReplace = ::openVisibleBook)
    }
    if (reviewing) {
        LocalUpdateSheet(updates)
        return
    }

    AppAlertDialog(
        title = "导入到书架",
        text = error ?: displayName,
        onDismissRequest = onDismiss,
        confirmText = "导入并阅读",
        confirmLoading = importing,
        onConfirm = {
            if (!importing) {
                importing = true
                error = null
                scope.launch {
                    try {
                        val result = books.importLocalBook(uri, selectedDisplayName = displayName, checkUpdates = true).getOrThrow()
                        if (result is LocalImportResult.AlreadyOnShelf && result.updates.isNotEmpty()) {
                            updates.present(result.updates)
                            reviewing = true
                        } else {
                            openVisibleBook(result.bookId)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        error = "导入失败：${e.message ?: "无法读取所选文件"}"
                    } finally {
                        importing = false
                    }
                }
            }
        },
    )
}
