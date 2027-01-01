package com.kairo.reader.data.books

import com.kairo.reader.core.model.Book
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.MAX_READER_CHAPTER_LOCAL_IMAGE_CANDIDATES
import com.kairo.reader.core.model.TableOfContentsEntry
import com.kairo.reader.core.model.TableOfContentsTarget
import com.kairo.reader.core.model.countWords
import com.kairo.reader.core.tokenization.ARTICLE_PREFIX
import com.kairo.reader.core.tokenization.LIST_DEPTH
import com.kairo.reader.core.tokenization.LIST_MARKER
import com.kairo.reader.core.tokenization.PARAGRAPH_SEPARATOR
import com.kairo.reader.core.tokenization.QUOTATION
import com.kairo.reader.core.tokenization.REFERENCE_LABEL
import com.kairo.reader.core.tokenization.articleText
import com.kairo.reader.core.tokenization.isBookAside
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeFilter
import org.jsoup.select.NodeFilter.FilterResult

internal data class ArticleBlock(
    val element: Element,
    val text: String = "",
    val aside: Element? = null,
    val image: String? = null,
    val section: Element? = null,
    val links: List<String> = emptyList(),
) {
    val heading: Int = element.normalName().removePrefix("h").toIntOrNull() ?: 0
}

internal fun Element.articleBlocks(includeLooseText: Boolean = false): List<ArticleBlock> =
    ArticleCollector(includeLooseText).also { filter(it) }.blocks

// Rebuild only known elements. Never copy publisher attributes, external styles or active content.
private class ArticleCollector(private val includeLooseText: Boolean) : NodeFilter {
    val blocks = mutableListOf<ArticleBlock>()
    private val stack = mutableListOf<Element>()
    private val lists = mutableListOf<ArticleList>()
    private var aside: Element? = null
    private val inlineImages = mutableListOf<ArticleBlock>()
    private val links = mutableListOf<String>()
    private val sections = mutableListOf<Element>()
    private var block = Element("p")
    private var inline = block

    override fun head(node: Node, depth: Int): FilterResult {
        if (node is Element) {
            val tag = node.normalName()
            if (tag == "img" && stack.lastOrNull()?.normalName() in setOf("p", "li")) {
                inlineImages.addAll(node.supplementaryBlocks())
                return FilterResult.SKIP_ENTIRELY
            }
            if (node.isSupplement()) {
                val extra = node.supplementaryBlocks()
                if (extra.isNotEmpty()) {
                    flush()
                    blocks.addAll(extra.map { it.copy(section = sections.lastOrNull()) })
                }
                return FilterResult.SKIP_ENTIRELY
            }
            if (tag == "section") {
                flush()
                sections.add(node)
            }
            if (tag == "ol" || tag == "ul") {
                flush()
                lists += ArticleList(node)
            }
            if (isParagraph(node)) {
                flush()
                if (aside == null && node.isBookAside()) aside = node
                if (tag == "li") lists.lastOrNull()?.beginItem(node)
                stack.add(node)
            }
        }
        if (stack.isNotEmpty() || includeLooseText) appendInline(node)
        return FilterResult.CONTINUE
    }

    private fun appendInline(node: Node) {
        when {
            node is TextNode -> inline.appendChild(TextNode(node.wholeText))
            node is Element && node.hasAttr(REFERENCE_LABEL) -> inline.appendChild(node.clone())
            node is Element && node.normalName() == "br" -> inline.appendElement("br")
            node is Element && node.normalName() == "a" -> {
                val href = node.attr("href")
                if (href.startsWith("https://") && href.length <= MAX_LINK_LENGTH) links.add(href)
            }
            node is Element && node.normalName() in INLINE_TAGS -> {
                inline = inline.appendElement(if (node.normalName() == "strike") "s" else node.normalName())
                if (node.normalName() == "abbr") inline.attr("title", node.attr("title").trim().take(MAX_DEFINITION_LENGTH))
            }
            node is Element && node.isBlock && node !== stack.lastOrNull() -> inline.appendText(" ")
        }
    }

    override fun tail(node: Node, depth: Int): FilterResult {
        if (node !is Element) return FilterResult.CONTINUE
        when {
            node === stack.lastOrNull() -> {
                flush()
                if (node === aside) aside = null
                stack.removeAt(stack.lastIndex)
            }
            node.normalName() == "ol" || node.normalName() == "ul" -> {
                flush()
                lists.removeAt(lists.lastIndex)
            }
            node.normalName() in INLINE_TAGS && !node.hasAttr(REFERENCE_LABEL) -> inline = inline.parent() ?: block
            depth == 0 -> flush()
            node.isBlock -> inline.appendText(" ")
        }
        if (node === sections.lastOrNull()) {
            flush()
            sections.removeAt(sections.lastIndex)
        }
        return FilterResult.CONTINUE
    }

    private fun isParagraph(node: Element): Boolean =
        node.normalName() in BLOCK_TAGS ||
            node.isBookAside() ||
            (includeLooseText && node.normalName() in CONTAINERS && stack.none { it.normalName() in BLOCK_TAGS })

    private fun flush() {
        if (block.childNodeSize() == 0 && inlineImages.isEmpty() && links.isEmpty()) return
        val clean = block.articleText().text
        if (clean.isNotBlank()) {
            val inList = lists.isNotEmpty() && stack.any { it.normalName() == "li" }
            val quote = stack.any { it.normalName() == "blockquote" }
            val heading = stack.lastOrNull()?.normalName()?.takeIf { it in HEADINGS }
            block.tagName(
                heading ?: if (inList) {
                    "li"
                } else if (quote) {
                    "blockquote"
                } else {
                    "p"
                }
            )
            if (quote && block.normalName() != "blockquote") block.attr(QUOTATION, "")
            if (inList) {
                block.attr(LIST_DEPTH, lists.size.toString())
                lists.last().marker?.let { block.attr(LIST_MARKER, it) }
                lists.last().marker = null
            }
            blocks += ArticleBlock(block, clean, aside, section = sections.lastOrNull(), links = links.toList())
        }
        links.clear()
        if (inlineImages.isNotEmpty()) {
            blocks.addAll(inlineImages.map { it.copy(section = sections.lastOrNull()) })
            inlineImages.clear()
        }
        block = Element("p")
        inline = block
    }
}

private class ArticleList(list: Element) {
    private val ordered = list.normalName() == "ol"
    private val reversed = list.hasAttr("reversed")
    private var number = list.attr("start").toIntOrNull()?.toLong()
        ?: if (reversed) list.children().count { it.normalName() == "li" }.toLong() else 1L
    var marker: String? = null

    fun beginItem(item: Element) {
        number = item.attr("value").toIntOrNull()?.toLong() ?: number
        marker = if (ordered) "$number." else "•"
        number += if (reversed) -1 else 1
    }
}

internal fun List<ArticleBlock>.articleBook(
    id: BookId,
    title: String,
    authors: List<String>,
    languageTag: String?,
    saveImage: (String) -> String?,
): Book {
    val contents = mutableListOf<TableOfContentsEntry>()
    val levels = mutableListOf<Int>()
    val images = mutableSetOf<String>()
    var imageCount = 0
    val text = StringBuilder()
    val doc = Document.createShell("")
    doc.outputSettings().prettyPrint(false)
    val body = doc.body()
    var lastAside: Element? = null
    var container = body
    for (block in groupSupplementarySections()) {
        val element = block.element
        if (block.image != null) {
            val path = if (imageCount < MAX_READER_CHAPTER_LOCAL_IMAGE_CANDIDATES) saveImage(block.image) else null
            if (path != null) {
                imageCount++
                images += path
                element.attr("data-image", path)
            } else if (element.attr("title").isBlank() && element.attr("data-alt").isBlank()) {
                continue
            }
        }
        if (block.aside !== lastAside) {
            container = if (block.aside == null) body else body.appendElement("aside")
            lastAside = block.aside
        }
        if (block.text.isNotBlank()) {
            if (text.isNotEmpty()) text.append(PARAGRAPH_SEPARATOR)
            if (block.heading > 0 && block.aside == null) {
                while (levels.isNotEmpty() && levels.last() >= block.heading) levels.removeAt(levels.lastIndex)
                contents += TableOfContentsEntry(block.text, levels.size, TableOfContentsTarget(0, text.length))
                levels += block.heading
            }
            text.append(block.text)
        }
        container.appendChild(element)
    }
    if (text.isEmpty() && body.childrenSize() > 0) {
        body.prependElement("h1").text(title)
        text.append(title)
    }
    require(text.isNotBlank()) { "No readable text found in HTML file" }
    if ((contents.firstOrNull()?.target?.characterOffset ?: 0) > 0) {
        contents.add(0, TableOfContentsEntry(title, 0, TableOfContentsTarget(0)))
    }
    val html = ARTICLE_PREFIX + body.html()
    val plain = text.toString()
    val chapter = Chapter(0, title, html, plain, images.toList(), countWords(plain))
    return Book(id, title, authors, languageTag, listOf(chapter), contents)
}

private const val MAX_LINK_LENGTH = 2048
private const val MAX_DEFINITION_LENGTH = 512
private val HEADINGS = setOf("h1", "h2", "h3", "h4", "h5", "h6")
private val BLOCK_TAGS = HEADINGS + setOf("p", "li", "blockquote", "figcaption", "dt", "dd")
private val CONTAINERS = setOf("div", "section", "article", "header", "footer", "main", "address")
private val INLINE_TAGS = setOf("em", "strong", "b", "i", "del", "s", "strike", "sub", "sup", "abbr", "code")
