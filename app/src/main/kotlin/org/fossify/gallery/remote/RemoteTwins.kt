package org.fossify.gallery.remote

import android.app.Activity
import android.content.Context
import androidx.appcompat.app.AlertDialog
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.REMOTE_DEDUP_NAME
import org.fossify.gallery.helpers.REMOTE_DEDUP_OFF
import java.io.File

/**
 * A local photo can have a copy ("twin") on the server, e.g. from the nightly upload. When such a photo is deleted
 * or edited the user decides: this device only, the server only, or both. Twins are found with the same rule that
 * hides server copies in "All media" (same name and, unless set to name-only, the same size).
 *
 * Everything here is inert without a configured remote account, so local-only use is unchanged.
 */
object RemoteTwins {
    enum class Scope { LOCAL, REMOTE, BOTH }

    /** Cheap check without database access: is a remote account configured at all? */
    fun enabled(context: Context): Boolean = RemoteAccountStore(context).hasAny()

    /** Looks up twins on a background thread, then calls [onResult] on the UI thread (empty map = no twins). */
    fun findAsync(activity: Activity, localPaths: List<String>, onResult: (Map<String, List<String>>) -> Unit) {
        val app = activity.applicationContext
        Thread {
            val result = try {
                twinsOf(app, localPaths)
            } catch (e: Exception) {
                RemoteLog.e("twins", e)
                emptyMap() // on any problem behave exactly like before: no question, local action only
            }
            activity.runOnUiThread { onResult(result) }
        }.start()
    }

    /** local path -> remote twin paths; only entries that have twins. Blocking (database). */
    fun twinsOf(context: Context, localPaths: List<String>): Map<String, List<String>> {
        val mode = context.config.remoteDedupMode
        if (mode == REMOTE_DEDUP_OFF) return emptyMap()
        val dao = GalleryDatabase.getInstance(context.applicationContext).RemoteMetaDao()
        val out = LinkedHashMap<String, List<String>>()
        for (path in localPaths) {
            if (RemotePath.isRemote(path)) continue
            val candidates = dao.remoteByName(path.substringAfterLast('/'))
            if (candidates.isEmpty()) continue
            val size = try { File(path).length() } catch (e: Exception) { 0L }
            val twins = candidates
                .filter { mode == REMOTE_DEDUP_NAME || size <= 0 || it.size <= 0 || it.size == size }
                .map { it.path }
            if (twins.isNotEmpty()) out[path] = twins
        }
        return out
    }

    /** @param onChoice null = cancelled */
    fun askScope(activity: Activity, title: String, onChoice: (Scope?) -> Unit) {
        val labels = arrayOf("This device only", "Server only", "Both", "Cancel")
        AlertDialog.Builder(activity)
            .setTitle(title)
            .setItems(labels) { _, which ->
                onChoice(
                    when (which) {
                        0 -> Scope.LOCAL
                        1 -> Scope.REMOTE
                        2 -> Scope.BOTH
                        else -> null
                    }
                )
            }
            .setOnCancelListener { onChoice(null) }
            .show()
    }

    // ---- "edit both": the editor is opened on the local file, the saved result is then also sent to the twin ----

    private class Pending(val localPath: String, val twin: String, val at: Long)

    @Volatile
    private var pending: Pending? = null

    fun setPendingBoth(localPath: String, twin: String) {
        pending = Pending(localPath, twin, System.currentTimeMillis())
    }

    /** Called by the editor when it starts: returns the twin to update as well, if this edit was started with "Both". */
    fun claimPendingBoth(editedPath: String?): String? {
        val p = pending ?: return null
        if (System.currentTimeMillis() - p.at > 60_000) {
            pending = null
            return null
        }
        val same = editedPath == null || editedPath.removePrefix("file://") == p.localPath
        if (!same) return null // belongs to another editor start; leave it alone
        pending = null
        return p.twin
    }
}
