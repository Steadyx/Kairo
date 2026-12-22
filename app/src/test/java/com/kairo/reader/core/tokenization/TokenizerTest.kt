package com.kairo.reader.core.tokenization

import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.ChapterLink
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.joinTokensForDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenizerTest {
    private val tokenizer = Tokenizer()

    private fun chapter(text: String, htmlContent: String = "") =
        Chapter(
            index = 0,
            title = null,
            htmlContent = htmlContent,
            plainText = text,
        )

    @Test
    fun poolingPreservesPunctuationDialogueAndNumericNormalization() {
        val text = "It was − 10 ° C at 9:30 p.m. “Wait… please.” Then 1, 2."
        val expected = tokenizer.tokenize(chapter(text))
        val repeated = tokenizer.tokenize(chapter(List(2_000) { text }.joinToString("\n\n")))
        assertEquals(expected, repeated.take(expected.size))
        assertEquals(expected, repeated.takeLast(expected.size))
        assertEquals(2_000 * (expected.size + 1) - 1, repeated.size)
    }

    @Test
    fun largeHtmlChapterKeepsStructuralPausesInDocumentOrder() {
        val text = "Paragraph\n\n".repeat(5_000) + "Title\n\nQuote\n\nCode\n\nOne\n\nTwo\n\nEnd"
        val html = "<p>Paragraph</p>".repeat(5_000) +
            "<script>'<h1>'</script><style>/* <li> */</style>" +
            "<H2 id='title'>Title</H2><blockquote>Quote</blockquote><pre>Code</pre>" +
            "<li>One</li><li>Two</li><div>End</div>"
        val pauses = tokenizer.tokenize(chapter(text, html))
            .filter { it.type == TokenType.PARAGRAPH_BREAK }
            .map { it.pauseAfterMs }

        assertEquals(5_005, pauses.size)
        assertEquals(listOf(0L, 140L, 310L, 250L, 160L, 0L, 120L), pauses.takeLast(7))
    }

    @Test
    fun repeatedTokensShareStorageWithoutLosingDialogueOrPositions() {
        val tokens = tokenizer.tokenize(chapter("İstanbul İstanbul “İstanbul”\n\n".repeat(5_000)))
        assertEquals(29_999, tokens.size)
        assertTrue(tokens[0] === tokens[1])
        assertTrue(tokens[0] === tokens[6])
        assertFalse(tokens[0].isDialogue)
        assertTrue(tokens[3].isDialogue)
        assertEquals(TokenType.PARAGRAPH_BREAK, tokens[5].type)
    }

    @Test
    fun preservesSourcePositionsAndDisplaySpacingInsideCompactExpressions() {
        val text = "Café at 9:30 p.m. with Zoë."
        val tokens = tokenizer.tokenize(chapter(text))
        assertEquals(listOf("Café", "at", "9", ":", "30", "p", ".", "m", ".", "with", "Zoë", "."), tokens.map { it.text })
        assertEquals(text, joinTokensForDisplay(tokens))
    }

    @Test
    fun innerQuotesAndPossessivesKeepTheOuterSpeaker() {
        val tokens = tokenizer.tokenize(chapter("“He called it ‘ours’ in the boys’ room,” she said."))
        val words = tokens.filter { it.type == TokenType.WORD }
        assertTrue(words.takeWhile { it.text != "she" }.all { it.isDialogue })
        assertFalse(words.last().isDialogue)
    }

    @Test
    fun normalizesTemperatureSpacingAndMojibake() {
        val tokens = tokenizer.tokenize(chapter("It was 20 ° C outside. Then 68 Â°F."))
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }

        assertTrue(words.contains("20°C"))
        assertTrue(words.contains("68°F"))
    }

    @Test
    fun keepsPercentagesAsSingleWordToken() {
        val tokens = tokenizer.tokenize(chapter("Battery at 50 % now."))
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }

        assertTrue(words.contains("50%"))
        // Ensure percent sign isn't dropped.
        assertEquals("50%", words.first { it.contains("%") })
    }

    @Test
    fun keepsCurrencyAmountsAsSingleWordToken() {
        val tokens = tokenizer.tokenize(chapter("It costs \$ 20 or €1,000 or £5.99."))
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }
        val currencyPunctuation =
            tokens
                .filter { it.type == TokenType.PUNCTUATION }
                .map { it.text }
                .filter { it == "\$" || it == "€" || it == "£" }

        assertTrue(words.contains("\$20"))
        assertTrue(words.contains("€1,000"))
        assertTrue(words.contains("£5.99"))
        assertTrue(currencyPunctuation.isEmpty())
    }

    @Test
    fun keepsNegativeTemperaturesAsSingleWordToken() {
        val tokens = tokenizer.tokenize(
            chapter("A sentence like this -35c and –35c and ‑35c and -10°C.")
        )
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }

        assertTrue(words.contains("-35c"))
        assertTrue(words.contains("–35c") || words.contains("-35c"))
        assertTrue(words.contains("‑35c") || words.contains("-35c"))
        assertTrue(words.contains("-10°C"))
    }

    @Test
    fun detectsFormFeedAsPageBreakAfterSentenceBoundary() {
        val tokens = tokenizer.tokenize(chapter("Hello.\u000CWorld"))
        assertTrue(tokens.any { it.type == TokenType.PAGE_BREAK })
    }

    @Test
    fun ignoresInlineFormFeedInsideSentence() {
        val tokens = tokenizer.tokenize(chapter("Hello\u000CWorld kept reading."))
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }

        assertFalse(tokens.any { it.type == TokenType.PAGE_BREAK })
        assertEquals(listOf("Hello", "World", "kept", "reading"), words)
    }

    @Test
    fun detectsSceneBreakMarkersAsPageBreak() {
        val tokens = tokenizer.tokenize(chapter("Hello\n\n***\n\nWorld"))
        assertTrue(tokens.any { it.type == TokenType.PAGE_BREAK })
    }

    @Test
    fun normalizesAsciiEllipsisToSingleToken() {
        val tokens = tokenizer.tokenize(chapter("Wait... now."))
        val ellipsisCount = tokens.count { it.type == TokenType.PUNCTUATION && it.text == "\u2026" }
        assertEquals(1, ellipsisCount)
    }

    @Test
    fun normalizesDoubleHyphenToEmDash() {
        val tokens = tokenizer.tokenize(chapter("Hello--world"))
        val emDashCount = tokens.count { it.type == TokenType.PUNCTUATION && it.text == "\u2014" }
        assertEquals(1, emDashCount)
    }

    @Test
    fun keepsStandaloneSingleLetterIWhenStrippingPageNumbers() {
        val tokens =
            tokenizer.tokenize(
                chapter(
                    text = "Indiana and\nI\nwalked home.",
                    htmlContent = "<a href=\"kairo://chapter/1\">toc</a>",
                ),
            )
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }

        assertTrue(words.contains("I"))
        assertEquals(listOf("Indiana", "and", "I", "walked", "home"), words)
    }

    @Test
    fun doesNotStripStandaloneNumbersJustBecauseInternalLinksExist() {
        val tokens =
            tokenizer.tokenize(
                chapter(
                    text = "Preface\n12\ncontinues here.",
                    htmlContent = "<a href=\"kairo://chapter/1\">toc</a>",
                ),
            )
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }

        assertTrue(words.contains("12"))
    }

    @Test
    fun stripsStandalonePageNumbersWhenMarkupExplicitlyMarksPageNumbers() {
        val tokens =
            tokenizer.tokenize(
                chapter(
                    text = "12\ncontinues here.",
                    htmlContent = "<span epub:type=\"pagebreak\" class=\"pagenum\">12</span><p>continues here.</p>",
                ),
            )
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }

        assertEquals(listOf("continues", "here"), words)
    }

    @Test
    fun appliesLinksByCharacterPositionsAcrossPunctuationSpacing() {
        val tokens =
            tokenizer.tokenize(
                Chapter(
                    index = 0,
                    title = null,
                    htmlContent = "",
                    plainText = "Hello, world again",
                    links =
                    listOf(
                        ChapterLink(
                            startChar = 7,
                            endChar = 12,
                            targetChapterIndex = 2,
                        ),
                    ),
                ),
            )
        val words = tokens.filter { it.type == TokenType.WORD }

        assertEquals("world", words[1].text)
        assertEquals(2, words[1].linkChapterIndex)
        assertTrue(words.filterIndexed { index, _ -> index != 1 }.none { it.linkChapterIndex == 2 })
    }

    @Test
    fun removesSoftHyphensAndWordJoiners() {
        val tokens = tokenizer.tokenize(chapter("sport\u00ADing\u2060 is fun\uFEFF."))
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }

        assertTrue(words.contains("sporting"))
        assertTrue(words.contains("is"))
        assertTrue(words.contains("fun"))
    }

    @Test
    fun normalizesNonBreakingHyphenToAsciiHyphen() {
        val tokens = tokenizer.tokenize(chapter("military\u2011grade response"))
        val words = tokens.filter { it.type == TokenType.WORD }.map { it.text }

        assertTrue(words.contains("military-grade"))
    }

    @Test
    fun normalizesStraightDoubleQuotesToCurlyByDialogueState() {
        val tokens = tokenizer.tokenize(chapter("guy.\"Hello there\""))
        val punctuation = tokens.filter { it.type == TokenType.PUNCTUATION }.map { it.text }

        assertEquals(listOf(".", "\u201C", "\u201D"), punctuation)
    }

    @Test
    fun openingCurlyQuoteAfterSentencePunctuationKeepsWordAttachmentInReaderDisplay() {
        val tokens = tokenizer.tokenize(chapter("guy.\"Hello there\""))

        assertEquals("guy. \u201CHello there\u201D", joinTokensForDisplay(tokens))
    }
}
