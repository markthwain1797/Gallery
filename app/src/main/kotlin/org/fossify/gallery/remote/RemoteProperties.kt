package org.fossify.gallery.remote

import org.fossify.gallery.R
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

/** Info dialog for remote files. */
object RemoteProperties {
    private const val HEAD_BYTES = 160L * 1024

    fun show(activity: Activity, path: String) {
        Thread {
            val result = try {
                collect(activity, path)
            } catch (e: Exception) {
                RemoteLog.e("properties $path", e)
                Info(listOf(activity.getString(R.string.remote_prop_error) to (e.message ?: e.javaClass.simpleName)), null)
            }
            activity.runOnUiThread { display(activity, result) }
        }.start()
    }

    /** Extra dialog for a photo on the device whose server copy has a text; does nothing otherwise. */
    fun showServerDescription(activity: Activity, path: String) {
        Thread {
            val text = GalleryDatabase.getInstance(activity.applicationContext).MediaTextDao()
                .serverDescription(path.substringAfterLast('/')) ?: return@Thread
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    display(activity, Info(listOf(activity.getString(R.string.remote_prop_description) to text), null))
                }
            }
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
        rows += activity.getString(R.string.remote_prop_name) to RemotePath.name(path)
        rows += activity.getString(R.string.remote_prop_path) to RemotePath.davPath(path)
        if (medium != null) {
            rows += activity.getString(R.string.remote_prop_size) to Formatter.formatFileSize(activity, medium.size)
            rows += activity.getString(R.string.remote_prop_taken) to fmt.format(Date(medium.taken)) + " (" + sourceLabel(activity, meta) + ")"
            rows += activity.getString(R.string.remote_prop_modified) to fmt.format(Date(medium.modified))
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
                if (camera.isNotBlank()) rows += activity.getString(R.string.remote_prop_camera) to camera
                val w = exif.getAttribute(ExifInterface.TAG_IMAGE_WIDTH) ?: exif.getAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION)
                val h = exif.getAttribute(ExifInterface.TAG_IMAGE_LENGTH) ?: exif.getAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION)
                if (w != null && h != null) rows += activity.getString(R.string.remote_prop_resolution) to "$w x $h"
                tag(activity.getString(R.string.remote_prop_exposure), ExifInterface.TAG_EXPOSURE_TIME)
                tag(activity.getString(R.string.remote_prop_aperture), ExifInterface.TAG_F_NUMBER)
                tag("ISO", ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)
                tag(activity.getString(R.string.remote_prop_focal), ExifInterface.TAG_FOCAL_LENGTH)
                tag(activity.getString(R.string.remote_prop_software), ExifInterface.TAG_SOFTWARE)
                tag(activity.getString(R.string.remote_prop_exif_date), ExifInterface.TAG_DATETIME_ORIGINAL)
                exif.latLong?.let { gps = it[0] to it[1] }
            }
        }
        db.MediaTextDao().description(path)?.takeIf { it.isNotBlank() }
            ?.let { rows += activity.getString(R.string.remote_prop_description) to it }
        gps?.let { rows += "GPS" to "%.5f, %.5f".format(it.first, it.second) }
        return Info(rows, gps)
    }

    private fun sourceLabel(activity: Activity, meta: RemoteMeta?): String = when {
        meta == null || !meta.exifChecked -> activity.getString(R.string.remote_src_unread)
        meta.dateSource == SOURCE_EXIF -> activity.getString(R.string.remote_src_exif)
        meta.dateSource == SOURCE_NAME -> activity.getString(R.string.remote_src_name)
        meta.dateSource == SOURCE_CREATION -> activity.getString(R.string.remote_src_creation)
        else -> activity.getString(R.string.remote_src_modified)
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
            .setTitle(R.string.remote_properties_title)
            .setView(ScrollView(activity).apply { addView(col) })
            .setPositiveButton(android.R.string.ok, null)
        info.gps?.let { gps -> builder.setNeutralButton(R.string.remote_open_map) { _, _ -> openMap(activity, gps) } }
        builder.show()
    }

    private fun openMap(activity: Activity, gps: Pair<Double, Double>?) {
        if (gps == null) {
            Toast.makeText(activity, activity.getString(R.string.remote_no_gps), Toast.LENGTH_SHORT).show()
            return
        }
        val uri = Uri.parse("geo:${gps.first},${gps.second}?q=${gps.first},${gps.second}")
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(activity, activity.getString(R.string.remote_no_map_app), Toast.LENGTH_SHORT).show()
        }
    }
}
