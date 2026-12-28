package org.fossify.gallery.search

import java.io.File
import java.io.RandomAccessFile

/** Random access to the bytes of an image, on the device or on the server. */
interface ByteSource {
    /** Total size, or -1 when it is not known (asking may cost a request). */
    val length: Long

    /** Fewer bytes than asked at the end of the file; empty when [offset] is past the end. */
    fun read(offset: Long, count: Int): ByteArray
}

class ArraySource(private val bytes: ByteArray) : ByteSource {
    override val length: Long get() = bytes.size.toLong()

    override fun read(offset: Long, count: Int): ByteArray {
        if (offset >= bytes.size || count <= 0) return ByteArray(0)
        val from = offset.toInt()
        return bytes.copyOfRange(from, minOf(bytes.size, from + count))
    }
}

class FileSource(private val file: File) : ByteSource {
    override val length: Long get() = file.length()

    override fun read(offset: Long, count: Int): ByteArray {
        if (count <= 0 || offset >= file.length()) return ByteArray(0)
        RandomAccessFile(file, "r").use { f ->
            f.seek(offset)
            val buf = ByteArray(minOf(count.toLong(), file.length() - offset).toInt())
            f.readFully(buf)
            return buf
        }
    }
}

/** Reads the start of the file once; most image headers fit into it, which saves requests on the server. */
class HeadCachedSource(private val inner: ByteSource, private val headSize: Int = 64 * 1024) : ByteSource {
    private val head: ByteArray by lazy { inner.read(0, headSize) }

    override val length: Long get() = inner.length

    override fun read(offset: Long, count: Int): ByteArray {
        val end = offset + count
        return when {
            end <= head.size -> head.copyOfRange(offset.toInt(), end.toInt())
            head.size < headSize -> // the file ends inside the head: everything is known
                if (offset >= head.size) ByteArray(0) else head.copyOfRange(offset.toInt(), head.size)
            else -> inner.read(offset, count)
        }
    }
}
