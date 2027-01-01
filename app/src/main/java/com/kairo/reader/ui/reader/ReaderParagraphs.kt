package com.kairo.reader.ui.reader

import com.kairo.reader.core.model.Token
import com.kairo.reader.core.model.TokenType

fun List<Token>.toParagraphs(): List<Paragraph> {
    if (isEmpty()) return emptyList()

    val paragraphs = mutableListOf<Paragraph>()
    var startIndex = 0
    forEachIndexed { index, token ->
        if (token.type == TokenType.PARAGRAPH_BREAK || token.type == TokenType.PAGE_BREAK) {
            if (index > startIndex) paragraphs.add(Paragraph(subList(startIndex, index), startIndex))
            startIndex = index + 1
        } else if (index > startIndex && token.asideId != this[index - 1].asideId) {
            paragraphs.add(Paragraph(subList(startIndex, index), startIndex))
            startIndex = index
        }
    }
    if (startIndex < size) paragraphs.add(Paragraph(subList(startIndex, size), startIndex))
    return paragraphs
}
