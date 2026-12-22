package com.kairo.reader.ui.reader

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kairo.reader.core.dispatchers.DispatcherProvider
import com.kairo.reader.core.model.Book
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.LibrarySearchResult
import com.kairo.reader.core.model.TableOfContentsTarget
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.countWords
import com.kairo.reader.core.model.nearestWordIndex
import com.kairo.reader.core.tokenization.needsChapterWordCountRepair
import com.kairo.reader.data.books.BookRepository
import com.kairo.reader.data.search.codePointOffsetToUtf16Offset
import com.kairo.reader.data.search.resolveSearchResultTokenRange
import com.kairo.reader.data.token.MAX_CACHED_CHAPTER_TOKENS
import com.kairo.reader.data.token.TokenRepository
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

private const val PAGINATION_WORDS_MIN_DELTA = 14

@Suppress("TooGenericExceptionCaught")
private suspend fun <T> runCatchingPreservingCancellation(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (failure: Exception) {
        Result.failure(failure)
    }

private class ReaderBookSession(val book: Book,) {
    val cache = ReaderChapterCache()
    val initialWordCounts = book.chapters.map { if (it.isLinear) it.wordCount else 0 }
    var wordCountRepair: Job? = null
}

/**
 * ViewModel for the Reader screen.
 * Handles chapter loading, tokenization, and paragraph computation off the main thread.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModel(
    private val bookRepository: BookRepository,
    private val tokenRepository: TokenRepository,
    private val dispatcherProvider: DispatcherProvider,
    private val chapterProcessor: ReaderChapterProcessor = ReaderChapterProcessor(),
    private val imageBoundsResolver: ReaderImageBoundsResolver = ReaderImageBoundsResolver.NoOp,
) : ViewModel() {
    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private val tokenizationDispatcher = dispatcherProvider.default.limitedParallelism(1)

    private val activeSession = AtomicReference<ReaderBookSession?>(null)
    private val chapterLoadSequence = AtomicInteger(0)

    // Pending focus index to apply after chapter loads (thread-safe for cross-coroutine access)
    private val pendingFocusIndex = AtomicReference<Int?>(null)
    private val pendingPageIndex = AtomicReference<Int?>(null)
    private val wordsPerPageTarget = AtomicReference(DEFAULT_WORDS_PER_PAGE)

    /**
     * Load a book and optionally jump to a specific chapter and focus position.
     */
    fun loadBook(
        book: Book,
        initialChapterIndex: Int = 0,
        initialFocusIndex: Int = 0,
        initialSearchCodePointOffset: Int? = null,
        initialPageIndex: Int? = null,
    ) {
        val session = ReaderBookSession(book)
        activeSession.getAndSet(session)?.wordCountRepair?.cancel()
        chapterLoadSequence.incrementAndGet()
        _uiState.update {
            it.copy(
                chapterData = null,
                searchMatch = null,
                bookWordCounts = session.initialWordCounts,
                bookTotalWords = session.initialWordCounts.sum(),
                isLinearChapter = book.chapters.getOrNull(initialChapterIndex)?.isLinear != false,
                auxiliaryReturn = null,
            )
        }
        loadChapter(
            session = session,
            chapterIndex = initialChapterIndex,
            initialFocusIndex = initialFocusIndex,
            initialSearchCodePointOffset = initialSearchCodePointOffset,
            initialPageIndex = initialPageIndex,
        )
    }

    // Start only after a foreground chapter has been published. A session runs at most
    // one sweep; navigation can leave at most one shared token request already in flight.
    private fun repairWordCountsAfterLoad(session: ReaderBookSession) {
        if (session.wordCountRepair != null) return
        session.wordCountRepair = viewModelScope.launch {
            val counts = withContext(dispatcherProvider.io) { repairedWordCounts(session) } ?: return@launch
            if (activeSession.get() === session) {
                _uiState.update { it.copy(bookWordCounts = counts, bookTotalWords = counts.sum()) }
            }
        }
    }

    private suspend fun repairedWordCounts(session: ReaderBookSession): List<Int>? {
        val book = session.book
        val repaired = session.initialWordCounts.toMutableList()
        book.chapters.forEachIndexed { position, chapter ->
            if (chapter.isLinear && needsChapterWordCountRepair(chapter, book.languageTag)) {
                yield()
                val active = uiState.first { !it.isLoading }
                val loaded = active.takeIf { it.chapterIndex == position }?.chapterData ?: session.cache[position]
                val count = loaded?.totalWords ?: runCatchingPreservingCancellation {
                    countWords(tokenRepository.getTokens(book.id, chapter.index))
                }.getOrNull()
                if (count != null) repaired[position] = count
            }
        }
        return repaired.takeUnless { it == session.initialWordCounts }
    }

    /**
     * Load a chapter by index. Shows loading state immediately,
     * then processes tokens in background.
     */
    fun loadChapter(
        chapterIndex: Int,
        initialFocusIndex: Int? = null,
        initialPageIndex: Int? = null,
        initialCharacterOffset: Int? = null,
        initialSearchCodePointOffset: Int? = null,
        searchResult: LibrarySearchResult? = null,
    ) {
        val session = activeSession.get() ?: return
        val targetChapter = session.book.chapters.getOrNull(chapterIndex) ?: return
        _uiState.update { state ->
            val returnPosition =
                if (!targetChapter.isLinear && state.isLinearChapter && state.chapterData != null) {
                    ReaderReturnPosition(
                        state.chapterIndex,
                        state.focusIndex,
                        state.pageIndexOverride,
                        state.chapterData.wordCountByToken.getOrElse(state.focusIndex) { 0 },
                    )
                } else if (targetChapter.isLinear) {
                    null
                } else {
                    state.auxiliaryReturn
                }
            state.copy(isLinearChapter = targetChapter.isLinear, auxiliaryReturn = returnPosition)
        }
        loadChapter(
            session = session,
            chapterIndex = chapterIndex,
            initialFocusIndex = initialFocusIndex,
            initialPageIndex = initialPageIndex,
            initialCharacterOffset = initialCharacterOffset,
            initialSearchCodePointOffset = initialSearchCodePointOffset,
            searchResult = searchResult,
        )
    }

    private fun loadChapter(
        session: ReaderBookSession,
        chapterIndex: Int,
        initialFocusIndex: Int? = null,
        initialPageIndex: Int? = null,
        initialCharacterOffset: Int? = null,
        initialSearchCodePointOffset: Int? = null,
        searchResult: LibrarySearchResult? = null,
    ) {
        if (activeSession.get() !== session) return
        val book = session.book

        if (chapterIndex !in book.chapters.indices) return
        val requestId = chapterLoadSequence.incrementAndGet()

        val hasOffset = initialCharacterOffset != null ||
            initialSearchCodePointOffset != null ||
            searchResult?.matchStartCodePointOffset != null
        pendingFocusIndex.set((searchResult?.tokenIndex ?: initialFocusIndex).takeUnless { hasOffset })
        pendingPageIndex.set(
            when {
                hasOffset -> null
                initialPageIndex != null -> initialPageIndex
                initialFocusIndex == Int.MAX_VALUE -> Int.MAX_VALUE
                else -> null
            },
        )

        val cached = uiState.value.takeIf { it.chapterIndex == chapterIndex }?.chapterData ?: session.cache[chapterIndex]
        if (cached == null) {
            _uiState.update {
                it.copy(isLoading = true, chapterIndex = chapterIndex, chapterData = null, chapterLoadError = null)
            }
        }

        viewModelScope.launch {
            val processed = runCatchingPreservingCancellation {
                if (cached != null) return@runCatchingPreservingCancellation cached
                val chapter = withContext(dispatcherProvider.io) { bookRepository.getChapter(book.id, chapterIndex) }
                val tokens = tokenRepository.getTokens(book.id, chapterIndex, chapter)
                processChapter(book, chapter, tokens)
            }
            if (!isActiveSessionRequest(session, requestId)) return@launch
            val result = processed.getOrNull()
            val match = if (result == null || searchResult == null) null else result.resolveMatch(searchResult)
            val target = if (match?.result?.matchStartCodePointOffset != null) {
                match.tokenRange.first
            } else {
                result?.resolveOffset(initialCharacterOffset, initialSearchCodePointOffset)
            }
            if (!isActiveSessionRequest(session, requestId)) return@launch

            val pendingFocus = pendingFocusIndex.getAndSet(null)
            val page = pendingPageIndex.getAndSet(null)
            val focus = if (result == null) {
                0
            } else {
                session.cache[chapterIndex] = result
                target ?: pendingFocus?.let { result.tokens.nearestWordIndex(it) } ?: result.firstWordIndex.coerceAtLeast(0)
            }
            val error = processed.exceptionOrNull()?.let { it.message?.takeIf(String::isNotBlank) ?: DEFAULT_CHAPTER_LOAD_ERROR }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    chapterIndex = chapterIndex,
                    chapterData = result,
                    searchMatch = match ?: it.searchMatch,
                    navigationId = requestId,
                    chapterLoadError = error,
                    focusIndex = focus,
                    pageIndexOverride = page.takeIf { result != null },
                )
            }
            refreshPagination(session)
            preloadAdjacentChapters(session, chapterIndex)
            if (processed.isSuccess) repairWordCountsAfterLoad(session)
        }
    }

    private suspend fun ChapterData.resolveMatch(result: LibrarySearchResult): ReaderSearchMatch {
        if (result.matchStartCodePointOffset == null) return ReaderSearchMatch(result, result.tokenRange)
        return withContext(tokenizationDispatcher) {
            ReaderSearchMatch(result, resolveSearchResultTokenRange(result, plainText, tokens))
        }
    }

    private suspend fun ChapterData.resolveOffset(characterOffset: Int?, searchCodePointOffset: Int?): Int? {
        if (searchCodePointOffset == null) {
            if (characterOffset == null) return null
            contentsPositions[characterOffset]?.let { return it }
        }
        // An uncached search hit can require scanning a whole novel, even when it is already open.
        return withContext(tokenizationDispatcher) {
            val offset = searchCodePointOffset?.let { codePointOffsetToUtf16Offset(plainText, it) }
            offset?.let(::tokenIndexAt) ?: characterOffset?.let(::tokenIndexAt)
        }
    }

    private fun isActiveSessionRequest(
        session: ReaderBookSession,
        requestId: Int,
    ): Boolean =
        activeSession.get() === session &&
            chapterLoadSequence.get() == requestId

    fun loadTableOfContentsTarget(target: TableOfContentsTarget) {
        loadChapter(
            chapterIndex = target.chapterIndex,
            initialCharacterOffset = target.characterOffset,
        )
    }

    /**
     * Process a chapter on a background thread.
     * Returns null if chapter is empty.
     */
    private suspend fun processChapter(
        book: Book,
        chapter: Chapter,
        tokens: List<Token>,
    ): ChapterData? {
        val chapterData =
            withContext(tokenizationDispatcher) {
                chapterProcessor.process(chapter, tokens, wordsPerPageTarget.get(), book.tableOfContents)
            } ?: return null

        return resolveMissingImageBounds(chapterData)
    }

    private suspend fun resolveMissingImageBounds(chapterData: ChapterData): ChapterData {
        val unresolvedPaths =
            chapterData.blocks
                .asSequence()
                .filterIsInstance<ReaderImageBlock>()
                .filterNot { it.imageSize.hasCompleteValidImageSize() }
                .map { it.imagePath }
                .distinct()
                .toList()
        if (unresolvedPaths.isEmpty()) return chapterData

        val intrinsicSizesByPath = mutableMapOf<String, ReaderImageSize?>()
        unresolvedPaths.forEach { imagePath ->
            intrinsicSizesByPath[imagePath] = imageBoundsResolver.resolve(imagePath)
        }
        val resolvedBlocks =
            chapterData.blocks.map { block ->
                if (block !is ReaderImageBlock || block.imageSize.hasCompleteValidImageSize()) {
                    block
                } else {
                    val mergedSize =
                        mergeReaderImageSize(
                            authoredSize = block.imageSize,
                            intrinsicSize = intrinsicSizesByPath[block.imagePath],
                        )
                    if (mergedSize == block.imageSize) block else block.copy(imageSize = mergedSize)
                }
            }

        return if (resolvedBlocks == chapterData.blocks) {
            chapterData
        } else {
            chapterData.copy(blocks = resolvedBlocks)
        }
    }

    /**
     * Preload adjacent chapters in background so chapter switching feels instant.
     */
    private fun preloadAdjacentChapters(
        session: ReaderBookSession,
        currentIndex: Int,
    ) {
        val book = session.book

        if ((uiState.value.chapterData?.tokens?.size ?: 0) > MAX_CACHED_CHAPTER_TOKENS) return
        if (book.chapters[currentIndex].wordCount > MAX_CACHED_CHAPTER_TOKENS) return
        if ((book.chapters.getOrNull(currentIndex + 1)?.wordCount ?: 0) > MAX_CACHED_CHAPTER_TOKENS) return
        viewModelScope.launch(tokenizationDispatcher) {
            listOf(currentIndex + 1)
                .filter { it in book.chapters.indices }
                .filter { index ->
                    !session.cache.contains(index)
                }
                .forEach { index ->
                    val data =
                        runCatchingPreservingCancellation {
                            val chapter =
                                withContext(dispatcherProvider.io) {
                                    bookRepository.getChapter(book.id, index)
                                }
                            val tokens = tokenRepository.getTokens(book.id, index, chapter)
                            if (tokens.size > MAX_CACHED_CHAPTER_TOKENS) return@runCatchingPreservingCancellation null
                            processChapter(book, chapter, tokens)
                        }.getOrNull() ?: return@forEach
                    session.cache[index] = data
                }
        }
    }

    fun setFocusIndex(index: Int) = setPageIndex(null, index)

    fun applyFocusIndex(index: Int) {
        val uiState = _uiState.value
        if (uiState.isLoading || uiState.chapterData == null) {
            pendingFocusIndex.set(index)
            pendingPageIndex.set(null)
        }
        _uiState.update { it.copy(focusIndex = index, pageIndexOverride = null) }
    }

    fun setPageIndex(
        pageIndex: Int?,
        focusIndex: Int,
    ) {
        val uiState = _uiState.value
        if (uiState.isLoading || uiState.chapterData == null) {
            pendingFocusIndex.set(focusIndex)
            pendingPageIndex.set(pageIndex)
        } else {
            // Taps and page turns supersede a search still resolving in the open chapter.
            chapterLoadSequence.incrementAndGet()
        }
        _uiState.update {
            it.copy(
                focusIndex = focusIndex,
                pageIndexOverride = pageIndex,
            )
        }
    }

    fun updatePaginationMetrics(
        fontSizeSp: Float,
        viewportHeightDp: Int,
    ) {
        val resolvedWordsPerPage = chapterProcessor.wordsPerPage(fontSizeSp, viewportHeightDp)
        val previousWordsPerPage = wordsPerPageTarget.get()
        if (abs(resolvedWordsPerPage - previousWordsPerPage) < PAGINATION_WORDS_MIN_DELTA) return
        wordsPerPageTarget.set(resolvedWordsPerPage)

        activeSession.get()?.let(::refreshPagination)
    }

    // Reflow only the visible chapter. Cached chapters pick up the latest viewport on entry.
    private fun refreshPagination(session: ReaderBookSession) {
        val current = uiState.value
        val data = current.chapterData ?: return
        val target = wordsPerPageTarget.get()
        if (data.pages.isEmpty() || data.wordsPerPage == target) return
        viewModelScope.launch {
            val updated = withContext(tokenizationDispatcher) {
                if (wordsPerPageTarget.get() != target || uiState.value.chapterData !== data) return@withContext null
                chapterProcessor.repage(data, target)
            } ?: return@launch
            if (activeSession.get() !== session ||
                wordsPerPageTarget.get() != target ||
                uiState.value.chapterData !== data
            ) {
                return@launch
            }
            session.cache[current.chapterIndex] = updated
            _uiState.update { it.copy(chapterData = updated, pageIndexOverride = null) }
        }
    }

    @Suppress("unused")
    fun nextChapter() {
        val session = activeSession.get() ?: return
        val book = session.book
        val nextIndex = book.chapters.firstOrNull { it.isLinear && it.index > _uiState.value.chapterIndex }?.index
        if (nextIndex != null) {
            loadChapter(session = session, chapterIndex = nextIndex)
        }
    }

    @Suppress("unused")
    fun previousChapter() {
        val session = activeSession.get() ?: return
        val prevIndex = session.book.chapters.lastOrNull { it.isLinear && it.index < _uiState.value.chapterIndex }?.index
        if (prevIndex != null) {
            loadChapter(session = session, chapterIndex = prevIndex)
        }
    }

    /**
     * Clear cache when ViewModel is cleared to free memory.
     */
    override fun onCleared() {
        val session = activeSession.getAndSet(null)
        chapterLoadSequence.incrementAndGet()
        session?.cache?.clear()
    }

    companion object {
        private const val DEFAULT_CHAPTER_LOAD_ERROR = "Chapter could not be loaded."

        fun factory(
            bookRepository: BookRepository,
            tokenRepository: TokenRepository,
            dispatcherProvider: DispatcherProvider,
            imageBoundsResolver: ReaderImageBoundsResolver = ReaderImageBoundsResolver.NoOp,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    if (modelClass.isAssignableFrom(ReaderViewModel::class.java)) {
                        return ReaderViewModel(
                            bookRepository,
                            tokenRepository,
                            dispatcherProvider,
                            imageBoundsResolver = imageBoundsResolver,
                        ) as T
                    }
                    throw IllegalArgumentException("Unknown ViewModel class: ${modelClass.name}")
                }
            }
    }
}

// =============================================================================
// State classes
// =============================================================================
