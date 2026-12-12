package com.kairo.reader.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Link
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kairo.reader.R
import com.kairo.reader.core.model.Book
import com.kairo.reader.ui.tutorial.StartingTutorialTargetIds
import com.kairo.reader.ui.tutorial.startingTutorialTarget

@Composable
internal fun LibraryBooksContent(
    books: List<Book>,
    filter: LibraryBookFilter,
    bookProgress: Map<String, LibraryBookProgress>,
    compactLandscape: Boolean,
    horizontalImportActionVisible: Boolean,
    isImporting: Boolean,
    actions: LibraryTabContentActions,
    tutorialTargets: MutableMap<String, Rect>,
    onFilterChange: (LibraryBookFilter) -> Unit,
) {
    val visibleBooks =
        when (filter) {
            LibraryBookFilter.READING -> books.filterNot { it.isCompleted }
            LibraryBookFilter.COMPLETED -> books.filter { it.isCompleted }
            LibraryBookFilter.ALL -> books
        }
    LazyVerticalGrid(
        columns = libraryGridCells(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize().testTag(LIBRARY_BOOKS_LIST_TEST_TAG),
        contentPadding = PaddingValues(
            bottom = if (horizontalImportActionVisible) HORIZONTAL_IMPORT_ACTION_CLEARANCE else 0.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "import-sources", span = { GridItemSpan(maxLineSpan) }) {
            if (compactLandscape) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LibraryBookFilters(filter, onFilterChange)
                    CompactLibraryImportActions(isImporting, actions, tutorialTargets)
                }
            } else {
                LibraryImportSources(isImporting, actions, showHints = books.isEmpty())
            }
        }
        if (!compactLandscape && books.isNotEmpty()) {
            item(key = "book-filters", span = { GridItemSpan(maxLineSpan) }) {
                LibraryBookFilters(filter, onFilterChange)
            }
        }
        if (books.isNotEmpty() && visibleBooks.isEmpty()) {
            item(key = "filtered-empty", span = { GridItemSpan(maxLineSpan) }) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = stringResource(R.string.library_books_filter_empty),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(onClick = { onFilterChange(LibraryBookFilter.ALL) }) {
                            Text(stringResource(R.string.action_clear_filter))
                        }
                    }
                }
            }
        }
        items(visibleBooks, key = { it.id.value }) { book ->
            LibraryCard(
                book = book,
                progress = bookProgress[book.id.value],
                onOpen = actions.onOpen,
                onSetCompleted = actions.onSetCompleted,
                onRequestDelete = actions.onRequestDelete,
                compactLandscape = compactLandscape,
            )
        }
    }
}

@Composable
private fun LibraryBookFilters(filter: LibraryBookFilter, onFilterChange: (LibraryBookFilter) -> Unit) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        LibraryBookFilter.entries.forEach { option ->
            FilterChip(
                selected = filter == option,
                onClick = { onFilterChange(option) },
                label = { Text(stringResource(option.labelResource())) },
            )
        }
    }
}

@Composable
private fun CompactLibraryImportActions(
    isImporting: Boolean,
    actions: LibraryTabContentActions,
    tutorialTargets: MutableMap<String, Rect>,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        ImportBookButton(
            onClick = actions.onLaunchBookImport,
            enabled = !isImporting,
            compact = true,
            modifier =
            Modifier.startingTutorialTarget(StartingTutorialTargetIds.LIBRARY_IMPORT) {
                    targetId,
                    bounds,
                ->
                tutorialTargets[targetId] = bounds
            },
        )
        ReadFromLinkButton(
            onClick = actions.onShowReadLinkDialog,
            enabled = !isImporting,
            compact = true,
        )
        AddTextButton(
            onClick = actions.onShowAddTextDialog,
            enabled = !isImporting,
            compact = true,
        )
    }
}

@Composable
private fun LibraryImportSources(
    isImporting: Boolean,
    actions: LibraryTabContentActions,
    showHints: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showHints) {
            Text(stringResource(R.string.library_add_content_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.library_subtitle), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ImportSourceAction(
                icon = Icons.Default.Book,
                label = stringResource(R.string.library_source_book),
                supportingText = stringResource(R.string.library_source_book_hint),
                onClick = actions.onLaunchBookImport,
                enabled = !isImporting,
                prominent = showHints,
                showHint = showHints,
            )
            ImportSourceAction(
                icon = Icons.Default.Link,
                label = stringResource(R.string.library_source_link),
                supportingText = stringResource(R.string.library_source_link_hint),
                onClick = actions.onShowReadLinkDialog,
                enabled = !isImporting,
                showHint = showHints,
            )
            ImportSourceAction(
                icon = Icons.AutoMirrored.Filled.TextSnippet,
                label = stringResource(R.string.library_source_text),
                supportingText = stringResource(R.string.library_source_text_hint),
                onClick = actions.onShowAddTextDialog,
                enabled = !isImporting,
                showHint = showHints,
            )
        }
    }
}

private val HORIZONTAL_IMPORT_ACTION_CLEARANCE = 88.dp
internal const val LIBRARY_BOOKS_LIST_TEST_TAG = "library_books_list"

private fun LibraryBookFilter.labelResource(): Int =
    when (this) {
        LibraryBookFilter.READING -> R.string.library_filter_reading
        LibraryBookFilter.COMPLETED -> R.string.library_filter_completed
        LibraryBookFilter.ALL -> R.string.library_filter_all
    }
