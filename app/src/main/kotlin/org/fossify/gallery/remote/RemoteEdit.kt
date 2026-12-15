package org.fossify.gallery.remote

import org.fossify.gallery.R
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.exifinterface.media.ExifInterface
import org.fossify.commons.helpers.REAL_FILE_PATH
import org.fossify.gallery.activities.EditActivity
import java.io.File

/** Crop / rotate / draw / filter for remote images. */
object RemoteEdit {
    const val EXTRA_REMOTE_PATH = "gallery_remote_path"
    private val EDITABLE = setOf("jpg", "jpeg", "png", "webp")

    fun open(activity: Activity, path: String) {
        val ext = path.substringAfterLast('.', "").lowercase()
        if (ext !in EDITABLE) {
            Toast.makeText(activity, activity.getString(R.string.remote_edit_unsupported, ext), Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(activity, activity.getString(R.string.remote_downloading), Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val original = RemoteFileOps(activity).materialize(path) ?: error("Download failed")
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
                    Toast.makeText(activity, activity.getString(R.string.remote_cannot_edit, e.message), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    fun pushLocalFileToTwin(activity: Activity, saved: File, twin: String, onDone: () -> Unit) {
        askTarget(activity, twin, onCancel = onDone) { newName ->
            Toast.makeText(activity, activity.getString(R.string.remote_updating_twin), Toast.LENGTH_SHORT).show()
            Thread {
                val error = commit(activity, twin, saved, newName, deleteWhenDone = false) // never delete the local file
                activity.runOnUiThread {
                    Toast.makeText(activity, error ?: activity.getString(R.string.remote_twin_updated), Toast.LENGTH_LONG).show()
                    onDone()
                }
            }.start()
        }
    }

    fun saveRotated(activity: Activity, path: String, degrees: Int, onDone: (Boolean) -> Unit) {
        val ext = path.substringAfterLast('.', "").lowercase()
        if (ext !in EDITABLE) {
            Toast.makeText(activity, activity.getString(R.string.remote_rotate_unsupported, ext), Toast.LENGTH_LONG).show()
            return
        }
        val turn = ((degrees % 360) + 360) % 360
        if (turn == 0) return
        askTarget(activity, path) { newName ->
            Toast.makeText(activity, activity.getString(R.string.remote_saving), Toast.LENGTH_SHORT).show()
            Thread {
                var error: String? = null
                try {
                    val original = RemoteFileOps(activity).materialize(path) ?: error("Download failed")
                    val dir = File(activity.cacheDir, "remote_edit").apply { mkdirs() }
                    val work = File(dir, RemotePath.name(path))
                    original.copyTo(work, overwrite = true)
                    rotateFile(work, turn)
                    error = commit(activity, path, work, newName)
                } catch (e: Exception) {
                    RemoteLog.e("rotate $path", e)
                    error = activity.getString(R.string.remote_rotate_failed, e.message)
                }
                activity.runOnUiThread {
                    Toast.makeText(activity, error ?: if (newName == null) activity.getString(R.string.remote_saved_server) else activity.getString(R.string.remote_saved_as, newName), Toast.LENGTH_LONG).show()
                    onDone(error == null)
                }
            }.start()
        }
    }

    private fun rotateFile(file: File, degrees: Int) {
        when (file.extension.lowercase()) {
            "jpg", "jpeg" -> {
                val exif = ExifInterface(file.path)
                exif.rotate(degrees) // adds to the existing orientation: lossless, pixels untouched
                exif.saveAttributes()
            }
            else -> {
                val src = BitmapFactory.decodeFile(file.path) ?: error("Cannot decode the image")
                val turned = Bitmap.createBitmap(
                    src, 0, 0, src.width, src.height, Matrix().apply { postRotate(degrees.toFloat()) }, true
                )
                val format = if (file.extension.equals("png", true)) Bitmap.CompressFormat.PNG else webp()
                file.outputStream().use { turned.compress(format, if (format == Bitmap.CompressFormat.PNG) 100 else 95, it) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun webp() =
        if (android.os.Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSLESS else Bitmap.CompressFormat.WEBP

    fun askTarget(
        activity: Activity,
        remotePath: String,
        onCancel: () -> Unit = {},
        onChoice: (newName: String?) -> Unit,
    ) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.remote_save_title)
            .setMessage(activity.getString(R.string.remote_save_message, RemotePath.name(remotePath)))
            .setPositiveButton(R.string.remote_save_overwrite) { _, _ -> onChoice(null) }
            .setNeutralButton(R.string.remote_save_copy) { _, _ -> askName(activity, remotePath, onChoice) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .show()
    }

    private fun askName(activity: Activity, remotePath: String, onChoice: (String?) -> Unit) {
        val ext = remotePath.substringAfterLast('.', "")
        val base = RemotePath.name(remotePath).substringBeforeLast('.')
        RemoteSettingsUi.promptText(activity, activity.getString(R.string.remote_copy_name_title), "${base}_edited.$ext", activity.getString(R.string.remote_copy_name_hint)) { typed ->
            val name = typed.trim().let { if (it.endsWith(".$ext", ignoreCase = true)) it else "$it.$ext" }
            if (name.isBlank() || '/' in name || name.startsWith(".")) {
                Toast.makeText(activity, activity.getString(R.string.remote_invalid_name), Toast.LENGTH_SHORT).show()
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
                        Toast.makeText(activity, activity.getString(R.string.remote_name_exists, name), Toast.LENGTH_LONG).show()
                        askName(activity, remotePath, onChoice)
                    } else {
                        onChoice(name)
                    }
                }
            }.start()
        }
    }

    fun commit(
        activity: Activity,
        remotePath: String,
        edited: File,
        newName: String?,
        deleteWhenDone: Boolean = true,
    ): String? = try {
        val mime = when (edited.extension.lowercase()) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            else -> "image/jpeg"
        }
        val ops = RemoteFileOps(activity)
        if (newName == null) ops.commitEdit(remotePath, edited, mime) else ops.saveAs(remotePath, edited, mime, newName)
        if (deleteWhenDone) edited.delete()
        null
    } catch (e: DavConflictException) {
        if (newName == null) {
            activity.getString(R.string.remote_err_conflict)
        } else {
            activity.getString(R.string.remote_err_exists, newName)
        }
    } catch (e: Exception) {
        RemoteLog.e("commit $remotePath", e)
        activity.getString(R.string.remote_err_upload, e.message)
    }
}
