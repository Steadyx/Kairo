package com.kairo.reader.data.books

import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.RsvpContextAssistMode
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.rsvp.ComprehensionRsvpEngine
import com.kairo.reader.core.tokenization.TokenizerRegistry
import com.kairo.reader.data.books.mobi.MobiContentProcessor
import com.kairo.reader.ui.reader.ChapterPage
import com.kairo.reader.ui.reader.ReaderChapterProcessor
import com.kairo.reader.ui.reader.ReaderImageBlock
import com.kairo.reader.ui.reader.sliceBlocksForPage
import com.kairo.reader.ui.reader.toParagraphs
import com.kairo.reader.ui.rsvp.findReplaySentenceStartTokenIndex
import com.kairo.reader.ui.rsvp.resolveRsvpContextWindow
import com.kairo.reader.ui.rsvp.resolveRsvpParagraph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal class AsideReadingTest : EpubParserTestBase() {
    @Test
    fun bareAsideIsSeparatedAndAnchorsStillPointAtTheRightText() {
        val html = """<p>Before</p><aside id="side">Side</aside><p id="after">After</p>"""
        val parsed = invokeBuildFallbackChapters(mapOf("chapter.xhtml" to html.toByteArray()), emptyMap()).single()
        val text = parsed.chapter.plainText
        assertEquals("Before\n\nSide\n\nAfter", text)
        assertEquals(text.indexOf("Side"), parsed.anchorOffsets["side"])
        assertEquals(text.indexOf("After"), parsed.anchorOffsets["after"])
    }

    @Test
    fun oldChapterWithNoBreakTokensStillSeparatesTheAsideWithoutMovingWords() {
        val chapter = Chapter(0, null, "<p>in</p><aside>the</aside><p>house</p>", "in\nthe\nhouse")
        val tokens = TokenizerRegistry.resolve("en").tokenize(chapter)
        assertEquals(listOf("in", "the", "house"), tokens.map { it.text })
        assertEquals(listOf(0, 1, 2), tokens.toParagraphs().map { it.startIndex })
        val frames = ComprehensionRsvpEngine().generateFrames(tokens, 0, RsvpConfig(enablePhraseChunking = true))
        val words = frames.filter { frame -> frame.tokens.any { it.type == TokenType.WORD } }
        assertEquals(listOf(0, 1, 2), words.map { it.originalTokenIndex })
        assertTrue(words.all { it.displayOriginalEndExclusive == it.originalTokenIndex + 1 })
    }

    @Test
    fun nestedAsideKeepsLocalEmphasisLinksAndPicturesAcrossPageSlices() {
        val path = "kairo_epub_assets/book/photo.jpg"
        val html = """
            <p>Again.</p><aside><h3>Details</h3>
            <p>Again. Look <em>closely</em>.</p><img src="$path"/>
            <aside><p>See <a href="kairo://chapter/3">appendix</a>.</p></aside></aside>
            <p>Again.</p><img src="$path"/>
        """.trimIndent()
        val chapter = Chapter(0, null, html, contentRewriter.extractPlainText(html), listOf(path))
        val tokens = TokenizerRegistry.resolve("en").tokenize(chapter)
        val data = requireNotNull(ReaderChapterProcessor().process(chapter, tokens, 200))
        assertEquals(listOf(0, 1, 1, 1, 1, 0, 0), data.blocks.map { it.asideId })
        assertEquals(listOf(1, 0), data.blocks.filterIsInstance<ReaderImageBlock>().map { it.asideId })
        assertEquals(listOf(0, 1, 0), tokens.filter { it.text == "Again" }.map { it.asideId })
        assertTrue(tokens.single { it.text == "closely" }.authorEmphasis)
        assertEquals(3, tokens.single { it.text == "appendix" }.linkChapterIndex)
        val middle = tokens.indexOfFirst { it.text == "Look" }
        val slice = sliceBlocksForPage(data.blocks, ChapterPage(1, middle, middle + 1, 2))
        assertEquals(1, slice.single().asideId)
    }

    @Test
    fun imageAtEndOfAsideStaysOnItsPageWhenProseResumesOnTheNextPage() {
        val path = "kairo_epub_assets/book/chart.png"
        val html = """<aside><p>Tide chart</p><img src="$path"/></aside><p>After</p>"""
        val chapter = Chapter(0, null, html, contentRewriter.extractPlainText(html), listOf(path))
        val tokens = TokenizerRegistry.resolve("en").tokenize(chapter)
        val blocks = requireNotNull(ReaderChapterProcessor().process(chapter, tokens, 2)).blocks
        val first = sliceBlocksForPage(blocks, ChapterPage(0, 0, 1, 2))
        val second = sliceBlocksForPage(blocks, ChapterPage(1, 2, tokens.lastIndex, 1))
        assertEquals(listOf(1, 1), first.map { it.asideId })
        assertTrue(first.last() is ReaderImageBlock)
        assertEquals(0, second.single().asideId)
    }

    @Test
    fun structuralRolesAreLanguageIndependentAndInlineNotesStayInProse() {
        for ((language, word) in listOf("en" to "Note", "ar" to "توضيح", "ja" to "補足")) {
            val html = """<p><a epub:type="noteref">$word</a></p><div epub:type="other sidebar">$word</div>""" +
                """<section role="doc-footnote">$word</section><blockquote>$word</blockquote>"""
            val chapter = Chapter(0, null, html, contentRewriter.extractPlainText(html))
            val tokens = TokenizerRegistry.resolve(language).tokenize(chapter)
            assertEquals(language, listOf(0, 1, 2, 0), tokens.toParagraphs().map { it.asideId })
        }
    }

    @Test
    fun adjacentAndResumedAsidesDoNotLeakIntoContextOrNeighboringFrames() {
        val html = "<p>in</p><aside>the</aside><aside>old</aside><p>house</p>"
        val tokens = TokenizerRegistry.resolve("en").tokenize(Chapter(0, null, html, "in the old house"))
        val engine = ComprehensionRsvpEngine()
        for (start in 0..3) {
            val frames = engine.generateFrames(tokens, start, RsvpConfig(enablePhraseChunking = true))
            val words = frames.filter { frame -> frame.tokens.any { it.type == TokenType.WORD } }
            assertEquals(listOf(0, 1, 2, 0).drop(start), words.map { it.tokens.single().asideId })
            assertEquals(start, findReplaySentenceStartTokenIndex(tokens, start))
            assertEquals(listOf(tokens[start]), resolveRsvpParagraph(tokens, start)?.tokens)
            for (mode in RsvpContextAssistMode.entries.filterNot { it == RsvpContextAssistMode.OFF }) {
                val context = requireNotNull(resolveRsvpContextWindow(tokens, start, start + 1, mode))
                assertEquals(start, context.startIndex)
                assertEquals(start + 1, context.endExclusive)
            }
        }
    }

    @Test
    fun onlyEnteringAndLeavingAnAsideAddAPauseAndSplitWordsKeepTheCue() {
        val html = "<p>Start</p><aside><p>Extraordinary</p><p>Details</p></aside><p>End</p>"
        val chapter = Chapter(0, null, html, contentRewriter.extractPlainText(html))
        val tokens = TokenizerRegistry.resolve("en").tokenize(chapter)
        val engine = ComprehensionRsvpEngine()
        val config = RsvpConfig(maxChunkLength = 6, useParentheticalAside = false, rampUpFrames = 0, rampDownFrames = 0)
        val frames = engine.generateFrames(tokens, 0, config)
        val ordinary = engine.generateFrames(tokens.map { it.copy(asideId = 0) }, 0, config)
        val breaks = frames.filter { tokens[it.originalTokenIndex].type == TokenType.PARAGRAPH_BREAK }
        assertEquals(listOf(1, 1, 0), breaks.map { it.tokens.single().asideId })
        val longer = breaks.map { boundary ->
            boundary.durationMs > ordinary.single { it.originalTokenIndex == boundary.originalTokenIndex }.durationMs
        }
        assertEquals(listOf(true, false, true), longer)
        val parts = frames.flatMap { it.tokens }.filter { it.isSubwordChunk }
        assertTrue(parts.size > 1)
        assertTrue(parts.all { it.asideId == 1 })
    }

    @Test
    fun hiddenFootnotesWithNumberedPageMarkersRemainDistinctFromTheirReferences() {
        val html = """<p>Text<a epub:type="noteref" href="#fn">1</a></p><span epub:type="pagebreak">25</span>
            <aside id="fn" epub:type="footnote" hidden=""><p>1. <em>Note</em>.</p></aside><p>Read <em>more</em>.</p>"""
        val chapter = Chapter(0, null, html, contentRewriter.extractPlainText(html))
        val tokens = TokenizerRegistry.resolve("en").tokenize(chapter)
        assertEquals(listOf("1", ".", "Note", "."), tokens.filter { it.asideId != 0 }.map { it.text })
        assertEquals(listOf("Note", "more"), tokens.filter { it.authorEmphasis }.map { it.text })
    }

    @Test
    fun printedPageNumbersAndInlineImagesDoNotUnmarkFollowingAsides() {
        val html = """<p>Sea<img src="a.png"/>side</p><p class="pagenum">12</p>
            <p>Sea<svg><image href="a.png"/></svg>side</p><aside>Seaside</aside><p>Seaside</p>"""
        for (language in listOf("en", "ar", "ja")) {
            val tokens = TokenizerRegistry.resolve(language).tokenize(Chapter(0, null, html, contentRewriter.extractPlainText(html)))
            assertEquals(language, listOf(0, 0, 1, 0), tokens.filter { it.text == "Seaside" }.map { it.asideId })
        }
    }

    @Test
    fun dashBeforeANumberedNoteIsNotAMinusSign() {
        val html = "<p>One more thing —</p><aside>1. Note</aside><p>After</p>"
        for (language in listOf("en", "ar", "ja")) {
            val tokens = TokenizerRegistry.resolve(language).tokenize(Chapter(0, null, html, contentRewriter.extractPlainText(html)))
            assertEquals(language, listOf(0, 1, 0), tokens.toParagraphs().map { it.asideId })
            assertEquals(language, "—", tokens.toParagraphs().first().tokens.last().text)
        }
    }

    @Test
    fun openingMarksCannotPullTheNextAsideAcrossABreak() {
        val html = "<p>Before (</p><aside>Note</aside><p>After</p>"
        val tokens = TokenizerRegistry.resolve("en").tokenize(Chapter(0, null, html, contentRewriter.extractPlainText(html)))
        for (source in listOf(tokens, tokens.filterNot { it.type == TokenType.PARAGRAPH_BREAK })) {
            val frames = ComprehensionRsvpEngine().generateFrames(source, 0, RsvpConfig())
            val text = frames.flatMap { it.tokens }.map { it.text }.filter { it.isNotBlank() }
            assertEquals(listOf("Before", "(", "Note", "After"), text)
            assertTrue(frames.all { frame -> frame.tokens.map { it.asideId }.distinct().size == 1 })
        }
    }

    @Test
    fun punctuationOnlyAsideDoesNotLabelTheWordAfterIt() {
        val html = "<p>Before</p><aside>(</aside><p>After</p>"
        val tokens = TokenizerRegistry.resolve("en").tokenize(Chapter(0, null, html, contentRewriter.extractPlainText(html)))
        val frames = ComprehensionRsvpEngine().generateFrames(tokens, 0, RsvpConfig())
        assertEquals(listOf("Before", "After"), frames.flatMap { it.tokens }.map { it.text }.filter { it.isNotBlank() })
        assertTrue(frames.none { frame -> frame.tokens.any { it.asideId != 0 } })
    }

    @Test
    fun singleMobiChapterDoesNotMixTheMetadataTitleIntoAsideMatching() {
        val html = "<html><head><title>Title</title></head><body><p>Before</p><aside>Details</aside><p>After</p></body></html>"
        val chapter = MobiContentProcessor().splitHtmlIntoChapters(html, "Fallback").single()
        assertEquals("Before\n\nDetails\n\nAfter", chapter.plainText)
        val tokens = TokenizerRegistry.resolve("en").tokenize(chapter)
        assertEquals(listOf("Details"), tokens.filter { it.asideId != 0 }.map { it.text })
    }

    @Test
    fun mismatchedReadingTextNeverLabelsAnUnrelatedOccurrence() {
        val chapter = Chapter(0, null, "<aside>Repeated</aside><p>Repeated</p>", "Repeated")
        assertEquals(0, TokenizerRegistry.resolve("en").tokenize(chapter).single().asideId)
    }

    @Test
    fun htmlAndMarkdownKeepAuthoredAsidesAndDropUnsafeAttributes() {
        val html = """<p>Start</p><section role="note" onclick="bad()">Side</section><p>End</p>"""
        val markdown = "Start\n<aside onclick='bad()'><p>Side</p></aside>\nEnd"
        for ((extension, source) in listOf("html" to html, "md" to markdown, "md" to "Start\n> [!NOTE]\n> Side\nEnd")) {
            val request = BinaryBookParseRequest(BookId("aside"), source.toByteArray(), "book.$extension", extension)
            val chapter = TextFileParserEngine.parse(request).chapters.single()
            assertEquals("Start\n\nSide\n\nEnd", chapter.plainText)
            assertTrue("onclick" !in chapter.htmlContent)
            assertEquals(listOf(0, 1, 0), TokenizerRegistry.resolve("en").tokenize(chapter).toParagraphs().map { it.asideId })
        }
    }

    @Test
    fun mobiSidebarHeadingDoesNotStartANewChapter() {
        val html = "<h1>Chapter One</h1><p>Before</p><aside><h2>Tip</h2><p>Here</p></aside><p>After</p>" +
            "<h1>Chapter Two</h1><p>More</p>"
        val chapters = MobiContentProcessor().splitHtmlIntoChapters(html, "Fallback")
        assertEquals(2, chapters.size)
        val tokens = TokenizerRegistry.resolve("en").tokenize(chapters.first())
        assertEquals(listOf("Tip", "Here"), tokens.filter { it.asideId != 0 }.map { it.text })
    }

    @Test
    fun webArticleRetainsItsAsideWithoutPullingInSiteFurniture() {
        val html = """<aside>Outside</aside><article><h1>Article</h1><p>${"First paragraph. ".repeat(10)}</p>
            <aside class="related">Related links</aside><aside><p>Side</p><p>Details</p></aside>
            <aside class="ad">Advert</aside><p>End</p></article>"""
        val chapter = WebArticleExtractor(TestDispatchers).parseHtml(html, "https://example.com/", BookId("web")).chapters.single()
        val tokens = TokenizerRegistry.resolve("en").tokenize(chapter)
        assertTrue(listOf("Outside", "Related", "Advert").none { it in chapter.plainText })
        assertEquals(listOf(0, 1, 1, 0), tokens.toParagraphs().map { it.asideId })
    }
}
