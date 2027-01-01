package com.kairo.reader.core.rsvp

import com.kairo.reader.core.linguistics.WordAnalyzer
import com.kairo.reader.core.model.PunctuationRole
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpFrame
import com.kairo.reader.core.model.RsvpResumeCursor
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.rsvp.analysis.ReadingDemandAnalyzer
import com.kairo.reader.core.rsvp.analysis.RsvpPhraseBoundaries
import com.kairo.reader.core.rsvp.analysis.RsvpTokenAnalysis
import com.kairo.reader.core.rsvp.analysis.RsvpWordLink
import com.kairo.reader.core.rsvp.analysis.RsvpWordPartSupport
import com.kairo.reader.core.rsvp.analysis.analyzeExpandedTokens
import com.kairo.reader.core.rsvp.analysis.nextTokenAfter
import com.kairo.reader.core.rsvp.analysis.shouldKeepFullFocalDuration
import com.kairo.reader.core.rsvp.engine.BoundaryBefore
import com.kairo.reader.core.rsvp.engine.ContextState
import com.kairo.reader.core.rsvp.engine.ExpandedToken
import com.kairo.reader.core.rsvp.engine.MAX_ANTICIPATORY_LANDING_BOOST
import com.kairo.reader.core.rsvp.engine.MIN_FOCAL_SUPPORT_COMPRESSION
import com.kairo.reader.core.rsvp.engine.MIN_FRAME_MS
import com.kairo.reader.core.rsvp.engine.OPENING_PUNCTUATION
import com.kairo.reader.core.rsvp.engine.PAGE_BREAK_RETENTION_BOOST
import com.kairo.reader.core.rsvp.engine.PARAGRAPH_BREAK_RETENTION_BOOST
import com.kairo.reader.core.rsvp.engine.PhraseContour
import com.kairo.reader.core.rsvp.engine.ProseState
import com.kairo.reader.core.rsvp.engine.RhythmState
import com.kairo.reader.core.rsvp.engine.RsvpWordExpression
import com.kairo.reader.core.rsvp.engine.SKIPPABLE_BOUNDARY_PUNCTUATION
import com.kairo.reader.core.rsvp.engine.applyPlaybackEffects
import com.kairo.reader.core.rsvp.engine.buildUnit
import com.kairo.reader.core.rsvp.engine.normalizedForPlayback
import com.kairo.reader.core.rsvp.engine.takeLeadTimeMs
import com.kairo.reader.core.rsvp.segmentation.RsvpAtomStream
import com.kairo.reader.core.rsvp.segmentation.RsvpDialogueRole
import com.kairo.reader.core.rsvp.segmentation.RsvpDpSegmenter
import com.kairo.reader.core.rsvp.segmentation.RsvpSegmentationDecision
import com.kairo.reader.core.rsvp.text.boundaryBefore
import com.kairo.reader.core.rsvp.text.boundaryBeforeForPunctuation
import com.kairo.reader.core.rsvp.text.findFirstWordCursor
import com.kairo.reader.core.rsvp.text.findPrevWord
import com.kairo.reader.core.rsvp.text.isCurrencyPrefixPunctuation
import com.kairo.reader.core.rsvp.text.isOpeningPunctuation
import com.kairo.reader.core.rsvp.timing.RsvpPunctuationTier
import com.kairo.reader.core.rsvp.timing.RsvpPunctuationTimingPolicy
import com.kairo.reader.core.rsvp.timing.RsvpUnitTimingInput
import com.kairo.reader.core.rsvp.timing.computeUnitTiming
import com.kairo.reader.core.rsvp.timing.expressionStrength
import com.kairo.reader.core.rsvp.timing.pageBreakBasePauseMs
import com.kairo.reader.core.rsvp.timing.paragraphBreakBasePauseMs
import com.kairo.reader.core.rsvp.timing.pauseScale
import kotlin.math.max

interface RsvpEngine {
    fun generateFrames(
        tokens: List<Token>,
        startIndex: Int,
        config: RsvpConfig,
    ): List<RsvpFrame>

    fun generateFrames(
        tokens: List<Token>,
        startIndex: Int,
        config: RsvpConfig,
        options: RsvpGenerationOptions,
    ): List<RsvpFrame> = generateFrames(tokens, startIndex, config)
}

/**
 * Ground-up redesign focused on comprehension at high WPM.
 *
 * Core idea:
 * - Build *reading units* (1–2 word phrases + attached punctuation) that match language flow.
 * - Compute unit durations via one bounded reading-demand allowance + breath pauses.
 * - Apply context shaping (parentheticals/quotes) and rhythm shaping (EMA smoothing + jitter clamps).
 *
 * The result is a calm, legible cadence where long words and punctuation never "flash" away.
 */
class ComprehensionRsvpEngine : RsvpEngine {
    override fun generateFrames(
        tokens: List<Token>,
        startIndex: Int,
        config: RsvpConfig,
    ): List<RsvpFrame> =
        generateFrames(
            tokens = tokens,
            startIndex = startIndex,
            config = config,
            options = RsvpGenerationOptions.DEFAULT,
        )

    override fun generateFrames(
        tokens: List<Token>,
        startIndex: Int,
        config: RsvpConfig,
        options: RsvpGenerationOptions,
    ): List<RsvpFrame> =
        generateFramesWithNormalizedConfig(
            tokens = tokens,
            startIndex = startIndex,
            config = config.normalizedForPlayback(),
            options = options,
        )
}

private data class RsvpGenerationContext(
    val tokens: List<Token>,
    val expanded: List<ExpandedToken>,
    val config: RsvpConfig,
    val options: RsvpGenerationOptions,
    val atomStream: RsvpAtomStream,
    val analysis: RsvpTokenAnalysis,
    val frames: MutableList<RsvpFrame>,
    val state: ContextState,
    val rhythm: RhythmState,
    val prose: ProseState,
)

private fun generateFramesWithNormalizedConfig(
    tokens: List<Token>,
    startIndex: Int,
    config: RsvpConfig,
    options: RsvpGenerationOptions,
): List<RsvpFrame> {
    if (tokens.isEmpty()) return emptyList()

    val analysisStartIndex = resolveAnalysisStartIndex(tokens, startIndex)
    val expanded = ReadingDemandAnalyzer.attach(
        buildExpandedTokens(tokens, analysisStartIndex, startIndex, config, options.languagePolicy),
        tokens,
        analysisStartIndex,
        options.languagePolicy,
    )
    val cursor = resolveFirstPlaybackCursor(expanded, startIndex) ?: return emptyList()
    val context =
        RsvpGenerationContext(
            tokens = tokens,
            expanded = expanded,
            config = config,
            options = options,
            atomStream = RsvpAtomStream.build(
                expandedTokens = expanded,
                languagePolicy = options.languagePolicy,
                useDialogueDetection = config.useDialogueDetection,
                useParentheticalAside = config.useParentheticalAside,
            ),
            analysis = analyzeExpandedTokens(expanded, tokens, config, options.languagePolicy),
            frames = mutableListOf(),
            state = createContextState(tokens, expanded[cursor].originalIndex),
            rhythm = createRhythmState(config),
            prose = createProseState(expanded, cursor),
        )

    var nextCursor = cursor
    while (nextCursor < expanded.size) {
        nextCursor = context.appendNextFrame(nextCursor) ?: break
    }

    applyPlaybackEffects(context.frames, config)
    return context.frames
}

private fun buildExpandedTokens(
    tokens: List<Token>,
    analysisStartIndex: Int,
    startIndex: Int,
    config: RsvpConfig,
    languagePolicy: RsvpLanguagePolicy,
): List<ExpandedToken> = buildList {
    val annotated = RsvpPhraseBoundaries.annotate(tokens, languagePolicy)
    var index = analysisStartIndex
    while (index < annotated.size) {
        val token = annotated[index]
        val note = token.linkedAside
        if (note != null) {
            val prefix = note.prefix
            if (prefix.isNotEmpty()) {
                val word = token.copy(text = prefix, orpIndex = WordAnalyzer.analyze(prefix).orpIndex, linkedAside = null)
                addWordParts(word, index, config, languagePolicy)
            }
            // Keep each note word resumable inside the original reference, including split words.
            RsvpPhraseBoundaries.annotate(note.tokens, languagePolicy).forEachIndexed { local, part ->
                addWordParts(part, index, config, languagePolicy, note.startOf(local))
            }
            index++
            continue
        }
        val end = compactWordEnd(annotated, index, startIndex, config.maxChunkLength)
        if (end > index + 1) {
            val parts = annotated.subList(index, end)
            val text = parts.joinToString("") { it.text }
            val word = token.copy(
                text = text,
                orpIndex = WordAnalyzer.analyze(text).orpIndex,
                authorEmphasis = parts.any { it.authorEmphasis },
            )
            addAsideBoundary(word, index)
            add(ExpandedToken(word, index, size, 0, parts.last().text.length, originalEndExclusive = end))
        } else {
            addWordParts(token, index, config, languagePolicy)
        }
        index = end
    }
}

private fun MutableList<ExpandedToken>.addAsideBoundary(token: Token, index: Int) {
    // Older imports can store a bare aside between words without a paragraph token.
    val previous = lastOrNull()?.token
    if (previous != null && previous.asideId != token.asideId && !previous.isBreakToken() && !token.isBreakToken()) {
        add(ExpandedToken(Token("\n", TokenType.PARAGRAPH_BREAK), index, size, 0, 0, originalEndExclusive = index))
    }
}

private fun MutableList<ExpandedToken>.addWordParts(
    token: Token,
    index: Int,
    config: RsvpConfig,
    languagePolicy: RsvpLanguagePolicy,
    offset: Int = 0,
) {
    addAsideBoundary(token, index)
    var sourceCursor = 0
    for (part in RsvpWordPartSupport.split(token, config, languagePolicy)) {
        val sourceStart = if (part.text == token.text) {
            0
        } else {
            token.text.indexOf(part.text, startIndex = sourceCursor)
                .takeIf { it >= 0 } ?: token.text.indexOf(part.text).coerceAtLeast(0)
        }
        val sourceEnd = (sourceStart + part.text.length).coerceAtMost(token.text.length)
        val highlightEnd = part.highlightEndExclusive
        if (!part.isSubwordChunk || highlightEnd == null || highlightEnd >= part.text.trimEnd('-').length) {
            sourceCursor = sourceEnd
        }
        add(ExpandedToken(part, index, size, offset + sourceStart, offset + sourceEnd))
    }
}

// Keep the chapter's token numbering even when several pieces form a single reading beat.
private fun compactWordEnd(tokens: List<Token>, index: Int, startIndex: Int, maxLength: Int): Int {
    val first = tokens[index]
    var end = index + 1
    if (first.type != TokenType.WORD || first.linkedAside != null) return end
    var length = first.text.length
    while (tokens.getOrNull(end)?.punctuationRole == PunctuationRole.JOINER) {
        val next = tokens.getOrNull(end + 1)?.takeIf { it.linkedAside == null } ?: break
        if (next.type != TokenType.WORD ||
            tokens[end].asideId != first.asideId ||
            next.asideId != first.asideId ||
            (index < startIndex && end + 1 >= startIndex)
        ) {
            break
        }
        length += tokens[end].text.length + next.text.length
        if (maxLength > 0 && length > maxLength) break
        end += 2
    }
    return end
}

private fun resolveFirstPlaybackCursor(
    expanded: List<ExpandedToken>,
    startIndex: Int,
): Int? {
    if (expanded.isEmpty()) return null

    val startCursor = expanded.indexOfFirst { it.originalIndex >= startIndex }
    val fallbackCursor =
        expanded.indexOfLast { it.originalIndex <= startIndex }
            .coerceAtLeast(0)
    val cursor =
        (if (startCursor == -1) fallbackCursor else startCursor)
            .coerceIn(0, expanded.lastIndex)
    val firstWordCursor = findFirstWordCursor(expanded, cursor)
    if (firstWordCursor >= expanded.size) return null
    return includeLeadingOpeningPunctuation(expanded, firstWordCursor, startIndex)
}

private fun includeLeadingOpeningPunctuation(
    expanded: List<ExpandedToken>,
    initialCursor: Int,
    startIndex: Int,
): Int {
    var cursor = initialCursor
    while (cursor > 0 && shouldIncludePreviousOpeningPunctuation(expanded, cursor, startIndex)) {
        cursor--
    }
    return cursor
}

private fun shouldIncludePreviousOpeningPunctuation(
    expanded: List<ExpandedToken>,
    cursor: Int,
    startIndex: Int,
): Boolean {
    val prevExpandedToken = expanded[cursor - 1]
    val prevToken = prevExpandedToken.token
    val nextToken = expanded.getOrNull(cursor)?.token
    val isCurrencyPrefix = isCurrencyPrefixPunctuation(prevToken, nextToken)
    if (prevExpandedToken.originalIndex < startIndex && !isCurrencyPrefix) return false
    val ch = prevToken.text.firstOrNull() ?: return false
    return prevToken.type == TokenType.PUNCTUATION &&
        (ch == '"' || ch in OPENING_PUNCTUATION || isCurrencyPrefix)
}

private fun createContextState(
    tokens: List<Token>,
    endExclusive: Int,
): ContextState = ContextState().also { state ->
    for (index in 0 until endExclusive) state.consume(tokens[index])
}

private fun createRhythmState(config: RsvpConfig): RhythmState =
    RhythmState(
        smoothingAlpha = config.smoothingAlpha,
        maxSpeedupFactor = config.maxSpeedupFactor,
        maxSlowdownFactor = config.maxSlowdownFactor,
    )

private fun createProseState(
    expanded: List<ExpandedToken>,
    playbackCursor: Int,
): ProseState {
    val prose = ProseState()
    var previousWord: Token? = null
    val endExclusive = playbackCursor.coerceIn(0, expanded.size)

    for (index in 0 until endExclusive) {
        val token = expanded[index].token
        when (token.type) {
            TokenType.WORD -> {
                prose.onWordShown()
                previousWord = token
            }
            TokenType.PUNCTUATION -> {
                val tier =
                    RsvpPunctuationTimingPolicy.resolveTier(
                        token = token,
                        prevWord = previousWord,
                        nextToken = nextTokenAfter(expanded, index),
                    )
                if (tier == RsvpPunctuationTier.SENTENCE_END) {
                    prose.onSentenceEnd()
                }
            }
            TokenType.PARAGRAPH_BREAK -> {
                prose.onParagraphBreak()
                previousWord = null
            }
            TokenType.PAGE_BREAK -> {
                prose.onPageBreak()
                previousWord = null
            }
        }
    }

    return prose
}

private fun RsvpGenerationContext.appendNextFrame(cursor: Int): Int? {
    val cursorToken = expanded[cursor].token
    return if (cursorToken.isBreakToken()) {
        appendBreakFrame(cursor)
    } else {
        appendReadingFrame(cursor)
    }
}

private fun RsvpGenerationContext.appendBreakFrame(cursor: Int): Int? {
    val nextWordCursor = findFirstWordCursor(expanded, cursor + 1)
    if (nextWordCursor >= expanded.size) return null

    val boundary = expanded[cursor]
    val cursorToken = boundary.token
    val next = expanded[nextWordCursor]
    val asideId = next.token.asideId
    val change = (expanded.getOrNull(cursor - 1)?.token?.asideId ?: 0) != asideId
    val duration = breakFrameDurationMs(cursorToken, config, change)
    if (boundary.originalEndExclusive == boundary.originalIndex) {
        // A layout-only boundary must never claim the following word's resume position.
        val previous = frames.last()
        frames[frames.lastIndex] = previous.copy(durationMs = previous.durationMs + duration)
    } else {
        frames += RsvpFrame(
            tokens = listOf(Token(" ", TokenType.PUNCTUATION, asideId = asideId)),
            durationMs = duration,
            originalTokenIndex = boundary.originalIndex,
            nextOriginalTokenIndex = next.originalIndex,
            displayOriginalEndExclusive = boundary.originalEndExclusive,
            displayOriginalStartCharacterOffset = boundary.sourceCharacterStart,
            displayOriginalEndCharacterOffset = boundary.sourceCharacterEndExclusive,
        )
    }
    rhythm.reset()
    if (cursorToken.type == TokenType.PAGE_BREAK) {
        prose.onPageBreak()
    } else {
        prose.onParagraphBreak()
    }
    return cursor + 1
}

private const val ASIDE_TRANSITION_MS = 180L

private fun breakFrameDurationMs(
    token: Token,
    config: RsvpConfig,
    changesAside: Boolean,
): Long {
    val msPerWord = config.tempoMsPerWord.toDouble()
    val paragraphPauseScale =
        pauseScale(
            msPerWord = msPerWord,
            config = config,
            extraRetention = PARAGRAPH_BREAK_RETENTION_BOOST,
        )
    val pagePauseScale =
        pauseScale(
            msPerWord = msPerWord,
            config = config,
            extraRetention = PAGE_BREAK_RETENTION_BOOST,
        )
    val paragraphBase = paragraphBreakBasePauseMs(config)
    val base =
        when (token.type) {
            TokenType.PAGE_BREAK ->
                max(
                    pageBreakBasePauseMs(config) * pagePauseScale,
                    pageBreakBasePauseMs(config) * config.minPauseScale,
                )
            TokenType.PARAGRAPH_BREAK ->
                max(paragraphBase * paragraphPauseScale, paragraphBase * config.minPauseScale)
            else -> 0.0
        }
    val extraPause =
        (token.pauseAfterMs.coerceAtLeast(0L) + if (changesAside) ASIDE_TRANSITION_MS else 0L).toDouble() *
            when (token.type) {
                TokenType.PAGE_BREAK -> pagePauseScale
                else -> paragraphPauseScale
            }
    return (base + extraPause).toLong().coerceAtLeast(MIN_FRAME_MS)
}

private fun RsvpGenerationContext.appendReadingFrame(cursor: Int): Int? {
    val wordCursor = findFirstWordCursor(expanded, cursor)
    if (wordCursor >= expanded.size) return null
    // A punctuation-only block must not spill into the next passage.
    for (index in cursor until wordCursor) if (expanded[index].token.isBreakToken()) return index
    val frameStartCursor = cursor
    val selection = selectFrame(cursor)
    val contextBefore = state.snapshot()
    val (frameTokens, frameOriginalIndex, nextCursor) =
        buildUnit(
            expandedTokens = expanded,
            startCursor = cursor,
            config = config,
            state = state,
            selectedWordCursors = selection.selectedWordCursors,
            phraseEndTokenIndexExclusive = analysis.thoughtCues[wordCursor]?.endTokenIndexExclusive,
        )

    val unitCues = (wordCursor until nextCursor).mapNotNull { analysis.thoughtCues[it] }

    val timing =
        computeUnitTiming(
            RsvpUnitTimingInput(
                frameTokens = frameTokens,
                config = config,
                contextBefore = contextBefore,
                rhythm = rhythm,
                prevToken = expanded.getOrNull(cursor - 1)?.token,
                prevWord = findPrevWord(expanded, beforeIndex = cursor),
                nextToken = expanded.getOrNull(nextCursor)?.token,
                nextWord = expanded.getOrNull(findFirstWordCursor(expanded, nextCursor))?.token,
                boundaryBefore = boundaryBefore(expanded, wordCursor),
                emDashAside = config.useParentheticalAside && wordCursor in analysis.emDashAsideIndices,
                wordExpressions = (wordCursor until nextCursor).filter { expanded[it].token.type == TokenType.WORD }.map {
                    RsvpWordExpression(
                        focalSuppression = focalSuppression(it),
                        anticipatoryLanding = anticipatoryLanding(it),
                        phraseContour = analysis.phraseContours[it] ?: PhraseContour.NONE,
                    )
                },
                languagePolicy = options.languagePolicy,
                prose = prose,
                pairedEmDashInUnit =
                (frameStartCursor until nextCursor).any { it in analysis.pairedEmDashIndices },
                afterPairedEmDash = followsPairedEmDash(wordCursor),
                rhythmBoundaryStrengthMilli =
                selection.boundaryStrengthBeforeMilli,
                explicitSpeakerTag =
                selection.dialogueRole == RsvpDialogueRole.SPEAKER_TAG,
                thoughtCues = unitCues,
                readingDemands = (wordCursor until nextCursor).mapNotNull { expanded[it].readingDemand },
            ),
        )

    val leadMs = if (atomStream.atoms[wordCursor].linkBefore == RsvpWordLink.LEAD &&
        analysis.thoughtCues[wordCursor - 1]?.protectedEmphasis == false
    ) {
        takeLeadTimeMs(frames, config)
    } else {
        0L
    }
    frames +=
        RsvpFrame(
            tokens = frameTokens,
            durationMs = timing.durationMs + leadMs,
            punctuationHoldMs = timing.punctuationHoldMs,
            protectedWordMs = timing.protectedWordMs,
            originalTokenIndex = frameOriginalIndex,
            resumeCursor =
            RsvpResumeCursor.fromCharacterOffset(
                expanded[wordCursor].sourceCharacterStart +
                    (expanded[wordCursor].token.highlightStart ?: 0),
            ),
            nextOriginalTokenIndex = nextOriginalTokenIndex(nextCursor),
            displayOriginalStartIndex = expanded[frameStartCursor].originalIndex,
            displayOriginalEndExclusive =
            displayOriginalEndExclusive(
                frameStartCursor = frameStartCursor,
                nextCursor = nextCursor,
            ),
            displayOriginalStartCharacterOffset =
            expanded[frameStartCursor].sourceCharacterStart,
            displayOriginalEndCharacterOffset =
            expanded.getOrNull(nextCursor - 1)?.sourceCharacterEndExclusive,
            phraseStartTokenIndex = unitCues.firstOrNull()?.startTokenIndex,
            phraseEndTokenIndexExclusive = unitCues.lastOrNull()?.endTokenIndexExclusive,
            endsPhrase = unitCues.lastOrNull()?.isLastWord == true,
        )

    return consumeContextPunctuation(nextCursor)
}

private fun RsvpGenerationContext.selectFrame(cursor: Int): RsvpSegmentationDecision =
    RsvpDpSegmenter.selectWordCount(
        atomStream = atomStream,
        startCursor = cursor,
        config = config,
        languagePolicy = options.languagePolicy,
    )

/**
 * Whether the boundary punctuation directly before this word is the closing (or opening) dash of
 * a paired aside — mirrors the back-scan in [boundaryBefore], skipping quotes/brackets.
 */
private fun RsvpGenerationContext.followsPairedEmDash(wordCursor: Int): Boolean {
    var cursor = wordCursor - 1
    while (cursor >= 0) {
        val token = expanded[cursor].token
        if (token.type != TokenType.PUNCTUATION) return false
        if (cursor in analysis.pairedEmDashIndices) return true
        val ch = token.text.firstOrNull() ?: return false
        if (ch !in SKIPPABLE_BOUNDARY_PUNCTUATION) return false
        cursor--
    }
    return false
}

private fun RsvpGenerationContext.focalSuppression(wordCursor: Int): Double {
    val word = expanded[wordCursor].token
    return if (config.useFocalStress &&
        wordCursor !in analysis.focalWordIndices &&
        !shouldKeepFullFocalDuration(word)
    ) {
        val target = config.focalSupportCompression.coerceIn(MIN_FOCAL_SUPPORT_COMPRESSION, 1.0)
        val compressionStrength = expressionStrength(config.tempoMsPerWord.toDouble())
        1.0 + ((target - 1.0) * compressionStrength)
    } else {
        1.0
    }
}

private fun RsvpGenerationContext.anticipatoryLanding(wordCursor: Int): Double =
    if (config.useAnticipatoryLanding && wordCursor in analysis.landingWordIndices) {
        config.anticipatoryLandingBoost.coerceIn(1.0, MAX_ANTICIPATORY_LANDING_BOOST)
    } else {
        1.0
    }

private fun RsvpGenerationContext.nextOriginalTokenIndex(nextCursor: Int): Int {
    val nextFrameWordCursor = findFirstWordCursor(expanded, nextCursor)
    return if (nextFrameWordCursor < expanded.size) {
        expanded[nextFrameWordCursor].originalIndex
    } else {
        tokens.size
    }
}

private fun RsvpGenerationContext.displayOriginalEndExclusive(
    frameStartCursor: Int,
    nextCursor: Int,
): Int =
    (frameStartCursor until nextCursor)
        .maxOfOrNull { cursor -> expanded[cursor].originalEndExclusive }
        ?: (expanded.getOrNull(frameStartCursor)?.originalIndex?.plus(1) ?: tokens.size)

private fun RsvpGenerationContext.consumeContextPunctuation(cursor: Int): Int {
    var nextCursor = cursor
    while (nextCursor < expanded.size && shouldConsumeContextToken(nextCursor)) {
        state.consume(expanded[nextCursor].token)
        nextCursor++
    }
    return nextCursor
}

private fun RsvpGenerationContext.shouldConsumeContextToken(cursor: Int): Boolean {
    val token = expanded[cursor].token
    if (token.type == TokenType.WORD ||
        token.type == TokenType.PARAGRAPH_BREAK ||
        token.type == TokenType.PAGE_BREAK
    ) {
        return false
    }
    return token.type != TokenType.PUNCTUATION ||
        !isOpeningPunctuation(
            token = token,
            state = state,
            nextToken = expanded.getOrNull(cursor + 1)?.token,
        )
}

private fun Token.isBreakToken(): Boolean =
    type == TokenType.PARAGRAPH_BREAK || type == TokenType.PAGE_BREAK

internal fun resolveAnalysisStartIndex(
    tokens: List<Token>,
    startIndex: Int,
): Int {
    if (tokens.isEmpty() || startIndex <= 0) return 0

    val safeStartIndex = startIndex.coerceIn(0, tokens.lastIndex)
    val lowerBound = (safeStartIndex - START_CONTEXT_TOKEN_LIMIT).coerceAtLeast(0)
    var cursor = safeStartIndex - 1
    while (cursor >= lowerBound) {
        val token = tokens[cursor]
        when (token.type) {
            TokenType.PAGE_BREAK,
            TokenType.PARAGRAPH_BREAK -> return cursor + 1
            TokenType.PUNCTUATION -> {
                val boundary =
                    boundaryBeforeForPunctuation(
                        token = token,
                        prevWord = findPreviousTokenWord(tokens, beforeIndex = cursor),
                        nextToken = tokens.getOrNull(cursor + 1),
                    )
                if (boundary != BoundaryBefore.NONE) return cursor + 1
            }
            TokenType.WORD -> Unit
        }
        cursor--
    }
    return lowerBound
}

private fun findPreviousTokenWord(
    tokens: List<Token>,
    beforeIndex: Int,
): Token? {
    var cursor = beforeIndex - 1
    while (cursor >= 0) {
        val token = tokens[cursor]
        if (token.type == TokenType.WORD) return token
        cursor--
    }
    return null
}

private const val START_CONTEXT_TOKEN_LIMIT = 240
