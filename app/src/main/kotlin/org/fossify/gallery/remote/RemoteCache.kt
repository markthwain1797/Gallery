package org.fossify.gallery.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import java.io.File
import java.security.MessageDigest

/**
 * Two bounded on-disk caches, both keyed by path + etag so an edit on the server (new etag) invalidates them:
 *  - thumbnails: ~512px WebP, what the grid shows
 *  - originals: full files, what the viewer / editor / video thumbnailer need as a local File
 * Plain WebDAV has no preview endpoint, so the first thumbnail of a file costs one full download - which is
 * why [RemoteIndexer.enrichExif] and thumbnail generation are meant to run in the background on Wi-Fi.
 */
class RemoteCache(context: Context) {
    private val thumbDir = File(context.cacheDir, "remote_thumbs").apply { mkdirs() }
    private val originalDir = File(context.cacheDir, "remote_originals").apply { mkdirs() }

    fun thumbnail(client: WebDavClient, path: String, etag: String?): File? {
        val out = File(thumbDir, key(path, etag) + ".webp")
        if (out.exists()) return out.also { it.setLastModified(System.currentTimeMillis()) }

        // Reuse a cached original if there is one, otherwise download to a throw-away temp file so that
        // browsing thousands of thumbnails does not fill the originals cache.
        val cached = originalFile(path, etag).takeIf { it.exists() }
        val src = cached ?: File(thumbDir, key(path, etag) + ".tmp")
        return try {
            if (cached == null) client.download(RemotePath.davPath(path), src)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(src.path, bounds)
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
            val bmp = BitmapFactory.decodeFile(src.path, opts) ?: return null
            out.outputStream().use { bmp.compress(webp(), 80, it) }
            bmp.recycle()
            trim(thumbDir, MAX_THUMB_BYTES)
            out
        } catch (e: Exception) {
            null
        } finally {
            if (cached == null) src.delete()
        }
    }

    /** Poster frame of a remote video, read through range requests - the video itself is never downloaded. */
    fun videoThumbnail(client: WebDavClient, path: String, etag: String?): File? {
        val out = File(thumbDir, key(path, etag) + ".webp")
        if (out.exists()) return out.also { it.setLastModified(System.currentTimeMillis()) }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(RangeMediaDataSource(client, RemotePath.davPath(path)))
            val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(-1L) ?: return null
            val scale = THUMB_PX.toFloat() / minOf(frame.width, frame.height)
            val bmp = if (scale < 1f) {
                Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true)
            } else {
                frame
            }
            out.outputStream().use { bmp.compress(webp(), 80, it) }
            trim(thumbDir, MAX_THUMB_BYTES)
            out
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    /** Local copy of the remote file (downloaded on demand, kept in an LRU cache). Blocking. */
    fun original(client: WebDavClient, path: String, etag: String?): File? {
        val dest = originalFile(path, etag)
        if (dest.exists()) return dest.also { it.setLastModified(System.currentTimeMillis()) }
        return runCatching {
            client.download(RemotePath.davPath(path), dest)
            trim(originalDir, MAX_ORIGINAL_BYTES)
            dest
        }.getOrNull()
    }

    /** The local copy if it is already cached, else null. Never touches the network. */
    fun cachedOriginal(path: String, etag: String?): File? = originalFile(path, etag).takeIf { it.exists() }

    private fun originalFile(path: String, etag: String?) =
        File(originalDir, key(path, etag) + "." + path.substringAfterLast('.', "bin"))

    fun forget(path: String) {
        val prefix = hash(path)
        (thumbDir.listFiles().orEmpty().toList() + originalDir.listFiles().orEmpty().toList())
            .filter { it.name.startsWith(prefix) }.forEach { it.delete() }
    }

    private fun key(path: String, etag: String?) = hash(path) + "-" + hash(etag ?: "none")

    private fun hash(s: String) =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    private fun sampleSize(w: Int, h: Int): Int {
        var s = 1
        while (minOf(w, h) / (s * 2) >= THUMB_PX) s *= 2
        return s
    }

    @Suppress("DEPRECATION")
    private fun webp() = if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

    /** LRU by last-modified; touched on every hit. */
    private fun trim(dir: File, maxBytes: Long) {
        val files = dir.listFiles()?.sortedBy { it.lastModified() }?.toMutableList() ?: return
        var total = files.sumOf { it.length() }
        while (total > maxBytes && files.isNotEmpty()) {
            val f = files.removeAt(0)
            total -= f.length()
            f.delete()
        }
    }

    private companion object {
        const val THUMB_PX = 512
        const val MAX_THUMB_BYTES = 400L * 1024 * 1024
        const val MAX_ORIGINAL_BYTES = 1500L * 1024 * 1024
    }
}
