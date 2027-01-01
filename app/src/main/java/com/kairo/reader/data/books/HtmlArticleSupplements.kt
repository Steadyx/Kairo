package com.kairo.reader.data.books

import com.kairo.reader.core.model.MAX_ARTICLE_COLUMNS
import com.kairo.reader.core.tokenization.EXTRA
import com.kairo.reader.core.tokenization.articleText
import org.jsoup.nodes.Element

internal fun Element.isSupplement(): Boolean = when (normalName()) {
    "table" -> attr("role") !in setOf("presentation", "none")
    "pre", "img" -> true
    "figure" -> selectFirst("img") != null && selectFirst("table, pre, blockquote") == null
    else -> attr("role") in REFERENCE_ROLES || hasClass("footnotes") || (normalName() == "ol" && hasClass("references"))
}

internal fun Element.supplementaryBlocks(): List<ArticleBlock> =
    when (normalName()) {
        "table" -> listOfNotNull(articleTable())
        "pre" -> wholeText().trimEnd('\n', '\r').takeIf { it.isNotBlank() }?.let {
            listOf(ArticleBlock(Element("pre").attr(EXTRA, "code").text(it)))
        }.orEmpty()
        "img", "figure" -> articleFigures()
        else -> {
            val heading = selectFirst("h1, h2, h3, h4, h5, h6")
            val items = select("li").ifEmpty { select("p") }.map { it.text() }
            val title = heading?.text() ?: attr("aria-label")
            val paragraphs = items.ifEmpty { listOf(text().removePrefix(title).trim()) }
            listOfNotNull(section(title, paragraphs))
        }
    }

// An exact heading starts back matter. An equally or more prominent heading returns to prose.
internal fun List<ArticleBlock>.groupSupplementarySections(): List<ArticleBlock> = buildList {
    var index = 0
    while (index < this@groupSupplementarySections.size) {
        val block = this@groupSupplementarySections[index++]
        if (block.heading == 0 || block.aside != null || block.text.trimEnd(':', '：').lowercase() !in BACK_MATTER) {
            add(block)
            continue
        }
        val lines = mutableListOf<String>()
        val extras = mutableListOf<ArticleBlock>()
        while (index < this@groupSupplementarySections.size) {
            val child = this@groupSupplementarySections[index]
            if (child.heading in 1..block.heading) break
            if (block.section != null && child.section !== block.section && child.section?.parents()?.contains(block.section) != true) break
            when {
                child.element.attr(EXTRA) == "section" -> lines += child.element.children().map { it.text() }
                child.text.isNotBlank() -> {
                    val destinations = child.links.distinct().filterNot { it in child.text }
                    lines += (listOf(child.text) + destinations).joinToString("\n")
                }
                else -> extras += child
            }
            index++
        }
        section(block.text, lines)?.let { add(it) }
        addAll(extras)
    }
}

private fun section(title: String, paragraphs: List<String>): ArticleBlock? {
    val element = Element("details").attr(EXTRA, "section").attr("title", title)
    for (line in paragraphs) if (line.isNotBlank()) element.appendElement("p").text(line)
    return if (element.hasText()) ArticleBlock(element) else null
}

internal fun Element.isDecorativeImage(): Boolean =
    attr("role") in setOf("presentation", "none") ||
        listOf("width", "height").any { (attr(it).removeSuffix("px").toIntOrNull() ?: Int.MAX_VALUE) < MIN_FIGURE_SIZE }

private fun Element.articleFigures(): List<ArticleBlock> {
    val caption = if (normalName() == "figure") text() else ""
    val images = if (normalName() == "img") listOf(this) else select("img")
    val result = mutableListOf<ArticleBlock>()
    for (image in images) {
        if (image.isDecorativeImage()) continue
        val src = image.attr("data-src").ifBlank { image.attr("src") }.trim()
        val alt = image.attr("alt").trim()
        if (src.isBlank() && alt.isBlank()) continue
        val figure = Element("figure").attr(EXTRA, "figure").attr("data-alt", alt)
        result += ArticleBlock(figure, image = src.takeIf { it.isNotBlank() })
    }
    if (caption.isNotBlank()) {
        if (result.isEmpty()) result += ArticleBlock(Element("figure").attr(EXTRA, "figure"))
        result.last().element.attr("title", caption)
    }
    return result
}

private fun Element.articleTable(): ArticleBlock? {
    val table = Element("table").attr(EXTRA, "table")
    table.attr("title", selectFirst("caption")?.text() ?: attr("aria-label"))
    val occupied = IntArray(MAX_ARTICLE_COLUMNS)
    var group: Element? = null
    for (row in select("tr")) {
        if (row.closest("table") !== this) continue
        if (row.parent() !== group) {
            group = row.parent()
            occupied.fill(0)
        }
        table.appendChild(row.articleRow(occupied))
    }
    return if (table.hasText()) ArticleBlock(table) else null
}

// Reserve the columns already filled by a preceding rowspan, including rowspan=0 within a row group.
private fun Element.articleRow(occupied: IntArray): Element {
    val row = Element("tr")
    var column = 0
    for (cell in children()) {
        if (cell.normalName() != "td" && cell.normalName() != "th") continue
        val start = column
        while (column < occupied.size && occupied[column] > 0) column++
        if (column > start) row.appendElement("td").attr("colspan", (column - start).toString())
        val width = (cell.attr("colspan").toIntOrNull() ?: 1).coerceIn(1, MAX_ARTICLE_COLUMNS)
        val height = cell.attr("rowspan").toIntOrNull() ?: 1
        if (column < occupied.size && height != 1) {
            occupied.fill(if (height == 0) Int.MAX_VALUE else height, column, minOf(occupied.size, column + width))
        }
        val output = row.appendElement(cell.normalName())
        val text = if (cell.selectFirst("sup, sub") == null) cell.text() else cell.articleText().text
        output.text(text.ifBlank { cell.selectFirst("img")?.attr("alt").orEmpty() })
        if (width > 1) output.attr("colspan", width.toString())
        column += width
    }
    for (index in occupied.indices) if (occupied[index] > 0) occupied[index]--
    return row
}

private const val MIN_FIGURE_SIZE = 32
private val REFERENCE_ROLES = setOf("doc-bibliography", "doc-endnotes", "doc-footnotes")
private val BACK_MATTER = setOf(
    "see also", "further reading", "external links", "references", "bibliography", "works cited", "notes and references",
    "endnotes", "footnotes", "cited works", "selected bibliography", "literature cited",
    "siehe auch", "literatur", "weblinks", "einzelnachweise", "bibliographie", "références", "voir aussi",
    "notes et références", "liens externes", "véase también", "referencias", "bibliografía", "enlaces externos",
    "ver também", "referências", "bibliografia", "ligações externas", "leitura adicional",
    "参考文献", "脚注", "関連項目", "外部リンク", "出典", "参见", "外部链接", "參考文獻", "參見", "外部連結",
    "مراجع", "المراجع", "وصلات خارجية", "انظر أيضًا", "انظر أيضا", "روابط خارجية",
)
