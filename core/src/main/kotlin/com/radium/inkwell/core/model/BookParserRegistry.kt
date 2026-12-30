package com.radium.inkwell.core.model

import java.io.File

class BookParserRegistry(private val parsers: List<BookParser>) {

    fun open(file: File): BookHandle {
        val parser = parsers.firstOrNull { it.sniff(file) }
            ?: throw BookParseException.Corrupted(
                "无法识别的文件格式: ${file.name}",
                issue = if (file.length() == 0L) BookParseException.Issue.EMPTY else BookParseException.Issue.FORMAT,
            )
        return parser.open(file)
    }

    /** 书架以扩展名记录格式。改名成 .txt 的电子书会同时命中 TXT 和容器解析器，拒绝混用两种格式。 */
    fun openForReplacement(file: File): BookHandle {
        val parser = parsers.singleOrNull { it.sniff(file) }
        if (parser == null || file.extension.lowercase() !in parser.extensions) {
            throw BookParseException.Corrupted("文件内容与格式不符，请检查所选文件")
        }
        return parser.openForReplacement(file)
    }

    /** 各解析器为这个文件留下的缓存一并清掉（删书时调；文件本身由调用方删） */
    fun evictCaches(file: File) = parsers.forEach { it.evictCache(file) }
}
