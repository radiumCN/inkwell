package com.radium.inkwell.ui.reader

import com.radium.inkwell.util.DiagnosticTrace

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.radium.inkwell.data.repo.InstalledTranslationModel
import com.radium.inkwell.data.repo.ReaderTranslator
import com.radium.inkwell.data.repo.TranslationConnectionFailure
import com.radium.inkwell.data.repo.TranslationEngineInstaller
import com.radium.inkwell.data.repo.TranslationEngineStatus
import com.radium.inkwell.data.repo.TranslationLanguage
import com.radium.inkwell.data.repo.TranslationRequest
import com.radium.inkwell.ui.components.AppBottomSheet
import com.radium.inkwell.ui.components.AppTextButton
import com.radium.inkwell.ui.components.Dimens
import com.radium.inkwell.ui.components.PickerOption
import com.radium.inkwell.ui.components.SettingGroup
import com.radium.inkwell.ui.components.SpinnerSettingRow
import com.radium.inkwell.ui.components.cardMargin
import com.radium.inkwell.ui.components.groupPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import org.koin.compose.koinInject
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal enum class ReaderTranslationLayout(val label: String, val summary: String) {
    ORIGINAL("只看原文", "关闭正文翻译"),
    INTERLEAVED("原文译文交替", "每句译文紧跟原文"),
    SPLIT("半屏对照", "原文和译文各占一半"),
}

@Composable
internal fun rememberReaderTranslation(enabled: Boolean, current: List<String>, ahead: List<String>): ReaderTranslationSession? {
    val context = LocalContext.current
    val activity = LocalActivity.current as? ComponentActivity
    // 纯原文阅读时不读取翻译设置、不创建会话。首次打开翻译之后才保留这个入口的生命周期。
    val lazyTranslator = remember(context, activity) { lazy { ReaderTranslator(context, activity) } }
    if (!enabled && !lazyTranslator.isInitialized()) return null
    val translator = lazyTranslator.value
    val installer = koinInject<TranslationEngineInstaller>()
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    val foreground = state.isAtLeast(Lifecycle.State.STARTED)
    val active = enabled && foreground
    val session = remember(translator, scope, active) { ReaderTranslationSession(translator, scope) }
    LaunchedEffect(translator) {
        try {
            awaitCancellation()
        } finally {
            withContext(NonCancellable) { translator.close() }
        }
    }
    LaunchedEffect(session, foreground) {
        if (active) {
            try {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    session.loadModels()
                    if (session.hasEngine) installer.clearInstalledDownload()
                    awaitCancellation()
                }
            } finally {
                session.pause()
            }
        } else {
            // 连续长按查译时复用刚打开的权重。离开阅读器或退到后台就释放。
            if (foreground) delay(20_000)
            translator.close()
        }
    }
    LaunchedEffect(session, active, session.model, session.language, current, ahead, session.retryCount) {
        if (active) session.translatePages(current, ahead)
    }
    return session
}

@Composable
internal fun ReaderTranslationSettingsSheet(
    session: ReaderTranslationSession,
    layout: ReaderTranslationLayout?,
    onLayoutChange: (ReaderTranslationLayout) -> Unit,
    onOpenModels: () -> Unit,
    onDismiss: () -> Unit,
) = AppBottomSheet(
    title = if (layout == null) "翻译设置" else "整本翻译",
    onDismissRequest = onDismiss,
    backgroundColor = readerOverlayColor(),
) {
    val canTranslate = session.model != null
    val layouts = ReaderTranslationLayout.entries.filter { canTranslate || it == ReaderTranslationLayout.ORIGINAL }
    if (!canTranslate) TranslationModelStatus(session) { dismiss(onOpenModels) }
    val showLayout = layout != null && (canTranslate || layout != ReaderTranslationLayout.ORIGINAL)
    if (canTranslate || showLayout) {
        SettingGroup {
            if (showLayout) {
                SpinnerSettingRow(
                    title = "显示方式",
                    options = layouts.map { PickerOption(it.name, it.label, it.summary) },
                    selectedId = layout.name,
                    onSelect = { option -> dismiss { onLayoutChange(ReaderTranslationLayout.valueOf(option.id)) } },
                    position = groupPosition(0, if (canTranslate) 3 else 1),
                )
            }
            if (canTranslate) TranslationOptions(session, startIndex = if (showLayout) 1 else 0, count = if (showLayout) 3 else 2)
        }
    }
}

@Composable
private fun TranslationModelStatus(session: ReaderTranslationSession, onOpenModels: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = cardMargin(), vertical = Dimens.gapM)) {
        Text(session.modelStatus(), style = MiuixTheme.textStyles.body1)
        if (session.canInstallEngine) TranslationEngineInstallAction()
        else if (session.canOpenModels) AppTextButton("打开翻译模型", onClick = onOpenModels)
    }
}

@Composable
private fun TranslationOptions(session: ReaderTranslationSession, startIndex: Int, count: Int) {
    SpinnerSettingRow(
        title = "翻译模型",
        options = session.models.orEmpty().map { PickerOption(it.model.name, it.model.title) },
        selectedId = session.model?.model?.name,
        onSelect = { option -> session.models?.firstOrNull { it.model.name == option.id }?.let(session::selectModel) },
        position = groupPosition(startIndex, count),
    )
    SpinnerSettingRow(
        title = "译成",
        options = TranslationLanguage.entries.map { PickerOption(it.name, it.label) },
        selectedId = session.language.name,
        onSelect = { option -> session.selectLanguage(TranslationLanguage.valueOf(option.id)) },
        position = groupPosition(startIndex + 1, count),
    )
}

internal sealed interface TranslationResult {
    data class Ready(val text: String) : TranslationResult
    data class Failed(val message: String, val stage: String, val reason: String) : TranslationResult
}

internal fun TranslationResult?.message(): String = when (this) {
    is TranslationResult.Ready -> text
    is TranslationResult.Failed -> message
    null -> "正在翻译…"
}

@Stable
internal class ReaderTranslationSession(private val translator: ReaderTranslator, private val scope: CoroutineScope) {
    private val sessionId = DiagnosticTrace.nextId()
    private val tasks = mutableMapOf<TranslationRequest, Deferred<TranslationResult>>()
    private val results = mutableStateMapOf<TranslationRequest, TranslationResult>()
    private var engineStatus by mutableStateOf<TranslationEngineStatus?>(null)
    var models by mutableStateOf<List<InstalledTranslationModel>?>(null)
        private set
    var model by mutableStateOf<InstalledTranslationModel?>(null)
        private set
    var language by mutableStateOf(translator.preferredLanguage)
        private set
    var retryCount by mutableIntStateOf(0)
        private set

    val canInstallEngine: Boolean get() = engineStatus?.canInstall == true
    val hasEngine: Boolean get() = engineStatus == TranslationEngineStatus.READY
    val canOpenModels: Boolean get() = hasEngine && models != null

    fun modelStatus(): String = when {
        engineStatus == null -> "正在检查翻译引擎…"
        engineStatus != TranslationEngineStatus.READY -> checkNotNull(engineStatus).message
        models == null -> "正在查找已下载的模型…"
        else -> "请先下载一个兼容的端侧模型"
    }

    suspend fun loadModels() {
        val trace = DiagnosticTrace("reader.translation.prepare", "engine", sessionId)
        trace.record { loadModels(trace) }
    }

    private suspend fun loadModels(trace: DiagnosticTrace) {
        val status = translator.engineStatus()
        trace["engine"] = status.name.lowercase()
        engineStatus = status
        if (status != TranslationEngineStatus.READY) {
            trace.outcome = "unavailable"
            model = null
            models = null
            return
        }
        trace.stage = "models"
        val available = try {
            translator.installedModels()
        } catch (error: CancellationException) {
            throw error
        } catch (e: Exception) {
            trace.fail(e)
            emptyList()
        }
        trace["installed"] = available.size
        if (available.isEmpty() && trace.outcome == "ok") trace.outcome = "missing_model"
        model = available.firstOrNull { it.model == translator.preferredModel } ?: available.firstOrNull()
        models = available
    }

    fun selectModel(selection: InstalledTranslationModel) {
        model = selection
        translator.selectModel(selection.model)
    }

    fun selectLanguage(selection: TranslationLanguage) {
        language = selection
        translator.selectLanguage(selection)
    }

    fun result(text: String): TranslationResult? = request(text)?.let { results[it] }

    fun retry(text: String) {
        request(text)?.let {
            tasks.remove(it)?.cancel()
            results.remove(it)
            retryCount++
        }
    }

    suspend fun translatePages(current: List<String>, ahead: List<String>) {
        val currentRequests = current.mapNotNull(::request).distinct()
        val requests = currentRequests + (ahead.mapNotNull(::request).distinct() - currentRequests.toSet())
        retain(requests.toSet())
        if (requests.all(results::containsKey)) return
        val trace = DiagnosticTrace("reader.translation.batch", "cache", sessionId)
        trace["model"] = model?.model?.name
        trace["current"] = currentRequests.size
        trace["ahead"] = requests.size - currentRequests.size
        trace.record {
            val cached = translator.cachedTranslations(currentRequests.filterNot(results::containsKey))
            trace["cached"] = cached.size
            cached.forEach { (request, text) -> results[request] = TranslationResult.Ready(text) }
            var failed = 0
            var ready = 0
            // 当前页先出译文，正在预译的下一页翻页后继续复用同一个任务。
            for ((index, request) in requests.withIndex()) {
                if (request in results) continue
                trace.stage = if (index < currentRequests.size) "visible" else "prefetch"
                val value = tasks.getOrPut(request) { scope.async { translate(request) } }.await()
                coroutineContext.ensureActive()
                results[request] = value
                tasks.remove(request)
                if (value is TranslationResult.Failed) {
                    if (failed++ == 0) {
                        trace.fail(value.reason)
                        trace["failed_stage"] = value.stage
                    }
                    trace["failed"] = failed
                } else trace["ready"] = ++ready
            }
            if (failed > 0 && ready + cached.size > 0) trace.outcome = "partial"
        }
    }

    private fun request(text: String) = model?.takeIf { text.isNotBlank() }?.let { TranslationRequest(it, language, text) }

    private suspend fun translate(request: TranslationRequest): TranslationResult {
        var stage = "cache"
        return try {
            TranslationResult.Ready(translator.translate(request) { stage = it })
        } catch (error: CancellationException) {
            throw error
        } catch (error: TranslationConnectionFailure) {
            TranslationResult.Failed(error.message ?: "翻译失败，请重试", stage, error.reason)
        } catch (error: IllegalStateException) {
            TranslationResult.Failed(error.message ?: "翻译失败，请重试", stage, DiagnosticTrace.category(error))
        } catch (error: Exception) {
            TranslationResult.Failed("翻译失败，请重试或切换模型", stage, DiagnosticTrace.category(error))
        } catch (_: LinkageError) {
            TranslationResult.Failed("此设备无法运行端侧翻译", stage, "linkage")
        }
    }

    private fun retain(wanted: Set<TranslationRequest>) {
        (tasks.keys - wanted).forEach { tasks.remove(it)?.cancel() }
        (results.keys - wanted).forEach(results::remove)
    }

    fun pause() = retain(emptySet())
}
