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

/** Bounded local diagnostic history. Used only by the single writer (or its crash handler). */
internal class UsageLogStore(
    private val directory: File,
    private val fileBytes: Int = 256 * 1024,
    private val fileCount: Int = 4,
    private val retentionMillis: Long = 7L * 24 * 60 * 60 * 1000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private fun file(index: Int) = File(directory, "usage-$index.jsonl")
    private val pending = File(directory, "usage-prune.tmp")
    private var nextExpiry = Long.MIN_VALUE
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
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        require(bytes.size <= fileBytes)
        check(directory.isDirectory || directory.mkdirs())
        val current = now()
        if (current >= nextExpiry) prune(current)
        val time = eventTime(line, current)
        if (time <= current - retentionMillis) return
        recoverTail()
        if (file(0).length() + bytes.size > fileBytes) {
            check(!file(fileCount - 1).exists() || file(fileCount - 1).delete())
            for (index in fileCount - 2 downTo 0) {
                if (file(index).exists()) check(file(index).renameTo(file(index + 1)))
            }
        }
        file(0).appendBytes(bytes)
        nextExpiry = minOf(nextExpiry, time + retentionMillis)
    }

    /** Take whole UTF-8 JSON lines, in chronological order, without loading unbounded files. */
    @Synchronized
    fun snapshot(maxBytes: Int = 512 * 1024): String {
        prune(now())
        var remaining = maxBytes
        val parts = mutableListOf<String>()
        for (index in 0 until fileCount) {
            val source = file(index)
            if (!source.isFile || remaining <= 0) continue
            RandomAccessFile(source, "r").use { input ->
                val length = input.length()
                val size = minOf(length, remaining.toLong()).toInt()
                val offset = length - size
                input.seek(offset)
                val bytes = ByteArray(size)
                input.readFully(bytes)
                val aligned = offset == 0L || run {
                    input.seek(offset - 1)
                    input.read() == '\n'.code
                }
                val start = if (aligned) 0 else bytes.indexOf('\n'.code.toByte()).let { if (it < 0) size else it + 1 }
                // A process may have died midway through its last append. Do not export an incomplete event.
                val end = bytes.indexOfLast { it == '\n'.code.toByte() } + 1
                if (end > start) parts += bytes.copyOfRange(start, end).toString(Charsets.UTF_8)
                remaining -= size
            }
        }
        return parts.asReversed().joinToString("")
    }

    @Synchronized
    fun clear() {
        nextExpiry = Long.MIN_VALUE
        check(!pending.exists() || pending.delete())
        for (index in 0 until fileCount) {
            val source = file(index)
            check(!source.exists() || source.delete())
        }
    }

    // 追加会刷新文件时间。启动、最早事件到期和导出时逐行检查，只重写混有过期记录的文件。
    private fun prune(current: Long) {
        check(!pending.exists() || pending.delete())
        val cutoff = current - retentionMillis
        var oldest = current
        for (index in 0 until fileCount) {
            val source = file(index)
            if (!source.isFile) continue
            val modified = source.lastModified()
            val lines = source.readText()
            val complete = lines.lastIndexOf('\n') + 1
            val kept = buildString {
                for (line in lines.substring(0, complete).lineSequence()) {
                    if (line.isBlank()) continue
                    val time = eventTime(line, modified)
                    if (time <= cutoff) continue
                    oldest = minOf(oldest, time)
                    withoutLegacyCoordinates(line)?.let { appendLine(it) }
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
