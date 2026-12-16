package com.radium.inkwell.data.repo

import android.app.DownloadManager
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.net.toUri
import java.io.File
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
    /** 来自 `MediaStore.Downloads` 兜底扫描时的内容 URI（系统清理 `DownloadManager` 历史后仍可直接读取）。 */
    val mediaUri: Uri? = null,
    /** 来自 `Download/Inkwell` 直接文件兜底时的本地文件。 */
    val localFile: File? = null,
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

    fun read(): Map<TranslationModel, TranslationModelDownload> {
        val fromManager = readDownloadManager()
        val missing = TranslationModel.entries.filterTo(HashSet()) { model ->
            val current = fromManager[model]
            current == null || (current.status != DownloadManager.STATUS_SUCCESSFUL && !current.active)
        }
        if (missing.isEmpty()) return fromManager
        val fromStorage = readStorageFallback(missing)
        return mergeModelDownloads(fromManager, fromStorage)
    }

    private fun readDownloadManager(): Map<TranslationModel, TranslationModelDownload> = buildMap {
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
                // 下载完成的记录可能还在，文件已被用户移走、删除，或系统撤回了旧记录的访问句柄。
                if (downloadStatus == DownloadManager.STATUS_SUCCESSFUL) {
                    val readable = try {
                        manager.openDownloadedFile(downloadId).use { pfd ->
                            pfd.statSize < 0 || pfd.statSize == model.sizeBytes
                        }
                    } catch (_: FileNotFoundException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    } catch (_: IllegalArgumentException) {
                        false
                    }
                    if (!readable) continue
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

    /**
     * 系统 `DownloadManager` 在部分机型上会自动清理超过 7~14 天的已完成记录，但 `Download/Inkwell/` 下的
     * 模型文件仍在。这里通过 `MediaStore.Downloads`（免额外存储权限）与直接文件校验补回已下载状态。
     */
    private fun readStorageFallback(wanted: Set<TranslationModel>): Map<TranslationModel, TranslationModelDownload> {
        val recovered = LinkedHashMap<TranslationModel, TranslationModelDownload>()
        val matchedExact = HashSet<TranslationModel>()
        val matchedMediaId = HashMap<TranslationModel, Long>()
        try {
            val resolver = appContext.contentResolver
            val projection = arrayOf(
                MediaStore.Downloads._ID,
                MediaStore.Downloads.DISPLAY_NAME,
                MediaStore.Downloads.SIZE,
            )
            val selection = "${MediaStore.Downloads.RELATIVE_PATH} IN (?, ?) AND ${MediaStore.Downloads.IS_PENDING} = 0"
            val args = arrayOf(RELATIVE_DIR_SLASH, RELATIVE_DIR_NO_SLASH)
            resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, projection, selection, args, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.DISPLAY_NAME)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Downloads.SIZE)
                while (cursor.moveToNext()) {
                    val displayName = cursor.getString(nameCol) ?: continue
                    val (model, exact) = matchTranslationModelFileName(displayName) ?: continue
                    if (model !in wanted) continue
                    val reportedSize = cursor.getLong(sizeCol)
                    if (reportedSize > 0L && reportedSize != model.sizeBytes) continue
                    val mediaId = cursor.getLong(idCol)
                    val prevExact = model in matchedExact
                    val prevId = matchedMediaId[model] ?: -1L
                    if (prevExact && !exact) continue
                    if (prevExact == exact && prevId >= mediaId) continue

                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, mediaId)
                    val valid = try {
                        resolver.openFileDescriptor(uri, "r")?.use { pfd ->
                            pfd.statSize == model.sizeBytes || (pfd.statSize < 0L && reportedSize == model.sizeBytes)
                        } == true
                    } catch (_: FileNotFoundException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    } catch (_: IllegalArgumentException) {
                        false
                    }
                    if (!valid) continue
                    if (exact) matchedExact.add(model)
                    matchedMediaId[model] = mediaId
                    recovered[model] = TranslationModelDownload(
                        id = mediaStoreCacheKey(mediaId),
                        status = DownloadManager.STATUS_SUCCESSFUL,
                        reason = 0,
                        percent = null,
                        mediaUri = uri,
                    )
                }
            }
        } catch (_: Exception) {
            // 部分精简或受限 ROM 可能无法查询 MediaStore.Downloads，静默回退到 DownloadManager 结果。
        }
        val stillMissing = wanted - recovered.keys
        if (stillMissing.isNotEmpty()) {
            try {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Inkwell")
                for (model in stillMissing) {
                    val file = File(dir, model.fileName)
                    if (file.isFile && file.canRead() && file.length() == model.sizeBytes) {
                        recovered[model] = TranslationModelDownload(
                            id = localFileCacheKey(model),
                            status = DownloadManager.STATUS_SUCCESSFUL,
                            reason = 0,
                            percent = null,
                            localFile = file,
                        )
                    }
                }
            } catch (_: Exception) {
                // 分区存储下若无直接文件访问权则跳过。
            }
        }
        return recovered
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
        when {
            current.mediaUri != null -> {
                check(appContext.contentResolver.delete(current.mediaUri, null, null) > 0)
                removeStaleFailedRows(model)
            }
            current.localFile != null -> {
                check(current.localFile.delete())
                removeStaleFailedRows(model)
            }
            else -> check(manager.remove(id) > 0)
        }
    }

    private fun removeStaleFailedRows(model: TranslationModel) {
        try {
            val ids = mutableListOf<Long>()
            manager.query(DownloadManager.Query())?.use { cursor ->
                val titleCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
                val idCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val statusCol = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                while (cursor.moveToNext()) {
                    if (cursor.getString(titleCol) == model.fileName &&
                        cursor.getInt(statusCol) == DownloadManager.STATUS_FAILED
                    ) {
                        ids += cursor.getLong(idCol)
                    }
                }
            }
            if (ids.isNotEmpty()) manager.remove(*ids.toLongArray())
        } catch (_: Exception) {
            // 清理残留失败队列项不影响主流程。
        }
    }

    fun openFile(download: TranslationModelDownload): ParcelFileDescriptor = when {
        download.mediaUri != null -> checkNotNull(appContext.contentResolver.openFileDescriptor(download.mediaUri, "r"))
        download.localFile != null -> ParcelFileDescriptor.open(download.localFile, ParcelFileDescriptor.MODE_READ_ONLY)
        else -> manager.openDownloadedFile(download.id)
    }

    private companion object {
        val modelsByFileName = TranslationModel.entries.associateBy { it.fileName }
        val lock = Any()
        const val RELATIVE_DIR_SLASH = "Download/Inkwell/"
        const val RELATIVE_DIR_NO_SLASH = "Download/Inkwell"
    }
}

private val DUPLICATE_SUFFIX_REGEX = Regex("""^(.+?)(?:-\d+| \(\d+\))(\.gguf)$""")
private const val MEDIA_STORE_KEY_BIT = 1L shl 62
private const val LOCAL_FILE_KEY_BIT = 1L shl 61
private val MODELS_BY_FILE_NAME = TranslationModel.entries.associateBy { it.fileName }

/** 匹配 `Download/Inkwell/` 中的模型文件名；同时兼容系统下载冲突生成的 `-1` / ` (1)` 后缀（调用方再按精确字节数校验）。 */
internal fun matchTranslationModelFileName(displayName: String): Pair<TranslationModel, Boolean>? {
    MODELS_BY_FILE_NAME[displayName]?.let { return it to true }
    val match = DUPLICATE_SUFFIX_REGEX.matchEntire(displayName) ?: return null
    val baseName = match.groupValues[1] + match.groupValues[2]
    val model = MODELS_BY_FILE_NAME[baseName] ?: return null
    return model to false
}

/** 构造严格为正且不与 `DownloadManager` 队列 ID 碰撞的翻译引擎模型缓存键。 */
internal fun mediaStoreCacheKey(mediaId: Long): Long =
    MEDIA_STORE_KEY_BIT or (mediaId and (MEDIA_STORE_KEY_BIT - 1L))

internal fun localFileCacheKey(model: TranslationModel): Long =
    LOCAL_FILE_KEY_BIT or (model.ordinal + 1L)

/** 合并 `DownloadManager` 状态与 `MediaStore` 兜底结果：活跃或已成功的队列记录优先，丢失或失败时由完整本地文件兜底恢复。 */
internal fun mergeModelDownloads(
    fromManager: Map<TranslationModel, TranslationModelDownload>,
    fromStorage: Map<TranslationModel, TranslationModelDownload>,
): Map<TranslationModel, TranslationModelDownload> {
    if (fromStorage.isEmpty()) return fromManager
    val merged = LinkedHashMap(fromManager)
    for ((model, stored) in fromStorage) {
        val existing = merged[model]
        if (existing == null || (existing.status != DownloadManager.STATUS_SUCCESSFUL && !existing.active)) {
            merged[model] = stored
        }
    }
    return merged
}
