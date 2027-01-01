package com.kairo.reader.data.books

import android.content.Context
import android.graphics.BitmapFactory
import com.kairo.reader.core.model.BookId
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import kotlin.io.encoding.Base64
import kotlin.time.TimeSource
import org.jsoup.Jsoup

internal const val ARTICLE_ASSETS = "kairo_html_assets"

// Saved files may supply embedded data only. Reader never has to contact a publisher.
internal class ArticleImages(context: Context, bookId: BookId, private val baseUrl: String? = null) {
    private val store = BookAssetStore(context, ARTICLE_ASSETS, bookId)
    private val saved = mutableMapOf<String, String?>()
    private val start by lazy { TimeSource.Monotonic.markNow() }
    private var remaining = MAX_TOTAL_BYTES

    fun save(source: String): String? {
        if (source in saved) return saved[source]
        if (saved.size >= MAX_IMAGES || remaining <= 0) return null
        val path = try {
            val bytes = if (source.startsWith("data:", ignoreCase = true)) {
                embeddedImage(source)
            } else {
                articleImageUrl(baseUrl, source)?.let { download(it) }
            }
            bytes?.let { storeImage(it) }
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        saved[source] = path
        return path
    }

    private fun download(url: String): ByteArray? {
        val timeout = (TOTAL_TIME_MS - start.elapsedNow().inWholeMilliseconds).coerceAtMost(IMAGE_TIME_MS)
        if (timeout <= 0) return null
        val limit = minOf(MAX_IMAGE_BYTES, remaining)
        val response = Jsoup.connect(url)
            .ignoreContentType(true)
            .followRedirects(false)
            .timeout(timeout.toInt())
            .maxBodySize(limit + 1)
            .execute()
            .readFully()
        val bytes = response.bodyAsBytes()
        remaining -= bytes.size
        return bytes.takeIf {
            response.statusCode() == HTTP_OK && response.contentType()?.startsWith("image/") == true && it.size <= limit
        }
    }

    private fun embeddedImage(source: String): ByteArray? {
        if (source.length > MAX_ENCODED_CHARS || !DATA_IMAGE.containsMatchIn(source)) return null
        val bytes = Base64.Default.withPadding(Base64.PaddingOption.PRESENT_OPTIONAL)
            .decode(source.substringAfter(',').filterNot { it.isWhitespace() })
        if (bytes.size > MAX_IMAGE_BYTES || bytes.size > remaining) return null
        remaining -= bytes.size
        return bytes
    }

    private fun storeImage(bytes: ByteArray): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth < MIN_PIXELS ||
            bounds.outHeight < MIN_PIXELS ||
            bounds.outWidth.toLong() * bounds.outHeight > MAX_PIXELS
        ) {
            return null
        }
        val type = bounds.outMimeType?.removePrefix("image/") ?: return null
        if (type !in setOf("jpg", "jpeg", "png", "webp", "gif")) return null
        return store.writeImage("figure.$type", bytes)
    }

    private companion object {
        const val MAX_IMAGES = 20
        const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
        const val MAX_ENCODED_CHARS = MAX_IMAGE_BYTES * 3 / 2
        const val MAX_TOTAL_BYTES = 12 * 1024 * 1024
        const val TOTAL_TIME_MS = 8_000L
        const val IMAGE_TIME_MS = 4_000L
        const val HTTP_OK = 200
        const val MIN_PIXELS = 16
        const val MAX_PIXELS = 16_000_000L
        val DATA_IMAGE = Regex("^data:image/(?:png|jpeg|jpg|webp|gif);base64,", RegexOption.IGNORE_CASE)
    }
}

internal fun articleImageUrl(baseUrl: String?, source: String): String? {
    if (baseUrl == null || source.length > MAX_URL_CHARS || source.isBlank() || source.startsWith('#')) return null
    return try {
        val base = URI(baseUrl)
        val uri = base.resolve(URI(source))
        val host = uri.host?.lowercase() ?: return null
        val wikiImage = base.host?.endsWith(".wikipedia.org", ignoreCase = true) == true &&
            host in setOf("upload.wikimedia.org", "thumb.wikimedia.org") &&
            uri.path.startsWith("/wikipedia/")
        val sameHost = host.equals(base.host, ignoreCase = true)
        val defaultPort = uri.port == -1 || uri.port == HTTPS_PORT
        if ((!sameHost && !wikiImage) || uri.scheme != "https" || uri.rawUserInfo != null || !defaultPort) return null
        uri.toASCIIString().substringBefore('#')
    } catch (_: URISyntaxException) {
        null
    }
}

private const val MAX_URL_CHARS = 4096
private const val HTTPS_PORT = 443
