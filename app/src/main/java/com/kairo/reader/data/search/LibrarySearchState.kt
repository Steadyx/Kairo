package com.kairo.reader.data.search

import com.kairo.reader.core.model.LibrarySearchResult
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface LibrarySearchState {
    data object Idle : LibrarySearchState

    data class Loading(val query: String) : LibrarySearchState

    data class Success(
        val query: String,
        val results: List<LibrarySearchResult>,
        val isSearching: Boolean = false,
        val resultPage: Int = 0,
        val hasMoreResults: Boolean = false,
    ) : LibrarySearchState

    data class Error(val query: String) : LibrarySearchState
}

class LibrarySearchController(
    private val repository: LibrarySearchRepository,
    private val scope: CoroutineScope,
    private val bookId: String? = null,
    private val debounceMs: Long = SEARCH_DEBOUNCE_MS,
) {
    private val mutableState = MutableStateFlow<LibrarySearchState>(LibrarySearchState.Idle)
    val state: StateFlow<LibrarySearchState> = mutableState.asStateFlow()

    private var searchJob: Job? = null
    private var lastQuery = ""
    private var resultPage = 0
    private val pageStarts = mutableListOf<LibrarySearchCursor>()

    fun search(rawQuery: String) {
        val query = normalizeLibrarySearchQuery(rawQuery)
        pageStarts.clear()
        lastQuery = query
        resultPage = 0
        searchPage(debounceMs)
    }

    fun changePage(page: Int) {
        if (page < 0 || (page == resultPage && mutableState.value !is LibrarySearchState.Error)) return
        if (page > pageStarts.size) return
        resultPage = page
        searchPage()
    }

    private fun searchPage(delayMs: Long = 0L) {
        val query = lastQuery
        val requestedPage = resultPage
        val cursor = pageStarts.getOrNull(requestedPage - 1)
        searchJob?.cancel()
        if (query.length < LibrarySearchConstraints.MIN_QUERY_LENGTH) {
            mutableState.value = LibrarySearchState.Idle
            return
        }
        mutableState.value = LibrarySearchState.Loading(query)
        searchJob =
            scope.launch {
                try {
                    delay(delayMs)
                    repository.searchUpdates(query, bookId, cursor).collect { update ->
                        ensureActive()
                        if (update.isComplete) {
                            // Revisiting a page can change every later boundary.
                            pageStarts.subList(requestedPage, pageStarts.size).clear()
                            update.nextCursor?.let { pageStarts.add(it) }
                        }
                        mutableState.value = LibrarySearchState.Success(
                            query,
                            update.results.take(LibrarySearchConstraints.MAX_RESULTS),
                            isSearching = !update.isComplete,
                            resultPage = requestedPage,
                            hasMoreResults = update.hasMoreResults,
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ensureActive()
                    mutableState.value = LibrarySearchState.Error(query)
                }
            }
    }

    fun retry() {
        searchPage()
    }

    fun cancel() = search("")
}

private const val SEARCH_DEBOUNCE_MS = 250L
