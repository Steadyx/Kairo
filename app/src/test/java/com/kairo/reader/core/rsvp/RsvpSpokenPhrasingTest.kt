package com.kairo.reader.core.rsvp

import com.kairo.reader.core.model.BlinkMode
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.tokenization.Tokenizer
import org.junit.Assert.assertEquals
import org.junit.Test

class RsvpSpokenPhrasingTest : ComprehensionRsvpTestBase() {
    private val config = stableConfig.copy(blinkMode = BlinkMode.OFF, maxChunkLength = 0)

    @Test
    fun anOpeningClauseWithAnObjectAndASharedSubjectCanLandWithoutPunctuation() {
        for ((sentence, join) in listOf(
            "When she opened the door she saw him standing there." to 5,
            "As soon as I reached the station I knew something was wrong." to 7,
            "While he was reading the letter she came home." to 6,
            "She opened the door and walked into the room." to 4,
            "He took a deep breath and closed his eyes." to 5,
            "When he got to the end of the path he turned around." to 9,
            "Once they had finished breakfast they set off in silence." to 5,
        )) {
            val tokens = tokenize(sentence)
            for (width in 1..3) {
                val settings = config.copy(enablePhraseChunking = width > 1, maxWordsPerUnit = width)
                val frames = englishFrames(tokens, 0, settings)
                assertEquals(sentence, listOf(0, join), frames.mapNotNull { it.phraseStartTokenIndex }.distinct())
                assertEquals(join, frames.first { it.endsPhrase }.displayOriginalEndExclusive)
                assertEquals(0L, frames.first { it.endsPhrase }.punctuationHoldMs)
                assertEquals(join, englishFrames(tokens, join + 1, settings).first().phraseStartTokenIndex)
            }
            assertEquals(1, engine.generateFrames(tokens, 0, config).count { it.endsPhrase })
        }
    }

    @Test
    fun listsAndShortPredicatesStayConnected() {
        for (text in listOf(
            "We packed the bread and cheese for lunch.",
            "He turned and walked away.",
            "She opened the door and waited.",
            "She brought the bread and butter to the table.",
            "I wondered when the people we met would arrive.",
            "My brother and I went out to look for the dog.",
        )) {
            assertEquals(text, 1, englishFrames(tokenize(text), 0, config).count { it.endsPhrase })
        }
    }

    private fun tokenize(text: String) = Tokenizer().tokenize(Chapter(0, null, "", text))
}
