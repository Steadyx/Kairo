package com.kairo.reader.data.books

import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import java.text.Normalizer

/** A match must be unique in both editions. A deleted occurrence must not jump to a surviving duplicate. */
internal class ArticleAnchors(original: List<Token>, refreshed: List<Token>) {
    private val unchanged = original.size == refreshed.size &&
        original.indices.all {
            original[it].text == refreshed[it].text && original[it].type == refreshed[it].type
        }
    private val size = original.size
    private val old by lazy { Passage(original) }
    private val current by lazy { Passage(refreshed) }

    fun locate(start: Int, end: Int = start): IntRange? {
        if (start !in 0 until size || end !in start until size) return null
        if (unchanged) return start..end
        val first = old.indices.binarySearch(start)
        val last = old.indices.binarySearch(end)
        if (first < 0 || last < first) return null
        val index = when {
            old.text == current.text -> first
            else -> findUniquePassage(first, last) ?: return null
        }
        return current.indices[index]..current.indices[index + last - first]
    }

    private fun findUniquePassage(first: Int, last: Int): Int? {
        for (radius in 0..CONTEXT_TOKENS) {
            val left = (first - radius).coerceAtLeast(0)
            val right = (last + radius).coerceAtMost(old.indices.lastIndex)
            val centered = match(left, right, first)
            if (centered != null) return centered
            if (radius == 0) continue
            val preceding = match(left, last, first)
            val following = match(first, right, first)
            if (preceding != null && following != null && preceding != following) return null
            (preceding ?: following)?.let { return it }
        }
        return null
    }

    private fun match(from: Int, through: Int, first: Int): Int? {
        val phrase = old.text.substring(old.offsets[from], old.offsets[through + 1] + 1)
        if (old.text.indexOf(phrase) != old.offsets[from] || old.text.indexOf(phrase, old.offsets[from] + 1) >= 0) return null
        val start = current.text.indexOf(phrase)
        if (start < 0 || current.text.indexOf(phrase, start + 1) >= 0) return null
        return current.offsets.binarySearch(start).takeIf { it >= 0 }?.let { it + first - from }
    }

    private class Passage(tokens: List<Token>) {
        val indices: IntArray
        val offsets: IntArray
        val text: String

        init {
            val positions = IntArray(tokens.size)
            val starts = IntArray(tokens.size + 1)
            val content = StringBuilder()
            var count = 0
            var index = 0
            while (index < tokens.size) {
                val token = tokens[index]
                if (tokens.isLegacyCitation(index)) {
                    index += CITATION_LENGTH
                    continue
                }
                if (token.type == TokenType.WORD || token.type == TokenType.PUNCTUATION) {
                    positions[count] = index
                    starts[count++] = content.length
                    content.append(SEPARATOR).append(Normalizer.normalize(token.text, Normalizer.Form.NFKC).replace(SEPARATOR, ' '))
                }
                index++
            }
            starts[count] = content.length
            indices = positions.copyOf(count)
            offsets = starts.copyOf(count + 1)
            text = content.append(SEPARATOR).toString()
        }
    }

    private companion object {
        const val CONTEXT_TOKENS = 10
        const val SEPARATOR = '\u0000'
        const val CITATION_LENGTH = 3

        fun List<Token>.isLegacyCitation(start: Int): Boolean {
            if (this[start].text != "[" || getOrNull(start + 2)?.text != "]") return false
            val label = this[start + 1].text
            return label.length in 1..4 &&
                label.all(Char::isDigit) &&
                (getOrNull(start - 1)?.text in STOPS || getOrNull(start + CITATION_LENGTH)?.text in STOPS)
        }

        val STOPS = setOf(".", ",", "!", "?", "]", "[", "。", "！", "？")
    }
}
