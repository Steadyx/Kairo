package com.kairo.reader.data.token

import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.LinkedAside
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType
import com.kairo.reader.core.text.TokenTextPositionResolver
import com.kairo.reader.core.tokenization.ChapterTokenizer
import com.kairo.reader.data.books.EpubContentRewriter
import org.jsoup.Jsoup
import org.jsoup.nodes.Element

// Resolve persisted links at read time so existing libraries keep their original token indices.
internal suspend fun ChapterTokenizer.tokenizeWithLinkedAsides(
    chapter: Chapter,
    loadChapter: suspend (Int) -> Chapter,
): List<Token> {
    val tokens = tokenize(chapter)
    val html = chapter.htmlContent
    if (!html.contains("<sup", ignoreCase = true) || !html.contains("kairo://chapter/")) return tokens

    val body = Jsoup.parse(html).body()
    val references = body.select("sup > a[id][href], a[id][href]:has(> sup)")
        .filter { NOTE_LINK.matches(it.attr("href")) && NUMBER.matches(it.text()) }
    if (references.isEmpty()) return tokens
    val source = EpubContentRewriter().extractPlainTextWithAnchors(html)
    if (source.text != chapter.plainText) return tokens
    val offsets = references.mapNotNull { source.anchorOffsets[it.id()] }
    val indices = TokenTextPositionResolver.resolveTokenIndices(source.text, tokens, offsets)
    val result = tokens.toMutableList()
    var remaining = MAX_NOTE_CHARS
    val groups = references.groupBy { it.attr("href").substringBefore('#').substringAfterLast('/').toIntOrNull() }
    for ((index, links) in groups.entries.take(MAX_NOTE_CHAPTERS)) {
        if (index == null || remaining <= 0) continue
        val target = try {
            if (index == chapter.index) body else Jsoup.parse(loadChapter(index).htmlContent).body()
        } catch (_: IllegalArgumentException) {
            // A stale reference must not make the source chapter unreadable.
            continue
        }
        val anchors = target.select("a[id][href]").associateBy { it.id() }
        links.forEach { link ->
            val offset = source.anchorOffsets[link.id()] ?: return@forEach
            val position = indices[offset] ?: return@forEach
            val token = tokens[position]
            val marker = link.text()
            if (!token.text.endsWith(marker) || !source.text.startsWith(marker, offset)) return@forEach
            val back = anchors[link.attr("href").substringAfter('#')] ?: return@forEach
            val note = noteBody(back, link, chapter.index) ?: return@forEach
            val text = note.text()
            if (text.isBlank() || text.length > remaining) return@forEach
            remaining -= text.length
            val words = tokenize(Chapter(index, null, note.outerHtml(), text))
                .map { it.copy(asideId = -position - 1) }
            if (words.any { it.type == TokenType.WORD }) {
                result[position] = token.copy(linkedAside = LinkedAside(marker, text, words, token.text.dropLast(marker.length)))
            }
        }
    }
    return result
}

private fun noteBody(back: Element, reference: Element, chapter: Int): Element? {
    if (back.attr("href") != "kairo://chapter/$chapter#${reference.id()}" || back.text() != reference.text()) return null
    val paragraph = back.closest("p, li") ?: return null
    val marker = back.parent()?.takeIf { it.normalName() == "sup" } ?: back
    if (paragraph.firstElementChild() != marker || !paragraph.text().startsWith(back.text())) return null
    return paragraph.clone().apply { firstElementChild()?.remove() }
}

private val NOTE_LINK = Regex("""kairo://chapter/\d+#(?:fn|footnote|endnote|note)[-_.]?\d+[a-z]?""", RegexOption.IGNORE_CASE)
private val NUMBER = Regex("""\d{1,5}""")
private const val MAX_NOTE_CHAPTERS = 32
private const val MAX_NOTE_CHARS = 100_000
