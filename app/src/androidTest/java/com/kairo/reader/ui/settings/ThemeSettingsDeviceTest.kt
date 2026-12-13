package com.kairo.reader.ui.settings

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kairo.reader.R
import com.kairo.reader.TestActivity
import com.kairo.reader.core.model.CustomTheme
import com.kairo.reader.core.model.ReaderTheme
import com.kairo.reader.core.model.RsvpFontFamily
import com.kairo.reader.core.model.UserPreferences
import com.kairo.reader.core.model.themeColorHex
import com.kairo.reader.ui.theme.KairoTheme
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ThemeSettingsDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<TestActivity>()

    @Test
    fun variationsPreviewAcrossTheAppAndDiscardRestoresTheAppliedTheme() {
        var appBackground = Color.Unspecified
        val editing = mutableStateOf(true)
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            KairoTheme(readerTheme = ReaderTheme.LIGHT) {
                val background = MaterialTheme.colorScheme.background
                SideEffect { appBackground = background }
                if (editing.value) {
                    ThemeSettingsScreen(UserPreferences(), { _, _ -> error("Preview must not persist") }, { editing.value = false })
                }
            }
        }
        val original = rule.runOnIdle { appBackground }
        node(R.string.theme_tab_colours).performClick()
        node(R.string.theme_make_dark).performClick()
        val night = rule.runOnIdle { appBackground }
        assertTrue(night.luminance() < 0.1f)
        node(R.string.theme_shuffle).performClick()
        val variation = rule.runOnIdle { appBackground }
        assertTrue(variation != night)
        capture("theme-studio-variation")
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.theme_undo)).performClick()
        restoration.emulateSavedInstanceStateRestore()
        rule.runOnIdle { assertEquals(night, appBackground) }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.theme_redo)).performClick()
        rule.runOnIdle { assertEquals(variation, appBackground) }
        val before = rule.onNodeWithTag("theme-live-preview").getUnclippedBoundsInRoot()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.theme_expand)).performClick()
        rule.onNodeWithTag("theme-controls").assertDoesNotExist()
        val after = rule.onNodeWithTag("theme-live-preview").getUnclippedBoundsInRoot()
        assertTrue(after.bottom - after.top > before.bottom - before.top)
        capture("theme-studio-full")
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.theme_show_controls)).performClick()
        node(R.string.theme_shuffle).assertIsDisplayed()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.action_back)).performClick()
        node(R.string.theme_discard).performClick()
        rule.runOnIdle { assertEquals(original, appBackground) }
    }

    @Test
    fun presetHarmonyGeneratesAutomaticAccentsWhileExplicitCopyKeepsPins() {
        var applied: CustomTheme? = null
        rule.setContent {
            KairoTheme {
                ThemeSettingsScreen(UserPreferences(), { design, _ -> applied = design.custom }, {})
            }
        }
        node(R.string.theme_tab_colours).performClick()
        node(R.string.theme_edit_copy).performScrollTo().performClick()
        node(R.string.theme_pinned_help).assertIsDisplayed()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.theme_undo)).performClick()
        node(R.string.theme_harmony_triadic).performScrollTo().performClick()
        node(R.string.theme_apply).performClick()
        rule.runOnIdle {
            assertEquals(com.kairo.reader.core.model.ColorHarmony.TRIADIC, applied?.harmony)
            assertEquals(null, applied?.primary)
            assertEquals(null, applied?.secondary)
            assertEquals(null, applied?.tertiary)
        }
    }

    @Test
    fun backgroundAndFontDraftSurviveRecreationAndApplyTogether() {
        var applied: UserPreferences? = null
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            KairoTheme {
                ThemeSettingsScreen(UserPreferences(), onApply = { design, saved ->
                    applied = UserPreferences(
                        readerTheme = design.theme,
                        customTheme = design.custom,
                        savedThemes = saved,
                        readerFontFamily = design.readerFont,
                        interfaceFontFamily = design.interfaceFont,
                        rsvpFontFamily = design.timedFont
                    )
                }, onBack = {})
            }
        }
        capture("theme-studio-light")
        node(R.string.theme_tab_colours).performClick()
        rule.onNodeWithTag("theme-live-preview").assertIsDisplayed()
        capture("theme-studio-palette")
        node(R.string.theme_hex).performScrollTo().performTextReplacement("#172C29")
        rule.onNodeWithTag("theme-live-preview").assertIsDisplayed()
        node(R.string.theme_tab_fonts).assertIsDisplayed().performClick()
        node(R.string.font_merriweather).performScrollTo().performClick()
        node(R.string.font_lora).performClick()
        restoration.emulateSavedInstanceStateRestore()
        node(R.string.font_lora).performScrollTo().assertIsDisplayed()
        node(R.string.theme_apply).performClick()
        rule.runOnIdle {
            assertEquals(ReaderTheme.CUSTOM, applied?.readerTheme)
            assertEquals(0xFF172C29.toInt(), applied?.customTheme?.background)
            assertEquals(RsvpFontFamily.LORA, applied?.readerFontFamily)
            assertEquals(RsvpFontFamily.INTER, applied?.rsvpFontFamily)
        }
    }

    @Test
    fun cancelRequiresExplicitDiscardAndDoesNotApply() {
        var closed = false
        var applied = false
        rule.setContent {
            KairoTheme {
                ThemeSettingsScreen(UserPreferences(), onApply = { _, _ -> applied = true }, onBack = { closed = true })
            }
        }
        node(R.string.theme_tab_colours).performClick()
        node(R.string.theme_harmony_triadic).performScrollTo().performClick()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.action_back)).performClick()
        node(R.string.theme_keep_editing).performClick()
        rule.runOnIdle {
            assertFalse(closed)
            assertFalse(applied)
        }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.action_back)).performClick()
        node(R.string.theme_discard).performClick()
        rule.runOnIdle {
            assertTrue(closed)
            assertFalse(applied)
        }
    }

    @Test
    fun largeTextCanReachPaletteFontAndApplyControls() {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.8f)) {
                KairoTheme(readerTheme = ReaderTheme.DARK) {
                    ThemeSettingsScreen(
                        UserPreferences(
                            readerTheme = ReaderTheme.CUSTOM,
                            customTheme = CustomTheme(background = 0xFF172C29.toInt())
                        ),
                        onApply = { _, _ -> },
                        onBack = {}
                    )
                }
            }
        }
        node(R.string.theme_apply).assertIsDisplayed()
        rule.onNodeWithTag("theme-role-list").performScrollToNode(hasText(rule.activity.getString(R.string.theme_color_tertiary)))
        node(R.string.theme_color_tertiary).performClick()
        rule.onNodeWithTag("theme-live-preview").assertIsDisplayed()
        capture("theme-studio-large-text")
        node(R.string.theme_tab_fonts).assertIsDisplayed().performClick()
        node(R.string.font_merriweather).performScrollTo().performClick()
        node(R.string.font_lexend).performScrollTo().performClick()
        node(R.string.font_lexend).assertIsDisplayed()
        node(R.string.theme_apply).assertIsDisplayed()
    }

    @Test
    fun colorPickerPreservesSaturationWhenPassingThroughBlack() {
        var saved: Int? = null
        rule.setContent {
            KairoTheme {
                ThemeColorEditor(ThemeColorRole.BACKGROUND, 0xFFFF0000.toInt(), false, { saved = it })
            }
        }
        rule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        )[2].performSemanticsAction(SemanticsActions.SetProgress) {
            assertTrue(it(0f))
        }
        rule.onAllNodes(
            SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)
        )[2].performSemanticsAction(SemanticsActions.SetProgress) {
            assertTrue(it(0.5f))
        }
        rule.runOnIdle { assertEquals(0xFF800000.toInt(), saved) }
    }

    @Test
    fun dragUpdatesThePageLiveAndPublishesOneAppThemeOnRelease() {
        val custom = CustomTheme(background = 0xFF315D88.toInt())
        var appBackground = Color.Unspecified
        rule.setContent {
            KairoTheme(readerTheme = ReaderTheme.CUSTOM, customTheme = custom) {
                val background = MaterialTheme.colorScheme.background
                SideEffect { appBackground = background }
                ThemeSettingsScreen(UserPreferences(readerTheme = ReaderTheme.CUSTOM, customTheme = custom), { _, _ -> }, {})
            }
        }
        val slider = rule.onNodeWithContentDescription(rule.activity.getString(R.string.theme_hue)).performScrollTo()
        fun pageColor(): Int {
            val page = rule.onNodeWithTag("theme-live-preview").captureToImage().asAndroidBitmap()
            return page.getPixel(2, page.height / 2)
        }
        assertEquals(custom.background, pageColor())
        slider.performTouchInput {
            down(center)
            moveTo(percentOffset(0.3f, 0.5f))
        }
        val first = pageColor()
        slider.performTouchInput { moveTo(percentOffset(0.1f, 0.5f)) }
        val last = pageColor()
        assertTrue(first != custom.background && last != first)
        rule.runOnIdle { assertEquals(custom.background, appBackground.toArgb()) }
        slider.performTouchInput { up() }
        rule.runOnIdle { assertEquals(last, appBackground.toArgb()) }
        node(R.string.theme_hex).performScrollTo().assertTextContains(themeColorHex(last))
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.theme_undo)).performClick()
        rule.runOnIdle { assertEquals(custom.background, appBackground.toArgb()) }
    }

    @Test
    fun draggingKeepsPreviewAndControlsAnchored() {
        rule.setContent { KairoTheme { ThemeSettingsScreen(UserPreferences(), { _, _ -> }, {}) } }
        node(R.string.theme_tab_colours).performClick()
        val before = rule.onNodeWithTag("theme-controls").getUnclippedBoundsInRoot()
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))[2]
            .performSemanticsAction(SemanticsActions.SetProgress) { assertTrue(it(0.25f)) }
        rule.onNodeWithTag("theme-live-preview").assertIsDisplayed()
        node(R.string.theme_contrast_aa).assertIsDisplayed()
        val after = rule.onNodeWithTag("theme-controls").getUnclippedBoundsInRoot()
        assertEquals(before.top.value, after.top.value, 0.1f)
        capture("theme-studio-live-dark")
    }

    @Test
    fun incompleteHexBlocksApplyAndResetResetsEditorAsWellAsPreview() {
        rule.setContent { KairoTheme { ThemeSettingsScreen(UserPreferences(), { _, _ -> }, {}) } }
        node(R.string.theme_tab_colours).performClick()
        node(R.string.theme_hex).performScrollTo().performTextReplacement("#12")
        node(R.string.theme_apply).assertIsNotEnabled()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.theme_reset_options)).performClick()
        node(R.string.theme_reset_colours).performClick()
        node(R.string.theme_hex).performScrollTo().assertTextContains("#F4EFE4")
        node(R.string.theme_apply).assertIsEnabled()
    }

    @Test
    fun hexValidityChangesInTheSameInputEvent() {
        var valid = true
        rule.setContent {
            KairoTheme {
                ThemeColorEditor(
                    role = ThemeColorRole.BACKGROUND,
                    initial = 0xFFF4EFE4.toInt(),
                    automatic = false,
                    onChange = {},
                    onValidityChange = { valid = it },
                )
            }
        }
        node(R.string.theme_hex).performSemanticsAction(SemanticsActions.SetText) { setText ->
            assertTrue(setText(AnnotatedString("#12")))
            assertFalse("Incomplete input must disable Apply immediately", valid)
        }
        node(R.string.theme_hex).performSemanticsAction(SemanticsActions.SetText) { setText ->
            assertTrue(setText(AnnotatedString("#123456")))
            assertTrue("Complete input must restore validity immediately", valid)
        }
    }

    @Test
    fun replacingFocusedHexThenClearingFocusKeepsTheEditedColor() {
        var color: Int? = null
        lateinit var focusManager: FocusManager
        rule.setContent {
            focusManager = LocalFocusManager.current
            KairoTheme {
                ThemeColorEditor(
                    role = ThemeColorRole.BACKGROUND,
                    initial = 0xFFF4EFE4.toInt(),
                    automatic = false,
                    onChange = { color = it },
                )
            }
        }
        node(R.string.theme_hex).performClick()
        node(R.string.theme_hex).performSemanticsAction(SemanticsActions.SetText) { setText ->
            assertTrue(setText(AnnotatedString("#172C29")))
            focusManager.clearFocus(force = true)
        }
        node(R.string.theme_hex).assertTextContains("#172C29")
        rule.runOnIdle { assertEquals(0xFF172C29.toInt(), color) }
    }

    @Test
    fun inactiveInvalidColorDraftSurvivesResponsiveWidthChanges() {
        val wide = mutableStateOf(false)
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density * if (wide.value) 0.5f else 1f, density.fontScale)
            ) {
                KairoTheme {
                    Box(Modifier.fillMaxWidth().height(600.dp)) {
                        ThemeSettingsScreen(UserPreferences(readerTheme = ReaderTheme.CUSTOM), { _, _ -> }, {})
                    }
                }
            }
        }
        // Compare the same viewport on both sides of the tab switch, without opening the keyboard.
        node(R.string.theme_hex).performScrollTo().performSemanticsAction(SemanticsActions.SetText) {
            assertTrue(it(AnnotatedString("#12")))
        }
        val scrollBefore = rule.onNodeWithTag("theme-controls").fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertTrue("Fixture must scroll the colour tab", scrollBefore > 0f)
        node(R.string.theme_tab_fonts).performClick()
        rule.runOnIdle { wide.value = true }
        val preview = rule.onNodeWithTag("theme-live-preview").getUnclippedBoundsInRoot()
        val controls = rule.onNodeWithTag("theme-controls").getUnclippedBoundsInRoot()
        assertTrue("Fixture must use the wide layout", preview.right <= controls.left)
        node(R.string.theme_apply).assertIsNotEnabled()
        rule.runOnIdle { wide.value = false }
        node(R.string.theme_tab_colours).performClick()
        val scrollAfter = rule.onNodeWithTag("theme-controls").fetchSemanticsNode()
            .config[SemanticsProperties.VerticalScrollAxisRange].value()
        assertEquals(scrollBefore, scrollAfter, 1f)
        node(R.string.theme_hex).performScrollTo().assertTextContains("#12")
        node(R.string.theme_tab_fonts).performClick()
        rule.runOnIdle { wide.value = true }
        node(R.string.theme_tab_colours).performClick()
        node(R.string.theme_hex).performScrollTo().assertTextContains("#12")
        node(R.string.theme_tab_fonts).performClick()
        rule.runOnIdle { wide.value = false }
        node(R.string.theme_apply).assertIsNotEnabled()
        node(R.string.theme_tab_colours).performClick()
        node(R.string.theme_hex).performScrollTo().assertTextContains("#12")
    }

    @After
    fun restoreOrientation() {
        rule.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }

    @Test
    fun landscapeKeepsPreviewBesideControls() {
        rule.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil(5_000) { rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        rule.setContent { KairoTheme { ThemeSettingsScreen(UserPreferences(), { _, _ -> }, {}) } }
        node(R.string.theme_tab_colours).performClick()
        node(R.string.theme_hex).performScrollTo().assertIsDisplayed()
        val preview = rule.onNodeWithTag("theme-live-preview").getUnclippedBoundsInRoot()
        val controls = rule.onNodeWithTag("theme-controls").getUnclippedBoundsInRoot()
        assertTrue(preview.right <= controls.left)
        rule.onNodeWithTag("theme-live-preview").assertIsDisplayed()
        node(R.string.theme_apply).assertIsDisplayed()
        capture("theme-studio-landscape")
    }

    private fun node(resource: Int) = rule.onNodeWithText(rule.activity.getString(resource))

    private fun capture(name: String) {
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File(rule.activity.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
