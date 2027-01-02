package com.kairo.reader.ui.rsvp

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kairo.reader.R
import com.kairo.reader.TestActivity
import com.kairo.reader.core.model.Book
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.ReaderTheme
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpContextAssistMode
import com.kairo.reader.core.model.TimedReadingMode
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.rsvp.ComprehensionRsvpEngine
import com.kairo.reader.core.tokenization.Tokenizer
import com.kairo.reader.core.tokenization.TokenizerRegistry
import com.kairo.reader.data.books.EpubContentRewriter
import com.kairo.reader.data.token.tokenizeWithLinkedAsides
import com.kairo.reader.ui.reader.ReaderChapterProcessor
import com.kairo.reader.ui.reader.ReaderScreen
import com.kairo.reader.ui.reader.ReaderUiState
import com.kairo.reader.ui.theme.KairoTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AsideReadingDeviceTest {
    @get:Rule
    val rule = createAndroidComposeRule<TestActivity>()

    private val html = """
        <p>We followed the coast path until the lighthouse came into view.</p>
        <aside epub:type="sidebar"><p>The lighthouse flashes twice every ten seconds.</p>
        <p>Each beacon has its own rhythm so sailors can identify it in the dark.</p></aside>
        <p>We reached the harbour just before dusk.</p>
    """.trimIndent()
    private val chapter = Chapter(0, "The coast path", html, EpubContentRewriter().extractPlainText(html))
    private val tokens = Tokenizer().tokenize(chapter)
    private val label get() = rule.activity.getString(R.string.reader_aside)

    private var focus by mutableIntStateOf(0)
    private var launched = -1

    private fun showReader(book: Book, resolved: List<Token>? = null) {
        val source = book.chapters.single()
        val words = resolved ?: TokenizerRegistry.resolve(book.languageTag).tokenize(source)
        val data = requireNotNull(ReaderChapterProcessor().process(source, words, 300))
        rule.setContent {
            KairoTheme(readerTheme = ReaderTheme.LIGHT) {
                ReaderScreen(
                    book = book,
                    uiState = ReaderUiState(chapterData = data, focusIndex = focus),
                    fontSizeSp = 18f,
                    invertedScroll = false,
                    readerTheme = ReaderTheme.LIGHT,
                    textBrightness = 1f,
                    estimatedWpm = 0,
                    onFontSizeChange = {},
                    onThemeChange = {},
                    onTextBrightnessChange = {},
                    onInvertedScrollChange = {},
                    focusModeEnabled = false,
                    onFocusModeEnabledChange = {},
                    onAddBookmark = { _, _, _ -> },
                    onOpenBookmarks = {},
                    onOpenLibrary = {},
                    onFocusChange = { focus = it },
                    onPageChange = { _, _ -> },
                    timedReadingMode = TimedReadingMode.RSVP,
                    onStartTimedReading = { _, index -> launched = index },
                    onSelectTimedReadingMode = { _, _ -> },
                    onChapterChange = { _, _ -> },
                    onTableOfContentsTargetSelected = {},
                    onViewportMetricsChanged = { _, _ -> },
                )
            }
        }
    }

    private fun linkedEndnote(): Pair<Chapter, List<Token>> {
        val text = """<p>The light was visible.<sup><a href="kairo://chapter/4#fn5" id="notefn5">1</a></sup></p><p>We sailed on.</p>"""
        val back = """<p><sup><a href="kairo://chapter/0#notefn5" id="fn5">1</a></sup>Two flashes mark this harbour.</p>"""
        val source = Chapter(0, null, text, EpubContentRewriter().extractPlainText(text))
        val words = runBlocking {
            TokenizerRegistry.resolve("en").tokenizeWithLinkedAsides(source) {
                Chapter(it, null, back, EpubContentRewriter().extractPlainText(back))
            }
        }
        return source to words
    }

    @Test
    fun linkedEndnoteAppearsBelowItsParagraphAndStartsAtTheReference() {
        val (source, words) = linkedEndnote()
        showReader(Book(BookId("linked"), "Along the coast", emptyList(), chapters = listOf(source)), words)
        rule.onNodeWithText(label).assertIsDisplayed()
        val note = rule.onNodeWithText("1. Two flashes mark this harbour.").assertIsDisplayed()
        val before = rule.onNodeWithText("The light was visible.1").fetchSemanticsNode().boundsInRoot
        val after = rule.onNodeWithText("We sailed on.").fetchSemanticsNode().boundsInRoot
        val bounds = note.fetchSemanticsNode().boundsInRoot
        assertTrue(before.bottom <= bounds.top && bounds.bottom <= after.top)
        capture("linked")
        note.performTouchInput { click() }
        rule.runOnIdle { assertEquals(words.indexOfFirst { it.linkedAside != null }, launched) }
    }

    private fun resumeLinkedEndnote(mode: TimedReadingMode): RsvpDeviceFixture {
        val (_, words) = linkedEndnote()
        val config = RsvpConfig(enablePhraseChunking = false, startDelayMs = 800L, tempoMsPerWord = 300L)
        val start = ComprehensionRsvpEngine().generateFrames(words, 0, config).first { frame ->
            frame.tokens.any { it.text == "flashes" }
        }
        val fixture = RsvpDeviceFixture(words, config, start.originalTokenIndex, start.resumeCursor)
        rule.setContent {
            KairoTheme(readerTheme = ReaderTheme.DARK) {
                RsvpScreen(fixture.state, fixture.callbacks, fixture.dependencies, presentationMode = mode)
            }
        }
        val cue = label
        rule.waitUntil(10_000L) { rule.onAllNodesWithText(cue).fetchSemanticsNodes().isNotEmpty() }
        return fixture
    }

    @Test
    fun linkedEndnoteResumesWithItsOwnWordsAndClearsTheCueOnReturn() {
        val fixture = resumeLinkedEndnote(TimedReadingMode.RSVP)
        capture("linked-rsvp")
        rule.waitUntil(15_000L) { fixture.consumed.any { it.tokens.any { token -> token.text == "sailed" } } }
        assertEquals("flashes", fixture.consumed.first { frame -> frame.tokens.any { it.text.isNotBlank() } }.tokens.first().text)
        rule.onNodeWithText(label).assertDoesNotExist()
    }

    @Test
    fun bionicShowsTheLinkedNoteUnderTheCueAndClearsBothOnReturn() {
        val fixture = resumeLinkedEndnote(TimedReadingMode.BIONIC)
        val badge = rule.onNodeWithText(label).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val note = rule.onNodeWithText("flashes", substring = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(badge.bottom <= note.top)
        rule.onNodeWithText("sailed", substring = true).assertDoesNotExist()
        rule.waitUntil(15_000L) { fixture.consumed.any { it.tokens.any { token -> token.text == "sailed" } } }
        rule.onNodeWithText(label).assertDoesNotExist()
        rule.onNodeWithText("flashes", substring = true).assertDoesNotExist()
    }

    @Test
    fun rtlAsideIsInsetFromTheRightMargin() {
        val source = "<p>المقدمة</p><aside><p>معلومات إضافية</p></aside><p>الخاتمة</p>"
        val arabic = Chapter(0, null, source, EpubContentRewriter().extractPlainText(source))
        showReader(Book(BookId("rtl-aside"), "الكتاب", emptyList(), languageTag = "ar", chapters = listOf(arabic)))
        val side = rule.onNodeWithText("معلومات", substring = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val body = rule.onNodeWithText("الخاتمة", substring = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(body.right - side.right > side.left - body.left)
        capture("rtl")
    }

    @Test
    fun readerGroupsBothParagraphsAndKeepsTheOriginalTapTarget() {
        showReader(Book(BookId("aside"), "Along the coast", emptyList(), chapters = listOf(chapter)))
        rule.onNodeWithText(label).assertIsDisplayed()
        val side = rule.onNodeWithText("Each beacon", substring = true).assertIsDisplayed()
        val body = rule.onNodeWithText("We reached", substring = true).assertIsDisplayed()
        assertTrue(side.fetchSemanticsNode().boundsInRoot.left > body.fetchSemanticsNode().boundsInRoot.left)
        capture("reader")
        side.performTouchInput { click(topLeft + Offset(8f, 12f)) }
        rule.runOnIdle { assertEquals(tokens.indexOfFirst { it.text == "Each" }, focus) }
        side.performTouchInput { click(topLeft + Offset(8f, 12f)) }
        rule.runOnIdle { assertEquals(focus, launched) }
    }

    @Test
    fun resumingMidAsideShowsTheCueUntilTheNextPassageEvenWithoutContextAssist() {
        val start = tokens.indexOfFirst { it.text == "beacon" }
        val config = RsvpConfig(
            enablePhraseChunking = false,
            contextAssistMode = RsvpContextAssistMode.OFF,
            tempoMsPerWord = 260L,
            startDelayMs = 0L,
            endDelayMs = 0L,
        )
        val fixture = RsvpDeviceFixture(tokens, config, start)
        rule.setContent {
            KairoTheme(readerTheme = ReaderTheme.DARK) { RsvpScreen(fixture.state, fixture.callbacks, fixture.dependencies) }
        }
        val cue = label
        rule.waitUntil(10_000L) { rule.onAllNodesWithText(cue).fetchSemanticsNodes().isNotEmpty() }
        capture("playback")
        val labelBounds = rule.onNodeWithText(cue, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val word = rule.onNodeWithTag("rsvp-focus-row", useUnmergedTree = true)
        val bounds = word.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Aside $labelBounds overlaps focus $bounds", labelBounds.bottom <= bounds.top || labelBounds.top >= bounds.bottom)
        rule.waitUntil(15_000L) { fixture.consumed.any { it.tokens.any { token -> token.text == "reached" } } }
        rule.onNodeWithText(cue).assertDoesNotExist()
        assertEquals(bounds.center.y, word.fetchSemanticsNode().boundsInRoot.center.y, 1f)
        capture("return")
    }

    @Test
    fun pausedLandscapeKeepsTheLabelClearOfTheFocusAndPreview() {
        rule.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        rule.waitUntil(5_000L) { rule.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE }
        val start = tokens.indexOfFirst { it.text == "flashes" }
        val config = RsvpConfig(contextAssistMode = RsvpContextAssistMode.FULL_CLAUSE, startDelayMs = 10_000L)
        val fixture = RsvpDeviceFixture(tokens, config, start)
        rule.setContent {
            KairoTheme(readerTheme = ReaderTheme.SEPIA) { RsvpScreen(fixture.state, fixture.callbacks, fixture.dependencies) }
        }
        val cue = label
        rule.waitUntil(10_000L) { rule.onAllNodesWithText(cue).fetchSemanticsNodes().isNotEmpty() }
        rule.onRoot().performTouchInput { click() }
        rule.waitUntil(5_000L) {
            rule.onAllNodesWithTag("rsvp-pause-preview", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.waitForIdle()
        capture("paused")
        val badge = rule.onNodeWithText(cue, useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val focus = rule.onNodeWithTag("rsvp-focus-row", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val preview = rule.onNodeWithTag("rsvp-pause-preview", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Aside $badge overlaps focus $focus", !badge.overlaps(focus))
        assertTrue("Aside $badge overlaps preview $preview", !badge.overlaps(preview))
    }

    private fun capture(name: String) {
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        val directory = requireNotNull(rule.activity.getExternalFilesDir("aside-review"))
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
