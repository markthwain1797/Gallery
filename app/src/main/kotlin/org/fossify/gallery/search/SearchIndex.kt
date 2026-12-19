package org.fossify.gallery.search

import android.content.Context
import android.os.Process
import android.os.SystemClock
import androidx.exifinterface.media.ExifInterface
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.remote.RemoteLog
import org.fossify.gallery.remote.RemotePath
import java.util.Locale

/** Descriptions of all photos in memory for the search, plus a background job that reads them from local files. */
object SearchIndex {
    private const val TTL_MS = 15_000L
    private const val BATCH = 200
    private const val RERUN_MS = 120_000L
    private val LOCAL_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif")

    class Snapshot(private val byPath: Map<String, String>, private val byName: Map<String, List<TextRow>>, val loadedAt: Long) {
        /** Own text plus the text of the copy on the other side (device / server) with the same name and size. */
        fun descriptionOf(path: String, name: String, size: Long): String {
            val own = byPath[path]
            val remote = RemotePath.isRemote(path)
            val twins = byName[name.lowercase(Locale.ROOT)]?.filter {
                it.path != path && RemotePath.isRemote(it.path) != remote && (size <= 0 || it.size <= 0 || it.size == size)
            }
            if (own == null && twins.isNullOrEmpty()) return ""
            return buildString {
                own?.let(::append)
                twins?.forEach { append('\n').append(it.text) }
            }
        }
    }

    /** Where a photo lives, as words to search: the folder path on the server, or the folder name on the device. */
    fun placeOf(path: String): String =
        if (RemotePath.isRemote(path)) RemotePath.davPath(RemotePath.parent(path)) else path.substringBeforeLast('/', "").substringAfterLast('/')

    @Volatile private var cached: Snapshot? = null
    @Volatile private var indexing = false
    @Volatile private var lastRun = -RERUN_MS - 1

    /** Blocking: call from a background thread. */
    fun snapshot(context: Context): Snapshot {
        cached?.let { if (SystemClock.elapsedRealtime() - it.loadedAt < TTL_MS) return it }
        val rows = GalleryDatabase.getInstance(context.applicationContext).MediaTextDao().allTexts()
        val fresh = Snapshot(
            byPath = rows.associate { it.path to it.text },
            byName = rows.groupBy { it.name.lowercase(Locale.ROOT) },
            loadedAt = SystemClock.elapsedRealtime(),
        )
        cached = fresh
        return fresh
    }

    fun invalidate() {
        cached = null
    }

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
                var total = 0
                while (true) {
                    val batch = dao.localToIndex(BATCH)
                    if (batch.isEmpty() || batch.first().path == previousFirst) break
                    previousFirst = batch.first().path
                    dao.upsertAll(batch.map { MediaText(null, it.path, readLocal(it.path), "${it.size}:${it.modified}") })
                    total += batch.size
                }
                if (total > 0) invalidate()
            } catch (e: Exception) {
                RemoteLog.e("search index", e)
            } finally {
                indexing = false
            }
        }.start()
    }

    private fun readLocal(path: String): String {
        if (path.substringAfterLast('.', "").lowercase(Locale.ROOT) !in LOCAL_EXTENSIONS) return ""
        return try {
            DescriptionText.fromExif(ExifInterface(path))
        } catch (e: Exception) {
            ""
        }
    }
}
