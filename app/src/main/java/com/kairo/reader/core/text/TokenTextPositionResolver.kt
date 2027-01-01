package com.kairo.reader.core.text

import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.nearestWordIndex

object TokenTextPositionResolver {
    fun resolveTokenIndex(
        plainText: String,
        tokens: List<Token>,
        characterOffset: Int,
    ): Int = resolveTokenIndices(plainText, tokens, listOf(characterOffset)).getValue(characterOffset)

    // Resolve all anchors in one forward pass even when the contents list is out of order.
    internal fun resolveTokenIndices(
        plainText: String,
        tokens: List<Token>,
        characterOffsets: List<Int>,
        snapToWord: Boolean = true,
    ): Map<Int, Int> {
        if (characterOffsets.isEmpty()) return emptyMap()
        val firstWord = tokens.nearestWordIndex(0)
        if (tokens.isEmpty() || plainText.isEmpty() || characterOffsets.all { it <= 0 }) {
            return characterOffsets.associateWith { firstWord }
        }
        val targets = characterOffsets.distinct().sorted()
        val positions = targets.takeWhile { it <= 0 }.associateWithTo(mutableMapOf()) { firstWord }
        var lastWordIndex = firstWord
        forEachTokenRange(plainText, tokens) { index, _, end ->
            while (positions.size < targets.size && targets[positions.size] <= end) {
                val target = targets[positions.size]
                positions[target] = if (snapToWord) tokens.nearestWordIndex(index) else index
            }
            if (tokens[index].type == TokenType.WORD) lastWordIndex = index
            if (positions.size == targets.size) return positions
        }
        while (positions.size < targets.size) positions[targets[positions.size]] = lastWordIndex
        return positions
    }

    internal inline fun forEachTokenRange(
        plainText: String,
        tokens: List<Token>,
        visit: (index: Int, start: Int, endInclusive: Int) -> Unit,
    ) {
        val source = canonicalText(plainText)
        var searchFrom = 0
        tokens.forEachIndexed { index, token ->
            if (token.type == TokenType.PARAGRAPH_BREAK || token.type == TokenType.PAGE_BREAK) return@forEachIndexed
            val text = if (token.text.all { it.isLetterOrDigit() && it != 'º' }) token.text else canonicalText(token.text).text
            if (text.isEmpty()) return@forEachIndexed
            val start = source.text.indexOf(text, startIndex = searchFrom)
            if (start < 0) return@forEachIndexed
            searchFrom = start + text.length
            val end = source.offsets[searchFrom - 1]
            visit(index, source.offsets[start], end)
        }
    }

    // Match tokenizer substitutions while retaining offsets into the unmodified source.
    private fun canonicalText(source: String): PositionedText {
        val text = StringBuilder(source.length)
        val offsets = IntArray(source.length)
        source.forEachIndexed { index, char ->
            val canonical = canonicalChar(char)
            val mojibake = char == 'Â' && source.getOrNull(index + 1) in DEGREE_SIGNS
            val repeatedDot = char == '.' &&
                source.getOrNull(index - 1) == '.' &&
                (source.getOrNull(index - 2) == '.' || source.getOrNull(index + 1) == '.')
            val doubleDash = char == '-' &&
                source.getOrNull(index - 1) == '-' &&
                source.getOrNull(index - 2) != '-' &&
                source.getOrNull(index + 1) != '-'
            if (canonical != null && !mojibake && !repeatedDot && !doubleDash) {
                offsets[text.length] = index
                text.append(canonical)
            }
        }
        return PositionedText(text.toString(), offsets)
    }

    private fun canonicalChar(char: Char): Char? =
        when (char) {
            '\u00AD', '\u2060', '\uFEFF', '\u200B' -> null
            '“', '”' -> '"'
            '‘', '’' -> '\''
            '…' -> '.'
            '−', '–', '—', '‐', '‑', '‒', '﹣', '－' -> '-'
            'º' -> '°'
            else -> char.takeUnless { it.isWhitespace() || Character.isSpaceChar(it) }
        }

    private val DEGREE_SIGNS = setOf('°', 'º')

    internal data class PositionedText(val text: String, val offsets: IntArray,)
}
