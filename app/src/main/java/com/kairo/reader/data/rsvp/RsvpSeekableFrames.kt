package com.kairo.reader.data.rsvp

import com.kairo.reader.core.model.BlinkMode
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpFrame
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.nearestWordIndex
import com.kairo.reader.core.rsvp.RsvpEngine
import com.kairo.reader.core.rsvp.RsvpGenerationOptions
import com.kairo.reader.core.rsvp.engine.MIN_FRAME_MS
import com.kairo.reader.core.rsvp.engine.applyPlaybackEffects
import com.kairo.reader.core.rsvp.engine.normalizedForPlayback

/** Keep the cached chapter intact except for a reading unit bisected by the requested start. */
internal fun buildSeekableFrameSet(
    tokens: List<Token>,
    base: RsvpFrameSet,
    config: RsvpConfig,
    startIndex: Int,
    engine: RsvpEngine,
    options: RsvpGenerationOptions,
): RsvpFrameSet {
    if (base.frames.isEmpty() || tokens.isEmpty()) return base
    val start = tokens.nearestWordIndex(startIndex.coerceIn(tokens.indices))
    val index = base.frameIndexMap.alignFrameIndex(start, frameCount = base.frames.size)
    val boundary = base.frames[index]
    val normalized = config.normalizedForPlayback()
    val split = boundary.originalTokenIndex < start && boundary.displayOriginalEndExclusive > start
    if (!split) return base.withSeekEffects(normalized, start, index)

    val frames = base.frames.toMutableList()
    // Only rebuild the two sides of this one unit. Re-generating the whole remaining chapter
    // would make rotation/settings changes expensive when starting inside a grouped phrase.
    val splitConfig = normalized.withoutPlaybackEffects()
    val before = engine.generateFrames(
        tokens.subList(0, start),
        boundary.originalTokenIndex,
        splitConfig,
        options,
    )
    val after = engine.generateFrames(
        tokens.subList(0, boundary.nextOriginalTokenIndex.coerceAtMost(tokens.size)),
        start,
        splitConfig,
        options,
    )
    frames.removeAt(index)
    frames.addAll(index, before + after)
    val startFrameIndex = frames.indexOfFirst { it.originalTokenIndex >= start }.coerceAtLeast(0)
    applyPlaybackEffects(frames, normalized, startFrameIndex = startFrameIndex)
    return seekableFrameSetWithNewIndex(frames, normalized, start)
}

private fun RsvpFrameSet.withSeekEffects(config: RsvpConfig, start: Int, alignedIndex: Int): RsvpFrameSet {
    val effectStart = frameIndexMap.firstFrameAt(start)
        ?: frames.indexOfFirst { it.originalTokenIndex >= start }.coerceAtLeast(0)
    val floorsMet = frames[effectStart].durationMs >= MIN_FRAME_MS && frames.last().durationMs >= MIN_FRAME_MS
    if (config.playbackEffectsDisabled() && floorsMet) {
        return copy(baseTempoMs = config.tempoMsPerWord, initialRampStartFrameIndex = alignedIndex)
    }
    val playback = frames.toMutableList()
    applyPlaybackEffects(playback, config, effectStart, frameIndexMap.sourceWordProgress)
    // Ramps and delays only replace durations; blink separation can insert frames, never remove them.
    return if (playback.size == frames.size) {
        copy(frames = playback, baseTempoMs = config.tempoMsPerWord, initialRampStartFrameIndex = alignedIndex)
    } else {
        seekableFrameSetWithNewIndex(playback, config, start)
    }
}

private fun RsvpConfig.playbackEffectsDisabled(): Boolean =
    blinkMode == BlinkMode.OFF && rampUpFrames == 0 && rampDownFrames == 0 && startDelayMs == 0L && endDelayMs == 0L

private fun seekableFrameSetWithNewIndex(
    frames: List<RsvpFrame>,
    normalized: RsvpConfig,
    start: Int,
): RsvpFrameSet {
    val indexMap = RsvpFrameIndexMap.from(frames)
    return RsvpFrameSet(
        frames = frames,
        baseTempoMs = normalized.tempoMsPerWord,
        frameIndexMap = indexMap,
        initialRampStartFrameIndex = indexMap.alignFrameIndex(start, frameCount = frames.size),
    )
}
