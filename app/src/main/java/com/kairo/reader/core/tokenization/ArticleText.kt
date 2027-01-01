package com.kairo.reader.core.tokenization

import com.kairo.reader.core.model.ArticleFormat
import com.kairo.reader.core.model.ArticleSpan
import com.kairo.reader.core.model.SourceReference
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeVisitor

internal const val ARTICLE_PREFIX = "<!--kairo-article:1-->"
internal const val EXTRA = "data-kairo-extra"
internal const val LIST_MARKER = "data-kairo-marker"
internal const val LIST_DEPTH = "data-kairo-depth"
internal const val QUOTATION = "data-kairo-quote"

internal data class ArticleText(val text: String, val spans: List<ArticleSpan>, val references: List<Pair<Int, SourceReference>>,)

// Import and playback must agree on whitespace, offsets and inline scripts, including partial words.
internal fun Element.articleText(): ArticleText {
    val text = StringBuilder()
    val spans = mutableListOf<ArticleSpan>()
    val references = mutableListOf<Pair<Int, SourceReference>>()
    val starts = mutableMapOf<Element, Int>()
    var space = false
    traverse(object : NodeVisitor {
        override fun head(node: Node, depth: Int) {
            if (node is TextNode) {
                for (char in node.wholeText) {
                    if (char.isWhitespace()) {
                        space = text.isNotEmpty() && text.last() != '\n'
                    } else {
                        if (space) text.append(' ')
                        space = false
                        text.append(char)
                    }
                }
            } else if (node is Element) {
                when {
                    node.hasAttr(REFERENCE_LABEL) ->
                        references += (text.length - 1).coerceAtLeast(0) to
                            SourceReference(node.attr(REFERENCE_LABEL), node.attr(REFERENCE_TEXT))
                    node.normalName() == "br" -> {
                        if (text.isNotEmpty() && text.last() != '\n') text.append('\n')
                        space = false
                    }
                    node.normalName() in FORMATS -> starts[node] = text.length
                }
            }
        }

        override fun tail(node: Node, depth: Int) {
            if (node !is Element) return
            var start = starts.remove(node) ?: return
            while (start < text.length && text[start].isWhitespace()) start++
            if (start == text.length) return
            val format = FORMATS.getValue(node.normalName())
            val alphabet = when (format) {
                ArticleFormat.SUPER -> SUPER
                ArticleFormat.SUB -> SUB
                else -> null
            }
            if (alphabet != null && (start until text.length).all { text[it] in SCRIPT_BASE }) {
                for (i in start until text.length) text[i] = alphabet[SCRIPT_BASE.indexOf(text[i])]
                return
            }
            spans += ArticleSpan(format, start, text.length, node.attr("title"))
        }
    })
    return ArticleText(text.toString().trimEnd(), spans, references)
}

private const val SCRIPT_BASE = "0123456789+-=()"
private const val SUPER = "⁰¹²³⁴⁵⁶⁷⁸⁹⁺⁻⁼⁽⁾"
private const val SUB = "₀₁₂₃₄₅₆₇₈₉₊₋₌₍₎"
private val FORMATS = mapOf(
    "b" to ArticleFormat.BOLD,
    "strong" to ArticleFormat.BOLD,
    "i" to ArticleFormat.ITALIC,
    "em" to ArticleFormat.ITALIC,
    "s" to ArticleFormat.STRIKE,
    "del" to ArticleFormat.STRIKE,
    "code" to ArticleFormat.CODE,
    "sup" to ArticleFormat.SUPER,
    "sub" to ArticleFormat.SUB,
    "abbr" to ArticleFormat.ABBREVIATION,
)
