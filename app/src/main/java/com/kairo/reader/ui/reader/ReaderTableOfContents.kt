package com.kairo.reader.ui.reader

import com.kairo.reader.core.model.TableOfContentsEntry

internal fun resolveActiveTableOfContentsEntry(
    entries: List<TableOfContentsEntry>,
    chapterIndex: Int,
    focusIndex: Int,
    chapterData: ChapterData?,
): TableOfContentsEntry? {
    if (entries.isEmpty()) return null
    val linkedEntries = entries.filter { it.target != null }
    val entriesInCurrentChapter =
        linkedEntries.filter { entry -> entry.target?.chapterIndex == chapterIndex }
    if (entriesInCurrentChapter.isNotEmpty() && chapterData != null) {
        return entriesInCurrentChapter.lastOrNull { entry ->
            chapterData.tokenIndexAt(requireNotNull(entry.target).characterOffset) <= focusIndex
        } ?: entriesInCurrentChapter.first()
    }
    return linkedEntries.lastOrNull { entry ->
        val targetChapterIndex = entry.target?.chapterIndex ?: return@lastOrNull false
        targetChapterIndex <= chapterIndex
    }
}

internal fun ChapterData.tokenIndexAt(characterOffset: Int): Int =
    contentsPositions[characterOffset] ?: ReaderTextPositionResolver.resolveTokenIndex(plainText, tokens, characterOffset)
