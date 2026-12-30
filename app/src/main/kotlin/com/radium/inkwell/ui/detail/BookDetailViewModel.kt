package com.radium.inkwell.ui.detail

import com.radium.inkwell.util.UsageLog
import com.radium.inkwell.util.DiagnosticTrace
import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.radium.inkwell.core.model.TocEntry
import com.radium.inkwell.core.source.BookSourceEngine
import com.radium.inkwell.core.util.htmlToPlainText
import com.radium.inkwell.data.db.dao.ChapterDao
import com.radium.inkwell.data.db.entity.BookEntity
import com.radium.inkwell.data.db.entity.BookType
import com.radium.inkwell.data.db.entity.DetailChapter
import com.radium.inkwell.data.prefs.AppPrefs
import com.radium.inkwell.data.repo.BookRepository
import com.radium.inkwell.data.repo.ProgressWriteOrder
import com.radium.inkwell.data.repo.BookSourceRepository
import com.radium.inkwell.data.repo.AutoSourceSwitcher
import com.radium.inkwell.data.repo.CoverCandidate
import com.radium.inkwell.data.repo.TitleMatch
import com.radium.inkwell.data.repo.searchBookCovers
import com.radium.inkwell.data.repo.NetBookRepository
import com.radium.inkwell.data.repo.OfflineDownload
import com.radium.inkwell.data.repo.OfflineDownloader
import com.radium.inkwell.data.repo.OfflineRange
import com.radium.inkwell.data.repo.LocalSeriesVolume
import com.radium.inkwell.data.repo.ReplaceRuleRepository
import com.radium.inkwell.data.repo.TagRepository
import com.radium.inkwell.data.source.IcuChineseConverter
import com.radium.inkwell.ui.components.MessageBus
import com.radium.inkwell.ui.reader.epubCurrentTocIndex
import com.radium.inkwell.ui.tags.VisibleTagSnapshot
import com.radium.inkwell.ui.tags.buildVisibleTagSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class BookDetailUiState(
    val book: BookEntity? = null,
    /** 区分"还在查库"和"查完了没这本书"：前者转圈，后者给空态 */
    val loaded: Boolean = false,
    val chapters: List<DetailChapter> = emptyList(),
    /** EPUB 原始目录顺序也是阅读器的跳转键。缺文件、打开失败时沿用章节表。 */
    val epubToc: List<TocEntry>? = null,
    /**
     * 章节表读到了没有。书行是单行查询、通常先回来；几千章的目录要几十到几百毫秒 ——
     * 这段时间拿 emptyList 当真，页面就先闪「共 0 章 / 目录还没加载」，网络书还多一个「重新获取」。
     */
    val chaptersLoaded: Boolean = false,
    /** 正在追更（顶栏转圈、空目录时的「正在获取目录…」） */
    val refreshing: Boolean = false,
    val missingLocalFile: Boolean = false,
    /** 在 Default 线程预解析的纯文本简介，避免主线程首帧同步调 Jsoup 掉帧。 */
    val plainIntro: String = "",
    /** 在 Default 线程预统计的已缓存章数与正序当前章下标，避免主线程 O(N) 扫描数千章目录。 */
    val cachedCount: Int = 0,
    val currentChapterPos: Int = -1,
)

/** 只在简介变化时清洗 HTML。随书行一起发布，避免章节缓存进度反复解析或新书配上旧简介。 */
internal fun Flow<BookEntity?>.withPlainIntro(
    parse: (String) -> String = String::htmlToPlainText,
): Flow<Pair<BookEntity?, String>> = flow {
    var source: String? = null
    var plain = ""
    collect { book ->
        val intro = book?.intro
        if (intro != source) {
            plain = intro?.let(parse).orEmpty()
            source = intro
        }
        emit(book to plain)
    }
}

internal sealed interface CoverSelection {
    data class Source(val candidate: CoverCandidate) : CoverSelection
    data class Local(val uri: Uri, val displayName: String = "本地图片") : CoverSelection
}

internal data class CoverEditorState(
    val query: String,
    val results: List<CoverCandidate> = emptyList(),
    val selected: CoverSelection? = null,
    val searching: Boolean = false,
    val searched: Boolean = false,
    val sourcesDone: Int = 0,
    val sourceCount: Int = 0,
    val saving: Boolean = false,
    val saved: Boolean = false,
    val error: String? = null,
) {
    val busy: Boolean get() = saving || saved
}

/**
 * 书籍详情。
 *
 * 从前这页没有 ViewModel：四个仓库/DAO 直接在 Composable 里 koinInject，追更和写进度跑在
 * rememberCoroutineScope 上 —— 页面一离开组合（返回、宽屏换一本书、旋屏重建），正在跑的追更连同
 * 它的提示一起被掐断，点目录写进度也可能写到一半就没了。挪到这里，活多久跟着返回栈上的这一格走。
 */
class BookDetailViewModel(
    private val bookId: String,
    private val bookRepo: BookRepository,
    private val netBookRepo: NetBookRepository,
    private val sourceRepo: BookSourceRepository,
    private val chapterDao: ChapterDao,
    private val downloader: OfflineDownloader,
    private val engine: BookSourceEngine,
    private val tagRepo: TagRepository,
    private val replaceRules: ReplaceRuleRepository,
    private val chineseConverter: IcuChineseConverter,
    private val appPrefs: AppPrefs,
) : ViewModel() {

    private val refreshing = MutableStateFlow(false)
    private val recoveringFile = MutableStateFlow(false)
    val recovering = recoveringFile
    private val _seriesVolumes = MutableStateFlow<List<LocalSeriesVolume>?>(null)
    val seriesVolumes = _seriesVolumes.asStateFlow()
    private val _savingSeries = MutableStateFlow(false)
    val savingSeries = _savingSeries.asStateFlow()

    private data class Catalog(val path: String?, val chapters: List<DetailChapter>)

    // 网络目录要跟随缓存变化。本地副本和合订本每次替换都换路径，同一路径只需读取一次。
    @OptIn(ExperimentalCoroutinesApi::class)
    private val catalogs: Flow<Catalog?> = chapterDao.observeDetailPath(bookId).distinctUntilChanged()
        .flatMapLatest { path ->
            if (path == null) chapterDao.observeDetailChapters(bookId).map { Catalog(null, it) }
            else flow {
                if (path.endsWith(".txt", ignoreCase = true)) bookRepo.prepareTxtCatalog(bookId)
                emit(Catalog(path, chapterDao.localDetailChapters(bookId, path)))
            }
        }
        .onStart<Catalog?> { emit(null) }

    /**
     * 书行 + 章节表 + 追更中，**只在页面看得见时**订阅（WhileSubscribed）。
     *
     * 从前两个 collect 挂在 viewModelScope 上常驻：详情页压在返回栈里时照收不误。从详情进书以后，
     * 阅读页每预取一章（改 isCached）章节表就失效一次，这边就跟着把整本几千章的目录重查一遍。
     * 章节流先发一个 null（[BookDetailUiState.chaptersLoaded] = false）：章节表通常比书行晚到，
     * 别先闪「共 0 章」。重新订阅时 StateFlow 留着上一份，返回详情页不会闪空。
     */
    val state: StateFlow<BookDetailUiState> = combine(
        // 追更会改 totalChapters / coverPath / intro —— 订阅书行，刷新后 UI 自动跟上
        bookRepo.observeBook(bookId).withPlainIntro(),
        catalogs,
        refreshing,
    ) { (book, plainIntro), catalog, refreshing ->
        // 两条 Flow 的回调顺序不固定，不能在新书行上展示上一版的章号，反过来也一样。
        val chapters = catalog?.takeIf { it.path == book?.localPath }?.chapters
        val chapterList = chapters.orEmpty()
        val missingLocal = if (book != null && book.type != BookType.NET && book.type != BookType.LOCAL_SERIES) {
            bookRepo.needsLocalFile(book)
        } else {
            false
        }
        BookDetailUiState(
            book = book,
            loaded = true,
            chapters = chapterList,
            chaptersLoaded = chapters != null,
            refreshing = refreshing,
            missingLocalFile = missingLocal,
            plainIntro = plainIntro,
            cachedCount = if (chapters != null) chapterList.count { it.isCached } else 0,
            currentChapterPos = if (book != null && book.readAt > 0 && chapters != null) {
                chapterList.indexOfFirst { it.index == book.readChapterIndex }
            } else -1,
        )
    }.flowOn(Dispatchers.Default)
        .withEpubToc()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BookDetailUiState())

    /** 同一份 EPUB 的目录、在读位置不随封面、评分和章节表失效而反复解析。只缓存结果，不持有 ZipFile。 */
    private fun Flow<BookDetailUiState>.withEpubToc(): Flow<BookDetailUiState> = flow {
        var previous: BookDetailUiState? = null
        collect { detail ->
            val book = detail.book
            if (book == null || book.type != BookType.LOCAL_EPUB || detail.missingLocalFile) {
                previous = null
                emit(detail)
                return@collect
            }
            val cached = previous?.takeIf { old ->
                val source = old.book ?: return@takeIf false
                source.localPath == book.localPath && source.localFileHash == book.localFileHash &&
                    source.readChapterIndex == book.readChapterIndex && source.readCharOffset == book.readCharOffset &&
                    (source.readAt > 0) == (book.readAt > 0)
            }
            if (cached != null) {
                emit(cached.copy(book = book, plainIntro = detail.plainIntro))
                return@collect
            }
            val handle = try {
                bookRepo.openLocal(book)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (handle == null) {
                previous = null
                emit(detail)
                return@collect
            }
            val resolved = handle.use {
                if (it.toc.isEmpty()) return@use null
                val catalog = detail.copy(
                    chapters = emptyList(), epubToc = it.toc, chaptersLoaded = true,
                    cachedCount = 0, currentChapterPos = -1,
                )
                if (book.readAt <= 0) return@use catalog
                // 长合集定位可能要读取整个正文文件。先让目录可见、可点，再更新高亮。
                emit(catalog)
                catalog.copy(currentChapterPos = it.epubCurrentTocIndex(book, replaceRules, chineseConverter))
            }
            previous = resolved
            emit(resolved ?: detail)
        }
    }.flowOn(Dispatchers.IO)

    val messages = MessageBus()
    internal val localUpdates = com.radium.inkwell.ui.bookshelf.LocalUpdateController(viewModelScope, bookRepo, messages)

    fun checkReplacement(uri: Uri) = localUpdates.checkFiles(listOf(uri), targetId = bookId)

    val tagSnapshot: StateFlow<VisibleTagSnapshot> = combine(
        bookRepo.books,
        tagRepo.groups,
        tagRepo.tags,
        tagRepo.bookTags,
    ) { books, groups, tags, bookTags ->
        val currentBook = books.firstOrNull { it.id == bookId }
        // Viewing a public book never reveals hidden-only tags; viewing a hidden book reveals its own tags.
        buildVisibleTagSnapshot(
            allBooks = books,
            groups = groups,
            tags = tags,
            bookTags = bookTags,
            showHidden = currentBook?.hidden == true,
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), VisibleTagSnapshot.EMPTY)

    fun editTags(changes: Map<String, Boolean>) {
        if (changes.isEmpty()) return
        viewModelScope.launch {
            try {
                tagRepo.editBookTags(listOf(bookId), changes)
                messages.emit("已更新标签")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "更新标签失败")
            }
        }
    }

    fun quickAddTag(name: String, groupId: String, onCreated: (String) -> Unit = {}) {
        viewModelScope.launch {
            try {
                val created = tagRepo.createTagAndAssign(name, groupId, listOf(bookId))
                onCreated(created.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "添加标签失败")
            }
        }
    }

    private val _coverEditor = MutableStateFlow<CoverEditorState?>(null)
    internal val coverEditor = _coverEditor.asStateFlow()
    private var coverSearch: Job? = null
    private var coverSearchGeneration = 0

    fun renameBook(name: String?) {
        viewModelScope.launch {
            try {
                bookRepo.renameBook(bookId, name)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "无法保存书名")
            }
        }
    }

    /** 只有编辑作者时才订阅。书架变化时重建索引，输入和删除历史都不用重新查库。 */
    internal fun suggestAuthors(query: Flow<String>): Flow<AuthorSuggestions> = combine(
        bookRepo.visibleAuthors.distinctUntilChanged().map(::ShelfAuthors),
        appPrefs.recentAuthors,
        query,
    ) { authors, recent, typed ->
        authors.suggest(typed, recent)
    }.flowOn(Dispatchers.Default)

    internal fun removeRecentAuthor(name: String) {
        viewModelScope.launch {
            try {
                appPrefs.removeRecentAuthor(name)
            } catch (e: java.io.IOException) {
                messages.emit("无法移除最近使用的作者")
            }
        }
    }

    fun updateBookInfo(customTitle: String?, customAuthor: String?) {
        viewModelScope.launch {
            val before = state.value.book
            try {
                bookRepo.updateBookInfo(bookId, customTitle, customAuthor)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "无法保存书籍信息")
                return@launch
            }
            // 只改书名、清空或取消编辑都不应改变最近记录。历史写入失败也不能误报书籍保存失败。
            val author = customAuthor?.trim().orEmpty()
            if (before != null && before.inShelf && !before.hidden && !before.deleted &&
                author.isNotEmpty() && author != before.displayAuthor.trim()
            ) {
                try {
                    appPrefs.rememberAuthor(author)
                } catch (e: java.io.IOException) {
                    messages.emit("已保存书籍信息，未能记录最近使用的作者")
                    return@launch
                }
            }
            messages.emit("已保存书籍信息")
        }
    }

    fun setRating(rating: Int) {
        viewModelScope.launch {
            try {
                bookRepo.setRating(bookId, rating)
                messages.emit(
                    if (rating > 0) "已评 ${com.radium.inkwell.data.db.entity.formatBookRating(rating)} 分"
                    else "已清除评分",
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "无法保存评分")
            }
        }
    }

    fun openCoverEditor() {
        val book = state.value.book?.takeUnless { it.deleted } ?: return
        if (_coverEditor.value == null) _coverEditor.value = CoverEditorState(query = book.title)
    }

    fun closeCoverEditor() {
        val editor = _coverEditor.value ?: return
        if (editor.saving) return
        stopCoverSearch()
        _coverEditor.value = null
        if (editor.saved) messages.emit("封面已保存")
    }

    fun setCoverQuery(query: String) = _coverEditor.update { editor ->
        if (editor == null || editor.searching || editor.busy) editor
        else CoverEditorState(query, selected = editor.selected as? CoverSelection.Local)
    }

    fun searchCovers() {
        val book = state.value.book ?: return
        val editor = _coverEditor.value ?: return
        val keyword = editor.query.trim()
        if (keyword.isEmpty() || editor.searching || editor.busy) return
        val author = book.author.takeIf { TitleMatch.normalize(book.title) == TitleMatch.normalize(keyword) }.orEmpty()
        val generation = ++coverSearchGeneration
        _coverEditor.value = CoverEditorState(
            query = keyword,
            selected = editor.selected as? CoverSelection.Local,
            searching = true,
            searched = true,
        )
        coverSearch = viewModelScope.launch {
            try {
                val sources = AutoSourceSwitcher.rank(sourceRepo.getEnabledForSwitch(), book.sourceId)
                _coverEditor.update { it?.copy(sourceCount = sources.size) }
                searchBookCovers(engine, sources, keyword, author) { candidates ->
                    _coverEditor.update { current ->
                        current?.copy(
                            results = if (candidates.isEmpty()) current.results else (current.results + candidates).distinctBy { it.url },
                            sourcesDone = current.sourcesDone + 1,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _coverEditor.update { it?.copy(error = "暂时无法搜索封面，请重试") }
            } finally {
                if (generation == coverSearchGeneration) _coverEditor.update { it?.copy(searching = false) }
            }
        }
    }

    fun stopCoverSearch() {
        coverSearchGeneration++
        coverSearch?.cancel()
        coverSearch = null
        _coverEditor.update { it?.copy(searching = false) }
    }

    internal fun selectCover(candidate: CoverCandidate) = _coverEditor.update {
        if (it == null || it.busy) it else it.copy(selected = CoverSelection.Source(candidate), error = null)
    }

    internal fun selectLocalCover(uri: Uri) {
        val editor = _coverEditor.value ?: return
        if (editor.busy) return
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
            _coverEditor.value = editor.copy(error = "无法读取这张图片，请选择其他图片")
            return
        }
        val selected = CoverSelection.Local(uri)
        _coverEditor.value = editor.copy(selected = selected, error = null)
        viewModelScope.launch {
            val displayName = bookRepo.localCoverDisplayName(uri) ?: return@launch
            _coverEditor.update { current ->
                if (current == null || current.selected !== selected) current
                else current.copy(selected = selected.copy(displayName = displayName))
            }
        }
    }

    fun saveCover() {
        val editor = _coverEditor.value ?: return
        val selected = editor.selected ?: return
        if (editor.busy) return
        stopCoverSearch()
        _coverEditor.update { it?.copy(saving = true, error = null) }
        viewModelScope.launch {
            try {
                when (selected) {
                    is CoverSelection.Source -> bookRepo.saveSourceCover(bookId, selected.candidate.url)
                    is CoverSelection.Local -> bookRepo.saveLocalCover(bookId, selected.uri)
                }
                _coverEditor.update { it?.copy(saving = false, saved = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _coverEditor.update { it?.copy(saving = false, error = "无法保存这张封面，请重试或选择其他封面") }
            }
        }
    }

    /** 当前缓存任务或上次留下的可续跑范围。 */
    val download: StateFlow<OfflineDownload?> = downloader.downloads
        .map { it[bookId] }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), downloader.downloads.value[bookId])

    fun startDownload(range: OfflineRange) = downloader.start(bookId, range)

    fun resumeDownload() = downloader.resume(bookId)

    fun cancelDownload() = downloader.cancel(bookId)

    fun recoverLocalFile(uri: Uri) {
        if (recoveringFile.value) return
        recoveringFile.value = true
        viewModelScope.launch {
            try {
                bookRepo.recoverLocalBook(bookId, uri)
                messages.emit("已恢复原文件，阅读进度已保留")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "无法恢复原文件")
            } finally {
                recoveringFile.value = false
            }
        }
    }

    fun loadSeriesEditor() {
        viewModelScope.launch {
            try {
                val book = bookRepo.getBook(bookId)?.takeIf { it.type == BookType.LOCAL_SERIES } ?: return@launch
                _seriesVolumes.value = bookRepo.volumesOf(book)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "无法打开分卷目录")
            }
        }
    }

    fun closeSeriesEditor() {
        if (!_savingSeries.value) _seriesVolumes.value = null
    }

    fun updateSeries(title: String, volumeIds: List<String>) = changeSeries {
        bookRepo.saveLocalSeries(title, volumeIds, bookId)
        _seriesVolumes.value = null
        messages.emit("已保存卷序")
    }

    fun splitSeries(onSplit: () -> Unit) = changeSeries {
        if (bookRepo.getBook(bookId)?.type == BookType.LOCAL_SERIES) {
            bookRepo.deleteBook(bookId)
            _seriesVolumes.value = null
            onSplit()
        }
    }

    private fun changeSeries(change: suspend () -> Unit) {
        if (_savingSeries.value) return
        _savingSeries.value = true
        viewModelScope.launch {
            try {
                change()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                messages.emit(e.message ?: "无法修改合订本")
            } finally {
                _savingSeries.value = false
            }
        }
    }

    /** 进度写完了，页面该进阅读器了 */
    private val _openReader = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val openReader: SharedFlow<Unit> = _openReader

    init {
        // 略微让开 350ms 进场滑入窗口再恢复离线任务状态，避免冷进场时与书架退场抢占主线程/IO。
        viewModelScope.launch {
            delay(380L)
            downloader.restore(bookId)
        }
        // WebDAV 只同步书行、不同步章节表。同步下来的网络书进详情时目录是空的 ——
        // 以前要等进阅读器才补抓，详情页自己却装聋作哑（菜单还写着「目录」）。
        // 进页发现章节表为空就自动追更一次；失败不弹提示打扰，留给空态里的「重新获取」。
        viewModelScope.launch {
            // 复用页面的首次查询，等真实目录到达后再判断是否需要补抓。
            val initial = state.first { it.book != null && (it.book.type != BookType.NET || it.chaptersLoaded) }
            if (initial.book?.type == BookType.NET && initial.chapters.isEmpty()) refresh(quiet = true)
        }
    }

    /**
     * 追更（刷新目录）。
     *
     * 顺带：封面为空时 refreshToc 会补抓详情（见 NetBookRepository）——
     * WebDAV 同步下来的书缺封面、缺目录，进详情自动跑一次就能两边都补齐。
     *
     * 转圈**先收起、再发提示**：提示走 [MessageBus]，发出去就返回。从前是在这里 await
     * `showSnackbar`，它要等那条提示自己消失（约 4 秒）才返回，转圈和「正在获取目录…」就陪着多挂 4 秒。
     */
    fun refresh(quiet: Boolean = false) {
        if (refreshing.value) return
        refreshing.value = true
        viewModelScope.launch {
            val trace = DiagnosticTrace("detail.refresh", "book")
            trace["book"] = UsageLog.reference(bookId)
            trace["quiet"] = quiet
            val message = try {
                trace.record { refreshMessage(trace) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "刷新失败: ${e.message}"
            } finally {
                refreshing.value = false
            }
            if (!quiet) messages.emit(message)
        }
    }

    /** 跑一遍追更，返回要给用户看的那句话 */
    private suspend fun refreshMessage(trace: DiagnosticTrace): String {
        // 取最新行：从进页到点刷新之间，换源可能已经改了 sourceId
        val book = bookRepo.getBook(bookId)
        if (book == null) {
            trace.fail("book_missing")
            return "书不存在"
        }
        trace.stage = "source"
        val rule = book.sourceId?.let { sourceRepo.getRule(it) }
        if (rule == null) {
            trace.fail("source_missing")
            return "来源不存在，先换源"
        }
        trace["source"] = UsageLog.reference(rule.id)
        trace.stage = "toc"
        return netBookRepo.refreshToc(book, rule).fold(
            onSuccess = { added ->
                trace["added"] = added
                if (added > 0) "更新了 $added 章" else "已经是最新的了"
            },
            onFailure = { e ->
                if (e is CancellationException) throw e
                trace.fail(e)
                "刷新失败: ${e.message}"
            },
        )
    }

    /**
     * 从目录第 [chapterIndex] 章开始读：先把进度写进库，再让页面进阅读器 —— 反过来的话
     * 阅读器开书时读到的还是旧进度。
     *
     * 写进度用 [NonCancellable]：点完立刻返回、或宽屏上马上换了一本书，这一格的 ViewModel 跟着清掉，
     * 这一笔也不能写丢（下次进书就不是你点的那章了）。
     */
    fun openChapter(chapterIndex: Int, originalPath: String?) {
        val current = state.value
        if (current.missingLocalFile || current.book == null) return
        // 旧列表的点击晚到时按现有进度打开。写库前再由 UPDATE 条件挡住点击期间发生的替换。
        if (current.book.localPath != originalPath) {
            _openReader.tryEmit(Unit)
            return
        }
        val readAt = ProgressWriteOrder.next(bookId)
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                bookRepo.saveProgress(bookId, chapterIndex, 0, readAt, expectedLocalPath = originalPath,
                    trigger = BookRepository.ProgressTrigger.DETAIL)
            }
            _openReader.emit(Unit)
        }
    }
}
