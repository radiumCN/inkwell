package com.radium.inkwell.util

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 反馈专用的有界、脱敏日志包，与开发者手动导出的原始运行日志隔离。调用方在 IO 线程执行。 */
internal object FeedbackLogArchive {
    suspend fun export(dir: File, pid: Int, deviceInfo: String, logFiles: List<File>): File {
        check(dir.isDirectory || dir.mkdirs())
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > TimeUnit.DAYS.toMillis(1) }
            ?.forEach { it.delete() }
        val out = File.createTempFile("feedback-", ".zip", dir)
        val snapshot = File(dir, "${out.name}.logcat")
        try {
            // Snapshot drains the operation queue first, including actions just before "Submit".
            val usage = UsageLog.snapshot()
            val logcatStatus = captureLogcat(snapshot, pid)
            val logcatAvailable = logcatStatus == "ok"
            coroutineContext.ensureActive()
            var remaining = 2 * 1024 * 1024
            ZipOutputStream(out.outputStream().buffered()).use { zip ->
                fun add(name: String, text: String) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(FeedbackLogSanitizer.sanitize(text).toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
                add("device.txt", deviceInfo + "\n包含最近的操作事件，采用有界滚动保存，并非全部历史。\n日志经过裁剪及基础脱敏，可能仍包含书名等信息。\n")
                // Already sanitized field-by-field; sanitizing the serialized JSON could break its syntax.
                zip.putNextEntry(ZipEntry("usage-events.jsonl"))
                zip.write(usage.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                if (!logcatAvailable) add("logcat-status.txt", "无法获取系统日志快照（$logcatStatus），已附带本地操作日志。\n")
                // Read file tails: recent errors and the previous crash matter most. Files may be rotating.
                val files = (if (logcatAvailable) listOf(snapshot) else emptyList()) + logFiles
                    .filter { System.currentTimeMillis() - it.lastModified() <= TimeUnit.DAYS.toMillis(3) }
                    .sortedWith(
                    compareByDescending<File> { it.name.endsWith(".crash") }.thenByDescending { it.lastModified() },
                )
                for (file in files) {
                    coroutineContext.ensureActive()
                    if (remaining <= 0) break
                    val text = runCatching {
                        RandomAccessFile(file, "r").use { input ->
                            val count = minOf(input.length(), 256L * 1024, remaining.toLong()).toInt()
                            val offset = input.length() - count
                            input.seek(offset)
                            val bytes = ByteArray(count)
                            input.readFully(bytes)
                            remaining -= count
                            val raw = bytes.toString(Charsets.UTF_8)
                            if (offset > 0) "[仅保留文件末尾]\n" + raw.substringAfter('\n', "") else raw
                        }
                    }.getOrElse { "[日志文件未能读取]\n" }
                    add(if (file == snapshot) "logcat-snapshot.txt" else file.name, text)
                }
            }
            check(out.length() <= 5L * 1024 * 1024) { "日志附件超过 5MB" }
            return out
        } catch (e: Throwable) {
            out.delete()
            throw e
        } finally {
            snapshot.delete()
        }
    }

    /** 系统日志是可选项。设备禁用 logcat 或进程超时也保留操作事件。 */
    private fun captureLogcat(snapshot: File, pid: Int): String {
        val process = try {
            ProcessBuilder(
                "logcat", "-d", "-t", "1500", "-b", "main,system,crash", "-v", "threadtime",
                "--pid=$pid",
            ).redirectErrorStream(true).redirectOutput(snapshot).start()
        } catch (_: IOException) {
            return "start_failed"
        } catch (_: SecurityException) {
            return "denied"
        }
        return try {
            when {
                !process.waitFor(5, TimeUnit.SECONDS) -> "timeout"
                process.exitValue() != 0 -> "exit_error"
                snapshot.length() == 0L -> "empty"
                else -> "ok"
            }
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
