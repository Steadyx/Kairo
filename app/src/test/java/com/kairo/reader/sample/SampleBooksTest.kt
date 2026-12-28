package com.kairo.reader.sample

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleBooksTest {
    @Test
    fun arabicStarterKeepsTheTutorialBookIdAndChapterOrder() {
        val english = SampleBooks.defaultSample("en")
        val arabic = SampleBooks.defaultSample("ar")
        assertEquals(english.id, arabic.id)
        assertEquals("ar", arabic.languageTag)
        assertEquals(english.chapters.map { it.index }, arabic.chapters.map { it.index })
        assertTrue(arabic.chapters.all { it.plainText.any { char -> char in 'ا'..'ي' } })
    }
}
