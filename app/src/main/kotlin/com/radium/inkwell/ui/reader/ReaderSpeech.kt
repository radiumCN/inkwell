package com.radium.inkwell.ui.reader

import android.content.Context
import com.radium.inkwell.core.model.ChapterContent
import com.radium.inkwell.core.model.ContentElement
import com.radium.inkwell.core.model.asParagraph
import com.radium.inkwell.core.model.charLength
import com.radium.inkwell.core.model.inlineImageSpaceOffsets
import com.radium.inkwell.core.model.textOrNull
import com.radium.inkwell.core.model.withInlineImageSpaces
import com.radium.inkwell.data.db.entity.ChapterEntity
import com.radium.inkwell.data.db.entity.closestWithSameUrl
import com.radium.inkwell.reader.api.ReadPosition
import com.radium.inkwell.reader.paginate.ChapterTextOffsets
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal val speechRates = (5..60).map { it / 10f }
internal val sleepTimers = listOf(null, 15, 30, 45, 60, 0)
internal const val SPEECH_MAX_SENTENCE_CHARS = 240
private const val ESTIMATED_MS_PER_CHARACTER = 200.0

internal fun Float.speechRateLabel(): String = "${this}×"

internal data class SpeechParagraph(
    val offset: Int, val elementIndex: Int, val text: String, private val imageSpaces: List<Int> = emptyList(),
) {
    val spokenText = text.withInlineImageSpaces(imageSpaces)

    fun toSpokenOffset(original: Int): Int = original + imageSpaces.count { it <= original }

    /** 引擎回调带上了补入的空格，保存进度前换回正文偏移。 */
    fun toOriginalOffset(spoken: Int): Int {
        var original = spoken
        for (space in imageSpaces) {
            if (space >= original) break
            original--
        }
        return original
    }

    fun startWithin(chapterOffset: Int): Int {
        val start = chapterOffset - offset
        if (start !in text.indices) return 0
        return if (start > 0 && text[start].isLowSurrogate() && text[start - 1].isHighSurrogate()) start - 1 else start
    }
}

internal data class SpeechChapter(
    val index: Int,
    val title: String,
    val paragraphs: List<SpeechParagraph>,
    val textOffsets: ChapterTextOffsets = ChapterTextOffsets.Identity,
    val sourceChapter: ChapterEntity? = null,
) {
    private val spokenLengths = LongArray(paragraphs.size + 1).apply {
        paragraphs.forEachIndexed { index, paragraph -> this[index + 1] = this[index] + paragraph.spokenText.length }
    }

    fun estimatedTimeMs(paragraphIndex: Int, spokenOffset: Int, rate: Float): Long {
        val before = spokenLengths[paragraphIndex]
        val chars = (before + spokenOffset).coerceIn(before, spokenLengths.getOrElse(paragraphIndex + 1) { before })
        return (chars * ESTIMATED_MS_PER_CHARACTER / rate).toLong()
    }

    fun estimatedDurationMs(rate: Float): Long = estimatedTimeMs(paragraphs.size, 0, rate)

    fun paragraphIndexAt(offset: Int): Int {
        val next = paragraphs.indexOfFirst { it.offset + it.text.length > offset }
        return if (next < 0) paragraphs.lastIndex else next
    }

    fun indexIn(chapters: List<ChapterEntity>): Int? = sourceChapter?.closestWithSameUrl(chapters, index)?.index

    fun nextIndexIn(chapters: List<ChapterEntity>): Int? =
        indexIn(chapters)?.plus(1)?.takeIf { it in chapters.indices }
}

internal fun speechChunkEnd(text: String, start: Int, limit: Int): Int {
    val end = (start + limit).coerceAtMost(text.length)
    return if (end < text.length && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end - 1 else end
}

/**
 * 按句号等自然句界切分单次送入 TTS 引擎的文本，防止超长段落（如千字无换行段）超过引擎合成上限或
 * 在闭屏降频时触发超时卡死：
 * 1. 优先在句末标点（`。！？`、换行及非小数/版本号的 ASCII `.!?`）断句，并把紧随的连续标点与右引号吸收进本句；
 * 2. 若上限 [maxChars] 内无句末标点，依次回退到次级停顿（`；…——：`）、逗号（`，、`）、空白，再做代理对安全硬切。
 */
internal fun speechSentenceEnd(text: String, start: Int, maxChars: Int = SPEECH_MAX_SENTENCE_CHARS): Int {
    if (start >= text.length) return text.length
    val safeLimit = maxChars.coerceAtLeast(1)
    val hardEnd = speechChunkEnd(text, start, safeLimit)
    // 1. 查找上限内的首个句末标点
    var i = start
    while (i < hardEnd) {
        val c = text[i]
        val isSentenceEnd = c == '。' || c == '！' || c == '？' || c == '\n' ||
            (c == '!' || c == '?') ||
            (c == '.' && isSafeAsciiPeriod(text, i))
        if (isSentenceEnd) {
            var end = i + 1
            // 吸收连续句末标点（如 ！？、……、...）与紧跟的右引号/括号（如 。”」』）），避免把引号甩到下一句开头
            val quoteCap = speechChunkEnd(text, start, safeLimit + 6)
            while (end < quoteCap && isSentenceTrailer(text[end])) end++
            while (end < quoteCap && (text[end] == ' ' || text[end] == '\t' || text[end] == '　')) end++
            return end
        }
        i++
    }
    if (hardEnd >= text.length) return text.length

    // 2. 超过单句上限仍无句末标点：在后半段向前找次级停顿 → 逗号 → 空白
    val minBreak = start + (safeLimit / 2).coerceAtLeast(1)
    findLastBreak(text, minBreak, hardEnd) { c ->
        c == '；' || c == ';' || c == '…' || c == '—' || c == '：' || c == ':'
    }?.let { return it }
    findLastBreak(text, minBreak, hardEnd) { c ->
        c == '，' || c == '、' || c == ','
    }?.let { return it }
    findLastBreak(text, minBreak, hardEnd) { c ->
        c == ' ' || c == '\t' || c == '　'
    }?.let { return it }

    return hardEnd
}

/** 仅含标点或空白的片段部分 TTS 引擎返回 SUCCESS 却永不回调 onDone，切句时跳过。 */
internal fun hasSpeakableContent(text: String): Boolean =
    text.any { it.isLetterOrDigit() }

private fun isSafeAsciiPeriod(text: String, index: Int): Boolean {
    val prev = text.getOrNull(index - 1)
    val next = text.getOrNull(index + 1)
    // 排除小数（3.14）、版本号（v0.6.7）与缩写/域名中间点（e.g. / foo.bar）
    if (prev != null && next != null && prev.isAsciiWord() && next.isAsciiWord()) return false
    // 排除省略号中间点（只在最后一个点处触发，让后续吸收逻辑一起带走）
    if (next == '.') return false
    return next == null || next.isWhitespace() || isSentenceTrailer(next) || !next.isAsciiWord()
}

private fun Char.isAsciiWord(): Boolean = this in '0'..'9' || this in 'a'..'z' || this in 'A'..'Z'

private fun isSentenceTrailer(c: Char): Boolean = c in "。！？!?….”’」』》）】〉\"')]~"

private fun findLastBreak(text: String, minBreak: Int, hardEnd: Int, predicate: (Char) -> Boolean): Int? {
    for (idx in hardEnd - 1 downTo minBreak) {
        if (predicate(text[idx])) {
            var end = idx + 1
            while (end < hardEnd && isSentenceTrailer(text[end])) end++
            return end
        }
    }
    return null
}

internal fun speechChapter(
    index: Int,
    title: String,
    content: ChapterContent,
    textOffsets: ChapterTextOffsets = ChapterTextOffsets.Identity,
    sourceChapter: ChapterEntity? = null,
): SpeechChapter {
    // 和 Paginator 一样，标题占元素 0 和 [0, title.length)，正文元素从 1 开始。
    var offset = title.length
    val paragraphs = buildList {
        content.elements.forEachIndexed { index, original ->
            val element = original.asParagraph()
            val text = element.textOrNull
            if (!text.isNullOrBlank()) {
                add(SpeechParagraph(offset, index + 1, text, (element as? ContentElement.Paragraph)?.inlineImageSpaceOffsets().orEmpty()))
            }
            offset += element.charLength
        }
        // 纯图片章仍跳过。标题独立成段，让章首和跨章从标题起播，正文断点按原偏移恢复。
        if (isNotEmpty() && hasSpeakableContent(title)) {
            add(0, SpeechParagraph(offset = 0, elementIndex = 0, text = title))
        }
    }
    return SpeechChapter(index, title, paragraphs, textOffsets, sourceChapter)
}

internal enum class SpeechStatus { IDLE, LOADING, PLAYING, PAUSED, NO_VOICE, ERROR, COMPLETE }

internal data class SpeechEngine(val packageName: String, val label: String)

internal data class SpeechVoice(val name: String, val requiresNetwork: Boolean, val languageTag: String = "")

/** null 的 name 表示沿用引擎配置的中文音色。 */
internal data class SpeechVoiceChoice(val name: String? = null)

/** A fresh TextToSpeech instance may not expose its current voice yet. Keep the system default as a fallback. */
internal fun chooseInitialSpeechVoice(current: SpeechVoice?, systemDefault: SpeechVoice?): SpeechVoice? =
    current ?: systemDefault

internal fun isChineseSpeechLanguage(language: String?): Boolean = when (language) {
    "zh", "zho", "chi", "cmn", "yue" -> true
    else -> false
}

/** A preferred package may have fallen back. Match offline preferences against the returned catalog. */
internal fun offlineSpeechPreferenceKey(voices: List<SpeechVoice>, defaultName: String?): String {
    val catalog = buildString {
        append(defaultName.orEmpty().length).append(':').append(defaultName.orEmpty())
        for (voice in voices.sortedBy { it.name }) {
            append(voice.name.length).append(':').append(voice.name)
            append(voice.languageTag.length).append(':').append(voice.languageTag)
            append(if (voice.requiresNetwork) '1' else '0')
        }
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(catalog.encodeToByteArray())
    return "offline-voice:" + Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
}

internal fun chooseOfflineSpeechVoice(
    voices: List<SpeechVoice>,
    preferred: String?,
    current: String?,
    setVoice: (String) -> Boolean,
): SpeechVoiceChoice? {
    val saved = voices.firstOrNull { !it.requiresNetwork && it.name == preferred }
    if (saved != null && setVoice(saved.name)) return SpeechVoiceChoice(saved.name)
    val offline = voices.filterNot { it.requiresNetwork || it.name == preferred }
    offline.firstOrNull { it.name == current && setVoice(it.name) }?.let { return SpeechVoiceChoice(it.name) }
    offline.firstOrNull { it.name != current && setVoice(it.name) }?.let { return SpeechVoiceChoice(it.name) }
    return null
}

internal data class SpeechState(
    val status: SpeechStatus = SpeechStatus.IDLE,
    val chapter: SpeechChapter? = null,
    val paragraphIndex: Int = 0,
    val paragraphStart: Int = 0,
    /** 当前朗读句在段落原文中的起止 UTF-16 偏移；chunkEnd <= chunkStart 时退回整段高亮。 */
    val chunkStart: Int = 0,
    val chunkEnd: Int = 0,
    val engines: List<SpeechEngine> = emptyList(),
    val enginePackage: String? = null,
    val systemEngine: String? = null,
    val engineConnection: Long = 0,
    val voices: List<SpeechVoice> = emptyList(),
    val hasDefaultVoice: Boolean = false,
    /** 联网音色和联网状态未知的引擎默认音色需要用户主动允许跨会话使用。 */
    val rememberVoice: Boolean = false,
    val voice: SpeechVoiceChoice? = null,
    val pendingVoice: SpeechVoiceChoice? = null,
    val voiceError: String? = null,
    val rate: Float = 1f,
    // null = 关闭，0 = 本章结束，正数 = 分钟。
    val timer: Int? = null,
    /** 本次倒计时或章末暂停只消耗 timer，下次新开朗读仍从保存的时长开始。 */
    val savedTimer: Int? = null,
    val error: String? = null,
) {
    val paragraph: SpeechParagraph? get() = chapter?.paragraphs?.getOrNull(paragraphIndex)
    val chapterOffset: Int? get() = paragraph?.let { it.offset + paragraphStart }
    val active: Boolean get() = status != SpeechStatus.IDLE
    val hasVoiceOptions: Boolean get() = hasDefaultVoice || voices.isNotEmpty()
    val checkingVoiceOptions: Boolean get() = status == SpeechStatus.LOADING && !hasVoiceOptions

    fun canRequestVoiceChange(choice: SpeechVoiceChoice): Boolean = pendingVoice == null && voice != choice

    fun offersVoice(choice: SpeechVoiceChoice, connection: Long): Boolean =
        engineConnection == connection && (choice.name?.let { name -> voices.any { it.name == name } } ?: hasDefaultVoice)
}

internal class ReaderSpeechListener(
    val onPosition: (chapter: Int, offset: Int) -> Unit,
    val onEnded: (preservePosition: Boolean) -> Unit,
)

internal class ReaderSpeech(val bookId: String) {
    private val mutableState = MutableStateFlow(SpeechState())
    val state = mutableState.asStateFlow()
    private val mutableChapterProgress = MutableStateFlow<Float?>(null)
    val chapterProgress = mutableChapterProgress.asStateFlow()
    var service: ReaderSpeechService? = null
    var book: ReaderSpeechBook? = null
        private set
    private val playbackPosition = MutableStateFlow<ReadPosition?>(null)
    val position = playbackPosition.asStateFlow()
    private var listener: ReaderSpeechListener? = null
    val readerAttached get() = listener != null
    var targetChapter = 0
        private set
    var targetOffset = 0
        private set

    fun update(state: SpeechState) {
        mutableState.value = state
    }

    fun updateChapterProgress(progress: Float?) {
        mutableChapterProgress.value = progress
    }

    fun attach(listener: ReaderSpeechListener) {
        this.listener = listener
        position.value?.let { listener.onPosition(it.chapterIndex, it.charOffset) }
    }

    fun detach(listener: ReaderSpeechListener) {
        if (this.listener === listener) this.listener = null
    }

    fun recordPosition(chapter: Int, offset: Int, sourceChapter: ChapterEntity? = null) {
        val latest = ReadPosition(chapter, offset)
        book?.save(latest, sourceChapter)
        listener?.onPosition?.invoke(chapter, offset)
        playbackPosition.value = latest
    }

    /** 仅推进内存与阅读页跟随位置（供长段落内按句推进阅读页），不频繁触发 Room 事务。 */
    fun updateLivePosition(chapter: Int, offset: Int) {
        val latest = ReadPosition(chapter, offset)
        listener?.onPosition?.invoke(chapter, offset)
        playbackPosition.value = latest
    }

    fun refreshTocAtEnd(ended: SpeechChapter, chapters: List<ChapterEntity>): Int? {
        val source = book?.networkSource ?: return null
        // 阅读页打开时，它负责换目录和重排，朗读不能抢先更换共用的数据源。
        if (readerAttached) return null
        val next = ended.nextIndexIn(chapters) ?: return null
        source.updateChapters(chapters)
        val current = state.value
        current.chapter?.let { chapter ->
            val mapped = chapter.indexIn(chapters)
            if (mapped != chapter.index) {
                update(current.copy(chapter = mapped?.let { chapter.copy(index = it) }))
                playbackPosition.value = mapped?.let { playbackPosition.value?.copy(chapterIndex = it) }
            }
        }
        return next
    }

    fun releasePosition() { playbackPosition.value = null }

    fun releaseBook(notifyReader: Boolean, preservePosition: Boolean = true) {
        book?.close()
        book = null
        mutableChapterProgress.value = null
        releasePosition()
        if (notifyReader) listener?.onEnded?.invoke(preservePosition)
    }

    fun start(context: Context, book: ReaderSpeechBook, chapter: Int, offset: Int) {
        if (state.value.active) {
            book.close()
            return
        }
        this.book = book
        setTarget(chapter, offset)
        update(state.value.copy(status = SpeechStatus.LOADING))
        if (!ReaderSpeechService.start(context, this)) {
            book.trace("error", "stage" to "start_service")
            releaseBook(notifyReader = false)
            update(state.value.copy(status = SpeechStatus.ERROR, error = "无法启动朗读"))
        }
    }

    fun setTarget(chapter: Int, offset: Int) {
        targetChapter = chapter
        targetOffset = offset
    }

    fun checkpoint(spokenOffset: Int?): SpeechState {
        val current = state.value
        val chapter = current.chapter ?: return current
        val paragraph = current.paragraph ?: return current
        if (current.status != SpeechStatus.PLAYING || spokenOffset == null) return current
        val start = paragraph.startWithin(paragraph.offset + spokenOffset)
        setTarget(chapter.index, paragraph.offset + start)
        return current.copy(paragraphStart = start)
    }

    fun seek(chapter: Int, offset: Int) {
        val activeService = service
        if (activeService != null) activeService.seek(chapter, offset) else setTarget(chapter, offset)
    }

    fun stop(savePosition: Boolean = true) {
        service?.finishPlayback(notifyReader = false, savePosition = savePosition)
        ReaderSpeechService.cancelPending(this)
        releaseBook(notifyReader = false)
        update(SpeechState())
    }
}
