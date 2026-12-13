package com.kairo.reader.core.rsvp

import com.kairo.reader.core.model.BlinkMode
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.RsvpFrame
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.joinTokensForDisplay
import com.kairo.reader.core.rsvp.analysis.RsvpThoughtPlan
import com.kairo.reader.core.rsvp.engine.ExpandedToken
import com.kairo.reader.core.rsvp.engine.takeLeadTimeMs
import com.kairo.reader.core.tokenization.Tokenizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RsvpSpokenPhrasingTest : ComprehensionRsvpTestBase() {
    private val config = stableConfig.copy(blinkMode = BlinkMode.OFF, maxChunkLength = 0)

    @Test
    fun groupsFollowTheActionAndTheObjectAtDifferentWidths() {
        for ((sentence, phrase) in listOf(
            "He took a deep breath and closed his eyes." to "a deep breath",
            "She read the letter, put it away, and opened the window." to "the letter,",
            "There was a little house at the end of the road." to "a little house",
            "He picked up the book and put it down." to "picked up",
            "He reached out and took her hand." to "reached out",
            "She opened the door and walked into the room." to "the door",
            "As soon as I reached the station I knew." to "As soon as",
            "We had to stop for a few minutes to catch our breath." to "a few minutes",
        )) {
            val tokens = tokenize(sentence)
            for (width in 2..3) {
                val settings = config.copy(enablePhraseChunking = true, maxWordsPerUnit = width)
                val frames = englishFrames(tokens, 0, settings)
                val groups = frames.map { joinTokensForDisplay(it.tokens) }
                assertFalse(groups.toString(), groups.any { it.endsWith(" and") || it.endsWith("read the") })
                if (phrase.split(' ').size <= width) assertTrue(groups.toString(), groups.any { it.endsWith(phrase) })
                assertEquals(tokens.indices.toList(), frames.flatMap { it.displayOriginalStartIndex until it.displayOriginalEndExclusive })
            }
        }
    }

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

    @Test
    fun contrastProtectsTheAlternativesInsteadOfTheArticle() {
        for ((sentence, expected) in listOf(
            "It was not the money but the freedom that mattered." to setOf("not", "money", "but", "freedom"),
            "I wanted the red one, not the blue one." to setOf("red", "not", "blue"),
            "She chose tea, not coffee." to setOf("tea", "not", "coffee"),
            "We went home. Not today." to setOf("not"),
        )) {
            val tokens = tokenize(sentence)
            val expanded = tokens.mapIndexed { i, token -> ExpandedToken(token, i, i, 0, token.text.length) }
            val plan = RsvpThoughtPlan.analyze(expanded, tokens, config, RsvpLanguagePolicy.ENGLISH)
            assertEquals(sentence, expected, plan.filterValues { it.protectedEmphasis }.keys.map { tokens[it].text.lowercase() }.toSet())
            val neutral = RsvpThoughtPlan.analyze(expanded, tokens, config, RsvpLanguagePolicy.UNKNOWN)
            assertTrue(neutral.values.none { it.protectedEmphasis })
        }
    }

    @Test
    fun anAttributionAfterAQuestionKeepsTheQuestionPauseWithoutAFreshSentenceRestart() {
        for (width in 1..3) {
            val settings = config.copy(enablePhraseChunking = width > 1, maxWordsPerUnit = width)
            fun attribution(subject: String) = englishFrames(tokenize("“Are you ready?” $subject asked."), 0, settings)
            val tag = attribution("she")
            val sentence = attribution("She")
            val spoken = tag.first { frame -> frame.tokens.any { it.text == "?" } }
            assertTrue(requireNotNull(spoken.punctuationHoldMs) > 0L)
            assertEquals(spoken.punctuationHoldMs, sentence.first { frame -> frame.tokens.any { it.text == "?" } }.punctuationHoldMs)
            val index = tag.indexOf(spoken) + 1
            assertTrue(tag[index].durationMs + 20L < sentence[index].durationMs)
        }
    }

    @Test
    fun shiftingTimePreservesThePairBudgetAndNeverBorrowsFromProtectedWords() {
        val lead = RsvpFrame(listOf(w("the")), durationMs = 200L, protectedWordMs = 45L)
        val frames = mutableListOf(lead)
        val moved = takeLeadTimeMs(frames, config)
        assertTrue(moved in 1L..20L)
        assertEquals(lead.durationMs, frames.single().durationMs + moved)
        for (locked in listOf(
            lead.copy(tokens = listOf(w("the").copy(authorEmphasis = true))),
            lead.copy(endsPhrase = true),
            lead.copy(durationMs = config.minWordMs + lead.protectedWordMs),
            lead.copy(tokens = listOf(w("in"), w("the"))),
        )) {
            assertEquals(0L, takeLeadTimeMs(mutableListOf(locked), config))
        }
    }

    @Test
    fun aLeadInCanGiveTimeToItsHeadWithoutSpendingAReadingFloorOrPunctuationPause() {
        val tokens = tokenize("We opened the door.")
        for (tempo in listOf(75L, 155L, 250L)) {
            val settings = config.copy(tempoMsPerWord = tempo, useFocalStress = false)
            val frames = englishFrames(tokens, 0, settings)
            val startAtHead = englishFrames(tokens, 3, settings).single()
            assertTrue(frames.last().durationMs > startAtHead.durationMs)
            assertEquals(startAtHead.punctuationHoldMs, frames.last().punctuationHoldMs)
            val flat = settings.copy(useProsodyPacing = false)
            assertEquals(englishFrames(tokens, 3, flat).single().durationMs, englishFrames(tokens, 0, flat).last().durationMs)
        }
        val floor = config.copy(minWordMs = 250L, longWordMinMs = 250L)
        val frames = englishFrames(tokens, 0, floor)
        assertTrue(frames.filter { it.tokens.any { token -> token.type == TokenType.WORD } }.all { it.durationMs >= floor.minWordMs })
        assertEquals(englishFrames(tokens, 3, floor).single().durationMs, frames.last().durationMs)
    }

    private fun tokenize(text: String) = Tokenizer().tokenize(Chapter(0, null, "", text))
}
