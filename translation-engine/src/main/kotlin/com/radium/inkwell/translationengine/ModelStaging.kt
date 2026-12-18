package com.radium.inkwell.translationengine

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** 仅由翻译引擎的单线程 worker 使用。用户下载的权重通过文件描述符传入，绝不在这里查找。 */
internal object ModelStaging {
    private const val PREFIX = "translation-model-"
    private const val SUFFIX = ".gguf"
    private val tempName = Regex("translation-model-[0-9]{1,20}[.]gguf")

    fun create(cacheDir: File): File = File.createTempFile(PREFIX, SUFFIX, cacheDir)

    fun pruneOrphans(cacheDir: File) {
        if (!Files.isDirectory(cacheDir.toPath(), NOFOLLOW_LINKS)) return
        cacheDir.listFiles()?.forEach { file ->
            // 只认引擎私有缓存根下新旧版本 createTempFile 生成的十进制随机文件名。
            if (tempName.matches(file.name) && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)) file.delete()
        }
    }
}
