package com.kairo.reader.ui.rsvp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.kairo.reader.R
import com.kairo.reader.core.model.ArticleSupplement
import com.kairo.reader.core.model.RsvpFrame
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.ui.reader.FullScreenImageViewer
import com.kairo.reader.ui.reader.InlineImageBlock

internal fun List<Token>.hasArticleFigures(): Boolean = any { token ->
    token.article?.let { style ->
        style.before.any { it is ArticleSupplement.Figure } || style.after.any { it is ArticleSupplement.Figure }
    } == true
}

private fun List<Token>.figuresAt(index: Int): List<ArticleSupplement.Figure> {
    val extras = if (index == size) lastOrNull()?.article?.after else getOrNull(index)?.article?.before
    return if (extras.isNullOrEmpty()) emptyList() else extras.filterIsInstance<ArticleSupplement.Figure>()
}

// A figure belongs to a source boundary, never to an extra frame or a word-part cursor.
internal fun pauseAtArticleFigure(context: RsvpUiContext, frame: RsvpFrame, atEnd: Boolean = false): Boolean {
    val runtime = context.runtime
    if (!runtime.isPlaying || !runtime.pauseOnFigures || context.presentationMode != ReadingPresentationMode.RSVP) return false
    if (!atEnd && frame.tokens.none { it.type == TokenType.WORD }) return false
    val tokens = context.state.book.tokens
    var anchor = if (atEnd) tokens.size else frame.originalTokenIndex
    if (!atEnd) {
        if (anchor !in tokens.indices) return false
        while (tokens.getOrNull(anchor - 1)?.type == TokenType.PUNCTUATION && tokens[anchor].article?.before.isNullOrEmpty()) {
            anchor--
        }
    }
    if (anchor == runtime.lastFigureIndex) return false
    runtime.lastFigureIndex = -1
    if (tokens.figuresAt(anchor).isEmpty()) return false
    runtime.isPlaying = false
    runtime.scheduledFrameIndex = -1
    runtime.nextFrameAtMs = 0L
    runtime.pendingFigureIndex = anchor
    context.callbacks.playback.onPositionChanged(currentResumePoint(context))
    return true
}

internal fun dismissArticleFigures(context: RsvpUiContext, resume: Boolean) {
    val runtime = context.runtime
    val index = runtime.pendingFigureIndex
    if (index < 0) return
    runtime.lastFigureIndex = index
    runtime.pendingFigureIndex = -1
    when {
        index == context.state.book.tokens.size -> completePlayback(context)
        resume -> resumePlayback(runtime)
        else -> runtime.showControls = true
    }
}

@Composable
internal fun RsvpArticleFigures(context: RsvpUiContext) {
    val tokens = context.state.book.tokens
    val anchor = context.runtime.pendingFigureIndex
    val figures = remember(tokens, anchor) { tokens.figuresAt(anchor) }
    var fullScreen by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = { dismissArticleFigures(context, resume = false) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (figure in figures) {
                    if (figure.path != null) {
                        InlineImageBlock(figure.path, null, onOpen = { fullScreen = it }, description = figure.alt)
                    }
                    val caption = figure.caption.ifBlank { figure.alt }
                    if (caption.isNotBlank()) Text(caption)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { dismissArticleFigures(context, resume = true) }) {
                Text(stringResource(if (anchor == tokens.size) R.string.content_desc_close else R.string.article_continue))
            }
        },
    )
    fullScreen?.let { FullScreenImageViewer(it) { fullScreen = null } }
}
