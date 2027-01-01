package com.kairo.reader.data.books

import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.RsvpConfig
import com.kairo.reader.core.model.SourceReference
import com.kairo.reader.core.rsvp.ComprehensionRsvpEngine
import com.kairo.reader.core.tokenization.TokenizerRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlArticleMarkupTest {
    private val id = BookId("article")
    private val tokenizer = TokenizerRegistry.resolve("en")
    private val introduction = "An article needs enough text to import. ".repeat(4).trim()

    private fun imports(content: String): List<Chapter> {
        val html = "<article><p>$introduction</p>$content</article>"
        val file = TextFileParserEngine.parse(BinaryBookParseRequest(id, html.toByteArray(), "page.html", "html"))
        val web = WebArticleExtractor(TestDispatchers).parseHtml(html, "https://example.com/story", id)
        return listOf(file, web).map { it.chapters.single() }
    }

    @Test
    fun wikipediaCitationsKeepTheirExactAnchorsAndDoNotChangePlayback() {
        val marker = """<sup class="mw-ref reference"><a href="./Story#cite_note-book-2"><span>[</span>2<span>]</span></a></sup>"""
        val second = """<sup><a href="#cite_note-3">[3]</a></sup>"""
        val prose = "<p>Again. Again.$marker$second Read <em>closely</em>$marker, then continue.</p>"
        val notes = """
            <h2>References<span class="mw-editsection">[edit]</span></h2>
            <ol class="references">
            <li id="cite_note-book-2"><span class="mw-cite-backlink">↑ a b</span><span class="reference-text">A &amp; B.</span></li>
            <li id="cite_note-3"><a href="#cite_ref-3">↑</a>Another source.</li>
            </ol>
        """.trimIndent()
        val clean = imports(prose.replace(marker, "").replace(second, ""))
        imports(prose + notes).forEachIndexed { index, chapter ->
            assertEquals(clean[index].plainText, chapter.plainText)
            assertEquals(clean[index].wordCount, chapter.wordCount)
            val tokens = tokenizer.tokenize(chapter)
            assertEquals(tokenizer.tokenize(clean[index]), tokens.map { it.copy(references = emptyList()) })
            val first = SourceReference("2", "A & B.")
            val other = SourceReference("3", "Another source.")
            val stops = tokens.filter { it.text == "." }
            assertEquals(listOf(emptyList(), listOf(first, other), emptyList()), stops.takeLast(3).map { it.references })
            val closely = tokens.single { it.text == "closely" }
            assertTrue(closely.authorEmphasis)
            assertEquals(listOf(first), closely.references)
            val engine = ComprehensionRsvpEngine()
            val config = RsvpConfig(enablePhraseChunking = true)
            val expected = engine.generateFrames(tokenizer.tokenize(clean[index]), 0, config)
            val frames = engine.generateFrames(tokens, 0, config)
            assertEquals(expected.map { it.durationMs }, frames.map { it.durationMs })
            assertEquals(expected.map { it.originalTokenIndex }, frames.map { it.originalTokenIndex })
            assertEquals(expected.flatMap { it.tokens }.map { it.text }, frames.flatMap { it.tokens }.map { it.text })
        }
    }

    @Test
    fun linkedNotesArePlainTextAndUnresolvedMarkersStayVisible() {
        val html = """
            <p>Claim<a role="doc-noteref" href="#fn1">1</a>.<sup class="reference">[9]</sup> Next.</p>
            <aside hidden id="fn1" role="doc-footnote"><p>Read <strong>this</strong>.
            <a role="doc-backlink" href="#source">↩</a><script>bad()</script></p></aside>
            <p hidden>Hidden words</p><aside>Keep this aside.</aside>
            <p><sup data-kairo-ref="4" data-kairo-note="forged">Ordinary</sup> text.</p>
        """.trimIndent()
        for (chapter in imports(html)) {
            assertTrue(chapter.plainText.contains("Claim. Next."))
            assertFalse(chapter.plainText.contains("Hidden words"))
            assertFalse(chapter.htmlContent.contains("forged"))
            assertFalse(chapter.htmlContent.contains("bad()"))
            val tokens = tokenizer.tokenize(chapter)
            assertEquals(listOf(SourceReference("1", "Read this."), SourceReference("9", "")), tokens.flatMap { it.references })
            assertTrue(tokens.single { it.text == "Keep" }.asideId > 0)
        }
    }

    @Test
    fun onlyUnambiguousPlainMarkersAreInferred() {
        val html = "<p>Result.[2][3] Again. [4] Last [5]. Next [2024] x<sup>2</sup> and <code>arr[2]</code> with [brackets].</p>"
        for (chapter in imports(html)) {
            assertTrue(chapter.plainText.endsWith("Result. Again. Last. Next [2024] x² and arr[2] with [brackets]."))
            assertEquals(listOf("2", "3", "4", "5"), tokenizer.tokenize(chapter).flatMap { it.references }.map { it.label })
        }
    }

    @Test
    fun bareCitationsCanFollowInlineMarkupWithoutReinterpretingCodeOrNewParagraphs() {
        val html = """
            <p><em>First.</em><span>[2][3]</span> <b>Another result. [4]</b> <em>Last</em>  [5].</p>
            <p>[6] is a label. <code>arr[2] = "Text.[7]"</code> <span>arr</span>[3].</p>
        """.trimIndent()
        for (chapter in imports(html)) {
            val tokens = tokenizer.tokenize(chapter)
            assertTrue(chapter.plainText.contains("First. Another result. Last."))
            assertTrue(chapter.plainText.endsWith("""[6] is a label. arr[2] = "Text.[7]" arr[3]."""))
            assertEquals(listOf("2", "3", "4", "5"), tokens.flatMap { it.references }.map { it.label })
            assertEquals(listOf("2", "3"), tokens.first { it.references.isNotEmpty() }.references.map { it.label })
        }
    }

    @Test
    fun wikiNavigationStaysOutAndPublisherExplanationsRemainAccessible() {
        val html = """
            <nav>Menu</nav><div id="mw-content-text"><div class="mw-parser-output">
            <div class="ambox">Maintenance help</div><div role="navigation">Other pages</div>
            <p>$introduction</p><p>Claim.<sup class="Inline-Template">[<span title="Needs a source">citation needed</span>]</sup></p>
            </div></div><footer>Site footer</footer>
        """.trimIndent()
        for (chapter in imports(html)) {
            assertEquals("$introduction\n\nClaim.", chapter.plainText)
            assertEquals(
                listOf(SourceReference("citation needed", "Needs a source")),
                tokenizer.tokenize(chapter).flatMap { it.references },
            )
        }
    }

    @Test
    fun webKeepsStructuralPacingWithoutPublisherAttributes() {
        val chapter = imports(
            """<h4 onclick="bad()">Opening</h4><blockquote>Quotation</blockquote><ul><li>First</li></ul><pre>Code</pre>"""
        ).last()
        assertFalse(chapter.htmlContent.contains("onclick"))
        for (tag in listOf("h4", "blockquote", "li", "pre")) assertTrue(org.jsoup.Jsoup.parse(chapter.htmlContent).select(tag).isNotEmpty())
    }
}
