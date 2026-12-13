package com.kairo.reader.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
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
    var expanded by rememberSaveable { mutableStateOf(false) }
    var kind by rememberSaveable { mutableStateOf(ThemePreviewKind.READER) }
    val back = {
        when {
            expanded -> expanded = false
            state.locked -> Unit
            state.draft != applied || !validColor -> confirmDiscard = true
            else -> onBack()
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
    val selectSection: (ThemeStudioSection) -> Unit = {
        focus.clearFocus()
        state.endEdit()
        section = it
    }
    Surface(color = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 1120.dp).fillMaxSize()) {
                if (!expanded) {
                    Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = back) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back))
                        }
                        Text(
                            stringResource(R.string.theme_settings_title),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleLarge,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        ThemeHistoryActions(state, onRevert = { state.reset(applied) })
                    }
                }
                ThemeStudioWorkspace(
                    modifier = Modifier.weight(1f),
                    expanded = expanded,
                    section = section,
                    state = state,
                    onSectionChange = selectSection,
                    preview = {
                        ThemeLivePreview(preferences, design, kind, { kind = it }, expanded) {
                            state.endEdit()
                            expanded = !expanded
                        }
                    },
                ) { draft ->
                    when (section) {
                        ThemeStudioSection.PALETTES -> {
                            ThemePresetSelector(draft.design.theme, draft.design.custom) {
                                state.design(draft.design.copy(theme = it), resetEditor = true)
                            }
                            ThemeLibrary(state, validColor, onSelect = { selectSection(ThemeStudioSection.COLOURS) })
                        }
                        ThemeStudioSection.COLOURS -> ThemeColourTools(state, validColor) { validColor = it }
                        ThemeStudioSection.FONTS -> ThemeFonts(state) { kind = it }
                    }
                }
                if (!expanded) {
                    if (saveFailed) Text(stringResource(R.string.theme_save_error), Modifier.padding(horizontal = 16.dp))
                    ThemeApplyBar(
                        preferences = preferences,
                        state = state,
                        section = section,
                        validColor = validColor,
                        onOpenColours = { selectSection(ThemeStudioSection.COLOURS) },
                    ) {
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

@Composable
private fun ThemeFonts(state: ThemeStudioState, onPreview: (ThemePreviewKind) -> Unit) {
    val design = state.draft.design
    ThemeFontSelector(stringResource(R.string.theme_font_reader), design.readerFont) {
        state.design(design.copy(readerFont = it))
        onPreview(ThemePreviewKind.READER)
    }
    ThemeFontSelector(stringResource(R.string.theme_font_interface), design.interfaceFont) {
        state.design(design.copy(interfaceFont = it))
        onPreview(ThemePreviewKind.INTERFACE)
    }
    ThemeFontSelector(stringResource(R.string.theme_font_timed), design.timedFont) {
        state.design(design.copy(timedFont = it))
        onPreview(ThemePreviewKind.RSVP)
    }
}

@Composable
private fun ThemeApplyBar(
    preferences: UserPreferences,
    state: ThemeStudioState,
    section: ThemeStudioSection,
    validColor: Boolean,
    onOpenColours: () -> Unit,
    onApply: () -> Unit,
) {
    val theme = state.draft.design.theme
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.weight(1f)) {
                when {
                    !validColor && section != ThemeStudioSection.COLOURS -> {
                        TextButton(onClick = onOpenColours) { Text(stringResource(R.string.theme_hex_error)) }
                    }
                    theme == ReaderTheme.CUSTOM -> ThemeContrast(preferences)
                    section != ThemeStudioSection.COLOURS -> {
                        TextButton(onClick = onOpenColours) { Text(stringResource(R.string.theme_custom)) }
                    }
                    else -> Text(stringResource(readerThemeLabelRes(theme)), style = MaterialTheme.typography.titleMedium)
                }
            }
            Button(onClick = onApply, enabled = validColor && !state.locked) {
                Text(stringResource(if (state.locked) R.string.theme_saving else R.string.theme_apply))
            }
        }
    }
}
