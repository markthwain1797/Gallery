package org.fossify.gallery.remote

import android.content.Context
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.REMOTE_DEDUP_OFF
import org.fossify.gallery.models.Medium
import java.util.Locale

/**
 * The upload copies local photos to the server, so the "All media" timeline would show every photo twice.
 * A server photo counts as a copy when a local photo has the same name; sizes are not compared because tools on the
 * server may write metadata into the files and change them.
 */
object RemoteDedup {
    fun apply(context: Context, media: ArrayList<Medium>): ArrayList<Medium> {
        if (context.config.remoteDedupMode == REMOTE_DEDUP_OFF) return media

        val localNames = HashSet<String>()
        var hasRemote = false
        for (m in media) {
            if (RemotePath.isRemote(m.path)) hasRemote = true else localNames.add(m.name.lowercase(Locale.ROOT))
        }
        if (!hasRemote || localNames.isEmpty()) return media

        return media.filterTo(ArrayList(media.size)) { m ->
            !RemotePath.isRemote(m.path) || m.name.lowercase(Locale.ROOT) !in localNames
        }
    }
}
