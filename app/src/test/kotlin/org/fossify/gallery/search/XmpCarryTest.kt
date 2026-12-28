package org.fossify.gallery.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.zip.CRC32
import javax.xml.parsers.DocumentBuilderFactory

class XmpCarryTest {
    private val original = """<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" x:xmptk="XMP Core 5.1.0">
 <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
  <rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:gidx="https://kober.casa/ns/gidx/1.0/"
    xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/"
    xmlns:Item="http://ns.google.com/photos/1.0/container/item/" xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
    GCamera:MotionPhoto="1" hdrgm:Version="1.0">
   <dc:description><rdf:Alt><rdf:li xml:lang="x-default">Keywords: Hund, Wiese&#xA;Location: M&#xFC;nchen &amp; Umgebung&#xA;OCR: Rechnung&#xA;Faces: </rdf:li></rdf:Alt></dc:description>
   <gidx:Done><rdf:Bag><rdf:li>v2</rdf:li></rdf:Bag></gidx:Done>
   <gidx:Face><rdf:Bag><rdf:li>11111111-2222-3333-4444-555555555555;0.1,0.2,0.3,0.4;QUJD</rdf:li></rdf:Bag></gidx:Face>
   <Container:Directory><rdf:Seq><rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Length="123456"/></rdf:li></rdf:Seq></Container:Directory>
  </rdf:Description>
 </rdf:RDF>
</x:xmpmeta>
<?xpacket end="w"?>"""

    private fun slim() = XmpCarry.slim(original)!!

    private fun wellFormed(xml: String) {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        factory.newDocumentBuilder().parse(xml.removePrefix("<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>").removeSuffix("<?xpacket end=\"w\"?>").byteInputStream())
    }

    // ---- reduced packet -------------------------------------------------------------------------------------

    @Test
    fun theTextAndTheIndexerNamespaceAreKept() {
        val s = slim()
        assertEquals("Keywords: Hund, Wiese\nLocation: M\u00fcnchen & Umgebung\nOCR: Rechnung\nFaces:", XmpText.extract(s))
        assertTrue(s.contains("<gidx:Done>"))
        assertTrue(s.contains("11111111-2222-3333-4444-555555555555;0.1,0.2,0.3,0.4;QUJD"))
        assertTrue(s.contains("xmlns:gidx=\"https://kober.casa/ns/gidx/1.0/\""))
    }

    @Test
    fun theCameraStructureIsDropped() {
        val s = slim()
        assertFalse(s.contains("Container"))
        assertFalse(s.contains("hdrgm"))
        assertFalse(s.contains("MotionPhoto"))
    }

    @Test
    fun theReducedPacketIsWellFormedXml() = wellFormed(slim())

    @Test
    fun noWantedFieldsMeansNothingToCarry() {
        assertNull(XmpCarry.slim("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"r\"><rdf:Description xmlns:xmp=\"x\" xmp:Rating=\"5\"/></rdf:RDF></x:xmpmeta>"))
    }

    @Test
    fun aDifferentPrefixForTheIndexerNamespaceStillWorks() {
        val s = XmpCarry.slim("<x:xmpmeta><rdf:RDF><rdf:Description xmlns:g=\"https://kober.casa/ns/gidx/1.0/\"><g:Done><rdf:Bag><rdf:li>v2</rdf:li></rdf:Bag></g:Done></rdf:Description></rdf:RDF></x:xmpmeta>")!!
        assertTrue(s.contains("<g:Done>"))
        assertTrue(s.contains("xmlns:g=\"https://kober.casa/ns/gidx/1.0/\""))
        wellFormed(s)
    }

    @Test
    fun theLayoutExiftoolWritesWithSingleQuotesAndSeparateDescriptionBlocks() {
        val packet = """<?xpacket begin='' id='W5M0MpCehiHzreSzNTczkc9d'?>
<x:xmpmeta xmlns:x='adobe:ns:meta/' x:xmptk='Image::ExifTool 12.76'>
<rdf:RDF xmlns:rdf='http://www.w3.org/1999/02/22-rdf-syntax-ns#'>

 <rdf:Description rdf:about=''
  xmlns:dc='http://purl.org/dc/elements/1.1/'>
  <dc:description>
   <rdf:Alt>
    <rdf:li xml:lang='x-default'>Keywords: Hund
Location: K&#xF6;ln
OCR: a &amp;amp; b
Faces: 11111111-2222-3333-4444-555555555555</rdf:li>
   </rdf:Alt>
  </dc:description>
 </rdf:Description>

 <rdf:Description rdf:about=''
  xmlns:gidx='https://kober.casa/ns/gidx/1.0/'>
  <gidx:Done>
   <rdf:Bag>
    <rdf:li>v2</rdf:li>
   </rdf:Bag>
  </gidx:Done>
  <gidx:Face>
   <rdf:Bag>
    <rdf:li>11111111-2222-3333-4444-555555555555;0.1,0.2,0.3,0.4;QUJD</rdf:li>
   </rdf:Bag>
  </gidx:Face>
 </rdf:Description>
</rdf:RDF>
</x:xmpmeta>
                    
<?xpacket end='w'?>"""
        val s = XmpCarry.slim(packet)!!
        assertTrue(s.contains("<gidx:Done>"))
        assertTrue(s.contains("QUJD"))
        assertTrue(s.contains("xmlns:gidx=\"https://kober.casa/ns/gidx/1.0/\""))
        assertEquals("Keywords: Hund\nLocation: K\u00f6ln\nOCR: a &amp; b\nFaces: 11111111-2222-3333-4444-555555555555", XmpText.extract(s))
        wellFormed(s)
    }

    // ---- JPEG -----------------------------------------------------------------------------------------------

    private fun segment(marker: Int, payload: ByteArray) =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload

    private val soi = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val exif = segment(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + "II*\u0000".toByteArray(Charsets.ISO_8859_1) + ByteArray(20))
    private val jfif = segment(0xE0, "JFIF\u0000".toByteArray() + ByteArray(9))
    private val dqt = segment(0xDB, ByteArray(65))
    private val scan = segment(0xDA, byteArrayOf(0, 1, 2)) + ByteArray(40) + byteArrayOf(0xFF.toByte(), 0xD9.toByte())
    private fun xmpSegment(packet: String) = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1) + packet.toByteArray(Charsets.UTF_8))

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int =
        (0..haystack.size - needle.size).firstOrNull { i -> needle.indices.all { haystack[i + it] == needle[it] } } ?: -1

    @Test
    fun jpegGetsTheXmpDirectlyAfterTheExifBlock() {
        val result = XmpCarry.insertJpeg(soi + jfif + exif + dqt + scan, slim())!!
        assertEquals("Keywords: Hund, Wiese\nLocation: M\u00fcnchen & Umgebung\nOCR: Rechnung\nFaces:", JpegText.read(ArraySource(result)).joinToString("\n").lines().filter { it.isNotBlank() }.take(4).joinToString("\n"))
        val exifAt = indexOf(result, "Exif".toByteArray())
        val xmpAt = indexOf(result, "http://ns.adobe.com/xap/1.0/".toByteArray())
        assertTrue(exifAt in 1 until xmpAt)
        assertTrue(xmpAt < indexOf(result, byteArrayOf(0xFF.toByte(), 0xDB.toByte())))
        assertTrue(result.copyOfRange(result.size - 2, result.size).contentEquals(byteArrayOf(0xFF.toByte(), 0xD9.toByte())))
    }

    @Test
    fun anOldXmpSegmentIsReplacedNotDuplicated() {
        val withOld = soi + exif + xmpSegment("<x:xmpmeta>old</x:xmpmeta>") + dqt + scan
        val result = XmpCarry.insertJpeg(withOld, slim())!!
        assertEquals(1, JpegText.packets(ArraySource(result)).size)
        assertFalse(JpegText.packets(ArraySource(result))[0].contains("old</x:xmpmeta>"))
    }

    @Test
    fun jpegWithoutAnyMetadataSegments() {
        val result = XmpCarry.insertJpeg(soi + dqt + scan, slim())!!
        assertEquals(1, JpegText.packets(ArraySource(result)).size)
    }

    @Test
    fun aPacketTooBigForOneSegmentIsNotWritten() {
        assertNull(XmpCarry.insertJpeg(soi + dqt + scan, "x".repeat(70_000)))
    }

    @Test
    fun theWholePacketIsCarriedWhenItFits() {
        val result = XmpCarry.insertBest(soi + exif + dqt + scan, XmpCarry.Data(original))!!
        assertEquals(original, JpegText.packets(ArraySource(result))[0])
    }

    @Test
    fun aPacketThatDoesNotFitFallsBackToTheReducedOne() {
        val big = original.replace("</x:xmpmeta>", "<!-- " + "x".repeat(70_000) + " --></x:xmpmeta>")
        val result = XmpCarry.insertBest(soi + exif + dqt + scan, XmpCarry.Data(big))!!
        val packet = JpegText.packets(ArraySource(result))[0]
        assertTrue(packet.contains("gidx:Done"))
        assertFalse(packet.contains("Container"))
        // a PNG has no such limit and keeps everything
        val png = XmpCarry.insertBest(signature + ihdr + idat + iend, XmpCarry.Data(big))!!
        assertTrue(PngText.packets(ArraySource(png))[0].contains("Container"))
    }

    private val extension = segment(0xE1, "http://ns.adobe.com/xmp/extension/\u0000".toByteArray(Charsets.ISO_8859_1) + "0123456789ABCDEF0123456789ABCDEF".toByteArray() + ByteArray(8) + "<x:xmpmeta>extended part</x:xmpmeta>".toByteArray())

    @Test
    fun theExtendedXmpOfAJpegIsCarriedAlong() {
        val source = soi + exif + xmpSegment(original) + extension + dqt + scan
        val data = XmpCarry.capture(ArraySource(source))!!
        assertEquals(1, data.extension.size)
        val result = XmpCarry.insertBest(soi + dqt + scan, data)!!
        assertTrue(indexOf(result, extension) > 0)
        assertEquals(original, JpegText.packets(ArraySource(result))[0])
        assertTrue(indexOf(result, extension) > indexOf(result, "http://ns.adobe.com/xap/1.0/".toByteArray()))
    }

    @Test
    fun aPacketWithoutXpacketWrapperGetsOneInAJpeg() {
        val bare = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\"/></x:xmpmeta>"
        val result = XmpCarry.insertJpeg(soi + dqt + scan, bare)!!
        val packet = JpegText.packets(ArraySource(result))[0]
        assertTrue(packet.startsWith("<?xpacket begin"))
        assertTrue(packet.endsWith("<?xpacket end=\"w\"?>"))
        assertTrue(packet.contains(bare))
    }

    // ---- PNG ------------------------------------------------------------------------------------------------

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val body = type.toByteArray(Charsets.ISO_8859_1) + data
        return ByteBuffer.allocate(8 + data.size + 4).putInt(data.size).put(body).putInt(CRC32().apply { update(body) }.value.toInt()).array()
    }

    private val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private val ihdr = chunk("IHDR", ByteArray(13))
    private val idat = chunk("IDAT", ByteArray(30))
    private val iend = chunk("IEND", ByteArray(0))

    @Test
    fun pngGetsTheXmpBeforeTheImageData() {
        val text = chunk("tEXt", "Software\u0000x".toByteArray(Charsets.ISO_8859_1))
        val result = XmpCarry.insertPng(signature + ihdr + text + idat + iend, slim())!!
        assertEquals(1, PngText.packets(ArraySource(result)).size)
        assertTrue(PngText.read(ArraySource(result)).joinToString("\n").contains("Location: M\u00fcnchen & Umgebung"))
        assertTrue(indexOf(result, "iTXt".toByteArray()) < indexOf(result, "IDAT".toByteArray()))
        assertTrue(indexOf(result, "Software".toByteArray()) > 0)
    }

    @Test
    fun anOldPngXmpChunkIsReplaced() {
        val old = chunk("iTXt", "XML:com.adobe.xmp".toByteArray() + byteArrayOf(0, 0, 0, 0, 0) + "<x:xmpmeta>old</x:xmpmeta>".toByteArray())
        val result = XmpCarry.insertPng(signature + ihdr + old + idat + iend, slim())!!
        assertEquals(1, PngText.packets(ArraySource(result)).size)
        assertFalse(String(result, Charsets.ISO_8859_1).contains("old</x:xmpmeta>"))
    }

    // ---- other ----------------------------------------------------------------------------------------------

    @Test
    fun unsupportedFormatsAreLeftAlone() {
        assertNull(XmpCarry.insert("RIFFxxxxWEBPVP8 ".toByteArray(), slim()))
        assertNull(XmpCarry.insert(ByteArray(10), slim()))
    }

    @Test
    fun theOriginalPacketIsFoundInJpegPngAndSniffedFormats() {
        assertEquals(original, XmpCarry.find(ArraySource(soi + exif + xmpSegment(original) + dqt + scan)))
        val png = signature + ihdr + chunk("iTXt", "XML:com.adobe.xmp".toByteArray() + byteArrayOf(0, 0, 0, 0, 0) + original.toByteArray()) + idat + iend
        assertEquals(original, XmpCarry.find(ArraySource(png)))
        val heic = ByteArray(40) + "ftypheic".toByteArray() + ByteArray(100) + original.toByteArray() + ByteArray(50)
        assertTrue(XmpCarry.find(ArraySource(heic))!!.startsWith("<x:xmpmeta"))
        assertNull(XmpCarry.find(ArraySource(ByteArray(100))))
    }
}
