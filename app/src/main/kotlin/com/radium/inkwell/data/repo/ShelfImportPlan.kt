package com.radium.inkwell.data.repo

import com.radium.inkwell.core.migration.LegadoBook
import com.radium.inkwell.core.source.PortableSourceImport
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ShelfGroups
import com.radium.inkwell.data.db.entity.TocRow

internal enum class ShelfImportStatus { READY, AMBIGUOUS, FILE_CONFLICT, REMOVED, DELETED, TRIAL }

internal fun BookEntity.shelfImportStatus() = when {
    hidden -> ShelfImportStatus.AMBIGUOUS
    deleted -> ShelfImportStatus.DELETED
    inShelf -> ShelfImportStatus.READY
    removedFromShelf -> ShelfImportStatus.REMOVED
    else -> ShelfImportStatus.TRIAL
}

/** 预览与执行使用同一组匹配结果。备份里的路径没有文件访问权，只有用户挑选的目录可提供 URI。 */
internal data class ShelfImportItem(
    val book: LegadoBook,
    val existingId: String? = null,
    val file: FolderBook? = null,
    val sourceId: String? = null,
    val status: ShelfImportStatus = ShelfImportStatus.READY,
    val canMatchFile: Boolean = false,
    /** 只允许按文件哈希复用预览时已在架、可见的同名 TXT。 */
    val txtCandidateIds: Set<String> = emptySet(),
) {
    val conflict get() = status == ShelfImportStatus.AMBIGUOUS || status == ShelfImportStatus.FILE_CONFLICT
    val restore get() = !conflict && status != ShelfImportStatus.READY
    val selectable get() = !conflict && (!book.isLocal || file != null || (existingId != null && !canMatchFile))
    val needsSource get() = selectable && !book.isLocal && sourceId == null
}

internal fun shelfSourceId(origin: String, ids: Set<String>): String? =
    if (origin in ids) origin else PortableSourceImport.sourceId(origin).takeIf { it in ids }

/** 相同记录只写一次，按最近的阅读位置保留进度，合并分组。来源不同的同名网书分开。 */
internal fun uniqueShelfBooks(books: List<LegadoBook>): List<LegadoBook> {
    val result = linkedMapOf<Triple<Boolean, String, String>, LegadoBook>()
    for (book in books) {
        val key = if (book.isLocal) Triple(true, book.title, book.author)
            else Triple(false, book.origin, book.bookUrl)
        val old = result[key]
        result[key] = if (old == null) book else {
            val recent = if (book.readAt > old.readAt) book else old
            recent.copy(groups = (old.groups + book.groups).distinct())
        }
    }
    return result.values.toList()
}

internal fun planShelfImport(
    books: List<LegadoBook>,
    shelf: List<BookEntity>,
    sourceIds: Set<String>,
    files: List<FolderBook>,
): List<ShelfImportItem> {
    val local = shelf.filter { it.inShelf && !it.deleted && it.type in BookType.LOCAL_TXT..BookType.LOCAL_MOBI }
        .groupBy { bookKey(it.title, it.author) }
    val txtByTitle = shelf.filter { it.inShelf && !it.deleted && !it.hidden && it.type == BookType.LOCAL_TXT }
        .groupBy { it.title.trim() }
    val network = shelf.filter { it.type == BookType.NET }
    val byUrl = network.groupBy { it.sourceId to it.bookUrl }
    val byId = network.associateBy { it.id }
    val origins = books.asSequence().filterNot { it.isLocal }.map { it.origin }.distinct()
        .associateWith { listOf(it, PortableSourceImport.sourceId(it)) }
    val byName = files.groupBy { it.name.lowercase() }
    val byStem = files.groupBy { it.name.substringBeforeLast('.').lowercase() }
    val items = books.map { book ->
        // 来源规则删掉后，原始网址和转换后的来源 ID 仍能识别同一本书。
        val identities = origins[book.origin].orEmpty()
        val matches = when {
            book.isLocal -> local[bookKey(book.title, book.author)].orEmpty()
            network.isEmpty() -> emptyList()
            else -> identities.flatMap { id ->
                byUrl[id to book.bookUrl].orEmpty() + listOfNotNull(byId[netBookId(id, book.bookUrl)])
            }.distinctBy { it.id }
        }
        val existing = matches.singleOrNull()
        // 同一 ID 换源后仍指向原书。多本同名或隐藏时不猜测，也不在预览中泄露隐藏状态。
        val status = if (matches.size > 1) ShelfImportStatus.AMBIGUOUS
            else existing?.shelfImportStatus() ?: ShelfImportStatus.READY
        val canMatchFile = book.isLocal && status == ShelfImportStatus.READY && existing?.hasLocalFile() != true
        val file = if (canMatchFile) {
            val name = book.fileName?.lowercase()
            if (name != null && FolderBooks.formatOf(name) != null) {
                byName[name]?.singleOrNull()
            } else byStem[book.title.lowercase()]?.singleOrNull()
        } else null
        // 无来源入架后重导同一备份，仍允许补齐规则。已经换过来源的书保持新绑定。
        val bound = if (existing == null) identities.firstOrNull { it in sourceIds }
            else existing.sourceId?.takeIf { it in sourceIds }
        val txtCandidateIds = if (existing == null && file?.name?.endsWith(".txt", ignoreCase = true) == true) {
            txtByTitle[book.title.trim()].orEmpty().filter { it.author.isBlank() || book.author.isBlank() }
                .mapTo(hashSetOf()) { it.id }
        } else emptySet()
        ShelfImportItem(book, existing?.id, file, bound, status, canMatchFile, txtCandidateIds)
    }
    if (files.isEmpty()) return items
    // 同一 URI 可能同时被文件名和书名命中，不能由导入顺序决定哪本书沿用进度。
    val uses = items.mapNotNull { it.file?.uri }.groupingBy { it }.eachCount()
    return items.map { item ->
        if (item.file != null && uses[item.file.uri] != 1) {
            item.copy(file = null, status = ShelfImportStatus.FILE_CONFLICT)
        } else item
    }
}

internal fun LegadoBook.asShelfBook(sourceId: String, now: Long): BookEntity = BookEntity(
    id = netBookId(sourceId, bookUrl), type = BookType.NET,
    title = title, author = author, intro = intro, sourceId = sourceId, bookUrl = bookUrl,
    tocUrl = tocUrl.ifBlank { null }, totalChapters = totalChapters, latestChapterTitle = latestChapterTitle,
    coverPath = coverUrl,
    groupName = ShelfGroups.encode(groups), readChapterIndex = chapterIndex, readCharOffset = charOffset,
    readAt = readAt.coerceIn(0L, now), addedAt = now, updatedAt = now,
    pendingChapterTitle = chapterTitle.orEmpty(),
)

/** 已有阅读记录优先，分组只取并集。本地书重排过目录时，只有对得上章节才沿用字符偏移。 */
internal fun BookEntity.mergeShelfMetadata(book: LegadoBook, toc: List<TocRow>, now: Long): BookEntity {
    val groups = ShelfGroups.edit(groupName, book.groups.associateWith { true })
    val merged = if (groups == groupName) this else copy(groupName = groups, updatedAt = now)
    if (readAt > 0 || readChapterIndex != 0 || readCharOffset != 0 || nativeChapterUrl != null ||
        (book.readAt == 0L && book.chapterIndex == 0 && book.charOffset == 0)) return merged
    val aligned = book.chapterTitle?.let { title ->
        TitleMatch.alignChapter(title, book.chapterIndex, toc, { it.title }, { it.index })
    }
    val index = aligned?.index ?: if (toc.isEmpty()) book.chapterIndex else book.chapterIndex.coerceAtMost(toc.lastIndex)
    val keepOffset = aligned != null || toc.isEmpty() || (book.chapterTitle == null && index == book.chapterIndex)
    return merged.copy(
        readChapterIndex = index, readCharOffset = if (keepOffset) book.charOffset else 0,
        readAt = book.readAt.coerceIn(0L, now),
        pendingChapterTitle = if (type == BookType.NET && toc.isEmpty()) book.chapterTitle.orEmpty() else null,
    )
}
