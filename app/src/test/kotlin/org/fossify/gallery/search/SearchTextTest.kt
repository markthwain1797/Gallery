package org.fossify.gallery.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTextTest {
    private val description = """
        Keywords: Hund, Wiese, Ball
        Location: Hauptstraße 5, 80331 München, Bayern, Deutschland
        OCR: Rechnung Nr. 4711 Gesamtbetrag 59,90 EUR
        Faces: 3f2504e0-4f89-11d3-9a0c-0305e82c3301, 9b2e7c1a-8d4f-4c3b-a1e6-5f7d2c9b0a11
    """.trimIndent()

    private fun found(word: String) = MediaSearch.contains(SearchText.build(description), MediaSearch.parse(word).tokens.first())

    @Test
    fun wordsOfAllFourLinesAreSearchable() {
        assertTrue(found("hund"))
        assertTrue(found("hauptstrasse"))
        assertTrue(found("80331"))
        assertTrue(found("bayern"))
        assertTrue(found("rechnung"))
        assertTrue(found("59,90"))
    }

    @Test
    fun labelsAreNotSearchable() {
        assertFalse(found("keywords"))
        assertFalse(found("location"))
        assertFalse(found("ocr"))
        assertFalse(found("faces"))
    }

    @Test
    fun faceGuidsAreNotSearchable() {
        assertFalse(found("3f25"))
        assertFalse(found("a1e6"))
        assertFalse(found("4f89-11d3"))
    }

    @Test
    fun faceNamesAreOnceTheGuidsAreReplaced() {
        val named = SearchText.build("Faces: Anna, Ben")
        assertTrue(MediaSearch.contains(named, MediaSearch.parse("anna").tokens.first()))
    }

    @Test
    fun emptyDescriptionGivesNothing() {
        assertEquals("", SearchText.build(""))
        assertEquals("", SearchText.build("Faces: 3f2504e0-4f89-11d3-9a0c-0305e82c3301"))
    }
}
