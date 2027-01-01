package com.kairo.reader.data.books

import com.kairo.reader.core.tokenization.REFERENCE_LABEL
import com.kairo.reader.core.tokenization.REFERENCE_TEXT
import org.jsoup.nodes.Element
import org.jsoup.nodes.TextNode

/** Keep references outside the reading text, before either importer drops publisher IDs and links. */
internal fun Element.prepareArticleMarkup() {
    selectFirst("#mw-content-text > .mw-parser-output")?.takeIf { it.hasText() }?.let { article ->
        article.remove()
        empty().appendChild(article)
        article.select(".hatnote, .navbox, .shortdescription, .ambox, .mw-indicators, [role=navigation]").remove()
    }
    select("script, style, template, noscript, iframe, form, button, svg, .mw-editsection").remove()
    select("[$REFERENCE_LABEL], [$REFERENCE_TEXT]").removeAttr(REFERENCE_LABEL).removeAttr(REFERENCE_TEXT)
    val candidates = select(REFERENCE_SELECTOR)
    if (candidates.isNotEmpty()) extractReferences(candidates)
    select("[hidden], [aria-hidden=true]").remove()
    markPlainReferences()
}

private fun Element.extractReferences(candidates: List<Element>) {
    val targets = select("[id]").associateBy { it.id() }
    val notes = mutableMapOf<Element, String>()
    var remaining = MAX_REFERENCE_CHARS
    for (element in candidates) {
        if (element.root() !== root() || element.closest(EXCLUDED_CONTEXT) != null) continue
        val link = if (element.normalName() == "a") element else element.selectFirst("a[href]")
        val fragment = link?.attr("href")?.substringAfter('#', "").orEmpty()
        val label = element.text().trim().removeSurrounding("[", "]").trim()
        if (!element.isReference(label, fragment)) continue
        val target = targets[fragment]?.takeIf { it.isNoteBody() && it !in element.parents() }
        val note = target?.let { notes[it] ?: it.referenceText() }
            ?: element.selectFirst("span[title]")?.attr("title")
            ?: element.attr("title")
        if (note.length > remaining) break
        remaining -= note.length
        if (target != null && note.isNotBlank()) notes[target] = note
        element.replaceWith(referenceMarker(label, note))
    }
    removeNoteBodies(notes.keys)
}

private fun removeNoteBodies(consumed: Set<Element>) {
    val lists = consumed.mapNotNull { it.closest(NOTE_LISTS) }.distinct()
    consumed.forEach { it.remove() }
    lists.filterNot(Element::hasText).forEach { list ->
        val section = list.closest("section[data-mw-section-id]")
        val heading = section?.selectFirst(".mw-heading")
        if (heading != null && section.text() == heading.text()) heading.remove()
        list.previousElementSibling()?.takeIf { it.normalName() in HEADINGS }?.remove()
        list.remove()
    }
}

private fun Element.isReference(label: String, fragment: String): Boolean {
    if (label.isBlank() || label.length > MAX_LABEL_LENGTH) return false
    val semantic = attr("role") in NOTE_ROLES || attr("epub:type") == "noteref" || hasClass("footnote-ref")
    val marked = hasClass("mw-ref") || hasClass("reference") || hasClass("Inline-Template")
    val bracketed = text().startsWith('[') && text().endsWith(']')
    if (semantic || (marked && (bracketed || normalName() == "sup"))) return true
    return NUMBER.matches(label) && (marked || bracketed || NOTE_ID.matches(fragment))
}

private fun Element.isNoteBody(): Boolean {
    if (normalName() !in NOTE_BLOCKS) return false
    if (attr("role") in BODY_ROLES || attr("epub:type") in NOTE_TYPES || closest(NOTE_LISTS) != null) return true
    return NOTE_ID.matches(id()) && selectFirst("h1, h2, h3, h4, h5, h6, article, section") == null
}

private fun Element.referenceText(): String {
    val body = (selectFirst(".reference-text, .mw-reference-text") ?: this).clone()
    body.select(".mw-cite-backlink, .footnote-backref, .footnote-back, [role=doc-backlink], a[href*=#cite_ref], a[href*=#fnref]").remove()
    return body.text()
}

private fun referenceMarker(label: String, note: String = ""): Element =
    Element("sup").attr(REFERENCE_LABEL, label).apply {
        if (note.isNotBlank()) attr(REFERENCE_TEXT, note)
    }

// Only infer bare numbers at sentence boundaries. Leave indexes, dates and bracketed prose alone.
private fun Element.markPlainReferences() {
    var remaining = MAX_PLAIN_MARKERS
    select("p, li, blockquote").asSequence().flatMap { it.textNodes() }.forEach { node ->
        val text = node.wholeText
        if ('[' !in text || node.parent()?.closest(EXCLUDED_CONTEXT) != null) return@forEach
        val matches = PLAIN_REFERENCE.toPattern().matcher(text)
        var cursor = 0
        while (remaining > 0 && matches.find()) {
            val start = matches.start()
            val spaced = start > 0 && text[start - 1].isWhitespace()
            val end = if (spaced) start - 1 else start
            val followsStop = end > 0 && text[end - 1] in ".!?。！？"
            val beforeStop = spaced && end > 0 && (matches.end() == text.length || text[matches.end()] in ".,;:!?。！？")
            if (!followsStop && !beforeStop && (cursor == 0 || end != cursor)) continue
            remaining--
            if (end > cursor) node.before(TextNode(text.substring(cursor, end)))
            node.before(referenceMarker(matches.group(1).orEmpty()))
            cursor = matches.end()
        }
        if (cursor > 0) node.text(text.substring(cursor))
        if (remaining == 0) return
    }
}

private const val MAX_REFERENCE_CHARS = 500_000
private const val MAX_PLAIN_MARKERS = 5_000
private const val MAX_LABEL_LENGTH = 48
private const val REFERENCE_SELECTOR =
    "sup, a[href*=#], span.reference, a[role=doc-noteref], a[role=doc-biblioref], a[epub:type=noteref], a.footnote-ref, a.reference"
private const val NOTE_LISTS = "ol.references, .footnotes, [role=doc-endnotes], [role=doc-bibliography]"
private const val EXCLUDED_CONTEXT = "pre, code, kbd, samp, math, .references, .footnotes, [role=doc-endnotes]"
private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
private val NOTE_BLOCKS = setOf("li", "aside", "p", "div", "section", "dd")
private val NOTE_ROLES = setOf("doc-noteref", "doc-biblioref")
private val BODY_ROLES = setOf("doc-footnote", "doc-endnote", "doc-biblioentry")
private val NOTE_TYPES = setOf("footnote", "endnote", "rearnote")
private val NOTE_ID = Regex("""(?:cite_note-.+|(?:fn|footnote|endnote|note|ref|bib)[-:_.]?\d+[a-z]?)""", RegexOption.IGNORE_CASE)
private val NUMBER = Regex("""\p{Nd}{1,5}""")
private val PLAIN_REFERENCE = Regex("""\[(\p{Nd}{1,3})](?=[\s\[.,;:!?。！？]|$)""")
