package org.fossify.gallery.search

/**
 * Text of a JPEG: the EXIF block (description, user comment) and the XMP packet. The segments are walked one by one,
 * so an XMP packet is found wherever it sits in front of the image data, also behind a large EXIF block or an ICC profile.
 */
object JpegText {
    private val EXIF = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
    private val XMP = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)

    fun read(source: ByteSource): List<String> {
        val src = HeadCachedSource(source)
        val soi = src.read(0, 2)
        if (soi.size < 2 || soi[0] != 0xFF.toByte() || soi[1] != 0xD8.toByte()) return emptyList()
        val out = ArrayList<String>()
        var pos = 2L
        for (i in 0 until 100) {
            val header = src.read(pos, 4)
            if (header.size < 2 || header[0] != 0xFF.toByte()) break
            val marker = header[1].toInt() and 0xFF
            when {
                marker == 0xFF -> { pos++; continue }
                marker == 0xD9 || marker == 0xDA -> break // end of image / start of the image data
                marker == 0x01 || marker in 0xD0..0xD7 -> { pos += 2; continue }
            }
            if (header.size < 4) break
            val length = ((header[2].toInt() and 0xFF) shl 8) or (header[3].toInt() and 0xFF)
            if (length < 2) break
            if (marker == 0xE1) {
                val data = src.read(pos + 4, length - 2)
                try {
                    when {
                        data.startsWith(EXIF) -> out += TiffText.read(data.copyOfRange(EXIF.size, data.size))
                        data.startsWith(XMP) -> out += XmpText.extract(String(data, XMP.size, data.size - XMP.size, Charsets.UTF_8)).split('\n')
                    }
                } catch (e: Exception) {
                    // an unreadable block is "no text"
                }
            }
            pos += 2 + length
        }
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
}
