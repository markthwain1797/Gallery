package org.fossify.gallery.remote

import android.content.Context
import android.net.ConnectivityManager
import android.os.Environment
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.extensions.config
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Uploads new local photos and videos to the server, replacing a nightly copy job. A file counts as already
 * uploaded when a file with the same name exists anywhere on the server (same rule as the cron script this
 * replaces), so photos that were filed into year folders are never uploaded again. Uploads go to a temp name
 * first and are moved into place, so a cut connection never leaves a half file; name clashes get " (1)", " (2)".
 * The file's modification time is sent along (X-OC-Mtime), servers that ignore it just stamp the upload time.
 */
class RemoteUploader(
    private val context: Context,
    private val account: RemoteAccount,
    private val client: WebDavClient,
) {
    /** @return number of uploaded files, or -1 if uploading is off or not allowed right now */
    fun run(progress: (String) -> Unit = {}): Int {
        val cfg = context.config
        if (!cfg.remoteAutoUpload) return -1
        if (cfg.remoteUploadUnmeteredOnly && isMetered()) return -1

        val targetDav = targetFolder()
        val onServer = GalleryDatabase.getInstance(context.applicationContext).RemoteMetaDao()
            .pathsOfAccount(RemotePath.build(account.id, "") + "/%")
            .mapTo(HashSet()) { RemotePath.name(it).lowercase(Locale.ROOT) }

        val storage = Environment.getExternalStorageDirectory()
        val candidates = cfg.remoteUploadFolders.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .map { File(storage, it) }.filter { it.isDirectory }
            .flatMap { root ->
                root.walkTopDown().onEnter { !File(it, ".nomedia").exists() }
                    .filter { it.isFile && it.extension.lowercase(Locale.ROOT) in MEDIA && it.name.lowercase(Locale.ROOT) !in onServer }
                    .toList()
            }
            // several local files can share a name; the first one wins, like in the script
            .distinctBy { it.name.lowercase(Locale.ROOT) }

        var uploaded = 0
        var failed = 0
        candidates.forEachIndexed { i, file ->
            progress("Uploading ${i + 1} of ${candidates.size}")
            try {
                upload(file, targetDav)
                uploaded++
            } catch (e: Exception) {
                failed++
                RemoteLog.e("upload ${file.name}", e)
                // a lost connection fails every following file as well: stop and try again next time
                if (e is java.net.SocketException || e is java.net.UnknownHostException || e is java.net.SocketTimeoutException) {
                    return uploaded
                }
            }
        }
        if (failed > 0) RemoteLog.e("upload: $failed of ${candidates.size} files failed")
        return uploaded
    }

    /** Server folder (dav path) the uploads go to. */
    fun targetFolder(): String {
        val configured = context.config.remoteUploadTarget.trim()
        val base = configured.ifEmpty { (account.roots.firstOrNull() ?: "") + "/_Upload" }
        return "/" + base.trim('/')
    }

    private fun upload(file: File, targetDav: String) {
        client.mkcols(targetDav)
        val tmp = "$targetDav/.upload-${UUID.randomUUID()}.tmp"
        client.put(tmp, file, mimeOf(file), file.lastModified())
        try {
            val base = file.nameWithoutExtension
            val ext = if (file.extension.isEmpty()) "" else "." + file.extension
            var i = 0
            while (true) {
                val name = if (i == 0) "$base$ext" else "$base ($i)$ext"
                val finalPath = "$targetDav/$name"
                if (client.stat(finalPath) == null) {
                    try {
                        client.move(tmp, finalPath, overwrite = false)
                        return
                    } catch (e: DavConflictException) {
                        // someone created it in the meantime: try the next name
                    }
                }
                if (++i > MAX_SUFFIX) throw IllegalStateException("no free name for ${file.name}")
            }
        } catch (e: Exception) {
            runCatching { client.delete(tmp) }
            throw e
        }
    }

    private fun mimeOf(f: File) = when (f.extension.lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heic"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "3gp" -> "video/3gpp"
        else -> "application/octet-stream"
    }

    private fun isMetered() = try {
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
    } catch (e: Exception) {
        false
    }

    private companion object {
        const val MAX_SUFFIX = 99
        val MEDIA = setOf(
            "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif", "dng", "raw",
            "mp4", "mov", "mkv", "3gp", "avi", "webm", "m4v", "mts", "m2ts",
        )
    }
}
