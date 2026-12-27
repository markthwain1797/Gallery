package org.fossify.gallery.search

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Text fields of an EXIF block (TIFF structure): image description, user comment and the Windows XP fields. */
object TiffText {
    private const val IMAGE_DESCRIPTION = 0x010E
    private const val EXIF_IFD = 0x8769
    private const val USER_COMMENT = 0x9286
    private val XP_TAGS = setOf(0x9C9B, 0x9C9C, 0x9C9E, 0x9C9F) // title, comment, keywords, subject

    private class Entry(val tag: Int, val type: Int, val pos: Int, val size: Int)

    fun read(tiff: ByteArray): List<String> {
        if (tiff.size < 8) return emptyList()
        val order = when {
            tiff[0] == 'I'.code.toByte() && tiff[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            tiff[0] == 'M'.code.toByte() && tiff[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> return emptyList()
        }
        val buf = ByteBuffer.wrap(tiff).order(order)
        if ((buf.getShort(2).toInt() and 0xFFFF) != 42) return emptyList()
        val out = ArrayList<String>()
        var exifIfd = -1
        for (e in entries(buf, buf.getInt(4))) {
            when {
                e.tag == IMAGE_DESCRIPTION && e.type == 2 -> out += text(tiff, e)
                e.tag == EXIF_IFD && e.size >= 4 -> exifIfd = buf.getInt(e.pos)
                e.tag in XP_TAGS && e.type == 1 -> out += String(tiff, e.pos, e.size, Charsets.UTF_16LE).trimEnd('\u0000')
            }
        }
        if (exifIfd > 0) {
            for (e in entries(buf, exifIfd)) {
                if (e.tag == USER_COMMENT && e.type == 7) out += userComment(tiff, e, order)
            }
        }
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun entries(buf: ByteBuffer, ifd: Int): List<Entry> {
        val size = buf.limit()
        if (ifd < 8 || ifd + 2 > size) return emptyList()
        val n = minOf(buf.getShort(ifd).toInt() and 0xFFFF, 500)
        val out = ArrayList<Entry>()
        for (i in 0 until n) {
            val at = ifd + 2 + 12 * i
            if (at + 12 > size) break
            val tag = buf.getShort(at).toInt() and 0xFFFF
            val type = buf.getShort(at + 2).toInt() and 0xFFFF
            val count = buf.getInt(at + 4).toLong() and 0xFFFFFFFFL
            val unit = when (type) { 1, 2, 7 -> 1L; 3 -> 2L; 4 -> 4L; else -> continue }
            val bytes = count * unit
            val pos = if (bytes <= 4) at + 8L else buf.getInt(at + 8).toLong() and 0xFFFFFFFFL
            if (bytes > size || pos + bytes > size) continue
            out += Entry(tag, type, pos.toInt(), bytes.toInt())
        }
        return out
    }

    private fun text(tiff: ByteArray, e: Entry): String {
        val end = (e.pos until e.pos + e.size).firstOrNull { tiff[it] == 0.toByte() } ?: (e.pos + e.size)
        return String(tiff, e.pos, end - e.pos, Charsets.UTF_8)
    }

    private fun userComment(tiff: ByteArray, e: Entry, order: ByteOrder): String {
        if (e.size <= 8) return ""
        val prefix = String(tiff, e.pos, 8, Charsets.ISO_8859_1)
        val body = tiff.copyOfRange(e.pos + 8, e.pos + e.size)
        val decoded = when {
            prefix.startsWith("UNICODE") -> {
                val utf16 = if (body.size >= 2 && body[0] == 0xFE.toByte() && body[1] == 0xFF.toByte()) Charsets.UTF_16BE
                else if (body.size >= 2 && body[0] == 0xFF.toByte() && body[1] == 0xFE.toByte()) Charsets.UTF_16LE
                else if (order == ByteOrder.BIG_ENDIAN) Charsets.UTF_16BE else Charsets.UTF_16LE
                String(body, utf16)
            }
            else -> String(body, Charsets.UTF_8)
        }
        return decoded.replace("\uFEFF", "").trimEnd('\u0000')
    }
}
