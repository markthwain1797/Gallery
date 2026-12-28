package org.fossify.gallery.search

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import org.fossify.gallery.remote.RemoteLog
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer

/** Reads an image behind a file or content URI with random access. */
class UriSource(context: Context, uri: Uri) : ByteSource, Closeable {
    private val descriptor: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: error("cannot open $uri")
    private val channel = FileInputStream(descriptor.fileDescriptor).channel

    override val length: Long get() = descriptor.statSize

    override fun read(offset: Long, count: Int): ByteArray {
        if (count <= 0 || offset >= length) return ByteArray(0)
        val buf = ByteBuffer.allocate(minOf(count.toLong(), length - offset).toInt())
        var position = offset
        while (buf.hasRemaining()) {
            val n = channel.read(buf, position)
            if (n <= 0) break
            position += n
        }
        return buf.array().copyOf(buf.position())
    }

    override fun close() = descriptor.close()
}

/** The editor keeps the XMP of the image it saves over: [capture] before the file is overwritten, [restore] after. */
object XmpCarryIo {
    private const val MAX_IMAGE_BYTES = 64 * 1024 * 1024

    fun capture(context: Context, uri: Uri): XmpCarry.Data? = try {
        UriSource(context, uri).use { source -> XmpCarry.capture(source) }
    } catch (e: Exception) {
        RemoteLog.e("xmp capture", e)
        null
    }

    fun restore(context: Context, uri: Uri, data: XmpCarry.Data?) {
        if (data == null) return
        try {
            val image = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return
            if (image.size > MAX_IMAGE_BYTES) return
            val result = XmpCarry.insertBest(image, data) ?: return
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(result) }
        } catch (e: Exception) {
            RemoteLog.e("xmp restore", e)
        }
    }
}
