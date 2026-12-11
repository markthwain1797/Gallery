package org.fossify.gallery.remote

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-memory ring buffer of remote-related errors, so problems can be read (and copied) on the phone without adb.
 * Shown via the "Remote diagnostics" menu entry.
 */
object RemoteLog {
    private const val TAG = "RemoteGallery"
    private const val MAX = 150
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
    private val counters = java.util.concurrent.ConcurrentHashMap<String, Int>()

    @Synchronized
    fun e(what: String, t: Throwable? = null) {
        val msg = if (t == null) what else "$what -> ${t.javaClass.simpleName}: ${t.message}"
        Log.w(TAG, msg, t)
        lines.addLast("${fmt.format(Date())} $msg")
        while (lines.size > MAX) lines.removeFirst()
        counters.merge(what.substringBefore(' '), 1, Int::plus)
    }

    @Synchronized
    fun dump(status: String = ""): String = buildString {
        if (status.isNotEmpty()) append(status).append("\n\n")
        append("Counts: ").append(counters.entries.sortedBy { it.key }.joinToString { "${it.key}=${it.value}" }.ifEmpty { "none" })
        append("\n\n")
        append(lines.reversed().joinToString("\n").ifEmpty { "No errors recorded." })
    }

    fun show(activity: Activity) {
        // the status line needs the database, which must not be touched on the UI thread
        Thread {
            val status = try {
                val dao = org.fossify.gallery.databases.GalleryDatabase.getInstance(activity.applicationContext).RemoteMetaDao()
                val total = dao.countAll()
                val pending = dao.countUnchecked()
                val by = dao.countBySource().associate { it.source to it.n }
                "Indexed remote files: $total, still to read: $pending" +
                    (if (RemoteSync.isRunning()) " (sync running)" else "") +
                    "\nDate found via: EXIF ${by[SOURCE_EXIF] ?: 0}, file name ${by[SOURCE_NAME] ?: 0}, " +
                    "server creation date ${by[SOURCE_CREATION] ?: 0}, nothing (server modification date shown) " +
                    "${by[SOURCE_MODIFIED] ?: 0}" +
                    explainedExamples(activity, dao.sampleUndated(12))
            } catch (e: Exception) {
                "Status unavailable: ${e.message}"
            }
            activity.runOnUiThread { showDialog(activity, status) }
        }.start()
    }

    /** Examples of files without a date, each with the reason found by looking at the file's start on the server. */
    private fun explainedExamples(activity: Activity, paths: List<String>): String {
        if (paths.isEmpty()) return ""
        val client = RemoteClients.forPath(activity, paths.first())
        return paths.joinToString("\n", prefix = "\nExamples without a date:\n") { path ->
            val dav = RemotePath.davPath(path)
            val why = if (client == null) "" else " -> " + JpegExif.explain(client, dav)
            "  $dav$why"
        }
    }

    private fun showDialog(activity: Activity, status: String) {
        val text = TextView(activity).apply {
            setTextIsSelectable(true)
            textSize = 11f
            setPadding(32, 16, 32, 0)
            text = dump(status)
        }
        val scroll = android.widget.ScrollView(activity).apply { addView(text) }
        AlertDialog.Builder(activity)
            .setTitle("Remote diagnostics")
            .setView(scroll)
            .setPositiveButton("Copy") { _, _ ->
                val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("remote diagnostics", dump(status)))
                Toast.makeText(activity, "Copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
