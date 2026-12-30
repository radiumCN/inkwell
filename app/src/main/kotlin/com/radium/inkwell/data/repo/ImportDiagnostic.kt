package com.radium.inkwell.data.repo

import com.radium.inkwell.core.model.BookParseException
import com.radium.inkwell.util.UsageLog
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
enum class ImportMethod(val label: String) {
    FILE("手动选择文件"), FOLDER("手动导入目录"), AUTO_SCAN("自动扫描"), SCAN("立即扫描"), EXTERNAL("外部打开"),
}

@Serializable
enum class ImportStage(val label: String) {
    OPEN("打开文件"), COPY("复制文件"), PARSE("解析书籍"), COVER("保存封面"), MATCH("核对书架"),
    COMPARE("比较版本"), SAVE("写入书架"), UNKNOWN("导入"),
}

@Serializable
enum class ImportProblem(val title: String, val detail: String, val suggestion: String) {
    PERMISSION_REVOKED("文件访问权限已失效", "当前无法使用上次授予的权限读取这个文件。", "请在系统文件选择器中重新选择这本书，无需导入整个文件夹。"),
    NOT_FOUND("找不到文件", "文件可能已移动、删除，或尚未下载到本机。", "请确认文件可用后重新选择。"),
    READ_TIMEOUT("读取文件超时", "文件提供方未能及时返回数据。", "请确认文件已下载到本机，稍后重试。"),
    READ_FAILED("无法读取文件", "文件提供方未能完整提供文件内容。", "请先用文件管理器确认文件可以打开，再重试。"),
    INCOMPLETE_COPY("文件未读取完整", "实际读取的内容少于文件标明的大小。", "请等待文件下载或同步完成，再重试。"),
    NO_SPACE("存储空间不足", "本机没有足够空间保存书籍。", "请清理存储空间后再重试。"),
    EMPTY_FILE("文件内容为空", "没有读到可导入的书籍内容。", "请确认文件下载完整，或重新选择包含正文的文件。"),
    FORMAT_MISMATCH("无法识别文件格式", "文件格式不受支持，或内容与扩展名不符。", "请检查原文件，选择 TXT、EPUB、MOBI、AZW 或 AZW3 文件。"),
    EPUB_CONTAINER_MISSING("缺少 EPUB 结构文件", "未找到 META-INF/container.xml，无法读取这本书的内容。", "请先备份原文件，再用完整的 EPUB 文件替换它，然后重试。"),
    EPUB_PACKAGE_MISSING("找不到 EPUB 书籍清单", "结构文件未指定有效的 OPF 路径，或对应文件缺失。", "请重新获取完整的 EPUB 文件后重试。"),
    EPUB_SPINE_EMPTY("EPUB 缺少正文目录", "书籍清单中没有可用的正文顺序。", "请检查原文件或重新导出 EPUB。"),
    EPUB_ARCHIVE_INVALID("无法打开 EPUB 压缩包", "压缩包不完整或格式不正确。", "请确认下载完成，或重新获取完整的 EPUB 文件。"),
    PROTECTED("书籍受 DRM 保护", "该文件需要授权的阅读应用才能打开。", "请使用原阅读应用，或选择可直接阅读的版本。"),
    UNSUPPORTED("不支持此书的编码或压缩方式", "当前解析器暂不支持文件中的部分特性。", "请使用支持的格式重新导出。"),
    DAMAGED("无法解析书籍", "书籍的内部结构或内容无法读取。", "请确认文件完整。如其他应用可以正常阅读，可反馈问题。"),
    AMBIGUOUS_TXT("多本同名 TXT 内容一致", "书架中有多个可能匹配的条目，无法确定对应的阅读进度。", "请先整理重复书籍，再重试。"),
    ORIGINAL_MISMATCH("文件与原书不符", "同名书籍的格式、版本或目录不同，无法安全恢复原书。", "请选择原文件。如需更换版本，请使用「检查本地更新」。"),
    SHELF_CHANGED("书架条目已变更", "导入时书架上的对应记录发生了变化。", "请等书架同步完成后重试。"),
    UNKNOWN("原因待确认", "未能确定具体原因。", "请稍后重试。如仍然失败，可附带运行日志反馈问题。"),
    LEGACY("上次导入失败", "旧版本未记录具体失败原因。", "请重试一次，以获取本次导入的详细信息。");

    val reselect get() = this == PERMISSION_REVOKED || this == NOT_FOUND
}

/** 只有固定分类、随机编号和计数能进入日志或反馈路由。文件名与 URI 只保存在本地失败记录中。 */
@Serializable
data class ImportDiagnostic(
    val id: String,
    val method: ImportMethod,
    val format: String,
    val stage: ImportStage,
    val problem: ImportProblem,
    val exception: String,
    val durationMs: Long,
    val retries: Int,
    val batchId: String = id.substringBefore('-'),
    val reopenCount: Int = 0,
) {
    val reason get() = if (problem == ImportProblem.UNKNOWN) "${stage.label}失败，原因待确认" else problem.title
    val code get() = problem.name.lowercase()

    internal fun log(event: String = "bookshelf.import.file_failed") {
        UsageLog.event(
            event, "diagnostic_id" to id, "method" to method.name.lowercase(), "format" to format,
            "stage" to stage.name.lowercase(), "reason" to code, "exception" to exception,
            "duration_ms" to durationMs, "retry_count" to retries, "outcome" to "failed",
            "batch_id" to batchId, "stream_reopens" to reopenCount,
        )
    }
}

internal class ImportException(val problem: ImportProblem, message: String = problem.title) : IllegalStateException(message)

/** 每次尝试独立记录阶段，回滚时不修改。重试沿用本机保存的随机编号，不依赖文件名或跨会话哈希。 */
internal class ImportAttempt(
    val method: ImportMethod,
    val id: String = newBatchId() + "-01",
    val retries: Int = 0,
    val batchId: String = id.substringBefore('-'),
) {
    private val started = System.nanoTime()
    var stage = ImportStage.OPEN
    var format = "未知"
    var reopenCount = 0
    val durationMs get() = (System.nanoTime() - started) / 1_000_000

    fun failure(error: Exception): ImportDiagnostic {
        val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
        val problem = classifyImportFailure(stage, causes)
        // 发布包会混淆应用内的异常类名。固定内部类型，其余仅取平台异常类名。
        val exception = when (val cause = causes.last()) {
            is BookParseException.Corrupted -> "BookParseException.Corrupted"
            is BookParseException.DrmProtected -> "BookParseException.DrmProtected"
            is BookParseException.UnsupportedFeature -> "BookParseException.UnsupportedFeature"
            is AmbiguousTxtImportException -> "AmbiguousTxtImportException"
            is ImportException -> "ImportException"
            else -> cause.javaClass.simpleName.take(64)
        }
        return ImportDiagnostic(id, method, format, stage, problem, exception, durationMs, retries, batchId, reopenCount)
    }

    fun logSuccess(outcome: String) {
        if (retries == 0 && reopenCount == 0) return
        UsageLog.event(
            "bookshelf.import.retry_result", "diagnostic_id" to id, "method" to method.name.lowercase(),
            "format" to format, "stage" to stage.name.lowercase(), "duration_ms" to durationMs,
            "retry_count" to retries, "outcome" to outcome,
            "batch_id" to batchId, "stream_reopens" to reopenCount,
        )
    }
}

internal fun newBatchId(): String = UUID.randomUUID().toString().take(8).uppercase()

private fun classifyImportFailure(stage: ImportStage, causes: List<Throwable>): ImportProblem {
    causes.filterIsInstance<ImportException>().firstOrNull()?.let { return it.problem }
    val parsing = causes.filterIsInstance<BookParseException.Corrupted>().firstOrNull()
    val reading = stage == ImportStage.OPEN || stage == ImportStage.COPY
    return when {
        causes.any { it is AmbiguousTxtImportException } -> ImportProblem.AMBIGUOUS_TXT
        causes.any { it is BookParseException.DrmProtected } -> ImportProblem.PROTECTED
        causes.any { it is BookParseException.UnsupportedFeature } -> ImportProblem.UNSUPPORTED
        causes.any { it is SocketTimeoutException } -> ImportProblem.READ_TIMEOUT
        causes.any {
            (it is IOException && it.message?.contains("ENOSPC") == true) || it.javaClass.simpleName == "SQLiteFullException"
        } -> ImportProblem.NO_SPACE
        reading && causes.any { it is SecurityException } -> ImportProblem.PERMISSION_REVOKED
        stage == ImportStage.OPEN && causes.any { it is FileNotFoundException } -> ImportProblem.NOT_FOUND
        reading && causes.any { it is IOException } -> ImportProblem.READ_FAILED
        parsing != null && stage == ImportStage.PARSE -> when (parsing.issue) {
            BookParseException.Issue.EPUB_CONTAINER -> ImportProblem.EPUB_CONTAINER_MISSING
            BookParseException.Issue.EPUB_PACKAGE -> ImportProblem.EPUB_PACKAGE_MISSING
            BookParseException.Issue.EPUB_SPINE -> ImportProblem.EPUB_SPINE_EMPTY
            BookParseException.Issue.EPUB_ARCHIVE -> ImportProblem.EPUB_ARCHIVE_INVALID
            BookParseException.Issue.EMPTY -> ImportProblem.EMPTY_FILE
            BookParseException.Issue.FORMAT -> ImportProblem.FORMAT_MISMATCH
            BookParseException.Issue.DAMAGED -> ImportProblem.DAMAGED
        }
        else -> ImportProblem.UNKNOWN
    }
}
