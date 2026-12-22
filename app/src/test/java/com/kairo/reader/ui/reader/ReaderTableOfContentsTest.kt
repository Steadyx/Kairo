package com.kairo.reader.ui.reader

import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.TableOfContentsEntry
import com.kairo.reader.core.model.TableOfContentsTarget
import com.kairo.reader.core.tokenization.Tokenizer
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderTableOfContentsTest {
    @Test
    fun chapterAnchorsHandleRepeatedTextUnsortedDuplicatesAndOutOfBoundsOffsets() {
        val text = "co\u00ADoperate alpha\n\ncooperate beta"
        val chapter = Chapter(2, null, "", text)
        val tokens = Tokenizer().tokenize(chapter)
        val beta = text.indexOf("beta")
        val entries = listOf(beta, -1, 0, beta, 3, Int.MAX_VALUE).map {
            TableOfContentsEntry("entry", 0, TableOfContentsTarget(2, it))
        } + TableOfContentsEntry("other", 0, TableOfContentsTarget(1, 7))
        val data = requireNotNull(ReaderChapterProcessor().process(chapter, tokens, 100, entries))
        assertEquals(mapOf(-1 to 0, 0 to 0, 3 to 0, beta to 4, Int.MAX_VALUE to 4), data.contentsPositions)
        assertEquals(1, data.tokenIndexAt(text.indexOf("alpha")))
    }

    @Test
    fun activeEntryTracksFragmentsWithinTheSameSpineDocument() {
        val plainText = "The Arrival\n\nFirst chapter.\n\nThe Crossing\n\nSecond chapter."
        val chapter =
            Chapter(
                index = 0,
                title = "Story",
                htmlContent = "<h1>The Arrival</h1><p>First chapter.</p><h1>The Crossing</h1><p>Second chapter.</p>",
                plainText = plainText,
            )
        val tokens = Tokenizer().tokenize(chapter)
        val entries =
            listOf(
                TableOfContentsEntry(
                    label = "The Arrival",
                    depth = 0,
                    target = TableOfContentsTarget(chapterIndex = 0, characterOffset = 0),
                ),
                TableOfContentsEntry(
                    label = "The Crossing",
                    depth = 0,
                    target =
                    TableOfContentsTarget(
                        chapterIndex = 0,
                        characterOffset = plainText.indexOf("The Crossing"),
                    ),
                ),
            )
        val chapterData = requireNotNull(ReaderChapterProcessor().process(chapter, tokens, 100, entries))
        assertEquals(mapOf(0 to 0, plainText.indexOf("The Crossing") to 7), chapterData.contentsPositions)
        val crossingToken = tokens.indexOfFirst { it.text == "Crossing" }

        val active =
            resolveActiveTableOfContentsEntry(
                entries = entries,
                chapterIndex = 0,
                focusIndex = crossingToken,
                chapterData = chapterData,
            )

        assertEquals("The Crossing", active?.label)
    }
}
