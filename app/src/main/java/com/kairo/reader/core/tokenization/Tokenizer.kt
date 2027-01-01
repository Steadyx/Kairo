@file:Suppress("MaxLineLength")

package com.kairo.reader.core.tokenization

import com.kairo.reader.core.linguistics.ClauseDetector
import com.kairo.reader.core.linguistics.WordAnalyzer
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.PunctuationRole
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.normalizeWhitespace
import com.kairo.reader.core.model.withoutInlinePhysicalPageBreaks

class Tokenizer {
    fun tokenize(chapter: Chapter): List<Token> {
        if (chapter.htmlContent.startsWith(ARTICLE_PREFIX)) {
            val quotes = QuoteState()
            val shared = if (chapter.plainText.length > LARGE_CHAPTER_CHARS) TokenPool() else null
            return tokenizeArticle(chapter) { paragraph ->
                buildList { tokenizeParagraph(normalizeEpubSymbols(normalizeWhitespace(paragraph)), quotes, this, shared) }
            }
        }
        val cleanedText =
            if (shouldStripPageNumbers(chapter.htmlContent)) {
                stripStandalonePageNumbers(
                    text = chapter.plainText,
                    html = chapter.htmlContent,
                )
            } else {
                chapter.plainText
            }
        val normalized =
            normalizeWhitespace(cleanedText.replace(FORM_FEED, FORM_FEED_MARKER))
                .replace(FORM_FEED_MARKER, FORM_FEED)
        if (normalized.isEmpty()) return emptyList()

        val cleaned = normalizeEpubSymbols(normalized)
        val withPageBreaks = normalizePageBreakMarkers(cleaned)
        val blockCues = extractBlockCues(chapter.htmlContent)

        val quotes = QuoteState()

        val paragraphs =
            withPageBreaks
                .split(Regex("\\n\\s*\\n"))
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        val tokens = mutableListOf<Token>()
        // A novel can repeat the same immutable word or punctuation hundreds of thousands of times.
        val shared = if (cleanedText.length > LARGE_CHAPTER_CHARS) TokenPool() else null

        paragraphs.forEachIndexed { index, paragraph ->
            val isPageBreak = isPageBreakParagraph(paragraph)
            if (isPageBreak) {
                tokens +=
                    Token(
                        text = pageBreakText(paragraph),
                        type = TokenType.PAGE_BREAK,
                        pauseAfterMs = 0L,
                    )
            } else {
                tokenizeParagraph(paragraph, quotes, tokens, shared)
            }

            val nextParagraph = paragraphs.getOrNull(index + 1)
            val nextIsPageBreak = nextParagraph?.let(::isPageBreakParagraph) == true
            if (index < paragraphs.lastIndex && !isPageBreak && !nextIsPageBreak) {
                val currentCue = blockCues.getOrNull(index) ?: BlockType.PARAGRAPH
                val nextCue = blockCues.getOrNull(index + 1)
                val extraPause = structuralPauseMs(currentCue, nextCue)
                tokens +=
                    Token(
                        text = "\n",
                        type = TokenType.PARAGRAPH_BREAK,
                        pauseAfterMs = extraPause,
                    )
            }
        }

        // Apply links - try multiple strategies
        val filtered = tokens.withoutInlinePhysicalPageBreaks()
        val linked = applyLinks(if (filtered === tokens) tokens else filtered.toMutableList(), chapter)
        return HtmlSourceMarkup.apply(
            linked,
            chapter.htmlContent,
            strippedPageNumbers = cleanedText.length < chapter.plainText.length,
            normalizeText = { normalizeEpubSymbols(normalizeWhitespace(it)) },
            tokenizeInlineText = ::tokenizeInlineText,
        )
    }

    /**
     * Applies links to tokens using pre-computed link positions from the Chapter.
     * Uses character position tracking to efficiently map links to tokens.
     */
    private fun applyLinks(tokens: MutableList<Token>, chapter: Chapter): List<Token> {
        if (chapter.links.isNotEmpty()) {
            LinkPositionMapper.apply(tokens, chapter.links, chapter.plainText)
        }
        HtmlChapterLinkApplier.apply(
            tokens = tokens,
            html = chapter.htmlContent,
            normalizeInlineText = { normalizeEpubSymbols(normalizeWhitespace(it)) },
            tokenizeInlineText = ::tokenizeInlineText,
            minimumRomanPageNumberLength = 2,
        )
        return tokens
    }

    private fun tokenizeInlineText(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val matcher = TOKEN_REGEX.toPattern().matcher(normalizeEllipses(text))
        val parts = mutableListOf<String>()
        while (matcher.find()) {
            val part = matcher.group()
            if (part.isNotBlank()) parts.add(part)
        }
        return parts
    }

    private fun tokenizeParagraph(
        paragraph: String,
        quotes: QuoteState,
        tokens: MutableList<Token>,
        shared: TokenPool?,
    ) {
        val text = normalizeEllipses(paragraph)
        val roles = punctuationRoles(text)
        val matcher = TOKEN_REGEX.toPattern().matcher(text)

        while (matcher.find()) {
            val part = matcher.group()
            tokens += when {
                part.isEmpty() -> continue
                part.length == 1 &&
                    (
                        PUNCTUATION.contains(part[0]) ||
                            OPENING_QUOTES.contains(part[0]) ||
                            CLOSING_QUOTES.contains(part[0])
                        ) -> {
                    val char = part[0]
                    val normalizedPunctuation = quotes.consume(char)

                    val punctuation = Token(
                        text = normalizedPunctuation.toString(),
                        type = TokenType.PUNCTUATION,
                        punctuationRole = roles[matcher.start()],
                        pauseAfterMs = 0L,
                        isDialogue = quotes.inDialogue,
                    )
                    shared?.punctuation?.getOrPut(punctuation) { punctuation } ?: punctuation
                }
                else -> shared?.word(part, quotes.inDialogue) ?: wordToken(part, quotes.inDialogue)
            }
        }
    }

    private class TokenPool {
        val punctuation = HashMap<Token, Token>()
        private val narration = HashMap<String, Token>()
        private val dialogue = HashMap<String, Token>()

        fun word(text: String, inDialogue: Boolean): Token {
            val words = if (inDialogue) dialogue else narration
            words[text]?.let { return it }
            val token = wordToken(text, inDialogue)
            if (narration.size + dialogue.size < MAX_SHARED_TOKENS) words[text] = token
            return token
        }
    }

    private class QuoteState {
        private var double = false
        private var single = false
        val inDialogue: Boolean get() = double || single

        fun consume(char: Char): Char {
            val mark = if (char == '"') {
                if (double) '”' else '“'
            } else {
                char
            }
            when (mark) {
                '“' -> double = true
                '”' -> double = false
                '‘' -> single = true
                '’' -> single = false
            }
            return mark
        }
    }

    // Mark separators in place so bookmarks and highlights keep their original token indices.
    private fun punctuationRoles(text: String): Map<Int, PunctuationRole> = buildMap {
        val match = COMPACT_EXPRESSION.toPattern().matcher(text)
        while (match.find()) {
            for (index in match.start() until match.end()) {
                if (text[index] != '.' && text[index] != ':') continue
                this[index] = when {
                    index < match.end() - 1 -> PunctuationRole.JOINER
                    continuesAfterAbbreviation(text, match.end(), match.group()) -> PunctuationRole.ABBREVIATION
                    else -> PunctuationRole.SEPARATOR
                }
            }
        }
        val ellipsis = INLINE_ELLIPSIS.toPattern().matcher(text)
        while (ellipsis.find()) {
            this[ellipsis.start()] = PunctuationRole.HESITATION
        }
        val numberBreak = SPACED_NUMBER_BREAK.toPattern().matcher(text)
        while (numberBreak.find()) {
            this[numberBreak.start()] = PunctuationRole.SEPARATOR
        }
    }

    private fun continuesAfterAbbreviation(text: String, end: Int, abbreviation: String): Boolean {
        var cursor = end
        while (cursor < text.length && text[cursor].isWhitespace()) cursor++
        val next = text.getOrNull(cursor) ?: return false
        if (next.isLowerCase() || next in ",;:") return true
        if (abbreviation.lowercase() in EXAMPLE_ABBREVIATIONS) return next.isLetterOrDigit()
        if (!next.isUpperCase() || abbreviation.lowercase() in CLOCK_ABBREVIATIONS) return false
        val start = cursor
        while (cursor < text.length && text[cursor].isLetter()) cursor++
        return text.substring(start, cursor).lowercase() !in ClauseDetector.sentenceStarters
    }

    private fun normalizeEllipses(text: String): String =
        text.replace(ELLIPSIS_REGEX, ELLIPSIS_CHAR.toString())

    private fun shouldStripPageNumbers(html: String): Boolean =
        PageNumberHeuristics.shouldStripStandalonePageNumbers(html)

    private fun stripStandalonePageNumbers(
        text: String,
        html: String,
    ): String {
        return PageNumberHeuristics.stripStandalonePageNumbers(
            text = text,
            allowSingleExplicitCandidate = PageNumberHeuristics.hasExplicitPageNumberMarkup(html),
        )
    }

    private fun extractBlockCues(html: String): List<BlockType> {
        if (html.isBlank()) return emptyList()

        val cleaned =
            html
                .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), "")
                .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), "")

        // Android can retain a native copy of the entire chapter per findAll result.
        val matcher = BLOCK_TAG.toPattern().matcher(cleaned)
        val cues = mutableListOf<BlockType>()
        while (matcher.find()) {
            cues += blockType(matcher.group(1).orEmpty().lowercase())
        }

        return cues
    }

    private fun normalizeEpubSymbols(input: String): String {
        var text = input

        // Remove discretionary joiners that can hide text or block wrapping.
        text = text.replace("\u00AD", "") // Soft hyphen
        text = text.replace("\u2060", "") // Word joiner
        text = text.replace("\uFEFF", "") // Zero-width no-break space / BOM

        // Normalize hyphen variants to ASCII hyphen so tokenization stays stable.
        text = text.replace('\u2010', '-')
        text = text.replace('\u2011', '-')

        // Normalize non-breaking/odd spaces to regular spaces for consistent regex handling.
        text = text.replace(Regex("[\\u00A0\\u2007\\u202F\\u2009\\u200A\\u200B]"), " ")

        // Normalize common ASCII punctuation variants.
        // "..." -> "…" so ellipses don't act like three sentence-ending dots.
        text = text.replace(Regex("\\.{3,}"), "\u2026")
        // "--" -> "—" so em-dashes don't act like two separate hyphens.
        text = text.replace(Regex("(?<!-)--(?!-)"), "\u2014")

        // Fix common mojibake sequences from EPUB decoding (e.g., "Â°" for degree sign).
        text =
            text
                .replace("Â°", "°")
                .replace("Âº", "º")

        return normalizeNumberSpacing(text).replace(Regex("([$€£¥]) +(\\d)"), "$1$2")
    }

    private fun normalizePageBreakMarkers(input: String): String {
        var text = input

        // Make form-feed page breaks visible to the paragraph splitter.
        // Many ebook conversions use \u000C for page/scene breaks.
        text = text.replace(FORM_FEED, "\n\n$FORM_FEED_MARKER\n\n")
        return text
    }

    private fun isPageBreakParagraph(paragraph: String): Boolean {
        val isFormFeedMarker = paragraph == FORM_FEED_MARKER
        val isFormFeed = paragraph == FORM_FEED
        if (isFormFeedMarker || isFormFeed) return true
        if (paragraph.isBlank()) return false
        return ParagraphBreakPatterns.sceneBreak.matches(paragraph)
    }

    private fun pageBreakText(paragraph: String): String =
        if (paragraph == FORM_FEED_MARKER || paragraph == FORM_FEED) {
            FORM_FEED
        } else {
            paragraph.trim()
        }

    companion object {
        internal fun blockType(tag: String): BlockType = when (tag) {
            "li" -> BlockType.LIST_ITEM
            "blockquote" -> BlockType.BLOCKQUOTE
            "pre" -> BlockType.PREFORMATTED
            "h1", "h2", "h3", "h4", "h5", "h6" -> BlockType.HEADING
            else -> BlockType.PARAGRAPH
        }

        internal fun structuralPauseMs(
            current: BlockType,
            next: BlockType?,
        ): Long {
            var extra = 0L

            when (current) {
                BlockType.HEADING -> extra += HEADING_AFTER_MS
                BlockType.BLOCKQUOTE -> extra += BLOCKQUOTE_AFTER_MS
                BlockType.PREFORMATTED -> extra += PREFORMATTED_AFTER_MS
                BlockType.LIST_ITEM -> if (next != BlockType.LIST_ITEM) extra += LIST_END_AFTER_MS
                BlockType.PARAGRAPH -> Unit
            }

            when (next) {
                BlockType.HEADING -> extra += HEADING_BEFORE_MS
                BlockType.BLOCKQUOTE -> extra += BLOCKQUOTE_BEFORE_MS
                BlockType.PREFORMATTED -> extra += PREFORMATTED_BEFORE_MS
                else -> Unit
            }

            return extra.coerceAtLeast(0L)
        }

        internal fun wordToken(text: String, inDialogue: Boolean): Token {
            val analysis = WordAnalyzer.analyze(text)
            return Token(
                text = text,
                type = TokenType.WORD,
                orpIndex = analysis.orpIndex,
                syllableCount = analysis.syllableCount,
                frequencyScore = analysis.frequencyScore,
                complexityMultiplier = analysis.complexityMultiplier,
                isClauseBoundary = analysis.isClauseBoundary,
                isDialogue = inDialogue,
            )
        }

        private const val LARGE_CHAPTER_CHARS = 100_000
        private const val MAX_SHARED_TOKENS = 32_768
        private const val FORM_FEED = "\u000C"
        private const val FORM_FEED_MARKER = "KAIRO_PAGE_BREAK"

        private const val HEADING_BEFORE_MS = 140L
        private const val HEADING_AFTER_MS = 220L
        private const val BLOCKQUOTE_BEFORE_MS = 90L
        private const val BLOCKQUOTE_AFTER_MS = 140L
        private const val PREFORMATTED_BEFORE_MS = 110L
        private const val PREFORMATTED_AFTER_MS = 160L
        private const val LIST_END_AFTER_MS = 120L
        private val BLOCK_TAG = Regex("<\\s*(h[1-6]|li|blockquote|pre|p|div|br)\\b[^>]*>", RegexOption.IGNORE_CASE)

        // All punctuation characters we want to handle (NOT including apostrophes used in contractions)
        private val PUNCTUATION =
            setOf(
                '.',
                ',',
                ';',
                ':',
                '!',
                '?', // Basic punctuation
                '"', // Straight double quote
                '\u201C',
                '\u201D', // Curly double quotes " "
                '\u2014',
                '\u2013', // Em-dash — and en-dash –
                '\u2026', // Ellipsis …
                '(',
                ')',
                '[',
                ']',
                '{',
                '}', // Brackets
                '-',
                '\u2212', // Hyphen/minus (but not when inside words)
                '°',
                'º',
                '℃',
                '℉', // Temperature symbols
                '%', // Percent
                '$',
                '€',
                '£',
                '¥', // Common currency symbols
            )

        // Opening quotes that start dialogue
        private val OPENING_QUOTES = setOf('"', '\u201C', '\u2018')

        // Closing quotes that end dialogue
        private val CLOSING_QUOTES = setOf('"', '\u201D', '\u2019')

        private val COMPACT_EXPRESSION =
            Regex(
                """(?<![\p{L}\p{N}_])(?:(?:[A-Z]\.){2,5}|[Ee]\.g\.|[Ii]\.e\.|[ap]\.m\.|""" +
                    """\d{1,4}(?::\d{1,4}){1,2}(?:[aApP][mM])?)(?![\p{L}\p{N}_])""",
            )
        private val CLOCK_ABBREVIATIONS = setOf("p.m.", "a.m.")
        private val EXAMPLE_ABBREVIATIONS = setOf("e.g.", "i.e.")
        private val INLINE_ELLIPSIS = Regex("""…(?=[”’")\]}]*\s*\p{Ll})""")
        private val SPACED_NUMBER_BREAK = Regex("""(?<=\d)[.,](?=\s+\d)""")
        private val ELLIPSIS_REGEX = Regex("\\.{3,}")
        private const val ELLIPSIS_CHAR = '\u2026'

        // Regex to match:
        // 1. Words with contractions: "don't", "he'd", "it's" - apostrophes (straight or curly) embedded in words
        // 2. Hyphenated words: "self-aware", "mother-in-law"
        // 3. Standalone punctuation marks
        private const val WORD = """[\p{L}\p{M}\p{Nd}\p{Pc}\u200C\u200D]+"""
        private val TOKEN_REGEX =
            Regex(
                // Currency-prefixed amounts.
                // Examples: "$20", "€1,000", "£5.99"
                """[$€£¥]\d+(?:[.,]\d+)*""" +
                    "|" +
                    // Numeric + unit patterns: temperatures and percentages.
                    // Examples: "20°C", "-35c", "–35c", "‑35c", "20°F", "20℃", "50%"
                    """[-−–—‐‑‒﹣－]?\d+(?:[.,]\d+)?(?:[℃℉]|%|[°º]?[cCfFkK](?![a-zA-Z]))""" +
                    "|" +
                    // Numeric patterns with separators (decimals / thousands).
                    // Examples: "3.14", "1,000", "1,000,000", "-2.5"
                    """[-−–—‐‑‒﹣－]?\d+(?:[.,]\d+)+""" +
                    "|" +
                    // Word chars optionally followed by apostrophe-word or hyphen-word groups.
                    // This captures contractions like "don't" and hyphenated words like "self-aware"
                    """$WORD(?:[\u0027\u2019\u2018-]$WORD)*""" +
                    "|" +
                    // Punctuation pattern: single punctuation characters (quotes, periods, etc.)
                    """[.,;:!?\u201C\u201D\u201E\u0022\u2018\u2019""" +
                    """\u2014\u2013\u2026()\[\]{}\-\u2212°º%$€£¥℃℉]""",
            )
    }

    internal enum class BlockType {
        PARAGRAPH,
        HEADING,
        LIST_ITEM,
        BLOCKQUOTE,
        PREFORMATTED,
    }
}

// Only join numbers across spaces. A dash before a numbered aside must preserve the paragraph break.
internal fun normalizeNumberSpacing(text: String): String =
    text.replace(SIGNED_NUMBER, "$1-$2")
        .replace(DEGREES, "$1°$2")
        .replace(NUMERIC_UNIT, "$1$2")

private val SIGNED_NUMBER = Regex("(^|[^\\w])[-−–—‐‑‒﹣－] *(\\d)")
private val DEGREES = Regex("(\\d) *[°º] *([cCfFkK])")
private val NUMERIC_UNIT = Regex("(\\d) *([℃℉%])")
