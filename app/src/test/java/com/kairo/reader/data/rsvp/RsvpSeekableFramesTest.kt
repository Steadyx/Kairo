package com.kairo.reader.data.rsvp

import com.kairo.reader.core.dispatchers.DispatcherProvider
import com.kairo.reader.core.model.BlinkMode
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpFrame
import com.kairo.reader.core.model.RsvpResumeCursor
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.rsvp.ComprehensionRsvpEngine
import com.kairo.reader.core.rsvp.RsvpEngine
import com.kairo.reader.core.rsvp.RsvpGenerationOptions
import com.kairo.reader.core.rsvp.engine.applyPlaybackEffects
import com.kairo.reader.core.tokenization.Tokenizer
import com.kairo.reader.data.token.MAX_CACHED_CHAPTER_TOKENS
import com.kairo.reader.data.token.TokenRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RsvpSeekableFramesTest {
    @Test
    fun seekingPastASplitWordStartsOnTheNextWordEvenWhenTheyShareAFrame() = runTest {
        val tokens = listOf("world", "found", "one-two-three", "A").map { Token(it, TokenType.WORD) }
        val repository = repository(StandardTestDispatcher(testScheduler), tokens, RecordingEngine())
        val config = RsvpConfig(enablePhraseChunking = true, maxWordsPerUnit = 3)
        val set = repository.getSeekableFrames(BookId("end"), 0, config, tokens.lastIndex)
        assertEquals(tokens.lastIndex, set.frames[set.initialRampStartFrameIndex].originalTokenIndex)
        assertEquals("A", set.frames.last().tokens.single().text)
    }

    @Test
    fun groupedHyphenatedWordStaysIntactAcrossWindowCutsAndDirectSeeks() = runTest {
        val tail = Tokenizer().tokenize(Chapter(0, null, "", ". What about the mother-in-law? … perhaps. ".repeat(50)))
        val tokens = List(1_020) { Token("word", TokenType.WORD) } + tail
        val start = tokens.indexOfFirst { it.text == "mother-in-law" }
        val config = RsvpConfig(enablePhraseChunking = true, maxWordsPerUnit = 3, blinkMode = BlinkMode.SUBTLE)
        val options = RsvpGenerationOptions.fromLanguageTag("fr")
        val engine = ComprehensionRsvpEngine()
        val first = engine.playbackWindow(tokens, 0, config, options)
        assertTrue(first.frames.last().displayOriginalEndExclusive <= requireNotNull(first.nextWindowStart))

        val repository = repository(StandardTestDispatcher(testScheduler), tokens, RecordingEngine())
        val book = BookId("grouped")
        val cached = repository.getSeekableFrames(book, 0, config, start, options)
        val fresh = repository.getFrames(book, 0, config, start, options)
        assertEquals("mother-", fresh.frames.first().tokens.first().text)
        val window = engine.playbackWindow(tokens, start, config, options)
        for (set in listOf(cached, window)) {
            val words = set.frames.filter { it.originalTokenIndex in (start - 1)..start }
                .flatMap { it.tokens }.filter { it.type == TokenType.WORD }.map { it.text }
            assertEquals(listOf("the", "mother-", "in-", "law"), words)
            assertEquals("mother-", set.frames[set.initialRampStartFrameIndex].tokens.first().text)
        }
    }

    @Test
    fun windowKeepsRepeatedWordSeparationAcrossTheCut() {
        val tokens = List(5_000) { Token("reading", TokenType.WORD) }
        val config = RsvpConfig(enablePhraseChunking = false, blinkMode = BlinkMode.SUBTLE)
        val window = ComprehensionRsvpEngine().playbackWindow(tokens, 0, config, RsvpGenerationOptions.DEFAULT)
        assertTrue(window.frames.any { it.isRepeatedWordSeparation })
        assertTrue(window.frames.last().isRepeatedWordSeparation)
        assertEquals(window.nextWindowStart, window.frames.last().nextOriginalTokenIndex)
    }

    @Test
    fun windowAdvancesAcrossLongPunctuationRunsAndEndsAtTheRealChapterEnd() {
        val tokens = List(6_000) { index ->
            if (index == 0 || index == 3_000) Token("word", TokenType.WORD) else Token(".", TokenType.PUNCTUATION)
        }
        val engine = ComprehensionRsvpEngine()
        val first = engine.playbackWindow(tokens, 0, RsvpConfig(), RsvpGenerationOptions.DEFAULT)
        assertEquals(3_000, first.nextWindowStart)
        assertEquals(3_000, first.frames.last().nextOriginalTokenIndex)
        val last = engine.playbackWindow(tokens, 3_000, RsvpConfig(), RsvpGenerationOptions.DEFAULT)
        assertEquals(null, last.nextWindowStart)
        assertEquals(tokens.size, last.frames.last().nextOriginalTokenIndex)
    }

    @Test
    fun largeChapterSkipsPrefetchAndPlaysEveryWordOnceInBoundedWindows() = runTest {
        val tokens = List(MAX_CACHED_CHAPTER_TOKENS + 1) { index ->
            if (index % 128 == 127) Token("\n", TokenType.PARAGRAPH_BREAK) else Token("word", TokenType.WORD)
        }
        val engine = RecordingEngine()
        val repository = repository(StandardTestDispatcher(testScheduler), tokens, engine)
        val book = BookId("novel")
        val config = RsvpConfig(enablePhraseChunking = false).withoutPlaybackEffects()
        repository.prefetchFrames(book, 0, config)
        testScheduler.advanceUntilIdle()
        assertTrue(engine.starts.isEmpty())

        val played = mutableListOf<Int>()
        var start = 0
        while (true) {
            val set = repository.getSeekableFrames(book, 0, config, start)
            val index = set.initialRampStartFrameIndex
            assertEquals(start, set.frames[index].originalTokenIndex)
            if (start > 0) assertTrue(set.frames.first().originalTokenIndex < start)
            played += set.frames.drop(index).map { it.originalTokenIndex }
            val next = set.nextWindowStart ?: break
            assertTrue(next > start)
            assertEquals(next, set.frames.last().nextOriginalTokenIndex)
            start = next
        }
        assertEquals(tokens.indices.toList(), played)
        val preview = repository.getPreviewFrames(tokens, tokens.lastIndex, config)
        assertEquals(tokens.lastIndex, preview.frames.single().originalTokenIndex)
        assertTrue(engine.inputSizes.all { it <= 1_500 })
    }

    @Test
    fun distantWindowRetainsSplitWordCursorsAndAbsolutePhraseOffsets() = runTest {
        val start = 19_000
        val tokens = List(20_000) { Token(if (it == start) "mother-in-law" else "word", TokenType.WORD) }
        val repository = repository(StandardTestDispatcher(testScheduler), tokens, RecordingEngine())
        val set = repository.getSeekableFrames(BookId("novel"), 0, RsvpConfig(enablePhraseChunking = false), start)
        val index = set.frameIndexMap.alignFrameIndex(start, RsvpResumeCursor.fromCharacterOffset(7), set.frames.size)
        val frame = set.frames[index]
        assertEquals("in-", frame.tokens.single().text)
        assertEquals(start, frame.originalTokenIndex)
        assertEquals(start, frame.displayOriginalStartIndex)
        assertEquals(start + 1, frame.displayOriginalEndExclusive)
        assertTrue(set.frames.mapNotNull { it.phraseStartTokenIndex }.all { it >= start - WINDOW_HISTORY })
        assertEquals(tokens.size, set.frames.last().nextOriginalTokenIndex)
        assertEquals(null, set.nextWindowStart)
    }

    @Test
    fun distantStartsAndReloadsKeepTheWholeChapterAndReuseGeneration() = runTest {
        val tokens = List(1600) { Token("reading", TokenType.WORD) }
        val engine = RecordingEngine()
        val repository = repository(StandardTestDispatcher(testScheduler), tokens, engine)
        val config = RsvpConfig(enablePhraseChunking = false, blinkMode = BlinkMode.OFF)
        for (start in listOf(4, 520, 1050, 520)) {
            val loaded = repository.getSeekableFrames(BookId("chapter"), 0, config, start)
            assertEquals(0, loaded.frames.first().originalTokenIndex)
            assertEquals(1599, loaded.frames.last().originalTokenIndex)
            val index = loaded.frameIndexMap.alignFrameIndex(start, frameCount = loaded.frames.size)
            assertEquals(start, loaded.frames[index].originalTokenIndex)
            assertEquals(index, loaded.initialRampStartFrameIndex)
        }
        assertEquals(listOf(0), engine.starts)
    }

    @Test
    fun alignedSeeksShareChapterDataButNeverChangeCachedTimings() = runTest {
        val tokens = listOf("before", "mother-in-law", "reading", "reading", "after").map { Token(it, TokenType.WORD) }
        val repository = repository(StandardTestDispatcher(testScheduler), tokens, RecordingEngine())
        val book = BookId("timing")
        val plain = RsvpConfig(enablePhraseChunking = false).withoutPlaybackEffects()
        val base = repository.getSeekableFrames(book, 0, plain, 0)
        val snapshot = base.frames.toList()
        val start = 1
        val aligned = repository.getSeekableFrames(book, 0, plain, start)
        assertSame(base.frames, aligned.frames)
        assertSame(base.frameIndexMap, aligned.frameIndexMap)
        assertEquals(start, aligned.initialRampStartFrameIndex)

        val timed = plain.copy(startDelayMs = 200, endDelayMs = 100, rampUpFrames = 3, rampDownFrames = 2)
        for (config in listOf(timed, timed.copy(blinkMode = BlinkMode.SUBTLE))) {
            val expected = snapshot.toMutableList().also { applyPlaybackEffects(it, config, aligned.initialRampStartFrameIndex) }
            val loaded = repository.getSeekableFrames(book, 0, config, start)
            assertEquals(expected, loaded.frames)
            assertNotSame(base.frames, loaded.frames)
            if (config.blinkMode == BlinkMode.OFF) {
                assertSame(base.frameIndexMap, loaded.frameIndexMap)
            } else {
                assertTrue("Fixture must insert a blink", loaded.frames.any { it.isWordSeparation })
                assertNotSame(base.frameIndexMap, loaded.frameIndexMap)
            }
            assertIndexMatchesRebuild(loaded)
            assertEquals(snapshot, base.frames)
        }
    }

    @Test
    fun enablingBlinkWithoutInsertingAFrameKeepsChapterIndex() = runTest {
        val repository = repository(StandardTestDispatcher(testScheduler), listOf(Token("alone", TokenType.WORD)), RecordingEngine())
        val book = BookId("no-blink")
        val plain = RsvpConfig().withoutPlaybackEffects()
        val base = repository.getSeekableFrames(book, 0, plain)
        val loaded = repository.getSeekableFrames(book, 0, plain.copy(blinkMode = BlinkMode.SUBTLE))
        assertEquals(base.frames, loaded.frames)
        assertSame(base.frameIndexMap, loaded.frameIndexMap)
    }

    @Test
    fun seekingAndPreviewingInsideAClockTimeRespectSourcePositions() = runTest {
        val tokens = Tokenizer().tokenize(Chapter(0, null, "", "9:30:05 arrived."))
        val repository = repository(StandardTestDispatcher(testScheduler), tokens, ComprehensionRsvpEngine())
        val config = RsvpConfig(enablePhraseChunking = false).withoutPlaybackEffects()
        val book = BookId("time")
        val whole = repository.getSeekableFrames(book, 0, config)
        assertEquals("9:30:05", whole.frames.first().tokens.single().text)
        val resumed = repository.getSeekableFrames(book, 0, config, 2)
        assertEquals("30:05", resumed.frames[resumed.initialRampStartFrameIndex].tokens.single().text)
        assertEquals("9:30:05", whole.frames.first().tokens.single().text)
        val preview = repository.getPreviewFrames(tokens, 0, config, maxTokenCount = 1)
        assertEquals("9", preview.frames.single().tokens.single().text)
        assertEquals(1, preview.frames.single().nextOriginalTokenIndex)
    }

    @Test
    fun startingInsideAGroupedUnitPreservesEveryWordAndOnlyRebuildsThatUnit() = runTest {
        val tokens = List(100) {
            "They waited beside the quiet station while the morning train arrived ."
                .split(' ').map { Token(it, if (it == ".") TokenType.PUNCTUATION else TokenType.WORD) }
        }.flatten()
        val engine = RecordingEngine()
        val repository = repository(StandardTestDispatcher(testScheduler), tokens, engine)
        val config = RsvpConfig(enablePhraseChunking = true, maxWordsPerUnit = 3, blinkMode = BlinkMode.OFF)
        val options = RsvpGenerationOptions.fromLanguageTag("en")
        val full = repository.getSeekableFrames(BookId("groups"), 0, config, options = options)
        val group = full.frames.first { it.tokens.count { token -> token.type == TokenType.WORD } > 1 }
        val start = (group.originalTokenIndex + 1 until group.displayOriginalEndExclusive)
            .first { tokens[it].type == TokenType.WORD }
        val loaded = repository.getSeekableFrames(BookId("groups"), 0, config, start, options)
        val words = loaded.frames.flatMap { it.tokens }.filter { it.type == TokenType.WORD }.map { it.text }
        assertEquals(tokens.filter { it.type == TokenType.WORD }.map { it.text }, words)
        val index = loaded.frameIndexMap.alignFrameIndex(start, frameCount = loaded.frames.size)
        assertEquals(start, loaded.frames[index].originalTokenIndex)
        assertNotSame(full.frameIndexMap, loaded.frameIndexMap)
        assertIndexMatchesRebuild(loaded)
        assertEquals(3, engine.generatedFrameCounts.size)
        assertTrue(engine.generatedFrameCounts.drop(1).all { it <= 3 })
    }

    @Test
    fun splitWordCursorRestoresExactlyWhileEarlierWordsRemainReachable() = runTest {
        val tokens = listOf("before", "mother-in-law", "after").map { Token(it, TokenType.WORD) }
        val repository = repository(StandardTestDispatcher(testScheduler), tokens, RecordingEngine())
        val loaded = repository.getSeekableFrames(BookId("split"), 0, RsvpConfig(enablePhraseChunking = false), 1)
        val index = loaded.frameIndexMap.alignFrameIndex(1, RsvpResumeCursor.fromCharacterOffset(7), loaded.frames.size)
        assertEquals("in-", loaded.frames[index].tokens.single().text)
        assertEquals("before", loaded.frames.first().tokens.single().text)
    }

    private fun assertIndexMatchesRebuild(loaded: RsvpFrameSet) {
        val reference = RsvpFrameIndexMap.from(loaded.frames)
        assertArrayEquals(reference.sourceWordProgress, loaded.frameIndexMap.sourceWordProgress, 0.0)
        val size = loaded.frames.size
        for (frame in loaded.frames) {
            for (cursor in listOf(-1, frame.resumeCursor, RsvpResumeCursor.fromCharacterOffset(2))) {
                assertEquals(
                    reference.alignFrameIndex(frame.originalTokenIndex, cursor, size),
                    loaded.frameIndexMap.alignFrameIndex(frame.originalTokenIndex, cursor, size),
                )
            }
        }
    }

    private fun repository(dispatcher: CoroutineDispatcher, tokens: List<Token>, engine: RsvpEngine): RsvpFrameRepositoryImpl =
        RsvpFrameRepositoryImpl(
            tokenRepository = object : TokenRepository {
                override suspend fun getTokens(bookId: BookId, chapterIndex: Int, chapter: Chapter?): List<Token> = tokens
            },
            engine = engine,
            dispatcherProvider = object : DispatcherProvider {
                override val default = dispatcher
                override val io = dispatcher
            },
        )

    private class RecordingEngine : RsvpEngine {
        val inputSizes = mutableListOf<Int>()
        val starts = mutableListOf<Int>()
        val generatedFrameCounts = mutableListOf<Int>()
        private val delegate = ComprehensionRsvpEngine()
        override fun generateFrames(tokens: List<Token>, startIndex: Int, config: RsvpConfig): List<RsvpFrame> =
            generateFrames(tokens, startIndex, config, RsvpGenerationOptions.DEFAULT)
        override fun generateFrames(
            tokens: List<Token>,
            startIndex: Int,
            config: RsvpConfig,
            options: RsvpGenerationOptions
        ): List<RsvpFrame> {
            inputSizes += tokens.size
            starts += startIndex
            return delegate.generateFrames(tokens, startIndex, config, options).also { generatedFrameCounts += it.size }
        }
    }
}
