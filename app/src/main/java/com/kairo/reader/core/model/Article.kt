package com.kairo.reader.core.model

/** Source annotations are display data. Only the surrounding words have reading positions. */
data class ArticleStyle(
    val heading: Int = 0,
    val quotation: Boolean = false,
    val listDepth: Int = 0,
    val marker: String? = null,
    val spans: List<ArticleSpan> = emptyList(),
    val keepTogether: Boolean = false,
    val separator: String? = null,
    val before: List<ArticleSupplement> = emptyList(),
    val after: List<ArticleSupplement> = emptyList(),
)

enum class ArticleFormat { BOLD, ITALIC, STRIKE, CODE, SUPER, SUB, ABBREVIATION }

data class ArticleSpan(val format: ArticleFormat, val start: Int, val end: Int, val definition: String = "",)

internal const val MAX_ARTICLE_COLUMNS = 32

sealed interface ArticleSupplement {
    data class Section(val title: String, val paragraphs: List<String>) : ArticleSupplement
    data class Code(val text: String) : ArticleSupplement
    data class Figure(val path: String?, val caption: String, val alt: String) : ArticleSupplement
    data class Table(val title: String, val rows: List<List<Cell>>) : ArticleSupplement

    data class Cell(val text: String, val header: Boolean, val columns: Int = 1)
}
