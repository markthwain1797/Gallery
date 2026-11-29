package org.fossify.gallery.remote

import android.content.Context
import androidx.exifinterface.media.ExifInterface
import android.net.ConnectivityManager
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.getDirectorySortingValue
import org.fossify.gallery.helpers.LOCATION_REMOTE
import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_IMAGES
import org.fossify.gallery.helpers.TYPE_RAWS
import org.fossify.gallery.helpers.TYPE_SVGS
import org.fossify.gallery.helpers.TYPE_VIDEOS
import org.fossify.gallery.models.Directory
import org.fossify.gallery.models.Medium
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Mirrors a WebDAV tree into the app's own `media` / `directories` tables, so the existing UI (which reads
 * those tables) shows remote folders as albums with no special casing. Blocking - run on a background thread.
 *
 * Sync is incremental: a file is only touched again when its etag changed. Date taken and GPS are filled in by
 * [enrichExif] afterwards, from the first 64 KB of each file, so the first sync is fast even for huge libraries.
 */
class RemoteIndexer(private val context: Context, private val account: RemoteAccount, private val client: WebDavClient) {
    // Always fetched fresh: the app closes and re-opens the database when activities are destroyed
    private val db get() = GalleryDatabase.getInstance(context.applicationContext)
    private val mediaDao get() = db.MediumDao()
    private val dirDao get() = db.DirectoryDao()
    private val metaDao get() = db.RemoteMetaDao()

    /** @return directories that changed (so the UI knows what to refresh) */
    fun sync(): List<String> {
        val changed = ArrayList<String>()
        knownDirs = dirDao.getAll().mapTo(HashSet()) { it.path }
        val queue = ArrayDeque(account.roots.map { "/" + it.trim('/') })
        val seen = HashSet<String>()
        while (queue.isNotEmpty()) {
            val dir = queue.removeFirst()
            if (!seen.add(dir)) continue
            val entries = try {
                client.list(dir)
            } catch (e: DavException) {
                if (e.code == 404) { removeDirectory(RemotePath.build(account.id, dir)); continue } else throw e
            }
            entries.filter { it.isDir && !RemotePath.isHidden(it.name) }.forEach { queue.addLast(it.path) }
            if (syncDirectory(dir, entries.filter { !it.isDir })) changed += RemotePath.build(account.id, dir)
        }
        return changed
    }

    /** Re-syncs one folder only (no recursion) - used after an edit, move or delete. */
    fun syncSingle(dir: String) {
        val entries = try {
            client.list(dir)
        } catch (e: DavException) {
            if (e.code == 404) return removeDirectory(RemotePath.build(account.id, dir)) else throw e
        }
        syncDirectory(dir, entries.filter { !it.isDir })
        refreshDirectoryRow(dir)
    }

    private var knownDirs: Set<String> = emptySet()

    private fun syncDirectory(dir: String, files: List<DavEntry>): Boolean {
        val dirPath = RemotePath.build(account.id, dir)
        val known = mediaDao.getMediaFromPath(dirPath).associateBy { it.path }
        val metas = metaDao.getByParent(dirPath).associateBy { it.path }

        val remote = files
            .filter { !RemotePath.isHidden(it.name) }
            .mapNotNull { e -> typeOf(e.name)?.let { e to it } }
        val remotePaths = remote.mapTo(HashSet()) { RemotePath.build(account.id, it.first.path) }

        var changed = false
        val upserts = ArrayList<Medium>()
        val newMetas = ArrayList<RemoteMeta>()
        for ((entry, type) in remote) {
            val path = RemotePath.build(account.id, entry.path)
            val etag = entry.etag ?: "${entry.modified}-${entry.size}" // servers without etags: fall back
            val old = known[path]
            if (old != null && metas[path]?.etag == etag) continue
            changed = true
            upserts += Medium(
                id = null, name = entry.name, path = path, parentPath = dirPath,
                modified = entry.modified, taken = entry.modified, size = entry.size, type = type,
                videoDuration = 0, isFavorite = old?.isFavorite ?: false, deletedTS = 0L, mediaStoreId = 0L,
            )
            newMetas += RemoteMeta(metas[path]?.id, path, dirPath, etag, false, null, null)
        }
        val gone = known.keys.filter { it !in remotePaths }
        if (gone.isNotEmpty()) changed = true

        // one transaction per folder: thousands of single inserts would be very slow
        db.runInTransaction {
            if (upserts.isNotEmpty()) mediaDao.insertAll(upserts)
            newMetas.forEach { metaDao.insert(it) }
            gone.forEach {
                mediaDao.deleteMediumPath(it)
                metaDao.delete(it)
            }
        }

        // also rebuild the folder row when it went missing although nothing changed on the server
        if (changed || (remote.isNotEmpty() && dirPath !in knownDirs)) {
            refreshDirectoryRow(dir)
            changed = true
        }
        return changed
    }

    /** Recomputes the album row from the media table. Removes the album when it has no media left. */
    fun refreshDirectory(dirPath: String) = refreshDirectoryRow(RemotePath.davPath(dirPath))

    private fun refreshDirectoryRow(dir: String) {
        val dirPath = RemotePath.build(account.id, dir)
        val media = mediaDao.getMediaFromPath(dirPath)
        if (media.isEmpty()) return removeDirectory(dirPath)
        val newest = media.maxByOrNull { it.taken }!!
        val name = displayName(dirPath)
        val size = media.sumOf { it.size }
        dirDao.insert(
            Directory(
                id = null, path = dirPath, tmb = newest.path, name = name,
                mediaCnt = media.size, modified = media.maxOf { it.modified }, taken = newest.taken,
                size = size, location = LOCATION_REMOTE,
                types = media.fold(0) { acc, m -> acc or m.type },
                sortValue = context.getDirectorySortingValue(ArrayList(media), dirPath, name, size, media.size),
            )
        )
    }

    /**
     * With "group direct subfolders" on, the app shows a folder hierarchy and the last path segment is enough.
     * Flat view needs the whole path, otherwise "2024/cars" and "2025/cars" would both read "cars".
     */
    private fun displayName(dirPath: String): String =
        nameFor(dirPath, account.roots, context.config.groupDirectSubfolders)

    private fun removeDirectory(dirPath: String) {
        mediaDao.getMediaFromPath(dirPath).forEach {
            mediaDao.deleteMediumPath(it.path)
            metaDao.delete(it.path)
        }
        dirDao.deleteDirPath(dirPath)
    }

    /**
     * Reads date taken and GPS for up to [limit] not-yet-checked images via a ranged GET of the first 64 KB
     * (the EXIF block of JPEG/HEIC/WebP lives there). Videos and unreadable files are marked checked.
     * @return how many files were processed; call again until it returns 0.
     */
    fun enrichExif(limit: Int = 50): Int {
        // 64 KB per file adds up over a big library: only do it on unmetered networks (Wi-Fi)
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (cm.isActiveNetworkMetered) return 0
        val todo = metaDao.getUnchecked(limit)
        for (meta in todo) {
            var taken: Long? = null
            var lat: Double? = null
            var lon: Double? = null
            if (typeOf(meta.path) == TYPE_IMAGES) {
                runCatching {
                    client.get(RemotePath.davPath(meta.path), 0L..EXIF_HEAD_BYTES).use { resp ->
                        val exif = ExifInterface(resp.body.byteStream())
                        taken = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.let(::parseExifDate)
                        exif.latLong?.let { lat = it[0]; lon = it[1] }
                    }
                }
            }
            taken?.let { mediaDao.updateFavoriteDateTaken(meta.path, it) } // despite the name: sets date_taken
            metaDao.insert(meta.copy(exifChecked = true, latitude = lat, longitude = lon))
        }
        todo.map { RemotePath.parent(it.path) }.distinct().forEach(::refreshDirectory)
        return todo.size
    }

    private fun parseExifDate(s: String): Long? = runCatching {
        SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(s.trim())?.time
    }.getOrNull()

    companion object {
        /**
         * Album name. Grouped view: last path segment. Flat view: path relative to the configured root folder
         * (root "/Fotos" -> "Fotos", "/Fotos/2024/cars" -> "2024/cars"), so "2024/cars" and "2025/cars" differ.
         */
        fun nameFor(dirPath: String, roots: List<String>, grouped: Boolean): String {
            if (grouped) return RemotePath.name(dirPath)
            val dav = RemotePath.davPath(dirPath).trim('/')
            val root = roots.map { it.trim('/') }
                .filter { it.isNotEmpty() && (dav == it || dav.startsWith("$it/")) }
                .maxByOrNull { it.length }
            return when {
                root == null -> dav
                dav == root -> root.substringAfterLast('/')
                else -> dav.removePrefix("$root/")
            }
        }

        /** Re-applies folder naming after the grouping setting changed. @return number of renamed folders */
        fun renameAll(context: Context): Int {
            val app = context.applicationContext
            val dirDao = GalleryDatabase.getInstance(app).DirectoryDao()
            val grouped = app.config.groupDirectSubfolders
            val rootsByAccount = RemoteAccountStore(app).all().associate { it.id to it.roots }
            var n = 0
            dirDao.getAll().filter { RemotePath.isRemote(it.path) }.forEach { dir ->
                val roots = rootsByAccount[RemotePath.accountId(dir.path)].orEmpty()
                val wanted = nameFor(dir.path, roots, grouped)
                if (dir.name != wanted) {
                    dirDao.insert(dir.copy(name = wanted, sortValue = ""))
                    n++
                }
            }
            return n
        }

        /** Drops every indexed row of an account (after the account was removed). */
        fun purge(context: Context, accountId: String) {
            val db = GalleryDatabase.getInstance(context.applicationContext)
            db.DirectoryDao().getAll().filter { RemotePath.isRemote(it.path) && RemotePath.accountId(it.path) == accountId }
                .forEach { dir ->
                    db.MediumDao().getMediaFromPath(dir.path).forEach {
                        db.MediumDao().deleteMediumPath(it.path)
                        db.RemoteMetaDao().delete(it.path)
                    }
                    db.DirectoryDao().deleteDirPath(dir.path)
                }
        }

        private const val EXIF_HEAD_BYTES = 64L * 1024 - 1

        private val IMAGES = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "bmp", "jxl")
        private val RAWS = setOf("dng", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf")
        private val VIDEOS = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp", "avi")

        /** @return one of the TYPE_* constants, or null for files that are not media */
        fun typeOf(name: String): Int? = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            in IMAGES -> TYPE_IMAGES
            "gif" -> TYPE_GIFS
            "svg" -> TYPE_SVGS
            in RAWS -> TYPE_RAWS
            in VIDEOS -> TYPE_VIDEOS
            else -> null
        }
    }
}
