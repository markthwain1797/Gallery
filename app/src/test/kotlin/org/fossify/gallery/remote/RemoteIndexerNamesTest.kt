package org.fossify.gallery.remote

import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_IMAGES
import org.fossify.gallery.helpers.TYPE_VIDEOS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class RemoteIndexerNamesTest {
    private fun cal(millis: Long) = Calendar.getInstance().apply { timeInMillis = millis }

    private fun assertDay(name: String, year: Int, month: Int, day: Int) {
        val c = cal(RemoteIndexer.dateFromName(name) ?: error("no date in $name"))
        assertEquals(name, listOf(year, month, day), listOf(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH)))
    }

    @Test
    fun dateAndTimeFromCameraNames() {
        val c = cal(RemoteIndexer.dateFromName("IMG_20190412_153000.jpg")!!)
        assertEquals(listOf(2019, 4, 12, 15, 30, 0), listOf(
            c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH),
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND),
        ))
    }

    @Test
    fun dateOnlyFromOtherCommonNames() {
        assertDay("2019-04-12 15.30.00.jpg", 2019, 4, 12)
        assertDay("IMG-20190412-WA0001.jpg", 2019, 4, 12)
        assertDay("PXL_20230508_123456789.jpg", 2023, 5, 8)
    }

    @Test
    fun unixMillisecondsInTheName() {
        assertEquals(1562009446869L, RemoteIndexer.dateFromName("aviary-image-1562009446869.png"))
        assertEquals(1433179261501L, RemoteIndexer.dateFromName("1433179261501.jpg"))
    }

    @Test
    fun noDateWhenTheNameHasNone() {
        assertNull(RemoteIndexer.dateFromName("photo.jpg"))
        assertNull(RemoteIndexer.dateFromName("IMG_0001.jpg"))
        assertNull(RemoteIndexer.dateFromName("20131313.jpg")) // month 13
        assertNull(RemoteIndexer.dateFromName("IMG_20991231.jpg")) // far in the future
    }

    @Test
    fun albumNameInFlatView() {
        val roots = listOf("/Fotos")
        assertEquals("2024/cars", RemoteIndexer.nameFor("/webdav~/home/Fotos/2024/cars", roots, grouped = false))
        assertEquals("Fotos", RemoteIndexer.nameFor("/webdav~/home/Fotos", roots, grouped = false))
        assertEquals("Other/x", RemoteIndexer.nameFor("/webdav~/home/Other/x", roots, grouped = false))
    }

    @Test
    fun albumNameUsesTheLongestMatchingRoot() {
        assertEquals("cars", RemoteIndexer.nameFor("/webdav~/home/Fotos/2024/cars", listOf("/Fotos", "/Fotos/2024"), grouped = false))
    }

    @Test
    fun albumNameInGroupedView() {
        assertEquals("cars", RemoteIndexer.nameFor("/webdav~/home/Fotos/2024/cars", listOf("/Fotos"), grouped = true))
    }

    @Test
    fun mediaTypeFromExtension() {
        assertEquals(TYPE_IMAGES, RemoteIndexer.typeOf("a.JPG"))
        assertEquals(TYPE_VIDEOS, RemoteIndexer.typeOf("a.mp4"))
        assertEquals(TYPE_GIFS, RemoteIndexer.typeOf("a.gif"))
        assertNull(RemoteIndexer.typeOf("a.txt"))
        assertTrue(RemoteIndexer.isHeic("a.HEIC"))
        assertFalse(RemoteIndexer.isHeic("a.jpg"))
    }
}
