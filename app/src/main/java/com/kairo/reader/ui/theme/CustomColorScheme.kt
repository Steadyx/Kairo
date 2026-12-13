@file:Suppress("MagicNumber")

package com.kairo.reader.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.kairo.reader.core.model.CustomTheme
import kotlin.math.max
import kotlin.math.min

internal fun colorContrast(first: Color, second: Color): Float = contrastRatio(first.luminance(), second.luminance())

private fun contrastRatio(first: Float, second: Float): Float = (max(first, second) + 0.05f) / (min(first, second) + 0.05f)

/** Move only as far toward black or white as needed, retaining the requested hue where possible. */
internal fun contrastingColor(requested: Color, backgrounds: List<Color>, minimum: Float = 4.5f): Color {
    val opaque = Color(requested.copy(alpha = 1f).toArgb())
    // Compose already stores sRGB in eight bits. Only wider spaces need a second check after conversion.
    val checks = backgrounds.flatMap {
        if (it.colorSpace.isSrgb) listOf(it.luminance()) else listOf(it.luminance(), Color(it.toArgb()).luminance())
    }
    fun passes(color: Color): Boolean {
        val luminance = color.luminance()
        return checks.all { contrastRatio(luminance, it) >= minimum }
    }
    if (passes(opaque)) return opaque
    val end = if (contrastRatio(0f, checks.min()) >= contrastRatio(1f, checks.max())) Color.Black else Color.White
    var low = 0f
    var high = 1f
    repeat(16) {
        val middle = (low + high) / 2f
        if (passes(Color(lerp(opaque, end, middle).toArgb()))) high = middle else low = middle
    }
    return Color(lerp(opaque, end, high).toArgb())
}

internal fun foreground(background: Color): Color =
    if (colorContrast(Color.Black, background) >= colorContrast(Color.White, background)) Color.Black else Color.White

/** All surfaces stay on the same side of the text contrast boundary, even with a pinned surface. */
@Suppress("LongMethod")
internal fun CustomTheme.materialColorScheme(): ColorScheme {
    val palette = ThemePalette(this)
    val bg = palette.bg
    val dark = palette.dark
    val source = palette.source
    val baseSurface = palette.baseSurface
    val containers = palette.containers
    val surfaces = palette.surfaces
    val onSurface = contrastingColor(text?.let(::Color) ?: palette.ink(), surfaces)
    val accents = palette.accents(harmony)
    fun container(index: Int, original: Color?, originalAccent: Color?): Color =
        if (original != null && source?.background == bg && originalAccent == accents[index]) {
            original
        } else {
            lerp(bg, accents[index], if (dark) 0.26f else 0.19f)
        }
    val primaryContainer = container(0, source?.primaryContainer, source?.primary)
    val secondaryContainer = container(1, source?.secondaryContainer, source?.secondary)
    val tertiaryContainer = container(2, source?.tertiaryContainer, source?.tertiary)
    val error = contrastingColor(Color(0xFFBA1A1A), surfaces)
    val errorContainer = lerp(bg, error, 0.14f)
    val inverse = if (dark) Color(0xFFF1EEE8) else Color(0xFF262521)
    val scheme = if (dark) darkColorScheme() else lightColorScheme()
    return scheme.copy(
        background = bg, onBackground = onSurface,
        surface = baseSurface, onSurface = onSurface,
        surfaceVariant = if (source != null) containers[4] else containers[2],
        onSurfaceVariant = if (source != null && text == source.onBackground.toArgb()) {
            contrastingColor(source.onSurfaceVariant, surfaces)
        } else {
            onSurface
        },
        surfaceContainerLowest = containers[0], surfaceContainerLow = containers[1],
        surfaceContainer = containers[2], surfaceContainerHigh = containers[3], surfaceContainerHighest = containers[4],
        surfaceBright = if (dark) containers[4] else baseSurface, surfaceDim = if (dark) baseSurface else containers[4],
        primary = accents[0], onPrimary = foreground(accents[0]),
        primaryContainer = primaryContainer, onPrimaryContainer = foreground(primaryContainer),
        secondary = accents[1], onSecondary = foreground(accents[1]),
        secondaryContainer = secondaryContainer, onSecondaryContainer = foreground(secondaryContainer),
        tertiary = accents[2], onTertiary = foreground(accents[2]),
        tertiaryContainer = tertiaryContainer, onTertiaryContainer = foreground(tertiaryContainer),
        outline = contrastingColor(lerp(onSurface, bg, 0.4f), surfaces, 3f),
        outlineVariant = lerp(onSurface, baseSurface, 0.8f),
        inverseSurface = inverse, inverseOnSurface = foreground(inverse),
        inversePrimary = contrastingColor(accents[0], listOf(inverse)),
        error = error, onError = foreground(error), errorContainer = errorContainer, onErrorContainer = foreground(errorContainer),
        primaryFixed = primaryContainer, primaryFixedDim = primaryContainer,
        onPrimaryFixed = foreground(primaryContainer), onPrimaryFixedVariant = foreground(primaryContainer),
        secondaryFixed = secondaryContainer, secondaryFixedDim = secondaryContainer,
        onSecondaryFixed = foreground(secondaryContainer), onSecondaryFixedVariant = foreground(secondaryContainer),
        tertiaryFixed = tertiaryContainer, tertiaryFixedDim = tertiaryContainer,
        onTertiaryFixed = foreground(tertiaryContainer), onTertiaryFixedVariant = foreground(tertiaryContainer),
        surfaceTint = Color.Transparent, scrim = Color.Black,
    )
}
