package com.radium.inkwell.data.repo

import android.app.DownloadManager
import android.content.Context
import android.os.RemoteException
import android.util.AtomicFile
import androidx.activity.ComponentActivity
import com.radium.inkwell.core.cache.ReaderFileCaches
import com.radium.inkwell.translation.TranslationEngineContract as Engine
import java.io.File
import java.security.MessageDigest
import java.text.BreakIterator
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class TranslationLanguage(val label: String, val promptName: String) {
    CHINESE("简体中文", "Simplified Chinese"),
    ENGLISH("英语", "English"),
    JAPANESE("日语", "Japanese"),
    KOREAN("韩语", "Korean"),
    FRENCH("法语", "French"),
    SPANISH("西班牙语", "Spanish"),
}

internal data class InstalledTranslationModel(
    val model: TranslationModel,
    val download: TranslationModelDownload,
)

internal data class TranslationRequest(
    val model: InstalledTranslationModel,
    val language: TranslationLanguage,
    val text: String,
)

internal const val MAX_TRANSLATION_CHUNK_LENGTH = 320

internal class ReaderTranslator(context: Context, activity: ComponentActivity? = context as? ComponentActivity) {
    private val app = context.applicationContext
    private val downloads = TranslationModelDownloads(app)
    private val preferences = app.getSharedPreferences("reader_translation", Context.MODE_PRIVATE)
    private val cacheDir = File(app.cacheDir, "reader-translations")
    private val engine = TranslationEngineClient(app, activity)

    suspend fun engineStatus() = withContext(Dispatchers.IO) { engine.enginePackage.status() }

    val preferredModel: TranslationModel?
        get() = TranslationModel.entries.find { it.name == preferences.getString("model", null) }

    val preferredLanguage: TranslationLanguage
        get() = TranslationLanguage.entries.find { it.name == preferences.getString("language", null) }
            ?: TranslationLanguage.CHINESE

    fun selectModel(model: TranslationModel) = preferences.edit().putString("model", model.name).apply()

    fun selectLanguage(language: TranslationLanguage) = preferences.edit().putString("language", language.name).apply()

    suspend fun installedModels(): List<InstalledTranslationModel> = withContext(Dispatchers.IO) {
        val states = downloads.read()
        listOf(
            TranslationModel.HY_MT3, TranslationModel.INDEX_TRANSLATE, TranslationModel.QWEN,
            TranslationModel.MIMO,
        ).mapNotNull { model ->
            val download = states[model]?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }
            download?.let { InstalledTranslationModel(model, it) }
        }
    }

    suspend fun translate(request: TranslationRequest, stage: (String) -> Unit): String = withContext(Dispatchers.IO) {
        val cached = cacheFile(request)
        readCache(cached)?.let { return@withContext it }
        nativeLock.withLock {
            readCache(cached)?.let { return@withLock it }
            stage("connect")
            val remote = engine.connect()
            stage("open_model")
            val descriptor = try {
                downloads.openFile(request.model.download)
            } catch (_: Exception) {
                error("模型文件无法读取，请在「翻译模型」中检查下载")
            }
            val translated = mutableListOf<String>()
            descriptor.use {
                for (part in translationChunks(request.text)) {
                    stage("inference")
                    coroutineContext.ensureActive()
                    val limit = (part.length * 3 + 96).coerceIn(160, Engine.MAX_OUTPUT_TOKENS)
                    val response = try {
                        remote.translate(it, request.model.download.id, translationPrompt(request.model.model, request.language, part), limit)
                    } catch (_: RemoteException) {
                        stage("disconnected")
                        withContext(NonCancellable) { engine.close() }
                        error("翻译引擎连接已断开，请重试")
                    }
                    response.getString(Engine.ERROR)?.let(::error)
                    stage("validate")
                    val text = response.getString(Engine.TEXT).orEmpty().trim()
                    val translation = if (text.startsWith("<think>")) text.substringAfter("</think>", "").trim() else text
                    check(translation.isNotEmpty() && response.getInt(Engine.TOKENS) < limit) { "这段译文未完整生成，请重试或切换模型" }
                    translated += translation
                }
            }
            val result = translated.joinToString("\n\n")
            coroutineContext.ensureActive()
            writeCache(cached, result)
            result
        }
    }

    suspend fun cachedTranslations(requests: List<TranslationRequest>): Map<TranslationRequest, String> = withContext(Dispatchers.IO) {
        requests.mapNotNull { request -> readCache(cacheFile(request))?.let { request to it } }.toMap()
    }

    suspend fun close() = nativeLock.withLock { engine.close() }

    private fun cacheKey(request: TranslationRequest): String {
        val key = "1\n${request.model.model.fileName}\n${request.language.name}\n${request.text}"
        return MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()).toHexString()
    }

    private fun cacheFile(request: TranslationRequest) = File(cacheDir, cacheKey(request))

    private fun readCache(file: File): String? =
        runCatching { ReaderFileCaches.readTranslation(file) }.getOrNull()

    private fun writeCache(cached: File, text: String) {
        runCatching {
            ReaderFileCaches.writeTranslation(cached) {
                cacheDir.mkdirs()
                val file = AtomicFile(cached)
                val stream = file.startWrite()
                try {
                    stream.write(text.encodeToByteArray())
                    file.finishWrite(stream)
                } catch (error: Exception) {
                    file.failWrite(stream)
                    throw error
                }
            }
        }
    }

    private companion object {
        val nativeLock = Mutex()
    }
}

internal fun translationChunks(text: String): List<String> {
    val sentences = BreakIterator.getSentenceInstance(Locale.ROOT).apply { setText(text) }
    val chunks = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        val limit = minOf(text.length, start + MAX_TRANSLATION_CHUNK_LENGTH)
        val boundary = if (limit == text.length) limit else sentences.preceding(limit + 1)
        val wordBoundary = text.lastIndexOf(' ', limit - 1) + 1
        var end = when {
            boundary > start + 100 || boundary == text.length -> boundary
            wordBoundary > start + 100 -> wordBoundary
            else -> limit
        }
        if (end < text.length && text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) end--
        text.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let(chunks::add)
        start = end
    }
    return chunks
}

private fun translationPrompt(model: TranslationModel, language: TranslationLanguage, text: String): String = when (model) {
    TranslationModel.HY_MT3, TranslationModel.INDEX_TRANSLATE ->
        "Translate the following segment into ${language.promptName}, only output the translation.\n\n$text"
    else -> "Translate the passage below into ${language.promptName}. Preserve paragraph breaks, names and numbers. " +
        "Only output the translation.\n\n$text"
}
