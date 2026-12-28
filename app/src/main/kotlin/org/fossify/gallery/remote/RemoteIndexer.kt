package org.fossify.gallery.remote

import org.fossify.gallery.R
import org.fossify.gallery.search.DescriptionText
import org.fossify.gallery.search.HeadCachedSource
import org.fossify.gallery.search.ImageText
import org.fossify.gallery.search.MediaText
import org.fossify.gallery.search.XmpSniffer
import org.fossify.gallery.search.XmpText
import android.content.Context
import androidx.exifinterface.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.ConnectivityManager
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.LOCATION_REMOTE
import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_IMAGES
import org.fossify.gallery.helpers.TYPE_RAWS
import org.fossify.gallery.helpers.TYPE_SVGS
import org.fossify.gallery.helpers.TYPE_VIDEOS
import org.fossify.gallery.models.Directory
import org.fossify.gallery.models.Medium
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Mirrors a WebDAV tree into the `media` / `directories` tables so remote folders show up as albums. */
class RemoteIndexer(private val context: Context, private val account: RemoteAccount, private val client: WebDavClient) {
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
                modified = entry.modified, taken = old?.taken ?: entry.created.takeIf { it > 0 } ?: entry.modified,
                size = entry.size, type = type,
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
                sortValue = "", // filled at sort time (getSortedDirectories): it depends on the current sort mode
            )
        )
    }

    private fun displayName(dirPath: String): String =
        nameFor(dirPath, account.roots, context.config.groupDirectSubfolders)

    private fun removeDirectory(dirPath: String) {
        mediaDao.getMediaFromPath(dirPath).forEach {
            mediaDao.deleteMediumPath(it.path)
            metaDao.delete(it.path)
        }
        dirDao.deleteDirPath(dirPath)
    }

    private var skipped = 0
    private var meteredBudget = METERED_BUDGET

    fun enrichExif(limit: Int = 64): Int {
        val metered = isMetered()
        if (metered && meteredBudget <= 0) return 0
        val todo = metaDao.getUnchecked(limit, skipped)
        if (todo.isEmpty()) return 0

        val pool = Executors.newFixedThreadPool(PARALLEL)
        val results = try {
            todo.map { meta -> pool.submit(Callable { readMeta(meta) }) }.map { it.get() }
        } finally {
            pool.shutdown()
        }

        todo.zip(results).filter { !it.second.ok }.groupBy { it.second.error }.forEach { (error, items) ->
            RemoteLog.e("meta ${items.size}x $error, e.g. ${RemotePath.davPath(items.first().first.path)}")
        }
        if (results.all { !it.ok }) {
            RemoteLog.e("enrich stopped: the whole batch failed, will retry on the next sync")
            return 0
        }

        db.runInTransaction {
            for ((meta, r) in todo.zip(results)) {
                if (!r.ok) {
                    skipped++
                    continue
                }
                // server creation / modification dates change when a tool rewrites the file; only real photo dates replace the stored one
                r.taken?.takeIf { r.source == SOURCE_EXIF || r.source == SOURCE_NAME }?.let { mediaDao.updateFavoriteDateTaken(meta.path, it) }
                metaDao.insert(
                    meta.copy(exifChecked = true, latitude = r.lat, longitude = r.lon, dateSource = r.source)
                )
                db.MediaTextDao().upsert(MediaText.of(meta.path, r.text.orEmpty(), ""))
            }
        }
        if (metered) meteredBudget -= todo.size
        RemoteSyncService.progress(context, context.getString(R.string.remote_sync_reading_dates, metaDao.countUnchecked()))
        todo.map { RemotePath.parent(it.path) }.distinct().forEach(::refreshDirectory)
        return todo.size
    }

    private class MetaResult(
        val ok: Boolean,
        val taken: Long? = null,
        val lat: Double? = null,
        val lon: Double? = null,
        val source: Int = SOURCE_MODIFIED,
        val error: String? = null,
        val text: String? = null,
    )

    private fun readMeta(meta: RemoteMeta): MetaResult {
        val name = RemotePath.name(meta.path)
        val davPath = RemotePath.davPath(meta.path)
        return try {
            var taken: Long? = null
            var lat: Double? = null
            var lon: Double? = null
            var text: String? = null
            when (typeOf(name)) {
                TYPE_IMAGES -> {
                    try { // an unreadable EXIF block is "no EXIF", not a reason to retry forever
                        // the start of the file is fetched once and used for the dates and for the text
                        val source = HeadCachedSource(RemoteSource(client, davPath), JpegExif.HEAD)
                        val exif = if (isHeic(name)) HeicExif.read(client, davPath) else JpegExif.read(source)
                        if (exif != null) {
                            taken = exif.dateTimeOriginal ?: exif.dateTimeDigitized ?: exif.dateTime
                            exif.latLong?.let { lat = it[0]; lon = it[1] }
                            text = DescriptionText.fromExif(exif)
                        }
                        when (val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
                            "jpg", "jpeg", "png", "webp" -> text = DescriptionText.join(listOfNotNull(text, ImageText.read(source, ext)))
                            else -> text = withSniffedXmp(davPath, text)
                        }
                    } catch (e: Exception) {
                        if (e is DavException || e is java.net.SocketException || e is java.net.UnknownHostException ||
                            e is java.net.SocketTimeoutException || e is javax.net.ssl.SSLException
                        ) {
                            throw e
                        }
                    }
                }
                TYPE_VIDEOS -> taken = readVideoDate(davPath)
            }
            val exifDate = taken?.takeIf { plausible(it) }
            val nameDate = if (exifDate == null) dateFromName(name) else null
            val creation = if (exifDate == null && nameDate == null) creationDate(davPath) else null
            when {
                exifDate != null -> MetaResult(true, exifDate, lat, lon, SOURCE_EXIF, text = text)
                nameDate != null -> MetaResult(true, nameDate, lat, lon, SOURCE_NAME, text = text)
                creation != null -> MetaResult(true, creation, lat, lon, SOURCE_CREATION, text = text)
                else -> MetaResult(true, null, lat, lon, SOURCE_MODIFIED, text = text)
            }
        } catch (e: DavException) {
            MetaResult(ok = e.code in 400..499, error = "HTTP ${e.code}")
        } catch (e: Exception) {
            MetaResult(false, error = "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** HEIC, AVIF and the like: the XMP packet sits at the start or the end of the file, so read both ends. */
    private fun withSniffedXmp(davPath: String, text: String?): String? {
        val size = client.stat(davPath)?.size ?: return text
        val chunk = XmpSniffer.CHUNK
        var xmp = XmpSniffer.find(client.readRange(davPath, 0, minOf(size, chunk.toLong()).toInt()))
        if (xmp == null && size > chunk) {
            val tailStart = maxOf(chunk.toLong(), size - chunk)
            xmp = XmpSniffer.find(client.readRange(davPath, tailStart, (size - tailStart).toInt()))
        }
        if (xmp == null) return text
        return DescriptionText.join(listOfNotNull(text, XmpText.extract(xmp)))
    }

    private fun isMetered(): Boolean = try {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    } catch (e: Exception) {
        false // cannot tell: do not block reading
    }

    /** Only asks the server when it has shown that it knows creation dates; otherwise it would be a wasted request. */
    private fun creationDate(davPath: String): Long? {
        if (!client.sawCreationDate) return null
        return client.stat(davPath)?.created?.takeIf { it > 0 && plausible(it) }
    }

    private fun readVideoDate(davPath: String): Long? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(RangeMediaDataSource(client, davPath))
            val raw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE) ?: return null
            SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(raw.take(15))?.time
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }

    companion object {
        private const val PARALLEL = 6
        private const val METERED_BUDGET = 200

        private val NAME_DATE = Regex("""(?<!\d)((?:19|20)\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\d|3[01])(?!\d)""")
        private val EPOCH_MS = Regex("""(?<!\d)1\d{12}(?!\d)""")
        private val NAME_TIME = Regex("""^[T_\- ]?([01]\d|2[0-3])([0-5]\d)([0-5]\d)(?!\d)""")

        private fun plausible(millis: Long): Boolean =
            millis > 631152000000L && millis < System.currentTimeMillis() + 86_400_000L // 1990 .. tomorrow

        fun dateFromName(name: String): Long? {
            // 13 digits = Unix time in milliseconds (aviary-image-1562009446869.png, 1433179261501.jpg)
            val m = NAME_DATE.find(name)
                ?: return EPOCH_MS.find(name)?.value?.toLongOrNull()?.takeIf { plausible(it) }
            val (y, mo, d) = m.destructured
            val time = NAME_TIME.find(name.substring(m.range.last + 1))
            val cal = Calendar.getInstance().apply {
                clear()
                set(y.toInt(), mo.toInt() - 1, d.toInt(), 12, 0, 0)
                if (time != null) {
                    val (h, mi, s) = time.destructured
                    set(Calendar.HOUR_OF_DAY, h.toInt())
                    set(Calendar.MINUTE, mi.toInt())
                    set(Calendar.SECOND, s.toInt())
                }
            }
            return cal.timeInMillis.takeIf { plausible(it) }
        }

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


        private val IMAGES = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "avif", "bmp", "jxl")
        private val RAWS = setOf("dng", "cr2", "cr3", "nef", "arw", "orf", "rw2", "raf")
        private val VIDEOS = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp", "avi")

        fun isHeic(name: String) = name.substringAfterLast('.', "").lowercase() in setOf("heic", "heif")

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
