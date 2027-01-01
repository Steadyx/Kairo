@file:Suppress("FunctionNaming")

package com.kairo.reader.ui.rsvp

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kairo.reader.R

private const val LARGE_FONT_SCALE = 1.4f

/** [controlsModifier] targets the tutorial-highlighted playback row inside the controls panel. */
@Suppress("ModifierParameter")
@Composable
internal fun BoxScope.RsvpBottomControls(
    context: RsvpUiContext,
    speedIndicatorText: String,
    onHeightChanged: (Int) -> Unit,
    controlsModifier: Modifier = Modifier,
) {
    val runtime = context.runtime
    AnimatedVisibility(
        visible = runtime.controlsVisible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().onSizeChanged { onHeightChanged(it.height) }
                .navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val wide = maxWidth >= 540.dp && maxWidth > maxHeight
            val compact = wide || maxHeight < 620.dp || LocalDensity.current.fontScale > LARGE_FONT_SCALE
            val panel = Modifier.widthIn(max = if (wide) 880.dp else 600.dp).fillMaxWidth()
                .clip(MaterialTheme.shapes.extraLarge)
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .padding(horizontal = if (compact) 16.dp else 20.dp, vertical = if (compact) 8.dp else 14.dp)
            val preview = if (shouldShowPausePreview(
                    isPlaying = runtime.isPlaying,
                    showControls = runtime.showControls,
                    showQuickSettings = runtime.showQuickSettings,
                    isExiting = runtime.isExiting,
                )
            ) {
                rememberPausedPreviewContent(context)
            } else {
                null
            }
            if (wide) {
                Row(panel, horizontalArrangement = Arrangement.spacedBy(28.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        RsvpPassage(context, preview, compact = true)
                    }
                    Column(Modifier.weight(1f)) {
                        RsvpTransport(context, speedIndicatorText, compact = true, modifier = controlsModifier)
                    }
                }
            } else {
                Column(panel, verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 18.dp)) {
                    RsvpPassage(context, preview, compact)
                    RsvpTransport(context, speedIndicatorText, compact, controlsModifier)
                }
            }
        }
    }
}

@Composable
private fun RsvpPassage(context: RsvpUiContext, preview: AnnotatedString?, compact: Boolean) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.AutoMirrored.Filled.MenuBook, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Text(
            stringResource(R.string.reader_chapter_title, context.state.book.chapterIndex + 1),
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        val replay = stringResource(R.string.rsvp_replay_sentence)
        if (LocalDensity.current.fontScale > LARGE_FONT_SCALE) {
            IconButton(onClick = { replaySentence(context) }) {
                Icon(Icons.Default.Replay, replay, tint = MaterialTheme.colorScheme.primary)
            }
        } else {
            TextButton(onClick = { replaySentence(context) }) {
                Icon(Icons.Default.Replay, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(replay)
            }
        }
    }
    if (preview != null) {
        RsvpPausePreviewContextText(preview, context, compact)
    }
}

@Composable
private fun rememberPausedPreviewContent(context: RsvpUiContext): AnnotatedString? {
    if (context.presentationMode != ReadingPresentationMode.RSVP) return null
    val source = context.state.book.tokens
    if (source.isEmpty()) return null
    val frame = context.frameState.frames.getOrNull(context.runtime.frameIndex)
    val note = remember(source, frame) { frame?.linkedAsideContext(source) }
    val tokens = note?.first ?: source
    val index = note?.second?.originalTokenIndex ?: currentResumePoint(context).tokenIndex
    val colors = MaterialTheme.colorScheme
    return remember(tokens, index, colors) {
        val paragraph = resolveRsvpParagraph(tokens, index) ?: return@remember null
        buildRsvpParagraphAnnotatedText(
            paragraph = paragraph,
            highlightIndex = index,
            highlightStyle = SpanStyle(
                color = colors.onPrimaryContainer,
                fontWeight = FontWeight.SemiBold,
                background = colors.primaryContainer,
            ),
            highlightWindowFraction = PAUSE_PREVIEW_HIGHLIGHT_FRACTION,
        )
    }
}

@Composable
private fun RsvpPausePreviewContextText(text: AnnotatedString, context: RsvpUiContext, compact: Boolean) {
    val runtime = context.runtime
    val size = (runtime.currentFontSizeSp * PAUSE_PREVIEW_FONT_SCALE)
        .coerceIn(MIN_PAUSE_PREVIEW_FONT_SIZE_SP, MAX_PAUSE_PREVIEW_FONT_SIZE_SP)
    val style = MaterialTheme.typography.bodyLarge.copy(
        fontSize = size.sp,
        lineHeight = (size * PAUSE_PREVIEW_LINE_HEIGHT_MULTIPLIER).sp,
        fontFamily = resolveFontFamily(runtime.currentFontFamily),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val lines = if (compact) PAUSE_PREVIEW_COMPACT_LINES else PAUSE_PREVIEW_LINES
        // Measure in the selected font. A fixed word count can clip the highlighted word on narrow screens.
        val layout = measurer.measure(text, style, constraints = constraints.copy(minHeight = 0))
        val focusLine = layout.getLineForOffset(text.spanStyles.firstOrNull()?.start ?: 0)
        val first = (focusLine - (lines - 1) / 2).coerceIn(0, (layout.lineCount - lines).coerceAtLeast(0))
        val last = (first + lines - 1).coerceAtMost(layout.lineCount - 1)
        Text(
            text.subSequence(layout.getLineStart(first), layout.getLineEnd(last, visibleEnd = true)),
            style = style,
            modifier = Modifier.fillMaxWidth().testTag("rsvp-pause-preview"),
        )
    }
}

internal fun shouldShowPausePreview(
    isPlaying: Boolean,
    showControls: Boolean,
    showQuickSettings: Boolean,
    isExiting: Boolean,
): Boolean =
    !isExiting &&
        !isPlaying &&
        showControls &&
        !showQuickSettings

@Composable
private fun RsvpTransport(
    context: RsvpUiContext,
    speedText: String,
    compact: Boolean,
    modifier: Modifier,
) {
    val progress = rememberRsvpProgress(context)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
    ) {
        LinearProgressIndicator(
            progress = { progress.fraction },
            modifier = Modifier.fillMaxWidth().height(5.dp),
            color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RsvpReadout(
                label = stringResource(R.string.rsvp_playback_position_label),
                value = stringResource(R.string.rsvp_frame_progress, progress.currentWord, progress.totalWords),
                modifier = Modifier.weight(1f),
                alignment = Alignment.Start,
            )
            RsvpReadout(
                label = stringResource(R.string.rsvp_playback_speed_label),
                value = speedText,
                modifier = Modifier.weight(1f),
                alignment = Alignment.End,
            )
        }
        RsvpPlaybackControlsRow(context, modifier = modifier, compact = compact)
        Text(
            stringResource(R.string.rsvp_tap_to_resume),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun RsvpReadout(label: String, value: String, modifier: Modifier, alignment: Alignment.Horizontal) {
    Column(modifier, horizontalAlignment = alignment) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = if (alignment == Alignment.End) TextAlign.End else TextAlign.Start,
        )
    }
}

@Composable
private fun RsvpPlaybackControlsRow(
    context: RsvpUiContext,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val runtime = context.runtime
    val rowSpacing = if (compact) 12.dp else 24.dp
    val skipIconSize = if (compact) 28.dp else SKIP_ICON_SIZE
    val playButtonSize = if (compact) 56.dp else 72.dp
    val playIconSize = if (compact) 30.dp else 40.dp

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(rowSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilledTonalIconButton(modifier = Modifier.size(48.dp), onClick = {
            replayPreviousPhrase(context)
        }) {
            Icon(
                Icons.Default.SkipPrevious,
                contentDescription = stringResource(R.string.content_desc_replay_phrase),
                modifier = Modifier.size(skipIconSize),
            )
        }

        FilledIconButton(
            onClick = {
                if (runtime.isPlaying) {
                    runtime.isPlaying = false
                } else if (!runtime.completed) {
                    runtime.showControls = false
                    resumePlayback(runtime)
                }
                context.haptics.onFrameStep()
            },
            modifier = Modifier.size(playButtonSize),
            shape = CircleShape,
        ) {
            Icon(
                if (runtime.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                contentDescription =
                stringResource(
                    if (runtime.isPlaying) {
                        R.string.content_desc_pause
                    } else {
                        R.string.content_desc_play
                    },
                ),
                modifier = Modifier.size(playIconSize),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }

        FilledTonalIconButton(modifier = Modifier.size(48.dp), onClick = {
            advanceFrame(context)
            context.haptics.onFrameStep()
        }) {
            Icon(
                Icons.Default.SkipNext,
                contentDescription = stringResource(R.string.content_desc_next),
                modifier = Modifier.size(skipIconSize),
            )
        }
    }
}
