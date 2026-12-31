package com.radium.inkwell.data.repo

import android.app.DownloadManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TranslationModelDownloadsTest {

    @Test
    fun `精确与冲突后缀文件名均能匹配到对应翻译模型`() {
        val exact = matchTranslationModelFileName("Hy-MT3-1.8B-Q4_K_M.gguf")
        assertEquals(TranslationModel.HY_MT3 to true, exact)

        val dashSuffix = matchTranslationModelFileName("Hy-MT3-1.8B-Q4_K_M-1.gguf")
        assertEquals(TranslationModel.HY_MT3 to false, dashSuffix)

        val parenSuffix = matchTranslationModelFileName("Qwen3.5-0.8B-Q4_0 (2).gguf")
        assertEquals(TranslationModel.QWEN to false, parenSuffix)

        assertNull(matchTranslationModelFileName("Hy-MT3-1.8B-Q4_K_M.gguf.part"))
        assertNull(matchTranslationModelFileName("unknown-model.gguf"))
        assertNull(matchTranslationModelFileName("EuroLLM-1.7B-Instruct.Q4_K_M.gguf"))
        assertNull(matchTranslationModelFileName("Seed-X-PPO-7B.Q4_K_M.gguf"))
        assertTrue(TranslationModel.entries.all { it.source == TranslationDownloadSource.MODELSCOPE })
    }

    @Test
    fun `MediaStore 与本地文件缓存键严格为正且不与下载队列 ID 碰撞`() {
        val mediaKey = mediaStoreCacheKey(42L)
        val localKey = localFileCacheKey(TranslationModel.HY_MT3)
        assertTrue(mediaKey > 0L)
        assertTrue(localKey > 0L)
        assertTrue(mediaKey != 42L)
        assertTrue(mediaKey != localKey)
        // 不同模型对应唯一正数键
        val allLocalKeys = TranslationModel.entries.map(::localFileCacheKey).toSet()
        assertEquals(TranslationModel.entries.size, allLocalKeys.size)
    }

    @Test
    fun `DownloadManager 历史被清空或同名失败时由存储兜底恢复已下载状态`() {
        val recovered = TranslationModelDownload(
            id = mediaStoreCacheKey(1001L),
            status = DownloadManager.STATUS_SUCCESSFUL,
            reason = 0,
            percent = null,
        )
        val failedDuplicate = TranslationModelDownload(
            id = 55L,
            status = DownloadManager.STATUS_FAILED,
            reason = DownloadManager.ERROR_FILE_ALREADY_EXISTS,
            percent = null,
        )
        val activeDownload = TranslationModelDownload(
            id = 88L,
            status = DownloadManager.STATUS_RUNNING,
            reason = 0,
            percent = 45,
        )
        val managerSuccess = TranslationModelDownload(
            id = 77L,
            status = DownloadManager.STATUS_SUCCESSFUL,
            reason = 0,
            percent = null,
        )

        // 1. 历史记录被系统清理后，直接恢复为已下载
        val fromMissing = mergeModelDownloads(
            fromManager = emptyMap(),
            fromStorage = mapOf(TranslationModel.HY_MT3 to recovered),
        )
        assertEquals(recovered, fromMissing[TranslationModel.HY_MT3])

        // 2. DownloadManager 留下同名失败项时，完整本地文件优先覆盖为已下载
        val fromFailed = mergeModelDownloads(
            fromManager = mapOf(TranslationModel.HY_MT3 to failedDuplicate),
            fromStorage = mapOf(TranslationModel.HY_MT3 to recovered),
        )
        assertEquals(recovered, fromFailed[TranslationModel.HY_MT3])

        // 3. 队列中已成功或正在下载的任务不被兜底记录覆盖
        val keepManager = mergeModelDownloads(
            fromManager = mapOf(
                TranslationModel.HY_MT3 to managerSuccess,
                TranslationModel.QWEN to activeDownload,
            ),
            fromStorage = mapOf(
                TranslationModel.HY_MT3 to recovered,
                TranslationModel.QWEN to recovered,
            ),
        )
        assertEquals(managerSuccess, keepManager[TranslationModel.HY_MT3])
        assertEquals(activeDownload, keepManager[TranslationModel.QWEN])
        assertFalse(recovered.active)
    }
}
