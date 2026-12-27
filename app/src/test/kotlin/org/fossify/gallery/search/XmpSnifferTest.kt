package org.fossify.gallery.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class XmpSnifferTest {
    private val packet = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF><rdf:Description><dc:description><rdf:Alt><rdf:li xml:lang=\"x-default\">Z\u00fcrich am See</rdf:li></rdf:Alt></dc:description></rdf:Description></rdf:RDF></x:xmpmeta>"

    @Test
    fun findsThePacketBetweenBinaryData() {
        val bytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 1, 2) + packet.toByteArray(Charsets.UTF_8) + byteArrayOf(0, 0, 9)
        assertEquals(packet, XmpSniffer.find(bytes))
    }

    @Test
    fun theTextOfThePacketCanBeExtracted() {
        val xmp = XmpSniffer.find(packet.toByteArray(Charsets.UTF_8))!!
        assertEquals("Z\u00fcrich am See", XmpText.extract(xmp))
    }

    @Test
    fun noPacketOrACutOffOneGivesNull() {
        assertNull(XmpSniffer.find(byteArrayOf(1, 2, 3)))
        assertNull(XmpSniffer.find(packet.dropLast(20).toByteArray(Charsets.UTF_8)))
    }
}
