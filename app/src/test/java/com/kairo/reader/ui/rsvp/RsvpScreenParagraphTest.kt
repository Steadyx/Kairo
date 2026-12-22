package com.kairo.reader.ui.rsvp

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RsvpScreenParagraphTest {
    @Test
    fun previewInANovelLengthParagraphReadsOnlyNearbyText() {
        val tokens = object : AbstractList<Token>() {
            override val size = 200_000
            override fun get(index: Int): Token {
                check(index in 99_900..100_100)
                return Token("word$index", TokenType.WORD)
            }
        }
        val paragraph = requireNotNull(resolveRsvpParagraph(tokens, 100_000))
        val preview = buildRsvpParagraphAnnotatedText(paragraph, 100_000, SpanStyle(), highlightWindowFraction = 0.5f)
        assertTrue(preview.text.startsWith("... "))
        assertTrue(preview.text.endsWith(" ..."))
        assertTrue(preview.text.contains("word100000"))
    }

    @Test
    fun compactPreviewWindowKeepsHighlightedWordVisible() {
        val tokens =
            (0 until 40).map { index ->
                Token(
                    text = "word$index",
                    type = TokenType.WORD,
                )
            }
        val highlightIndex = 30
        val annotatedText =
            buildRsvpParagraphAnnotatedText(
                paragraph = RsvpParagraph(tokens = tokens, startIndex = 0),
                highlightIndex = highlightIndex,
                highlightStyle =
                SpanStyle(
                    color = Color.Red,
                    fontWeight = FontWeight.Bold,
                    background = Color.Yellow,
                ),
                maxWords = 8,
                highlightWindowFraction = 0.35f,
            )
        val highlightedWord = "word$highlightIndex"
        val highlightStart = annotatedText.text.indexOf(highlightedWord)

        assertTrue(highlightStart >= 0)
        assertTrue(highlightStart < annotatedText.text.length / 2)
        val highlightStyle =
            annotatedText.spanStyles.first { range ->
                range.start == highlightStart &&
                    range.end == highlightStart + highlightedWord.length
            }.item
        assertEquals(Color.Red, highlightStyle.color)
        assertEquals(FontWeight.Bold, highlightStyle.fontWeight)
        assertEquals(Color.Yellow, highlightStyle.background)
    }
}
