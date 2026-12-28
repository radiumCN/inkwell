package com.radium.inkwell.data.repo

/**
 * 替换会让旧书签、翻页和朗读用的坐标同时过期。按书互斥，只在登记时持锁，
 * 不让读者在等确认或扫描目录期间卡住。阅读页和后台朗读分别登记到最后一笔进度落库。
 */
internal object LocalRevisionSessions {
    private val readers = mutableMapOf<String, Int>()
    private val writers = mutableSetOf<String>()

    @Synchronized
    fun reading(bookId: String): AutoCloseable {
        check(bookId !in writers) { "正在替换本地文件，请稍后重试" }
        readers[bookId] = readers.getOrDefault(bookId, 0) + 1
        return AutoCloseable {
            synchronized(this) {
                val left = readers.getValue(bookId) - 1
                if (left == 0) readers.remove(bookId) else readers[bookId] = left
            }
        }
    }

    suspend fun <T> replacing(bookId: String, block: suspend () -> T): T {
        synchronized(this) {
            check(bookId !in readers) { "请先退出阅读并停止朗读，再替换文件" }
            check(writers.add(bookId)) { "正在替换本地文件，请稍后重试" }
        }
        return try {
            block()
        } finally {
            synchronized(this) { writers.remove(bookId) }
        }
    }
}
