package com.kairo.reader.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kairo.reader.R
import com.kairo.reader.core.rsvp.RsvpEffectivePace
import com.kairo.reader.core.rsvp.applyRsvpRhythmChoices

@Composable
fun RsvpSettingsContent(
    state: RsvpSettingsState,
    actions: RsvpSettingsActions,
) {
    val effectiveConfig = remember(state.config, state.tempoMsPerWord) {
        state.config.withLiveTempo(state.tempoMsPerWord)
    }
    RsvpProfileSelector(
        selectedProfileId = state.selectedProfileId,
        customProfiles = state.customProfiles,
        config = effectiveConfig,
        profileComparisonConfig = state.profileComparisonConfig,
        onSelectProfile = actions.onSelectProfile,
        onSaveCustomProfile = actions.onSaveCustomProfile,
        onDeleteCustomProfile = actions.onDeleteCustomProfile,
    )

    val estimatedWpm =
        remember(effectiveConfig, state.estimatedWpmOverride) {
            state.estimatedWpmOverride ?: RsvpEffectivePace.estimateWpm(effectiveConfig)
        }
    val estimatedText =
        if (estimatedWpm > 0) {
            stringResource(R.string.rsvp_estimated_pace, estimatedWpm)
        } else {
            stringResource(R.string.rsvp_estimating_pace)
        }
    RsvpRhythmPreviewControls(state, effectiveConfig, estimatedText)

    val target = LocalSettingsSearchTarget.current
    var advanced by rememberSaveable(target?.id) { mutableStateOf(target?.advanced == true) }
    val tabs = listOf(R.string.rsvp_quick_tune_title, R.string.settings_advanced_title)
    val selected = if (advanced) 1 else 0
    SecondaryTabRow(selectedTabIndex = selected) {
        tabs.forEachIndexed { index, title ->
            Tab(selected = index == selected, onClick = { advanced = index == 1 }) {
                Box(Modifier.heightIn(min = 48.dp).padding(8.dp), contentAlignment = Alignment.Center) {
                    Text(stringResource(title), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                }
            }
        }
    }

    val sections = rememberSaveableStateHolder()
    sections.SaveableStateProvider(advanced) {
        if (advanced) {
            RsvpAdvancedSettingsContent(state, actions)
        } else {
            RsvpEverydaySettings(state, actions)
        }
    }
}

@Composable
private fun RsvpEverydaySettings(state: RsvpSettingsState, actions: RsvpSettingsActions) {
    RsvpReadingBasics(state, actions)
    var showRhythm by rememberSaveable { mutableStateOf(false) }
    SettingsNavRow(
        title = stringResource(R.string.rsvp_rhythm_calibration_title),
        subtitle = stringResource(R.string.rsvp_rhythm_subtitle),
        icon = Icons.Default.Tune,
        presentation = SettingsNavRowPresentation.PROMINENT,
        onClick = { showRhythm = true },
    )
    if (showRhythm) {
        RsvpRhythmDialog(
            state = state,
            onApply = { choices ->
                actions.onConfigChange { current -> applyRsvpRhythmChoices(current, choices) }
                showRhythm = false
            },
            onDismiss = { showRhythm = false },
        )
    }

    RsvpReadingAids(state.config, actions)
    RsvpDisplaySettings(state, actions)
}
