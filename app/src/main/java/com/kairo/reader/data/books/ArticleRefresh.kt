package com.kairo.reader.data.books

import android.content.Context
import androidx.room.withTransaction
import com.kairo.reader.core.model.Book
import com.kairo.reader.core.model.SavedAnnotationLimits
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.countWordsThroughToken
import com.kairo.reader.core.model.joinTokensForDisplay
import com.kairo.reader.core.tokenization.TokenizerRegistry
import com.kairo.reader.data.local.BookEntity
import com.kairo.reader.data.local.BookmarkEntity
import com.kairo.reader.data.local.KairoDatabase
import com.kairo.reader.data.local.ReadingPositionEntity
import com.kairo.reader.data.local.SavedAnnotationEntity
import com.kairo.reader.data.local.toDomain
import com.kairo.reader.data.local.toEntity
import java.io.File
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

private data class ArticleReadingState(
    val position: ReadingPositionEntity?,
    val bookmarks: List<BookmarkEntity>,
    val annotations: List<SavedAnnotationEntity>,
) {
    fun remap(old: List<Token>, fresh: List<Token>): ArticleReadingState {
        val anchors = ArticleAnchors(old, fresh)
        fun match(index: Int) = requireNotNull(anchors.locate(index)).first
        val newPosition = position?.let { saved ->
            require(saved.chapterIndex == 0)
            val index = if (saved.tokenIndex == old.size) fresh.size else match(saved.tokenIndex)
            val unchanged = old.getOrNull(saved.tokenIndex)?.text == fresh.getOrNull(index)?.text
            saved.copy(
                tokenIndex = index,
                wordIndex = countWordsThroughToken(fresh, index),
                rsvpResumeCursor = if (unchanged) saved.rsvpResumeCursor else -1,
                imagePageIndex = -1,
            )
        }
        val newBookmarks = bookmarks.map {
            require(it.chapterIndex == 0)
            it.copy(tokenIndex = match(it.tokenIndex))
        }
        require(newBookmarks.distinctBy { it.tokenIndex }.size == bookmarks.size)
        val newAnnotations = annotations.map { saved ->
            require(saved.chapterIndex == 0)
            val range = saved.toDomain().tokenRange
            val newRange = requireNotNull(anchors.locate(range.first, range.last))
            require(joinTokensForDisplay(old.subList(range.first, range.last + 1)) == saved.selectedText)
            require(newRange.last - newRange.first < SavedAnnotationLimits.MAX_SELECTED_TOKENS)
            val text = joinTokensForDisplay(fresh.subList(newRange.first, newRange.last + 1))
            require(text.isNotBlank() && text.length <= SavedAnnotationLimits.MAX_SELECTED_TEXT_CHARACTERS)
            saved.copy(startTokenIndex = newRange.first, endTokenIndex = newRange.last, selectedText = text)
        }
        return ArticleReadingState(newPosition, newBookmarks, newAnnotations)
    }
}

private suspend fun KairoDatabase.articleState(id: String) =
    ArticleReadingState(
        readingPositionDao().getPosition(id),
        bookmarkDao().getForBook(id),
        savedAnnotationDao().getForBook(id),
    )

// Parsing and token matching stay outside the transaction. Reject any concurrent edit at commit time.
internal suspend fun KairoDatabase.refreshArticle(
    context: Context,
    expected: BookEntity,
    load: suspend () -> Book,
): BookImportResult {
    val id = expected.id
    require(id.matches(Regex("[A-Za-z0-9_-]+")))
    val original = bookDao().getChaptersWithContent(id).single()
    require(original.index == 0 && bookDao().getBook(id) == expected)
    val saved = articleState(id)
    try {
        val book = load().copy(isCompleted = expected.isCompleted)
        val chapter = book.chapters.single()
        require(book.id.value == id && chapter.index == 0)
        val replacements = if (saved.position == null && saved.bookmarks.isEmpty() && saved.annotations.isEmpty()) {
            saved
        } else {
            saved.remap(
                TokenizerRegistry.resolve(expected.languageTag).tokenize(original.toDomain()),
                TokenizerRegistry.resolve(book.languageTag).tokenize(chapter),
            )
        }
        withTransaction {
            check(bookDao().getBook(id) == expected && bookDao().getChapter(id, 0) == original && articleState(id) == saved)
            bookDao().insertBook(
                book.toEntity(expected.importFingerprint),
                listOf(chapter.toEntity(book.id)),
                book.tableOfContents.mapIndexed { index, entry -> entry.toEntity(book.id, index) },
            )
            replacements.position?.let { readingPositionDao().savePosition(it) }
            bookmarkDao().deleteForBook(id)
            replacements.bookmarks.forEach { bookmarkDao().upsert(it) }
            replacements.annotations.forEach { savedAnnotationDao().upsertInternal(it) }
        }
        return BookImportResult(book, alreadyImported = false)
    } finally {
        // Cancellation can race a successful commit. Keep the assets referenced by the actual stored chapter.
        withContext(NonCancellable) {
            val directory = File(context.filesDir, "$ARTICLE_ASSETS/$id/images")
            val files = directory.listFiles() ?: return@withContext
            val paths = bookDao().getChapterMetadata(id, 0)?.toDomain()?.imagePaths ?: return@withContext
            val names = paths.mapTo(mutableSetOf()) { it.substringAfterLast('/') }
            files.forEach { if (it.isFile && it.name !in names) it.delete() }
        }
    }
}
