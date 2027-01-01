package com.kairo.reader.core.tokenization

import org.jsoup.nodes.Element

// Only block-level semantics count. Inline note references and ordinary quotations remain prose.
internal fun Element.isBookAside(): Boolean {
    if (normalName() == "aside") return true
    if (normalName() !in ASIDE_CONTAINERS) return false
    return hasMarker("epub:type", ASIDE_TYPES) || hasMarker("role", ASIDE_ROLES) || hasMarker("class", ASIDE_CLASSES)
}

internal fun Element.outermostAsides(): List<Element> =
    getAllElements().filter { it.isBookAside() && it.parents().none(Element::isBookAside) }

internal fun Element.hasMarker(attribute: String, markers: Set<String>): Boolean =
    hasAttr(attribute) && attr(attribute).lowercase().split(SPACE).any { it in markers }

internal fun String.mayContainAside(): Boolean = ASIDE_MARKUP.containsMatchIn(this)

private val ASIDE_CONTAINERS = setOf("div", "section", "article", "p", "blockquote", "figure", "li")
private val ASIDE_CLASSES = setOf("aside", "sidebar", "sidenote", "side-note", "pullquote", "pull-quote")
private val ASIDE_TYPES = setOf("sidebar", "pullquote", "tip", "notice", "warning", "note", "footnote", "endnote", "rearnote")
private val ASIDE_ROLES = setOf("complementary", "note", "doc-tip", "doc-notice", "doc-pullquote", "doc-footnote", "doc-endnote")
private val SPACE = Regex("\\s+")

// Ordinary EPUB chapter and page roles should not trigger a full DOM parse.
private val ASIDE_NAMES = (ASIDE_CLASSES + ASIDE_TYPES + ASIDE_ROLES).joinToString("|")
private val ASIDE_MARKUP = Regex(
    """<aside\b|\b(?:epub:type|role|class)\s*=\s*["']?[^"'<>]*\b(?:$ASIDE_NAMES)\b""",
    RegexOption.IGNORE_CASE,
)
