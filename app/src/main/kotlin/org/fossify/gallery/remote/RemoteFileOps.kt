package org.fossify.gallery.remote

import android.content.Context
import androidx.exifinterface.media.ExifInterface
import org.fossify.gallery.databases.GalleryDatabase
import java.io.File

/**
 * Everything that changes remote files. All functions block: call them from a background thread.
 *
 * Edit flow (crop / rotate / EXIF): local original -> edit a copy -> [commitEdit] -> safe replace on the server
 * (etag check + temp upload + MOVE) -> refresh index and caches. If the file changed on the server in the
 * meantime a [DavConflictException] is thrown and nothing is overwritten.
 */
class RemoteFileOps(private val context: Context) {
    private val db get() = GalleryDatabase.getInstance(context.applicationContext)
    private val cache = RemoteCache(context)

    private fun client(path: String) =
        RemoteClients.forPath(context, path) ?: error("No account configured for $path")

    /** Local path of an already downloaded copy, or null (non-blocking; safe on the UI thread). */
    fun cachedPath(path: String): String? {
        val etag = knownEtags[path] ?: return null // filled by materialize(); no database access here
        return cache.cachedOriginal(path, etag.ifEmpty { null })?.path
    }

    /** Local file the editor / viewer can work on. */
    fun materialize(path: String): File? {
        val etag = db.RemoteMetaDao().get(path)?.etag
        knownEtags[path] = etag.orEmpty()
        return cache.original(client(path), path, etag)
    }

    /**
     * Uploads [edited] over the remote file that [path] points to.
     * @param edited the editor's output (same format as the original, e.g. a re-encoded JPEG)
     */
    fun commitEdit(path: String, edited: File, mimeType: String) {
        val c = client(path)
        val meta = db.RemoteMetaDao().get(path) ?: error("Not indexed: $path")
        c.replace(RemotePath.davPath(path), edited, mimeType, meta.etag)
        cache.forget(path)
        knownEtags.remove(path)
        reindex(path) // picks up the new etag, size and mtime from the server
    }

    /** Stores [edited] as [newName] in the folder of [path]. Never overwrites: throws DavConflictException if it exists. */
    fun saveAs(path: String, edited: File, mimeType: String, newName: String) {
        val c = client(path)
        val dir = RemotePath.davPath(RemotePath.parent(path))
        val target = "$dir/$newName"
        if (c.stat(target) != null) throw DavConflictException(target)
        val tmp = "$dir/.upload-${java.util.UUID.randomUUID()}.tmp"
        c.put(tmp, edited, mimeType)
        try {
            c.move(tmp, target, overwrite = false)
        } catch (e: Exception) {
            runCatching { c.delete(tmp) }
            throw e
        }
        reindex(path) // the new file appears in the same album
    }

    /** Rewrites EXIF fields of a remote JPEG without re-encoding pixels. [edit] mutates the local copy. */
    fun editExif(path: String, edit: (ExifInterface) -> Unit) {
        val local = materialize(path) ?: error("Cannot download $path")
        val work = File(local.parentFile, "edit-${local.name}")
        local.copyTo(work, overwrite = true)
        try {
            val exif = ExifInterface(work.path).also(edit)
            exif.saveAttributes()
            commitEdit(path, work, "image/jpeg")
        } finally {
            work.delete()
        }
    }

    /** Moves a file to another remote folder (same account: server-side MOVE, no data transfer). */
    fun move(path: String, targetDir: String) {
        require(RemotePath.accountId(path) == RemotePath.accountId(targetDir)) { "Cross-account move not supported" }
        val c = client(path)
        val newPath = RemotePath.build(RemotePath.accountId(targetDir), RemotePath.davPath(targetDir) + "/" + RemotePath.name(path))
        c.move(RemotePath.davPath(path), RemotePath.davPath(newPath), overwrite = false)
        cache.forget(path)
        db.RemoteMetaDao().delete(path)
        db.MediumDao().deleteMediumPath(path)
        listOf(RemotePath.parent(path), RemotePath.parent(newPath)).distinct().forEach(::reindexDirectory)
    }

    fun delete(path: String) {
        client(path).delete(RemotePath.davPath(path))
        cache.forget(path)
        db.RemoteMetaDao().delete(path)
        db.MediumDao().deleteMediumPath(path)
        reindexDirectory(RemotePath.parent(path))
    }

    private companion object {
        /** path -> etag of the copy in the originals cache; lets the UI thread find it without touching Room */
        val knownEtags = java.util.concurrent.ConcurrentHashMap<String, String>()
    }

    private fun reindex(path: String) = reindexDirectory(RemotePath.parent(path))

    /** Cheapest correct refresh: one PROPFIND on the folder, which picks up the new etag / size / mtime. */
    private fun reindexDirectory(dirPath: String) {
        val accountId = RemotePath.accountId(dirPath)
        val account = RemoteAccountStore(context).get(accountId) ?: return
        val dirOnly = account.copy(roots = listOf(RemotePath.davPath(dirPath)))
        RemoteIndexer(context, dirOnly, client(dirPath)).syncSingle(RemotePath.davPath(dirPath))
    }
}
