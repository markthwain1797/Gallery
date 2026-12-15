package org.fossify.gallery.remote

import android.widget.Toast
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.gallery.R
import org.fossify.gallery.dialogs.PickDirectoryDialog

/** Moves server files to another folder of the same account (server-side MOVE, no data transfer). */
object RemoteMove {
    /** True if every path is remote; false if none is. Mixed selections are rejected with a toast and also return null. */
    fun classify(activity: BaseSimpleActivity, paths: List<String>): Boolean? {
        val remote = paths.count { RemotePath.isRemote(it) }
        return when (remote) {
            0 -> false
            paths.size -> true
            else -> {
                Toast.makeText(activity, activity.getString(R.string.remote_move_mixed), Toast.LENGTH_LONG).show()
                null
            }
        }
    }

    fun start(activity: BaseSimpleActivity, paths: List<String>, onDone: () -> Unit) {
        if (paths.isEmpty()) return
        val source = RemotePath.parent(paths.first())
        PickDirectoryDialog(activity, source, false, false, true, false) { destination ->
            val sameAccount = RemotePath.isRemote(destination) &&
                paths.all { RemotePath.accountId(it) == RemotePath.accountId(destination) }
            if (!sameAccount) {
                Toast.makeText(activity, activity.getString(R.string.remote_move_target), Toast.LENGTH_LONG).show()
                return@PickDirectoryDialog
            }
            run(activity, paths, destination, onDone)
        }
    }

    private fun run(activity: BaseSimpleActivity, paths: List<String>, destination: String, onDone: () -> Unit) {
        Toast.makeText(activity, activity.getString(R.string.remote_moving, paths.size), Toast.LENGTH_SHORT).show()
        Thread {
            val ops = RemoteFileOps(activity)
            var failed = 0
            paths.forEach { path ->
                try {
                    ops.move(path, destination)
                } catch (e: Exception) {
                    failed++
                    RemoteLog.e("move $path", e)
                }
            }
            activity.runOnUiThread {
                if (failed > 0) {
                    Toast.makeText(activity, activity.getString(R.string.remote_move_failed, failed), Toast.LENGTH_LONG).show()
                }
                onDone()
            }
        }.start()
    }
}
