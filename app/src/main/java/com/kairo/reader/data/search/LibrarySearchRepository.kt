package com.kairo.reader.data.search

import com.kairo.reader.core.model.LibrarySearchResult
import com.kairo.reader.data.local.SearchPassageBookEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

interface LibrarySearchRepository {
    suspend fun search(
        query: String,
        bookId: String? = null,
    ): List<LibrarySearchResult>
    fun searchUpdates(query: String, bookId: String? = null, cursor: LibrarySearchCursor? = null): Flow<LibrarySearchUpdate> = flow {
        emit(LibrarySearchUpdate(search(query, bookId), isComplete = true))
    }
}

data class LibrarySearchUpdate(
    val results: List<LibrarySearchResult>,
    val isComplete: Boolean,
    val nextCursor: LibrarySearchCursor? = null,
) {
    val hasMoreResults: Boolean get() = nextCursor != null
}

// Page boundaries belong to one controller/query; no mutable cursor on the shared repository.
class LibrarySearchCursor internal constructor(
    internal val query: String,
    internal val bookId: String?,
    internal val titleOffset: Long?,
    internal val savedOffset: Long?,
    internal val passage: PassageCursor?,
)

internal data class PassageCursor(
    // The ordered book catalogue is shared between boundaries, never the chapter bodies.
    val books: List<SearchPassageBookEntity>,
    val bookIndex: Int,
    val chapterIndex: Int,
    val utf16Offset: Int,
)
