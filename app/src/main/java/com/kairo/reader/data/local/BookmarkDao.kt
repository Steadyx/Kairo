package com.kairo.reader.data.local

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class BookmarkWithBookEntity(
    @Embedded val bookmark: BookmarkEntity,
    @Embedded(prefix = "book_") val book: BookEntity,
    val chapterCount: Int,
)

@Dao
interface BookmarkDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: BookmarkEntity)

    @Query("DELETE FROM bookmarks WHERE id = :bookmarkId")
    suspend fun delete(bookmarkId: String)

    @Query("DELETE FROM bookmarks WHERE bookId = :bookId")
    suspend fun deleteForBook(bookId: String)

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY createdAt DESC")
    fun observeForBook(bookId: String): Flow<List<BookmarkEntity>>

    @Query("SELECT * FROM bookmarks WHERE bookId = :bookId ORDER BY createdAt DESC")
    suspend fun getForBook(bookId: String): List<BookmarkEntity>

    @Query(
        """
        SELECT
            bookmarks.id,
            bookmarks.bookId,
            bookmarks.chapterIndex,
            bookmarks.tokenIndex,
            bookmarks.previewText,
            bookmarks.createdAt,
            books.id AS book_id,
            books.title AS book_title,
            books.authors AS book_authors,
            books.languageTag AS book_languageTag,
            NULL AS book_coverImage,
            books.isCompleted AS book_isCompleted,
            books.importFingerprint AS book_importFingerprint,
            (SELECT COUNT(*) FROM chapters WHERE chapters.bookId = books.id) AS chapterCount
        FROM bookmarks
        JOIN books ON bookmarks.bookId = books.id
        ORDER BY bookmarks.createdAt DESC
        """,
    )
    fun observeWithBook(): Flow<List<BookmarkWithBookEntity>>
}
