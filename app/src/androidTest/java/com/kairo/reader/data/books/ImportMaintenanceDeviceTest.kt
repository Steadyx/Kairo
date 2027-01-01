package com.kairo.reader.data.books

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kairo.reader.core.dispatchers.DefaultDispatcherProvider
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.tokenization.CHAPTER_WORD_COUNT_VERSION
import com.kairo.reader.core.tokenization.needsChapterWordCountRepair
import com.kairo.reader.data.library.LibraryRepositoryImpl
import com.kairo.reader.data.local.BookmarkEntity
import com.kairo.reader.data.local.KairoDatabase
import com.kairo.reader.data.local.ReadingPositionEntity
import com.kairo.reader.data.local.SavedAnnotationEntity
import com.kairo.reader.data.local.toEntity
import com.kairo.reader.data.token.TokenRepositoryImpl
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.encoding.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** All files and database records belong to this fixture, never the personal library. */
@RunWith(AndroidJUnit4::class)
class ImportMaintenanceDeviceTest {
    private lateinit var directory: File
    private lateinit var database: KairoDatabase
    private lateinit var repository: BookRepositoryImpl
    private lateinit var fixtureContext: Context

    @Before
    fun setUp() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        directory = File(target.cacheDir, "import-regression-${UUID.randomUUID()}").apply { mkdirs() }
        fixtureContext = object : ContextWrapper(target) {
            override fun getFilesDir(): File = directory
            override fun getCacheDir(): File = directory
            override fun getApplicationContext(): Context = this
        }
        database = Room.inMemoryDatabaseBuilder(target, KairoDatabase::class.java).build()
        val dispatchers = DefaultDispatcherProvider()
        repository = BookRepositoryImpl(
            database,
            listOf(EpubBookParser(dispatchers), TextFileBookParser(dispatchers)),
            WebArticleExtractor(dispatchers),
            fixtureContext,
            dispatchers,
        )
    }

    @After
    fun tearDown() {
        database.close()
        directory.deleteRecursively()
    }

    @Test
    fun cjkImportCountsReadingUnitsAndMetadataDoesNotLoadText() = runBlocking {
        val result = repository.importText(TextImportRequest("这是一个没有空格但完全可以阅读的中文段落"))
        val chapter = result.book.chapters.single()
        assertTrue(chapter.wordCount > 1)
        val summary = repository.getBook(result.book.id).chapters.single()
        assertEquals(CHAPTER_WORD_COUNT_VERSION, summary.wordCountVersion)
        assertFalse(needsChapterWordCountRepair(summary, result.book.languageTag))
        assertTrue(summary.plainText.isEmpty())
        assertTrue(summary.htmlContent.isEmpty())
        assertEquals(chapter.plainText, repository.getChapter(result.book.id, 0).plainText)
        repository.updateChapterWordCount(result.book.id, 0, chapter.wordCount + 1)
        assertEquals(chapter.wordCount + 1, repository.getChapter(result.book.id, 0).wordCount)
    }

    @Test
    fun repairingUnchangedOrZeroCountsStillPersistsTheVersion() = runBlocking {
        val result = repository.importText(TextImportRequest("这是一个可以阅读的中文段落"))
        val id = result.book.id
        database.openHelper.writableDatabase.execSQL("UPDATE chapters SET wordCountVersion = 0")
        val count = repository.getBook(id).chapters.single().wordCount
        repository.updateChapterWordCount(id, 0, count)
        assertEquals(CHAPTER_WORD_COUNT_VERSION, repository.getBook(id).chapters.single().wordCountVersion)
        repository.updateChapterWordCount(id, 0, 0)
        val empty = repository.getBook(id).chapters.single()
        assertEquals(0, empty.wordCount)
        assertFalse(needsChapterWordCountRepair(empty, "zh-Hans"))
    }

    @Test
    fun deletionInvalidatesOnlyTheDeletedBooksCachedContent() = runBlocking {
        val first = repository.importText(TextImportRequest("First book with readable words."))
        val second = repository.importText(TextImportRequest("Second book with different readable words."))
        val dispatchers = DefaultDispatcherProvider()
        val tokens = TokenRepositoryImpl(repository, dispatchers)
        tokens.getTokens(first.book.id, 0)
        val secondTokens = tokens.getTokens(second.book.id, 0)
        val invalidated = mutableListOf<BookId>()
        val library = LibraryRepositoryImpl(
            repository, database, database.bookDao(), database.readingPositionDao(),
            database.bookmarkDao(), database.savedAnnotationDao(), database.readingSessionDao(),
            invalidateBookCaches = { id ->
                invalidated += id
                tokens.invalidateBook(id)
            },
            invalidateAllCaches = { error("Unrelated books must stay cached") },
            appContext = fixtureContext,
            dispatcherProvider = dispatchers,
        )
        library.delete(first.book.id.value)
        assertEquals(listOf(first.book.id), invalidated)
        assertTrue(runCatching { tokens.getTokens(first.book.id, 0) }.isFailure)
        assertTrue(secondTokens === tokens.getTokens(second.book.id, 0))
    }

    @Test
    fun reimportWaitsForDeletedBookAssetsToBeRemoved() = runBlocking {
        val request = TextImportRequest("An imported book with readable words.")
        val original = repository.importText(request)
        val deletionReachedCleanup = CountDownLatch(1)
        val allowCleanup = CountDownLatch(1)
        val blockDeletion = AtomicBoolean(true)
        val dispatchers = DefaultDispatcherProvider()
        val library = LibraryRepositoryImpl(
            repository, database, database.bookDao(), database.readingPositionDao(),
            database.bookmarkDao(), database.savedAnnotationDao(), database.readingSessionDao(),
            invalidateBookCaches = {
                if (blockDeletion.getAndSet(false)) {
                    deletionReachedCleanup.countDown()
                    check(allowCleanup.await(10, TimeUnit.SECONDS))
                }
            },
            invalidateAllCaches = {},
            appContext = fixtureContext,
            dispatcherProvider = dispatchers,
        )
        val deletion = async(Dispatchers.IO) { library.delete(original.book.id.value) }
        try {
            assertTrue(withContext(Dispatchers.IO) { deletionReachedCleanup.await(10, TimeUnit.SECONDS) })
            val reimport = async(Dispatchers.IO) { library.importText(request) }
            delay(200)
            assertFalse("Import must wait until deletion cleanup finishes", reimport.isCompleted)
            allowCleanup.countDown()
            deletion.await()
            assertEquals(original.book.id, reimport.await().book.id)
            assertEquals(original.book.id, repository.getBook(original.book.id).id)
        } finally {
            allowCleanup.countDown()
        }
    }

    @Test
    fun textFileDuplicatePreservesReadingDataAndDeletionAllowsReimport() = runBlocking {
        val library = LibraryRepositoryImpl(
            repository, database, database.bookDao(), database.readingPositionDao(),
            database.bookmarkDao(), database.savedAnnotationDao(), database.readingSessionDao(),
            invalidateBookCaches = {}, invalidateAllCaches = {},
            appContext = fixtureContext, dispatcherProvider = DefaultDispatcherProvider(),
        )
        val file = File(directory, "My_Novel.txt")
        val uri = Uri.fromFile(file)
        file.writeText("Chapter One\n\nSome readable words.")
        val original = library.import(uri).book
        val id = original.id.value
        val position = ReadingPositionEntity(id, 0, 1)
        val note = SavedAnnotationEntity("note", id, 0, 0, 1, "Chapter One", "My note", "BLUE", "NOTE", 1, 1)
        database.readingPositionDao().savePosition(position)
        assertTrue(database.savedAnnotationDao().upsert(note))
        file.writeText("Chapter One\r\n\r\nSome readable words.")
        val duplicate = library.import(uri)
        assertTrue(duplicate.alreadyImported)
        assertEquals(original.id, duplicate.book.id)
        assertEquals(position, database.readingPositionDao().getPosition(id))
        assertEquals(note, database.savedAnnotationDao().observeForBook(id).first().single())
        assertEquals(original.id, library.observeLibrary().first().single().id)

        library.delete(id)
        assertTrue(library.observeLibrary().first().isEmpty())
        val replacement = library.import(uri)
        assertFalse(replacement.alreadyImported)
        assertEquals("My Novel", library.observeLibrary().first().single().title)
        assertTrue(library.import(uri).alreadyImported)
        file.writeText("Chapter One\n\nA different edition.")
        assertFalse(library.import(uri).alreadyImported)
        assertEquals(2, library.observeLibrary().first().size)
    }

    @Test
    fun articleRefreshRepairsLegacyReadingPositionsAndKeepsNotesAndIllustrations() = runBlocking {
        val dispatchers = DefaultDispatcherProvider()
        val cache = TokenRepositoryImpl(repository, dispatchers)
        val library = LibraryRepositoryImpl(
            repository, database, database.bookDao(), database.readingPositionDao(),
            database.bookmarkDao(), database.savedAnnotationDao(), database.readingSessionDao(),
            invalidateBookCaches = cache::invalidateBook, invalidateAllCaches = cache::clearCache,
            appContext = fixtureContext, dispatcherProvider = dispatchers,
        )
        val bitmap = Bitmap.createBitmap(40, 32, Bitmap.Config.ARGB_8888)
        val image = ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            Base64.encode(it.toByteArray())
        }
        bitmap.recycle()
        val file = File(directory, "article.html")
        file.writeText(
            """<title>Article</title><h2>Start</h2><p>Intro.<sup class="reference">[2]</sup> Reliable words here.</p>
                <figure><img src="data:image/png;base64,$image"><figcaption>Diagram</figcaption></figure>
                <h2>End</h2><p>Final paragraph.</p>"""
        )
        val uri = Uri.fromFile(file)
        val original = library.import(uri).book
        val id = original.id.value
        val stored = requireNotNull(database.bookDao().getBook(id))
        val legacy = Chapter(0, "Article", "", "Start\n\nIntro.[2] Reliable words here.\n\nEnd\n\nFinal paragraph.")
        database.bookDao().insertBook(stored, listOf(legacy.toEntity(original.id)), emptyList())
        database.bookDao().setCompleted(id, true)
        val old = cache.getTokens(original.id, 0)
        val start = old.indexOfFirst { it.text == "Reliable" }
        val position = ReadingPositionEntity(id, 0, start, rsvpResumeCursor = 42)
        val bookmark = BookmarkEntity("bookmark", id, 0, start, "Reliable words", 1)
        val note = SavedAnnotationEntity("note", id, 0, start, start + 1, "Reliable words", "Keep this", "BLUE", "NOTE", 1, 1)
        database.readingPositionDao().savePosition(position)
        database.bookmarkDao().upsert(bookmark)
        assertTrue(database.savedAnnotationDao().upsert(note))
        val duplicate = library.import(uri)
        assertTrue(duplicate.alreadyImported)
        assertEquals(legacy.plainText, repository.getChapter(original.id, 0).plainText)
        val refreshed = requireNotNull(duplicate.refreshArticle).invoke()
        assertEquals(original.id, refreshed.book.id)
        assertTrue(refreshed.book.isCompleted)
        assertEquals(2, repository.getBook(original.id).tableOfContents.size)
        val chapter = repository.getChapter(original.id, 0)
        val assets = File(directory, chapter.imagePaths.single())
        assertTrue(assets.isFile)
        assertEquals(40, BitmapFactory.decodeFile(assets.absolutePath).width)
        val fresh = cache.getTokens(original.id, 0)
        val newStart = fresh.indexOfFirst { it.text == "Reliable" }
        assertTrue(newStart in 1 until start)
        assertEquals(listOf("2"), fresh.flatMap { it.references }.map { it.label })
        assertEquals(position.copy(tokenIndex = newStart, wordIndex = 3), database.readingPositionDao().getPosition(id))
        assertEquals(bookmark.copy(tokenIndex = newStart), database.bookmarkDao().getForBook(id).single())
        assertEquals(
            note.copy(startTokenIndex = newStart, endTokenIndex = newStart + 1),
            database.savedAnnotationDao().getForBook(id).single()
        )
        assertEquals(1, library.observeLibrary().first().size)
        library.delete(id)
        assertFalse(assets.exists())
    }

    @Test
    fun refreshRejectsRemovedHighlightsAndChangedFilesWithoutEditingTheBook() = runBlocking {
        val file = File(directory, "safe.html").apply { writeText("<p>Replacement article.</p>") }
        val uri = Uri.fromFile(file)
        val id = repository.importBook(uri).book.id
        val book = requireNotNull(database.bookDao().getBook(id.value))
        val old = Chapter(0, "Original", "", "Disappeared passage.")
        database.bookDao().insertBook(book, listOf(old.toEntity(id)), emptyList())
        val note = SavedAnnotationEntity("note", id.value, 0, 0, 1, "Disappeared passage", "Important", "BLUE", "NOTE", 1, 1)
        assertTrue(database.savedAnnotationDao().upsert(note))
        val refresh = requireNotNull(repository.importBook(uri).refreshArticle)
        assertTrue(runCatching { refresh() }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(note, database.savedAnnotationDao().getForBook(id.value).single())
        assertEquals(old, repository.getChapter(id, 0))
        database.savedAnnotationDao().delete(note.id)
        file.writeText("<p>Different content from the original file.</p>")
        assertTrue(runCatching { refresh() }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(old, repository.getChapter(id, 0))
        assertEquals(book, database.bookDao().getBook(id.value))
    }

    @Test
    fun aConcurrentBookmarkChangeAbortsRefresh() = runBlocking {
        val file = File(directory, "article.html").apply { writeText("<p>Original article.</p>") }
        val original = repository.importBook(Uri.fromFile(file)).book
        val id = original.id.value
        val expected = requireNotNull(database.bookDao().getBook(id))
        val added = BookmarkEntity("new", id, 0, 0, "Original", 1)
        val attempt = runCatching {
            database.refreshArticle(fixtureContext, expected) {
                database.bookmarkDao().upsert(added)
                original.copy(title = "Changed")
            }
        }
        assertTrue(attempt.exceptionOrNull() is IllegalStateException)
        assertEquals(expected, database.bookDao().getBook(id))
        assertEquals(added, database.bookmarkDao().getForBook(id).single())
    }

    @Test
    fun sameTextWithDifferentIllustrationsImportsAsSeparateBooks() = runBlocking {
        fun bookFile(name: String, color: Int): File {
            val file = File(directory, name)
            val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(color)
            val image = ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                output.toByteArray()
            }
            bitmap.recycle()
            ZipOutputStream(file.outputStream()).use { zip ->
                fun entry(name: String, bytes: ByteArray) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                entry(
                    "META-INF/container.xml",
                    """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""".toByteArray()
                )
                entry(
                    "content.opf",
                    """
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                    <metadata><title>Illustrated edition</title></metadata>
                    <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
                    <item id="image" href="image.png" media-type="image/png"/></manifest>
                    <spine><itemref idref="chapter"/></spine></package>
                    """.trimIndent().toByteArray()
                )
                entry("chapter.xhtml", """<html><body><p>The same readable text.</p><img src="image.png"/></body></html>""".toByteArray())
                entry("image.png", image)
            }
            return file
        }
        val first = repository.importBook(Uri.fromFile(bookFile("red.epub", android.graphics.Color.RED)))
        val second = repository.importBook(Uri.fromFile(bookFile("blue.epub", android.graphics.Color.BLUE)))
        assertFalse(second.alreadyImported)
        assertTrue(first.book.id != second.book.id)
        assertTrue(first.book.chapters.single().imagePaths.isNotEmpty())
        assertTrue(second.book.chapters.single().imagePaths.isNotEmpty())
    }

    @Test
    fun reimportRepairsLegacyEpubLinearityWithoutChangingCoordinates() = runBlocking {
        val file = File(directory, "legacy-order.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""")
            entry(
                "content.opf",
                """
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <metadata><title>Legacy order</title></metadata>
                <manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
                <item id="notes" href="notes.xhtml" media-type="application/xhtml+xml"/></manifest>
                <spine><itemref idref="chapter"/><itemref idref="notes" linear="no"/></spine></package>
                """.trimIndent()
            )
            entry("chapter.xhtml", """<html><body><p>Some readable text <a href="notes.xhtml#note">note</a>.</p></body></html>""")
            entry("notes.xhtml", """<html><body><p id="note">A linked footnote.</p></body></html>""")
        }
        val first = repository.importBook(Uri.fromFile(file)).book
        assertTrue(first.chapters.any { !it.isLinear })
        val legacy = first.chapters.map { chapter ->
            chapter.copy(
                isLinear = true,
                htmlContent = chapter.htmlContent.replace(Regex("\\s+data-kairo-(?:aux|offset)=\"[^\"]*\""), ""),
            ).toEntity(first.id)
        }
        fixtureContext.getSharedPreferences("epub_reading_order_repair", Context.MODE_PRIVATE)
            .edit().remove(first.id.value).commit()
        val extra = Chapter(first.chapters.size, "Unreferenced", "<p>Extra.</p>", "Extra.")
        database.bookDao().insertChapters(legacy + extra.toEntity(first.id))

        val result = repository.importBook(Uri.fromFile(file))
        assertTrue(result.alreadyImported)
        val repaired = database.bookDao().getChaptersWithContent(first.id.value)
        assertEquals(first.chapters.size + 1, repaired.size)
        first.chapters.forEach { chapter ->
            assertEquals(chapter.isLinear, repaired.single { it.index == chapter.index }.isLinear)
        }
        assertFalse(repaired.single { it.index == extra.index }.isLinear)
        assertEquals("Extra.", repaired.single { it.index == extra.index }.plainText)
        assertTrue(repaired.single { it.index == 0 }.htmlContent.contains("data-kairo-aux=\"1\""))
        assertTrue(repaired.single { it.index == 0 }.htmlContent.contains("data-kairo-offset=\""))
    }

    @Test
    fun ambiguousLegacyReimportFailsWithoutChangingTheExistingBook() = runBlocking {
        val file = File(directory, "ambiguous.epub")
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""")
            entry(
                "content.opf",
                """
                <package xmlns="http://www.idpf.org/2007/opf"><metadata><title>Ambiguous</title></metadata>
                <manifest><item id="one" href="chapter.xhtml" media-type="application/xhtml+xml"/></manifest>
                <spine><itemref idref="one"/></spine></package>
                """.trimIndent()
            )
            entry("chapter.xhtml", "<html><body><p>The same chapter text.</p></body></html>")
        }
        val first = repository.importBook(Uri.fromFile(file)).book
        database.bookDao().insertChapters(listOf(first.chapters.single().copy(index = 1).toEntity(first.id)))
        fixtureContext.getSharedPreferences("epub_reading_order_repair", Context.MODE_PRIVATE)
            .edit().remove(first.id.value).commit()
        val before = database.bookDao().getChaptersWithContent(first.id.value)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { repository.importBook(Uri.fromFile(file)) } }
        assertEquals(before, database.bookDao().getChaptersWithContent(first.id.value))
    }

    @Test
    fun oversizedSpineChapterFailsBeforeAnyBookIsPersisted() {
        val source = File(directory, "partial.epub")
        ZipOutputStream(source.outputStream()).use { zip ->
            fun entry(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
            entry("META-INF/container.xml", """<container><rootfiles><rootfile full-path="content.opf"/></rootfiles></container>""")
            entry(
                "content.opf",
                """
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <metadata><title>Partial book</title></metadata>
                <manifest><item id="one" href="one.xhtml" media-type="application/xhtml+xml"/>
                <item id="two" href="two.xhtml" media-type="application/xhtml+xml"/></manifest>
                <spine><itemref idref="one"/><itemref idref="two"/></spine></package>
                """.trimIndent()
            )
            entry("one.xhtml", "<html><body><p>A readable first chapter with enough words.</p></body></html>")
            entry("two.xhtml", "<html><body><p>${"word ".repeat(1_100_000)}</p></body></html>")
        }
        val failure = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repository.importBook(Uri.fromFile(source)) }
        }
        assertTrue(failure.message.orEmpty().contains("import limit"))
        runBlocking { assertEquals(null, database.bookDao().peekBook()) }
    }

    @Test
    fun oversizedIgnoredAssetFailsBeforeAnyBookIsPersisted() {
        val source = File(directory, "ignored-asset.epub")
        ZipOutputStream(source.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("ignored.bin"))
            val block = ByteArray(8192)
            repeat(4224) { zip.write(block) } // 33 MiB expanded, below 40 KiB compressed.
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("chapter.xhtml"))
            zip.write("<html><body><p>A readable chapter.</p></body></html>".toByteArray())
            zip.closeEntry()
        }
        assertTrue(source.length() < 40 * 1024)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repository.importBook(Uri.fromFile(source)) }
        }
        assertTrue(failure.message.orEmpty().contains("decompression limit"))
        runBlocking { assertEquals(null, database.bookDao().peekBook()) }
    }

    @Test
    fun smallCompressedCoverStillGetsResized() {
        val bitmap = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
        val source = ByteArrayOutputStream().use { output ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
            output.toByteArray()
        }
        bitmap.recycle()
        assertTrue(source.size < 256 * 1024)
        val optimized = requireNotNull(CoverImageOptimizer.optimize(source))
        assertFalse(source.contentEquals(optimized))
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(optimized, 0, optimized.size, bounds)
        assertTrue(bounds.outWidth in 1..1080)
        assertTrue(bounds.outHeight in 1..1080)
    }
}
