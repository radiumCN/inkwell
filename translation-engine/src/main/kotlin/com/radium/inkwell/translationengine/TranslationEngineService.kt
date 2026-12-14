package com.radium.inkwell.translationengine

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.radium.inkwell.translation.ITranslationEngine
import com.radium.inkwell.translation.TranslationEngineContract as Contract
import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaException
import dev.ffmpegkit.llama.LlamaModel
import java.io.FileInputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking

class TranslationEngineService : Service() {
    private var loaded: Pair<Long, LlamaModel>? = null
    @Volatile private var destroyed = false

    private val binder = object : ITranslationEngine.Stub() {
        override fun translate(model: ParcelFileDescriptor, downloadId: Long, prompt: String, maxTokens: Int): Bundle =
            model.use { descriptor ->
                enforceCallingPermission("$packageName.BIND", "Inkwell 翻译引擎")
                require(downloadId > 0 && prompt.length <= Contract.MAX_PROMPT_LENGTH)
                require(maxTokens in 1..Contract.MAX_OUTPUT_TOKENS)
                try {
                    worker.submit<Bundle> {
                        check(!destroyed)
                        runBlocking {
                            val result = Llama.complete(load(descriptor, downloadId), prompt, maxTokens = maxTokens)
                            Bundle().apply {
                                putString(Contract.TEXT, result.text)
                                putInt(Contract.TOKENS, result.tokensGenerated)
                            }
                        }
                    }.get()
                } catch (error: ExecutionException) {
                    val message = when (error.cause) {
                        is LlamaException.ModelLoadFailed -> "当前设备无法载入这个模型，请切换模型"
                        is LinkageError -> "当前设备无法运行此翻译引擎"
                        else -> "翻译引擎处理失败，请重试或切换模型"
                    }
                    Bundle().apply { putString(Contract.ERROR, message) }
                }
            }
    }

    override fun onCreate() {
        super.onCreate()
        // 进程被终止时 finally 可能没有执行。与模型加载、推理和释放共用串行队列，
        // 旧请求完成后、新请求开始前才会清理，不会与正在复制或加载的模型竞争。
        worker.execute { ModelStaging.pruneOrphans(cacheDir) }
    }

    override fun onBind(intent: Intent) = binder

    override fun onDestroy() {
        destroyed = true
        worker.execute { releaseModel() }
        super.onDestroy()
    }

    private suspend fun load(descriptor: ParcelFileDescriptor, downloadId: Long): LlamaModel {
        loaded?.takeIf { it.first == downloadId }?.let { return it.second }
        releaseModel()
        val path = "/proc/self/fd/${descriptor.fd}"
        // 权重可直接映射时保留文件描述符，只在系统限制重开或句柄不可定位时暂存。
        val readable = descriptor.statSize >= 0 && runCatching { FileInputStream(path).close() }.isSuccess
        val staged = if (readable) null else ModelStaging.create(cacheDir)
        try {
            staged?.let { file ->
                ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(descriptor.fileDescriptor)).use { input ->
                    file.outputStream().use { input.copyTo(it, bufferSize = 256 * 1024) }
                }
            }
            return Llama.loadModel(
                staged?.path ?: path,
                LlamaConfig(contextSize = 2_048, threads = 3, temperature = 0f),
            ).also { loaded = downloadId to it }
        } finally {
            staged?.delete()
        }
    }

    private fun releaseModel() {
        loaded?.second?.let(Llama::releaseModel)
        loaded = null
    }

    private companion object {
        // 同一进程内按顺序处理推理与解绑后的释放，避免同时保留两份模型。
        val worker = Executors.newSingleThreadExecutor()
    }
}
