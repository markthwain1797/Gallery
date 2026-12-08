package org.fossify.gallery.remote

import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer

/**
 * EXIF of HEIC/HEIF files without downloading them. Their EXIF block usually sits after the image data, so the
 * first 64 KB (enough for JPEG) do not contain it. Instead: read the first 128 KB, find the `Exif` item in the
 * ISO-BMFF `meta` box (iinf = which item is Exif, iloc = where it is), then fetch just those bytes and wrap them
 * as a minimal JPEG so ExifInterface can parse them.
 */
object HeicExif {
    private const val HEAD = 128 * 1024

    fun read(client: WebDavClient, davPath: String): ExifInterface? {
        val head = client.get(davPath, 0L until HEAD.toLong()).use { it.body.bytes() }
        val (offset, length) = locateExif(head) ?: return null
        if (length <= 8 || length > 1_000_000) return null
        val item = client.get(davPath, offset until offset + length).use { it.body.bytes() }
        if (item.size < 8) return null
        // item = u32 offset of the TIFF header, then data; the TIFF header ("II*\0"/"MM\0*") follows that offset
        val tiffStart = 4 + ByteBuffer.wrap(item, 0, 4).int
        if (tiffStart < 4 || tiffStart >= item.size) return null
        val tiff = item.copyOfRange(tiffStart, item.size)
        val segmentLength = 2 + 6 + tiff.size
        if (segmentLength > 0xFFFF) return null
        val jpeg = ByteArray(2 + 2 + segmentLength + 2)
        var p = 0
        jpeg[p++] = 0xFF.toByte(); jpeg[p++] = 0xD8.toByte()
        jpeg[p++] = 0xFF.toByte(); jpeg[p++] = 0xE1.toByte()
        jpeg[p++] = (segmentLength shr 8).toByte(); jpeg[p++] = segmentLength.toByte()
        "Exif".toByteArray().forEach { jpeg[p++] = it }
        jpeg[p++] = 0; jpeg[p++] = 0
        tiff.copyInto(jpeg, p); p += tiff.size
        jpeg[p++] = 0xFF.toByte(); jpeg[p] = 0xD9.toByte()
        return ExifInterface(ByteArrayInputStream(jpeg))
    }

    private class Box(val type: String, val start: Int, val dataStart: Int, val end: Int)

    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var p = from
        while (p + 8 <= to) {
            var size = (ByteBuffer.wrap(b, p, 4).int.toLong() and 0xFFFFFFFFL)
            val type = String(b, p + 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) {
                if (p + 16 > to) break
                size = ByteBuffer.wrap(b, p + 8, 8).long
                header = 16
            } else if (size == 0L) {
                size = (to - p).toLong()
            }
            val end = p + size
            if (size < header || end > to.toLong()) break
            out += Box(type, p, p + header, end.toInt())
            p = end.toInt()
        }
        return out
    }

    /** @return absolute file offset and length of the Exif item, or null */
    private fun locateExif(b: ByteArray): Pair<Long, Long>? {
        val meta = boxes(b, 0, b.size).firstOrNull { it.type == "meta" } ?: return null
        val children = boxes(b, meta.dataStart + 4, meta.end) // meta is a "full box": 4 bytes version/flags
        val iinf = children.firstOrNull { it.type == "iinf" } ?: return null
        val iloc = children.firstOrNull { it.type == "iloc" } ?: return null
        val exifId = findExifItemId(b, iinf) ?: return null
        return findItemLocation(b, iloc, exifId)
    }

    private fun findExifItemId(b: ByteArray, iinf: Box): Int? {
        val buf = ByteBuffer.wrap(b)
        val version = b[iinf.dataStart].toInt()
        val first = iinf.dataStart + 4 + if (version == 0) 2 else 4 // version/flags + entry_count
        for (infe in boxes(b, first, iinf.end)) {
            if (infe.type != "infe") continue
            val v = b[infe.dataStart].toInt()
            if (v < 2) continue
            var q = infe.dataStart + 4
            val id: Int
            if (v == 2) {
                id = buf.getShort(q).toInt() and 0xFFFF
                q += 2
            } else {
                id = buf.getInt(q)
                q += 4
            }
            q += 2 // protection index
            if (q + 4 <= infe.end && String(b, q, 4, Charsets.ISO_8859_1) == "Exif") return id
        }
        return null
    }

    private fun findItemLocation(b: ByteArray, iloc: Box, wantedId: Int): Pair<Long, Long>? {
        val buf = ByteBuffer.wrap(b)
        var p = iloc.dataStart
        val version = b[p].toInt()
        p += 4
        val sizes1 = b[p++].toInt() and 0xFF
        val sizes2 = b[p++].toInt() and 0xFF
        val offsetSize = sizes1 shr 4
        val lengthSize = sizes1 and 0xF
        val baseOffsetSize = sizes2 shr 4
        val indexSize = if (version == 1 || version == 2) sizes2 and 0xF else 0

        fun uint(size: Int): Long {
            val v = when (size) {
                0 -> 0L
                4 -> buf.getInt(p).toLong() and 0xFFFFFFFFL
                8 -> buf.getLong(p)
                else -> return -1
            }
            p += size
            return v
        }

        val itemCount = if (version < 2) {
            (buf.getShort(p).toInt() and 0xFFFF).also { p += 2 }
        } else {
            buf.getInt(p).also { p += 4 }
        }
        repeat(itemCount) {
            val id = if (version < 2) (buf.getShort(p).toInt() and 0xFFFF).also { p += 2 } else buf.getInt(p).also { p += 4 }
            if (version == 1 || version == 2) p += 2 // construction method
            p += 2 // data reference index
            val base = uint(baseOffsetSize)
            val extents = buf.getShort(p).toInt() and 0xFFFF
            p += 2
            var firstOffset = -1L
            var total = 0L
            repeat(extents) { i ->
                if (indexSize > 0) p += indexSize
                val off = uint(offsetSize)
                val len = uint(lengthSize)
                if (i == 0) firstOffset = off
                total += len
            }
            if (id == wantedId && base >= 0 && firstOffset >= 0) return (base + firstOffset) to total
        }
        return null
    }
}
