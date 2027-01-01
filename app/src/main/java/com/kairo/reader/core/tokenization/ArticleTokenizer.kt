package com.kairo.reader.core.tokenization

import com.kairo.reader.core.model.ArticleFormat
import com.kairo.reader.core.model.ArticleSpan
import com.kairo.reader.core.model.ArticleStyle
import com.kairo.reader.core.model.ArticleSupplement
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.MAX_ARTICLE_COLUMNS
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.shouldInsertSpaceBeforeToken
import com.kairo.reader.core.text.TokenTextPositionResolver
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

/** Only Kairo's normalized article format enters here. Other books keep their original coordinates. */
internal fun tokenizeArticle(chapter: Chapter, tokenize: (String) -> List<Token>): List<Token> {
    val body = Jsoup.parseBodyFragment(chapter.htmlContent).body()
    val result = mutableListOf<Token>()
    val pending = mutableListOf<ArticleSupplement>()
    var previous: Tokenizer.BlockType? = null
    var asideId = 0
    var offset = 0
    for (block in body.children()) {
        if (block.hasAttr(EXTRA)) {
            block.supplement(chapter.imagePaths)?.let { pending += it }
            continue
        }
        val aside = block.normalName() == "aside"
        if (aside) asideId++
        for (paragraph in if (aside) block.children() else listOf(block)) {
            val source = paragraph.articleText()
            if (source.text.isBlank()) continue
            if (!chapter.plainText.startsWith(source.text, offset)) return fallbackArticleTokens(chapter, tokenize)
            offset += source.text.length + PARAGRAPH_SEPARATOR.length
            val words = source.tokens(tokenize, paragraph.style(), if (aside) asideId else 0)
            if (words.isEmpty()) continue
            val type = Tokenizer.blockType(if (paragraph.hasAttr(QUOTATION)) "blockquote" else paragraph.normalName())
            previous?.let {
                val pause = Tokenizer.structuralPauseMs(it, type) +
                    if (it == Tokenizer.BlockType.LIST_ITEM && type == it) LIST_ITEM_PAUSE_MS else 0L
                result += Token("\n", TokenType.PARAGRAPH_BREAK, pauseAfterMs = pause)
            }
            if (pending.isNotEmpty()) {
                val first = words.first()
                words[0] = first.copy(article = (first.article ?: ArticleStyle()).copy(before = pending.toList()))
                pending.clear()
            }
            result.addAll(words)
            previous = type
        }
    }
    if (offset != chapter.plainText.length + PARAGRAPH_SEPARATOR.length) return fallbackArticleTokens(chapter, tokenize)
    if (pending.isNotEmpty() && result.isNotEmpty()) {
        val last = result.last()
        result[result.lastIndex] = last.copy(article = (last.article ?: ArticleStyle()).copy(after = pending))
    }
    return result
}

private fun fallbackArticleTokens(chapter: Chapter, tokenize: (String) -> List<Token>): List<Token> = buildList {
    chapter.plainText.split(PARAGRAPH_SEPARATOR).forEach { paragraph ->
        if (isNotEmpty()) add(Token("\n", TokenType.PARAGRAPH_BREAK))
        addAll(tokenize(paragraph))
    }
}

private fun Element.style(): ArticleStyle? {
    val level = normalName().removePrefix("h").toIntOrNull() ?: 0
    val quote = normalName() == "blockquote" || hasAttr(QUOTATION)
    val depth = attr(LIST_DEPTH).toIntOrNull() ?: 0
    if (level == 0 && depth == 0 && !quote) return null
    return ArticleStyle(heading = level, quotation = quote, listDepth = depth, marker = attr(LIST_MARKER).ifBlank { null })
}

private fun ArticleText.tokens(
    tokenize: (String) -> List<Token>,
    style: ArticleStyle?,
    asideId: Int,
): MutableList<Token> {
    val tokens = tokenizeExpressions(tokenize)
    if (style != null || asideId != 0) {
        val continuation = if (style?.marker == null) style else style.copy(marker = null)
        tokens.forEachIndexed { index, token ->
            val block = if (index == 0) style else continuation
            tokens[index] = token.copy(
                asideId = asideId,
                article = token.article?.let { (block ?: it).copy(keepTogether = it.keepTogether) } ?: block,
            )
        }
    }
    if (tokens.isEmpty()) return tokens
    val sorted = spans.sortedBy { it.start }
    val active = mutableListOf<ArticleSpan>()
    var next = 0
    var reference = 0
    var previousEnd = -1
    TokenTextPositionResolver.forEachTokenRange(text, tokens) { index, start, end ->
        val token = tokens[index]
        val separator = if (index > 0 && previousEnd >= 0) {
            val expected = shouldInsertSpaceBeforeToken(token, tokens[index - 1], index)
            when {
                text.getOrNull(start - 1) == '\n' -> "\n"
                previousEnd + 1 == start && expected -> ""
                text.getOrNull(start - 1)?.isWhitespace() == true && !expected -> " "
                else -> null
            }
        } else {
            null
        }
        previousEnd = end
        while (next < sorted.size && sorted[next].start <= end) active += sorted[next++]
        active.removeAll { it.end <= start }
        val first = reference
        while (reference < references.size && references[reference].first <= end) reference++
        if (active.isNotEmpty() || first != reference || separator != null) {
            val decorations = active.mapNotNull { span ->
                val from = (span.start - start).coerceAtLeast(0)
                val to = (span.end - start).coerceAtMost(token.text.length)
                if (from < to) span.copy(start = from, end = to) else null
            }
            tokens[index] = token.copy(
                references = references.subList(first, reference).map { it.second },
                authorEmphasis = token.type == TokenType.WORD && active.any { it.isLocalEmphasis(text) },
                article = if (decorations.isEmpty() && separator == null) {
                    token.article
                } else {
                    (token.article ?: ArticleStyle()).copy(spans = decorations, separator = separator)
                },
            )
        }
    }
    return tokens
}

private fun ArticleSpan.isLocalEmphasis(text: String): Boolean =
    (format == ArticleFormat.BOLD || format == ArticleFormat.ITALIC) &&
        end - start < text.length &&
        end - start <= MAX_ACCENT_LENGTH &&
        text.substring(start, end).count { it.isWhitespace() } < MAX_ACCENT_WORDS

// Split only at known verbatim runs. Ordinary prose still uses the selected language's tokenizer.
private fun ArticleText.tokenizeExpressions(tokenize: (String) -> List<Token>): MutableList<Token> {
    val runs = mutableListOf<IntRange>()
    if (spans.any { it.format == ArticleFormat.CODE }) {
        val words = NON_SPACE.toPattern().matcher(text)
        for (span in spans) {
            if (span.format != ArticleFormat.CODE) continue
            words.region(span.start, span.end)
            while (words.find()) runs += words.start() until words.end()
        }
    }
    if (text.any { it in MATH_SIGNS }) {
        val expression = EXPRESSION.toPattern().matcher(text)
        while (expression.find()) runs += expression.start() until expression.end()
    }
    if (runs.isEmpty()) return tokenize(text).toMutableList()
    val result = mutableListOf<Token>()
    var offset = 0
    for (range in runs.sortedBy { it.first }) {
        if (range.first < offset) continue
        if (range.first > offset) result.addAll(tokenize(text.substring(offset, range.first)))
        val word = text.substring(range)
        result += Tokenizer.wordToken(word, false).copy(article = ArticleStyle(keepTogether = word.length <= MAX_EXPRESSION_CHARS))
        offset = range.last + 1
    }
    if (offset < text.length) result.addAll(tokenize(text.substring(offset)))
    return result
}

private fun Element.supplement(imagePaths: List<String>): ArticleSupplement? {
    val title = attr("title")
    return when (attr(EXTRA)) {
        "section" -> ArticleSupplement.Section(title, children().map { it.wholeText() })
        "code" -> ArticleSupplement.Code(wholeText())
        "figure" -> {
            val path = attr("data-image").takeIf { it in imagePaths && IMAGE_PATH.matches(it) }
            ArticleSupplement.Figure(path, title, attr("data-alt"))
        }
        "table" -> ArticleSupplement.Table(title, tableRows())
        else -> null
    }
}

private fun Element.tableRows(): List<List<ArticleSupplement.Cell>> {
    val rows = select("tr").map { row ->
        row.children().map { cell ->
            val columns = (cell.attr("colspan").toIntOrNull() ?: 1).coerceIn(1, MAX_ARTICLE_COLUMNS)
            ArticleSupplement.Cell(cell.text(), cell.normalName() == "th", columns)
        }
    }
    if (rows.all { row -> row.sumOf { it.columns } <= MAX_ARTICLE_COLUMNS }) return rows
    // Keep every value readable even when a full grid would exceed Android layout limits.
    return rows.map { row -> listOf(ArticleSupplement.Cell(row.joinToString(" · ") { it.text }, row.all { it.header })) }
}

internal const val PARAGRAPH_SEPARATOR = "\n\n"
private const val LIST_ITEM_PAUSE_MS = 85L
private const val MAX_ACCENT_WORDS = 4
private const val MAX_ACCENT_LENGTH = 48
private const val MAX_EXPRESSION_CHARS = 32
private val IMAGE_PATH = Regex("""kairo_html_assets/[a-zA-Z0-9_-]+/images/[0-9a-f]{32}\.(?:png|jpg|jpeg|webp|gif)""")
private val NON_SPACE = Regex("""\S+""")
private const val SCRIPTS = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎"
private const val MATH_SIGNS = "$SCRIPTS=×÷±≈≤≥"
private const val VARIABLE = """a-zA-Zα-ωΑ-Ω\p{Nd}"""
private const val TERM = """[$VARIABLE$SCRIPTS]{1,16}"""
private val EXPRESSION = Regex(
    """$TERM(?:[.,]\d+)?(?: *[=×÷±≈≤≥] *$TERM){1,4}|[$VARIABLE]{0,15}[$SCRIPTS][$VARIABLE$SCRIPTS]{0,15}"""
)
