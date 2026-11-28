package com.radium.inkwell.data.repo

import android.app.DownloadManager
import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaException
import dev.ffmpegkit.llama.LlamaModel
import java.io.File
import java.io.FileInputStream
import java.io.IOException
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

internal data class InstalledTranslationModel(val model: TranslationModel, val downloadId: Long)

internal data class TranslationRequest(
    val model: InstalledTranslationModel,
    val language: TranslationLanguage,
    val text: String,
)

internal const val MAX_TRANSLATION_CHUNK_LENGTH = 320

internal class ReaderTranslator(context: Context) {
    private val app = context.applicationContext
    private val downloads = TranslationModelDownloads(app)
    private val preferences = app.getSharedPreferences("reader_translation", Context.MODE_PRIVATE)
    private val cacheDir = File(app.cacheDir, "reader-translations")
    private var loaded: Pair<InstalledTranslationModel, LlamaModel>? = null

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
            TranslationModel.EUROLLM, TranslationModel.SEED_X, TranslationModel.MIMO,
        ).mapNotNull { model ->
            val download = states[model]?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }
            download?.let { InstalledTranslationModel(model, it.id) }
        }
    }

    suspend fun translate(request: TranslationRequest): String = withContext(Dispatchers.IO) {
        val cached = cacheFile(request)
        readCache(cached)?.let { return@withContext it }
        nativeLock.withLock {
            readCache(cached)?.let { return@withLock it }
            val model = load(request.model)
            val translated = mutableListOf<String>()
            for (part in translationChunks(request.text)) {
                coroutineContext.ensureActive()
                val limit = (part.length * 3 + 96).coerceIn(160, 1_152)
                val response = Llama.complete(
                    model,
                    prompt = translationPrompt(request.model.model, request.language, part),
                    maxTokens = limit,
                )
                val text = response.text.trim()
                val translation = if (text.startsWith("<think>")) text.substringAfter("</think>", "").trim() else text
                check(translation.isNotEmpty() && response.tokensGenerated < limit) { "这段译文未完整生成，请重试或切换模型" }
                translated += translation
            }
            val result = translated.joinToString("\n\n")
            coroutineContext.ensureActive()
            writeCache(AtomicFile(cached), result)
            result
        }
    }

    suspend fun cachedTranslations(requests: List<TranslationRequest>): Map<TranslationRequest, String> = withContext(Dispatchers.IO) {
        requests.mapNotNull { request -> readCache(cacheFile(request))?.let { request to it } }.toMap()
    }

    private suspend fun load(file: InstalledTranslationModel): LlamaModel {
        loaded?.takeIf { it.first == file }?.let { return it.second }
        loaded?.second?.let(Llama::releaseModel)
        loaded = null
        val descriptor = try {
            downloads.openFile(file.downloadId)
        } catch (_: Exception) {
            error("模型文件无法读取，请在「翻译模型」中检查下载")
        }
        // 推理库打开此进程持有的下载文件描述符。保留描述符到 mmap 完成，避免额外复制权重。
        descriptor.use {
            val path = "/proc/self/fd/${it.fd}"
            val readable = runCatching { FileInputStream(path).close() }.isSuccess
            val stagedFile = if (readable) null else stageModel(it)
            try {
                return withContext(NonCancellable) {
                    Llama.loadModel(
                        stagedFile?.path ?: path,
                        LlamaConfig(contextSize = 2_048, threads = 3, temperature = 0f),
                    ).also { model -> loaded = file to model }
                }
            } catch (_: LlamaException.ModelLoadFailed) {
                error("当前设备无法载入 ${file.model.title}，请切换模型")
            } finally {
                stagedFile?.delete()
            }
        }
    }

    private suspend fun stageModel(descriptor: ParcelFileDescriptor): File {
        val file = File.createTempFile("translation-model-", ".gguf", app.cacheDir)
        try {
            // 部分系统允许文件描述符读取，但限制以 /proc/self/fd 重新打开同一文件。
            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor.fileDescriptor)).use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            return file
        } catch (error: Throwable) {
            file.delete()
            if (error is IOException) error("无法读取模型或临时空间不足，请检查存储空间")
            throw error
        }
    }

    suspend fun close() = withContext(Dispatchers.IO) {
        nativeLock.withLock {
            loaded?.second?.let(Llama::releaseModel)
            loaded = null
        }
    }

    private fun cacheKey(request: TranslationRequest): String {
        val key = "1\n${request.model.model.fileName}\n${request.language.name}\n${request.text}"
        return MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()).toHexString()
    }

    private fun cacheFile(request: TranslationRequest) = File(cacheDir, cacheKey(request))

    private fun readCache(file: File): String? =
        runCatching { file.readText() }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun writeCache(file: AtomicFile, text: String) {
        runCatching {
            cacheDir.mkdirs()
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
    TranslationModel.HY_MT3, TranslationModel.INDEX_TRANSLATE, TranslationModel.SEED_X ->
        "Translate the following segment into ${language.promptName}, only output the translation.\n\n$text"
    else -> "Translate the passage below into ${language.promptName}. Preserve paragraph breaks, names and numbers. " +
        "Only output the translation.\n\n$text"
}
