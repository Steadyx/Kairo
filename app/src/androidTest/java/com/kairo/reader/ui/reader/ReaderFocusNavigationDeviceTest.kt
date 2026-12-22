package com.kairo.reader.ui.reader

import android.util.Log
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kairo.reader.TestActivity
import com.kairo.reader.core.model.Book
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.ReaderTheme
import com.kairo.reader.core.model.TimedReadingMode
import com.kairo.reader.core.tokenization.Tokenizer
import com.kairo.reader.ui.theme.KairoTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderFocusNavigationDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<TestActivity>()

    @Test
    fun deepFocusRevealsTheWordInsideOneTallParagraphWithoutMovingVisibleWords() {
        val text = "First nearby " + "riverbank ".repeat(160) + "Last"
        val chapter = Chapter(0, null, "", text)
        val book = Book(BookId("tall-paragraph"), "River", emptyList(), chapters = listOf(chapter))
        val data = requireNotNull(ReaderChapterProcessor().process(chapter, Tokenizer().tokenize(chapter), 300))
        val focus = mutableIntStateOf(0)
        val navigationId = mutableIntStateOf(0)
        compose.setContent {
            KairoTheme {
                Box(Modifier.width(320.dp).height(480.dp)) {
                    ReaderScreen(
                        book = book,
                        uiState = ReaderUiState(chapterData = data, focusIndex = focus.intValue, navigationId = navigationId.intValue),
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
                        onFocusChange = {},
                        onPageChange = { _, _ -> },
                        timedReadingMode = TimedReadingMode.RSVP,
                        onStartTimedReading = { _, _ -> },
                        onSelectTimedReadingMode = { _, _ -> },
                        onChapterChange = { _, _ -> },
                        onTableOfContentsTargetSelected = {},
                        onViewportMetricsChanged = { _, _ -> },
                    )
                }
            }
        }
        val paragraph = compose.onNodeWithText("riverbank", substring = true)
        fun assertVisible(word: String): Float {
            val layouts = mutableListOf<TextLayoutResult>()
            paragraph.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            val node = paragraph.fetchSemanticsNode()
            val layout = layouts.single()
            val box = layout.getBoundingBox(layout.layoutInput.text.text.indexOf(word)).translate(node.positionInRoot)
            assertTrue("$word at $box outside ${node.boundsInRoot}", node.boundsInRoot.contains(box.center))
            return node.positionInRoot.y
        }
        val top = assertVisible("First")
        compose.runOnIdle { focus.intValue = 1 }
        assertEquals(top, assertVisible("nearby"), 1f)
        compose.runOnIdle { focus.intValue = data.tokens.lastIndex }
        assertVisible("Last")
        paragraph.onParent().performScrollToIndex(0)
        assertVisible("First")
        compose.runOnIdle { navigationId.intValue++ }
        assertVisible("Last")
        compose.runOnIdle { focus.intValue = 0 }
        assertVisible("First")
    }

    @Test
    fun navigationWithinTheSamePageScrollsToTheNewFocus() {
        val focus = mutableIntStateOf(0)
        lateinit var list: LazyListState
        compose.setContent {
            KairoTheme {
                val holder = rememberReaderListState("same-chapter-and-page", focus.intValue, 20, false)
                list = holder.listState
                LazyColumn(Modifier.height(180.dp), state = list) {
                    items(20) { index -> Text("Paragraph $index", Modifier.height(60.dp)) }
                }
            }
        }
        compose.onNodeWithText("Paragraph 0").assertIsDisplayed()
        compose.runOnIdle { focus.intValue = 12 }
        compose.waitForIdle()
        compose.runOnIdle {
            Log.i("ReaderRegression", "Navigation focus=12, first visible paragraph=${list.firstVisibleItemIndex}")
            assertEquals(12, list.firstVisibleItemIndex)
        }
        compose.onNodeWithText("Paragraph 12").assertIsDisplayed()
    }

    @Test
    fun focusingAnAlreadyVisibleParagraphDoesNotJumpTheViewport() {
        val focus = mutableIntStateOf(0)
        lateinit var list: LazyListState
        compose.setContent {
            KairoTheme {
                list = rememberReaderListState("same-page", focus.intValue, 20, false).listState
                LazyColumn(Modifier.height(180.dp), state = list) {
                    items(20) { index -> Text("Paragraph $index", Modifier.height(60.dp)) }
                }
            }
        }
        compose.runOnIdle { runBlocking { list.scrollBy(12f) } }
        val before = compose.runOnIdle { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
        compose.runOnIdle { focus.intValue = 1 }
        compose.waitForIdle()
        compose.runOnIdle {
            assertEquals(before, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset)
        }
    }
}
