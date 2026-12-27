package org.fossify.gallery.remote

import org.fossify.gallery.search.ByteSource

/** A file on the server read with range requests; the size is only asked for when a reader needs it. */
class RemoteSource(private val client: WebDavClient, private val davPath: String) : ByteSource {
    override val length: Long by lazy { client.stat(davPath)?.size ?: -1L }

    override fun read(offset: Long, count: Int): ByteArray {
        if (count <= 0) return ByteArray(0)
        return try {
            client.readRange(davPath, offset, count)
        } catch (e: DavException) {
            if (e.code == 416) ByteArray(0) else throw e // asked for bytes behind the end of the file
        }
    }
}
