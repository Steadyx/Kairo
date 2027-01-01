package com.kairo.reader.core.tokenization

import com.kairo.reader.core.model.SourceReference
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.text.TokenTextPositionResolver
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

internal const val REFERENCE_LABEL = "data-kairo-ref"
internal const val REFERENCE_TEXT = "data-kairo-note"

/** Optional source metadata. Never guess an occurrence when HTML and reading text disagree. */
internal object HtmlSourceMarkup {
    fun apply(
        tokens: List<Token>,
        html: String,
        strippedPageNumbers: Boolean,
        normalizeText: (String) -> String,
        tokenizeInlineText: (String) -> List<String>,
    ): List<Token> {
        if (tokens.isEmpty()) return tokens
        val hasEmphasis = EMPHASIS_TAG.containsMatchIn(html)
        val hasReferences = html.contains(REFERENCE_LABEL)
        if (!hasReferences && !hasEmphasis && !html.mayContainAside()) return tokens
        val body = Jsoup.parse(html).body()
        body.select("script, style, noscript, title, template").remove()
        val asides = body.outermostAsides()
        if (!hasReferences && !hasEmphasis && asides.isEmpty()) return tokens
        // Jsoup adds a space at inline images, whereas the book parsers ignore their tags.
        body.select("img, image, svg").filterNot(Element::hasText).forEach { it.remove() }
        body.getAllElements().filter { element ->
            isPageBreak(element) ||
                (strippedPageNumbers && PageNumberHeuristics.isPrintedPageNumber(element)) ||
                (
                    element.isBlock &&
                        element.children().none { it.isBlock } &&
                        ParagraphBreakPatterns.sceneBreak.matches(normalizeText(element.text()))
                    )
        }.forEach { it.replaceWith(TextNode(" ")) }
        if (body.text().any { it == START || it == END }) return tokens
        // EPUB can retain hidden footnote bodies in the chapter's reading text.
        val annotated = applyAsides(tokens, body, asides, normalizeText, tokenizeInlineText)
        if (annotated === tokens) body.select("[hidden], [aria-hidden=true]").remove()
        val referenced = if (hasReferences) applyReferences(annotated, body) else annotated
        if (!hasEmphasis) return referenced
        return applyEmphasis(referenced, body, normalizeText, tokenizeInlineText)
    }

    private fun applyReferences(tokens: List<Token>, body: Element): List<Token> {
        val markers = body.select("sup[$REFERENCE_LABEL]:empty")
        if (markers.isEmpty()) return tokens
        markers.forEach { it.appendText(START.toString()) }
        val marked = body.text()
        markers.forEach { it.remove() }
        val offsets = mutableListOf<Int>()
        val text = buildString(marked.length) {
            var previous = 0
            marked.forEach { char ->
                if (char == START) {
                    offsets += previous
                } else {
                    if (!char.isWhitespace()) previous = length
                    append(char)
                }
            }
        }
        if (offsets.size != markers.size) return tokens
        // A citation after a full stop belongs to that punctuation, never the next sentence.
        val indices = TokenTextPositionResolver.resolveTokenIndices(text, tokens, offsets, snapToWord = false)
        val references = mutableMapOf<Int, MutableList<SourceReference>>()
        markers.forEachIndexed { index, marker ->
            val position = indices.getValue(offsets[index])
            references.getOrPut(position) { mutableListOf() } += SourceReference(marker.attr(REFERENCE_LABEL), marker.attr(REFERENCE_TEXT))
        }
        val result = tokens.toMutableList()
        references.forEach { (position, notes) -> result[position] = tokens[position].copy(references = notes) }
        return result
    }

    private fun applyAsides(
        tokens: List<Token>,
        body: Element,
        asides: List<Element>,
        normalizeText: (String) -> String,
        tokenizeInlineText: (String) -> List<String>,
    ): List<Token> {
        if (asides.isEmpty()) return tokens
        // Align the surrounding text too, so repeated passages cannot match the wrong occurrence.
        val markers = asides.flatMap { element ->
            val start = TextNode(START.toString())
            val end = TextNode(END.toString())
            element.prependChild(start).appendChild(end)
            listOf(start, end)
        }
        val marked = body.text()
        markers.forEach { it.remove() }
        val result = tokens.toMutableList()
        var cursor = 0
        for ((part, text) in marked.splitToSequence(START, END).withIndex()) {
            val asideId = if (part % 2 == 0) 0 else (part + 1) / 2
            for (word in tokenizeInlineText(normalizeText(text))) {
                while (cursor < tokens.size && tokens[cursor].isBreak()) cursor++
                val token = tokens.getOrNull(cursor) ?: return tokens
                if (word != token.text && canonicalText(word) != canonicalText(token.text)) return tokens
                if (asideId != 0) result[cursor] = token.copy(asideId = asideId)
                cursor++
            }
        }
        return if ((cursor until tokens.size).all { tokens[it].isBreak() }) result else tokens
    }

    private fun Token.isBreak() = type == TokenType.PARAGRAPH_BREAK || type == TokenType.PAGE_BREAK

    private fun applyEmphasis(
        tokens: List<Token>,
        body: Element,
        normalizeText: (String) -> String,
        tokenizeInlineText: (String) -> List<String>,
    ): List<Token> {
        val blockTexts = mutableMapOf<Element, String>()
        val accents = body.select("em, strong").filter { isLocalEmphasis(it, blockTexts) }
        if (accents.isEmpty()) return tokens
        accents.forEach { element ->
            element.before(TextNode(START.toString()))
            element.after(TextNode(END.toString()))
        }
        val source = markedText(normalizeText(body.text()))
        val visible = tokens.indices.filter { tokens[it].type == TokenType.WORD || tokens[it].type == TokenType.PUNCTUATION }
        val sourceTokens = tokenizeInlineText(normalizeText(source.text)).map(::canonicalText)
        // Full alignment disambiguates repeated words, nested markup and inline word fragments.
        // A mismatch simply drops optional expression; tokens, links and positions stay untouched.
        if (visible.map { canonicalText(tokens[it].text) } != sourceTokens) return tokens
        val ranges = sourceRanges(source.text, sourceTokens, tokenizeInlineText, normalizeText) ?: return tokens
        val tokenRanges = MutableList(tokens.size) { IntRange.EMPTY }
        visible.forEachIndexed { index, tokenIndex -> tokenRanges[tokenIndex] = ranges[index] }
        val emphasized = emphasizedIndices(tokens, tokenRanges, source.ranges)
        return tokens.mapIndexed { index, token ->
            if (index in emphasized) token.copy(authorEmphasis = true) else token
        }
    }

    private fun isPageBreak(element: Element): Boolean =
        element.hasMarker("epub:type", PAGE_BREAK_MARKERS) ||
            element.hasMarker("role", PAGE_BREAK_MARKERS) ||
            element.hasMarker("class", PAGE_BREAK_MARKERS)

    private fun sourceRanges(
        text: String,
        normalizedTokens: List<String>,
        tokenizeInlineText: (String) -> List<String>,
        normalizeText: (String) -> String,
    ): List<IntRange>? {
        var offset = 0
        val parts = tokenizeInlineText(text).map { part ->
            val start = text.indexOf(canonicalText(part), offset)
            if (start < 0) return null
            offset = start + part.length
            start until offset
        }
        var cursor = 0
        val ranges = mutableListOf<IntRange>()
        while (cursor < parts.size) {
            val start = parts[cursor].first
            var end: Int
            var candidateTokens: List<String>
            // Normalization can join pieces across markup, such as <em>50</em> %.
            do {
                end = parts.getOrNull(cursor++)?.last?.plus(1) ?: return null
                val candidate = text.substring(start, end)
                candidateTokens = if (candidate == normalizedTokens.getOrNull(ranges.size)) {
                    listOf(candidate)
                } else {
                    tokenizeInlineText(normalizeText(candidate)).map(::canonicalText)
                }
            } while (candidateTokens.isEmpty() ||
                candidateTokens.indices.any {
                    candidateTokens[it] != normalizedTokens.getOrNull(ranges.size + it)
                }
            )
            repeat(candidateTokens.size) { ranges += start until end }
        }
        return ranges.takeIf { it.size == normalizedTokens.size }
    }

    private fun emphasizedIndices(tokens: List<Token>, ranges: List<IntRange>, accents: List<IntRange>): Set<Int> = buildSet {
        var cursor = 0
        accents.forEach { accent ->
            while (cursor < ranges.size && ranges[cursor].last < accent.first) cursor++
            val covered = mutableListOf<Int>()
            while (cursor < ranges.size && ranges[cursor].first <= accent.last) {
                val range = ranges[cursor]
                if (tokens[cursor].type == TokenType.WORD &&
                    !range.isEmpty() &&
                    range.first >= accent.first &&
                    range.last <= accent.last
                ) {
                    covered += cursor
                }
                cursor++
            }
            if (covered.size in 1..MAX_EMPHASIS_WORDS) addAll(covered)
        }
    }

    private fun isLocalEmphasis(element: Element, blockTexts: MutableMap<Element, String>): Boolean {
        val parents = element.parents()
        if (parents.any { it.normalName() in EXCLUDED_ANCESTORS }) return false
        val text = element.text().trim()
        if (text.isEmpty() || text.length > MAX_EMPHASIS_CHARACTERS) return false
        val block = parents.firstOrNull { it.isBlock }
        return block != null && blockTexts.getOrPut(block) { block.text().trim() } != text
    }

    private fun markedText(marked: String): EmphasisText {
        val text = StringBuilder(marked.length)
        val ranges = mutableListOf<IntRange>()
        var start = -1
        marked.forEach { character ->
            when (character) {
                START -> start = text.length
                END -> {
                    if (start >= 0) ranges += start until text.length
                    start = -1
                }
                else -> text.append(canonical(character))
            }
        }
        return EmphasisText(text.toString(), ranges)
    }

    private fun canonicalText(text: String): String = text.map(::canonical).joinToString("")

    private fun canonical(character: Char): Char = when (character) {
        '“', '”' -> '"'
        '‘', '’' -> '\''
        else -> character
    }

    private data class EmphasisText(val text: String, val ranges: List<IntRange>)

    private const val START = '\uE000'
    private const val END = '\uE001'
    private const val MAX_EMPHASIS_WORDS = 4
    private const val MAX_EMPHASIS_CHARACTERS = 48
    private val PAGE_BREAK_MARKERS = setOf("pagebreak", "doc-pagebreak", "page-break")
    private val EMPHASIS_TAG = Regex("<\\s*(em|strong)\\b", RegexOption.IGNORE_CASE)
    private val EXCLUDED_ANCESTORS = setOf("em", "strong", "i", "cite", "code", "pre", "h1", "h2", "h3", "h4", "h5", "h6")
}
