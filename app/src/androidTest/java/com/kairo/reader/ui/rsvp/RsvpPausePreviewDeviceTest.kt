package com.kairo.reader.ui.rsvp

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kairo.reader.R
import com.kairo.reader.TestActivity
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.ReaderTheme
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.tokenization.Tokenizer
import com.kairo.reader.ui.theme.KairoTheme
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RsvpPausePreviewDeviceTest {
    @get:Rule
    val rule = createAndroidComposeRule<TestActivity>()

    @After
    fun restorePortrait() {
        rule.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
    }

    @Test
    fun longParagraphKeepsCurrentWordVisible() = checkPreview("portrait", ReaderTheme.SEPIA)

    @Test
    fun largeTextLeavesPlaybackReachable() = checkPreview("large", ReaderTheme.DARK, fontScale = 2f)

    @Test
    fun landscapeLeavesRoomForTheFocusWord() = checkPreview("landscape", ReaderTheme.LIGHT, landscape = true)

    @Test
    fun largeLandscapeKeepsFocusAboveThePreview() = checkPreview("wide-large", ReaderTheme.DARK, fontScale = 2f, landscape = true)

    private fun checkPreview(name: String, theme: ReaderTheme, fontScale: Float = 1f, landscape: Boolean = false) {
        val orientation = if (landscape) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
        rule.activityRule.scenario.onActivity {
            it.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        rule.waitUntil(5_000L) { rule.activity.resources.configuration.orientation == orientation }
        val text = "The road followed the river for miles, through fields of long grass and beneath the branches of old trees. " +
            "We passed a little cottage with a blue door and an apple tree leaning over the wall. " +
            "When we reached the harbour, the last of the fishing boats was slipping into the evening light. " +
            "A gull circled the lighthouse before drifting away across the water."
        val tokens = Tokenizer().tokenize(Chapter(0, null, "", text))
        val index = tokens.indexOfFirst { it.text == "harbour" }
        check(index >= 0)
        val fixture = RsvpDeviceFixture(tokens, RsvpConfig(enablePhraseChunking = false, startDelayMs = 10_000L), index)
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                KairoTheme(readerTheme = theme) { RsvpScreen(fixture.state, fixture.callbacks, fixture.dependencies) }
            }
        }
        rule.waitUntil(10_000L) { fixture.loads.get() > 0 }
        rule.onRoot().performTouchInput { click() }
        val play = rule.activity.getString(R.string.content_desc_play)
        rule.waitUntil(3_000L) { rule.onAllNodesWithContentDescription(play).fetchSemanticsNodes().isNotEmpty() }
        rule.waitForIdle()
        val directory = requireNotNull(rule.activity.getExternalFilesDir("rsvp-device-review"))
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File(directory, "pause-$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        rule.onNodeWithContentDescription(play).assertIsDisplayed()
        val replay = rule.activity.getString(R.string.rsvp_replay_sentence)
        rule.onNode(hasText(replay) or hasContentDescription(replay)).assertIsDisplayed()
        val excerpt = rule.onNodeWithTag("rsvp-pause-preview", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        val passage = excerpt.config[SemanticsProperties.Text].single()
        val highlight = passage.spanStyles.single()
        assertEquals("harbour", passage.text.substring(highlight.start, highlight.end))
        val word = rule.onNodeWithTag("rsvp-focus-row", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(word.fetchSemanticsNode().boundsInRoot.bottom < excerpt.boundsInRoot.top)
    }
}
