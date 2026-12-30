package com.radium.inkwell.ui.reader

import com.radium.inkwell.core.source.ChapterPurifiedException
import com.radium.inkwell.util.DiagnosticTrace
import com.radium.inkwell.util.UsageLog
import kotlinx.coroutines.withTimeoutOrNull

import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.source.Purifier
import com.radium.inkwell.core.source.PurifyStage
import com.radium.inkwell.core.source.PurifyTimeoutException
import com.radium.inkwell.core.util.RepeatedTitle
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.ChapterEntity
import com.radium.inkwell.data.db.entity.hasSameReadingSource
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.ProgressWriteOrder
import com.radium.inkwell.data.repo.LocalReaderBookSource
import com.radium.inkwell.data.repo.LocalRevisionSessions
import com.radium.inkwell.data.repo.NetReaderBookSource
import com.radium.inkwell.data.repo.ReplaceRuleRepository
import com.radium.inkwell.data.source.IcuChineseConverter
import com.radium.inkwell.reader.api.ReadPosition
import com.radium.inkwell.reader.api.ReaderBookSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 后台朗读只持有书籍和数据源，不持有阅读页或其 ViewModel。 */
internal class ReaderSpeechBook(
    private val book: BookEntity,
    source: ReaderBookSource,
    val simplifyChinese: Boolean,
    private val bookRepo: BookRepository,
    private val replaceRules: ReplaceRuleRepository,
    private val chineseConverter: IcuChineseConverter,
) : AutoCloseable {
    private val source = (source as? LocalReaderBookSource)?.retain() ?: source
    private data class Progress(val position: ReadPosition, val sourceChapter: ChapterEntity?, val readAt: Long)
    private val progress = Channel<Progress>(Channel.CONFLATED)
    var title = book.displayTitle
        private set
    var hidden = book.hidden
        private set
    val chapterCount get() = source.chapterCount
    val networkSource get() = source as? NetReaderBookSource
    val speechId = DiagnosticTrace.nextId()
    val bookRef = UsageLog.reference(book.id)
    val started = System.nanoTime()

    fun trace(event: String, vararg fields: Pair<String, Any?>) {
        UsageLog.event("reader.speech.$event", "book" to bookRef, "trace_id" to speechId, *fields)
    }

    init {
        // 单个写入者按顺序落库；关闭时让队列写完最后一个位置。
        val session = if (source is LocalReaderBookSource) LocalRevisionSessions.reading(book.id) else null
        CoroutineScope(Dispatchers.IO).launch {
            for ((position, sourceChapter, readAt) in progress) {
                try {
                    bookRepo.saveSpeechProgress(book, position.chapterIndex, position.charOffset, sourceChapter, readAt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("ReaderSpeech", "Could not save reading progress (${e.javaClass.simpleName})")
                }
            }
        }.invokeOnCompletion { session?.close() }
    }

    fun observeBook() = bookRepo.observeBook(book.id)

    suspend fun readToc() = bookRepo.readSpeechToc(book)

    fun updateBook(latest: BookEntity?): Boolean {
        if (latest == null || latest.deleted || !book.hasSameReadingSource(latest)) return false
        title = latest.displayTitle
        hidden = latest.hidden
        return true
    }

    suspend fun load(index: Int, timeoutMs: Long): SpeechChapter {
        val loadId = chapterLoadSequence.incrementAndGet()
        val trace = DiagnosticTrace("reader.speech.chapter", "fetch", speechId)
        trace["book"] = bookRef
        trace["chapter"] = index
        trace["load_id"] = loadId
        try {
            return withTimeoutOrNull(timeoutMs) { prepare(index, loadId, trace) } ?: throw ContentTimeoutException()
        } catch (e: CancellationException) {
            trace.outcome = "cancelled"
            throw e
        } catch (e: Exception) {
            trace.fail(chapterFailureCategory(e))
            tracePurifyDeletion(e, bookRef, index, "speech", loadId)
            throw e
        } finally {
            trace.finish()
        }
    }

    private suspend fun prepare(index: Int, loadId: Int, trace: DiagnosticTrace): SpeechChapter {
        val sourceChapter = networkSource?.chapters?.getOrNull(index)
        val title = source.chapterTitle(index).orEmpty()
        val raw = networkSource?.loadChapter(index, null, loadId, "speech") ?: source.loadChapter(index)
        trace.stage = "purify"
        val purified = purifyReaderContent(raw, book, book.id, replaceRules, chineseConverter,
            checkOnlineChapter = networkSource != null,
        ) { deletion ->
            trace["purified"] = true
            tracePurifyDeletion(deletion, bookRef, index, if (networkSource == null) "local_speech" else "speech", loadId)
        }
        if (purified.timedOut) trace["purify_timeout"] = true
        trace.stage = "prepare"
        val prepared = prepareReaderChapter(purified.content, title, book.title)
        val text = readerChapterText(title, prepared, simplifyChinese, chineseConverter)
        return withContext(Dispatchers.Default) { speechChapter(index, text.title, text.content, text.offsets, sourceChapter) }
            .also { trace["paragraphs"] = it.paragraphs.size }
    }

    fun save(position: ReadPosition, sourceChapter: ChapterEntity?) {
        // Capture before the conflated queue can be delayed by a slow chapter write.
        progress.trySend(Progress(position, sourceChapter, ProgressWriteOrder.next(book.id)))
    }

    override fun close() {
        progress.close()
        (source as? LocalReaderBookSource)?.close()
    }
}

internal data class ReaderPurification(val content: ChapterContent, val timedOut: Boolean = false)

internal suspend fun purifyReaderContent(
    raw: ChapterContent,
    book: BookEntity?,
    bookId: String,
    replaceRules: ReplaceRuleRepository,
    chineseConverter: IcuChineseConverter,
    checkOnlineChapter: Boolean = false,
    onDeletion: ((ChapterPurifiedException) -> Unit)? = null,
): ReaderPurification {
    // 网络正文抓取时已应用通用规则。本地正文要在这里加上，以免漏过通用规则。
    val rules = if (book != null && book.type != BookType.NET) {
        replaceRules.localReaderRules(book.title, bookId, includeOrigin = onDeletion != null)
    } else replaceRules.purifyForBook(bookId, includeOrigin = checkOnlineChapter)
    if (rules.isEmpty()) return ReaderPurification(raw)
    return withContext(Dispatchers.Default) {
        try {
            val purifier = Purifier.lenient(rules)
            val project = { text: String -> projectSimplifiedText(text, chineseConverter::toSimplified) }
            val cleaned = if (onDeletion != null) {
                purifier.applyObserved(raw, PurifyStage.RENDER, project, onDeletion)
            } else if (checkOnlineChapter) {
                purifier.applyChecked(raw, PurifyStage.RENDER, project)
            } else {
                purifier.apply(raw, project)
            }
            ReaderPurification(cleaned)
        } catch (_: PurifyTimeoutException) {
            ReaderPurification(raw, timedOut = true)
        }
    }
}

internal fun prepareReaderChapter(content: ChapterContent, title: String, bookTitle: String): ChapterContent =
    RepeatedTitle.strip(content, title, bookTitle)

internal suspend fun readerChapterText(
    title: String,
    content: ChapterContent,
    simplify: Boolean,
    chineseConverter: IcuChineseConverter,
): ReaderChineseText {
    if (!simplify && content.legacyElements == null) return ReaderChineseText(title, content)
    return withContext(Dispatchers.Default) {
        if (simplify) {
            simplifyReaderChapter(title, content, chineseConverter::toSimplified) { ensureActive() }
        } else {
            ReaderChineseText(title, content, bookFormatOffsets(title, content) { ensureActive() })
        }
    }
}
