package org.fossify.gallery.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.Deflater

class ImageTextTest {
    private val xmp = "<x:xmpmeta><rdf:RDF><rdf:Description><dc:description><rdf:Alt><rdf:li xml:lang=\"x-default\">Keywords: Hund, Wiese\nLocation: M\u00fcnchen</rdf:li></rdf:Alt></dc:description></rdf:Description></rdf:RDF></x:xmpmeta>"

    // ---- builders -------------------------------------------------------------------------------------------

    private fun tiff(description: String?, comment: String?): ByteArray {
        // little endian TIFF: IFD0 with ImageDescription and the pointer to an Exif IFD that holds the UserComment
        val desc = description?.toByteArray(Charsets.UTF_8)?.plus(0)
        val com = comment?.let { "ASCII\u0000\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + it.toByteArray(Charsets.UTF_8) }
        val entries0 = (if (desc != null) 1 else 0) + (if (com != null) 1 else 0)
        val ifd0 = 8
        val ifd0Size = 2 + 12 * entries0 + 4
        val exifIfd = ifd0 + ifd0Size
        val exifSize = if (com != null) 2 + 12 + 4 else 0
        var dataPos = exifIfd + exifSize
        val out = ByteBuffer.allocate(dataPos + (desc?.size ?: 0) + (com?.size ?: 0) + 8).order(ByteOrder.LITTLE_ENDIAN)
        out.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(ifd0)
        out.position(ifd0)
        out.putShort(entries0.toShort())
        if (desc != null) {
            out.putShort(0x010E).putShort(2).putInt(desc.size).putInt(dataPos)
            dataPos += desc.size
        }
        if (com != null) out.putShort(0x8769.toShort()).putShort(4).putInt(1).putInt(exifIfd)
        out.putInt(0)
        if (com != null) {
            out.putShort(1).putShort(0x9286.toShort()).putShort(7).putInt(com.size).putInt(dataPos).putInt(0)
        }
        out.position(exifIfd + exifSize)
        desc?.let { out.put(it) }
        com?.let { out.put(it) }
        return out.array().copyOf(out.position())
    }

    private fun chunk(type: String, data: ByteArray, goodCrc: Boolean = true): ByteArray {
        val body = type.toByteArray(Charsets.ISO_8859_1) + data
        val crc = CRC32().apply { update(body) }.value.let { if (goodCrc) it else it xor 1 }
        return ByteBuffer.allocate(8 + data.size + 4).putInt(data.size).put(body).putInt(crc.toInt()).array()
    }

    private fun png(vararg chunks: ByteArray): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + chunks.fold(ByteArray(0)) { a, c -> a + c }

    private val ihdr = chunk("IHDR", ByteArray(13))
    private val idat = chunk("IDAT", ByteArray(100) { it.toByte() })
    private val iend = chunk("IEND", ByteArray(0))

    private fun text(keyword: String, value: String) = chunk("tEXt", keyword.toByteArray(Charsets.ISO_8859_1) + 0 + value.toByteArray(Charsets.ISO_8859_1))

    private fun itxt(keyword: String, value: String, compress: Boolean = false): ByteArray {
        val raw = value.toByteArray(Charsets.UTF_8)
        val body = if (compress) deflate(raw) else raw
        return chunk("iTXt", keyword.toByteArray(Charsets.UTF_8) + 0 + byteArrayOf(if (compress) 1 else 0, 0) + 0 + 0 + body)
    }

    private fun deflate(input: ByteArray): ByteArray {
        val d = Deflater()
        d.setInput(input)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private fun read(bytes: ByteArray, ext: String) = ImageText.read(ArraySource(bytes), ext)

    // ---- PNG ------------------------------------------------------------------------------------------------

    @Test
    fun pngTextChunkBeforeTheImageData() {
        val bytes = png(ihdr, text("Description", "Hund auf der Wiese"), idat, iend)
        assertEquals("Hund auf der Wiese", read(bytes, "png"))
    }

    @Test
    fun pngXmpInAnItxtChunk() {
        val bytes = png(ihdr, itxt("XML:com.adobe.xmp", xmp), idat, iend)
        assertEquals("Keywords: Hund, Wiese\nLocation: M\u00fcnchen", read(bytes, "png"))
    }

    @Test
    fun pngCompressedChunks() {
        val z = chunk("zTXt", "Comment".toByteArray() + 0 + 0 + deflate("OCR: Rechnung 4711".toByteArray(Charsets.ISO_8859_1)))
        val bytes = png(ihdr, z, itxt("XML:com.adobe.xmp", xmp, compress = true), idat, iend)
        assertEquals("OCR: Rechnung 4711\nKeywords: Hund, Wiese\nLocation: M\u00fcnchen", read(bytes, "png"))
    }

    @Test
    fun pngChunksAfterTheImageDataAreFound() {
        val bytes = png(ihdr, idat, idat, itxt("XML:com.adobe.xmp", xmp), text("Description", "am Ende"), iend)
        assertEquals("Keywords: Hund, Wiese\nLocation: M\u00fcnchen\nam Ende", read(bytes, "png"))
    }

    @Test
    fun pngChunkWithWrongCrcAfterTheImageDataIsIgnored() {
        val bytes = png(ihdr, idat, text("Description", "kaputt"), iend).let { it }
        val broken = png(ihdr, idat, chunk("tEXt", "Description".toByteArray() + 0 + "kaputt".toByteArray(), goodCrc = false), iend)
        assertEquals("", read(broken, "png"))
        assertEquals("kaputt", read(bytes, "png"))
    }

    @Test
    fun pngIgnoresOtherKeywordsAndNonPngData() {
        assertEquals("", read(png(ihdr, text("Software", "GIMP"), idat, iend), "png"))
        assertEquals("", read(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9), "png"))
    }

    @Test
    fun pngEmbeddedExifBlock() {
        val bytes = png(ihdr, chunk("eXIf", tiff("Hauptstra\u00dfe 5", "Kommentar")), idat, iend)
        assertEquals("Hauptstra\u00dfe 5\nKommentar", read(bytes, "png"))
    }

    // ---- WebP -----------------------------------------------------------------------------------------------

    private fun riff(type: String, data: ByteArray): ByteArray {
        val pad = if (data.size % 2 == 1) byteArrayOf(0) else ByteArray(0)
        return type.toByteArray(Charsets.ISO_8859_1) + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array() + data + pad
    }

    private fun webp(vararg chunks: ByteArray): ByteArray {
        val body = "WEBP".toByteArray() + chunks.fold(ByteArray(0)) { a, c -> a + c }
        return "RIFF".toByteArray() + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(body.size).array() + body
    }

    @Test
    fun webpExifAndXmpChunksAfterTheImageData() {
        val bytes = webp(riff("VP8 ", ByteArray(101)), riff("EXIF", tiff("Beschreibung", null)), riff("XMP ", xmp.toByteArray(Charsets.UTF_8)))
        assertEquals("Beschreibung\nKeywords: Hund, Wiese\nLocation: M\u00fcnchen", read(bytes, "webp"))
    }

    @Test
    fun webpExifWithTheOldExifPrefix() {
        val bytes = webp(riff("VP8 ", ByteArray(10)), riff("EXIF", "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff("mit Praefix", null)))
        assertEquals("mit Praefix", read(bytes, "webp"))
    }

    @Test
    fun webpWithoutTextAndNonWebpData() {
        assertEquals("", read(webp(riff("VP8 ", ByteArray(10))), "webp"))
        assertEquals("", read(ByteArray(20), "webp"))
    }

    @Test
    fun otherExtensionsGiveNothing() = assertEquals("", read(png(ihdr, text("Description", "x"), idat, iend), "jpg"))

    // ---- EXIF block -----------------------------------------------------------------------------------------

    @Test
    fun tiffDescriptionAndUserComment() {
        assertEquals(listOf("Hallo Welt", "Kommentar"), TiffText.read(tiff("Hallo Welt", "Kommentar")))
        assertTrue(TiffText.read(ByteArray(3)).isEmpty())
        assertTrue(TiffText.read(ByteArray(64)).isEmpty())
    }

    @Test
    fun aFileSmallerThanTheHeadIsReadWithOneRequest() {
        var reads = 0
        val inner = object : ByteSource {
            val data = ByteArray(5_000) { it.toByte() }
            override val length: Long get() = data.size.toLong()
            override fun read(offset: Long, count: Int): ByteArray { reads++; return ArraySource(data).read(offset, count) }
        }
        val cached = HeadCachedSource(inner)
        assertEquals(5_000, cached.read(0, 65_536).size)
        assertEquals(100, cached.read(4_900, 5_000).size)
        assertEquals(0, cached.read(6_000, 10).size)
        assertEquals(1, reads)
    }

    @Test
    fun theHeadCacheServesSmallReadsWithoutTheInnerSource() {
        var reads = 0
        val inner = object : ByteSource {
            val data = ByteArray(200_000) { it.toByte() }
            override val length: Long get() = data.size.toLong()
            override fun read(offset: Long, count: Int): ByteArray { reads++; return ArraySource(data).read(offset, count) }
        }
        val cached = HeadCachedSource(inner)
        repeat(5) { cached.read(it * 10L, 8) }
        assertEquals(1, reads)
        assertEquals(8, cached.read(150_000, 8).size)
        assertEquals(2, reads)
    }

    // ---- JPEG -----------------------------------------------------------------------------------------------

    private fun segment(marker: Int, payload: ByteArray): ByteArray =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload

    private val soi = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
    private val sos = segment(0xDA, byteArrayOf(0, 1, 2)) + ByteArray(50)
    private fun xmpSegment(packet: String) = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1) + packet.toByteArray(Charsets.UTF_8))
    private fun exifSegment(tiff: ByteArray) = segment(0xE1, "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + tiff)

    @Test
    fun jpegXmpDirectlyAfterTheExifBlock() {
        val bytes = soi + segment(0xE0, ByteArray(14)) + exifSegment(tiff(null, null)) + xmpSegment(xmp) + segment(0xDB, ByteArray(64)) + sos
        assertEquals("Keywords: Hund, Wiese\nLocation: M\u00fcnchen", read(bytes, "jpg"))
    }

    @Test
    fun jpegXmpBehindALargeProfileIsStillFound() {
        val bytes = soi + exifSegment(tiff("Beschreibung", null)) + segment(0xE2, ByteArray(40_000)) + segment(0xE2, ByteArray(40_000)) + xmpSegment(xmp) + sos
        assertTrue(bytes.size > 64 * 1024)
        assertEquals("Beschreibung\nKeywords: Hund, Wiese\nLocation: M\u00fcnchen", read(bytes, "jpeg"))
    }

    @Test
    fun jpegWithoutAnExifBlock() {
        val bytes = soi + segment(0xE0, ByteArray(14)) + xmpSegment(xmp) + sos
        assertEquals("Keywords: Hund, Wiese\nLocation: M\u00fcnchen", read(bytes, "jpg"))
    }

    @Test
    fun jpegDescriptionInExifOnly() {
        assertEquals("nur Exif\nund Kommentar", read(soi + exifSegment(tiff("nur Exif", "und Kommentar")) + sos, "jpg"))
    }

    @Test
    fun jpegTextBehindTheImageDataIsNotLookedFor() {
        assertEquals("", read(soi + sos + xmpSegment(xmp), "jpg"))
    }

    @Test
    fun jpegNotAJpegAndNoText() {
        assertEquals("", read(png(ihdr, idat, iend), "jpg"))
        assertEquals("", read(soi + segment(0xE0, ByteArray(14)) + sos, "jpg"))
    }
}
