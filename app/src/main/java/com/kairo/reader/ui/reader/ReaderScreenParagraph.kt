package com.kairo.reader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kairo.reader.R
import com.kairo.reader.core.model.RsvpConfigConstraints
import com.kairo.reader.core.model.SavedAnnotation
import com.kairo.reader.core.model.TimedReadingMode
import com.kairo.reader.ui.theme.LocalProtectReadingContrast
import com.kairo.reader.ui.theme.LocalReaderFont
import com.kairo.reader.ui.theme.composeFontFamily
import com.kairo.reader.ui.theme.readingColor

@Composable
internal fun ParagraphText(
    state: ParagraphTextState,
    actions: ParagraphTextActions,
) {
    val paragraph = state.paragraph
    val article = paragraph.tokens.firstOrNull()?.article
    val headingLevel = article?.heading ?: 0
    val fontSizeSp = state.fontSizeSp * articleHeadingScale(headingLevel)
    val textBrightness = state.textBrightness
    val baseStyle =
        TextStyle(
            fontFamily = LocalReaderFont.current.composeFontFamily(),
            fontSize = fontSizeSp.sp,
            lineHeight = (fontSizeSp * if (headingLevel > 0) HEADING_LEADING else BODY_LEADING).sp,
            fontWeight = if (headingLevel > 0) FontWeight.Bold else null,
            color = readingColor(
                MaterialTheme.colorScheme.onBackground.copy(
                    alpha =
                    textBrightness.coerceIn(
                        RsvpConfigConstraints.MIN_TEXT_BRIGHTNESS.toFloat(),
                        RsvpConfigConstraints.MAX_TEXT_BRIGHTNESS.toFloat(),
                    ),
                )
            ),

        )
    val indentBody = paragraph.asideId == 0 && headingLevel == 0 && article?.quotation != true && (article?.listDepth ?: 0) == 0
    val paragraphIndent =
        remember(fontSizeSp, indentBody) {
            val indent = if (indentBody) fontSizeSp * PARAGRAPH_INDENT_FACTOR else 0f
            ParagraphStyle(textIndent = TextIndent(firstLine = indent.sp))
        }
    ArticleParagraphFrame(article, baseStyle) { top ->
        ParagraphBody(state, actions, baseStyle, paragraphIndent, headingLevel, top)
    }
}

// Rich text spans, focus semantics, and tap geometry must be built in one AnnotatedString layout pass.
@Suppress("LongMethod")
@Composable
private fun ParagraphBody(
    state: ParagraphTextState,
    actions: ParagraphTextActions,
    baseStyle: TextStyle,
    paragraphIndent: ParagraphStyle,
    headingLevel: Int,
    top: Float,
) {
    val paragraph = state.paragraph
    val focusIndex = state.focusIndex
    val protectContrast = LocalProtectReadingContrast.current
    val pageBackground = MaterialTheme.colorScheme.background
    val spanContrast = remember(pageBackground) { ReaderSpanContrast(pageBackground) }
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val focusStyle =
        remember(primary) {
            SpanStyle(
                fontWeight = FontWeight.Bold,
                color = primary.copy(alpha = 0.95f),
                background = primary.copy(alpha = 0.16f),
            )
        }
    val linkStyle =
        remember(tertiary) {
            SpanStyle(
                color = tertiary,
                textDecoration = TextDecoration.Underline,
            )
        }
    val localFocusIndex =
        remember(paragraph.startIndex, paragraph.tokens.size, focusIndex) {
            resolveParagraphFocusIndex(paragraph, focusIndex)
        }

    val spanStyles = ReaderSpanStyles(baseStyle.color, focusStyle, linkStyle)
    val visualContent =
        remember(
            paragraph.tokens,
            paragraph.startIndex,
            localFocusIndex,
            focusStyle,
            linkStyle,
            paragraphIndent,
            state.nonInteractiveChapterLinkTargets,
            state.savedAnnotations,
            state.selectionRange,
            state.searchMatchRange,
            protectContrast,
            spanContrast,
            baseStyle.color,
        ) {
            buildReaderParagraphVisualContent(
                state,
                localFocusIndex,
                spanStyles,
                paragraphIndent,
                if (protectContrast) spanContrast else null
            )
        }

    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }
    var references by remember(paragraph) { mutableStateOf(emptyList<AnnotatedString.Range<String>>()) }
    val currentAnnotated by rememberUpdatedState(visualContent.text)
    val currentFocusIndex by rememberUpdatedState(focusIndex)
    val currentActions by rememberUpdatedState(actions)
    val currentSelectionRange by rememberUpdatedState(state.selectionRange)
    val timedReadingModeLabel =
        stringResource(
            when (state.timedReadingMode) {
                TimedReadingMode.RSVP -> R.string.timed_reading_mode_rsvp
                TimedReadingMode.BIONIC -> R.string.timed_reading_mode_bionic
            },
        )
    val startTimedReadingActionLabel =
        stringResource(R.string.reader_start_timed_reading_action, timedReadingModeLabel)
    val startSelectionActionLabel = stringResource(R.string.reader_start_selection_action)
    val extendSelectionBackwardLabel = stringResource(R.string.reader_extend_selection_backward_action)
    val extendSelectionForwardLabel = stringResource(R.string.reader_extend_selection_forward_action)
    val asideLabel = if (paragraph.asideId != 0) stringResource(R.string.reader_aside) else null
    val cancelSelectionLabel = stringResource(R.string.reader_cancel_selection_action)

    val referenceActions = referenceActions(visualContent.text) { references = it }
    if (references.isNotEmpty()) {
        ReaderReferenceDialog(visualContent.text, references) { references = emptyList() }
    }

    Text(
        text = visualContent.text,
        style = baseStyle,
        modifier =
        Modifier
            .fillMaxWidth()
            .drawReaderInlineHighlights(
                layoutResult = { layoutResult },
                highlights = { visualContent.highlights },
            )
            .pointerInput(paragraph) {
                detectTapGestures(
                    onTap = { position ->
                        val layout = layoutResult ?: return@detectTapGestures
                        val annotations = currentAnnotated
                        val offset = layout.getOffsetForPosition(position).coerceIn(
                            0,
                            (
                                annotations.length -
                                    1
                                ).coerceAtLeast(0)
                        )

                        annotations.sourceNotes(offset, offset).firstOrNull()?.takeIf { currentSelectionRange == null }?.let {
                            references = listOf(it)
                            return@detectTapGestures
                        }
                        // First check for chapter link tap
                        val linkHit = annotations.getStringAnnotations(
                            "chapterLink",
                            offset,
                            offset
                        ).firstOrNull()
                        val chapterSelected = currentActions.onChapterSelected
                        if (linkHit != null && chapterSelected != null) {
                            val chapterIndex = linkHit.item.substringBefore(':').toIntOrNull()
                            val characterOffset = linkHit.item.substringAfter(':', "").toIntOrNull()
                            if (chapterIndex != null) {
                                chapterSelected(chapterIndex, characterOffset)
                                return@detectTapGestures
                            }
                        }

                        // Otherwise handle normal token tap
                        val hit =
                            annotations.getStringAnnotations(
                                "tokenIndex",
                                offset,
                                offset
                            ).firstOrNull()
                                ?: return@detectTapGestures
                        val tokenIndex = hit.item.toIntOrNull() ?: return@detectTapGestures
                        if (currentSelectionRange != null) {
                            currentActions.onSelectionExtend(tokenIndex)
                            return@detectTapGestures
                        }
                        if (tokenIndex ==
                            currentFocusIndex
                        ) {
                            currentActions.onStartTimedReading(tokenIndex)
                        } else {
                            currentActions.onFocusChange(tokenIndex)
                        }
                    },
                    onLongPress = { position ->
                        val layout = layoutResult ?: return@detectTapGestures
                        val annotations = currentAnnotated
                        val offset = layout.getOffsetForPosition(position).coerceIn(
                            0,
                            (
                                annotations.length -
                                    1
                                ).coerceAtLeast(0)
                        )
                        val hit =
                            annotations.getStringAnnotations(
                                "tokenIndex",
                                offset,
                                offset
                            ).firstOrNull()
                                ?: return@detectTapGestures
                        val tokenIndex = hit.item.toIntOrNull() ?: return@detectTapGestures
                        if (tokenIndex != currentFocusIndex) currentActions.onFocusChange(tokenIndex)
                        currentActions.onSelectionStart(tokenIndex)
                    },
                )
            }
            .onKeyEvent { event ->
                handleParagraphActivationKey(
                    event = event,
                    focusIndex = currentFocusIndex,
                    onStartTimedReading = currentActions.onStartTimedReading,
                )
            }
            .focusable()
            .semantics {
                role = Role.Button
                if (headingLevel > 0) heading()
                if (asideLabel != null) stateDescription = asideLabel
                onClick(label = startTimedReadingActionLabel) {
                    if (currentFocusIndex >= 0) {
                        currentActions.onStartTimedReading(currentFocusIndex)
                        true
                    } else {
                        false
                    }
                }
                onLongClick(label = startSelectionActionLabel) {
                    if (currentFocusIndex >= 0) {
                        currentActions.onSelectionStart(currentFocusIndex)
                        true
                    } else {
                        false
                    }
                }
                val selectionRange = currentSelectionRange
                if (selectionRange == null) {
                    if (referenceActions.isNotEmpty()) customActions = referenceActions
                } else {
                    customActions =
                        listOf(
                            CustomAccessibilityAction(extendSelectionBackwardLabel) {
                                val target =
                                    (selectionRange.first - 1).coerceAtLeast(paragraph.startIndex)
                                currentActions.onSelectionExtend(target)
                                true
                            },
                            CustomAccessibilityAction(extendSelectionForwardLabel) {
                                val target =
                                    (selectionRange.last + 1)
                                        .coerceAtMost(paragraph.startIndex + paragraph.tokens.lastIndex)
                                currentActions.onSelectionExtend(target)
                                true
                            },
                            CustomAccessibilityAction(cancelSelectionLabel) {
                                currentActions.onSelectionCancel()
                                true
                            },
                        )
                }
            },
        onTextLayout = { layout ->
            layoutResult = layout
            visualContent.focusOffset?.let { actions.onFocusBounds(layout.getBoundingBox(it).translate(0f, top)) }
        },
    )
    paragraph.tokens.forEachIndexed { index, token ->
        val note = token.linkedAside ?: return@forEachIndexed
        Spacer(Modifier.height(8.dp))
        ReaderAside(note.tokens.first().asideId, null, 0.dp) {
            Text(
                text = "${note.marker}. ${note.text}",
                style = baseStyle,
                modifier = Modifier.clickable(onClickLabel = startTimedReadingActionLabel) {
                    actions.onStartTimedReading(paragraph.startIndex + index)
                },
            )
        }
    }
}

@Composable
private fun sourceNoteTitle(tag: String, label: String): String =
    if (tag == DEFINITION_TAG) stringResource(R.string.article_definition, label) else stringResource(R.string.reader_reference, label)

// Compose rejects 32 or more custom actions on a single accessibility node.
private const val REFERENCE_ACTION_LIMIT = 31

@Composable
private fun referenceActions(
    text: AnnotatedString,
    onOpen: (List<AnnotatedString.Range<String>>) -> Unit,
): List<CustomAccessibilityAction> {
    val notes = remember(text) {
        text.sourceNotes(0, text.length).distinctBy { text.text.substring(it.start, it.end) to it.item }
    }
    if (notes.size > REFERENCE_ACTION_LIMIT) {
        return listOf(
            CustomAccessibilityAction(stringResource(R.string.article_references)) {
                onOpen(notes)
                true
            }
        )
    }
    return notes.map { note ->
        CustomAccessibilityAction(sourceNoteTitle(note.tag, text.text.substring(note.start, note.end))) {
            onOpen(listOf(note))
            true
        }
    }
}

@Composable
private fun ReaderReferenceDialog(text: AnnotatedString, notes: List<AnnotatedString.Range<String>>, onDismiss: () -> Unit) {
    val title = notes.singleOrNull()?.let { sourceNoteTitle(it.tag, text.text.substring(it.start, it.end)) }
        ?: stringResource(R.string.article_references)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            SelectionContainer {
                LazyColumn {
                    items(notes) { note ->
                        val label = if (notes.size == 1) "" else text.text.substring(note.start, note.end) + " "
                        Text(label + note.item, modifier = Modifier.padding(bottom = 8.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.content_desc_close)) } },
    )
}

private fun resolveParagraphFocusIndex(paragraph: Paragraph, focusIndex: Int): Int =
    (focusIndex - paragraph.startIndex).takeIf { it in paragraph.tokens.indices } ?: NO_PARAGRAPH_FOCUS

private fun handleParagraphActivationKey(
    event: KeyEvent,
    focusIndex: Int,
    onStartTimedReading: (Int) -> Unit,
): Boolean {
    val isActivationKey =
        event.key == Key.Enter ||
            event.key == Key.NumPadEnter ||
            event.key == Key.Spacebar ||
            event.key == Key.DirectionCenter
    if (!isActivationKey || focusIndex < 0) return false
    if (event.type == KeyEventType.KeyUp) onStartTimedReading(focusIndex)
    return true
}

internal data class ParagraphTextState(
    val paragraph: Paragraph,
    val focusIndex: Int,
    val fontSizeSp: Float,
    val textBrightness: Float,
    val timedReadingMode: TimedReadingMode,
    val nonInteractiveChapterLinkTargets: Set<Int> = emptySet(),
    val savedAnnotations: List<SavedAnnotation> = emptyList(),
    val selectionRange: IntRange? = null,
    val searchMatchRange: IntRange? = null,
)

internal data class ParagraphTextActions(
    val onFocusChange: (Int) -> Unit,
    val onStartTimedReading: (Int) -> Unit,
    val onChapterSelected: ((Int, Int?) -> Unit)? = null,
    val onSelectionStart: (Int) -> Unit = {},
    val onSelectionExtend: (Int) -> Unit = {},
    val onSelectionCancel: () -> Unit = {},
    val onFocusBounds: (Rect) -> Unit = {},
)

private const val HEADING_LEADING = 1.23f
private const val BODY_LEADING = 1.5f
private const val PARAGRAPH_INDENT_FACTOR = 0.55f

private const val NO_PARAGRAPH_FOCUS = -1
