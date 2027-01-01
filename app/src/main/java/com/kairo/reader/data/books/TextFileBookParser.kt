package com.kairo.reader.data.books

import android.content.Context
import com.kairo.reader.core.dispatchers.DispatcherProvider
import com.kairo.reader.core.model.Book
import java.util.Locale
import org.jsoup.Jsoup

internal class TextFileBookParser(dispatcherProvider: DispatcherProvider) :
    BinaryBookParser(
        dispatcherProvider = dispatcherProvider,
        supportedExtensions = BookImportFormats.textFileExtensions,
        maxFileSizeBytes = MAX_FILE_SIZE_BYTES,
    ) {
    override fun parseSource(
        context: Context,
        request: BinaryBookParseRequest,
    ): Book = TextFileParserEngine.parse(request, ArticleImages(context, request.bookId)::save)

    private companion object {
        private const val MAX_FILE_SIZE_BYTES = 16L * 1024L * 1024L
    }
}

internal object TextFileParserEngine {
    fun parse(request: BinaryBookParseRequest, saveImage: (String) -> String? = { null }): Book =
        when (request.sourceExtension.lowercase(Locale.ROOT)) {
            "html", "htm" -> parseHtml(request, saveImage)
            "txt" -> parseLooseText(request, request.sourceDisplayName.toFilenameTitle())
            "md", "markdown" -> parseLooseText(request)
            else -> throw IllegalArgumentException("Unsupported text file format")
        }

    private fun parseLooseText(request: BinaryBookParseRequest, fileTitle: String? = null): Book {
        val content = BookTextDecoder.decode(request.bytes, detectMarkupCharset = false)
        val parsed = TextImportParser.parse(TextImportRequest(content, fileTitle), useHeadingAsTitle = fileTitle == null)
        return parsed.toBook(request.bookId).withFallbackTitle(request.sourceDisplayName)
    }

    private fun parseHtml(request: BinaryBookParseRequest, saveImage: (String) -> String?): Book {
        val source = BookTextDecoder.decode(request.bytes)
        val dirty = Jsoup.parse(source)
        val title =
            dirty.title().normalizeWhitespace().takeIf(String::isNotBlank)
                ?: dirty.selectFirst("h1")?.text()?.normalizeWhitespace()?.takeIf(String::isNotBlank)
                ?: request.sourceDisplayName.toFilenameTitle()
        val author =
            dirty.selectFirst("meta[name=author]")
                ?.attr("content")
                ?.normalizeWhitespace()
                ?.takeIf(String::isNotBlank)
        val languageTag =
            dirty.selectFirst("html")
                ?.attr("lang")
                ?.trim()
                ?.takeIf(String::isNotBlank)

        dirty.body().prepareArticleMarkup()
        return dirty.body().articleBlocks(includeLooseText = true)
            .articleBook(request.bookId, title, listOfNotNull(author), languageTag, saveImage)
    }

    private fun Book.withFallbackTitle(sourceDisplayName: String): Book =
        if (title == DEFAULT_IMPORTED_TEXT_TITLE) {
            copy(title = sourceDisplayName.toFilenameTitle())
        } else {
            this
        }

    private fun String.toFilenameTitle(): String =
        substringBeforeLast('.', this)
            .replace('_', ' ')
            .replace('-', ' ')
            .normalizeWhitespace()
            .takeIf { name -> name.any { !it.isWhitespace() && !Character.isIdentifierIgnorable(it) } }
            ?: DEFAULT_IMPORTED_TEXT_TITLE

    private fun String.normalizeWhitespace(): String =
        replace(Regex("\\s+"), " ").trim()

    private const val DEFAULT_IMPORTED_TEXT_TITLE = "Imported text"
}
