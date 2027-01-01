package com.kairo.reader.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kairo.reader.R
import com.kairo.reader.core.model.ArticleStyle
import com.kairo.reader.core.model.ArticleSupplement
import com.kairo.reader.ui.theme.LocalReaderFont
import com.kairo.reader.ui.theme.composeFontFamily
import com.kairo.reader.ui.theme.readingColor

// Each index is the type scale for its HTML heading level. Index zero is body text.
@Suppress("MagicNumber")
private val HEADING_SCALES = floatArrayOf(1f, 1.58f, 1.36f, 1.2f, 1.12f, 1.06f, 1f)
private const val MAX_INDENT_LEVEL = 4
private val INDENT_STEP = 12.dp
private const val MIN_CELL_EM = 8
private const val MARKER_WIDTH_EM = 1.5f
private const val SMALL_CODE_LINES = 6
private const val SUPPORTING_SCALE = 0.91f
private const val SUPPORTING_LEADING = 1.44f

internal fun articleHeadingScale(level: Int): Float = HEADING_SCALES.getOrNull(level) ?: 1f

@Composable
internal fun ArticleParagraphFrame(article: ArticleStyle?, style: TextStyle, content: @Composable (Float) -> Unit) {
    if (article == null || (article.listDepth == 0 && !article.quotation && article.heading == 0)) {
        content(0f)
        return
    }
    val top = when (article.heading) {
        1, 2 -> 16.dp
        0 -> 0.dp
        else -> 8.dp
    }
    val inset = INDENT_STEP * (article.listDepth - 1).coerceIn(0, MAX_INDENT_LEVEL)
    val accent = readingColor(MaterialTheme.colorScheme.primary)
    val quote = if (article.quotation) {
        Modifier.drawBehind {
            val width = 2.dp.toPx()
            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - width / 2 else width / 2
            drawLine(accent, Offset(x, 0f), Offset(x, size.height), width)
        }.padding(start = 16.dp, end = 8.dp)
    } else {
        Modifier
    }
    Row(Modifier.fillMaxWidth().padding(top = top, start = inset).then(quote)) {
        if (article.listDepth > 0) {
            val width = with(LocalDensity.current) { (style.fontSize * MARKER_WIDTH_EM).toDp().coerceIn(20.dp, 80.dp) }
            Text(
                article.marker.orEmpty(),
                style = style,
                textAlign = TextAlign.End,
                softWrap = false,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = accent,
                modifier = Modifier.padding(end = 8.dp).widthIn(min = width, max = 80.dp),
            )
        }
        content(with(LocalDensity.current) { top.toPx() })
    }
}

@Composable
internal fun ArticleCaption(caption: String, fontSizeSp: Float) {
    if (caption.isBlank()) return
    Text(
        caption,
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
        style = articleSupportingStyle(fontSizeSp),
        fontStyle = FontStyle.Italic,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun articleSupportingStyle(fontSizeSp: Float): TextStyle {
    val size = fontSizeSp * SUPPORTING_SCALE
    return TextStyle(
        fontFamily = LocalReaderFont.current.composeFontFamily(),
        fontSize = size.sp,
        lineHeight = (size * SUPPORTING_LEADING).sp,
        color = readingColor(MaterialTheme.colorScheme.onSurfaceVariant),
    )
}

@Composable
internal fun ArticleSupplementContent(content: ArticleSupplement, fontSizeSp: Float) {
    val label = when (content) {
        is ArticleSupplement.Section -> content.title.ifBlank { stringResource(R.string.article_references) }
        is ArticleSupplement.Code -> stringResource(R.string.article_code)
        is ArticleSupplement.Table -> content.title.ifBlank { stringResource(R.string.article_table) }
        is ArticleSupplement.Figure -> {
            ArticleCaption(content.caption.ifBlank { content.alt }, fontSizeSp)
            return
        }
    }
    val style = articleSupportingStyle(fontSizeSp)
    var expanded by rememberSaveable(content) {
        mutableStateOf(content is ArticleSupplement.Code && content.text.count { it == '\n' } < SMALL_CODE_LINES)
    }
    val state = stringResource(if (expanded) R.string.accessibility_state_expanded else R.string.accessibility_state_collapsed)
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = state }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, Modifier.weight(1f), style = style, fontWeight = FontWeight.SemiBold)
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
        }
        if (expanded) {
            SelectionContainer {
                when (content) {
                    is ArticleSupplement.Section ->
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp)) {
                            items(content.paragraphs) { Text(it, Modifier.padding(bottom = 12.dp), style = style) }
                        }
                    is ArticleSupplement.Table -> ArticleTable(content, style)
                    is ArticleSupplement.Code -> ArticleCode(content.text, style)
                    is ArticleSupplement.Figure -> Unit
                }
            }
        }
        HorizontalDivider()
    }
}

@Composable
private fun Modifier.articleHorizontalScroll(): Modifier {
    val scroll = rememberScrollState()
    return readerHorizontalContent(scroll).horizontalScroll(scroll)
}

@Composable
private fun ArticleTable(table: ArticleSupplement.Table, style: TextStyle) {
    val columns = remember(table) { table.rows.maxOfOrNull { row -> row.sumOf { it.columns } }?.coerceAtLeast(1) ?: 1 }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minCell = with(LocalDensity.current) { (style.fontSize * MIN_CELL_EM).toDp() }
        val cellWidth = maxOf(minCell, maxWidth / columns)
        LazyColumn(Modifier.heightIn(max = 400.dp).articleHorizontalScroll().width(cellWidth * columns)) {
            items(table.rows) { row ->
                HorizontalDivider()
                Row {
                    row.forEach { cell ->
                        Text(
                            cell.text,
                            modifier = Modifier.width(cellWidth * cell.columns).padding(horizontal = 6.dp, vertical = 8.dp),
                            style = style,
                            fontWeight = if (cell.header) FontWeight.Bold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArticleCode(text: String, style: TextStyle) {
    val lines = remember(text) { text.lines() }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp).articleHorizontalScroll().padding(bottom = 8.dp)) {
        items(lines) { Text(it, style = style, fontFamily = FontFamily.Monospace, softWrap = false) }
    }
}
