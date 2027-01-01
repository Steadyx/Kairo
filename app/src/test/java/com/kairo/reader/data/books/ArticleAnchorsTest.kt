package com.kairo.reader.data.books

import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.tokenization.Tokenizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArticleAnchorsTest {
    private fun tokens(text: String) = Tokenizer().tokenize(Chapter(0, null, "", text))

    @Test
    fun insertingTextAndRemovingALegacyCitationPreservesTheSecondOccurrence() {
        val old = tokens("Read closely. Read slowly.[2] Finish here.")
        val new = tokens("A new introduction.\n\nRead closely. Read slowly. Finish here.")
        val anchors = ArticleAnchors(old, new)
        val before = old.indexOfLast { it.text == "Read" }
        val after = new.indexOfLast { it.text == "Read" }
        assertEquals(after..after, anchors.locate(before))
        assertEquals(after..new.indexOfLast { it.text == "here" }, anchors.locate(before, old.indexOfLast { it.text == "here" }))
        assertNull(anchors.locate(old.indexOfFirst { it.text == "2" }))
    }

    @Test
    fun aRemovedPassageCannotBeReassignedToAnotherOccurrence() {
        val old = tokens("One passage remains. Another passage vanished.")
        val new = tokens("One passage remains.")
        val anchors = ArticleAnchors(old, new)
        assertNull(anchors.locate(old.indexOfLast { it.text == "passage" }))
        assertNull(anchors.locate(old.indexOfFirst { it.text == "Another" }, old.lastIndex))
        assertNull(anchors.locate(-1))
        assertNull(anchors.locate(old.size))
    }

    @Test
    fun repeatedTextThatCannotBeDistinguishedIsNeverGuessed() {
        val old = tokens("Repeat this. ".repeat(14))
        val new = tokens("Preface. " + "Repeat this. ".repeat(15))
        assertNull(ArticleAnchors(old, new).locate(18))
        assertEquals(18..18, ArticleAnchors(old, old).locate(18))
    }
}
