package org.fossify.gallery.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExifFormatTest {
    @Test
    fun acceptsTheDisplayFormatAndTheExifFormat() {
        assertEquals("2024:05:08 14:03:09", ExifFormat.toExifDate("2024-05-08 14:03:09"))
        assertEquals("2024:05:08 14:03:09", ExifFormat.toExifDate("2024:05:08 14:03:09"))
        assertEquals("2024:05:08 14:03:09", ExifFormat.toExifDate("  2024-05-08T14:03:09 "))
    }

    @Test
    fun rejectsImpossibleDates() {
        assertNull(ExifFormat.toExifDate("2024-13-08 14:03:09"))
        assertNull(ExifFormat.toExifDate("2024-05-32 14:03:09"))
        assertNull(ExifFormat.toExifDate("2024-05-08 25:00:00"))
        assertNull(ExifFormat.toExifDate("2024-05-08 14:60:00"))
        assertNull(ExifFormat.toExifDate("1850-01-01 00:00:00"))
        assertNull(ExifFormat.toExifDate("yesterday"))
        assertNull(ExifFormat.toExifDate(""))
    }

    @Test
    fun displayDateIsReadable() {
        assertEquals("2024-05-08 14:03:09", ExifFormat.toDisplayDate("2024:05:08 14:03:09"))
        assertEquals("", ExifFormat.toDisplayDate(null))
        assertEquals("not a date", ExifFormat.toDisplayDate("not a date"))
    }

    @Test
    fun degreesAcceptCommaAndRespectTheLimit() {
        assertEquals(48.13743, ExifFormat.toDegrees("48,13743", 90.0)!!, 1e-9)
        assertEquals(-180.0, ExifFormat.toDegrees("-180", 180.0)!!, 1e-9)
        assertNull(ExifFormat.toDegrees("91", 90.0))
        assertNull(ExifFormat.toDegrees("abc", 90.0))
        assertNull(ExifFormat.toDegrees("", 90.0))
    }
}
