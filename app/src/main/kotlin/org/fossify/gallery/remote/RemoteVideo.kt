package org.fossify.gallery.remote

import android.content.Context
import android.media.MediaDataSource
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.io.IOException

/**
 * Streams a remote video through ExoPlayer: authenticated HTTP range requests straight against the WebDAV URL,
 * so seeking works and nothing is downloaded up front. Replaces the File/Content data source in
 * VideoFragment.initExoPlayer() for remote paths.
 */
fun buildRemoteMediaSource(context: Context, client: WebDavClient, path: String): MediaSource {
    val http = OkHttpDataSource.Factory(client.okHttp)
        .setDefaultRequestProperties(mapOf("Authorization" to client.authHeader))
    val url = client.url(RemotePath.davPath(path)).toString()
    return ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context, http))
        .createMediaSource(MediaItem.fromUri(url))
}

/**
 * Lets MediaMetadataRetriever read a remote video through range requests (used for video thumbnails), with a
 * one-block read-ahead because the retriever issues many tiny reads.
 */
class RangeMediaDataSource(private val client: WebDavClient, private val davPath: String) : MediaDataSource() {
    private val total: Long by lazy { client.stat(davPath)?.size ?: -1L }
    private var blockStart = -1L
    private var block = ByteArray(0)

    override fun getSize() = total

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (total < 0 || position >= total) return -1
        if (position < blockStart || position + size > blockStart + block.size) fetch(position)
        val rel = (position - blockStart).toInt()
        val n = minOf(size, block.size - rel)
        if (n <= 0) return -1
        System.arraycopy(block, rel, buffer, offset, n)
        return n
    }

    private fun fetch(position: Long) {
        val len = minOf(BLOCK.toLong(), total - position).toInt()
        client.get(davPath, position until position + len).use { resp ->
            // A server that ignores Range answers 200 with the whole file; that is only usable from byte 0.
            if (resp.code != 206 && position != 0L) throw IOException("Server does not support range requests")
            val data = ByteArray(len)
            var read = 0
            val input = resp.body.byteStream()
            while (read < len) {
                val r = input.read(data, read, len - read)
                if (r < 0) break
                read += r
            }
            block = if (read == len) data else data.copyOf(read)
            blockStart = position
        }
    }

    override fun close() = Unit

    private companion object {
        const val BLOCK = 512 * 1024
    }
}
