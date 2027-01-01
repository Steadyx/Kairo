package com.kairo.reader.data.books.mobi

import com.kairo.reader.core.model.Chapter
import com.kairo.reader.core.model.MAX_READER_CHAPTER_LOCAL_IMAGE_CANDIDATES
import com.kairo.reader.core.tokenization.isBookAside
import com.kairo.reader.core.tokenization.mayContainAside
import org.jsoup.parser.Parser

internal class MobiContentProcessor(private val checkActive: () -> Unit = {}) {
    private companion object {
        val HEAD = Regex("(?is)<head\\b[^>]*>.*?</head>")
        val SCRIPT = Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE)
        val STYLE = Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE)
        val OPEN_BLOCK = Regex("<(p|div|br|h[1-6]|li|tr|aside|section)[^>]*>", RegexOption.IGNORE_CASE)
        val CLOSE_BLOCK = Regex("</(p|div|h[1-6]|li|tr|aside|section)>", RegexOption.IGNORE_CASE)
        val ANY_TAG = Regex("<[^>]+>")
        val HORIZONTAL_WHITESPACE = Regex("[ \\t]{2,}|\\t")
        val MULTIPLE_NEWLINES = Regex("\\n\\s*\\n+")
        val IMAGE_SOURCE = Regex("""<img[^>]+?src\s*=\s*['"]([^'"]+)['"][^>]*>""", RegexOption.IGNORE_CASE)
        val ANCHOR = Regex("""<a\b[^>]*>""", RegexOption.IGNORE_CASE)
        const val INITIAL_COVER_CANDIDATE_CAPACITY = 8
        const val MAX_FALLBACK_CHAPTER_WORDS = 2000
        const val BYTE_MASK = 0xFF
        const val ASCII_TAB = 0x09
        const val ASCII_LINE_FEED = 0x0A
        const val ASCII_CARRIAGE_RETURN = 0x0D
        val ASCII_PRINTABLE = 0x20..0x7E
        val LATIN_1_PRINTABLE = 0xA0..0xFF
        const val MAX_HEADING_TITLE_LENGTH = 100
        const val MIN_TITLE_MATCH_LENGTH = 4
    }

    fun extractHtml(
        data: ByteArray,
        recordOffsets: List<Int>,
        compression: Int,
        textRecordCount: Int,
        header: MobiHeader,
        firstImageIndexHint: Int,
    ): String {
        val textBytes = MobiTextBuffer(MobiLimits.MAX_TEXT_BYTES)
        val textRecordStart = 1
        val recordLimit =
            if (firstImageIndexHint > 0 && firstImageIndexHint <= recordOffsets.lastIndex) {
                firstImageIndexHint
            } else {
                recordOffsets.size
            }
        val textRecordEnd = minOf(textRecordStart + textRecordCount, recordLimit)

        for (index in textRecordStart until textRecordEnd) {
            checkActive()
            val start = recordOffsets[index]
            val end = if (index + 1 < recordOffsets.size) recordOffsets[index + 1] else data.size
            if (end !in 0..data.size || start !in 0 until end) continue
            if (MobiBinary.isImageRecord(data, recordOffsets, index)) continue
            if (end - start > MobiLimits.MAX_TEXT_RECORD_BYTES) throw MobiTextLimitException()
            val recordData = data.copyOfRange(start, end)

            val decodedBytes =
                when (compression) {
                    1 -> recordData
                    2 -> MobiBinary.decompressPalmDoc(
                        recordData,
                        minOf(MobiLimits.MAX_TEXT_RECORD_BYTES, MobiLimits.MAX_TEXT_BYTES - textBytes.size()),
                        checkActive,
                    )
                    // Some producers mark unsupported compression but still ship readable text chunks.
                    else -> recordData
                }
            textBytes.append(decodedBytes)
        }

        checkActive()
        // Decode once: UTF-8 characters can straddle Palm database records.
        val combined = textBytes.toByteArray()
        val textBuilder = StringBuilder()
        if (!MobiBinary.looksMostlyBinary(combined, header.textCharset)) {
            textBuilder.append(MobiBinary.decodeText(combined, header.textCharset))
        }
        if (textBuilder.isBlank()) {
            appendHtmlFromAllRecords(data, recordOffsets, header, textBuilder)
        }

        val cleaned = cleanMobiHtml(textBuilder.toString())
        val hasEscapedTags =
            !looksLikeHtml(cleaned) &&
                cleaned.contains("&lt;", ignoreCase = true) &&
                cleaned.contains("&gt;", ignoreCase = true)
        val htmlCandidate = if (hasEscapedTags) MobiHtmlUtils.decodeHtmlEntities(cleaned) else cleaned
        return if (looksLikeHtml(htmlCandidate)) {
            htmlCandidate
        } else {
            wrapPlainTextAsHtml(breakLongRuns(htmlCandidate))
        }
    }

    fun splitHtmlIntoChapters(
        html: String,
        fallbackTitle: String,
    ): List<Chapter> {
        val slices = splitHtmlIntoChapterSlices(html, fallbackTitle)
        if (slices.isEmpty()) return emptyList()

        val chapters =
            slices.mapIndexed { index, slice ->
                Chapter(
                    index = index,
                    title = sanitizeChapterTitle(slice.title ?: fallbackTitle),
                    htmlContent = slice.htmlContent,
                    plainText = slice.plainText,
                    imagePaths = extractImagePathsFromHtml(slice.htmlContent),
                )
            }

        return rewriteInternalLinks(chapters, slices)
    }

    fun extractPlainText(html: String): String {
        val normalized = normalizePageBreakElements(html)
        return normalized
            .replace(HEAD, "")
            .replace(SCRIPT, "")
            .replace(STYLE, "")
            .replace(OPEN_BLOCK, "\n")
            .replace(CLOSE_BLOCK, "\n")
            .replace(ANY_TAG, "")
            .let(MobiHtmlUtils::decodeHtmlEntities)
            .replace(HORIZONTAL_WHITESPACE, " ")
            .replace(MULTIPLE_NEWLINES, "\n\n")
            .let(::trimPlainTextPreservingPageBreak)
    }

    fun extractImagePathsFromHtml(html: String): List<String> {
        val unique = LinkedHashSet<String>(INITIAL_COVER_CANDIDATE_CAPACITY)
        IMAGE_SOURCE.findAll(html).forEach { match ->
            if (unique.size >= MAX_READER_CHAPTER_LOCAL_IMAGE_CANDIDATES) return@forEach
            val src = match.groupValues[1].trim()
            if (src.isBlank()) return@forEach
            if (src.startsWith("data:", true)) return@forEach
            if (src.startsWith("http://", true) || src.startsWith("https://", true)) return@forEach
            unique.add(src)
        }
        return unique.toList()
    }

    fun requireDisplayableImages(html: String) {
        val cleaned = html
            .replace(SCRIPT, "")
            .replace(STYLE, "")
        val tags = listOf(
            Regex("<img\\b[^>]+?src\\s*=\\s*['\\\"]([^'\\\"]+)['\\\"][^>]*>", RegexOption.IGNORE_CASE),
            Regex("<image\\b[^>]*?\\b(?:xlink:href|href)\\s*=\\s*['\\\"]([^'\\\"]+)['\\\"][^>]*>", RegexOption.IGNORE_CASE),
        )
        var count = 0
        for (regex in tags) {
            for (match in regex.findAll(cleaned)) {
                val src = match.groupValues[1].trim()
                if (src.startsWith("data:", true) || src.startsWith("http:", true) || src.startsWith("https:", true)) {
                    continue
                }
                count++
                require(count <= MAX_READER_CHAPTER_LOCAL_IMAGE_CANDIDATES) {
                    "This MOBI chapter contains too many images to display."
                }
            }
        }
    }

    fun extractCoverImageRecindices(html: String): Set<Int> {
        if (html.isBlank()) return emptySet()
        val limited = html.take(MobiLimits.COVER_HTML_SCAN_CHARS)
        val coverIds = LinkedHashSet<String>()

        val metaRegex =
            Regex(
                """<meta[^>]+name\s*=\s*['"]cover['"][^>]+content\s*=\s*['"]([^'"]+)['"][^>]*>""",
                RegexOption.IGNORE_CASE,
            )
        metaRegex.findAll(limited).forEach { match ->
            val id = match.groupValues[1].trim()
            if (id.isNotEmpty()) coverIds.add(id)
        }

        val candidates = LinkedHashSet<Int>()
        var firstRecindex: Int? = null
        val imgRegex = Regex("""<img\b[^>]*>""", RegexOption.IGNORE_CASE)
        for (match in imgRegex.findAll(limited)) {
            val tag = match.value
            val recindex = extractRecindexFromImgTag(tag)
            if (recindex != null && firstRecindex == null) {
                firstRecindex = recindex
            }
            if (recindex == null) continue
            val id = MobiHtmlUtils.extractAttribute(tag, "id") ?: MobiHtmlUtils.extractAttribute(tag, "name")
            val alt = MobiHtmlUtils.extractAttribute(tag, "alt").orEmpty()
            val title = MobiHtmlUtils.extractAttribute(tag, "title").orEmpty()
            val classAttr = MobiHtmlUtils.extractAttribute(tag, "class").orEmpty()
            val looksCover =
                (id != null && coverIds.contains(id)) ||
                    id?.contains("cover", ignoreCase = true) == true ||
                    alt.contains("cover", ignoreCase = true) ||
                    title.contains("cover", ignoreCase = true) ||
                    classAttr.contains("cover", ignoreCase = true)
            if (looksCover) {
                candidates.add(recindex)
                if (candidates.size >= MobiLimits.COVER_FALLBACK_IMAGE_SCAN) break
            }
        }
        if (candidates.isEmpty()) {
            val firstImg = imgRegex.find(limited)?.value
            if (firstImg != null) {
                val recindex = extractRecindexFromImgTag(firstImg)
                if (recindex != null) {
                    candidates.add(recindex)
                } else {
                    val src = MobiHtmlUtils.extractAttribute(firstImg, "src")
                    if (!src.isNullOrBlank() &&
                        !src.startsWith("data:", ignoreCase = true) &&
                        !src.startsWith("http://", ignoreCase = true) &&
                        !src.startsWith("https://", ignoreCase = true)
                    ) {
                        candidates.add(0)
                    }
                }
            }
            firstRecindex?.let { candidates.add(it) }
        }
        return candidates
    }

    fun extractReferencedImageIndices(
        html: String,
        extra: Set<Int> = emptySet(),
    ): Set<Int> {
        if (html.isBlank()) return extra
        if (!html.contains("recindex", true) && !html.contains("kindle:embed", true)) return extra

        val indices = LinkedHashSet<Int>(extra)
        Regex("""recindex\s*=\s*['"]?(\d+)['"]?""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .forEach { match ->
                match.groupValues[1].toIntOrNull()?.let(indices::add)
            }
        Regex("""kindle:embed:(\d+)""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .forEach { match ->
                match.groupValues[1].toIntOrNull()?.let(indices::add)
            }
        return indices
    }

    fun splitFallbackText(text: String): List<Chapter> {
        val chapterPattern = Regex("(?im)^[ \\t]*(chapter|part|section|book)[ \\t]+\\d+[ \\t]*$")
        val matches = chapterPattern.findAll(text).toList()
        val chapters =
            if (matches.size >= 2) {
                val starts = matches.map { it.range.first }
                val prefix = text.substring(0, starts.first()).trim()
                val boundaries = starts + text.length
                val parts =
                    boundaries
                        .zipWithNext()
                        .mapIndexed { index, (start, end) ->
                            val content = text.substring(start, end).trim()
                            val title = matches[index].value.trim()
                            Chapter(
                                index = index,
                                title = title,
                                htmlContent = fallbackHtml(content),
                                plainText = content,
                            )
                        }.filter { it.plainText.hasReaderContent() }
                val introductory =
                    if (prefix.hasReaderContent()) {
                        listOf(
                            Chapter(index = 0, title = "Content", htmlContent = fallbackHtml(prefix), plainText = prefix),
                        )
                    } else {
                        emptyList()
                    }
                (introductory + parts).mapIndexed { index, chapter -> chapter.copy(index = index) }
            } else {
                val paragraphs = text.split(Regex("\n\\s*\n")).filter(String::isNotBlank)
                val chunks = mutableListOf<List<String>>()
                val current = mutableListOf<String>()
                var words = 0

                for (paragraph in paragraphs) {
                    val paragraphWords = paragraph.split(Regex("\\s+")).size
                    if (words + paragraphWords > MAX_FALLBACK_CHAPTER_WORDS && current.isNotEmpty()) {
                        chunks.add(current.toList())
                        current.clear()
                        words = 0
                    }
                    current.add(paragraph)
                    words += paragraphWords
                }
                if (current.isNotEmpty()) chunks.add(current.toList())

                chunks.mapIndexed { index, chunk ->
                    val content = chunk.joinToString("\n\n")
                    Chapter(
                        index = index,
                        title = "Chapter ${index + 1}",
                        htmlContent = fallbackHtml(content),
                        plainText = content,
                    )
                }
            }

        return chapters.ifEmpty {
            listOf(
                Chapter(
                    index = 0,
                    title = "Content",
                    htmlContent = fallbackHtml(text),
                    plainText = text,
                ),
            )
        }
    }

    fun extractFallbackText(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val builder = StringBuilder(minOf(data.size, MobiLimits.MAX_FALLBACK_TEXT_CHARS))
        var lastWasSpace = false
        for (byte in data) {
            if (builder.length >= MobiLimits.MAX_FALLBACK_TEXT_CHARS) break
            val value = byte.toInt() and BYTE_MASK
            val ch =
                when (value) {
                    ASCII_TAB, ASCII_LINE_FEED, ASCII_CARRIAGE_RETURN -> ' '
                    in ASCII_PRINTABLE -> value.toChar()
                    in LATIN_1_PRINTABLE -> value.toChar()
                    else -> null
                }
            if (ch == null) {
                if (!lastWasSpace) {
                    builder.append(' ')
                    lastWasSpace = true
                }
            } else {
                builder.append(ch)
                lastWasSpace = ch.isWhitespace()
            }
        }
        return builder.toString()
            .replace(ANY_TAG, "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun appendHtmlFromAllRecords(
        data: ByteArray,
        recordOffsets: List<Int>,
        header: MobiHeader,
        textBuilder: StringBuilder,
    ) {
        for (index in recordOffsets.indices) {
            checkActive()
            val start = recordOffsets[index]
            val end = if (index + 1 < recordOffsets.size) recordOffsets[index + 1] else data.size
            if (start < 0 || end > data.size || end <= start) continue
            if (MobiBinary.isImageRecord(data, recordOffsets, index)) continue
            if (end - start > MobiLimits.MAX_TEXT_RECORD_BYTES) throw MobiTextLimitException()
            val bytes = data.copyOfRange(start, end)
            val text = MobiBinary.decodeText(bytes, header.textCharset)
            if (looksLikeHtml(text)) {
                if (text.length > MobiLimits.MAX_TEXT_BYTES - textBuilder.length) throw MobiTextLimitException()
                textBuilder.append(text)
            }
        }
    }

    private fun splitHtmlIntoChapterSlices(
        html: String,
        fallbackTitle: String,
    ): List<MobiChapterSlice> {
        val matches = chapterHeadings(html)
        if (matches.size >= 2) {
            val slices = mutableListOf<MobiChapterSlice>()
            val prefixEnd = matches.first().range.first
            val prefix = html.substring(0, prefixEnd).replace(HEAD, "")
            val prefixText = extractPlainText(prefix)
            if (prefixText.hasReaderContent() || prefix.contains("<img", ignoreCase = true)) {
                slices.add(MobiChapterSlice(0, prefixEnd, fallbackTitle, prefix, prefixText))
            }
            val indices = matches.map { it.range.first } + html.length
            indices.zipWithNext().forEachIndexed { index, (start, end) ->
                val segment = html.substring(start, end).trim()
                val title =
                    extractPlainText(matches.getOrNull(index)?.value.orEmpty())
                        .lineSequence()
                        .firstOrNull()
                        ?.take(MAX_HEADING_TITLE_LENGTH)
                        ?.takeIf(String::isNotBlank)
                val cleaned =
                    stripLeadingDuplicateTitleBlock(
                        html = stripNoiseTitleBlocks(segment),
                        title = title,
                    )
                val plain = extractPlainText(cleaned)
                if (!plain.hasReaderContent() && !cleaned.contains("<img", ignoreCase = true)) return@forEachIndexed
                slices.add(
                    MobiChapterSlice(
                        start = start,
                        end = end,
                        title = title,
                        htmlContent = cleaned,
                        plainText = plain,
                    ),
                )
            }
            if (slices.isNotEmpty()) return slices
        }
        val byFilepos = splitByTocFilepos(html, fallbackTitle)
        if (byFilepos.isNotEmpty()) return byFilepos

        val cleaned = stripNoiseTitleBlocks(html)
        val plain = extractPlainText(cleaned)
        if (!plain.hasReaderContent()) return emptyList()
        return listOf(
            MobiChapterSlice(
                start = 0,
                end = html.length,
                title = fallbackTitle,
                htmlContent = cleaned,
                plainText = plain,
            ),
        )
    }

    private fun splitByTocFilepos(
        html: String,
        fallbackTitle: String,
    ): List<MobiChapterSlice> {
        if (html.isBlank()) return emptyList()
        val tocRegion = html.take(MobiLimits.MAX_TOC_TEXT_CHARS)
        val entries = extractTocEntries(tocRegion, html.length)
        if (entries.size < 2) return emptyList()

        val filtered = mutableListOf<TocEntry>()
        var lastPos = -1
        for (entry in entries) {
            if (entry.filepos - lastPos < MobiLimits.MIN_FILEPOS_GAP_CHARS) continue
            filtered.add(entry)
            lastPos = entry.filepos
            if (filtered.size >= MobiLimits.MAX_FILEPOS_CHAPTERS) break
        }
        if (filtered.size < 2) return emptyList()

        val slices = mutableListOf<MobiChapterSlice>()
        val starts = filtered.map { it.filepos }
        val tocEnd = starts.first()
        if (tocEnd > 0) {
            val tocHtml = html.substring(0, tocEnd).trim()
            val tocPlain = extractPlainText(tocHtml)
            if (tocPlain.hasReaderContent()) {
                val cleaned = stripNoiseTitleBlocks(tocHtml)
                slices.add(
                    MobiChapterSlice(
                        start = 0,
                        end = tocEnd,
                        title = if (tocRegion.contains("contents", true)) "Table of Contents" else fallbackTitle,
                        htmlContent = cleaned,
                        plainText = if (cleaned == tocHtml) tocPlain else extractPlainText(cleaned),
                    ),
                )
            }
        }

        filtered.forEachIndexed { index, entry ->
            val start = starts[index]
            val end = starts.getOrNull(index + 1) ?: html.length
            if (start >= end || start < 0 || end > html.length) return@forEachIndexed
            val segment = html.substring(start, end).trim()
            val cleaned =
                stripLeadingDuplicateTitleBlock(
                    html = stripNoiseTitleBlocks(segment),
                    title = entry.title,
                )
            val plain = extractPlainText(cleaned)
            if (!plain.hasReaderContent()) return@forEachIndexed
            slices.add(
                MobiChapterSlice(
                    start = start,
                    end = end,
                    title = entry.title,
                    htmlContent = cleaned,
                    plainText = plain,
                ),
            )
        }
        return slices
    }

    private fun extractTocEntries(
        html: String,
        maxLength: Int,
    ): List<TocEntry> {
        val anchorRegex =
            Regex(
                """<a\b[^>]*\bfilepos\s*=\s*['"]?(\d+)['"]?[^>]*>([\s\S]*?)</a>""",
                RegexOption.IGNORE_CASE,
            )
        val entries = mutableListOf<TocEntry>()
        val seen = HashSet<Int>()
        anchorRegex.findAll(html).mapNotNull { match ->
            val filepos =
                match.groupValues[1]
                    .toIntOrNull()
                    ?.takeIf { it in 1 until maxLength && seen.add(it) }
                    ?: return@mapNotNull null
            val text = extractLinkText(match.groupValues[2])
            if (text.isNotBlank() && !isPageNumberText(text)) TocEntry(filepos = filepos, title = text) else null
        }.forEach(entries::add)
        return entries.sortedBy { it.filepos }
    }

    private fun rewriteInternalLinks(
        chapters: List<Chapter>,
        slices: List<MobiChapterSlice>,
    ): List<Chapter> {
        if (chapters.none { ANCHOR.containsMatchIn(it.htmlContent) }) return chapters
        val titleIndex = mutableMapOf<String, Int>()
        val idIndex = mutableMapOf<String, Int>()
        chapters.forEach { chapter ->
            chapter.title?.takeIf(String::isNotBlank)?.let { title ->
                titleIndex.putIfAbsent(normalizeTitle(title), chapter.index)
            }
            extractAnchorIds(chapter.htmlContent).forEach { id ->
                idIndex.putIfAbsent(id, chapter.index)
            }
        }

        return chapters.map { chapter ->
            val rewritten =
                ANCHOR.replace(chapter.htmlContent) { match ->
                    val tag = match.value
                    if (tag.contains("kairo://", true)) return@replace tag
                    val href = MobiHtmlUtils.extractAttribute(tag, "href")
                    val filepos = MobiHtmlUtils.extractAttribute(tag, "filepos")
                    val resolved =
                        resolveTargetFromHref(href, idIndex, slices)
                            ?: resolveTargetFromFilepos(filepos, slices)
                            ?: resolveTargetFromText(tag, titleIndex)
                    if (resolved == null) {
                        tag
                    } else {
                        insertOrReplaceHref(tag, "kairo://chapter/$resolved")
                    }
                }
            chapter.copy(htmlContent = rewritten)
        }
    }

    private fun resolveTargetFromHref(
        href: String?,
        idIndex: Map<String, Int>,
        slices: List<MobiChapterSlice>,
    ): Int? {
        if (href.isNullOrBlank()) return null
        val trimmed = href.trim()
        if (trimmed.startsWith("http://", true) ||
            trimmed.startsWith("https://", true) ||
            trimmed.startsWith("mailto:", true) ||
            trimmed.startsWith("data:", true) ||
            trimmed.startsWith("kairo://", true)
        ) {
            return null
        }
        extractFilePosFromHref(trimmed)?.let { return resolveTargetFromFilepos(it.toString(), slices) }
        val fragment = trimmed.substringAfter('#', "").trim()
        if (fragment.isBlank()) return null
        val decoded = MobiHtmlUtils.decodeFragment(fragment)
        return idIndex[decoded]
    }

    private fun resolveTargetFromFilepos(
        filepos: String?,
        slices: List<MobiChapterSlice>,
    ): Int? {
        val offset = filepos?.toIntOrNull() ?: return null
        return slices.indexOfFirst { offset >= it.start && offset < it.end }
            .takeIf { it >= 0 }
    }

    private fun resolveTargetFromText(
        openAnchorTag: String,
        titleIndex: Map<String, Int>,
    ): Int? {
        if (titleIndex.isEmpty()) return null
        val normalized = normalizeTitle(extractLinkText(openAnchorTag))
        if (normalized.isBlank()) return null
        return titleIndex[normalized] ?: titleIndex.entries.firstOrNull { (key, _) ->
            (key.length >= MIN_TITLE_MATCH_LENGTH && normalized.contains(key)) ||
                (normalized.length >= MIN_TITLE_MATCH_LENGTH && key.contains(normalized))
        }?.value
    }

    private fun extractRecindexFromImgTag(tag: String): Int? {
        MobiHtmlUtils.extractAttribute(tag, "recindex")?.toIntOrNull()?.let { return it }
        val src = MobiHtmlUtils.extractAttribute(tag, "src") ?: return null
        return Regex("kindle:embed:(\\d+)", RegexOption.IGNORE_CASE)
            .find(src)
            ?.groupValues
            ?.getOrNull(1)
            ?.toIntOrNull()
    }

    private fun insertOrReplaceHref(
        tag: String,
        href: String,
    ): String {
        val hrefRegex =
            Regex(
                """\bhref\s*=\s*(?:['"][^'"]*['"]|[^\s>]+)""",
                RegexOption.IGNORE_CASE,
            )
        return if (hrefRegex.containsMatchIn(tag)) {
            hrefRegex.replace(tag) { "href=\"$href\"" }
        } else {
            val (prefix, suffix) = if (tag.endsWith("/>")) tag.dropLast(2) to "/>" else tag.dropLast(1) to ">"
            "$prefix href=\"$href\"$suffix"
        }
    }

    private fun extractFilePosFromHref(href: String): Int? {
        val patterns =
            listOf(
                Regex("filepos[:=](\\d+)", RegexOption.IGNORE_CASE),
                Regex("kindle:pos:\\S*?off:(\\d+)", RegexOption.IGNORE_CASE),
                Regex("kindle:pos:off:(\\d+)", RegexOption.IGNORE_CASE),
                Regex("#filepos(\\d+)", RegexOption.IGNORE_CASE),
                Regex("#pos(\\d+)", RegexOption.IGNORE_CASE),
            )
        for (pattern in patterns) {
            val value = pattern.find(href)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (value != null) return value
        }
        return null
    }

    private fun extractAnchorIds(html: String): List<String> {
        if (html.isBlank()) return emptyList()
        val ids = LinkedHashSet<String>()
        val regex =
            Regex(
                """\b(?:id|name)\s*=\s*['"]([^'"]+)['"]""",
                RegexOption.IGNORE_CASE,
            )
        regex.findAll(html).forEach { match ->
            val value = match.groupValues[1].trim()
            if (value.isNotBlank()) ids.add(value)
        }
        return ids.toList()
    }

    // Kept as class delegates because parser diagnostics/tests treat these as processor operations.
    private fun cleanMobiHtml(html: String): String = cleanMobiHtmlContent(html)

    private fun stripNoiseTitleBlocks(html: String): String = stripNoiseTitleBlocksContent(html)
}

private const val PAGE_BREAK_MARKER = "\u000C"
private const val MAX_FILE_LABEL_LENGTH = 32
private const val MIN_UNPADDED_FILE_NUMBER_DIGITS = 3
private val fileLabelWithNumberRegex = Regex("(?i)^(part|chapter|section|book)(0*)(\\d{1,6})$")
private val genericFileLabelRegex = Regex("(?i)^[a-z]{2,}\\d{3,}$")
private val pageBreakClassSelfClosingRegex =
    Regex(
        """<[^>]+\bclass\s*=\s*(['"])([^'"]*)\1[^>]*/>""",
        RegexOption.IGNORE_CASE,
    )
private val pageBreakClassClosedRegex =
    Regex(
        """<([a-zA-Z0-9:._-]+)\b[^>]*\bclass\s*=\s*(['"])([^'"]*)\2[^>]*>[\s\S]*?</\s*\1\s*>""",
        RegexOption.IGNORE_CASE,
    )
private val headingBlockElementRegex = Regex("(?is)<h[1-6][^>]*>([\\s\\S]*?)</h[1-6]>")
private val paragraphBlockElementRegex = Regex("(?is)<p[^>]*>([\\s\\S]*?)</p>")
private val divBlockElementRegex = Regex("(?is)<div[^>]*>([\\s\\S]*?)</div>")

private fun chapterHeadings(html: String): List<MatchResult> {
    val headings = Regex("<h[1-3][^>]*>.*?</h[1-3]>", RegexOption.IGNORE_CASE).findAll(html).toList()
    if (headings.size < 2 || !html.mayContainAside()) return headings

    // Preserve source offsets for filepos links while excluding sidebar headings.
    val sideHeadings = Parser.htmlParser().setTrackPosition(true).parseInput(html, "")
        .select("h1, h2, h3")
        .filter { it.parents().any { parent -> parent.isBookAside() } }
        .mapTo(mutableSetOf()) { it.sourceRange().start().pos() }
    return headings.filterNot { it.range.first in sideHeadings }
}

private fun cleanMobiHtmlContent(html: String): String =
    html.replace(Regex("[\\x00-\\x08\\x0B\\x0E-\\x1F]"), "")

private fun looksLikeHtml(text: String): Boolean =
    text.contains("<p", true) ||
        text.contains("<div", true) ||
        text.contains("<html", true) ||
        text.contains("<body", true) ||
        text.contains("<a", true) ||
        text.contains("<h", true) ||
        text.contains("<br", true)

private fun wrapPlainTextAsHtml(text: String): String {
    if (text.isBlank()) return ""
    val paragraphs =
        text.split(Regex("\\n\\s*\\n")).map(String::trim).filter(String::isNotBlank)
    return paragraphs.joinToString(separator = "</p><p>", prefix = "<p>", postfix = "</p>") {
        it.replace("\n", " ")
    }
}

private fun fallbackHtml(text: String): String =
    "<p>${text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "</p><p>")}</p>"

private fun breakLongRuns(
    text: String,
    maxRunLength: Int = 80,
): String {
    if (text.length <= maxRunLength) return text
    val builder = StringBuilder(text.length + (text.length / maxRunLength))
    var run = 0
    text.forEach { ch ->
        if (ch.isWhitespace()) {
            run = 0
            builder.append(ch)
        } else {
            run += 1
            if (run > maxRunLength) {
                builder.append(' ')
                run = 1
            }
            builder.append(ch)
        }
    }
    return builder.toString()
}

private fun sanitizeChapterTitle(title: String?): String? {
    val trimmed = title?.trim()?.takeIf(String::isNotBlank) ?: return null
    return if (isLikelyFileLabel(trimmed)) null else trimmed
}

private fun stripNoiseTitleBlocksContent(html: String): String {
    if (html.isBlank()) return html
    val blockRegex = Regex("(?is)<(h[1-6]|p|div)[^>]*>([\\s\\S]*?)</\\1>")
    var result = html
    repeat(2) {
        val match = blockRegex.find(result) ?: return result
        val leading = result.take(match.range.first)
        if (visibleText(leading).isNotBlank()) return result
        val text = visibleText(match.groupValues[2])
        if (text.length <= MAX_FILE_LABEL_LENGTH && isLikelyFileLabel(text)) {
            result = result.removeRange(match.range.first, match.range.last + 1)
        } else {
            return result
        }
    }
    return result
}

private fun stripLeadingDuplicateTitleBlock(
    html: String,
    title: String?,
): String {
    if (html.isBlank()) return html
    val normalizedTitle = normalizeTitleForComparison(title ?: return html)
    if (normalizedTitle.isBlank()) return html

    return stripMatchingLeadingBlock(html, headingBlockElementRegex, normalizedTitle)
        ?: stripMatchingLeadingBlock(html, paragraphBlockElementRegex, normalizedTitle)
        ?: stripMatchingLeadingBlock(html, divBlockElementRegex, normalizedTitle)
        ?: html
}

private fun stripMatchingLeadingBlock(
    html: String,
    blockRegex: Regex,
    normalizedTitle: String,
): String? {
    val match = blockRegex.find(html) ?: return null
    val leading = html.take(match.range.first)
    if (visibleText(leading).isNotBlank()) return null
    val blockText = visibleText(match.groupValues[1])
    if (normalizeTitleForComparison(blockText) != normalizedTitle) return null
    return html.removeRange(match.range.first, match.range.last + 1)
}

private fun visibleText(htmlFragment: String): String =
    MobiHtmlUtils.decodeHtmlEntities(htmlFragment.replace(Regex("<[^>]+>"), " "))
        .replace(Regex("\\s+"), " ")
        .trim()

private fun trimPlainTextPreservingPageBreak(text: String): String {
    val trimmed = text.trim()
    return if (trimmed.isEmpty() && text.contains(PAGE_BREAK_MARKER)) {
        PAGE_BREAK_MARKER
    } else {
        trimmed
    }
}

private fun String.hasReaderContent(): Boolean =
    isNotBlank() || contains(PAGE_BREAK_MARKER)

private fun normalizeTitleForComparison(text: String): String =
    visibleText(text)
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

private val pageBreakHint = Regex("page-?break", RegexOption.IGNORE_CASE)

private fun normalizePageBreakElements(html: String): String {
    if (!pageBreakHint.containsMatchIn(html)) return html
    val withMbpMarkers =
        html
            .replace(
                Regex(
                    """<\s*mbp:pagebreak\b[^>]*/>""",
                    RegexOption.IGNORE_CASE,
                ),
                PAGE_BREAK_MARKER,
            ).replace(
                Regex(
                    """<\s*mbp:pagebreak\b[^>]*>[\s\S]*?</\s*mbp:pagebreak\s*>""",
                    RegexOption.IGNORE_CASE,
                ),
                PAGE_BREAK_MARKER,
            )

    return pageBreakClassSelfClosingRegex
        .replace(withMbpMarkers) { match ->
            if (hasPageBreakClass(match.groupValues[2])) PAGE_BREAK_MARKER else match.value
        }.let { normalizedSelfClosing ->
            pageBreakClassClosedRegex.replace(normalizedSelfClosing) { match ->
                if (hasPageBreakClass(match.groupValues[REGEX_SUFFIX_GROUP])) PAGE_BREAK_MARKER else match.value
            }
        }
}

private fun hasPageBreakClass(classValue: String): Boolean =
    classValue
        .trim()
        .split(Regex("\\s+"))
        .any { className ->
            className.equals("pagebreak", ignoreCase = true) ||
                className.equals("page-break", ignoreCase = true)
        }

private fun isLikelyFileLabel(text: String): Boolean {
    val normalized = text.trim().lowercase().substringBeforeLast('.', "")
    if (normalized.isBlank()) return false
    val compact = normalized.replace(Regex("[\\s_-]+"), "")
    val numberedMatch = fileLabelWithNumberRegex.matchEntire(compact)
    if (numberedMatch != null) {
        val zeros = numberedMatch.groupValues[2]
        val digits = numberedMatch.groupValues[REGEX_SUFFIX_GROUP]
        if (zeros.isNotEmpty() || digits.length >= MIN_UNPADDED_FILE_NUMBER_DIGITS) return true
    }
    return genericFileLabelRegex.matches(compact)
}

private fun normalizeTitle(text: String): String =
    text.lowercase().replace(Regex("[^a-z0-9]+"), "")

private fun extractLinkText(html: String): String =
    MobiHtmlUtils.decodeHtmlEntities(html.replace(Regex("<[^>]+>"), " "))
        .replace(Regex("\\s+"), " ")
        .trim()

private fun isPageNumberText(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return false
    if (trimmed.all { it.isDigit() }) return true
    return Regex("^[ivxlcdm]+$", RegexOption.IGNORE_CASE).matches(trimmed) && trimmed.length > 1
}

private const val REGEX_SUFFIX_GROUP = 3
