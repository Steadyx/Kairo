package com.kairo.reader.core.tokenization.rtl

import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.withoutInlinePhysicalPageBreaks
import com.kairo.reader.core.tokenization.ARTICLE_PREFIX
import com.kairo.reader.core.tokenization.ChapterTokenizer
import com.kairo.reader.core.tokenization.HtmlSourceMarkup
import com.kairo.reader.core.tokenization.tokenizeArticle

class RtlTokenizer(config: RtlSegmenterConfig = RtlSegmenterConfig(),) : ChapterTokenizer {
    private val segmenter = RtlSegmenter(config)

    override fun tokenize(chapter: Chapter): List<Token> {
        if (chapter.htmlContent.startsWith(ARTICLE_PREFIX)) {
            return tokenizeArticle(chapter) { segmenter.tokenizeParagraph(RtlTextNormalizer.normalizeInlineText(it)) }
        }
        val cleanedText =
            if (RtlTextNormalizer.shouldStripPageNumbers(chapter.htmlContent)) {
                RtlTextNormalizer.stripStandalonePageNumbers(
                    text = chapter.plainText,
                    html = chapter.htmlContent,
                )
            } else {
                chapter.plainText
            }
        val normalized = RtlTextNormalizer.normalize(cleanedText)
        if (normalized.isEmpty()) return emptyList()

        val withPageBreaks = RtlTextNormalizer.normalizePageBreakMarkers(normalized)
        val paragraphs = RtlParagraphSplitter.split(withPageBreaks)
        val tokens = mutableListOf<Token>()

        paragraphs.forEachIndexed { index, paragraph ->
            val isPageBreak = RtlParagraphSplitter.isPageBreakParagraph(paragraph)
            if (isPageBreak) {
                tokens += RtlTokenFactory.pageBreak(RtlParagraphSplitter.pageBreakText(paragraph))
            } else {
                tokens += segmenter.tokenizeParagraph(paragraph)
            }

            val nextParagraph = paragraphs.getOrNull(index + 1)
            val nextIsPageBreak =
                nextParagraph?.let { RtlParagraphSplitter.isPageBreakParagraph(it) } == true
            if (index < paragraphs.lastIndex && !isPageBreak && !nextIsPageBreak) {
                tokens += RtlTokenFactory.paragraphBreak()
            }
        }

        val linked = RtlLinkApplier.apply(
            tokens.withoutInlinePhysicalPageBreaks().toMutableList(),
            chapter,
            segmenter::tokenizeInlineText,
        )
        return HtmlSourceMarkup.apply(
            linked,
            chapter.htmlContent,
            strippedPageNumbers = cleanedText.length < chapter.plainText.length,
            normalizeText = RtlTextNormalizer::normalizeInlineText,
            tokenizeInlineText = segmenter::tokenizeInlineText,
        )
    }
}
