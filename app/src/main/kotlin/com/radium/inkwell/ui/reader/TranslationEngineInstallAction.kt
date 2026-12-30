package com.radium.inkwell.ui.reader

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.radium.inkwell.data.repo.TranslationEngineInstaller
import com.radium.inkwell.ui.components.AppAlertDialog
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.Dimens
import java.io.IOException
import kotlin.math.roundToInt
import com.radium.inkwell.util.DiagnosticTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun TranslationEngineInstallAction(
    contentPadding: PaddingValues = PaddingValues(horizontal = Dimens.gapM),
    contentColor: Color = MiuixTheme.colorScheme.primary,
) {
    val context = LocalContext.current
    val installer = koinInject<TranslationEngineInstaller>()
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Int?>(null) }
    var readyToInstall by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val label = progress?.let { if (it < 0) "准备下载…" else "下载中 $it%" }
        ?: if (readyToInstall) "继续安装翻译引擎" else "下载并安装翻译引擎"
    AppTextButton(
        label,
        onClick = {
            if (progress != null) return@AppTextButton
            progress = -1
            scope.launch {
                val trace = DiagnosticTrace("translation.engine.install", "download")
                try {
                    val apk = installer.download(trace.id) { progress = (it * 100).roundToInt() }
                    readyToInstall = true
                    trace.stage = "handoff"
                    trace.outcome = if (installer.install(context, apk, trace.id)) "handed_off" else "permission_required"
                } catch (failure: CancellationException) {
                    trace.outcome = "cancelled"
                    throw failure
                } catch (failure: Exception) {
                    trace.fail(if (trace.stage == "download" && failure is SecurityException) "package_rejected"
                        else DiagnosticTrace.category(failure))
                    error = when (failure) {
                        is IOException, is SecurityException -> failure.message
                        else -> null
                    }?.takeIf { it.isNotBlank() } ?: "请检查网络或系统安装权限后重试"
                } finally {
                    trace.finish()
                    progress = null
                }
            }
        },
        enabled = progress == null,
        contentPadding = contentPadding,
        contentColor = contentColor,
    )
    error?.let {
        AppAlertDialog(
            title = "无法安装翻译引擎",
            text = it,
            confirmText = "知道了",
            closeOnConfirm = true,
            onDismissRequest = { error = null },
            onConfirm = { error = null },
        )
    }
}
