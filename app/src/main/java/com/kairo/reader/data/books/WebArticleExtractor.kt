package com.kairo.reader.data.books

import com.kairo.reader.core.dispatchers.DispatcherProvider
import com.kairo.reader.core.model.Book
import com.kairo.reader.core.model.BookId
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.withContext
import org.jsoup.Connection
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

class WebArticleExtractor(private val dispatcherProvider: DispatcherProvider) {
    suspend fun extract(
        normalizedUrl: String,
        bookId: BookId,
        saveImage: (String) -> String? = { null },
    ): Book =
        withContext(dispatcherProvider.io) {
            val document = fetchDocument(normalizedUrl)
            parseDocumentOrNull(document, normalizedUrl, bookId, saveImage)?.let { return@withContext it }

            document
                .fallbackArticleUrls(normalizedUrl)
                .forEach { fallbackUrl ->
                    val fallbackDocument =
                        fetchDocumentOrNull(
                            normalizedUrl = fallbackUrl,
                            profiles = FALLBACK_REQUEST_PROFILES,
                        ) ?: return@forEach
                    parseDocumentOrNull(fallbackDocument, fallbackUrl, bookId, saveImage)?.let {
                        return@withContext it
                    }
                }

            throw IllegalArgumentException("Could not extract readable article text from this link.")
        }

    internal fun parseHtml(
        html: String,
        normalizedUrl: String,
        bookId: BookId,
    ): Book =
        parseDocumentOrNull(Jsoup.parse(html, normalizedUrl), normalizedUrl, bookId)
            ?: throw IllegalArgumentException("Could not extract readable article text from this link.")

    private fun fetchDocument(
        normalizedUrl: String,
        profiles: List<RequestProfile> = REQUEST_PROFILES,
    ): Document {
        var lastError: IOException? = null
        profiles.forEach { profile ->
            try {
                val response = Jsoup
                    .connect(normalizedUrl)
                    .userAgent(profile.userAgent)
                    .timeout(profile.timeoutMs)
                    .maxBodySize(MAX_BODY_SIZE_BYTES)
                    .followRedirects(true)
                    .applyHeaders(profile.headers)
                    .execute()
                    .readFully()
                if (response.isTruncated) throw IOException("Article exceeds the import size limit.")
                return response.parse()
            } catch (error: IOException) {
                lastError = error
            }
        }
        lastError?.let { throw it }
        error("Could not fetch article.")
    }

    private fun fetchDocumentOrNull(
        normalizedUrl: String,
        profiles: List<RequestProfile>,
    ): Document? =
        try {
            fetchDocument(normalizedUrl, profiles)
        } catch (_: IOException) {
            null
        }

    private fun Connection.applyHeaders(headers: Map<String, String>): Connection {
        headers.forEach { (name, value) -> header(name, value) }
        return this
    }

    private fun parseDocumentOrNull(
        document: Document,
        normalizedUrl: String,
        bookId: BookId,
        saveImage: (String) -> String? = { null },
    ): Book? {
        val host = WebArticleUrl.displayHost(normalizedUrl)
        val title = document.articleTitle(host)
        val author = document.articleAuthor() ?: host
        val languageTag = document.selectFirst("html")?.attr("lang")?.takeIf { it.isNotBlank() }
        document.body().prepareArticleMarkup()
        document.select(REMOVABLE_SELECTOR).remove()

        document.select("aside, [role=complementary]").filter { aside ->
            aside.parents().none { it.tagName() != "body" && it.`is`(CANDIDATE_SELECTOR) } ||
                aside.isRelatedContent() ||
                aside.classNames().any { PROMOTION_CLASS.containsMatchIn(it) }
        }.forEach { it.remove() }

        val blocks = document.readableBlocks().stripLeadingDuplicateTitle(title)
        if (blocks.articleLength() < MIN_ARTICLE_CHARS) return null
        return blocks.articleBook(bookId, title, listOf(author), languageTag, saveImage)
    }

    private fun Document.fallbackArticleUrls(normalizedUrl: String): List<String> {
        val candidates =
            listOfNotNull(
                selectFirst("link[rel=canonical]")?.hrefCandidate(),
                selectFirst("link[rel=amphtml]")?.hrefCandidate(),
                metaContent("meta[property=og:url]", "meta[name=twitter:url]"),
            )
        return candidates
            .asSequence()
            .mapNotNull { candidate -> candidate.resolveUrl(normalizedUrl) }
            .filterNot { candidate -> candidate == normalizedUrl }
            .distinct()
            .take(MAX_FALLBACK_URLS)
            .toList()
    }

    private fun Element.hrefCandidate(): String? =
        attr("abs:href").ifBlank { attr("href") }.takeIf { it.isNotBlank() }

    private fun String.resolveUrl(baseUrl: String): String? =
        runCatching {
            val resolved =
                if (contains("://")) {
                    this
                } else {
                    URI(baseUrl).resolve(this).toString()
                }
            WebArticleUrl.normalize(resolved)
        }.getOrNull()

    private fun Document.articleTitle(host: String): String {
        val title =
            metaContent(
                "meta[property=og:title]",
                "meta[name=twitter:title]",
            )
                ?: selectFirst("h1")?.text()
                ?: title()
        return title
            .normalizeText()
            .removeSiteSuffix(host)
            .ifBlank { host }
    }

    private fun Document.articleAuthor(): String? =
        metaContent(
            "meta[name=author]",
            "meta[property=article:author]",
            "meta[name=byl]",
        )
            ?.normalizeText()
            ?.takeIf { it.isNotBlank() }

    private fun Document.metaContent(vararg selectors: String): String? =
        selectors
            .asSequence()
            .mapNotNull { selector ->
                selectFirst(selector)
                    ?.attr("content")
                    ?.takeIf { it.isNotBlank() }
            }
            .firstOrNull()

    private fun List<ArticleBlock>.articleLength(): Int = sumOf { it.text.length } + lastIndex.coerceAtLeast(0) * "\n\n".length

    private fun Document.readableBlocks(): List<ArticleBlock> {
        val candidates =
            select(CANDIDATE_SELECTOR)
                .asSequence()
                .distinct()
                .filterNot { it.tagName().equals("body", ignoreCase = true) }
                .filterNot { it.isRelatedContent() || it.closest("aside, [role=complementary]") != null }
                .take(MAX_CANDIDATES)
                .toList()
                .ifEmpty { listOfNotNull(body()) }
        val mainCandidates = candidates.filter { it.`is`(MAIN_CANDIDATE_SELECTOR) }
        val main = mainCandidates.maxByOrNull { it.readabilityScore() }
        val articleCandidates = candidates.filter { candidate ->
            candidate.tagName().equals("article", ignoreCase = true) &&
                (main == null || candidate.parents().contains(main))
        }
        val best = selectFirst("body > .mw-parser-output")
            ?: articleCandidates.maxByOrNull { it.readabilityScore() }
            ?: main
            ?: candidates.maxByOrNull { it.readabilityScore() }
            ?: body()
        val extracted = best.articleBlocks()
        if (extracted.articleLength() >= MIN_ARTICLE_CHARS) return extracted

        return body()
            .articleBlocks()
            .takeIf { blocks -> blocks.articleLength() >= MIN_ARTICLE_CHARS }
            ?: body().articleBlocks(includeLooseText = true)
    }

    private fun Element.isRelatedContent(): Boolean =
        (sequenceOf(this) + parents().asSequence()).any { element ->
            element.classNames().any { name -> RELATED_CONTENT_CLASS.containsMatchIn(name) }
        }

    private fun Element.readabilityScore(): Int {
        val paragraphs = select("p")
        val paragraphLength = paragraphs.sumOf { it.text().normalizeText().length }
        val paragraphCount = paragraphs.size
        val linkLength = select("a").sumOf { it.text().normalizeText().length }
        val headingBonus = select("h1, h2").size * HEADING_SCORE
        return paragraphLength + paragraphCount * PARAGRAPH_SCORE + headingBonus - linkLength
    }

    private fun List<ArticleBlock>.stripLeadingDuplicateTitle(title: String): List<ArticleBlock> =
        indexOfFirst { it.text.isNotBlank() }.let { first ->
            if (first >= 0 && this[first].text.equals(title.normalizeText(), ignoreCase = true)) {
                filterIndexed { index, _ -> index != first }
            } else {
                this
            }
        }

    private fun String.normalizeText(): String =
        replace(NBSP, ' ')
            .replace(REDUNDANT_WHITESPACE, " ")
            .trim()

    private fun String.removeSiteSuffix(host: String): String {
        val site = host.removePrefix("www.")
        return TITLE_SEPARATORS.fold(this) { current, separator ->
            current
                .removeSuffix("$separator $site")
                .removeSuffix("$separator ${site.substringBefore('.')}")
                .trim()
        }
    }

    private companion object {
        private const val KAIRO_USER_AGENT =
            "KairoReader/1.0 (+https://kairo.reader; article text extraction)"
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Kairo) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/125.0 Mobile Safari/537.36"
        private const val BROWSER_REQUEST_TIMEOUT_MS = 10_000
        private const val KAIRO_REQUEST_TIMEOUT_MS = 6_000
        private const val FALLBACK_REQUEST_TIMEOUT_MS = 7_000
        private const val MAX_BODY_SIZE_BYTES = 2 * 1024 * 1024
        private const val MIN_ARTICLE_CHARS = 120
        private const val MAX_FALLBACK_URLS = 2
        private const val MAX_CANDIDATES = 14
        private const val PARAGRAPH_SCORE = 80
        private const val HEADING_SCORE = 120
        private const val NBSP = '\u00A0'
        private val PROMOTION_CLASS = Regex("(?:^|[-_])(ad|ads|advert|promo|newsletter|subscribe)(?:$|[-_])", RegexOption.IGNORE_CASE)
        private val TITLE_SEPARATORS = listOf("|", "-", "–", "—")
        private const val REMOVABLE_SELECTOR =
            "canvas, nav, " +
                "header, footer, dialog, [role=banner], [role=navigation]"
        private const val CANDIDATE_SELECTOR =
            "article, main, [role=main], [class*=article], [class*=post], " +
                "[class*=entry-content], [class*=story], [class*=content], body"
        private const val MAIN_CANDIDATE_SELECTOR = "main, [role=main]"
        private val RELATED_CONTENT_CLASS = Regex("(?:^|[-_])(related|recommended|recommendations)(?:$|[-_])", RegexOption.IGNORE_CASE)
        private val REQUEST_PROFILES =
            listOf(
                RequestProfile(
                    userAgent = BROWSER_USER_AGENT,
                    timeoutMs = BROWSER_REQUEST_TIMEOUT_MS,
                    headers =
                    mapOf(
                        "Accept" to
                            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                        "Accept-Language" to "en-GB,en;q=0.9",
                        "Cache-Control" to "no-cache",
                        "Upgrade-Insecure-Requests" to "1",
                    ),
                ),
                RequestProfile(
                    userAgent = KAIRO_USER_AGENT,
                    timeoutMs = KAIRO_REQUEST_TIMEOUT_MS,
                    headers = emptyMap(),
                ),
            )
        private val FALLBACK_REQUEST_PROFILES =
            listOf(
                RequestProfile(
                    userAgent = BROWSER_USER_AGENT,
                    timeoutMs = FALLBACK_REQUEST_TIMEOUT_MS,
                    headers =
                    mapOf(
                        "Accept" to
                            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                        "Accept-Language" to "en-GB,en;q=0.9",
                        "Cache-Control" to "no-cache",
                        "Upgrade-Insecure-Requests" to "1",
                    ),
                ),
            )
    }
}

private data class RequestProfile(val userAgent: String, val timeoutMs: Int, val headers: Map<String, String>,)
