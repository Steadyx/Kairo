package com.kairo.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderImageReferencesTest {
    @Test
    fun textOnlyChaptersKeepAllParagraphsAndInlineImagesStillWorkWithoutAnImageList() {
        val paragraphs = listOf(Paragraph(emptyList(), 0), Paragraph(emptyList(), 20))
        val text = "<p>First</p><p>Second</p>"
        assertEquals(paragraphs.map(::ReaderParagraphBlock), buildReaderBlocks(text, paragraphs, emptyList()))

        val path = "kairo_epub_assets/book/picture.png"
        for (tag in listOf("<IMG src='$path'>", "<svg><IMAGE href='$path'/></svg>")) {
            val blocks = buildReaderBlocks("<p>First</p>$tag<p>Second</p>", paragraphs, emptyList())
            assertEquals(path, (blocks[1] as ReaderImageBlock).imagePath)
            assertEquals(paragraphs.map(::ReaderParagraphBlock), blocks.filterIsInstance<ReaderParagraphBlock>())
        }
    }

    @Test
    fun repeatedDocumentImagesResolveTheirOwnPaths() {
        val a = "kairo_docx_assets/book/images/a.png"
        val b = "kairo_docx_assets/book/images/b.png"
        val html = "<img src='$a'><img src='$a'><img src='$b'>"
        val blocks = buildReaderBlocks(html, emptyList(), listOf(a, b))
        assertEquals(listOf(a, a, b), blocks.filterIsInstance<ReaderImageBlock>().map { it.imagePath })
    }
}
