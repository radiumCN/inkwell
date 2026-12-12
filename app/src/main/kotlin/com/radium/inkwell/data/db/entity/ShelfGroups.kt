package com.radium.inkwell.data.db.entity

/**
 * 沿用书架与 WebDAV 的 groupName，单组仍是原值。名称来自单行输入，每行一个组，
 * 文件夹路径和包含中英文逗号的旧组名都按原样保留。旧客户端也能原样回传整串。
 */
object ShelfGroups {
    fun names(value: String): List<String> = when {
        value.isBlank() -> emptyList()
        '\n' !in value -> listOf(value.trim())
        else -> value.lineSequence().map(String::trim).filter(String::isNotEmpty).distinct().toList()
    }

    fun encode(names: Iterable<String>): String = names.asSequence()
        .map { it.replace('\n', ' ').replace('\r', ' ').trim() }
        .filter(String::isNotEmpty).distinct().joinToString("\n")

    fun merge(values: Iterable<String>): String = encode(values.flatMap(::names))

    /** 只改用户点过的组，多选书籍原本各自拥有的其它组保持不变。 */
    fun edit(value: String, changes: Map<String, Boolean>): String = encode(
        names(value).filter { changes[it] != false } + changes.filterValues { it }.keys,
    )
}
