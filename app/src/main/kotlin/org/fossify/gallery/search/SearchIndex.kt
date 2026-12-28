package org.fossify.gallery.search

import android.content.Context
import android.os.Process
import android.os.SystemClock
import androidx.exifinterface.media.ExifInterface
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.remote.RemoteLog
import org.fossify.gallery.remote.RemotePath
import java.io.File
import java.util.Locale

/** Looks words up in the stored descriptions (inside the database) and keeps them current for photos on the device. */
object SearchIndex {
    private const val BATCH = 200
    private const val RERUN_MS = 120_000L
    private val LOCAL_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif")

    /** Photos whose description contains one word, with their names so that the copy on the other side can be found too. */
    internal class WordHits(val paths: Set<String>, val remote: Set<String>, val local: Set<String>)

    class DescriptionMatcher internal constructor(private val hits: Map<String, WordHits>) {
        /** True if the photo, or its copy on the other side (device / server, same name), has the word in its description. */
        fun matches(token: MediaSearch.Token, path: String, name: String): Boolean {
            val h = hits[token.text] ?: return false
            if (path in h.paths) return true
            return name.lowercase(Locale.ROOT) in (if (RemotePath.isRemote(path)) h.local else h.remote)
        }
    }

    /** Blocking: call from a background thread. */
    fun matcher(context: Context, query: MediaSearch.Query): DescriptionMatcher {
        val dao = GalleryDatabase.getInstance(context.applicationContext).MediaTextDao()
        val hits = HashMap<String, WordHits>()
        for (token in query.tokens) {
            if (hits.containsKey(token.text)) continue
            val rows = dao.hits(token.text, token.alt ?: token.text)
            val remote = HashSet<String>()
            val local = HashSet<String>()
            for (r in rows) (if (RemotePath.isRemote(r.path)) remote else local).add(r.name.lowercase(Locale.ROOT))
            hits[token.text] = WordHits(rows.mapTo(HashSet()) { it.path }, remote, local)
        }
        return DescriptionMatcher(hits)
    }

    /** Where a photo lives, as words to search: the folder path on the server, or the folder name on the device. */
    fun placeOf(path: String): String =
        if (RemotePath.isRemote(path)) RemotePath.davPath(RemotePath.parent(path)) else path.substringBeforeLast('/', "").substringAfterLast('/')

    @Volatile private var indexing = false
    @Volatile private var lastRun = -RERUN_MS - 1

    /** Reads descriptions of local photos that have none stored yet (or changed since), a few hundred at a time. */
    fun scheduleLocalIndexing(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (indexing || now - lastRun < RERUN_MS) return
        indexing = true
        lastRun = now
        val app = context.applicationContext
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                val dao = GalleryDatabase.getInstance(app).MediaTextDao()
                var previousFirst: String? = null
                while (true) {
                    val batch = dao.localToIndex(BATCH)
                    if (batch.isEmpty() || batch.first().path == previousFirst) break
                    previousFirst = batch.first().path
                    dao.upsertAll(batch.map { MediaText.of(it.path, readLocal(it.path), "${it.size}:${it.modified}") })
                }
            } catch (e: Exception) {
                RemoteLog.e("search index", e)
            } finally {
                indexing = false
            }
        }.start()
    }

    private fun readLocal(path: String): String {
        val extension = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (extension !in LOCAL_EXTENSIONS) return ""
        val parts = LinkedHashSet<String>()
        try {
            DescriptionText.fromExif(ExifInterface(path)).split('\n').mapNotNull(DescriptionText::clean).forEach(parts::add)
        } catch (e: Exception) {
            // no readable EXIF: the XMP packet below may still be there
        }
        when (extension) {
            "jpg", "jpeg", "png", "webp" -> parts += ImageText.read(FileSource(File(path)), extension).split('\n')
            else -> XmpSniffer.fromFile(File(path))?.let { parts += XmpText.extract(it).split('\n') }
        }
        return DescriptionText.join(parts)
    }
}
