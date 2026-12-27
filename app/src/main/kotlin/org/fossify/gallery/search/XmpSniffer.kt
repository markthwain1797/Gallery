package org.fossify.gallery.search

import java.io.File
import java.io.RandomAccessFile

/** Finds an XMP packet in raw bytes, whatever the image format (JPEG, PNG, WebP, HEIC, ...). */
object XmpSniffer {
    const val CHUNK = 256 * 1024
    private const val START = "<x:xmpmeta"
    private const val END = "</x:xmpmeta>"

    fun find(bytes: ByteArray): String? {
        val latin1 = String(bytes, Charsets.ISO_8859_1) // one char per byte, so indexes are byte offsets
        val start = latin1.indexOf(START)
        if (start < 0) return null
        val end = latin1.indexOf(END, start)
        if (end < 0) return null
        return String(bytes, start, end + END.length - start, Charsets.UTF_8)
    }

    /** The beginning and the end of a file: embedded metadata sits in one of the two. */
    fun fromFile(file: File): String? = try {
        RandomAccessFile(file, "r").use { f ->
            val length = f.length()
            val head = ByteArray(minOf(length, CHUNK.toLong()).toInt())
            f.readFully(head)
            find(head) ?: if (length > CHUNK) {
                val tailStart = maxOf(CHUNK.toLong(), length - CHUNK)
                val tail = ByteArray((length - tailStart).toInt())
                f.seek(tailStart)
                f.readFully(tail)
                find(tail)
            } else {
                null
            }
        }
    } catch (e: Exception) {
        null
    }
}
