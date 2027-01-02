package com.kairo.reader.ui.rsvp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.kairo.reader.R
import com.kairo.reader.ui.theme.readingColor
import kotlin.math.roundToInt

internal data class RsvpContextWindow(val startIndex: Int, val endExclusive: Int, val focusStartIndex: Int, val focusEndExclusive: Int,)

internal data class RsvpReadingContext(
    val precedingCues: List<AnnotatedString>,
    val pausedPhrase: AnnotatedString,
    val followingCues: List<AnnotatedString> = emptyList(),
)

internal data class RsvpSentenceTickerContent(
    val text: AnnotatedString,
    val pivotPosition: Int,
    val focusStart: Int,
    val focusEndExclusive: Int,
    val displayedFocusStart: Int,
    val displayedFocusEndExclusive: Int,
)

internal data class ContextTickerFocusAlignment(val startOffset: Int, val endExclusiveOffset: Int, val pivotOffset: Int,)

/** Keep the focus fixed. Fuller context occupies available space only while paused. */
@Composable
internal fun RsvpContextStage(
    verticalBias: Float,
    modifier: Modifier = Modifier,
    controlsHeightPx: Int = 0,
    inAside: Boolean = false,
    articleLabel: String? = null,
    pausedContext: @Composable () -> Unit = {},
    focus: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier.fillMaxSize().clipToBounds(),
        content = {
            Box(Modifier.fillMaxWidth().clipToBounds().testTag("rsvp-focus-row")) { focus() }
            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp).clipToBounds().testTag("rsvp-paused-context")) {
                pausedContext()
            }
            if (inAside) {
                RsvpContextLabel(stringResource(R.string.reader_aside))
            } else if (articleLabel != null) {
                RsvpContextLabel(articleLabel)
            }
        },
    ) { measurables, constraints ->
        val focusRow = measurables[0].measure(constraints.copy(minHeight = 0))
        val gap = CONTEXT_ROW_GAP.roundToPx()
        val available = (constraints.maxHeight - controlsHeightPx).coerceAtLeast(0)
        val focusY = resolveFocusTop(
            viewport = constraints.maxHeight,
            controls = controlsHeightPx,
            word = focusRow.height,
            bias = verticalBias,
            clearance = CONTROLS_ORP_CLEARANCE.roundToPx(),
        )
        val wordBottom = focusY + focusRow.height
        var above = (focusY - gap).coerceAtLeast(0)
        var below = (available - wordBottom - gap).coerceAtLeast(0)
        val label = measurables.getOrNull(2)?.measure(constraints.copy(minHeight = 0, minWidth = 0))
        val labelAbove = label != null && (above >= label.height + TOP_BAR_PADDING.roundToPx() || above >= below)
        val labelSpace = label?.let { it.height + gap } ?: 0
        if (labelAbove) above = (above - labelSpace).coerceAtLeast(0) else below = (below - labelSpace).coerceAtLeast(0)
        val panel = measurables[1].measure(constraints.copy(minHeight = 0, maxHeight = maxOf(above, below)))
        layout(constraints.maxWidth, constraints.maxHeight) {
            focusRow.placeRelative(0, focusY)
            label?.placeRelative(
                (constraints.maxWidth - label.width) / 2,
                if (labelAbove) focusY - labelSpace else wordBottom + gap,
            )
            if (panel.height <= below) {
                panel.placeRelative(0, available - below)
            } else if (panel.height <= above) {
                panel.placeRelative(0, above - panel.height)
            }
        }
    }
}

@Composable
internal fun RsvpContextLabel(label: String) {
    val accent = readingColor(MaterialTheme.colorScheme.primary)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.width(24.dp), color = accent)
        Text(label, color = accent, style = MaterialTheme.typography.labelLarge)
        HorizontalDivider(Modifier.width(24.dp), color = accent)
    }
}

private val CONTEXT_ROW_GAP = 16.dp

// Keep the reading position unless the measured pause panel would cover it.
internal fun resolveFocusTop(viewport: Int, controls: Int, word: Int, bias: Float, clearance: Int): Int {
    val desired = ((viewport - word) * ((bias.coerceIn(VERTICAL_BIAS_MIN, VERTICAL_BIAS_MAX) + 1f) / 2f)).roundToInt()
    val bottom = if (controls > 0) viewport - controls - clearance else viewport
    return desired.coerceIn(0, (bottom - word).coerceAtLeast(0))
}
