package com.kairo.reader.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kairo.reader.R
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpFrame
import com.kairo.reader.core.model.prefersOrpWindowing
import com.kairo.reader.core.rsvp.ComprehensionRsvpEngine
import com.kairo.reader.core.rsvp.RsvpGenerationOptions
import com.kairo.reader.core.rsvp.RsvpRhythmAspect
import com.kairo.reader.core.rsvp.RsvpRhythmChoice
import com.kairo.reader.core.rsvp.applyRsvpRhythmChoices
import com.kairo.reader.core.rsvp.savedRhythmChoice
import com.kairo.reader.core.rsvp.scaledFrameDurationMs
import com.kairo.reader.core.tokenization.TokenizerRegistry
import com.kairo.reader.ui.rsvp.DEFAULT_SEPARATION_REFRESH_RATE
import com.kairo.reader.ui.rsvp.ORP_LOCK_PIVOT_WORDS
import com.kairo.reader.ui.rsvp.OrpAlignedText
import com.kairo.reader.ui.rsvp.OrpTextLayout
import com.kairo.reader.ui.rsvp.OrpTypography
import com.kairo.reader.ui.rsvp.awaitWordSeparationPulse
import com.kairo.reader.ui.rsvp.rememberRsvpTextColors
import com.kairo.reader.ui.rsvp.resolveFontWeight
import com.kairo.reader.ui.rsvp.resolveRsvpDisplayFrame
import com.kairo.reader.ui.rsvp.wordSeparationAlpha
import com.kairo.reader.ui.theme.composeFontFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun RsvpRhythmDialog(
    state: RsvpSettingsState,
    onApply: (List<RsvpRhythmChoice>) -> Unit,
    onDismiss: () -> Unit,
) {
    var draftNames by rememberSaveable { mutableStateOf(List(RsvpRhythmAspect.entries.size) { RsvpRhythmChoice.KEEP.name }) }
    val choices = RsvpRhythmAspect.entries.map { aspect ->
        draftNames.getOrNull(aspect.ordinal)?.let(RsvpRhythmChoice::valueOf) ?: RsvpRhythmChoice.KEEP
    }
    val baseConfig = state.config.withLiveTempo(state.tempoMsPerWord)
    val config = applyRsvpRhythmChoices(baseConfig, choices)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.rsvp_rhythm_calibration_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.rsvp_rhythm_instructions), style = MaterialTheme.typography.bodySmall)
                RsvpRhythmAspect.entries.forEach { aspect ->
                    val saved = remember(state.config, aspect) { savedRhythmChoice(state.config, aspect) }
                    RsvpRhythmChoiceRow(aspect, saved, choices[aspect.ordinal]) { choice ->
                        val edit = if (choice == saved) RsvpRhythmChoice.KEEP else choice
                        draftNames = choices.mapIndexed { index, current -> (if (index == aspect.ordinal) edit else current).name }
                    }
                }
                RsvpRhythmPreviewControls(state, config)
            }
        },
        confirmButton = {
            Button(enabled = config != baseConfig, onClick = { onApply(choices) }) { Text(stringResource(R.string.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

@Composable
private fun RsvpRhythmChoiceRow(
    aspect: RsvpRhythmAspect,
    saved: RsvpRhythmChoice,
    draft: RsvpRhythmChoice,
    onChoose: (RsvpRhythmChoice) -> Unit,
) {
    val selected = if (draft == RsvpRhythmChoice.KEEP) saved else draft
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(aspectTitle(aspect)), style = MaterialTheme.typography.titleSmall)
        Text(
            stringResource(aspectDescription(aspect)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in RsvpRhythmChoice.entries) {
                if (choice == RsvpRhythmChoice.KEEP && saved != RsvpRhythmChoice.KEEP) continue
                RsvpChoiceChip(
                    selected = selected == choice,
                    onClick = { onChoose(choice) },
                    label = { Text(stringResource(choiceTitle(aspect, choice))) },
                )
            }
        }
    }
}

@Composable
internal fun RsvpRhythmPreviewControls(
    state: RsvpSettingsState,
    config: RsvpConfig,
    estimatedPace: String? = null,
) {
    var previewVisible by remember { mutableStateOf(false) }
    var playing by remember { mutableStateOf(false) }
    var request by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) playing = false
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    if (previewVisible) {
        Text(
            stringResource(R.string.rsvp_rhythm_preview_caption),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        RsvpRhythmPreview(
            state = state,
            config = config,
            sample = stringResource(R.string.rsvp_rhythm_sample),
            playing = playing,
            request = request,
            onFinished = { playing = false },
        )
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (estimatedPace != null) {
            Text(estimatedPace, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        FilledTonalButton(
            onClick = {
                if (playing) {
                    playing = false
                    previewVisible = false
                } else {
                    previewVisible = true
                    playing = true
                    request++
                }
            },
        ) {
            Icon(if (playing) Icons.Default.Stop else Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(if (playing) R.string.rsvp_rhythm_stop else R.string.rsvp_rhythm_preview))
        }
    }
}

@Composable
private fun RsvpRhythmPreview(
    state: RsvpSettingsState,
    config: RsvpConfig,
    sample: String,
    playing: Boolean,
    request: Int,
    onFinished: () -> Unit,
) {
    var frame by remember { mutableStateOf<RsvpFrame?>(null) }
    var wordAlpha by remember { mutableFloatStateOf(1f) }
    val refreshRate = LocalView.current.display?.refreshRate ?: DEFAULT_SEPARATION_REFRESH_RATE
    var failed by remember { mutableStateOf(false) }
    val sampleLanguage = if (LocalConfiguration.current.locales[0].language == "ar") "ar" else "en"
    LaunchedEffect(playing, request, sample, config, sampleLanguage) {
        if (!playing) return@LaunchedEffect
        frame = null
        failed = false
        try {
            val frames = withContext(Dispatchers.Default) {
                val tokens = TokenizerRegistry.resolve(sampleLanguage).tokenize(Chapter(0, null, "", sample))
                ComprehensionRsvpEngine().generateFrames(tokens, 0, config, RsvpGenerationOptions.fromLanguageTag(sampleLanguage))
            }
            check(frames.isNotEmpty())
            for ((index, next) in frames.withIndex()) {
                frame = resolveRsvpDisplayFrame(frames, index, config.contextAssistMode)
                wordAlpha = wordSeparationAlpha(next, true, config)
                val duration = scaledFrameDurationMs(next, config, config.tempoMsPerWord, 1.0)
                if (next.isWordSeparation) {
                    awaitWordSeparationPulse(duration, refreshRate)
                } else {
                    delay(duration)
                }
            }
            onFinished()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
            onFinished()
        }
    }
    Column(Modifier.fillMaxWidth().heightIn(min = 100.dp), verticalArrangement = Arrangement.Center) {
        val visible = frame
        if (failed) {
            Text(stringResource(R.string.rsvp_rhythm_preview_error), color = MaterialTheme.colorScheme.error)
        } else if (visible != null) {
            OrpAlignedText(
                tokens = visible.tokens,
                typography = OrpTypography(state.fontSizeSp, state.fontFamily.composeFontFamily(), resolveFontWeight(state.fontWeight)),
                colors = rememberRsvpTextColors(state.textBrightness, config),
                layout = OrpTextLayout(
                    horizontalBias = 0f,
                    wordAlpha = if (playing) wordAlpha else 1f,
                    lockPivot = config.enablePhraseChunking && config.maxWordsPerUnit > ORP_LOCK_PIVOT_WORDS,
                    smoothTranslation = false,
                    preferWindowing = config.prefersOrpWindowing(),
                    simplifyPunctuation = false,
                    guideVisible = config.orpGuideEnabled,
                    pivotHighlightVisible = config.orpHighlightEnabled,
                    guideThickness = config.orpGuideThickness.toFloat(),
                ),
            )
        }
    }
}

private fun aspectTitle(aspect: RsvpRhythmAspect): Int = when (aspect) {
    RsvpRhythmAspect.LANDINGS -> R.string.rsvp_rhythm_landings
    RsvpRhythmAspect.VARIATION -> R.string.rsvp_rhythm_variation
    RsvpRhythmAspect.RESTART -> R.string.rsvp_rhythm_restart
}

private fun aspectDescription(aspect: RsvpRhythmAspect): Int = when (aspect) {
    RsvpRhythmAspect.LANDINGS -> R.string.rsvp_rhythm_landings_description
    RsvpRhythmAspect.VARIATION -> R.string.rsvp_rhythm_variation_description
    RsvpRhythmAspect.RESTART -> R.string.rsvp_rhythm_restart_description
}

private fun choiceTitle(aspect: RsvpRhythmAspect, choice: RsvpRhythmChoice): Int = when (choice) {
    RsvpRhythmChoice.KEEP -> R.string.rsvp_profile_custom
    RsvpRhythmChoice.GENTLE -> when (aspect) {
        RsvpRhythmAspect.LANDINGS -> R.string.rsvp_rhythm_light
        RsvpRhythmAspect.VARIATION -> R.string.rsvp_rhythm_subtle
        RsvpRhythmAspect.RESTART -> R.string.rsvp_rhythm_quick
    }
    RsvpRhythmChoice.EXPRESSIVE -> when (aspect) {
        RsvpRhythmAspect.LANDINGS, RsvpRhythmAspect.VARIATION -> R.string.rsvp_rhythm_strong
        RsvpRhythmAspect.RESTART -> R.string.rsvp_rhythm_gradual
    }
}
