package com.kairo.reader.core.tokenization.rtl

import com.kairo.reader.core.model.normalizeWhitespace
import com.kairo.reader.core.tokenization.PageNumberHeuristics
import com.kairo.reader.core.tokenization.normalizeNumberSpacing

internal object RtlTextNormalizer {
    fun normalize(text: String): String {
        if (text.isEmpty()) return text
        val normalized =
            text
                .split(FORM_FEED)
                .joinToString(FORM_FEED) { normalizeWhitespace(it) }
        return normalizeEpubSymbols(normalized)
    }

    fun normalizeInlineText(text: String): String =
        normalizeEpubSymbols(normalizeWhitespace(text))

    fun normalizePageBreakMarkers(input: String): String {
        var text = input
        text = text.replace(FORM_FEED, "\n\n$FORM_FEED_MARKER\n\n")
        return text
    }

    fun shouldStripPageNumbers(html: String): Boolean =
        PageNumberHeuristics.shouldStripStandalonePageNumbers(html)

    fun stripStandalonePageNumbers(
        text: String,
        html: String,
    ): String =
        PageNumberHeuristics.stripStandalonePageNumbers(
            text = text,
            allowSingleRomanNumeral = true,
            allowSingleExplicitCandidate = PageNumberHeuristics.hasExplicitPageNumberMarkup(html),
        )

    private fun normalizeEpubSymbols(input: String): String {
        var text = input

        text = text.replace(Regex("[\\u00A0\\u2007\\u202F\\u2009\\u200A\\u200B]"), " ")
        text = text.replace(Regex("\\.{3,}"), "\u2026")
        text = text.replace(Regex("(?<!-)--(?!-)"), "\u2014")
        text =
            text
                .replace("Â°", "°")
                .replace("Âº", "º")
        return normalizeNumberSpacing(text)
    }

    private const val FORM_FEED = "\u000C"
    const val FORM_FEED_MARKER = "KAIRO_PAGE_BREAK"
}
