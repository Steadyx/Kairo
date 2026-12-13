package com.kairo.reader.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.kairo.reader.core.model.ColorHarmony
import com.kairo.reader.core.model.CustomTheme
import com.kairo.reader.core.model.ReaderTheme
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomColorSchemeTest {
    @Test
    fun extremesKeepDistinctSurfacesAndSoftInk() {
        listOf(Color.White, Color.Black).forEach { page ->
            val scheme = CustomTheme(background = page.toArgb()).materialColorScheme()
            assertTrue(scheme.onBackground != Color.Black && scheme.onBackground != Color.White)
            assertTrue(colorContrast(scheme.onBackground, page) >= 12f)
            assertTrue(scheme.surface != page)
            assertTrue(scheme.surfaceContainerLowest != scheme.surfaceContainerHighest)
            assertTrue(colorContrast(scheme.surfaceContainerHighest, page) > 1.1f)
            assertEquals(3, setOf(scheme.primary, scheme.secondary, scheme.tertiary).size)
            assertScheme(scheme)
        }
    }

    @Test
    fun variationsKeepTheLightOrDarkModeAndOppositeSwitchesIt() {
        val random = Random(58)
        repeat(100) {
            val background = random.nextInt() or 0xFF000000.toInt()
            val palette = ThemePalette(CustomTheme(background = background))
            val variation = palette.variation(random)
            assertTrue(variation != background)
            assertEquals(palette.dark, ThemePalette(CustomTheme(background = variation)).dark)
            assertEquals(!palette.dark, ThemePalette(CustomTheme(background = palette.oppositeBackground())).dark)
            assertScheme(CustomTheme(background = variation).materialColorScheme())
        }
    }

    @Test
    fun unpinnedPresetAccentUpdatesItsContainer() {
        val copy = ReaderTheme.DARK.copyAsCustom(CustomTheme())
        val original = copy.materialColorScheme()
        val generated = copy.copy(primary = null, harmony = ColorHarmony.COMPLEMENTARY).materialColorScheme()
        assertTrue(original.primary != generated.primary)
        assertTrue(original.primaryContainer != generated.primaryContainer)
        assertEquals(original.secondary, generated.secondary)
        assertEquals(original.secondaryContainer, generated.secondaryContainer)
    }

    @Test
    fun generatedAndPinnedPalettesKeepTextAndControlsReadable() {
        val random = Random(42)
        ColorHarmony.entries.forEach { harmony ->
            repeat(250) {
                val theme = CustomTheme(
                    background = random.nextInt(),
                    harmony = harmony,
                    surface = random.nextInt(),
                    text = random.nextInt(),
                    primary = random.nextInt(),
                    secondary = random.nextInt(),
                    tertiary = random.nextInt(),
                )
                assertScheme(theme.materialColorScheme())
                assertScheme(
                    theme.copy(surface = null, text = null, primary = null, secondary = null, tertiary = null).materialColorScheme()
                )
            }
        }
    }

    @Test
    fun backgroundsArePreservedIncludingExtremeAndMidToneColors() {
        listOf(0xFF000000, 0xFFFFFFFF, 0xFF777777, 0xFFFF0000, 0xFF00FF00, 0xFF0000FF, 0xFF807040).forEach { background ->
            val scheme = CustomTheme(background = background.toInt()).materialColorScheme()
            assertEquals(Color(background), scheme.background)
            assertScheme(scheme)
        }
    }

    @Test
    fun changingHarmonyChangesAccentsAndRetainsPinnedRoles() {
        val theme = CustomTheme(background = 0xFFF4EFE4.toInt(), primary = 0xFF203060.toInt())
        val first = theme.materialColorScheme()
        val second = theme.copy(harmony = ColorHarmony.TRIADIC).materialColorScheme()
        assertEquals(first.primary, second.primary)
        assertTrue(first.secondary != second.secondary)
        assertTrue(first.tertiary != second.tertiary)
        assertEquals(theme, theme.copy(harmony = ColorHarmony.TRIADIC).copy(harmony = theme.harmony))
    }

    @Test
    fun editingAPresetPinsItsColoursAndKeepsContrastWhenEdited() {
        ReaderTheme.entries.filterNot { it == ReaderTheme.CUSTOM }.forEach { preset ->
            val original = preset.materialColorScheme()
            val copy = preset.copyAsCustom(CustomTheme())
            assertEquals(original.background.toArgb(), copy.background)
            assertEquals(original.surface.toArgb(), copy.surface)
            assertEquals(original.onBackground.toArgb(), copy.text)
            assertEquals(original.primary.toArgb(), copy.primary)
            assertEquals(original.secondary.toArgb(), copy.secondary)
            assertEquals(original.tertiary.toArgb(), copy.tertiary)
            assertScheme(copy.materialColorScheme())
            listOf(0xFF747474, 0xFF000000, 0xFFFFFFFF, 0xFFFF0000).forEach { background ->
                assertScheme(copy.copy(background = background.toInt()).materialColorScheme())
            }
        }
    }

    private fun assertScheme(scheme: ColorScheme) {
        val surfaces = listOf(
            scheme.background, scheme.surface, scheme.surfaceVariant, scheme.surfaceContainerLowest,
            scheme.surfaceContainerLow, scheme.surfaceContainer, scheme.surfaceContainerHigh, scheme.surfaceContainerHighest,
            scheme.surfaceBright, scheme.surfaceDim
        )
        listOf(
            scheme.onBackground,
            scheme.onSurface,
            scheme.onSurfaceVariant,
            scheme.primary,
            scheme.secondary,
            scheme.tertiary,
            scheme.error
        )
            .forEach { text -> surfaces.forEach { surface -> assertContrast(text, surface) } }
        surfaces.forEach { assertTrue(colorContrast(scheme.outline, it) >= 2.9999f) }
        listOf(
            scheme.onPrimary to scheme.primary, scheme.onSecondary to scheme.secondary, scheme.onTertiary to scheme.tertiary,
            scheme.onPrimaryContainer to scheme.primaryContainer, scheme.onSecondaryContainer to scheme.secondaryContainer,
            scheme.onTertiaryContainer to scheme.tertiaryContainer, scheme.onError to scheme.error,
            scheme.onErrorContainer to scheme.errorContainer, scheme.inverseOnSurface to scheme.inverseSurface,
            scheme.inversePrimary to scheme.inverseSurface, scheme.onPrimaryFixed to scheme.primaryFixed,
            scheme.onSecondaryFixed to scheme.secondaryFixed, scheme.onTertiaryFixed to scheme.tertiaryFixed
        )
            .forEach { (text, surface) -> assertContrast(text, surface) }
    }

    private fun assertContrast(text: Color, surface: Color) {
        assertTrue("Contrast ${colorContrast(text, surface)} for $text over $surface", colorContrast(text, surface) >= 4.4999f)
        assertEquals(1f, text.alpha)
        assertEquals(1f, surface.alpha)
    }
}
