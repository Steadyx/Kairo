package com.kairo.reader.data.books

import com.kairo.reader.core.model.Book
import com.kairo.reader.core.model.BookId
import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.countWords

data class TextImportRequest(val content: String, val title: String? = null,)

data class SharedTextImport(val content: String, val title: String? = null,)

internal data class ParsedTextImport(val title: String, val plainText: String, val htmlContent: String,) {
    fun toBook(bookId: BookId): Book =
        Book(
            id = bookId,
            title = title,
            authors = emptyList(),
            chapters =
            listOf(
                Chapter(
                    index = 0,
                    title = null,
                    htmlContent = htmlContent,
                    plainText = plainText,
                    wordCount = countWords(plainText),
                )
            ),
        )
}

/** Converts pasted plain text or lightweight Markdown into reader-safe chapter content. */
internal object TextImportParser {
    fun parse(request: TextImportRequest, useHeadingAsTitle: Boolean = true): ParsedTextImport {
        val normalizedSource =
            request.content
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .trim()
        require(normalizedSource.isNotBlank()) { "Add some text before importing" }

        val lines = stripFrontMatter(normalizedSource.lines())
        val explicitHeading =
            lines.firstNotNullOfOrNull { line ->
                if ('#' !in line) return@firstNotNullOfOrNull null
                MARKDOWN_HEADING.matchEntire(line.trim())
                    ?.groupValues
                    ?.get(2)
                    ?.let(::cleanInlineMarkdown)
                    ?.takeIf(String::isNotBlank)
            }
        val blocks = parseWithAsides(lines, explicitHeading.takeIf { useHeadingAsTitle })
        val plainText =
            blocks
                .joinToString(separator = "\n\n") { block -> block.plainText }
                .replace(EXCESS_BLANK_LINES, "\n\n")
                .trim()
        require(plainText.isNotBlank()) { "No readable text found" }

        val title =
            request.title
                ?.trim()
                ?.takeIf(String::isNotBlank)
                ?: explicitHeading
                ?: derivePlainTextTitle(plainText)
                ?: DEFAULT_TITLE

        return ParsedTextImport(
            title = title.take(MAX_TITLE_LENGTH).trim(),
            plainText = plainText,
            htmlContent = blocks.joinToString(separator = "\n") { block -> block.html },
        )
    }

    private fun parseWithAsides(lines: List<String>, title: String?): List<TextBlock> {
        if (lines.none { it.contains("<aside", true) || it.contains("[!") }) return parseBlocks(lines, title)
        val blocks = mutableListOf<TextBlock>()
        var start = 0
        var inCode = false
        var index = 0
        while (index < lines.size) {
            val line = lines[index].trim()
            if (FENCE.matches(line)) inCode = !inCode
            val alert = ALERT.matches(line)
            if (inCode || (!alert && !ASIDE_OPEN.containsMatchIn(line))) {
                index++
                continue
            }
            val end = if (alert) {
                var next = index + 1
                while (next < lines.size && lines[next].trimStart().startsWith('>') && !ALERT.matches(lines[next].trim())) next++
                next
            } else {
                var last = index
                while (last < lines.size && !lines[last].trimEnd().endsWith("</aside>", true)) last++
                if (last == lines.size) break
                last + 1
            }
            blocks += parseBlocks(lines.subList(start, index), title.takeIf { start == 0 })
            val body = if (alert) {
                lines.subList(index + 1, end).map { it.trimStart().removePrefix(">") }
            } else {
                lines.subList(index, end).map { it.replace(HTML_PARAGRAPH, "\n\n") }.flatMap(String::lines)
            }
            val children = parseBlocks(body, null)
            if (children.isNotEmpty()) {
                val text = children.joinToString("\n\n") { it.plainText }
                val html = children.joinToString("\n", "<aside>", "</aside>") { it.html }
                blocks += TextBlock(text, html)
            }
            index = end
            start = index
        }
        blocks += parseBlocks(lines.subList(start, lines.size), title.takeIf { start == 0 })
        return blocks
    }

    private fun parseBlocks(
        lines: List<String>,
        titleHeading: String?,
    ): List<TextBlock> {
        val blocks = mutableListOf<TextBlock>()
        val paragraph = mutableListOf<String>()
        val listItems = mutableListOf<String>()
        var listOrdered = false
        var inCodeFence = false
        val codeLines = mutableListOf<String>()
        var skippedTitleHeading = false

        fun flushParagraph() {
            if (paragraph.isEmpty()) return
            val text = cleanInlineMarkdown(paragraph.joinToString(" "))
            if (text.isNotBlank()) {
                blocks += TextBlock(text, "<p>${text.escapeBookHtml()}</p>")
            }
            paragraph.clear()
        }

        fun flushList() {
            if (listItems.isEmpty()) return
            val tag = if (listOrdered) "ol" else "ul"
            val plain = listItems.joinToString("\n")
            val html =
                listItems.joinToString(
                    prefix = "<$tag>",
                    postfix = "</$tag>",
                    separator = "",
                ) { item -> "<li>${item.escapeBookHtml()}</li>" }
            blocks += TextBlock(plain, html)
            listItems.clear()
        }

        fun flushCode() {
            if (codeLines.isEmpty()) return
            val text = codeLines.joinToString("\n").trim()
            if (text.isNotBlank()) {
                blocks += TextBlock(text, "<pre>${text.escapeBookHtml()}</pre>")
            }
            codeLines.clear()
        }

        lines.forEach { sourceLine ->
            val trimmed = sourceLine.trim()
            if (FENCE.matches(trimmed)) {
                flushParagraph()
                flushList()
                if (inCodeFence) flushCode()
                inCodeFence = !inCodeFence
                return@forEach
            }
            if (inCodeFence) {
                codeLines += sourceLine
                return@forEach
            }
            if (trimmed.isBlank()) {
                flushParagraph()
                flushList()
                return@forEach
            }

            MARKDOWN_HEADING.matchEntire(trimmed)?.let { match ->
                flushParagraph()
                flushList()
                val level = match.groupValues[1].length.coerceIn(1, MAX_MARKDOWN_HEADING_LEVEL)
                val text = cleanInlineMarkdown(match.groupValues[2])
                if (!skippedTitleHeading && titleHeading != null && text == titleHeading) {
                    skippedTitleHeading = true
                } else if (text.isNotBlank()) {
                    blocks += TextBlock(text, "<h$level>${text.escapeBookHtml()}</h$level>")
                }
                return@forEach
            }

            LIST_ITEM.matchEntire(trimmed)?.let { match ->
                flushParagraph()
                val ordered = match.groupValues[1].firstOrNull()?.isDigit() == true
                if (listItems.isNotEmpty() && ordered != listOrdered) flushList()
                listOrdered = ordered
                cleanInlineMarkdown(match.groupValues[2])
                    .takeIf(String::isNotBlank)
                    ?.let(listItems::add)
                return@forEach
            }

            if (trimmed.startsWith('>')) {
                flushParagraph()
                flushList()
                val text = cleanInlineMarkdown(trimmed.trimStart('>', ' '))
                if (text.isNotBlank()) {
                    blocks += TextBlock(text, "<blockquote>${text.escapeBookHtml()}</blockquote>")
                }
                return@forEach
            }

            if (HORIZONTAL_RULE.matches(trimmed)) {
                flushParagraph()
                flushList()
                return@forEach
            }
            paragraph += trimmed
        }

        flushParagraph()
        flushList()
        flushCode()
        return blocks
    }

    private fun stripFrontMatter(lines: List<String>): List<String> {
        if (lines.firstOrNull()?.trim() != "---") return lines
        val closingIndex = lines.drop(1).indexOfFirst { it.trim() == "---" }
        return if (closingIndex >= 0) lines.drop(closingIndex + 2) else lines
    }

    private fun derivePlainTextTitle(plainText: String): String? {
        val firstLine = plainText.lineSequence().firstOrNull()?.trim().orEmpty()
        if (firstLine.isBlank() || firstLine.length > MAX_DERIVED_TITLE_LENGTH) return null
        if (firstLine.split(WHITESPACE).size > MAX_DERIVED_TITLE_WORDS) return null
        return firstLine.trimEnd('.', ':', ';', '!', '?').takeIf(String::isNotBlank)
    }

    private fun cleanInlineMarkdown(value: String): String {
        val text = if (INLINE_MARKER.containsMatchIn(value)) stripInlineMarkdown(value) else value
        return text.replace(REDUNDANT_WHITESPACE, " ").trim()
    }

    private fun stripInlineMarkdown(value: String): String =
        value
            .replace(MARKDOWN_IMAGE) { match -> match.groupValues[1] }
            .replace(MARKDOWN_LINK) { match -> match.groupValues[1] }
            .replace(AUTOLINK) { match -> match.groupValues[1] }
            .replace(INLINE_CODE) { match -> match.groupValues[1] }
            .replace(HTML_TAG) { match ->
                if (match.groupValues[1].lowercase() in SUPPORTED_HTML_TAGS) {
                    ""
                } else {
                    match.value
                }
            }
            .replace(STRIKETHROUGH) { match -> match.groupValues[1] }
            .replace(EMPHASIS_MARKERS, "")
            .replace(ESCAPED_MARKDOWN) { match -> match.groupValues[1] }

    private data class TextBlock(val plainText: String, val html: String)

    private const val DEFAULT_TITLE = "Imported text"
    private const val MAX_TITLE_LENGTH = 120
    private const val MAX_DERIVED_TITLE_LENGTH = 72
    private const val MAX_DERIVED_TITLE_WORDS = 10
    private val ASIDE_OPEN = Regex("""^<aside(?:\s|>)""", RegexOption.IGNORE_CASE)
    private val HTML_PARAGRAPH = Regex("""</?p\b[^>]*>""", RegexOption.IGNORE_CASE)
    private val ALERT = Regex(""">\s*\[!(?:NOTE|TIP|IMPORTANT|WARNING|CAUTION)]""", RegexOption.IGNORE_CASE)
    private val MARKDOWN_HEADING = Regex("^(#{1,6})\\s+(.+?)\\s*#*\\s*$")
    private const val MAX_MARKDOWN_HEADING_LEVEL = 6
    private val LIST_ITEM = Regex("^(?:([-+*]|\\d+[.)]))\\s+(.+)$")
    private val FENCE = Regex("^(```|~~~).*$")
    private val HORIZONTAL_RULE = Regex("^([-*_])(?:\\s*\\1){2,}\\s*$")
    private val INLINE_MARKER = Regex("""[\[<`~*_\\]""")
    private val MARKDOWN_IMAGE = Regex("!\\[([^]]*)]\\([^)]*\\)")
    private val MARKDOWN_LINK = Regex("\\[([^]]+)]\\([^)]*\\)")
    private val AUTOLINK = Regex("<(https?://[^>]+)>")
    private val INLINE_CODE = Regex("`([^`]+)`")
    private val STRIKETHROUGH = Regex("~~(.+?)~~")
    private val EMPHASIS_MARKERS = Regex("(?<!\\w)[*_]{1,3}|[*_]{1,3}(?!\\w)")
    private val ESCAPED_MARKDOWN = Regex("\\\\([\\\\`*_{}\\[\\]()#+.!>-])")
    private val HTML_TAG = Regex("</?([A-Za-z][A-Za-z0-9]*)[^>]*>")
    private val WHITESPACE = Regex("\\s+")
    private val EXCESS_BLANK_LINES = Regex("\\n{3,}")
    private val SUPPORTED_HTML_TAGS =
        setOf(
            "a",
            "article",
            "aside",
            "b",
            "blockquote",
            "br",
            "code",
            "del",
            "div",
            "em",
            "h1",
            "h2",
            "h3",
            "h4",
            "h5",
            "h6",
            "i",
            "li",
            "main",
            "ol",
            "p",
            "pre",
            "section",
            "span",
            "strong",
            "ul",
        )
}
