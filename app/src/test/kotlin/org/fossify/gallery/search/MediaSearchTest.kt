package org.fossify.gallery.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class MediaSearchTest {
    private val utc = TimeZone.getTimeZone("UTC")

    private fun at(y: Int, mo: Int, d: Int, h: Int = 12): Long =
        Calendar.getInstance(utc).apply { clear(); set(y, mo - 1, d, h, 0, 0) }.timeInMillis

    private fun hit(query: String, name: String = "IMG_0001.jpg", place: String = "Camera", description: String = "", taken: Long = 0): Boolean {
        val stored = SearchText.build(description)
        return MediaSearch.matches(MediaSearch.parse(query), name, place, taken, utc) { MediaSearch.contains(stored, it) }
    }

    @Test
    fun emptyQueryMatchesEverything() = assertTrue(hit("   "))

    @Test
    fun matchesNameFolderAndDescription() {
        assertTrue(hit("img_0001"))
        assertTrue(hit("camera"))
        assertTrue(hit("sunset", description = "Sunset at the beach"))
        assertFalse(hit("sunrise", description = "Sunset at the beach"))
    }

    @Test
    fun allWordsMustMatchInAnyField() {
        assertTrue(hit("beach anna", name = "a.jpg", place = "Italy 2023", description = "Anna at the beach"))
        assertFalse(hit("beach peter", name = "a.jpg", place = "Italy 2023", description = "Anna at the beach"))
        assertTrue(hit("italy beach", name = "a.jpg", place = "Italy 2023", description = "Anna at the beach"))
    }

    @Test
    fun accentsAndCaseAreIgnored() {
        assertTrue(hit("zurich", description = "Spaziergang in Zürich"))
        assertTrue(hit("ZÜRICH", description = "Spaziergang in Zurich"))
        assertTrue(hit("strasse", description = "Hauptstraße"))
    }

    @Test
    fun germanSpellingWorksBothWays() {
        assertTrue(hit("muenchen", description = "Location: Marienplatz, München"))
        assertTrue(hit("münchen", description = "Location: Marienplatz, München"))
        assertTrue(hit("munchen", description = "Location: Marienplatz, München"))
        assertTrue(hit("fuer", description = "Keywords: Geschenk für Oma"))
        assertFalse(hit("muenchen", description = "Location: Bonn"))
    }

    @Test
    fun quotedPhraseStaysTogether() {
        assertTrue(hit("\"new york\"", description = "A day in New York"))
        assertFalse(hit("\"york new\"", description = "A day in New York"))
    }

    @Test
    fun yearMonthAndDayFromTheDateTaken() {
        val taken = at(2024, 5, 12)
        assertTrue(hit("2024", taken = taken))
        assertFalse(hit("2023", taken = taken))
        assertTrue(hit("2024-05", taken = taken))
        assertFalse(hit("2024-06", taken = taken))
        assertTrue(hit("2024-05-12", taken = taken))
        assertTrue(hit("12.05.2024", taken = taken))
        assertTrue(hit("12.5.", taken = taken))
        assertTrue(hit("05/2024", taken = taken))
    }

    @Test
    fun monthNamesInEnglishAndGerman() {
        val taken = at(2024, 3, 3)
        assertTrue(hit("march", taken = taken))
        assertTrue(hit("märz", taken = taken))
        assertTrue(hit("MAERZ 2024", taken = taken))
        assertFalse(hit("mai", taken = taken))
        assertTrue(hit("dezember", taken = at(2020, 12, 24)))
    }

    @Test
    fun dateAndTextCombine() {
        assertTrue(hit("2024 anna", description = "Anna", taken = at(2024, 1, 1)))
        assertFalse(hit("2023 anna", description = "Anna", taken = at(2024, 1, 1)))
    }

    @Test
    fun photosWithoutDateNeverMatchADate() = assertFalse(hit("2024", taken = 0))

    @Test
    fun invalidDatesAreOnlyText() {
        assertNull(MediaSearch.parseDate("2024-13"))
        assertNull(MediaSearch.parseDate("32.01.2024"))
        assertNull(MediaSearch.parseDate("hello"))
        assertFalse(hit("2024-13", taken = at(2024, 12, 1)))
    }

    @Test
    fun dayBoundaryUsesTheGivenTimeZone() {
        val late = at(2024, 5, 12, 23)
        assertTrue(MediaSearch.matches(MediaSearch.parse("2024-05-12"), "a", "", late, utc))
        assertFalse(MediaSearch.matches(MediaSearch.parse("2024-05-12"), "a", "", late, TimeZone.getTimeZone("Pacific/Auckland")))
    }

    @Test
    fun nameStartingWithTheFirstWordRanksFirst() {
        val q = MediaSearch.parse("sun beach")
        assertTrue(MediaSearch.nameStarts(q, "Sunset.jpg"))
        assertFalse(MediaSearch.nameStarts(q, "beach_sun.jpg"))
    }
}
