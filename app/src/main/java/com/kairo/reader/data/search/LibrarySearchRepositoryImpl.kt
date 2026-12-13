package com.kairo.reader.data.search

import com.kairo.reader.core.dispatchers.DispatcherProvider
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.LibrarySearchResult
import com.kairo.reader.core.model.LibrarySearchResultKind
import com.kairo.reader.data.local.SavedAnnotationDao
import com.kairo.reader.data.local.SearchDao
import com.kairo.reader.data.local.SearchPassageBookEntity
import com.kairo.reader.data.local.SearchPassageChapterPageEntity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class LibrarySearchRepositoryImpl(
    private val searchDao: SearchDao,
    private val annotationDao: SavedAnnotationDao,
    private val dispatcherProvider: DispatcherProvider,
) : LibrarySearchRepository {
    override suspend fun search(query: String, bookId: String?): List<LibrarySearchResult> =
        searchUpdates(query, bookId).last().results

    override fun searchUpdates(query: String, bookId: String?, cursor: LibrarySearchCursor?): Flow<LibrarySearchUpdate> = channelFlow {
        val normalized = normalizeLibrarySearchQuery(query)
        if (normalized.length < LibrarySearchConstraints.MIN_QUERY_LENGTH) {
            send(LibrarySearchUpdate(emptyList(), isComplete = true))
            return@channelFlow
        }
        require(cursor == null || (cursor.query == normalized && cursor.bookId == bookId))
        if (bookId != null) {
            val page = searchPassages(normalized, bookId, cursor?.passage) { partial ->
                send(LibrarySearchUpdate(partial, isComplete = false))
            }
            val next = page.nextPassage?.let { LibrarySearchCursor(normalized, bookId, null, null, it) }
            send(LibrarySearchUpdate(page.items, isComplete = true, nextCursor = next))
            return@channelFlow
        }
        val titleOffset = if (cursor == null) 0L else cursor.titleOffset
        val savedOffset = if (cursor == null) 0L else cursor.savedOffset
        val groups = MutableList(SEARCH_GROUP_COUNT) { SearchResultPage(emptyList()) }
        val completed = mutableSetOf<Int>()
        val publicationMutex = Mutex()
        suspend fun publish(index: Int, page: SearchResultPage, complete: Boolean) {
            publicationMutex.withLock {
                groups[index] = page
                if (complete) completed += index
                val allComplete = completed.size == SEARCH_GROUP_COUNT
                val next = if (allComplete && groups.any { it.hasMore || it.nextPassage != null }) {
                    LibrarySearchCursor(
                        normalized,
                        bookId,
                        titleOffset?.takeIf { groups[BOOK_GROUP].hasMore }?.plus(BOOK_RESULT_LIMIT),
                        savedOffset?.takeIf { groups[SAVED_GROUP].hasMore }?.plus(SAVED_RESULT_LIMIT),
                        groups[PASSAGE_GROUP].nextPassage,
                    )
                } else {
                    null
                }
                val results = fairMergeSearchResults(groups.map { it.items }, LibrarySearchConstraints.MAX_RESULTS)
                send(LibrarySearchUpdate(results, allComplete, next))
            }
        }
        val pattern = normalized.toSqlLikePattern()
        launch {
            publish(BOOK_GROUP, titleOffset?.let { searchBookTitles(pattern, it) } ?: SearchResultPage(emptyList()), complete = true)
        }
        launch {
            publish(SAVED_GROUP, savedOffset?.let { searchSaved(pattern, it) } ?: SearchResultPage(emptyList()), complete = true)
        }
        launch {
            val page = if (cursor == null || cursor.passage != null) {
                searchPassages(normalized, bookId = null, cursor = cursor?.passage) { partial ->
                    publish(PASSAGE_GROUP, SearchResultPage(partial), complete = false)
                }
            } else {
                SearchResultPage(emptyList())
            }
            publish(PASSAGE_GROUP, page, complete = true)
        }
    }.flowOn(dispatcherProvider.io)

    private suspend fun searchBookTitles(pattern: String, offset: Long): SearchResultPage {
        val books = searchDao.searchBooks(pattern, BOOK_RESULT_LIMIT + 1, offset)
        val results = books.take(BOOK_RESULT_LIMIT).map { book ->
            LibrarySearchResult(
                id = "book:${book.id}",
                kind = LibrarySearchResultKind.BOOK,
                bookId = BookId(book.id),
                bookTitle = book.title,
                chapterIndex = 0,
                chapterTitle = null,
                tokenIndex = 0,
                endTokenIndex = 0,
                title = book.title,
                snippet = book.authors.joinToString(", "),
            )
        }
        return SearchResultPage(results, hasMore = books.size > BOOK_RESULT_LIMIT)
    }

    private suspend fun searchPassages(
        query: String,
        bookId: String?,
        cursor: PassageCursor?,
        onResults: suspend (List<LibrarySearchResult>) -> Unit,
    ): SearchResultPage {
        val results = mutableListOf<LibrarySearchResult>()
        val books = cursor?.books ?: searchDao.searchPassageBooks(bookId)
        // FTS token matches are not a substitute for arbitrary literal substrings.
        val asciiNeedle = query.takeIf { text -> text.all { it in ' '..'~' } }?.lowercase()
        for (bookIndex in (cursor?.bookIndex ?: 0) until books.size) {
            val book = books[bookIndex]
            val boundary = cursor?.takeIf { it.bookIndex == bookIndex }
            var afterChapterIndex = boundary?.chapterIndex?.minus(1) ?: INITIAL_CHAPTER_INDEX_CURSOR
            while (true) {
                currentCoroutineContext().ensureActive()
                val page = searchDao.searchPassageChapterMetadataPage(book.bookId, afterChapterIndex, PASSAGE_PAGE_SIZE, asciiNeedle)
                val previousResultCount = results.size
                for (metadata in page) {
                    currentCoroutineContext().ensureActive()
                    val body = searchDao.searchPassageChapterText(book.bookId, metadata.chapterIndex) ?: continue
                    val chapter = metadata.copy(plainText = body)
                    val start = boundary?.takeIf { it.chapterIndex == chapter.chapterIndex }?.utf16Offset ?: 0
                    val next = appendChapterMatches(results, book, chapter, query, start)
                    if (next != null) {
                        return SearchResultPage(results, nextPassage = PassageCursor(books, bookIndex, chapter.chapterIndex, next))
                    }
                }
                if (results.size != previousResultCount) onResults(results.toList())
                if (page.size < PASSAGE_PAGE_SIZE) break
                afterChapterIndex = page.last().chapterIndex
            }
        }
        return SearchResultPage(results)
    }

    private suspend fun appendChapterMatches(
        results: MutableList<LibrarySearchResult>,
        book: SearchPassageBookEntity,
        chapter: SearchPassageChapterPageEntity,
        query: String,
        start: Int,
    ): Int? {
        var searchFrom = start.coerceAtMost(chapter.plainText.length)
        var codePointFrom = chapter.plainText.codePointCount(0, searchFrom)
        while (searchFrom <= chapter.plainText.length - query.length) {
            currentCoroutineContext().ensureActive()
            val match = chapter.plainText.indexOf(query, startIndex = searchFrom, ignoreCase = true)
            if (match < 0) break
            // The first unconsumed real match is the next page boundary (not the previous hit).
            if (results.size == LibrarySearchConstraints.PASSAGE_RESULTS_PER_PAGE) return match
            val codePointStart = codePointFrom + chapter.plainText.codePointAdvance(searchFrom, match)
            searchFrom = match + query.length
            val codePointLength = chapter.plainText.codePointAdvance(match, searchFrom)
            codePointFrom = codePointStart + codePointLength
            results += chapter.toSearchResult(book, query, match, codePointStart, codePointLength)
        }
        return null
    }

    private fun SearchPassageChapterPageEntity.toSearchResult(
        book: SearchPassageBookEntity,
        query: String,
        matchStartUtf16Offset: Int,
        matchStartCodePointOffset: Int,
        matchLengthCodePoints: Int,
    ): LibrarySearchResult {
        return LibrarySearchResult(
            id = "passage:${book.bookId}:$chapterIndex:$matchStartCodePointOffset",
            kind = LibrarySearchResultKind.PASSAGE,
            bookId = BookId(book.bookId),
            bookTitle = book.bookTitle,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            tokenIndex = 0,
            endTokenIndex = 0,
            matchStartCodePointOffset = matchStartCodePointOffset,
            matchLengthCodePoints = matchLengthCodePoints,
            title = chapterTitle?.takeIf(String::isNotBlank) ?: book.bookTitle,
            snippet =
            buildSearchSnippet(
                text = plainText,
                matchOffset = matchStartUtf16Offset,
                matchLength = query.length,
                contextCharacters = SNIPPET_CONTEXT_CHARS,
            ),
        )
    }

    private suspend fun searchSaved(pattern: String, offset: Long): SearchResultPage {
        val saved = annotationDao.searchWithBook(pattern, SAVED_RESULT_LIMIT + 1, offset)
        val results = saved.take(SAVED_RESULT_LIMIT).map { item ->
            val annotation = item.annotation
            LibrarySearchResult(
                id = "saved:${annotation.id}",
                kind = LibrarySearchResultKind.SAVED,
                bookId = BookId(annotation.bookId),
                bookTitle = item.book.title,
                chapterIndex = annotation.chapterIndex,
                chapterTitle = null,
                tokenIndex = annotation.startTokenIndex,
                endTokenIndex = annotation.endTokenIndex,
                title = annotation.note.takeIf(String::isNotBlank) ?: item.book.title,
                snippet = annotation.selectedText,
            )
        }
        return SearchResultPage(results, hasMore = saved.size > SAVED_RESULT_LIMIT)
    }

    private companion object {
        const val SEARCH_GROUP_COUNT = 3
        const val BOOK_GROUP = 0
        const val PASSAGE_GROUP = 1
        const val SAVED_GROUP = 2
        const val BOOK_RESULT_LIMIT = 20
        const val PASSAGE_PAGE_SIZE = 8
        const val SAVED_RESULT_LIMIT = 20
        const val SNIPPET_CONTEXT_CHARS = 56
        const val INITIAL_CHAPTER_INDEX_CURSOR = -1
    }
}

private data class SearchResultPage(
    val items: List<LibrarySearchResult>,
    val hasMore: Boolean = false,
    val nextPassage: PassageCursor? = null,
)
