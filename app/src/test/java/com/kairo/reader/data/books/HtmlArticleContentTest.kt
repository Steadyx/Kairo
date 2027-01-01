package com.kairo.reader.data.books

import com.kairo.reader.core.model.ArticleFormat
import com.kairo.reader.core.model.ArticleSupplement
import com.kairo.reader.core.model.Book
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.model.joinTokensForDisplay
import com.kairo.reader.core.rsvp.ComprehensionRsvpEngine
import com.kairo.reader.core.text.TokenTextPositionResolver
import com.kairo.reader.core.tokenization.TokenizerRegistry
import com.kairo.reader.core.tokenization.countChapterWords
import com.kairo.reader.ui.reader.ChapterPage
import com.kairo.reader.ui.reader.ReaderImageBlock
import com.kairo.reader.ui.reader.ReaderParagraphBlock
import com.kairo.reader.ui.reader.ReaderSupplementBlock
import com.kairo.reader.ui.reader.buildReaderBlocks
import com.kairo.reader.ui.reader.sliceBlocksForPage
import com.kairo.reader.ui.reader.toParagraphs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlArticleContentTest {
    private val id = BookId("story")
    private val intro = "This is the introduction to an article about reading, science and human perception. ".repeat(2).trim()
    private val tokenizer = TokenizerRegistry.resolve("en")

    private fun imports(body: String): List<Book> {
        val html = "<title>Story</title><article><p>$intro</p>$body</article>"
        return listOf(
            TextFileParserEngine.parse(BinaryBookParseRequest(id, html.toByteArray(), "story.html", "html")),
            WebArticleExtractor(TestDispatchers).parseHtml(html, "https://example.com/story", id),
        )
    }

    @Test
    fun bothImportsBuildTheSameOutlineAndReturnToProseAfterBackMatter() {
        val body = """
            <h2>Repeated</h2><p>A paragraph.</p><h4>Detail</h4><p>In detail.</p>
            <h3>See also</h3><ul><li>Supplement</li></ul><h4>Related links</h4><p>More information</p>
            <h2>Repeated</h2><p>Another paragraph.</p><h2>References</h2><ol><li>Book source</li></ol>
        """.trimIndent()
        for (book in imports(body)) {
            val chapter = book.chapters.single()
            assertEquals(listOf("Story", "Repeated", "Detail", "Repeated"), book.tableOfContents.map { it.label })
            assertEquals(listOf(0, 0, 1, 0), book.tableOfContents.map { it.depth })
            val tokens = tokenizer.tokenize(chapter)
            val targets = book.tableOfContents.map {
                TokenTextPositionResolver.resolveTokenIndex(chapter.plainText, tokens, requireNotNull(it.target).characterOffset)
            }
            assertEquals(listOf("This", "Repeated", "Detail", "Repeated"), targets.map { tokens[it].text })
            assertEquals(targets.sorted().distinct(), targets)
            assertEquals(listOf(2, 4, 2), targets.drop(1).map { tokens[it].article?.heading })
            val sections = tokens.extras().filterIsInstance<ArticleSupplement.Section>()
            assertEquals(listOf("See also", "References"), sections.map { it.title })
            assertEquals(listOf("Supplement", "Related links", "More information"), sections.first().paragraphs)
            assertEquals(listOf("Book source"), sections.last().paragraphs)
            assertFalse(chapter.plainText.contains("Supplement"))
            assertTrue(chapter.plainText.endsWith("Another paragraph."))
        }
    }

    @Test
    fun listMarkersAndQuoteFormattingStayOutsideReadingPositions() {
        val body = """
            <ol start="4"><li><p>One</p><p>Continued</p><ul><li>Nested</li></ul></li>
            <li value="8">Two</li><li>Three</li></ol><blockquote><p>Quoted</p><p>Still quoted</p></blockquote><p>After</p>
        """.trimIndent()
        for (book in imports(body)) {
            val tokens = tokenizer.tokenize(book.chapters.single())
            val paragraphs = tokens.toParagraphs().drop(1)
            val styles = paragraphs.map { it.tokens.first().article }
            assertEquals(listOf("4.", null, "•", "8.", "9."), styles.take(5).map { it?.marker })
            assertEquals(listOf(1, 1, 2, 1, 1), styles.take(5).map { it?.listDepth })
            assertEquals(listOf(true, true, false), styles.takeLast(3).map { it?.quotation == true })
            assertTrue(tokens.none { it.text in setOf("4", "8", "9", "•") })
            assertTrue(paragraphs.drop(1).all { tokens[it.startIndex - 1].pauseAfterMs > 0 })
        }
    }

    @Test
    fun plainHtmlAndFormattedHtmlCountTheSameScientificExpressions() {
        for (body in listOf("<p>H₂O and E=mc²</p>", "<p>H<sub>2</sub>O and E=mc<sup>2</sup></p>")) {
            for (book in imports(body)) {
                val chapter = book.chapters.single()
                val tokens = tokenizer.tokenize(chapter)
                assertEquals(listOf("H₂O", "and", "E=mc²"), tokens.toParagraphs().last().tokens.map { it.text })
                assertEquals(tokens.count { it.type == TokenType.WORD }, countChapterWords(chapter, "en"))
            }
        }
    }

    @Test
    fun emphasisAbbreviationsAndScientificExpressionsSurviveLanguageSpecificTokenization() {
        val body = """
            <p><b>Bold</b> <em>italic</em> <del>struck</del> pre<strong>fix</strong>
            <abbr title="Rapid serial visual presentation">RSVP</abbr> H<sub>2</sub>O E=mc<sup>2</sup>
            and <code>arr[2]</code>.<sup class="reference">[2]</sup></p>
        """.trimIndent()
        for (book in imports(body)) {
            val chapter = book.chapters.single()
            for (language in listOf("en", "ar", "ja")) {
                val tokens = TokenizerRegistry.resolve(language).tokenize(chapter)
                assertEquals(listOf("2"), tokens.flatMap { it.references }.map { it.label })
                assertEquals(
                    listOf("H₂O", "E=mc²", "arr[2]"),
                    tokens.filter { it.article?.keepTogether == true }.map { it.text },
                )
                assertEquals("Rapid serial visual presentation", tokens.single { it.text == "RSVP" }.article?.spans?.single()?.definition)
            }
            val tokens = tokenizer.tokenize(chapter)
            assertEquals(ArticleFormat.BOLD, tokens.single { it.text == "Bold" }.article?.spans?.single()?.format)
            assertEquals(ArticleFormat.ITALIC, tokens.single { it.text == "italic" }.article?.spans?.single()?.format)
            assertEquals(ArticleFormat.STRIKE, tokens.single { it.text == "struck" }.article?.spans?.single()?.format)
            assertEquals(3, tokens.single { it.text == "prefix" }.article?.spans?.single()?.start)
            val words = ComprehensionRsvpEngine().generateFrames(tokens, 0, RsvpConfig()).flatMap { it.tokens }.map { it.text }
            assertTrue(words.containsAll(listOf("H₂O", "E=mc²", "arr[2]")))
            assertFalse(words.contains("Rapid"))
        }
    }

    @Test
    fun tablesFiguresAndLongCodeHaveOneReaderAnchorAndNoSpokenWords() {
        val body = """
            <table class="infobox"><caption>Measurements</caption><tr><th>Water</th><td>H<sub>2</sub>O</td></tr>
            <tr><td colspan="2">Summary</td></tr></table>
            <figure><img src="https://other.test/photo.png" alt="Sketch"><figcaption>Illustration</figcaption></figure>
            <p>Final paragraph.</p><pre><code>if (true) {
                work()
            }</code></pre>
        """.trimIndent()
        for (book in imports(body)) {
            val chapter = book.chapters.single()
            assertEquals("$intro\n\nFinal paragraph.", chapter.plainText)
            assertFalse(chapter.htmlContent.contains("other.test"))
            val tokens = tokenizer.tokenize(chapter)
            val before = requireNotNull(tokens.single { it.text == "Final" }.article).before
            val table = before.first() as ArticleSupplement.Table
            assertEquals("Measurements", table.title)
            assertEquals(2, table.rows.size)
            assertTrue(table.rows.first().first().header)
            assertEquals("H₂O", table.rows.first().last().text)
            assertEquals(2, table.rows.last().single().columns)
            assertEquals(ArticleSupplement.Figure(null, "Illustration", "Sketch"), before.last())
            assertEquals(ArticleSupplement.Code("if (true) {\n    work()\n}"), tokens.last().article?.after?.single())
            assertEquals(3, tokens.extras().size)
            assertEquals(1, tokens.count { it.type == TokenType.PARAGRAPH_BREAK })
        }
    }

    @Test
    fun spanningTableHeadersPreserveColumnAlignmentAndRespectRowGroups() {
        val html = """
            <table><thead><tr><th rowspan="0">Time</th><th colspan="2">Morning</th></tr>
            <tr><th>Pages</th><th>Minutes</th></tr></thead>
            <tbody><tr><td rowspan="2" colspan="2">One</td><td>17</td></tr><tr><td>15</td></tr>
            <tr><td>Two</td><td>9</td><td>14</td></tr></tbody></table>
            <table><tr><td colspan="999999">First</td><td>Last</td></tr></table>
        """.trimIndent()
        for (book in imports(html)) {
            val tables = tokenizer.tokenize(book.chapters.single()).extras().filterIsInstance<ArticleSupplement.Table>()
            val rows = tables.first().rows
            assertTrue(rows.all { row -> row.sumOf { it.columns } == 3 })
            assertEquals(listOf("", "Pages", "Minutes"), rows[1].map { it.text })
            assertEquals("One", rows[2].first().text)
            assertEquals(ArticleSupplement.Cell("", false, 2), rows[3].first())
            assertEquals("Two", rows[4].first().text)
            assertEquals("First · Last", tables.last().rows.single().single().text)
        }
    }

    @Test
    fun untrustedMarkupCannotInjectAssetsOrBlockSemantics() {
        val body = """
            <p data-kairo-extra="section" data-kairo-marker="99." data-kairo-depth="1">Ordinary</p>
            <img width="1" height="1" src="https://tracking.test/pixel" alt="tracking">
            <figure data-image="../private"><img src="file:///private"><figcaption>Safe</figcaption></figure>
            <p>After</p>
        """.trimIndent()
        for (book in imports(body)) {
            val chapter = book.chapters.single()
            val tokens = tokenizer.tokenize(chapter)
            assertTrue(chapter.plainText.endsWith("Ordinary\n\nAfter"))
            assertTrue(tokens.none { it.article?.marker != null })
            assertEquals(listOf(ArticleSupplement.Figure(null, "Safe", "")), tokens.extras())
            assertFalse(chapter.htmlContent.contains("private"))
        }
    }

    @Test
    fun onlyArticleImagesFromKnownOriginsCanBeDownloaded() {
        val base = "https://en.wikipedia.org/wiki/Page"
        val upload = "//thumb.wikimedia.org/wikipedia/commons/thumb/Diagram.png"
        assertEquals("https://en.wikipedia.org/wiki/figure.jpg", articleImageUrl(base, "figure.jpg"))
        assertEquals("https:$upload", articleImageUrl(base, upload))
        assertEquals(null, articleImageUrl(null, "https://example.com/photo.jpg"))
        assertEquals(null, articleImageUrl("https://fakewikipedia.org", upload))
        for (
        unsafe in listOf(
            "file:///secret",
            "content://document",
            "//other.org/p",
            "http://en.wikipedia.org/p",
            "//name@en.wikipedia.org/p",
            "//en.wikipedia.org:8443/p",
            "//upload.wikimedia.org/other",
            "//bad uri"
        )
        ) {
            assertEquals(unsafe, null, articleImageUrl(base, unsafe))
        }
    }

    @Test
    fun embeddedFigureIsSavedOnceAndCarriesLocalPathAndCaption() {
        val src = "data:image/png;base64,AAAA"
        val html = "<figure><img src='$src' alt='Alt'><figcaption>Figure one</figcaption></figure><p>After.</p>"
        val path = "kairo_html_assets/story/images/" + "a".repeat(32) + ".png"
        val book = TextFileParserEngine.parse(BinaryBookParseRequest(id, html.toByteArray(), "page.html", "html")) {
            assertEquals(src, it)
            path
        }
        val chapter = book.chapters.single()
        assertEquals(listOf(path), chapter.imagePaths)
        assertFalse(src in chapter.htmlContent)
        assertEquals(ArticleSupplement.Figure(path, "Figure one", "Alt"), tokenizer.tokenize(chapter).extras().single())
    }

    @Test
    fun pagingKeepsImageCaptionsAndTrailingSupplementsExactlyOnce() {
        val html = "<p>First</p><figure><img src='data:image/png;base64,AAAA'><figcaption>Caption</figcaption></figure>" +
            "<ol start='4'><li>Next passage</li></ol><pre>Trailing code</pre>"
        val chapter = TextFileParserEngine.parse(BinaryBookParseRequest(id, html.toByteArray(), "page.html", "html")) {
            "kairo_html_assets/story/images/" + "a".repeat(32) + ".png"
        }.chapters.single()
        val tokens = tokenizer.tokenize(chapter)
        val blocks = buildReaderBlocks(chapter.htmlContent, tokens.toParagraphs(), chapter.imagePaths)
        val pages = listOf(ChapterPage(0, 0, 1, 1), ChapterPage(1, 2, 2, 1), ChapterPage(2, 3, 3, 1))
        val slices = pages.map { sliceBlocksForPage(blocks, it) }
        assertEquals(1, slices.first().size)
        assertEquals("Caption", (slices[1].first() as ReaderImageBlock).figure?.caption)
        assertEquals("4.", (slices[1].last() as ReaderParagraphBlock).paragraph.tokens.single().article?.marker)
        assertEquals(null, (slices.last().first() as ReaderParagraphBlock).paragraph.tokens.single().article?.marker)
        assertEquals(ArticleSupplement.Code("Trailing code"), (slices.last().last() as ReaderSupplementBlock).content)
        assertEquals(1, slices.flatten().filterIsInstance<ReaderImageBlock>().size)
        assertEquals(1, slices.flatten().filterIsInstance<ReaderSupplementBlock>().size)
    }

    @Test
    fun sectionBoundariesKeepExternalLinksSelectableWithoutSwallowingFollowingProse() {
        val body = """
            <section><h2>External links</h2><ul><li><a href="https://example.org/guide">Guide</a></li>
            <li><a href="javascript:bad()">Other</a></li></ul></section><p>Still reading.</p>
        """.trimIndent()
        for (book in imports(body)) {
            val chapter = book.chapters.single()
            assertTrue(chapter.plainText.endsWith("Still reading."))
            assertFalse("javascript" in chapter.htmlContent)
            val section = tokenizer.tokenize(chapter).extras().single() as ArticleSupplement.Section
            assertEquals(listOf("Guide\nhttps://example.org/guide", "Other"), section.paragraphs)
        }
    }

    @Test
    fun readerKeepsIntentionalBreaksAndUnspacedJapaneseAroundMath() {
        val body = """
            <p>水はH<sub>2</sub>Oです。<br>次の行です。</p>
            <p><math><semantics><mrow><mi>E</mi><mo>=</mo><mi>m</mi><msup><mi>c</mi><mn>2</mn></msup></mrow>
            <annotation>duplicate source</annotation></semantics></math></p>
        """.trimIndent()
        for (book in imports(body)) {
            val chapter = book.chapters.single()
            val tokens = TokenizerRegistry.resolve("ja").tokenize(chapter)
            val paragraphs = tokens.toParagraphs()
            assertEquals("水はH₂Oです。\n次の行です。", joinTokensForDisplay(paragraphs[1].tokens))
            assertEquals("E=mc²", paragraphs.last().tokens.single().text)
            assertFalse("duplicate" in chapter.plainText)
        }
    }

    @Test
    fun readerCollectsRepeatedLinkedSourcesOnceOutsideTheArticleText() {
        val body = """
            <p>First.<sup><a href="#fn1">[1]</a></sup> Second.<sup><a href="#fn1">[1]</a></sup></p>
            <ol class="references"><li id="fn1">The same source.</li></ol>
        """.trimIndent()
        for (book in imports(body)) {
            val chapter = book.chapters.single()
            val tokens = tokenizer.tokenize(chapter)
            val blocks = buildReaderBlocks(chapter.htmlContent, tokens.toParagraphs(), chapter.imagePaths)
            val appendix = (blocks.last() as ReaderSupplementBlock).content as ArticleSupplement.Section
            assertEquals(listOf("[1] The same source."), appendix.paragraphs)
            assertEquals(2, tokens.sumOf { it.references.size })
            assertFalse("source" in chapter.plainText)
        }
    }

    private fun List<Token>.extras() = flatMap { it.article?.before.orEmpty() + it.article?.after.orEmpty() }
}
