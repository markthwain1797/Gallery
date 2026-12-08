package org.fossify.gallery.remote

import android.content.Context
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.REMOTE_DEDUP_NAME
import org.fossify.gallery.helpers.REMOTE_DEDUP_OFF
import org.fossify.gallery.models.Medium

/**
 * The nightly sync copies local photos to the server, so the "All media" timeline would show every photo twice.
 * Remote items that match a local item are hidden there (the local copy wins). Folder views are not affected.
 * Matching is by file name and, by default, size too: a copy made with `cp -p` has the same size, while an unrelated
 * photo that merely shares a name (IMG_0001.jpg from another camera) does not.
 */
object RemoteDedup {
    fun apply(context: Context, media: ArrayList<Medium>): ArrayList<Medium> {
        val mode = context.config.remoteDedupMode
        if (mode == REMOTE_DEDUP_OFF) return media

        val localSizes = HashMap<String, MutableSet<Long>>()
        var hasRemote = false
        for (m in media) {
            if (RemotePath.isRemote(m.path)) {
                hasRemote = true
            } else {
                localSizes.getOrPut(m.name.lowercase()) { HashSet() }.add(m.size)
            }
        }
        if (!hasRemote || localSizes.isEmpty()) return media

        return media.filterTo(ArrayList(media.size)) { m ->
            if (!RemotePath.isRemote(m.path)) {
                true
            } else {
                val sizes = localSizes[m.name.lowercase()]
                val duplicate = sizes != null && (
                    mode == REMOTE_DEDUP_NAME || m.size <= 0 || sizes.any { it <= 0 || it == m.size }
                    )
                !duplicate
            }
        }
    }
}
