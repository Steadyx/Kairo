@file:Suppress("MagicNumber", "MatchingDeclarationName")

package com.kairo.reader.ui.settings

import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.Shuffle
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.kairo.reader.R
import com.kairo.reader.core.model.CustomTheme
import com.kairo.reader.core.model.ReaderTheme
import com.kairo.reader.ui.theme.ThemePalette
import com.kairo.reader.ui.theme.copyAsCustom
import com.kairo.reader.ui.theme.foreground
import com.kairo.reader.ui.theme.materialColorScheme

internal enum class ThemeColorRole(val labelRes: Int) {
    BACKGROUND(R.string.theme_color_background),
    SURFACE(R.string.theme_color_surface),
    TEXT(R.string.theme_color_text),
    PRIMARY(R.string.theme_color_primary),
    SECONDARY(R.string.theme_color_secondary),
    TERTIARY(R.string.theme_color_tertiary),
}

internal fun CustomTheme.roleValue(role: ThemeColorRole): Int? = when (role) {
    ThemeColorRole.BACKGROUND -> background
    ThemeColorRole.SURFACE -> surface
    ThemeColorRole.TEXT -> text
    ThemeColorRole.PRIMARY -> primary
    ThemeColorRole.SECONDARY -> secondary
    ThemeColorRole.TERTIARY -> tertiary
}

internal fun CustomTheme.withRole(role: ThemeColorRole, value: Int?): CustomTheme = when (role) {
    ThemeColorRole.BACKGROUND -> copy(background = value ?: background)
    ThemeColorRole.SURFACE -> copy(surface = value)
    ThemeColorRole.TEXT -> copy(text = value)
    ThemeColorRole.PRIMARY -> copy(primary = value)
    ThemeColorRole.SECONDARY -> copy(secondary = value)
    ThemeColorRole.TERTIARY -> copy(tertiary = value)
}

@Composable
internal fun ThemeColourTools(state: ThemeStudioState, valid: Boolean, onValidityChange: (Boolean) -> Unit) {
    val design = state.settledDraft.design
    val custom = design.theme == ReaderTheme.CUSTOM
    val focus = LocalFocusManager.current
    val base = if (custom) {
        design.custom
    } else {
        CustomTheme(background = design.theme.materialColorScheme().background.toArgb(), harmony = design.custom.harmony)
    }
    val automatic = CustomTheme(background = base.background, harmony = base.harmony)
    val palette = remember(base) { ThemePalette(base) }
    fun replace(theme: CustomTheme) {
        focus.clearFocus()
        state.endEdit()
        state.design(design.copy(theme = ReaderTheme.CUSTOM, custom = theme), resetEditor = true)
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalButton(onClick = { replace(base.copy(background = palette.variation())) }, enabled = valid) {
            Icon(Icons.Outlined.Shuffle, null, Modifier.size(18.dp))
            Text(stringResource(R.string.theme_shuffle), Modifier.padding(start = 6.dp))
        }
        FilledTonalButton(onClick = { replace(base.copy(background = palette.oppositeBackground())) }, enabled = valid) {
            Icon(if (palette.dark) Icons.Outlined.LightMode else Icons.Outlined.DarkMode, null, Modifier.size(18.dp))
            Text(stringResource(if (palette.dark) R.string.theme_make_light else R.string.theme_make_dark), Modifier.padding(start = 6.dp))
        }
        if (!custom) {
            TextButton(onClick = { replace(design.theme.copyAsCustom(design.custom)) }, enabled = valid) {
                Text(stringResource(R.string.theme_edit_copy))
            }
        } else if (base != automatic) {
            TextButton(onClick = { replace(automatic) }, enabled = valid) {
                Text(stringResource(R.string.theme_auto_all))
            }
        }
    }
    if (base.primary != null && base.secondary != null && base.tertiary != null) {
        Text(stringResource(R.string.theme_pinned_help), style = MaterialTheme.typography.bodySmall)
    } else {
        HarmonySelector(palette, base.harmony.takeIf { custom }, valid) {
            focus.clearFocus()
            state.endEdit()
            state.design(design.copy(theme = ReaderTheme.CUSTOM, custom = base.copy(harmony = it)))
        }
    }
    val editable = design.theme.copyAsCustom(design.custom)
    ThemePaletteEditor(
        theme = editable,
        onValidityChange = onValidityChange,
        state = state,
        onChange = { role, value ->
            val seed = if (role == ThemeColorRole.BACKGROUND) base else editable
            state.design(design.copy(custom = seed.withRole(role, value), theme = ReaderTheme.CUSTOM))
        },
    )
}

@Composable
private fun ThemePaletteEditor(
    theme: CustomTheme,
    onValidityChange: (Boolean) -> Unit,
    state: ThemeStudioState,
    onChange: (ThemeColorRole, Int?) -> Unit,
) {
    val focus = LocalFocusManager.current
    var editing by rememberSaveable { mutableStateOf(ThemeColorRole.BACKGROUND) }
    val scheme = remember(theme) { theme.materialColorScheme() }
    val effective = scheme.roleColor(editing).toArgb()
    LazyRow(Modifier.fillMaxWidth().testTag("theme-role-list"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(ThemeColorRole.entries, key = { it.name }) { role ->
            val stateLabel = stringResource(if (theme.roleValue(role) == null) R.string.theme_auto else R.string.theme_pinned)
            Column(
                Modifier.semantics { stateDescription = stateLabel }.selectable(editing == role, role = Role.RadioButton, onClick = {
                    focus.clearFocus()
                    state.endEdit()
                    if (editing != role) {
                        onValidityChange(true)
                        editing = role
                    }
                }).padding(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val selected = editing == role
                Box(
                    Modifier.size(40.dp).graphicsLayer().border(
                        if (selected) 3.dp else 1.dp,
                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        CircleShape,
                    ).drawBehind { drawCircle(state.previewScheme.roleColor(role)) }
                ) {
                    if (selected) {
                        Icon(
                            painter = rememberVectorPainter(Icons.Outlined.Check),
                            tint = ColorProducer { foreground(state.previewScheme.roleColor(role)) },
                            contentDescription = null,
                            modifier = Modifier.padding(9.dp)
                        )
                    }
                }
                Text(stringResource(role.labelRes), style = MaterialTheme.typography.labelMedium)
                Text(stateLabel, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    val automatic = theme.roleValue(editing) == null
    key(editing, automatic, theme.harmony) {
        ThemeColorEditor(
            role = editing,
            initial = theme.roleValue(editing) ?: effective,
            automatic = automatic,
            effective = effective,
            onEditStart = state::beginEdit,
            onEditFinished = state::endEdit,
            onValidityChange = onValidityChange,
            onChange = { onChange(editing, it) },
        )
    }
}

private fun ColorScheme.roleColor(role: ThemeColorRole): Color = when (role) {
    ThemeColorRole.BACKGROUND -> background
    ThemeColorRole.SURFACE -> surface
    ThemeColorRole.TEXT -> onBackground
    ThemeColorRole.PRIMARY -> primary
    ThemeColorRole.SECONDARY -> secondary
    ThemeColorRole.TERTIARY -> tertiary
}
