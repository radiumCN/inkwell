package com.radium.inkwell.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** 只从本会话的启动事件或文件首行恢复版本，不能用导出时的版本填补旧记录。 */
internal data class LogRelease(val version: String, val build: Long?) {
    fun attach(line: String, start: String): String {
        val event = parseEvent(line) ?: return line
        if (event.string("event") == "app.start") return line
        val info = buildJsonObject {
            put("version", version)
            put("build", build)
            put("start", start)
        }
        return JsonObject(event + (INFO to info)).toString()
    }
}

private const val INFO = "session_info"
private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.longOrNull
private fun parseEvent(line: String) = try {
    Json.parseToJsonElement(line) as? JsonObject
} catch (_: IllegalArgumentException) {
    null
}

private fun JsonObject.release(): LogRelease? {
    val info = (if (string("event") == "app.start") get("fields") else get(INFO)) as? JsonObject
        ?: return null
    return LogRelease(info.string("version")?.take(96) ?: "unknown", info.number("build"))
}

/** 一份文件可能只过期了前半段。只向相同会话的下一行传递版本，不复制已过期的事件和字段。 */
internal fun carryLogRelease(expiredHead: String, firstKept: String): String {
    val old = parseEvent(expiredHead) ?: return firstKept
    val session = old.string("session") ?: return firstKept
    if (parseEvent(firstKept)?.string("session") != session) return firstKept
    return old.release()?.attach(firstKept, "retention") ?: firstKept
}

/** 按落盘顺序读入，先识别会话，再从最新一行向前取完整记录。摘要和末行也计入字节上限。 */
internal class UsageLogWindow {
    private class Session(event: JsonObject, private val firstIndex: Int, var last: Long) {
        private val release = event.release()
        var exportedIndex = -1
        private val start = when (event.string("event")) {
            "app.start" -> "app_start"
            "log.cleared" -> "cleared"
            else -> (event[INFO] as? JsonObject)?.string("start")
                ?.takeIf { it == "rotation" || it == "retention" || it == "cleared" } ?: "unknown"
        }

        fun summary(seq: Long) = buildJsonObject {
            put("version", release?.version ?: "unknown")
            put("build", release?.build)
            put("first_seq", seq)
            put("last_seq", last)
            put("start", start)
            // 先轮转再裁剪导出时，两种情况同时成立。
            put("export_trimmed", exportedIndex > firstIndex)
        }
    }

    private data class Row(val line: String, val session: Session?, val seq: Long?)
    private val rows = mutableListOf<Row>()
    private val sessions = mutableMapOf<String, Session>()

    fun add(line: String) {
        val event = parseEvent(line) ?: return
        val id = event.string("session")
        val seq = event.number("seq")
        val session = if (id != null && seq != null) {
            sessions.getOrPut(id) { Session(event, rows.size, seq) }.also { it.last = seq }
        } else null
        // 从多个文件拼合时只在导出的首条记录保留一次摘要。
        rows += Row(if (INFO in event) JsonObject(event - INFO).toString() else line, session, seq)
    }

    fun render(maxBytes: Int, footer: String): String {
        val end = if (footer.isEmpty()) "" else "$footer\n"
        var remaining = maxBytes - end.toByteArray().size
        require(remaining >= 0)
        var from = rows.size
        for (index in rows.indices.reversed()) {
            val (line, session) = rows[index]
            var bytes = line.toByteArray().size + 1
            if (session != null && session.exportedIndex < 0) {
                // 后续还会向前扩展，用最长序号预留一次摘要的位置。
                val summary = session.summary(Long.MAX_VALUE)
                bytes += ",\"$INFO\":$summary".toByteArray().size
            }
            if (bytes > remaining) break
            session?.exportedIndex = index
            remaining -= bytes
            from = index
        }
        return buildString {
            for (index in from until rows.size) {
                val (line, session, seq) = rows[index]
                if (session != null && seq != null && session.exportedIndex == index) {
                    append(line, 0, line.lastIndexOf('}'))
                    append(",\"$INFO\":").append(session.summary(seq)).append('}')
                } else append(line)
                append('\n')
            }
            append(end)
        }
    }
}
