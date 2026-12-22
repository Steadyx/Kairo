package com.kairo.reader.data.rsvp

import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpFrame
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.nearestWordIndex
import com.kairo.reader.core.rsvp.RsvpEngine
import com.kairo.reader.core.rsvp.RsvpGenerationOptions
import com.kairo.reader.core.rsvp.engine.applyPlaybackEffects
import com.kairo.reader.core.rsvp.engine.normalizedForPlayback

// Include the engine’s 240-token context while keeping a deep seek under 1,500 input tokens.
internal const val WINDOW_HISTORY = 256
private const val WINDOW_AHEAD = 1_024
private const val WINDOW_LOOKAHEAD = 128

/** Keep replay history, but never analyze the entire prefix when resuming deep in a book. */
internal fun RsvpEngine.playbackWindow(
    tokens: List<Token>,
    startIndex: Int,
    config: RsvpConfig,
    options: RsvpGenerationOptions,
): RsvpFrameSet {
    val start = tokens.nearestWordIndex(startIndex)
    val offset = (start - WINDOW_HISTORY).coerceAtLeast(0)
    val end = (start + WINDOW_AHEAD + WINDOW_LOOKAHEAD).coerceAtMost(tokens.size)
    val local = tokens.subList(offset, end)
    val normalized = config.normalizedForPlayback()
    val baseConfig = normalized.withoutPlaybackEffects()
    val generated = generateFrames(local, 0, baseConfig, options).toMutableList()
    val localStart = start - offset
    val split = generated.readingUnitAcross(localStart)
    if (split >= 0) splitReadingUnit(generated, split, local, localStart, baseConfig, options)

    // Keep the following word through blink generation so adjacent repeats remain distinct.
    val next = if (end == tokens.size) {
        null
    } else {
        generated.nextWholeWord(localStart + WINDOW_AHEAD)?.plus(offset)
            ?: (end until tokens.size).firstOrNull { tokens[it].type == TokenType.WORD }
    }
    val timing = if (next == null) normalized else normalized.copy(endDelayMs = 0L, rampDownFrames = 0)
    applyPlaybackEffects(generated, timing, generated.indexOfFirst { it.originalTokenIndex == localStart })
    val frames = buildList {
        for (frame in generated) {
            if (next != null && frame.originalTokenIndex + offset >= next) break
            val absolute = frame.inChapter(offset)
            // A punctuation run can extend past the entire lookahead.
            add(if (absolute.nextOriginalTokenIndex == end) absolute.copy(nextOriginalTokenIndex = next ?: tokens.size) else absolute)
        }
    }
    return RsvpFrameSet(
        frames = frames,
        baseTempoMs = normalized.tempoMsPerWord,
        initialRampStartFrameIndex = frames.indexOfFirst { it.originalTokenIndex == start }.coerceAtLeast(0),
        nextWindowStart = next,
    )
}

// A phrase can end with the first part of a hyphenated word. Keep its remaining parts here.
private fun List<RsvpFrame>.nextWholeWord(minimum: Int): Int? {
    var coveredUntil = minimum
    for (frame in this) {
        if (frame.originalTokenIndex >= coveredUntil && frame.tokens.any { it.type == TokenType.WORD }) {
            return frame.originalTokenIndex
        }
        coveredUntil = maxOf(coveredUntil, frame.displayOriginalEndExclusive)
    }
    return null
}

internal fun RsvpFrame.inChapter(offset: Int): RsvpFrame {
    if (offset == 0) return this
    return copy(
        originalTokenIndex = originalTokenIndex + offset,
        nextOriginalTokenIndex = nextOriginalTokenIndex + offset,
        displayOriginalStartIndex = displayOriginalStartIndex + offset,
        displayOriginalEndExclusive = displayOriginalEndExclusive + offset,
        phraseStartTokenIndex = phraseStartTokenIndex?.plus(offset),
        phraseEndTokenIndexExclusive = phraseEndTokenIndexExclusive?.plus(offset),
    )
}
