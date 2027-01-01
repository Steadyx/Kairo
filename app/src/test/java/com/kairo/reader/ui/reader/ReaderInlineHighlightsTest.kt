package com.kairo.reader.ui.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.style.BaselineShift
import com.kairo.reader.core.model.SourceReference
import com.kairo.reader.core.model.TimedReadingMode
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderInlineHighlightsTest {
    @Test
    fun referencesAreSuperscriptedOutsideTokenHitAreasAndHighlights() {
        val tokens = listOf(
            Token("Here", TokenType.WORD),
            Token(".", TokenType.PUNCTUATION, references = listOf(SourceReference("2", "A"), SourceReference("3", "B"))),
            Token("Next", TokenType.WORD),
        )
        val content = buildReaderParagraphVisualContent(
            state = ParagraphTextState(Paragraph(tokens, 7), 9, 18f, 1f, TimedReadingMode.RSVP, selectionRange = 7..8),
            localFocusIndex = 2,
            spanStyles = ReaderSpanStyles(Color.Black, SpanStyle(color = Color.Blue), SpanStyle(color = Color.Red)),
            paragraphIndent = ParagraphStyle(),
            spanContrast = null,
        )
        val text = content.text
        assertEquals("Here.[2][3] Next", text.text)
        assertEquals(12, content.focusOffset)
        assertEquals(5, content.highlights.single().endExclusive)
        assertTrue(text.getStringAnnotations("tokenIndex", 6, 6).isEmpty())
        assertEquals("9", text.getStringAnnotations("tokenIndex", 12, 12).single().item)
        assertEquals("A", text.getStringAnnotations(REFERENCE_TAG, 6, 6).single().item)
        assertEquals("B", text.getStringAnnotations(REFERENCE_TAG, 9, 9).single().item)
        assertEquals(2, text.spanStyles.count { it.item.baselineShift == BaselineShift.Superscript })
    }

    @Test
    fun adjacentTokenRangesMergeIntoOneContinuousHighlight() {
        val highlights = mutableListOf<ReaderInlineHighlightRange>()

        highlights.addOrExtendInlineHighlight("saved:note", start = 0, endExclusive = 4, color = Color.Yellow)
        highlights.addOrExtendInlineHighlight("saved:note", start = 4, endExclusive = 8, color = Color.Yellow)

        assertEquals(
            listOf(ReaderInlineHighlightRange("saved:note", 0, 8, Color.Yellow)),
            highlights,
        )
    }

    @Test
    fun separateAnnotationsRemainSeparateHighlights() {
        val highlights = mutableListOf<ReaderInlineHighlightRange>()

        highlights.addOrExtendInlineHighlight("saved:first", start = 0, endExclusive = 4, color = Color.Yellow)
        highlights.addOrExtendInlineHighlight("saved:second", start = 4, endExclusive = 8, color = Color.Yellow)

        assertEquals(2, highlights.size)
    }
}
