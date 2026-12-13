@file:Suppress("LongMethod")

package com.kairo.reader.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kairo.reader.R
import com.kairo.reader.core.model.ReaderTheme
import com.kairo.reader.core.model.SavedTheme
import com.kairo.reader.core.model.ThemeDesign
import com.kairo.reader.core.model.UserPreferences
import com.kairo.reader.core.model.themeDesign
import com.kairo.reader.ui.theme.LocalThemePreview
import java.io.IOException
import kotlinx.coroutines.launch

@Composable
fun ThemeSettingsScreen(
    preferences: UserPreferences,
    onApply: suspend (ThemeDesign, List<SavedTheme>) -> Unit,
    onBack: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val applied = ThemeStudioDraft(preferences.themeDesign(), preferences.savedThemes)
    val state = rememberSaveable(saver = ThemeStudioState.Saver) { ThemeStudioState(applied) }
    val design = state.draft.design
    val preview = LocalThemePreview.current
    SideEffect { preview.value = design }
    DisposableEffect(preview) { onDispose { preview.value = null } }

    var validColor by rememberSaveable(state.revision) { mutableStateOf(true) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    var saveFailed by rememberSaveable { mutableStateOf(false) }
    val dirty = state.draft != applied
    val back = {
        if (!state.locked) {
            if (dirty || !validColor) confirmDiscard = true else onBack()
        }
    }
    BackHandler(onBack = back)
    val scope = rememberCoroutineScope()
    val searchTarget = LocalSettingsSearchTarget.current
    var section by rememberSaveable {
        mutableStateOf(
            when {
                searchTarget?.id == "theme.fonts" -> ThemeStudioSection.FONTS
                searchTarget?.id == "theme.custom" || design.theme == ReaderTheme.CUSTOM -> ThemeStudioSection.COLOURS
                else -> ThemeStudioSection.PALETTES
            }
        )
    }
    SettingsScaffold(
        title = stringResource(R.string.theme_settings_title),
        onBack = back,
        maxContentWidth = 1040.dp
    ) { modifier ->
        Column(modifier.fillMaxSize()) {
            ThemeStudioWorkspace(
                modifier = Modifier.weight(1f),
                section = section,
                state = state,
                onSectionChange = {
                    focus.clearFocus()
                    state.endEdit()
                    section = it
                },
                preview = {
                    ThemeLivePreview(preferences, design)
                },
            ) { currentDraft ->
                val design = currentDraft.design
                when (section) {
                    ThemeStudioSection.PALETTES -> {
                        ThemePresetSelector(design.theme, design.custom) {
                            state.design(design.copy(theme = it), resetEditor = true)
                        }
                        ThemeLibrary(state, validColor, onSelect = { section = ThemeStudioSection.COLOURS })
                    }
                    ThemeStudioSection.COLOURS -> ThemeColourTools(state, validColor) { validColor = it }
                    ThemeStudioSection.FONTS -> {
                        ThemeFontSelector(stringResource(R.string.theme_font_reader), design.readerFont) {
                            state.design(design.copy(readerFont = it))
                        }
                        ThemeFontSelector(stringResource(R.string.theme_font_interface), design.interfaceFont) {
                            state.design(design.copy(interfaceFont = it))
                        }
                        ThemeFontSelector(stringResource(R.string.theme_font_timed), design.timedFont) {
                            state.design(design.copy(timedFont = it))
                        }
                    }
                }
            }
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    if (saveFailed) Text(stringResource(R.string.theme_save_error))
                    if (!validColor && section != ThemeStudioSection.COLOURS) {
                        TextButton(onClick = { section = ThemeStudioSection.COLOURS }) { Text(stringResource(R.string.theme_hex_error)) }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        ThemeHistoryActions(state, onRevert = { state.reset(applied) })
                        Button(
                            onClick = {
                                state.endEdit()
                                state.locked = true
                                saveFailed = false
                                val snapshot = state.draft
                                scope.launch {
                                    try {
                                        onApply(snapshot.design, snapshot.saved)
                                        onBack()
                                    } catch (_: IOException) {
                                        saveFailed = true
                                    } finally {
                                        state.locked = false
                                    }
                                }
                            },
                            enabled = validColor && !state.locked,
                        ) { Text(stringResource(if (state.locked) R.string.theme_saving else R.string.theme_apply)) }
                    }
                }
            }
        }
    }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text(stringResource(R.string.theme_discard_title)) },
            text = { Text(stringResource(R.string.theme_discard_body)) },
            confirmButton = { TextButton(onClick = onBack) { Text(stringResource(R.string.theme_discard)) } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.theme_keep_editing)) } },
        )
    }
}
