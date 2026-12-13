package com.kairo.reader.data.books

import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.countWords
import com.kairo.reader.data.books.epub.EpubChapterOrdering
import com.kairo.reader.data.books.epub.EpubTextDecoder
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive

internal data class FallbackChapterBuildResult(
    val chapters: List<ParsedChapter>,
    val navigationFilteredCount: Int,
    val navigationFilterSuppressed: Boolean,
)

internal class EpubChapterBuilder(
    private val contentRewriter: EpubContentRewriter,
    private val navigationClassifier: EpubNavigationClassifier,
    private val dispatcher: CoroutineDispatcher,
) {
    private companion object {
        const val MAX_EXACT_WORD_COUNT_CHARS = 120_000
        const val CHAPTER_BATCH_SIZE = 3
        const val MAX_PARALLEL_CHAPTER_SIZE = 128 * 1024
        const val PAGE_BREAK_MARKER = "\u000C"
    }

    suspend fun <T, R> mapChapters(
        chapters: List<T>,
        sizeOf: (T) -> Int,
        transform: (T) -> R,
    ): List<R> = coroutineScope {
        chapters.chunked(CHAPTER_BATCH_SIZE).flatMap { batch ->
            // Keep large markup trees out of memory alongside other chapters.
            if (batch.size == 1 || batch.any { sizeOf(it) > MAX_PARALLEL_CHAPTER_SIZE }) {
                batch.map {
                    ensureActive()
                    transform(it)
                }
            } else {
                batch.map { async(dispatcher) { transform(it) } }.awaitAll()
            }
        }
    }

    suspend fun buildWithResult(
        zipTextEntries: Map<String, ByteArray>,
        imageRelativePathByEpubPathLower: Map<String, String>,
        preferredChapterPathsLower: List<String>,
        decodedTextEntries: Map<String, String> = emptyMap(),
        chapterImageSrcsByPathLower: Map<String, List<String>> = emptyMap(),
        preservedNavigationPathsLower: Set<String> = emptySet(),
        htmlOverridesByPathLower: Map<String, String> = emptyMap(),
        includeZipFallback: Boolean = true,
        auxiliaryPathsLower: Set<String> = emptySet(),
    ): FallbackChapterBuildResult {
        require(preferredChapterPathsLower.all { path -> zipTextEntries.containsKey(path.lowercase(Locale.ROOT)) }) {
            "EPUB contains a required chapter that could not be read or exceeds import limits"
        }
        val normalizedHtmlOverrides =
            htmlOverridesByPathLower.mapKeys { (path, _) -> path.lowercase(Locale.ROOT) }
        val preferredCandidates =
            preferredChapterPathsLower
                .asSequence()
                .map { it.lowercase(Locale.ROOT) }
                .filter(EpubChapterOrdering::isChapterCandidateEntry)
                .toSet()
        val candidates = preferredCandidates.toMutableList()
        if (includeZipFallback) {
            candidates += zipTextEntries.keys
                .asSequence()
                .filter(EpubChapterOrdering::isChapterCandidateEntry)
                .filterNot { it in preferredCandidates }
                .sortedWith(EpubChapterOrdering::comparePathsNaturally)
        }
        if (candidates.isEmpty()) {
            return FallbackChapterBuildResult(
                chapters = emptyList(),
                navigationFilteredCount = 0,
                navigationFilterSuppressed = false,
            )
        }

        val parsed =
            mapChapters(candidates, { normalizedHtmlOverrides[it]?.length ?: zipTextEntries.getValue(it).size }) { pathLower ->
                val chapterContent = zipTextEntries.getValue(pathLower)
                val htmlOverride = normalizedHtmlOverrides[pathLower]
                val originalHtml =
                    htmlOverride
                        ?: decodedTextEntries[pathLower]
                        ?: EpubTextDecoder.decodeTextEntry(chapterContent)
                val originalDocument = contentRewriter.parseMarkupDocument(originalHtml)
                val chapterDir = pathLower.substringBeforeLast('/', "")
                val imagePaths = contentRewriter.buildChapterImagePaths(
                    html = originalHtml,
                    baseDir = chapterDir,
                    imageRelativePathByEpubPathLower = imageRelativePathByEpubPathLower,
                    chapterSrcs =
                    if (htmlOverride == null) {
                        chapterImageSrcsByPathLower[pathLower]
                    } else {
                        emptyList()
                    },
                )
                val resolvedHtml = contentRewriter.rewriteHtmlImageSrcs(
                    html = originalHtml,
                    baseDir = chapterDir,
                    imageRelativePathByEpubPathLower = imageRelativePathByEpubPathLower,
                )
                val rawTitle = contentRewriter.extractChapterTitle(originalDocument)
                val fileTitle =
                    pathLower
                        .substringAfterLast('/', pathLower)
                        .substringBeforeLast('.')
                val title = contentRewriter.sanitizeChapterTitle(rawTitle ?: fileTitle)
                val cleanedHtml = contentRewriter.stripNoiseTitleBlocks(resolvedHtml)
                val plainTextContent =
                    if (cleanedHtml == resolvedHtml) {
                        contentRewriter.extractPlainTextWithAnchors(originalDocument)
                    } else {
                        contentRewriter.extractPlainTextWithAnchors(cleanedHtml)
                    }
                val plainText = plainTextContent.text
                val wordCount =
                    if (plainText.length <= MAX_EXACT_WORD_COUNT_CHARS) {
                        countWords(plainText)
                    } else {
                        0
                    }

                if (plainText.isBlank() &&
                    !plainText.contains(PAGE_BREAK_MARKER) &&
                    imagePaths.isEmpty()
                ) {
                    return@mapChapters null
                }

                ParsedChapter(
                    pathLower = pathLower,
                    baseDir = chapterDir,
                    chapter = Chapter(
                        index = 0,
                        title = title,
                        htmlContent = cleanedHtml,
                        plainText = plainText,
                        imagePaths = imagePaths,
                        wordCount = wordCount,
                        isLinear = pathLower !in auxiliaryPathsLower,
                    ),
                    anchorOffsets = plainTextContent.anchorOffsets,
                )
            }.filterNotNull()

        val navigationFilterResult =
            navigationClassifier.filter(
                parsed = parsed,
                preservedPathsLower =
                preservedNavigationPathsLower
                    .asSequence()
                    .map { it.lowercase(Locale.ROOT) }
                    .toSet(),
            )
        val reIndexedChapters = navigationFilterResult.chapters.mapIndexed { index, entry ->
            entry.copy(chapter = entry.chapter.copy(index = index))
        }
        return FallbackChapterBuildResult(
            chapters = reIndexedChapters,
            navigationFilteredCount = navigationFilterResult.filteredCount,
            navigationFilterSuppressed = navigationFilterResult.suppressed,
        )
    }
}
