package com.kairo.reader.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import com.kairo.reader.core.model.ColorHarmony
import com.kairo.reader.core.model.CustomTheme
import com.kairo.reader.core.model.ReaderTheme
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** Polar OKLab keeps perceived lightness independent of the hue selected for each role. */
@Suppress("MagicNumber") // Keep the tuned lightness, chroma and hue values together in their colour ramps.
internal class ThemePalette(private val theme: CustomTheme) {
    val bg = Color(theme.background).copy(alpha = 1f)
    private val lab = bg.convert(ColorSpaces.Oklab)
    private val chroma = hypot(lab.green, lab.blue)
    private val hue = if (chroma < 0.006f) 75f else atan2(lab.blue, lab.green) * 180f / PI.toFloat()
    val source = theme.sourcePreset?.takeUnless { it == ReaderTheme.CUSTOM }?.materialColorScheme()
    private val anchor = foreground(bg)
    val dark = anchor == Color.White
    val baseSurface = contrastingColor(theme.surface?.let(::Color) ?: surface(), listOf(anchor))
    val containers = if (source != null && theme.surface == source.surface.toArgb()) {
        listOf(
            source.surfaceContainerLowest,
            source.surfaceContainerLow,
            source.surfaceContainer,
            source.surfaceContainerHigh,
            source.surfaceContainerHighest
        ).map { contrastingColor(it, listOf(anchor)) }
    } else {
        // Lift dark surfaces and shade light ones, including pure black and white pages.
        listOf(0f, 0.025f, 0.05f, 0.075f, 0.10f).map {
            contrastingColor(lerp(baseSurface, anchor, it), listOf(anchor))
        }
    }
    val surfaces = containers + bg + baseSurface

    fun ink() = tone(if (dark) 0.94f else 0.24f, 0.016f)

    private fun surface() = tone(
        if (dark) (lab.red + 0.035f).coerceIn(0.16f, 0.32f) else (lab.red - 0.025f).coerceIn(0.88f, 0.98f),
        chroma.coerceIn(0.009f, 0.045f)
    )

    fun accents(harmony: ColorHarmony): List<Color> =
        listOf(theme.primary, theme.secondary, theme.tertiary).mapIndexed { index, override ->
            contrastingColor(override?.let(::Color) ?: accent(harmony, index), surfaces)
        }

    private fun accent(harmony: ColorHarmony, index: Int): Color {
        val offsets = when (harmony) {
            ColorHarmony.TONAL -> listOf(0f, 0f, 0f)
            ColorHarmony.ANALOGOUS -> listOf(0f, 45f, -45f)
            ColorHarmony.COMPLEMENTARY -> listOf(180f, 0f, 145f)
            ColorHarmony.TRIADIC -> listOf(0f, 120f, -120f)
        }
        val strength = (0.108f + chroma * 0.75f).coerceAtMost(0.18f)
        val lightness = if (dark) listOf(0.81f, 0.73f, 0.88f) else listOf(0.46f, 0.39f, 0.50f)
        return tone(lightness[index], strength * listOf(1f, 0.48f, 0.78f)[index], hue + offsets[index])
    }

    fun oppositeBackground() = tone(if (dark) 0.96f else 0.21f, chroma.coerceAtMost(0.045f)).toArgb()

    fun variation(random: Random = Random.Default): Int {
        val lightness = if (dark) 0.17f + random.nextFloat() * 0.16f else 0.90f + random.nextFloat() * 0.075f
        return tone(lightness, 0.02f + random.nextFloat() * 0.04f, hue + 60f + random.nextFloat() * 240f).toArgb()
    }

    private fun tone(lightness: Float, saturation: Float, angle: Float = hue): Color {
        val radians = angle * PI.toFloat() / 180f
        return Color(lightness, saturation * cos(radians), saturation * sin(radians), 1f, ColorSpaces.Oklab)
            .convert(ColorSpaces.Srgb)
    }
}
