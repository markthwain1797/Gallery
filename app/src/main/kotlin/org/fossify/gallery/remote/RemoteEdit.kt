package org.fossify.gallery.remote

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import org.fossify.commons.helpers.REAL_FILE_PATH
import org.fossify.gallery.activities.EditActivity
import java.io.File

/**
 * Crop / rotate / draw / filter for remote images. The editor works on a private local copy; saving replaces the
 * file on the server 1:1 (same name, same folder). Only formats the editor can write back are allowed.
 */
object RemoteEdit {
    const val EXTRA_REMOTE_PATH = "gallery_remote_path"
    private val EDITABLE = setOf("jpg", "jpeg", "png", "webp")

    fun open(activity: Activity, path: String) {
        val ext = path.substringAfterLast('.', "").lowercase()
        if (ext !in EDITABLE) {
            Toast.makeText(activity, "Editing .$ext files on the server is not supported", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(activity, "Downloading...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val original = RemoteFileOps(activity).materialize(path) ?: error("Download failed")
                // a private copy: the cache copy may be trimmed away while the editor is open
                val dir = File(activity.cacheDir, "remote_edit").apply { mkdirs() }
                val work = File(dir, RemotePath.name(path))
                original.copyTo(work, overwrite = true)
                activity.runOnUiThread {
                    activity.startActivity(
                        Intent(activity, EditActivity::class.java).apply {
                            action = Intent.ACTION_EDIT
                            setDataAndType(Uri.fromFile(work), "image/*")
                            putExtra(REAL_FILE_PATH, work.absolutePath)
                            putExtra(EXTRA_REMOTE_PATH, path)
                        }
                    )
                }
            } catch (e: Exception) {
                RemoteLog.e("edit $path", e)
                activity.runOnUiThread {
                    Toast.makeText(activity, "Cannot edit: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /**
     * Always asked before a remote file is saved: replace the original, or keep it and save a copy with another
     * name in the same server folder. [onChoice] runs on the UI thread: null = overwrite, else the new file name.
     */
    fun askTarget(activity: Activity, remotePath: String, onChoice: (newName: String?) -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle("Save edited image")
            .setMessage("${RemotePath.name(remotePath)}\n\nReplace the original on the server, or keep it and save a copy next to it?")
            .setPositiveButton("Overwrite original") { _, _ -> onChoice(null) }
            .setNeutralButton("Save as copy...") { _, _ -> askName(activity, remotePath, onChoice) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun askName(activity: Activity, remotePath: String, onChoice: (String?) -> Unit) {
        val ext = remotePath.substringAfterLast('.', "")
        val base = RemotePath.name(remotePath).substringBeforeLast('.')
        RemoteSettingsUi.promptText(activity, "File name for the copy", "${base}_edited.$ext", "File name") { typed ->
            // keep the original format: the editor encodes by the working copy's extension
            val name = typed.trim().let { if (it.endsWith(".$ext", ignoreCase = true)) it else "$it.$ext" }
            if (name.isBlank() || '/' in name || name.startsWith(".")) {
                Toast.makeText(activity, "Invalid file name", Toast.LENGTH_SHORT).show()
                askName(activity, remotePath, onChoice)
                return@promptText
            }
            Thread {
                val exists = try {
                    val dir = RemotePath.davPath(RemotePath.parent(remotePath))
                    RemoteClients.forPath(activity, remotePath)?.stat("$dir/$name") != null
                } catch (e: Exception) {
                    false // the upload itself refuses to overwrite, see RemoteFileOps.saveAs
                }
                activity.runOnUiThread {
                    if (exists) {
                        Toast.makeText(activity, "\"$name\" already exists in that folder", Toast.LENGTH_LONG).show()
                        askName(activity, remotePath, onChoice)
                    } else {
                        onChoice(name)
                    }
                }
            }.start()
        }
    }

    /**
     * Uploads the edited local file. [newName] == null replaces the remote original (etag-checked); otherwise it
     * is stored as a new file next to the original and never overwrites anything.
     * Blocking. @return null on success, else an error text
     */
    fun commit(activity: Activity, remotePath: String, edited: File, newName: String?): String? = try {
        val mime = when (edited.extension.lowercase()) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> "image/jpeg"
        }
        val ops = RemoteFileOps(activity)
        if (newName == null) ops.commitEdit(remotePath, edited, mime) else ops.saveAs(remotePath, edited, mime, newName)
        edited.delete()
        null
    } catch (e: DavConflictException) {
        if (newName == null) {
            "The file changed on the server in the meantime, nothing was overwritten"
        } else {
            "\"$newName\" already exists in that folder, nothing was overwritten"
        }
    } catch (e: Exception) {
        RemoteLog.e("commit $remotePath", e)
        "Upload failed: ${e.message}"
    }
}
