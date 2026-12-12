package com.kairo.reader.ui.rsvp

import android.graphics.Bitmap
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kairo.reader.R
import com.kairo.reader.TestActivity
import com.kairo.reader.core.model.BlinkMode
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpContextAssistMode
import com.kairo.reader.core.model.RsvpProfile
import com.kairo.reader.core.model.RsvpResumeCursor
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.defaultConfig
import com.kairo.reader.core.model.withReaderPreferencesFrom
import com.kairo.reader.ui.theme.KairoTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RsvpDeviceSmokeTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<TestActivity>()

    @Test
    fun quickSettingsExposeSpeedAndSizeAndOpenTheFullReadingControls() {
        val fixture = RsvpDeviceFixture(listOf(word("One"), word("two")), config())
        fixture.state = fixture.state.copy(initialIsPlaying = false)
        show(fixture)
        awaitLoaded(fixture)
        click(R.string.content_desc_settings)
        val resources = composeRule.activity.resources
        fun row(id: Int) = composeRule.onNodeWithText(resources.getString(id))
        fun SemanticsNodeInteraction.reveal(): SemanticsNodeInteraction {
            if (!isDisplayed()) performScrollTo()
            return assertIsDisplayed()
        }

        capture("quick-settings")
        for (title in listOf(R.string.rsvp_reading_speed_title, R.string.rsvp_text_size_title)) {
            row(title).assertIsDisplayed()
            composeRule.onNodeWithContentDescription(resources.getString(title)).assertIsDisplayed().assertIsEnabled()
        }
        row(R.string.rsvp_positioning_mode_title).assertDoesNotExist()
        row(R.string.rsvp_quick_appearance_title).assertIsDisplayed().performClick()
        row(R.string.rsvp_positioning_mode_title).reveal()
        row(R.string.rsvp_settings_title).reveal().performClick()
        row(R.string.rsvp_words_at_once_title).reveal()
        click(R.string.action_back)
        row(R.string.rsvp_quick_settings_title).assertIsDisplayed()
    }

    @Test
    fun hyphenatedWordStartsAtBeginningAndResumesAtSavedPart() {
        val fixture = RsvpDeviceFixture(
            listOf(word("Earlier"), word("mother-in-law"), word("continued")),
            config(),
            startIndex = 1,
        )
        show(fixture)
        awaitLoaded(fixture)
        composeRule.onNodeWithText("mother-", useUnmergedTree = true).assertIsDisplayed()
        capture("hyphen-start")
        pause()
        click(R.string.content_desc_next)
        capture("hyphen-paused-after-next")
        click(R.string.content_desc_close)
        composeRule.runOnIdle {
            val saved = requireNotNull(fixture.saved)
            assertEquals(1, saved.tokenIndex)
            assertEquals(7, RsvpResumeCursor.characterOffset(saved.resumeCursor))
            fixture.state = fixture.state.copy(
                book = fixture.state.book.copy(startResumeCursor = saved.resumeCursor),
                initialIsPlaying = false,
            )
            fixture.session++
        }
        awaitLoaded(fixture, minimumLoads = 2)
        composeRule.onNodeWithText("in-", useUnmergedTree = true).assertIsDisplayed()
        capture("hyphen-resumed")
    }

    @Test
    fun changingChunkWidthWhilePausedKeepsTheSourcePosition() {
        val fixture = RsvpDeviceFixture(
            listOf(word("Earlier"), word("abcdefghijkl"), word("continued")),
            config().copy(maxChunkLength = 3),
            startIndex = 1,
            resumeCursor = RsvpResumeCursor.fromCharacterOffset(6),
        )
        fixture.state = fixture.state.copy(initialIsPlaying = false)
        show(fixture)
        awaitLoaded(fixture)
        composeRule.onNodeWithText("abcdefghijkl", useUnmergedTree = true).assertIsDisplayed()
        capture("long-word-before-resize")
        composeRule.runOnIdle {
            fixture.state = fixture.state.copy(profile = fixture.state.profile.copy(config = config().copy(maxChunkLength = 4)))
        }
        awaitLoaded(fixture, minimumLoads = 2)
        capture("long-word-after-resize")
        click(R.string.content_desc_close)
        composeRule.runOnIdle {
            assertEquals(1, requireNotNull(fixture.saved).tokenIndex)
            assertEquals(4, RsvpResumeCursor.characterOffset(requireNotNull(fixture.saved).resumeCursor))
        }
    }

    @Test
    fun inlineContextStaysOnTheReadingLineAndExpandsWhenPaused() {
        val tokens = listOf(
            word("Before"), word("dawn"), Token(".", TokenType.PUNCTUATION),
            word("They"), word("waited"), word("beside"), word("the"), word("station"), Token(".", TokenType.PUNCTUATION),
            word("The"), word("morning"), word("train"), word("arrived"), Token(".", TokenType.PUNCTUATION),
        )
        val fixture = RsvpDeviceFixture(
            tokens,
            config().copy(contextAssistMode = RsvpContextAssistMode.FULL_CLAUSE, startDelayMs = 10_000L),
            startIndex = 6,
        )
        show(fixture)
        awaitLoaded(fixture)
        composeRule.onNodeWithTag("rsvp-inline-cue", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("morning train", substring = true, useUnmergedTree = true).assertDoesNotExist()
        capture("inline-context-playback")
        pause()
        composeRule.onNodeWithTag("rsvp-inline-cue", useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("They waited beside the station.", useUnmergedTree = true).assertIsDisplayed()
        capture("inline-context-paused")
    }

    @Test
    fun continuousContextShowsUpcomingWordsBeyondTheCurrentSentence() {
        val tokens = listOf(
            word("we"),
            word("go"),
            Token(".", TokenType.PUNCTUATION),
            word("you"),
            word("stay"),
            Token(".", TokenType.PUNCTUATION)
        )
        val fixture = RsvpDeviceFixture(
            tokens,
            config().copy(contextAssistMode = RsvpContextAssistMode.SENTENCE_TICKER, startDelayMs = 10_000L),
            startIndex = 1,
        )
        show(fixture)
        awaitLoaded(fixture)
        composeRule.onNodeWithTag("rsvp-following-cue", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("you", substring = true, useUnmergedTree = true).assertIsDisplayed()
        capture("continuous-context-playback")
    }

    @Test
    fun highSpeedPlaybackConsumesBlinkFramesAndCompletesInOrder() {
        val tokens = List(16) { word("reading") }
        val fixture = RsvpDeviceFixture(
            tokens,
            config().copy(tempoMsPerWord = 80L, blinkMode = BlinkMode.SUBTLE, startDelayMs = 250L, rampUpFrames = 4, rampDownFrames = 4),
        )
        show(fixture)
        awaitLoaded(fixture)
        composeRule.waitUntil(timeoutMillis = 20_000) { fixture.finished }
        val words = fixture.consumed.filter { frame -> frame.tokens.any { it.type == TokenType.WORD } }
        assertEquals(tokens.indices.toList(), words.map { it.originalTokenIndex })
        assertTrue(
            "Playback must actually consume blink separators",
            fixture.consumed.any { frame ->
                frame.tokens.none {
                    it.type ==
                        TokenType.WORD
                }
            }
        )
        assertTrue(words.first().durationMs > words[words.size / 2].durationMs)
        capture("playback-completed")
    }

    @Test
    fun changingPresetWhilePausedKeepsContextAndSourcePosition() {
        val current = RsvpProfile.FOCUS.defaultConfig().copy(
            contextAssistMode = RsvpContextAssistMode.FULL_CLAUSE,
            blinkMode = BlinkMode.ADAPTIVE,
            tempoMsPerWord = 250L,
        )
        val fixture = RsvpDeviceFixture(
            listOf(word("Earlier"), word("measurements"), word("contain"), word("uncertainty")),
            current,
            startIndex = 1,
        )
        fixture.state = fixture.state.copy(initialIsPlaying = false)
        show(fixture)
        awaitLoaded(fixture)
        for ((index, preset) in listOf(RsvpProfile.FLOW, RsvpProfile.STUDY, RsvpProfile.NARRATIVE).withIndex()) {
            composeRule.runOnIdle {
                fixture.state = fixture.state.copy(
                    profile = fixture.state.profile.copy(
                        config = preset.defaultConfig().withReaderPreferencesFrom(current),
                    )
                )
            }
            awaitLoaded(fixture, minimumLoads = index + 2)
            composeRule.onNodeWithText("measurements", useUnmergedTree = true).assertIsDisplayed()
            capture("preset-${preset.name.lowercase()}")
        }
        click(R.string.content_desc_close)
        composeRule.runOnIdle {
            assertEquals(1, requireNotNull(fixture.saved).tokenIndex)
            assertEquals(RsvpContextAssistMode.FULL_CLAUSE, fixture.state.profile.config.contextAssistMode)
        }
    }

    private fun show(fixture: RsvpDeviceFixture) {
        composeRule.setContent {
            KairoTheme {
                key(fixture.session) {
                    RsvpScreen(fixture.state, fixture.callbacks, fixture.dependencies)
                }
            }
        }
    }

    private fun awaitLoaded(fixture: RsvpDeviceFixture, minimumLoads: Int = 1) {
        composeRule.waitUntil(timeoutMillis = 10_000) { fixture.loads.get() >= minimumLoads }
        composeRule.waitForIdle()
    }

    private fun pause() {
        composeRule.onRoot().performTouchInput { click() }
        val play = composeRule.activity.getString(R.string.content_desc_play)
        composeRule.waitUntil(timeoutMillis = 3000) {
            composeRule.onAllNodesWithContentDescription(play).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithContentDescription(play).assertIsDisplayed()
    }

    private fun click(stringId: Int) {
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(stringId)).performClick()
    }

    private fun capture(name: String) {
        val bitmap = composeRule.onRoot().captureToImage().asAndroidBitmap()
        val directory = requireNotNull(composeRule.activity.getExternalFilesDir("rsvp-device-review"))
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun config(): RsvpConfig = RsvpConfig(
        enablePhraseChunking = false,
        startDelayMs = 2000L,
        endDelayMs = 0L,
        rampUpFrames = 0,
        rampDownFrames = 0,
    )

    private fun word(text: String): Token = Token(text, TokenType.WORD)
}
