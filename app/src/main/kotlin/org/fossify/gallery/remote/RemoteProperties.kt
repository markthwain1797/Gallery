package org.fossify.gallery.remote

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.exifinterface.media.ExifInterface
import org.fossify.gallery.databases.GalleryDatabase
import java.text.DateFormat
import java.util.Date

/**
 * Info dialog for remote files. The stock properties dialog and "show on map" read the file from disk, which
 * does not exist for remote media; this one reads the first ~160 KB from the server instead.
 */
object RemoteProperties {
    private const val HEAD_BYTES = 160L * 1024

    fun show(activity: Activity, path: String) {
        Thread {
            val result = try {
                collect(activity, path)
            } catch (e: Exception) {
                RemoteLog.e("properties $path", e)
                Info(listOf("Error" to (e.message ?: e.javaClass.simpleName)), null)
            }
            activity.runOnUiThread { display(activity, result) }
        }.start()
    }

    fun showOnMap(activity: Activity, path: String) {
        Thread {
            val gps = try {
                gpsOf(activity, path)
            } catch (e: Exception) {
                RemoteLog.e("map $path", e)
                null
            }
            activity.runOnUiThread { openMap(activity, gps) }
        }.start()
    }

    private class Info(val rows: List<Pair<String, String>>, val gps: Pair<Double, Double>?)

    private fun gpsOf(activity: Activity, path: String): Pair<Double, Double>? {
        val meta = GalleryDatabase.getInstance(activity.applicationContext).RemoteMetaDao().get(path)
        if (meta?.latitude != null && meta.longitude != null) return meta.latitude!! to meta.longitude!!
        if (meta?.exifChecked == true) return null // already read, there is no GPS tag
        return readExif(activity, path)?.latLong?.let { it[0] to it[1] }
    }

    private fun readExif(activity: Activity, path: String): ExifInterface? {
        val client = RemoteClients.forPath(activity, path) ?: return null
        if (RemoteIndexer.isHeic(path)) return try { HeicExif.read(client, RemotePath.davPath(path)) } catch (e: Exception) { null }
        return client.get(RemotePath.davPath(path), 0L until HEAD_BYTES).use { resp ->
            try {
                ExifInterface(resp.body.byteStream())
            } catch (e: Exception) {
                null
            }
        }
    }

    private fun collect(activity: Activity, path: String): Info {
        val db = GalleryDatabase.getInstance(activity.applicationContext)
        val medium = db.MediumDao().getMediaFromPath(RemotePath.parent(path)).firstOrNull { it.path == path }
        val meta = db.RemoteMetaDao().get(path)
        val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val rows = ArrayList<Pair<String, String>>()
        rows += "Name" to RemotePath.name(path)
        rows += "Server path" to RemotePath.davPath(path)
        if (medium != null) {
            rows += "Size" to Formatter.formatFileSize(activity, medium.size)
            rows += "Date taken" to fmt.format(Date(medium.taken)) + " (" + sourceLabel(meta) + ")"
            rows += "Modified on server" to fmt.format(Date(medium.modified))
        }

        var gps: Pair<Double, Double>? = meta?.let { m ->
            val lat = m.latitude
            val lon = m.longitude
            if (lat != null && lon != null) lat to lon else null
        }
        if (RemoteIndexer.typeOf(path) == org.fossify.gallery.helpers.TYPE_IMAGES) {
            readExif(activity, path)?.let { exif ->
                fun tag(label: String, name: String) = exif.getAttribute(name)?.takeIf { it.isNotBlank() }?.let { rows += label to it }
                val camera = listOfNotNull(exif.getAttribute(ExifInterface.TAG_MAKE), exif.getAttribute(ExifInterface.TAG_MODEL))
                    .joinToString(" ")
                if (camera.isNotBlank()) rows += "Camera" to camera
                val w = exif.getAttribute(ExifInterface.TAG_IMAGE_WIDTH) ?: exif.getAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION)
                val h = exif.getAttribute(ExifInterface.TAG_IMAGE_LENGTH) ?: exif.getAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION)
                if (w != null && h != null) rows += "Resolution" to "$w x $h"
                tag("Exposure", ExifInterface.TAG_EXPOSURE_TIME)
                tag("Aperture", ExifInterface.TAG_F_NUMBER)
                tag("ISO", ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                tag("Focal length", ExifInterface.TAG_FOCAL_LENGTH)
                tag("Software", ExifInterface.TAG_SOFTWARE)
                tag("EXIF date", ExifInterface.TAG_DATETIME_ORIGINAL)
                exif.latLong?.let { gps = it[0] to it[1] }
            }
        }
        gps?.let { rows += "GPS" to "%.5f, %.5f".format(it.first, it.second) }
        return Info(rows, gps)
    }

    private fun sourceLabel(meta: RemoteMeta?): String = when {
        meta == null || !meta.exifChecked -> "not read yet, server date"
        meta.dateSource == SOURCE_EXIF -> "EXIF"
        meta.dateSource == SOURCE_NAME -> "from file name"
        meta.dateSource == SOURCE_CREATION -> "server creation date"
        else -> "server modification date, no other date found"
    }

    private fun display(activity: Activity, info: Info) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        info.rows.forEach { (label, value) ->
            col.addView(TextView(activity).apply { text = label; textSize = 12f; alpha = 0.7f })
            col.addView(TextView(activity).apply { text = value; textSize = 15f; setTextIsSelectable(true); setPadding(0, 0, 0, pad / 2) })
        }
        val builder = AlertDialog.Builder(activity)
            .setTitle("Properties")
            .setView(ScrollView(activity).apply { addView(col) })
            .setPositiveButton(android.R.string.ok, null)
        info.gps?.let { gps -> builder.setNeutralButton("Open map") { _, _ -> openMap(activity, gps) } }
        builder.show()
    }

    private fun openMap(activity: Activity, gps: Pair<Double, Double>?) {
        if (gps == null) {
            Toast.makeText(activity, "This file has no GPS location", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = Uri.parse("geo:${gps.first},${gps.second}?q=${gps.first},${gps.second}")
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(activity, "No map app installed", Toast.LENGTH_SHORT).show()
        }
    }
}
