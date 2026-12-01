package com.radium.inkwell.data.repo

import android.app.DownloadManager
import android.content.Context
import android.os.Environment
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import java.io.FileNotFoundException

internal enum class TranslationDownloadSource(val label: String) {
    MODELSCOPE("魔搭"),
    HUGGING_FACE("Hugging Face");

    fun url(repository: String, fileName: String): String = when (this) {
        MODELSCOPE -> "https://modelscope.cn/api/v1/models/$repository/repo?Revision=master&FilePath=$fileName"
        HUGGING_FACE -> "https://huggingface.co/$repository/resolve/main/$fileName"
    }
}

internal enum class TranslationModel(
    val title: String,
    val publisher: String,
    val quantization: String,
    val sizeBytes: Long,
    val fileName: String,
    val source: TranslationDownloadSource,
    private val repository: String,
    val note: String? = null,
) {
    HY_MT2(
        title = "Hy-MT2 1.8B",
        publisher = "腾讯混元",
        quantization = "1.25-bit STQ",
        sizeBytes = 461_860_800,
        fileName = "Hy-MT2-1.8B-1.25Bit.gguf",
        source = TranslationDownloadSource.MODELSCOPE,
        repository = "Tencent-Hunyuan/Hy-MT2-1.8B-1.25Bit-GGUF",
    ),
    HY_MT3(
        title = "Hy-MT3 1.8B",
        publisher = "腾讯混元",
        quantization = "Q4_K_M",
        sizeBytes = 1_348_432_160,
        fileName = "Hy-MT3-1.8B-Q4_K_M.gguf",
        source = TranslationDownloadSource.MODELSCOPE,
        repository = "Tencent-Hunyuan/Hy-MT3-1.8B-GGUF",
    ),
    QWEN(
        title = "Qwen3.5 0.8B",
        publisher = "阿里通义千问",
        quantization = "Q4_0",
        sizeBytes = 563_036_064,
        fileName = "Qwen3.5-0.8B-Q4_0.gguf",
        source = TranslationDownloadSource.MODELSCOPE,
        repository = "ggml-org/Qwen3.5-0.8B-GGUF",
        note = "通用模型 · llama.cpp 量化",
    ),
    INDEX_TRANSLATE(
        title = "Index-Translate 2B",
        publisher = "哔哩哔哩",
        quantization = "Q4_K_M",
        sizeBytes = 1_312_164_352,
        fileName = "Index-Translate-2B.Q4_K_M.gguf",
        source = TranslationDownloadSource.MODELSCOPE,
        repository = "IndexTeam/Index-Translate-2B-GGUF",
    ),
    SEED_X(
        title = "Seed-X-PPO 7B",
        publisher = "字节跳动 Seed",
        quantization = "Q4_K_M",
        sizeBytes = 4_557_582_496,
        fileName = "Seed-X-PPO-7B.Q4_K_M.gguf",
        source = TranslationDownloadSource.HUGGING_FACE,
        repository = "laelhalawani/Seed-X-PPO-7B-GGUF",
        note = "专用翻译 · 社区量化",
    ),
    MIMO(
        title = "MiMo-VL 7B SFT",
        publisher = "小米 MiMo",
        quantization = "Q4_K_M",
        sizeBytes = 4_684_340_672,
        fileName = "XiaomiMiMo_MiMo-VL-7B-SFT-2508-Q4_K_M.gguf",
        source = TranslationDownloadSource.MODELSCOPE,
        repository = "bartowski/XiaomiMiMo_MiMo-VL-7B-SFT-2508-GGUF",
        note = "通用模型 · 社区量化",
    ),
    EUROLLM(
        title = "EuroLLM 1.7B Instruct",
        publisher = "EuroLLM 项目",
        quantization = "Q4_K_M",
        sizeBytes = 1_045_157_088,
        fileName = "EuroLLM-1.7B-Instruct.Q4_K_M.gguf",
        source = TranslationDownloadSource.HUGGING_FACE,
        repository = "mradermacher/EuroLLM-1.7B-Instruct-GGUF",
        note = "社区量化",
    );

    val url: String get() = source.url(repository, fileName)
    val supportsReader: Boolean get() = this != HY_MT2
}

internal data class TranslationModelDownload(
    val id: Long,
    val status: Int,
    val reason: Int,
    val percent: Int?,
) {
    val active: Boolean get() = status in activeStatuses

    private companion object {
        val activeStatuses = setOf(
            DownloadManager.STATUS_PENDING,
            DownloadManager.STATUS_RUNNING,
            DownloadManager.STATUS_PAUSED,
        )
    }
}

internal class TranslationModelDownloads(context: Context) {
    private val appContext = context.applicationContext
    private val manager: DownloadManager
        get() = checkNotNull(appContext.getSystemService(DownloadManager::class.java))

    fun read(): Map<TranslationModel, TranslationModelDownload> = buildMap {
        val cursor = checkNotNull(manager.query(DownloadManager.Query()))
        cursor.use {
            val title = it.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
            val id = it.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val status = it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val reason = it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            val downloaded = it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            while (it.moveToNext()) {
                val model = modelsByFileName[it.getString(title)] ?: continue
                val downloadId = it.getLong(id)
                if ((get(model)?.id ?: -1L) >= downloadId) continue
                val downloadStatus = it.getInt(status)
                val bytes = it.getLong(downloaded)
                // 下载完成的记录可能还在，文件已经被用户移走或删除。
                if (downloadStatus == DownloadManager.STATUS_SUCCESSFUL) {
                    try {
                        manager.openDownloadedFile(downloadId).close()
                    } catch (_: FileNotFoundException) {
                        continue
                    }
                }
                val invalid = downloadStatus == DownloadManager.STATUS_SUCCESSFUL && bytes != model.sizeBytes
                put(
                    model,
                    TranslationModelDownload(
                        id = downloadId,
                        status = if (invalid) DownloadManager.STATUS_FAILED else downloadStatus,
                        reason = it.getInt(reason),
                        percent = (bytes * 100 / model.sizeBytes).coerceIn(0, 100).toInt()
                            .takeIf { downloadStatus == DownloadManager.STATUS_RUNNING && bytes > 0 },
                    ),
                )
            }
        }
    }

    fun start(model: TranslationModel) = synchronized(lock) {
        val existing = read()[model]
        if (existing?.status == DownloadManager.STATUS_FAILED &&
            existing.reason != DownloadManager.ERROR_FILE_ALREADY_EXISTS
        ) {
            manager.remove(existing.id)
        } else if (existing?.active == true || existing?.status == DownloadManager.STATUS_SUCCESSFUL) {
            return@synchronized
        }

        val request = DownloadManager.Request(model.url.toUri())
            .setTitle(model.fileName)
            .setMimeType("application/octet-stream")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Inkwell/${model.fileName}")
        check(manager.enqueue(request) != -1L)
    }

    fun cancel(model: TranslationModel, id: Long): Unit = synchronized(lock) {
        val current = read()[model]
        if (current?.id == id && current.active) manager.remove(id)
    }

    fun uninstall(model: TranslationModel, id: Long): Unit = synchronized(lock) {
        val current = read()[model] ?: return@synchronized
        check(current.id == id && current.status == DownloadManager.STATUS_SUCCESSFUL)
        check(manager.remove(id) > 0)
    }

    fun openFile(id: Long): ParcelFileDescriptor = manager.openDownloadedFile(id)

    private companion object {
        val modelsByFileName = TranslationModel.entries.associateBy { it.fileName }
        val lock = Any()
    }
}
