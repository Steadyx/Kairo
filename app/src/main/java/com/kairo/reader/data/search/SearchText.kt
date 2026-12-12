package com.kairo.reader.data.search

import com.kairo.reader.core.model.LibrarySearchResult
import com.kairo.reader.core.model.Token
import com.kairo.reader.core.text.TokenTextPositionResolver

internal fun String.limitSearchQuery(): String {
    val capped = take(LibrarySearchConstraints.MAX_QUERY_LENGTH)
    return if (capped.lastOrNull()?.isHighSurrogate() == true) capped.dropLast(1) else capped
}

fun normalizeLibrarySearchQuery(query: String): String =
    query
        .take(LibrarySearchConstraints.MAX_RAW_QUERY_LENGTH)
        .trimStart()
        .limitSearchQuery()
        .trimEnd()

internal fun String.toSqlLikePattern(): String =
    "%" +
        lowercase()
            .replace("\\", "\\\\")
            .replace("%", "\\%")
            .replace("_", "\\_") +
        "%"

internal fun findSearchMatchOffsets(
    text: String,
    query: String,
    limit: Int,
): List<Int> {
    if (query.isEmpty() || limit <= 0) return emptyList()
    val offsets = mutableListOf<Int>()
    var searchFrom = 0
    while (offsets.size < limit) {
        val match = text.indexOf(query, startIndex = searchFrom, ignoreCase = true)
        if (match < 0) break
        offsets += match
        searchFrom = match + query.length
    }
    return offsets
}

// Equivalent to codePointCount(0, end) - codePointCount(0, start) without scanning
// the prefix twice, even for offsets between surrogate units.
internal fun String.codePointAdvance(start: Int, end: Int): Int {
    val splitPair = start in 1 until end && Character.isSurrogatePair(this[start - 1], this[start])
    return codePointCount(start, end) - if (splitPair) 1 else 0
}

internal fun buildSearchSnippet(
    text: String,
    matchOffset: Int,
    matchLength: Int,
    contextCharacters: Int,
): String {
    val boundedMatchOffset = matchOffset.coerceIn(0, text.length)
    val boundedMatchEnd =
        (boundedMatchOffset.toLong() + matchLength.coerceAtLeast(0))
            .coerceAtMost(text.length.toLong())
            .toInt()
    val boundedContextCharacters = contextCharacters.coerceAtLeast(0)
    // At most two UTF-16 units per code point: looking farther cannot affect the snippet.
    val maxContextUnits = boundedContextCharacters.toLong() * Character.charCount(Character.MAX_CODE_POINT)
    val windowStart = (boundedMatchOffset - maxContextUnits).coerceAtLeast(0).toInt()
    val windowEnd = (boundedMatchEnd + maxContextUnits).coerceAtMost(text.length.toLong()).toInt()
    val start =
        text.offsetByCodePoints(
            boundedMatchOffset,
            -minOf(boundedContextCharacters, text.codePointCount(windowStart, boundedMatchOffset)),
        )
    val end =
        text.offsetByCodePoints(
            boundedMatchEnd,
            minOf(boundedContextCharacters, text.codePointCount(boundedMatchEnd, windowEnd)),
        )
    val body = text.substring(start, end).replace(SNIPPET_WHITESPACE, " ").trim()
    return buildString {
        if (start > 0) append(ELLIPSIS)
        append(body)
        if (end < text.length) append(ELLIPSIS)
    }
}

internal fun resolveSearchTokenRange(
    plainText: String,
    tokens: List<Token>,
    matchOffset: Int,
    matchLength: Int,
): IntRange {
    val start =
        TokenTextPositionResolver.resolveTokenIndex(
            plainText = plainText,
            tokens = tokens,
            characterOffset = matchOffset,
        )
    val end =
        TokenTextPositionResolver.resolveTokenIndex(
            plainText = plainText,
            tokens = tokens,
            characterOffset = (matchOffset + matchLength - 1).coerceAtLeast(matchOffset),
        )
    return minOf(start, end)..maxOf(start, end)
}

internal fun resolveSearchResultTokenRange(
    result: LibrarySearchResult,
    plainText: String,
    tokens: List<Token>,
): IntRange =
    result.matchStartCodePointOffset
        ?.takeIf { result.matchLengthCodePoints > 0 }
        ?.let { startCodePointOffset ->
            val startUtf16Offset =
                codePointOffsetToUtf16Offset(plainText, startCodePointOffset)
            val endCodePointOffset =
                (startCodePointOffset.toLong() + result.matchLengthCodePoints.toLong())
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
            val endUtf16Offset =
                codePointOffsetToUtf16Offset(plainText, endCodePointOffset)
            resolveSearchTokenRange(
                plainText = plainText,
                tokens = tokens,
                matchOffset = startUtf16Offset,
                matchLength = (endUtf16Offset - startUtf16Offset).coerceAtLeast(1),
            )
        } ?: result.tokenRange

internal fun codePointOffsetToUtf16Offset(
    text: String,
    codePointOffset: Int,
): Int {
    val codePointCount = text.codePointCount(0, text.length)
    return text.offsetByCodePoints(0, codePointOffset.coerceIn(0, codePointCount))
}

internal fun fairMergeSearchResults(
    groups: List<List<com.kairo.reader.core.model.LibrarySearchResult>>,
    limit: Int,
): List<com.kairo.reader.core.model.LibrarySearchResult> {
    if (limit <= 0) return emptyList()
    val cursors = IntArray(groups.size)
    return buildList {
        while (size < limit) {
            var added = false
            groups.forEachIndexed { groupIndex, group ->
                if (size >= limit) return@forEachIndexed
                val cursor = cursors[groupIndex]
                if (cursor < group.size) {
                    add(group[cursor])
                    cursors[groupIndex] = cursor + 1
                    added = true
                }
            }
            if (!added) break
        }
    }
}

private const val ELLIPSIS = "…"
private val SNIPPET_WHITESPACE = Regex("\\s+")
