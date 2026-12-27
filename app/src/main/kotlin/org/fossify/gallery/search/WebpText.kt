package org.fossify.gallery.search

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Text of a WebP: the EXIF and XMP chunks. Walks the chunk headers and jumps over the image data. */
object WebpText {
    private const val MAX_CHUNK = 2_000_000

    fun read(source: ByteSource): List<String> {
        val src = HeadCachedSource(source)
        val head = src.read(0, 12)
        if (head.size < 12 || String(head, 0, 4, Charsets.ISO_8859_1) != "RIFF" || String(head, 8, 4, Charsets.ISO_8859_1) != "WEBP") return emptyList()
        val out = ArrayList<String>()
        var pos = 12L
        for (i in 0 until 64) {
            val header = src.read(pos, 8)
            if (header.size < 8) break
            val type = String(header, 0, 4, Charsets.ISO_8859_1)
            val size = ByteBuffer.wrap(header, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            if ((type == "EXIF" || type == "XMP ") && size in 1..MAX_CHUNK) {
                val data = src.read(pos + 8, size.toInt())
                try {
                    if (type == "XMP ") {
                        out += XmpText.extract(String(data, Charsets.UTF_8)).split('\n')
                    } else {
                        val tiff = if (data.size > 6 && String(data, 0, 4, Charsets.ISO_8859_1) == "Exif") data.copyOfRange(6, data.size) else data
                        out += TiffText.read(tiff)
                    }
                } catch (e: Exception) {
                    // an unreadable block is "no text"
                }
            }
            pos += 8 + size + (size and 1L)
        }
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }
}
