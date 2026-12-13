package com.kairo.reader.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

data class SearchPassageBookEntity(val bookId: String, val bookTitle: String,)

data class SearchPassageChapterPageEntity(val chapterIndex: Int, val chapterTitle: String?, val plainText: String,)

@Dao
interface SearchDao : ChapterTextQueries {
    @Query(
        """
        SELECT
            books.id AS bookId,
            books.title AS bookTitle
        FROM books
        WHERE (:bookId IS NULL OR books.id = :bookId)
          AND EXISTS (SELECT 1 FROM chapters WHERE chapters.bookId = books.id)
        ORDER BY lower(books.title), books.id
        """,
    )
    suspend fun searchPassageBooks(bookId: String?): List<SearchPassageBookEntity>

    // Only reject all-ASCII UTF-8 text. SQLite lower() is not Kotlin's Unicode case-fold;
    // multi-byte text (and embedded NUL, where SQLite length stops) must reach the matcher.
    @Query(
        """
        SELECT
            `index` AS chapterIndex,
            title AS chapterTitle,
            '' AS plainText
        FROM chapters
        WHERE bookId = :bookId AND `index` > :afterChapterIndex
          AND (:asciiNeedle IS NULL
               OR length(CAST(plainText AS BLOB)) != length(plainText)
               OR instr(lower(plainText), :asciiNeedle) > 0)
        ORDER BY `index`
        LIMIT :pageSize
        """,
    )
    suspend fun searchPassageChapterMetadataPage(
        bookId: String,
        afterChapterIndex: Int,
        pageSize: Int,
        asciiNeedle: String?,
    ): List<SearchPassageChapterPageEntity>

    // A multi-chunk read sees one consistent version, without loading other candidates.
    @Transaction
    suspend fun searchPassageChapterText(bookId: String, chapterIndex: Int): String? =
        readChapterPlainText(bookId, chapterIndex)

    @Query(
        """
        SELECT id, title, authors, languageTag, NULL AS coverImage, isCompleted, importFingerprint
        FROM books
        WHERE lower(title) LIKE :pattern ESCAPE '\'
           OR lower(authors) LIKE :pattern ESCAPE '\'
        ORDER BY lower(title), id
        LIMIT :limit OFFSET :offset
        """,
    )
    suspend fun searchBooks(
        pattern: String,
        limit: Int,
        offset: Long = 0,
    ): List<BookEntity>
}
