package com.kairo.reader.core.rsvp

import com.kairo.reader.core.model.BlinkMode
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.joinTokensForDisplay
import com.kairo.reader.core.tokenization.Tokenizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RsvpReadingFlowTest : ComprehensionRsvpTestBase() {
    private val config = stableConfig.copy(blinkMode = BlinkMode.OFF, maxChunkLength = 0)

    @Test
    fun compactExpressionsReadAsOneBeatWithOriginalSourceRanges() {
        val tokens = tokenize("At 9:30:05 p.m. we left.")
        val frames = englishFrames(tokens, 0, config)
        assertEquals(listOf("At", "9:30:05", "p.m.", "we", "left."), frames.map { joinTokensForDisplay(it.tokens) })
        assertEquals(listOf(0, 1, 6, 10, 11), frames.map { it.originalTokenIndex })
        assertEquals(listOf(1, 6, 10, 11, 13), frames.map { it.displayOriginalEndExclusive })
        assertEquals(2, frames[1].displayOriginalEndCharacterOffset)
        assertTrue(frames.dropLast(1).all { it.punctuationHoldMs == 0L && !it.endsPhrase })
        assertTrue(frames.last().endsPhrase)
        assertEquals(tokens.size, frames.last().nextOriginalTokenIndex)
        assertEquals("30:05", joinTokensForDisplay(englishFrames(tokens, 3, config).first().tokens))
    }

    @Test
    fun abbreviationStopsAndSpacedNumbersKeepRealBreaks() {
        for (text in listOf(
            "See e.g. the map.",
            "The U.S. team won.",
            "The U.S. Army arrived.",
            "We left at 6 p.m. today.",
            "Meet at 9:30am today."
        )) {
            val frames = englishFrames(tokenize(text), 0, config)
            assertEquals(text, 1, frames.count { it.endsPhrase })
            assertTrue(text, frames.dropLast(1).all { it.punctuationHoldMs == 0L })
        }
        for (text in listOf(
            "We left at 6 p.m. Then we ran.",
            "They left the U.S. Then we ran.",
            "It was 7. 23 people stayed.",
            "Choose 1, 200 or 300.",
            "Item 3: 10 apples."
        )) {
            val frames = englishFrames(tokenize(text), 0, config)
            assertEquals(text, 2, frames.count { it.endsPhrase })
            assertTrue(text, frames.first { it.endsPhrase }.punctuationHoldMs!! > 0L)
        }
    }

    @Test
    fun aMeasurementStaysTogetherOnlyWhenGroupingAndWidthAllowIt() {
        for (text in listOf("12.5 kg", "250 ms", "3 km")) {
            val tokens = tokenize("We measured $text today.")
            val grouped = config.copy(enablePhraseChunking = true, maxWordsPerUnit = 2)
            val frames = englishFrames(tokens, 0, grouped)
            assertTrue(text, frames.any { joinTokensForDisplay(it.tokens) == text })
            for (single in listOf(config, grouped.copy(maxCharsPerUnit = 2))) {
                assertFalse(englishFrames(tokens, 0, single).any { joinTokensForDisplay(it.tokens) == text })
            }
        }
    }

    @Test
    fun longRunsBreatheAtMeaningfulJoinsWithoutSplittingShortPhrases() {
        for ((text, join) in listOf(
            "When the train finally arrived we were already asleep." to "we",
            "She carried the two heavy boxes across the narrow wooden bridge." to "across",
            "He waited for the last train under the clock at the station." to "under",
        )) {
            val tokens = tokenize(text)
            val target = tokens.indexOfFirst { it.text == join }
            for (width in 1..3) {
                val frames = englishFrames(tokens, 0, config.copy(enablePhraseChunking = width > 1, maxWordsPerUnit = width))
                assertEquals(text, listOf(0, target), frames.mapNotNull { it.phraseStartTokenIndex }.distinct())
                val landing = frames.first { it.endsPhrase }
                assertEquals(target, landing.displayOriginalEndExclusive)
                assertEquals(0L, landing.punctuationHoldMs)
            }
            assertEquals(1, engine.generateFrames(tokens, 0, config).count { it.endsPhrase })
        }
        for (text in listOf("We sat under the tree.", "A picture of the house by the lake.", "The cat in the hat sat on the mat.")) {
            assertEquals(text, 1, englishFrames(tokenize(text), 0, config).count { it.endsPhrase })
        }
    }

    @Test
    fun theSoftLandingFollowsCadenceStrengthWithoutChargingACommaPause() {
        val tokens = tokenize("She carried the two heavy boxes across the narrow wooden bridge.")
        for (tempo in listOf(75L, 155L, 250L)) {
            val settings = config.copy(tempoMsPerWord = tempo, difficultWordSupport = 0.0)
            val on = englishFrames(tokens, 0, settings).first { it.endsPhrase }
            val off = englishFrames(tokens, 0, settings.copy(useProsodyPacing = false)).first { it.endsPhrase }
            assertEquals("boxes", joinTokensForDisplay(on.tokens))
            assertTrue(on.protectedWordMs > off.protectedWordMs)
            assertTrue(on.durationMs > off.durationMs)
            assertEquals(0L, on.punctuationHoldMs)
        }
    }

    @Test
    fun midSentenceHesitationsKeepTheirPauseWithoutRestartingTheSentence() {
        for (text in listOf("Wait… the train is late.", "He said “maybe…” and waited.")) {
            val frames = englishFrames(tokenize(text), 0, config)
            val hesitation = frames.single { frame -> frame.tokens.any { it.text == "…" } }
            assertTrue(text, requireNotNull(hesitation.punctuationHoldMs) > 0L)
            assertFalse(text, hesitation.endsPhrase)
            assertEquals(text, 1, frames.count { it.endsPhrase })
        }
        val restarted = englishFrames(tokenize("Wait… The train is late."), 0, config)
        assertEquals(2, restarted.count { it.endsPhrase })
    }

    @Test
    fun readingSupportAndTheChunkLimitStillApplyToTimes() {
        val tokens = tokenize("9:30:05")
        val whole = englishFrames(tokens, 0, config).single()
        assertEquals(tokens.size, whole.phraseEndTokenIndexExclusive)
        assertTrue(whole.protectedWordMs > 0)
        val off = englishFrames(tokens, 0, config.copy(difficultWordSupport = 0.0)).single()
        assertEquals(0L, off.protectedWordMs)
        val short = englishFrames(tokens, 0, config.copy(maxChunkLength = 3))
        assertEquals(listOf("9:", "30:", "05"), short.map { joinTokensForDisplay(it.tokens) })
        assertTrue(short.all { it.punctuationHoldMs == 0L })
    }

    private fun tokenize(text: String) = Tokenizer().tokenize(Chapter(0, null, "", text))
}
