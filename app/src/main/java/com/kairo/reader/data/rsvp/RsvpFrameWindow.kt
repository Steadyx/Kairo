package com.kairo.reader.data.rsvp

import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpFrame
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.nearestWordIndex
import com.kairo.reader.core.rsvp.RsvpEngine
import com.kairo.reader.core.rsvp.RsvpGenerationOptions
import com.kairo.reader.core.rsvp.engine.normalizedForPlayback

internal const val WINDOW_HISTORY = 512
private const val WINDOW_AHEAD = 2_048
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
    val baseConfig = config.normalizedForPlayback().withoutPlaybackEffects()
    val generated = generateFrames(local, 0, baseConfig, options)
    // Hand off at a whole reading unit. Keep intervening paragraph pauses and all parts of split words.
    val cut = if (end == tokens.size) {
        -1
    } else {
        generated.indices.firstOrNull { index ->
            val frame = generated[index]
            frame.originalTokenIndex >= start - offset + WINDOW_AHEAD &&
                frame.originalTokenIndex != generated.getOrNull(index - 1)?.originalTokenIndex &&
                frame.tokens.any { it.type == TokenType.WORD }
        } ?: -1
    }
    val next = if (cut >= 0) {
        offset + generated[cut].originalTokenIndex
    } else {
        (end until tokens.size).firstOrNull { tokens[it].type == TokenType.WORD }
    }
    val base = RsvpFrameSet(if (cut >= 0) generated.subList(0, cut) else generated, baseConfig.tempoMsPerWord)
    val playback = buildSeekableFrameSet(
        local,
        base,
        if (next == null) config else config.copy(endDelayMs = 0L, rampDownFrames = 0),
        start - offset,
        this,
        options,
    )
    return RsvpFrameSet(
        frames = playback.frames.map { it.inChapter(offset) },
        baseTempoMs = playback.baseTempoMs,
        initialRampStartFrameIndex = playback.initialRampStartFrameIndex,
        nextWindowStart = next,
    )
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
