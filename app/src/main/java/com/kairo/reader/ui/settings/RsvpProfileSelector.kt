package com.kairo.reader.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kairo.reader.R
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpConfigConstraints
import com.kairo.reader.core.model.RsvpCustomProfile
import com.kairo.reader.core.model.RsvpProfile
import com.kairo.reader.core.model.RsvpProfileIds
import com.kairo.reader.core.model.defaultConfig
import com.kairo.reader.core.model.profileCadenceIdentity
import com.kairo.reader.core.rsvp.MILLISECONDS_PER_MINUTE
import com.kairo.reader.core.rsvp.RsvpSpeedControl.EXTREME_MIN_TEMPO_MS_PER_WORD
import kotlin.math.roundToInt

// The selector is a single modal form; extracting its tightly coupled validation state obscures the flow.
@Suppress("LongMethod")
@Composable
internal fun RsvpProfileSelector(
    selectedProfileId: String,
    customProfiles: List<RsvpCustomProfile>,
    config: RsvpConfig,
    profileComparisonConfig: RsvpConfig,
    onSelectProfile: (String) -> Unit,
    onSaveCustomProfile: (String, RsvpConfig) -> Unit,
    onDeleteCustomProfile: (String) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var showSaveDialog by rememberSaveable { mutableStateOf(false) }
    var saveName by rememberSaveable { mutableStateOf("") }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }

    val selectionState =
        remember(selectedProfileId, customProfiles, profileComparisonConfig) {
            resolveRsvpProfileSelectionState(
                selectedProfileId = selectedProfileId,
                customProfiles = customProfiles,
                profileComparisonConfig = profileComparisonConfig,
            )
        }
    val effectiveSelectedProfileId = selectionState.effectiveSelectedProfileId
    val selectedBuiltIn = selectionState.selectedBuiltIn
    val selectedCustom = selectionState.selectedCustom
    val isCustomSelected =
        effectiveSelectedProfileId == RsvpProfileIds.CUSTOM_UNSAVED || selectedCustom != null
    val isUserProfileSelected = selectedCustom != null

    val selectedLabel =
        when {
            effectiveSelectedProfileId == RsvpProfileIds.CUSTOM_UNSAVED ->
                stringResource(R.string.rsvp_profile_custom)
            selectedBuiltIn != null -> stringResource(rsvpProfileNameRes(selectedBuiltIn))
            selectedCustom != null -> selectedCustom.name
            else -> stringResource(R.string.rsvp_profile_custom)
        }
    val selectedDescription =
        when {
            effectiveSelectedProfileId == RsvpProfileIds.CUSTOM_UNSAVED ->
                stringResource(R.string.rsvp_profile_unsaved_tweaks)
            selectedBuiltIn != null -> stringResource(rsvpProfileDescriptionRes(selectedBuiltIn))
            selectedCustom != null -> stringResource(R.string.rsvp_profile_saved_profile)
            else -> stringResource(R.string.rsvp_profile_unsaved_tweaks)
        }

    val title = stringResource(R.string.rsvp_profile_title)
    Surface(
        onClick = { expanded = true },
        modifier = Modifier.settingsSearchTarget(title).fillMaxWidth(),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, style = MaterialTheme.typography.labelLarge)
                    Text(selectedLabel, style = MaterialTheme.typography.titleLarge)
                }
                Text(selectedDescription, style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.Default.ExpandMore, contentDescription = null)
        }
    }
    if (expanded) {
        val select: (String) -> Unit = { id ->
            expanded = false
            onSelectProfile(id)
        }
        AlertDialog(
            onDismissRequest = { expanded = false },
            title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                    ProfileOption(
                        label = stringResource(R.string.rsvp_profile_custom),
                        description = stringResource(R.string.rsvp_profile_unsaved_tweaks),
                        selected = effectiveSelectedProfileId == RsvpProfileIds.CUSTOM_UNSAVED,
                    ) { select(RsvpProfileIds.CUSTOM_UNSAVED) }
                    customProfiles.forEach { option ->
                        ProfileOption(
                            label = option.name,
                            description = stringResource(R.string.rsvp_profile_saved_profile),
                            selected = option.id == effectiveSelectedProfileId,
                        ) { select(option.id) }
                    }
                    RsvpProfile.entries.forEach { option ->
                        ProfileOption(
                            label = stringResource(rsvpProfileNameRes(option)),
                            description = stringResource(rsvpProfileDescriptionRes(option)),
                            selected = option == selectedBuiltIn,
                        ) { select(RsvpProfileIds.builtIn(option)) }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        expanded = false
                        saveName = selectedCustom?.name.orEmpty()
                        showSaveDialog = true
                    },
                ) {
                    Text(stringResource(if (isCustomSelected) R.string.rsvp_profile_save_as else R.string.rsvp_profile_save_current))
                }
            },
            dismissButton = {
                if (isUserProfileSelected) {
                    TextButton(onClick = {
                        expanded = false
                        showDeleteDialog = true
                    }) {
                        Text(stringResource(R.string.action_delete), color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = { expanded = false }) { Text(stringResource(R.string.action_cancel)) }
            },
        )
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text(stringResource(R.string.rsvp_profile_save_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = saveName,
                        onValueChange = { saveName = it },
                        singleLine = true,
                        label = { Text(stringResource(R.string.rsvp_profile_name_label)) },
                    )
                    Text(
                        stringResource(R.string.rsvp_profile_save_description),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveCustomProfile(saveName, config.asProfileIdentityConfig())
                        showSaveDialog = false
                        saveName = ""
                    },
                    enabled = saveName.trim().isNotEmpty(),
                ) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }

    if (showDeleteDialog && isUserProfileSelected) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text(stringResource(R.string.rsvp_profile_delete_title)) },
            text = {
                Text(
                    stringResource(R.string.rsvp_profile_delete_warning),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteCustomProfile(selectedProfileId)
                        showDeleteDialog = false
                    },
                ) { Text(stringResource(R.string.action_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun ProfileOption(label: String, description: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column {
            Text(label, style = MaterialTheme.typography.titleMedium)
            Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

internal data class RsvpProfileSelectionState(
    val effectiveSelectedProfileId: String,
    val selectedBuiltIn: RsvpProfile?,
    val selectedCustom: RsvpCustomProfile?,
)

internal fun resolveRsvpProfileSelectionState(
    selectedProfileId: String,
    customProfiles: List<RsvpCustomProfile>,
    profileComparisonConfig: RsvpConfig,
): RsvpProfileSelectionState {
    val selectedBuiltIn = RsvpProfileIds.parseBuiltIn(selectedProfileId)
    val selectedCustom = customProfiles.firstOrNull { it.id == selectedProfileId }
    val comparableConfig = profileComparisonConfig.asProfileIdentityConfig()
    val matchesSelectedProfile =
        when {
            selectedProfileId == RsvpProfileIds.CUSTOM_UNSAVED -> false
            selectedBuiltIn != null ->
                selectedBuiltIn.defaultConfig().asProfileIdentityConfig() == comparableConfig
            selectedCustom != null ->
                selectedCustom.config.asProfileIdentityConfig() == comparableConfig
            else -> false
        }
    return if (matchesSelectedProfile) {
        RsvpProfileSelectionState(
            effectiveSelectedProfileId = selectedProfileId,
            selectedBuiltIn = selectedBuiltIn,
            selectedCustom = selectedCustom,
        )
    } else {
        RsvpProfileSelectionState(
            effectiveSelectedProfileId = RsvpProfileIds.CUSTOM_UNSAVED,
            selectedBuiltIn = null,
            selectedCustom = null,
        )
    }
}

internal fun RsvpConfig.withLiveTempo(tempoMsPerWord: Long): RsvpConfig {
    val safeTempoMsPerWord = tempoMsPerWord.coerceAtLeast(EXTREME_MIN_TEMPO_MS_PER_WORD)
    return copy(
        tempoMsPerWord = safeTempoMsPerWord,
        baseWpm =
        (MILLISECONDS_PER_MINUTE / safeTempoMsPerWord.toDouble())
            .roundToInt()
            .coerceAtLeast(1),
    )
}

internal fun RsvpConfig.asProfileIdentityConfig(): RsvpConfig = profileCadenceIdentity()

internal fun percentToMultiplier(
    percent: Float,
    minValue: Double,
    maxValue: Double,
): Double =
    (percent.toDouble() / RsvpConfigConstraints.PERCENT_SCALE).coerceIn(minValue, maxValue)
