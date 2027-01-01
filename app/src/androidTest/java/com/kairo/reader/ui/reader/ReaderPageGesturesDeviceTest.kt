package com.kairo.reader.ui.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kairo.reader.TestActivity
import com.kairo.reader.core.model.ArticleSupplement
import com.kairo.reader.core.model.TimedReadingMode
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.ui.theme.KairoTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReaderPageGesturesDeviceTest {
    @get:Rule
    val compose = createAndroidComposeRule<TestActivity>()

    private var page = 0
    private var enabled = true
    private val commands = MutableSharedFlow<InvertedScrollCommand>(replay = 1)

    private fun setPage(inverted: Boolean = false, content: @Composable () -> Unit) {
        val gestures = ReaderGestureState("article", inverted, 0, commands) { enabled }
        val actions = ReaderGestureActions({ page-- }, { page++ }, { _, _ -> })
        compose.setContent {
            KairoTheme { ReaderPageSurface(Modifier.size(300.dp), gestures, actions, content) }
        }
    }

    @Test
    fun angledPageSwipesOverTextDoNotScrollOrActivateWords() {
        val paragraph = Paragraph(List(180) { Token("riverbank", TokenType.WORD) }, 0)
        val list = LazyListState()
        var taps = 0
        setPage {
            LazyColumn(state = list) {
                item {
                    ParagraphText(
                        ParagraphTextState(paragraph, 0, 18f, 1f, TimedReadingMode.RSVP),
                        ParagraphTextActions({ taps++ }, { taps++ }),
                    )
                }
            }
        }
        val body = compose.onNode(hasScrollToIndexAction())
        body.performTouchInput { swipe(percentOffset(0.9f, 0.6f), percentOffset(0.1f, 0.45f)) }
        compose.runOnIdle {
            assertEquals(1, page)
            assertEquals(0, list.firstVisibleItemScrollOffset)
        }
        // A quick flick can cross both touch thresholds on the first move.
        body.performTouchInput {
            down(percentOffset(0.1f, 0.6f))
            moveTo(percentOffset(0.9f, 0.45f))
            up()
        }
        compose.runOnIdle {
            assertEquals(0, page)
            assertEquals(0, taps)
            assertEquals(0, list.firstVisibleItemScrollOffset)
        }
        body.performTouchInput {
            down(center)
            moveTo(percentOffset(0.85f, 0.5f))
            moveTo(center)
            up()
        }
        compose.runOnIdle {
            assertEquals(0, page)
            assertEquals(0, taps)
        }
        body.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, taps) }
        body.performTouchInput { swipe(percentOffset(0.6f, 0.9f), percentOffset(0.45f, 0.1f)) }
        compose.runOnIdle {
            assertEquals(0, page)
            assertTrue(list.firstVisibleItemScrollOffset > 0)
        }
    }

    @Test
    fun horizontalScrollingInsideATableDoesNotTurnThePage() {
        val table = ArticleSupplement.Table("Results", listOf(List(4) { ArticleSupplement.Cell("Cell $it", false) }))
        setPage { ArticleSupplementContent(table, 18f) }
        val heading = compose.onNodeWithText("Results")
        heading.performClick()
        val cells = compose.onNode(hasScrollToIndexAction())
        cells.performTouchInput { swipeLeft() }
        compose.onNodeWithText("Cell 3").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, page) }
        cells.performTouchInput { swipeRight() }
        compose.onNodeWithText("Cell 0").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, page) }
        cells.performTouchInput {
            down(percentOffset(0.9f, 0.75f))
            moveTo(percentOffset(0.1f, 0.25f))
            up()
        }
        compose.runOnIdle { assertEquals(0, page) }
        heading.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(1, page) }
        compose.onNodeWithText("Cell 0").assertExists()
    }

    @Test
    fun onlyCodeThatOverflowsKeepsHorizontalSwipes() {
        val wide = "variable + ".repeat(12)
        setPage {
            Column {
                ArticleSupplementContent(ArticleSupplement.Code(wide), 18f)
                ArticleSupplementContent(ArticleSupplement.Code("return value"), 18f)
            }
        }
        val code = compose.onNodeWithText(wide)
        val start = code.fetchSemanticsNode().positionInRoot.x
        code.performTouchInput { swipeLeft() }
        assertTrue(code.fetchSemanticsNode().positionInRoot.x < start)
        compose.runOnIdle { assertEquals(0, page) }
        compose.onNodeWithText("return value").performTouchInput { swipeRight() }
        compose.runOnIdle { assertEquals(-1, page) }
    }

    @Test
    fun invertedScrollingStillHonoursPassageSelection() {
        setPage(inverted = true) { Text("Article", Modifier.size(300.dp)) }
        val body = compose.onNodeWithText("Article")
        body.performTouchInput { swipeUp() }
        compose.runOnIdle {
            assertTrue(commands.replayCache.isNotEmpty())
            assertEquals(0, page)
            enabled = false
        }
        body.performTouchInput { swipeLeft() }
        compose.runOnIdle {
            assertEquals(0, page)
            enabled = true
        }
        body.performTouchInput { swipeLeft() }
        compose.runOnIdle { assertEquals(1, page) }
    }
}
