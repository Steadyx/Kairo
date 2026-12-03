package com.kairo.reader.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import com.kairo.reader.core.model.ReadingMomentum

@Composable
internal fun LibrarySelectedTabContent(
    state: LibraryTabContentState,
    actions: LibraryTabContentActions,
    momentum: @Composable () -> ReadingMomentum?,
    tutorialTargets: MutableMap<String, Rect>,
    onBookFilterChange: (LibraryBookFilter) -> Unit,
    onSavedFilterChange: (SavedFilter) -> Unit,
) {
    when (state.selectedTab) {
        LibraryTab.Books ->
            LibraryBooksContent(
                books = state.books,
                filter = state.bookFilter,
                bookProgress = state.bookProgress,
                compactLandscape = state.compactLandscape,
                horizontalImportActionVisible = state.horizontalImportActionVisible,
                isImporting = state.isImporting,
                actions = actions,
                tutorialTargets = tutorialTargets,
                onFilterChange = onBookFilterChange,
            )
        LibraryTab.Saved ->
            LibrarySavedContent(
                bookmarks = state.bookmarks,
                annotations = state.annotations,
                filter = state.savedFilter,
                onFilterChange = onSavedFilterChange,
                onOpenSaved = actions.onOpenBookmark,
                onDeleteBookmark = actions.onDeleteBookmark,
                onDeleteAnnotation = actions.onDeleteAnnotation,
                onEditAnnotation = actions.onEditAnnotation,
                onRequestNoteExport = actions.onRequestNoteExport,
                onClearBookmarksForBook = actions.onRequestClearBookmarks,
            )
        LibraryTab.Momentum -> {
            val summary = momentum()
            if (summary == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                LibraryMomentumContent(
                    momentum = summary,
                    weeklyGoalMinutes = state.weeklyGoalMinutes,
                    onWeeklyGoalChange = actions.onWeeklyGoalChange,
                    onResetMomentum = actions.onResetMomentum,
                )
            }
        }
    }
}
