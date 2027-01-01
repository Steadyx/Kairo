package com.kairo.reader.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kairo.reader.R
import com.kairo.reader.TestActivity
import com.kairo.reader.core.model.ArticleSupplement
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.SourceReference
import com.kairo.reader.core.model.TimedReadingMode
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.tokenization.TokenizerRegistry
import com.kairo.reader.data.books.BinaryBookParseRequest
import com.kairo.reader.data.books.TextFileParserEngine
import com.kairo.reader.ui.theme.KairoTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class)
class ReaderParagraphAccessibilityTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<TestActivity>()

    @Test
    fun importedHeadingDefinitionAndTableRemainAccessible() {
        val source = """
            <h2>How we read</h2><p>Use <abbr title="Rapid serial visual presentation">RSVP</abbr> here.</p>
            <table><caption>Examples</caption><tr><th>Formula</th><td>H<sub>2</sub>O</td></tr></table>
        """.trimIndent()
        val request = BinaryBookParseRequest(BookId("fixture"), source.toByteArray(), "page.html", "html")
        val chapter = TextFileParserEngine.parse(request).chapters.single()
        val tokens = TokenizerRegistry.resolve("en").tokenize(chapter)
        val paragraphs = tokens.toParagraphs()
        val table = requireNotNull(tokens.last().article).after.single() as ArticleSupplement.Table
        composeRule.setContent {
            KairoTheme {
                Column {
                    paragraphs.forEach {
                        ParagraphText(
                            ParagraphTextState(it, -1, 18f, 1f, TimedReadingMode.RSVP),
                            ParagraphTextActions({}, {}),
                        )
                    }
                    ArticleSupplementContent(table, 18f)
                }
            }
        }
        val heading = composeRule.onNodeWithText("How we read")
        assertTrue(heading.fetchSemanticsNode().config.contains(SemanticsProperties.Heading))
        val text = composeRule.onNodeWithText("Use RSVP here.")
        val label = composeRule.activity.getString(R.string.article_definition, "RSVP")
        assertTrue(text.fetchSemanticsNode().config[SemanticsActions.CustomActions].any { it.label == label })
        text.performTapAtTextOffset(5)
        composeRule.onNodeWithText("Rapid serial visual presentation").assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.content_desc_close)).performClick()
        composeRule.onNodeWithText("H₂O").assertDoesNotExist()
        composeRule.onNodeWithText("Examples").performClick()
        composeRule.onNodeWithText("H₂O").assertIsDisplayed()
        composeRule.onNodeWithText("Examples").performClick()
        composeRule.onNodeWithText("H₂O").assertDoesNotExist()
    }

    @Test
    fun horizontalScrollingInsideATableDoesNotTurnThePage() {
        val table = ArticleSupplement.Table("Results", listOf(List(4) { ArticleSupplement.Cell("Cell $it", false) }))
        val gestures = ReaderGestureState("article", false, 0, MutableSharedFlow()) { true }
        var page = 0
        val actions = ReaderGestureActions({ page-- }, { page++ }, { _, _ -> })
        composeRule.setContent {
            KairoTheme {
                Box(Modifier.width(220.dp).readerPageGestures(gestures, actions)) {
                    ArticleSupplementContent(table, 18f)
                }
            }
        }
        composeRule.onNodeWithText("Results").performClick()
        composeRule.onNodeWithText("Cell 0").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals(0, page)
        composeRule.onNodeWithText("Cell 3").assertIsDisplayed()
        composeRule.onNodeWithText("Results").performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals(1, page)
    }

    @Test
    fun orderedListMarkersStayOnOneLineInLargeRtlText() {
        val html = "<ol start='11'><li>اختر كتابًا تحبه.</li></ol>"
        val request = BinaryBookParseRequest(BookId("fixture"), html.toByteArray(), "page.html", "html")
        val chapter = TextFileParserEngine.parse(request).chapters.single()
        val paragraph = TokenizerRegistry.resolve("ar").tokenize(chapter).toParagraphs().single()
        composeRule.setContent {
            KairoTheme {
                CompositionLocalProvider(
                    LocalLayoutDirection provides LayoutDirection.Rtl,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f),
                ) {
                    ParagraphText(
                        ParagraphTextState(paragraph, -1, 18f, 1f, TimedReadingMode.RSVP),
                        ParagraphTextActions({}, {}),
                    )
                }
            }
        }
        val marker = composeRule.onNodeWithText("11.").assertIsDisplayed().textLayoutResult()
        assertEquals(1, marker.lineCount)
        assertTrue(!marker.isLineEllipsized(0))
    }

    @Test
    fun paragraphExposesClickLongClickAndSelectionActionsToTalkBack() {
        val selection = mutableStateOf<IntRange?>(null)
        var startedAt: Int? = null
        var timedReadingAt: Int? = null
        var extendedTo: Int? = null
        var cancelled = false
        composeRule.setContent {
            KairoTheme {
                ParagraphText(
                    state =
                    ParagraphTextState(
                        paragraph =
                        Paragraph(
                            tokens =
                            listOf(
                                Token("One", TokenType.WORD),
                                Token("two", TokenType.WORD),
                            ),
                            startIndex = 0,
                        ),
                        focusIndex = 0,
                        fontSizeSp = 18f,
                        textBrightness = 1f,
                        timedReadingMode = TimedReadingMode.RSVP,
                        selectionRange = selection.value,
                    ),
                    actions =
                    ParagraphTextActions(
                        onFocusChange = {},
                        onStartTimedReading = { timedReadingAt = it },
                        onSelectionStart = { tokenIndex ->
                            startedAt = tokenIndex
                            selection.value = tokenIndex..tokenIndex
                        },
                        onSelectionExtend = { extendedTo = it },
                        onSelectionCancel = { cancelled = true },
                    ),
                )
            }
        }

        val paragraph = composeRule.onNodeWithText("One two")
        paragraph.assertHasClickAction()
        paragraph.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.runOnIdle { assertEquals(0, timedReadingAt) }
        paragraph.performSemanticsAction(SemanticsActions.OnLongClick)
        composeRule.runOnIdle { assertEquals(0, startedAt) }

        val extendLabel =
            composeRule.activity.getString(R.string.reader_extend_selection_forward_action)
        composeRule.runOnIdle {
            val actions = paragraph.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertTrue(actions.first { it.label == extendLabel }.action())
        }
        composeRule.runOnIdle { assertEquals(1, extendedTo) }

        val cancelLabel = composeRule.activity.getString(R.string.reader_cancel_selection_action)
        composeRule.runOnIdle {
            val actions = paragraph.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertTrue(actions.first { it.label == cancelLabel }.action())
        }
        composeRule.runOnIdle { assertTrue(cancelled) }
    }

    @Test
    fun physicalTapUsesTouchedChapterLinkBeforeParagraphActions() {
        var selectedChapter: Int? = null
        var selectedOffset: Int? = null
        var focusChanges = 0
        var timedReadingStarts = 0
        composeRule.setContent {
            KairoTheme {
                ParagraphText(
                    state =
                    ParagraphTextState(
                        paragraph =
                        Paragraph(
                            tokens =
                            listOf(
                                Token(
                                    text = "Chapter",
                                    type = TokenType.WORD,
                                    linkChapterIndex = 3,
                                    linkCharacterOffset = 23,
                                ),
                                Token("One", TokenType.WORD),
                            ),
                            startIndex = 0,
                        ),
                        focusIndex = 0,
                        fontSizeSp = 18f,
                        textBrightness = 1f,
                        timedReadingMode = TimedReadingMode.RSVP,
                    ),
                    actions =
                    ParagraphTextActions(
                        onFocusChange = { focusChanges += 1 },
                        onStartTimedReading = { timedReadingStarts += 1 },
                        onChapterSelected = { chapter, offset ->
                            selectedChapter = chapter
                            selectedOffset = offset
                        },
                    ),
                )
            }
        }

        composeRule.onNodeWithText("Chapter One").performTapAtTextOffset(2)

        composeRule.runOnIdle {
            assertEquals(3, selectedChapter)
            assertEquals(23, selectedOffset)
            assertEquals(0, focusChanges)
            assertEquals(0, timedReadingStarts)
        }
    }

    @Test
    fun denseCitationsRemainAccessibleWithinTheAndroidActionLimit() {
        val notes = (1..32).map { SourceReference(it.toString(), "Source $it") }
        val tokens = listOf(Token("Claim", TokenType.WORD, references = notes))
        composeRule.setContent {
            KairoTheme {
                ParagraphText(
                    ParagraphTextState(Paragraph(tokens, 0), 0, 18f, 1f, TimedReadingMode.RSVP),
                    ParagraphTextActions({}, {}),
                )
            }
        }
        val paragraph = composeRule.onNodeWithText("Claim", substring = true)
        val action = paragraph.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals(composeRule.activity.getString(R.string.article_references), action.label)
        composeRule.runOnIdle { assertTrue(action.action()) }
        composeRule.onNodeWithText("[1] Source 1").assertIsDisplayed()
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(31)
        composeRule.onNodeWithText("[32] Source 32").assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.content_desc_close)).performClick()
        paragraph.performTapAtTextOffset(6)
        composeRule.onNodeWithText("Source 1").assertIsDisplayed()
    }

    @Test
    fun citationsOpenIndependentlyByTapOrAccessibilityActionWithoutMovingFocus() {
        val references = listOf(SourceReference("2", "First source"), SourceReference("3", "Second source"))
        val tokens = listOf(Token("Claim", TokenType.WORD), Token(".", TokenType.PUNCTUATION, references = references))
        composeRule.setContent {
            KairoTheme {
                ParagraphText(
                    state = ParagraphTextState(Paragraph(tokens, 0), 0, 18f, 1f, TimedReadingMode.RSVP),
                    actions = ParagraphTextActions(
                        onFocusChange = { error("Reference changed focus") },
                        onStartTimedReading = { error("Reference started playback") },
                    ),
                )
            }
        }
        val paragraph = composeRule.onNodeWithText("Claim.[2][3]")
        paragraph.performTapAtTextOffset(10)
        composeRule.onNodeWithText("Second source").assertIsDisplayed()
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.content_desc_close)).performClick()
        val label = composeRule.activity.getString(R.string.reader_reference, "[2]")
        composeRule.runOnIdle {
            val actions = paragraph.fetchSemanticsNode().config[SemanticsActions.CustomActions]
            assertTrue(actions.first { it.label == label }.action())
        }
        composeRule.onNodeWithText("First source").assertIsDisplayed()
    }

    @Test
    fun physicalTapsFocusTouchedWordThenStartTimedReadingExactlyOnce() {
        val focusIndex = mutableStateOf(0)
        var timedReadingStarts = 0
        var timedReadingAt: Int? = null
        composeRule.setContent {
            KairoTheme {
                ParagraphText(
                    state =
                    ParagraphTextState(
                        paragraph =
                        Paragraph(
                            tokens =
                            listOf(
                                Token("One", TokenType.WORD),
                                Token("two", TokenType.WORD),
                            ),
                            startIndex = 0,
                        ),
                        focusIndex = focusIndex.value,
                        fontSizeSp = 18f,
                        textBrightness = 1f,
                        timedReadingMode = TimedReadingMode.RSVP,
                    ),
                    actions =
                    ParagraphTextActions(
                        onFocusChange = { focusIndex.value = it },
                        onStartTimedReading = {
                            timedReadingStarts += 1
                            timedReadingAt = it
                        },
                    ),
                )
            }
        }

        val paragraph = composeRule.onNodeWithText("One two")
        paragraph.performTapAtTextOffset(5)
        composeRule.runOnIdle {
            assertEquals(1, focusIndex.value)
            assertEquals(0, timedReadingStarts)
        }

        paragraph.performTapAtTextOffset(5)
        composeRule.runOnIdle {
            assertEquals(1, timedReadingStarts)
            assertEquals(1, timedReadingAt)
        }
    }

    @Test
    fun physicalLongPressFocusesAndSelectsTouchedWord() {
        val focusIndex = mutableStateOf(0)
        var selectionStart: Int? = null
        composeRule.setContent {
            KairoTheme {
                ParagraphText(
                    state =
                    ParagraphTextState(
                        paragraph =
                        Paragraph(
                            tokens =
                            listOf(
                                Token("One", TokenType.WORD),
                                Token("two", TokenType.WORD),
                            ),
                            startIndex = 0,
                        ),
                        focusIndex = focusIndex.value,
                        fontSizeSp = 18f,
                        textBrightness = 1f,
                        timedReadingMode = TimedReadingMode.RSVP,
                    ),
                    actions =
                    ParagraphTextActions(
                        onFocusChange = { focusIndex.value = it },
                        onStartTimedReading = {},
                        onSelectionStart = { selectionStart = it },
                    ),
                )
            }
        }

        composeRule.onNodeWithText("One two").performLongPressAtTextOffset(5)

        composeRule.runOnIdle {
            assertEquals(1, focusIndex.value)
            assertEquals(1, selectionStart)
        }
    }

    @Test
    fun focusedParagraphActivatesTimedReadingOnceForHardwareKeys() {
        var timedReadingStarts = 0
        var timedReadingAt: Int? = null
        composeRule.setContent {
            KairoTheme {
                ParagraphText(
                    state =
                    ParagraphTextState(
                        paragraph =
                        Paragraph(
                            tokens = listOf(Token("One", TokenType.WORD)),
                            startIndex = 4,
                        ),
                        focusIndex = 4,
                        fontSizeSp = 18f,
                        textBrightness = 1f,
                        timedReadingMode = TimedReadingMode.RSVP,
                    ),
                    actions =
                    ParagraphTextActions(
                        onFocusChange = {},
                        onStartTimedReading = { tokenIndex ->
                            timedReadingStarts += 1
                            timedReadingAt = tokenIndex
                        },
                    ),
                )
            }
        }

        val paragraph = composeRule.onNodeWithText("One").requestFocus().assertIsFocused()
        listOf(Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionCenter)
            .forEachIndexed { index, key ->
                paragraph.performKeyInput {
                    keyDown(key)
                    keyUp(key)
                }
                composeRule.runOnIdle {
                    assertEquals(index + 1, timedReadingStarts)
                    assertEquals(4, timedReadingAt)
                }
            }
    }

    private fun SemanticsNodeInteraction.performTapAtTextOffset(offset: Int) {
        val layoutResult = textLayoutResult()
        performTouchInput { click(layoutResult.getBoundingBox(offset).center) }
    }

    private fun SemanticsNodeInteraction.performLongPressAtTextOffset(offset: Int) {
        val layoutResult = textLayoutResult()
        performTouchInput { longClick(layoutResult.getBoundingBox(offset).center) }
    }

    private fun SemanticsNodeInteraction.textLayoutResult(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            assertTrue(action(results))
        }
        return results.single()
    }
}
