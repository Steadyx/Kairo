package com.kairo.reader.data.token

import androidx.compose.ui.graphics.Color
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.rsvp.ComprehensionRsvpEngine
import com.kairo.reader.core.tokenization.TokenizerRegistry
import com.kairo.reader.data.books.EpubContentRewriter
import com.kairo.reader.data.rsvp.RsvpFrameIndexMap
import com.kairo.reader.ui.rsvp.buildRsvpReadingContext
import com.kairo.reader.ui.rsvp.linkedAsideContext
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkedAsidesTest {
    private val tokenizer = TokenizerRegistry.resolve("en")
    private val source = chapter(
        2,
        """<p>1</p><p>Coast.<sup><a id="notefn3" href="kairo://chapter/8#fn3">1</a></sup> Then
            |harbour<sup><a id="notefn4a" href="kairo://chapter/8#fn4a">2</a></sup> again.</p>
        """.trimMargin(),
    )
    private val notes = chapter(
        8,
        """<p>Notes</p><p>1</p>
            |<p><sup><a id="fn3" href="kairo://chapter/2#notefn3">1</a></sup>A <i>small</i> beacon.</p>
            |<p><sup><a id="fn4a" href="kairo://chapter/2#notefn4a">2</a></sup>Low tide.</p>
        """.trimMargin(),
    )

    @Test
    fun resolvesRepeatedNumbersAndAttachedMarkersWithoutMovingSavedPositions() = runTest {
        val reads = mutableListOf<Int>()
        val words = tokenizer.tokenizeWithLinkedAsides(source) {
            reads.add(it)
            notes
        }
        assertEquals(listOf(8), reads)
        assertEquals(tokenizer.tokenize(source), words.map { it.copy(linkedAside = null) })
        assertEquals(listOf("1", "harbour2"), words.filter { it.linkedAside != null }.map(Token::text))
        assertEquals(listOf("A small beacon.", "Low tide."), words.mapNotNull { it.linkedAside?.text })
    }

    @Test
    fun brokenOrUnrelatedSuperscriptsDoNotChangeTheText() = runTest {
        val original = tokenizer.tokenize(source)
        assertEquals(original, tokenizer.tokenizeWithLinkedAsides(source) { throw IllegalArgumentException("missing") })
        assertEquals(original, tokenizer.tokenizeWithLinkedAsides(source.copy(index = 7)) { notes })
        val math = chapter(2, """<p>x<sup>2</sup> and <sup><a id="x" href="kairo://chapter/8#fig1">1</a></sup></p>""")
        assertEquals(tokenizer.tokenize(math), tokenizer.tokenizeWithLinkedAsides(math) { error("not a note") })
    }

    @Test
    fun playbackReadsNotesInOrderAndResumesAtTheRightWordWithLocalContext() = runTest {
        val tokens = tokenizer.tokenizeWithLinkedAsides(source) { notes }
        val config = RsvpConfig(enablePhraseChunking = false)
        val frames = ComprehensionRsvpEngine().generateFrames(tokens, 0, config)
        val words = frames.flatMap { it.tokens }.filter { it.type == TokenType.WORD }
        assertEquals("1 Coast A small beacon Then harbour Low tide again", words.joinToString(" ") { it.text })
        assertEquals("A small beacon Low tide", words.filter { it.asideId != 0 }.joinToString(" ") { it.text })
        val map = RsvpFrameIndexMap.from(frames)
        frames.forEachIndexed { index, frame ->
            if (frame.tokens.none { it.type == TokenType.WORD && it.asideId != 0 }) return@forEachIndexed
            assertEquals(index, map.alignFrameIndex(frame.originalTokenIndex, frame.resumeCursor, frames.size))
            val (note, local) = requireNotNull(frame.linkedAsideContext(tokens))
            assertEquals(frame.tokens.first { it.type == TokenType.WORD }.text, note[local.originalTokenIndex].text)
        }
        val tide = frames.first { frame -> frame.tokens.any { it.text == "tide" } }
        val context = requireNotNull(buildRsvpReadingContext(tokens, tide, Color.Black))
        assertEquals("Low", context.precedingCues.first().text)
    }

    private fun chapter(index: Int, html: String) = Chapter(index, null, html, EpubContentRewriter().extractPlainText(html))
}
