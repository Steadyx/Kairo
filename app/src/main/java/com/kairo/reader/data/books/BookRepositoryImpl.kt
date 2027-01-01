package com.kairo.reader.data.books

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import com.kairo.reader.core.dispatchers.DispatcherProvider
import com.kairo.reader.core.language.BookLanguageResolver
import com.kairo.reader.core.model.Book
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.countWords
import com.kairo.reader.core.tokenization.CHAPTER_WORD_COUNT_VERSION
import com.kairo.reader.core.tokenization.countChapterWords
import com.kairo.reader.core.tokenization.requiresTokenizedWordCount
import com.kairo.reader.data.local.BookEntity
import com.kairo.reader.data.local.EpubChapterCoordinate
import com.kairo.reader.data.local.KairoDatabase
import com.kairo.reader.data.local.toDomain
import com.kairo.reader.data.local.toEntity
import com.kairo.reader.data.local.withBoundedMetadata
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class BookRepositoryImpl(
    private val database: KairoDatabase,
    private val parsers: List<BookParser>,
    private val webArticleExtractor: WebArticleExtractor,
    private val appContext: android.content.Context,
    private val dispatcherProvider: DispatcherProvider,
) : BookRepository {
    private val bookDao = database.bookDao()
    private val epubNavigationDao = database.epubNavigationDao()

    // Mutex to prevent concurrent import operations which can crash the app
    private val importMutex = Mutex()
    private val epubRepairPreferences = appContext.getSharedPreferences(EPUB_REPAIR_PREFERENCES, Context.MODE_PRIVATE)
    private val persistedNavigationRepairResolver = PersistedEpubNavigationRepairResolver()
    private val persistedNavigationContentRewriter = EpubContentRewriter()

    override suspend fun importBook(uri: Uri, displayName: String?): BookImportResult =
        importMutex.withLock {
            val sourceDisplayName = displayName?.takeIf(String::isNotBlank) ?: resolveDisplayName(uri)
            val extensionCandidates = resolveExtensionCandidates(uri, sourceDisplayName)
            val supportedExtensionList = extensionCandidates.joinToString { extension -> ".$extension" }
            val provisionalExtension =
                findParserMatch(extensionCandidates)?.second ?: throw IllegalArgumentException(
                    "No parser found for $supportedExtensionList files"
                )

            val importSource = prepareImportSource(uri, provisionalExtension, sourceDisplayName)
            try {
                val detectedExtension = BookImportFormatDetector.detect(appContext, importSource.parseUri)
                val parserCandidates =
                    (listOfNotNull(detectedExtension) + extensionCandidates).distinct()
                val (parser, extension) =
                    findParserMatch(parserCandidates) ?: throw IllegalArgumentException(
                        "No parser found for $supportedExtensionList files"
                    )
                val sourceFingerprint =
                    importSource.sourceFingerprint?.let { fingerprint ->
                        ImportFingerprint.withSourceExtension(fingerprint, extension)
                    }
                val existingByFingerprint =
                    sourceFingerprint?.let { fingerprint ->
                        bookDao.getBookByImportFingerprint(fingerprint)
                    }
                if (existingByFingerprint != null) {
                    if (extension in BookImportFormats.html.extensions) {
                        return@withLock existingArticle(existingByFingerprint) { bookId ->
                            val staged = requireNotNull(stageImportSource(uri, extension, sourceDisplayName))
                            try {
                                require(staged.sourceFingerprint == sourceFingerprint)
                                parser.parse(appContext, staged.parseUri, bookId, staged.sourceDisplayName)
                            } finally {
                                staged.deleteTempFile()
                            }
                        }
                    }
                    val linearityRepaired =
                        if (extension in BookImportFormats.epub.extensions &&
                            !epubRepairPreferences.getBoolean(existingByFingerprint.id, false)
                        ) {
                            repairPersistedEpubLinearity(existingByFingerprint.id, parser, importSource)
                        } else {
                            false
                        }
                    val navigationRepaired =
                        repairPersistedEpubNavigation(
                            bookId = existingByFingerprint.id,
                            extension = extension,
                        )
                    if (extension in BookImportFormats.epub.extensions &&
                        bookDao.getTableOfContentsEntries(existingByFingerprint.id).isEmpty()
                    ) {
                        refreshMissingEpubTableOfContents(
                            existing = existingByFingerprint,
                            parser = parser,
                            importSource = importSource,
                        )?.let { refreshed -> return@withLock refreshed }
                    }
                    return@withLock existingBookImportResult(
                        existing = existingByFingerprint,
                        includeChapterContent = navigationRepaired || linearityRepaired,
                    )
                }

                val bookId =
                    sourceFingerprint?.let(ImportFingerprint::bookIdForFingerprint)
                        ?: BookId(UUID.randomUUID().toString())
                var importCompleted = false
                try {
                    val parsedBook =
                        parser.parse(
                            context = appContext,
                            uri = importSource.parseUri,
                            bookId = bookId,
                            sourceDisplayName = importSource.sourceDisplayName,
                        )
                    val result = persistImportedBook(parsedBook, sourceFingerprint)
                    if (extension in BookImportFormats.epub.extensions && !result.alreadyImported) {
                        epubRepairPreferences.edit { putBoolean(result.book.id.value, true) }
                    }
                    importCompleted = true
                    return@withLock result
                } finally {
                    if (!importCompleted) {
                        deleteBookAssets(bookId.value)
                    }
                }
            } finally {
                importSource.deleteTempFile()
            }
        }

    private suspend fun repairPersistedEpubNavigation(
        bookId: String,
        extension: String,
    ): Boolean {
        if (extension !in BookImportFormats.epub.extensions) return false
        val candidates =
            epubNavigationDao.getMarkerlessNavigationCandidates(
                bookId = bookId,
                canonicalMarker = EpubReaderNavigationContent.MARKER,
                maxHtmlCharacters = MAX_PERSISTED_NAVIGATION_HTML_CHARACTERS,
                limit = MAX_LEGACY_NAVIGATION_CANDIDATES + 1,
            )
        if (candidates.isEmpty() || candidates.size > MAX_LEGACY_NAVIGATION_CANDIDATES) return false
        val validChapterIndexes =
            epubNavigationDao.getChapterCoordinates(bookId).mapTo(mutableSetOf()) { coordinate ->
                coordinate.chapterIndex
            }
        val repair =
            persistedNavigationRepairResolver.resolve(candidates, validChapterIndexes) ?: return false
        val candidate = repair.candidate
        val canonicalHtml = repair.canonicalHtml
        val plainText = persistedNavigationContentRewriter.extractPlainText(canonicalHtml)
        if (plainText.isBlank()) return false
        return epubNavigationDao.canonicalizeLegacyNavigationChapter(
            bookId = bookId,
            chapterIndex = candidate.chapterIndex,
            expectedHtmlContent = candidate.htmlContent,
            htmlContent = canonicalHtml,
            plainText = plainText,
            wordCount = countWords(plainText),
        )
    }

    private suspend fun repairPersistedEpubLinearity(
        bookId: String,
        parser: BookParser,
        importSource: PreparedImportSource,
    ): Boolean {
        val existing = bookDao.getChaptersWithContent(bookId).map { it.toDomain() }
        val probeId = BookId(UUID.randomUUID().toString())
        val probe = try {
            parser.parse(appContext, importSource.parseUri, probeId, importSource.sourceDisplayName)
                .withBoundedMetadata()
        } finally {
            deleteBookAssets(probeId.value)
        }
        val linearity = requireNotNull(resolveEpubLinearityRepair(existing, probe.chapters)) {
            "Could not safely match this EPUB's chapters; the existing book was kept."
        }
        val expectedHtml = existing.associate { it.index to it.htmlContent }
        val replacementHtml = requireNotNull(annotatePersistedEpubLinks(existing, linearity)) {
            "Could not safely update this EPUB's note links; the existing book was kept."
        }
            .filter { (index, html) -> html != expectedHtml[index] }
        val changed = existing.any { it.isLinear != linearity[it.index] } || replacementHtml.isNotEmpty()
        require(
            !changed ||
                epubNavigationDao.updateLinearityIfCoordinatesMatch(
                    bookId,
                    existing.map { EpubChapterCoordinate(it.index, it.plainText) },
                    linearity,
                    expectedHtml,
                    replacementHtml,
                ),
        ) {
            "The EPUB changed during repair; the existing book was kept."
        }
        epubRepairPreferences.edit { putBoolean(bookId, true) }
        return changed
    }

    private suspend fun refreshMissingEpubTableOfContents(
        existing: BookEntity,
        parser: BookParser,
        importSource: PreparedImportSource,
    ): BookImportResult? {
        val existingChapters =
            bookDao.getChaptersWithContent(existing.id).map { chapter -> chapter.toDomain() }
        val probeBookId = BookId(UUID.randomUUID().toString())
        val probeBook =
            try {
                parser.parse(
                    context = appContext,
                    uri = importSource.parseUri,
                    bookId = probeBookId,
                    sourceDisplayName = importSource.sourceDisplayName,
                )
            } finally {
                deleteBookAssets(probeBookId.value)
            }
        if (probeBook.tableOfContents.isEmpty()) return null
        if (!hasCompatibleEpubTocCoordinates(
                existingChapters = existingChapters,
                probedChapters = probeBook.chapters,
                probedTableOfContents = probeBook.tableOfContents,
            )
        ) {
            return null
        }

        val existingBookId = BookId(existing.id)
        val expectedCoordinates =
            existingChapters.map { chapter ->
                EpubChapterCoordinate(chapterIndex = chapter.index, plainText = chapter.plainText)
            }
        val entries =
            probeBook.tableOfContents.mapIndexed { index, entry ->
                entry.toEntity(existingBookId, index)
            }
        if (!epubNavigationDao.replaceTableOfContentsIfCoordinatesMatch(
                bookId = existing.id,
                expectedCoordinates = expectedCoordinates,
                entries = entries,
            )
        ) {
            return null
        }
        return existingBookImportResult(existing, includeChapterContent = false)
    }

    private suspend fun existingBookImportResult(
        existing: BookEntity,
        includeChapterContent: Boolean,
    ): BookImportResult =
        BookImportResult(
            book =
            existing.toDomain(
                chapters =
                if (includeChapterContent) {
                    bookDao.getChaptersWithContent(existing.id)
                } else {
                    bookDao.getChapters(existing.id)
                },
                tableOfContentsEntries = bookDao.getTableOfContentsEntries(existing.id),
            ),
            alreadyImported = true,
        )

    private fun findParserMatch(extensionCandidates: List<String>): Pair<BookParser, String>? =
        extensionCandidates.firstNotNullOfOrNull { extension ->
            parsers.firstOrNull { parser -> parser.supports(extension) }
                ?.let { parser -> parser to extension }
        }

    private suspend fun existingArticle(existing: BookEntity, load: suspend (BookId) -> Book): BookImportResult =
        existingBookImportResult(existing, includeChapterContent = false).copy(
            refreshArticle = {
                importMutex.withLock {
                    database.refreshArticle(appContext, existing) { prepareBook(load(BookId(existing.id))) }
                }
            },
        )

    override suspend fun importUrl(rawUrl: String): BookImportResult =
        importMutex.withLock {
            val normalizedUrl = WebArticleUrl.normalize(rawUrl)
            val sourceFingerprint = ImportFingerprint.webUrlFingerprint(normalizedUrl)
            bookDao.getBookByImportFingerprint(sourceFingerprint)?.let { existing ->
                return@withLock existingArticle(existing) { id ->
                    webArticleExtractor.extract(normalizedUrl, id, ArticleImages(appContext, id, normalizedUrl)::save)
                }
            }

            val bookId = ImportFingerprint.bookIdForFingerprint(sourceFingerprint)
            var completed = false
            try {
                val images = ArticleImages(appContext, bookId, normalizedUrl)
                val parsedBook = webArticleExtractor.extract(normalizedUrl, bookId, images::save)
                persistImportedBook(parsedBook, sourceFingerprint).also { completed = true }
            } finally {
                if (!completed) deleteBookAssets(bookId.value)
            }
        }

    override suspend fun importText(request: TextImportRequest): BookImportResult =
        importMutex.withLock {
            val parsedText = TextImportParser.parse(request)
            val sourceFingerprint = ImportFingerprint.textFingerprint(parsedText.plainText)
            bookDao.getBookByImportFingerprint(sourceFingerprint)?.let { existing ->
                return@withLock BookImportResult(
                    book =
                    existing.toDomain(
                        chapters = bookDao.getChapters(existing.id),
                        tableOfContentsEntries = bookDao.getTableOfContentsEntries(existing.id),
                    ),
                    alreadyImported = true,
                )
            }

            val bookId = ImportFingerprint.bookIdForFingerprint(sourceFingerprint)
            persistImportedBook(parsedText.toBook(bookId), sourceFingerprint)
        }

    private suspend fun prepareImportSource(
        uri: Uri,
        extension: String,
        sourceDisplayName: String?,
    ): PreparedImportSource {
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            stageImportSource(uri, extension, sourceDisplayName)?.let { return it }
        }

        return PreparedImportSource(
            parseUri = uri,
            sourceFingerprint = resolveSourceFingerprint(uri, extension),
            sourceDisplayName = sourceDisplayName,
            tempFile = null,
        )
    }

    private suspend fun stageImportSource(
        uri: Uri,
        extension: String,
        sourceDisplayName: String?,
    ): PreparedImportSource? {
        val importDir = File(appContext.cacheDir, IMPORT_CACHE_DIR_NAME)
        if (!importDir.exists() && !importDir.mkdirs()) {
            return null
        }

        var tempFile: File? = null
        val importContext = currentCoroutineContext()
        return runCatching {
            pruneStaleImportCache(importDir)

            val stagedFile =
                File.createTempFile(
                    IMPORT_CACHE_FILE_PREFIX,
                    ".${sanitizeImportExtension(extension)}",
                    importDir,
                )
            tempFile = stagedFile

            val sourceInput = appContext.contentResolver.openInputStream(uri)
            if (sourceInput == null) {
                stagedFile.delete()
                null
            } else {
                val sourceFingerprint =
                    sourceInput.use { input ->
                        stagedFile.outputStream().use { output ->
                            ImportFingerprint.sourceFingerprint(extension, input, output, checkActive = { importContext.ensureActive() })
                        }
                    }
                PreparedImportSource(
                    parseUri = Uri.fromFile(stagedFile),
                    sourceFingerprint = sourceFingerprint,
                    sourceDisplayName = sourceDisplayName,
                    tempFile = stagedFile,
                )
            }
        }.getOrElse {
            tempFile?.delete()
            if (it is ImportSourceTooLargeException || it is CancellationException) throw it
            null
        }
    }

    private suspend fun resolveSourceFingerprint(
        uri: Uri,
        extension: String,
    ): String? {
        val importContext = currentCoroutineContext()
        return runCatching {
            appContext.contentResolver.openInputStream(uri)?.use { input ->
                ImportFingerprint.sourceFingerprint(extension, input, checkActive = { importContext.ensureActive() })
            }
        }.getOrElse {
            if (it is ImportSourceTooLargeException || it is CancellationException) throw it
            null
        }
    }

    private fun resolveDisplayName(uri: Uri): String? =
        runCatching {
            appContext.contentResolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (cursor.moveToFirst() && nameIndex >= 0) {
                        cursor.getString(nameIndex)
                    } else {
                        null
                    }
                }
        }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }

    private suspend fun findExistingDuplicate(
        parsedBook: Book,
        sourceFingerprint: String?,
    ): Book? {
        // A text-only comparison cannot establish that illustrations or covers are identical.
        if (parsedBook.hasImportImages()) return null
        val candidates = bookDao.getBooksByTitleForImportDedupe(parsedBook.title)
        if (candidates.isEmpty()) return null

        var parsedFingerprint: String? = null
        candidates.forEach { candidate ->
            if (candidate.id == parsedBook.id.value) return@forEach
            if (candidate.authors != parsedBook.authors) return@forEach
            if (bookDao.hasCoverImage(candidate.id)) return@forEach

            val candidateChapters = bookDao.getChaptersWithContent(candidate.id)
            if (candidateChapters.size != parsedBook.chapters.size) return@forEach

            val candidateBook =
                candidate.toDomain(
                    chapters = candidateChapters,
                    tableOfContentsEntries = bookDao.getTableOfContentsEntries(candidate.id),
                )
            if (candidateBook.hasImportImages()) return@forEach
            val contentFingerprint =
                parsedFingerprint ?: ImportFingerprint.contentFingerprint(parsedBook).also {
                    parsedFingerprint = it
                }
            if (ImportFingerprint.contentFingerprint(candidateBook) == contentFingerprint) {
                sourceFingerprint?.let { fingerprint ->
                    runCatching {
                        bookDao.setImportFingerprintIfEmpty(candidate.id, fingerprint)
                    }.fold(onSuccess = {}, onFailure = {})
                }
                return candidateBook
            }
        }
        return null
    }

    private fun prepareBook(parsedBook: Book): Book {
        requireReadableImportContent(parsedBook)
        val resolvedLanguageTag = BookLanguageResolver.resolve(parsedBook)
        return parsedBook.copy(
            languageTag = resolvedLanguageTag,
            coverImage = CoverImageOptimizer.optimize(parsedBook.coverImage),
            chapters =
            parsedBook.chapters.map { chapter ->
                if (chapter.wordCount > 0 && !chapter.requiresTokenizedWordCount(resolvedLanguageTag)) {
                    chapter.copy(wordCountVersion = CHAPTER_WORD_COUNT_VERSION)
                } else if (chapter.plainText.length <= MAX_WORD_COUNT_CHARS) {
                    chapter.copy(
                        wordCount = countChapterWords(chapter, resolvedLanguageTag),
                        wordCountVersion = CHAPTER_WORD_COUNT_VERSION,
                    )
                } else {
                    // Defer heavy word counts for very large chapters.
                    chapter.copy(wordCount = 0, wordCountVersion = 0)
                }
            },
        ).withBoundedMetadata()
    }

    private suspend fun persistImportedBook(
        parsedBook: Book,
        sourceFingerprint: String?,
    ): BookImportResult {
        val book = prepareBook(parsedBook)
        findExistingDuplicate(
            parsedBook = book,
            sourceFingerprint = sourceFingerprint,
        )?.let { existing ->
            deleteBookAssets(book.id.value)
            return BookImportResult(
                book = existing,
                alreadyImported = true,
            )
        }

        bookDao.insertBook(
            book.toEntity(importFingerprint = sourceFingerprint),
            book.chapters.map { it.toEntity(book.id) },
            book.tableOfContents.mapIndexed { index, entry -> entry.toEntity(book.id, index) },
        )
        return BookImportResult(
            book = book,
            alreadyImported = false,
        )
    }

    private fun deleteBookAssets(bookId: String) {
        BookImportFormats.assetRootNames.forEach { rootName ->
            runCatching {
                File(appContext.filesDir, "$rootName/$bookId").deleteRecursively()
            }.fold(onSuccess = {}, onFailure = {})
        }
    }

    private fun resolveExtensionCandidates(uri: Uri, displayName: String?): List<String> {
        val extensionsFromDisplay = BookImportFormats.extensionsForDisplayName(displayName)
        if (findParserMatch(extensionsFromDisplay) != null) return extensionsFromDisplay

        // Check the MIME type
        val mime =
            appContext.contentResolver
                .getType(uri)
                ?.lowercase()
                .orEmpty()
        val extensionFromMime = BookImportFormats.extensionForMimeType(mime)

        // Try path segment as fallback
        val extensionsFromPath = BookImportFormats.extensionsForDisplayName(uri.lastPathSegment)

        return (extensionsFromDisplay + extensionFromMime + extensionsFromPath + DEFAULT_EXTENSION)
            .filterNotNull()
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun requireReadableImportContent(book: Book) {
        require(book.chapters.any { chapter -> hasReadableImportText(chapter.plainText) || chapter.imagePaths.isNotEmpty() }) {
            "No readable content found in this import"
        }
    }

    override suspend fun getBook(bookId: BookId): Book {
        val bookEntity = requireNotNull(bookDao.getBook(bookId.value)) { "Book not found" }
        val chapters = bookDao.getChapters(bookId.value)
        val tableOfContentsEntries = bookDao.getTableOfContentsEntries(bookId.value)
        return bookEntity.toDomain(chapters, tableOfContentsEntries)
    }

    override suspend fun getChapter(
        bookId: BookId,
        chapterIndex: Int,
    ): Chapter {
        val entity =
            requireNotNull(bookDao.getChapter(bookId.value, chapterIndex)) { "Chapter missing" }
        return entity.toDomain()
    }

    override suspend fun updateChapterWordCount(
        bookId: BookId,
        chapterIndex: Int,
        wordCount: Int,
    ) {
        if (wordCount < 0) return
        bookDao.updateChapterWordCount(bookId.value, chapterIndex, wordCount)
    }

    override suspend fun getBookLanguageTag(bookId: BookId): String? =
        bookDao.getBookLanguageTag(bookId.value)

    override fun observeBooks(): Flow<List<Book>> =
        combine(
            bookDao.getBooks(),
            bookDao.getChapterSummaries(),
            bookDao.getTableOfContentsEntries(),
        ) { entities, chapters, tableOfContentsEntries ->
            val chaptersByBookId = chapters.groupBy { it.bookId }
            val tableOfContentsByBookId = tableOfContentsEntries.groupBy { it.bookId }
            entities.map { bookEntity ->
                val chapters = chaptersByBookId[bookEntity.id].orEmpty()
                val tableOfContents = tableOfContentsByBookId[bookEntity.id].orEmpty()
                bookEntity.toDomain(chapters, tableOfContents)
            }
        }.flowOn(dispatcherProvider.default)

    private companion object {
        const val MAX_LEGACY_NAVIGATION_CANDIDATES = 16
        const val MAX_PERSISTED_NAVIGATION_HTML_CHARACTERS = 5 * 1024 * 1024
        private const val DEFAULT_EXTENSION = "epub"
        private const val IMPORT_CACHE_DIR_NAME = "book_imports"
        private const val IMPORT_CACHE_FILE_PREFIX = "kairo-import-"
        private const val IMPORT_CACHE_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val MAX_IMPORT_EXTENSION_LENGTH = 16
        private const val MAX_WORD_COUNT_CHARS = 120_000
        private const val EPUB_REPAIR_PREFERENCES = "epub_reading_order_repair"
    }

    private data class PreparedImportSource(
        val parseUri: Uri,
        val sourceFingerprint: String?,
        val sourceDisplayName: String?,
        val tempFile: File?,
    ) {
        fun deleteTempFile() {
            tempFile?.delete()
        }
    }

    private fun sanitizeImportExtension(extension: String): String =
        extension
            .lowercase()
            .filter { it.isLetterOrDigit() }
            .take(MAX_IMPORT_EXTENSION_LENGTH)
            .takeIf { it.isNotBlank() }
            ?: DEFAULT_EXTENSION

    private fun pruneStaleImportCache(directory: File) {
        val cutoff = System.currentTimeMillis() - IMPORT_CACHE_MAX_AGE_MS
        directory.listFiles()?.forEach { file ->
            if (
                file.isFile &&
                file.name.startsWith(IMPORT_CACHE_FILE_PREFIX) &&
                file.lastModified() < cutoff
            ) {
                file.delete()
            }
        }
    }
}

internal fun Book.hasImportImages(): Boolean =
    coverImage?.isNotEmpty() == true || chapters.any { it.imagePaths.isNotEmpty() }

internal fun resolveEpubLinearityRepair(
    existing: List<Chapter>,
    reparsed: List<Chapter>,
): Map<Int, Boolean>? {
    if (existing.isEmpty() || reparsed.none { it.isLinear }) return null
    val oldByContent = existing.groupBy { it.title to it.plainText }
    val newByContent = reparsed.groupBy { it.title to it.plainText }
    if (!oldByContent.keys.containsAll(newByContent.keys)) return null
    if (existing.map { it.index }.toSet().size != existing.size) return null
    val matched = mutableMapOf<Int, Boolean>()
    for ((key, newGroup) in newByContent) {
        val oldGroup = oldByContent.getValue(key)
        if (oldGroup.size == 1 && newGroup.size == 1) {
            matched[oldGroup.single().index] = newGroup.single().isLinear
            continue
        }
        val oldByHtml = oldGroup.groupBy { it.repairComparableHtml() }
        val newByHtml = newGroup.groupBy { it.repairComparableHtml() }
        if (oldByHtml.values.any { it.size != 1 } || newByHtml.values.any { it.size != 1 }) return null
        if (!oldByHtml.keys.containsAll(newByHtml.keys)) return null
        newByHtml.forEach { (html, chapters) ->
            matched[oldByHtml.getValue(html).single().index] = chapters.single().isLinear
        }
    }
    return existing.associate { it.index to (matched[it.index] ?: false) }
}

private fun Chapter.repairComparableHtml(): String =
    htmlContent
        .replace(Regex("kairo_epub_assets/[^/]+/"), "kairo_epub_assets/<book>/")
        .replace(Regex("\\s+data-kairo-(?:aux|offset)=['\"][^'\"]*['\"]"), "")
