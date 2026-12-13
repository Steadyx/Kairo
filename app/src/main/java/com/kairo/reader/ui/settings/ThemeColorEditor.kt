@file:Suppress("MagicNumber", "LongMethod")

package com.kairo.reader.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.kairo.reader.R
import com.kairo.reader.core.model.parseThemeColor
import com.kairo.reader.core.model.themeColorHex
import kotlin.math.roundToInt

/** Changes update the saveable theme draft immediately, while incomplete hex input stays local. */
@Composable
internal fun ThemeColorEditor(
    role: ThemeColorRole,
    initial: Int,
    automatic: Boolean,
    onChange: (Int?) -> Unit,
    onValidityChange: (Boolean) -> Unit = {},
    effective: Int = initial,
    onEditStart: () -> Unit = {},
    onEditFinished: () -> Unit = {},
) {
    var typed by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var typing by rememberSaveable { mutableStateOf(false) }
    val field = if (typing) typed else remember(initial) { TextFieldValue(themeColorHex(initial), TextRange(7)) }
    val hex = field.text
    val requested = remember(hex) { parseThemeColor(hex) }
    SideEffect { onValidityChange(automatic || requested != null) }
    val hsv = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(initial, it) } }
    val hue = rememberSliderState(hsv[0], trackRange = 0f..360f)
    val saturation = rememberSliderState(hsv[1])
    val brightness = rememberSliderState(hsv[2])
    val update = {
        typing = false
        if (requested == null) onValidityChange(true)
        onEditStart()
        onChange(android.graphics.Color.HSVToColor(floatArrayOf(hue.value, saturation.value, brightness.value)))
    }
    val automaticLabel = stringResource(R.string.theme_automatic)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (role != ThemeColorRole.BACKGROUND) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.theme_automatic), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(
                    checked = automatic,
                    onCheckedChange = {
                        onEditFinished()
                        onValidityChange(true)
                        onChange(if (it) null else initial)
                    },
                    modifier = Modifier.semantics { contentDescription = automaticLabel }
                )
            }
        }
        if (!automatic) {
            ThemeColorSlider(stringResource(R.string.theme_hue), hue, update, onEditFinished) {
                (0..6).map { Color.hsv(it * 60f, 1f, 1f) }
            }
            ThemeColorSlider(stringResource(R.string.theme_saturation), saturation, update, onEditFinished) {
                listOf(Color.hsv(hue.value, 0f, brightness.value), Color.hsv(hue.value, 1f, brightness.value))
            }
            ThemeColorSlider(stringResource(R.string.theme_lightness), brightness, update, onEditFinished) {
                listOf(Color.Black, Color.hsv(hue.value, saturation.value, 1f))
            }
            OutlinedTextField(
                value = field,
                onValueChange = { value ->
                    if (value.text.length <= 7) {
                        val textChanged = value.text != (if (typing) typed else field).text
                        typing = true
                        typed = value
                        if (textChanged) {
                            val color = parseThemeColor(value.text)
                            onValidityChange(color != null)
                            color?.let {
                                android.graphics.Color.colorToHSV(it, hsv)
                                hue.value = hsv[0]
                                saturation.value = hsv[1]
                                brightness.value = hsv[2]
                                onEditFinished()
                                onChange(it)
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.theme_hex)) },
                singleLine = true,
                isError = requested == null,
                supportingText = { if (requested == null) Text(stringResource(R.string.theme_hex_error)) },
            )
            if (requested != null && requested != effective) ThemeAdjustedColor(requested, effective)
        } else {
            Text(stringResource(R.string.theme_automatic_help), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun ThemeColorSlider(
    title: String,
    state: SliderState,
    onChange: () -> Unit,
    onFinished: () -> Unit,
    colors: () -> List<Color>,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(0.3f))
        Slider(
            state = state,
            onValueChange = {
                state.value = it
                onChange()
            },
            onValueChangeFinished = onFinished,
            modifier = Modifier.weight(0.55f).graphicsLayer().semantics { contentDescription = title },
            track = {
                Box(
                    Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).drawWithCache {
                        val gradient = Brush.horizontalGradient(colors())
                        onDrawBehind { drawRect(gradient) }
                    }
                )
            }
        )
        SliderValue(state, Modifier.weight(0.15f))
    }
}

@Composable
private fun SliderValue(state: SliderState, modifier: Modifier) {
    val value = if (state.trackRange.endInclusive > 1f) state.value else state.value * 100
    Text(value.roundToInt().toString(), modifier.graphicsLayer(), style = MaterialTheme.typography.labelSmall)
}

@Composable
private fun ThemeAdjustedColor(requested: Int, effective: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.theme_adjusted_help), style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            listOf(R.string.theme_requested to requested, R.string.theme_displayed to effective).forEach { (label, color) ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Surface(
                        Modifier.size(32.dp),
                        color = Color(color),
                        shape = CircleShape,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {}
                    Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
                    Text(themeColorHex(color), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
