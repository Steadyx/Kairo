@file:Suppress("MagicNumber", "MatchingDeclarationName")

package com.kairo.reader.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kairo.reader.R
import com.kairo.reader.core.model.HighlightColor
import com.kairo.reader.core.model.ReaderTheme
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.UserPreferences
import com.kairo.reader.ui.reader.readerSpanColor
import com.kairo.reader.ui.rsvp.OrpAlignedText
import com.kairo.reader.ui.rsvp.OrpTextLayout
import com.kairo.reader.ui.rsvp.OrpTypography
import com.kairo.reader.ui.rsvp.rememberRsvpTextColors
import com.kairo.reader.ui.rsvp.resolveFontWeight
import com.kairo.reader.ui.saved.displayColor
import com.kairo.reader.ui.theme.colorContrast
import com.kairo.reader.ui.theme.composeFontFamily
import com.kairo.reader.ui.theme.readingColor

internal enum class ThemePreviewKind(val label: Int) {
    READER(R.string.theme_font_reader),
    RSVP(R.string.theme_preview_rsvp),
    INTERFACE(R.string.theme_font_interface),
}

@Composable
internal fun ThemeLivePreview(
    preferences: UserPreferences,
    state: ThemeStudioState,
    kind: ThemePreviewKind,
    onKindChange: (ThemePreviewKind) -> Unit,
    expanded: Boolean,
    onExpand: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().testTag("theme-live-preview").background(scheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp).selectableGroup(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ThemePreviewKind.entries.forEach { item ->
                val selected = item == kind
                Box(
                    Modifier.weight(1f).heightIn(min = 48.dp).selectable(selected, role = Role.Tab) {
                        focus.clearFocus()
                        onKindChange(item)
                    }.testTag("theme-preview-${item.name}"),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        stringResource(item.label),
                        modifier = Modifier.fillMaxWidth()
                            .background(if (selected) scheme.primaryContainer else Color.Transparent, MaterialTheme.shapes.large)
                            .padding(vertical = 8.dp),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (selected) scheme.onPrimaryContainer else scheme.onBackground
                    )
                }
            }
            IconButton(onClick = {
                focus.clearFocus()
                onExpand()
            }) {
                Icon(
                    if (expanded) Icons.Outlined.FullscreenExit else Icons.Outlined.Fullscreen,
                    stringResource(if (expanded) R.string.theme_show_controls else R.string.theme_expand),
                    tint = scheme.onBackground
                )
            }
        }
        key(kind) {
            Column(
                Modifier.fillMaxSize().graphicsLayer().drawBehind { drawRect(state.previewScheme.background) }
                    .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
            ) {
                when (kind) {
                    ThemePreviewKind.READER -> ThemeReaderPreview(preferences, state, expanded)
                    ThemePreviewKind.RSVP -> ThemeRsvpPreview(preferences, state)
                    ThemePreviewKind.INTERFACE -> ThemeInterfacePreview(state)
                }
            }
        }
    }
}

@Composable
internal fun ThemeContrast(preferences: UserPreferences) {
    var showContrast by rememberSaveable { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val body = readingColor(scheme.onBackground.copy(alpha = preferences.readerTextBrightness))
    val ratio = colorContrast(body.compositeOver(scheme.background), scheme.background)
    TextButton(onClick = { showContrast = true }) {
        Column {
            Text(stringResource(R.string.theme_contrast_aa), style = MaterialTheme.typography.labelMedium)
            Text(stringResource(R.string.theme_ratio, ratio), style = MaterialTheme.typography.labelSmall)
        }
    }
    if (showContrast) {
        AlertDialog(
            onDismissRequest = { showContrast = false },
            title = { Text(stringResource(R.string.theme_contrast_aa)) },
            text = { Text(stringResource(R.string.theme_reading_contrast_help)) },
            confirmButton = { TextButton(onClick = { showContrast = false }) { Text(stringResource(R.string.theme_done)) } },
        )
    }
}

@Composable
private fun ThemeReaderPreview(preferences: UserPreferences, state: ThemeStudioState, expanded: Boolean) {
    val design = state.draft.design
    val scheme = state.previewScheme
    val requested = scheme.onBackground.copy(alpha = preferences.readerTextBrightness)
    val body = readingColor(requested, scheme.background, design.theme == ReaderTheme.CUSTOM)
    val highlight = HighlightColor.YELLOW.displayColor().copy(alpha = 0.18f)
    val highlightedText = if (design.theme == ReaderTheme.CUSTOM) readerSpanColor(body, scheme.background, listOf(highlight)) else body
    Text(
        stringResource(R.string.theme_live_sample),
        style = MaterialTheme.typography.headlineLarge,
        fontFamily = design.readerFont.composeFontFamily(),
        color = scheme.primary
    )
    val sample = buildAnnotatedString {
        append(stringResource(R.string.theme_preview_paragraph))
        append("\n\n")
        withStyle(SpanStyle(background = highlight, color = highlightedText)) { append(stringResource(R.string.theme_preview_highlight)) }
        append(" ")
        append(stringResource(R.string.theme_preview_continuation))
        if (expanded) {
            append("\n\n")
            append(stringResource(R.string.theme_preview_ending))
        }
        append("\n")
        withStyle(SpanStyle(color = scheme.tertiary, textDecoration = TextDecoration.Underline)) {
            append(stringResource(R.string.theme_preview_link))
        }
    }
    Text(
        sample,
        fontFamily = design.readerFont.composeFontFamily(),
        fontSize = preferences.readerFontSizeSp.sp,
        lineHeight = (preferences.readerFontSizeSp * 1.5f).sp,
        color = body,
        modifier = Modifier.testTag("theme-reader-sample")
    )
}

@Composable
private fun ThemeRsvpPreview(preferences: UserPreferences, state: ThemeStudioState) {
    val design = state.draft.design
    val scheme = state.previewScheme
    val sample = stringResource(R.string.theme_preview_word)
    val config = preferences.rsvpConfig
    Column(Modifier.fillMaxWidth().heightIn(min = 112.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.theme_preview_paused), style = MaterialTheme.typography.labelSmall, color = scheme.onBackground)
        OrpAlignedText(
            tokens = listOf(
                Token(
                    sample,
                    TokenType.WORD,
                    orpIndex = (sample.length / ORP_PREVIEW_PIVOT_DIVISOR).coerceAtMost(sample.lastIndex),
                    isSubwordChunk = true,
                    highlightStart = (sample.length / WORD_PART_PREVIEW_START_DIVISOR).coerceAtMost(sample.lastIndex),
                    highlightEndExclusive = sample.length,
                )
            ),
            typography = OrpTypography(
                preferences.rsvpFontSizeSp,
                design.timedFont.composeFontFamily(),
                resolveFontWeight(preferences.rsvpFontWeight)
            ),
            colors = rememberRsvpTextColors(preferences.rsvpTextBrightness, config, scheme, design.theme == ReaderTheme.CUSTOM),
            layout = OrpTextLayout(
                0f,
                false,
                false,
                false,
                false,
                config.orpGuideEnabled,
                config.orpHighlightEnabled,
                config.orpGuideThickness.toFloat()
            ),
        )
    }
}

@Composable
private fun ThemeInterfacePreview(state: ThemeStudioState) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BasicText(
            stringResource(R.string.theme_live_sample),
            style = MaterialTheme.typography.titleLarge,
            color = ColorProducer { state.previewScheme.onBackground }
        )
        BasicText(
            stringResource(R.string.theme_preview_paragraph),
            Modifier.clip(MaterialTheme.shapes.medium).drawBehind { drawRect(state.previewScheme.surfaceContainer) }.padding(12.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = ColorProducer { state.previewScheme.onSurfaceVariant }
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BasicText(
                stringResource(R.string.theme_preview_continue),
                Modifier.clip(CircleShapeForPreview).drawBehind { drawRect(state.previewScheme.primary) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                style = MaterialTheme.typography.labelLarge,
                color = ColorProducer { state.previewScheme.onPrimary }
            )
            BasicText(
                stringResource(R.string.theme_preview_link),
                Modifier.padding(vertical = 10.dp),
                color = ColorProducer { state.previewScheme.tertiary },
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

private val CircleShapeForPreview = RoundedCornerShape(50)
private const val ORP_PREVIEW_PIVOT_DIVISOR = 3
private const val WORD_PART_PREVIEW_START_DIVISOR = 2
