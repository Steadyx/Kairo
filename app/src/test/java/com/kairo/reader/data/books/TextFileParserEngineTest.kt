package com.kairo.reader.data.books

import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.tokenization.ARTICLE_PREFIX
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextFileParserEngineTest {
    @Test
    fun textFileUsesFilenameAndKeepsHeadingsInTheChapter() {
        val source = "Chapter One\n\nBody text.\n\n# Appendix\n\nMore text."
        val book = parse("TXT", "My_Novel-2.TXT", source)

        assertEquals("My Novel 2", book.title)
        assertEquals("Chapter One\n\nBody text.\n\nAppendix\n\nMore text.", book.chapters.single().plainText)
    }

    @Test
    fun textFileTitleStaysVisibleWithAnInvisibleOpeningOrFilename() {
        val source = "\u200B\n\nReadable words."
        assertEquals("Novel", parse("txt", "Novel.txt", source).title)
        assertEquals("Imported text", parse("txt", "\u200B.txt", source).title)
    }

    @Test
    fun looseTextDoesNotTreatCharsetExamplesAsDeclarations() {
        val text = "Use charset=windows-1252 or <meta charset='windows-1252'> as an example. Café résumé naïve."
        listOf("txt", "md", "markdown").forEach { extension ->
            val book = parse(extension, "example.$extension", text)
            assertEquals(text, book.chapters.single().plainText)
        }
    }

    @Test
    fun markdownImportUsesHeadingAndPreservesParagraphs() {
        val book = parse(
            extension = "md",
            displayName = "fallback.md",
            source = "# A Better Title\n\nFirst paragraph.\n\nSecond paragraph.",
        )

        assertEquals("A Better Title", book.title)
        assertEquals("First paragraph.\n\nSecond paragraph.", book.chapters.single().plainText)
        assertTrue(book.chapters.single().htmlContent.contains("<p>First paragraph.</p>"))
    }

    @Test
    fun htmlImportRemovesExecutableContentAndKeepsBlockOrder() {
        val book = parse(
            extension = "html",
            displayName = "article.html",
            source =
            """
            <html lang="en"><head><title>Safe Reading</title><meta name="author" content="Ada"></head>
            <body><script>alert('no')</script><h1>Opening</h1><p>First paragraph.</p>
            <p>Second <strong>paragraph</strong>.</p><iframe src="https://example.com"></iframe></body></html>
            """.trimIndent(),
        )

        assertEquals("Safe Reading", book.title)
        assertEquals(listOf("Ada"), book.authors)
        assertEquals("en", book.languageTag)
        val plainText = book.chapters.single().plainText
        assertTrue(plainText.contains("First paragraph."))
        assertTrue(plainText.contains("Second paragraph."))
        assertTrue(plainText.indexOf("First paragraph.") < plainText.indexOf("Second paragraph."))
        assertFalse(book.chapters.single().htmlContent.contains("script", ignoreCase = true))
        assertFalse(book.chapters.single().htmlContent.contains("iframe", ignoreCase = true))
    }

    @Test
    fun htmlImportPreservesParagraphsWithoutAddingTextToHtml() {
        val chapter = parse(
            extension = "html",
            displayName = "paragraphs.html",
            source = "<p>First paragraph.</p><p>Second paragraph.</p>",
        ).chapters.single()

        assertEquals("First paragraph.\n\nSecond paragraph.", chapter.plainText)
        assertEquals(ARTICLE_PREFIX + "<p>First paragraph.</p><p>Second paragraph.</p>", chapter.htmlContent)
    }

    @Test
    fun htmlImportLineBreakDoesNotBecomeAWord() {
        val chapter = parse(
            extension = "html",
            displayName = "lines.html",
            source = "<p>First<br>Second</p>",
        ).chapters.single()

        assertFalse(chapter.plainText.contains("\\n"))
        assertTrue(chapter.plainText.contains("First\n"))
        assertFalse(chapter.htmlContent.contains("\\n"))
        val document = Jsoup.parse(chapter.htmlContent)
        assertEquals("First Second", document.text())
        assertEquals(1, document.select("br").size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun htmlImportRejectsDocumentsWithoutReadableText() {
        parse(
            extension = "html",
            displayName = "empty.html",
            source = "<html><body><script>onlyCode()</script></body></html>",
        )
    }

    private fun parse(
        extension: String,
        displayName: String,
        source: String,
    ) =
        TextFileParserEngine.parse(
            BinaryBookParseRequest(
                bookId = BookId("text-test"),
                bytes = source.toByteArray(),
                sourceDisplayName = displayName,
                sourceExtension = extension,
            ),
        )
}
