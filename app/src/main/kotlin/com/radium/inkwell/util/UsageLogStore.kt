package com.radium.inkwell.util

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal class LogDeletionFailed(val removed: Int) : java.io.IOException("部分日志未能删除")

/** 不以 exists() 返回 false 判定成功，无权查询文件时也会返回 false。 */
internal fun removeLogFiles(files: List<File>): Int {
    var removed = 0
    var failed = false
    for (file in files) {
        try {
            if (Files.deleteIfExists(file.toPath())) removed++
        } catch (_: java.io.IOException) {
            failed = true
        } catch (_: SecurityException) {
            failed = true
        }
    }
    if (failed) throw LogDeletionFailed(removed)
    return removed
}

/** Bounded local diagnostic history. Used only by the single writer (or its crash handler). */
internal class UsageLogStore(
    private val directory: File,
    private val fileBytes: Int = 256 * 1024,
    private val fileCount: Int = 4,
    private val retentionMillis: Long = 7L * 24 * 60 * 60 * 1000,
    private val release: LogRelease? = null,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private fun file(index: Int) = File(directory, "usage-$index.jsonl")
    private val pending = File(directory, "usage-prune.tmp")
    private var nextExpiry = Long.MIN_VALUE
    private var cleared = false
    private val timestamp = Regex("\"time\"\\s*:\\s*\"([^\"]*)\"")

    // 升级后的首轮清理也移除旧手势事件中的像素坐标，避免它们继续进入反馈档案。
    private fun withoutLegacyCoordinates(line: String): String? {
        if ("swipe_start_px" !in line && "swipe_end_px" !in line) return line
        return try {
            val event = Json.parseToJsonElement(line).jsonObject
            val fields = event["fields"]?.jsonObject ?: return null
            val filtered = JsonObject(fields - "swipe_start_px" - "swipe_end_px")
            JsonObject(event + ("fields" to filtered)).toString()
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun eventTime(line: String, fallback: Long): Long {
        val value = timestamp.find(line)?.groupValues?.get(1) ?: return fallback
        return try {
            Instant.parse(value).toEpochMilli()
        } catch (_: DateTimeParseException) {
            Long.MIN_VALUE
        } catch (_: ArithmeticException) {
            Long.MIN_VALUE
        }
    }

    @Synchronized
    fun append(line: String) {
        var bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        require(bytes.size <= fileBytes)
        check(directory.isDirectory || directory.mkdirs())
        val current = now()
        if (current >= nextExpiry) prune(current)
        val time = eventTime(line, current)
        if (time <= current - retentionMillis) return
        recoverTail()
        val output = file(0)
        val length = output.length()
        val rotate = length + bytes.size > fileBytes
        // 同一进程可能跨越全部轮转文件。只在新文件的首条补充版本，不挤占业务字段。
        if (release != null && (rotate || length == 0L)) {
            val start = when {
                rotate -> "rotation"
                cleared -> "cleared"
                else -> "unknown"
            }
            bytes = (release.attach(line, start) + "\n").toByteArray(Charsets.UTF_8)
            require(bytes.size <= fileBytes)
        }
        if (rotate) {
            check(!file(fileCount - 1).exists() || file(fileCount - 1).delete())
            for (index in fileCount - 2 downTo 0) {
                if (file(index).exists()) check(file(index).renameTo(file(index + 1)))
            }
        }
        output.appendBytes(bytes)
        cleared = false
        nextExpiry = minOf(nextExpiry, time + retentionMillis)
    }

    /** Take whole UTF-8 JSON lines, in chronological order, without loading unbounded files. */
    @Synchronized
    fun snapshot(maxBytes: Int = 512 * 1024, footer: String = ""): String {
        val window = UsageLogWindow()
        prune(now(), window)
        return window.render(maxBytes, footer)
    }

    @Synchronized
    fun clear() {
        nextExpiry = Long.MIN_VALUE
        // 一份文件删不掉时仍尝试清理其余文件。只有全部确认移除才发出 log.cleared。
        removeLogFiles(List(fileCount, ::file) + pending)
        cleared = true
    }

    // 追加会刷新文件时间。启动、最早事件到期和导出时逐行检查，只重写混有过期记录的文件。
    private fun prune(current: Long, window: UsageLogWindow? = null) {
        check(!pending.exists() || pending.delete())
        val cutoff = current - retentionMillis
        var oldest = current
        for (index in fileCount - 1 downTo 0) {
            val source = file(index)
            if (!source.isFile) continue
            val modified = source.lastModified()
            val lines = source.readText()
            val complete = lines.lastIndexOf('\n') + 1
            val kept = buildString {
                var expiredHead: String? = null
                for (line in lines.substring(0, complete).lineSequence()) {
                    if (line.isBlank()) continue
                    val time = eventTime(line, modified)
                    if (time <= cutoff) {
                        if ("\"app.start\"" in line || "\"session_info\"" in line) expiredHead = line
                        continue
                    }
                    oldest = minOf(oldest, time)
                    val safe = withoutLegacyCoordinates(line) ?: continue
                    val retained = expiredHead?.let { carryLogRelease(it, safe) } ?: safe
                    expiredHead = null
                    appendLine(retained)
                    window?.add(retained)
                }
            }
            if (kept.isEmpty()) {
                check(source.delete())
            } else if (kept != lines) {
                try {
                    pending.writeText(kept)
                    Files.move(pending.toPath(), source.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    pending.delete()
                }
            }
        }
        nextExpiry = oldest + retentionMillis
    }

    private fun recoverTail() {
        val current = file(0)
        if (!current.isFile || current.length() == 0L) return
        RandomAccessFile(current, "rw").use { input ->
            input.seek(input.length() - 1)
            if (input.read() == '\n'.code) return
            val size = minOf(input.length(), fileBytes.toLong()).toInt()
            val start = input.length() - size
            input.seek(start)
            val bytes = ByteArray(size)
            input.readFully(bytes)
            val last = bytes.indexOfLast { it == '\n'.code.toByte() }
            input.setLength(if (last >= 0) start + last + 1 else 0)
        }
    }
}
