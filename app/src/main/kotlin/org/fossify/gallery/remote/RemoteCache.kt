package org.fossify.gallery.remote

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Semaphore

/**
 * Two bounded on-disk caches, both keyed by path + etag so an edit on the server (new etag) invalidates them:
 *  - thumbnails: ~512px WebP, what the grid shows
 *  - originals: full files, what the viewer / editor need as a local File
 *
 * Plain WebDAV has no preview endpoint. Thumbnails are therefore produced in two steps of increasing cost:
 *  1. JPEGs usually carry a small embedded thumbnail in the first ~160 KB: one tiny ranged request.
 *  2. Otherwise the file is downloaded once and scaled down.
 */
class RemoteCache(context: Context) {
    private val thumbDir = File(context.cacheDir, "remote_thumbs").apply { mkdirs() }
    private val originalDir = File(context.cacheDir, "remote_originals").apply { mkdirs() }

    fun thumbnail(client: WebDavClient, path: String, etag: String?): File? {
        val out = File(thumbDir, key(path, etag) + ".webp")
        if (out.exists()) return out.also { it.setLastModified(System.currentTimeMillis()) }
        gate.acquire()
        try {
            // another request may have produced it while we were waiting for a slot
            if (out.exists()) return out
            val davPath = RemotePath.davPath(path)

            if (isJpeg(path)) {
                embeddedThumbnail(client, davPath)?.let { return save(it, out) }
            }

            // Reuse a cached original if there is one, otherwise download to a throw-away temp file so that
            // browsing thousands of thumbnails does not fill the originals cache.
            val cached = originalFile(path, etag).takeIf { it.exists() }
            val src = cached ?: File(thumbDir, key(path, etag) + ".tmp")
            try {
                if (cached == null) client.download(davPath, src)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(src.path, bounds)
                val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight) }
                val bmp = BitmapFactory.decodeFile(src.path, opts)
                    ?: return null.also { RemoteLog.e("thumb-decode $path: undecodable") }
                val exif = ExifInterface(src.path)
                return save(orient(bmp, exif.rotationDegrees, exif.isFlipped), out)
            } finally {
                if (cached == null) src.delete()
            }
        } catch (e: Exception) {
            RemoteLog.e("thumb $path", e)
            return null
        } finally {
            gate.release()
        }
    }

    /** Poster frame of a remote video, read through range requests - the video itself is never downloaded. */
    fun videoThumbnail(client: WebDavClient, path: String, etag: String?): File? {
        val out = File(thumbDir, key(path, etag) + ".webp")
        if (out.exists()) return out.also { it.setLastModified(System.currentTimeMillis()) }
        gate.acquire()
        val retriever = MediaMetadataRetriever()
        try {
            if (out.exists()) return out
            retriever.setDataSource(RangeMediaDataSource(client, RemotePath.davPath(path)))
            val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(-1L)
                ?: return null.also { RemoteLog.e("vthumb $path: no frame") }
            val scale = THUMB_PX.toFloat() / minOf(frame.width, frame.height)
            val bmp = if (scale < 1f) {
                Bitmap.createScaledBitmap(frame, (frame.width * scale).toInt(), (frame.height * scale).toInt(), true)
            } else {
                frame
            }
            return save(bmp, out)
        } catch (e: Exception) {
            RemoteLog.e("vthumb $path", e)
            return null
        } finally {
            retriever.release()
            gate.release()
        }
    }

    /** Local copy of the remote file (downloaded on demand, kept in an LRU cache). Blocking. */
    fun original(client: WebDavClient, path: String, etag: String?): File? {
        val dest = originalFile(path, etag)
        if (dest.exists()) return dest.also { it.setLastModified(System.currentTimeMillis()) }
        return try {
            client.download(RemotePath.davPath(path), dest)
            trim(originalDir, MAX_ORIGINAL_BYTES)
            dest
        } catch (e: Exception) {
            RemoteLog.e("download $path", e)
            null
        }
    }

    /** The local copy if it is already cached, else null. Never touches the network. */
    fun cachedOriginal(path: String, etag: String?): File? = originalFile(path, etag).takeIf { it.exists() }

    fun forget(path: String) {
        val prefix = hash(path)
        (thumbDir.listFiles().orEmpty().toList() + originalDir.listFiles().orEmpty().toList())
            .filter { it.name.startsWith(prefix) }.forEach { it.delete() }
    }

    // ---------- internals ----------

    private fun embeddedThumbnail(client: WebDavClient, davPath: String): Bitmap? = try {
        client.get(davPath, 0L until EMBEDDED_HEAD_BYTES).use { resp ->
            val exif = ExifInterface(resp.body.byteStream())
            val bmp = if (exif.hasThumbnail()) exif.thumbnailBitmap else null
            if (bmp == null || minOf(bmp.width, bmp.height) < MIN_EMBEDDED_PX) {
                null
            } else {
                orient(bmp, exif.rotationDegrees, exif.isFlipped)
            }
        }
    } catch (e: Exception) {
        null // not fatal: fall back to downloading the file
    }

    private fun save(bmp: Bitmap, out: File): File {
        val tmp = File(out.parentFile, out.name + ".w")
        tmp.outputStream().use { bmp.compress(webp(), 80, it) }
        if (!tmp.renameTo(out)) tmp.delete()
        trim(thumbDir, MAX_THUMB_BYTES)
        return out
    }

    private fun orient(bmp: Bitmap, degrees: Int, flipped: Boolean): Bitmap {
        if (degrees == 0 && !flipped) return bmp
        val m = Matrix().apply {
            if (flipped) postScale(-1f, 1f)
            postRotate(degrees.toFloat())
        }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    private fun isJpeg(path: String) = path.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg")

    private fun originalFile(path: String, etag: String?) =
        File(originalDir, key(path, etag) + "." + path.substringAfterLast('.', "bin"))

    private fun key(path: String, etag: String?) = hash(path) + "-" + hash(etag ?: "none")

    private fun hash(s: String) =
        MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    private fun sampleSize(w: Int, h: Int): Int {
        var s = 1
        while (minOf(w, h) / (s * 2) >= THUMB_PX) s *= 2
        return s
    }

    @Suppress("DEPRECATION")
    private fun webp() =
        if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

    /** LRU by last-modified; touched on every hit. In-flight temp files are left alone. */
    private fun trim(dir: File, maxBytes: Long) {
        // snapshot time and size first: other threads touch files while we sort, and a comparator that sees
        // changing values makes TimSort throw
        class Entry(val file: File, val time: Long, val size: Long)
        val entries = dir.listFiles()
            ?.filter { !it.name.endsWith(".part") && !it.name.endsWith(".tmp") && !it.name.endsWith(".w") }
            ?.map { Entry(it, it.lastModified(), it.length()) }
            ?.sortedBy { it.time }?.toMutableList() ?: return
        var total = entries.sumOf { it.size }
        while (total > maxBytes && entries.isNotEmpty()) {
            val e = entries.removeAt(0)
            total -= e.size
            e.file.delete()
        }
    }

    private companion object {
        const val THUMB_PX = 512
        const val EMBEDDED_HEAD_BYTES = 160L * 1024
        const val MIN_EMBEDDED_PX = 120
        const val MAX_THUMB_BYTES = 400L * 1024 * 1024
        const val MAX_ORIGINAL_BYTES = 1500L * 1024 * 1024

        /** At most 3 thumbnails are produced at a time; a grid screen would otherwise open dozens of downloads. */
        val gate = Semaphore(3)
    }
}
