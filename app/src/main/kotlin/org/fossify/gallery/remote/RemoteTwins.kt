package org.fossify.gallery.remote

import org.fossify.gallery.R
import android.app.Activity
import android.content.Context
import androidx.appcompat.app.AlertDialog
import org.fossify.gallery.databases.GalleryDatabase
import org.fossify.gallery.extensions.config
import org.fossify.gallery.helpers.REMOTE_DEDUP_NAME
import org.fossify.gallery.helpers.REMOTE_DEDUP_OFF
import java.io.File

/** Local photos that also exist on the server ("twins"): delete or edit them locally, remotely or both. */
object RemoteTwins {
    enum class Scope { LOCAL, REMOTE, BOTH }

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

    fun askScope(activity: Activity, title: String, onChoice: (Scope?) -> Unit) {
        val labels = arrayOf(
            activity.getString(R.string.remote_scope_device),
            activity.getString(R.string.remote_scope_server),
            activity.getString(R.string.remote_scope_both),
            activity.getString(android.R.string.cancel),
        )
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


    private class Pending(val localPath: String, val twin: String, val at: Long)

    @Volatile
    private var pending: Pending? = null

    fun setPendingBoth(localPath: String, twin: String) {
        pending = Pending(localPath, twin, System.currentTimeMillis())
    }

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
