package org.fossify.gallery.remote

import android.app.Activity
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.exifinterface.media.ExifInterface
import org.fossify.gallery.R

/** Edits date taken and GPS location of a JPEG on the server, without re-encoding the pixels. */
object RemoteExifEdit {
    fun supports(path: String) =
        RemotePath.isRemote(path) && path.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg")

    fun edit(activity: Activity, path: String, onDone: () -> Unit) {
        if (!supports(path)) {
            Toast.makeText(activity, activity.getString(R.string.remote_exif_only_jpeg), Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(activity, activity.getString(R.string.remote_downloading), Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val file = RemoteFileOps(activity).materialize(path) ?: error("Download failed")
                val exif = ExifInterface(file.path)
                val date = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                val latLong = exif.latLong
                activity.runOnUiThread { showDialog(activity, path, date, latLong, onDone) }
            } catch (e: Exception) {
                RemoteLog.e("exif $path", e)
                activity.runOnUiThread {
                    Toast.makeText(activity, activity.getString(R.string.remote_cannot_edit, e.message), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun showDialog(activity: Activity, path: String, date: String?, latLong: DoubleArray?, onDone: () -> Unit) {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }

        fun field(hint: Int, value: String, type: Int): EditText = EditText(activity).also {
            it.setHint(hint)
            it.setText(value)
            it.inputType = type
            it.setSingleLine()
            layout.addView(it)
        }

        val decimal = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        val dateField = field(R.string.remote_exif_date_hint, ExifFormat.toDisplayDate(date), InputType.TYPE_CLASS_DATETIME or InputType.TYPE_DATETIME_VARIATION_NORMAL)
        val latField = field(R.string.remote_exif_lat_hint, latLong?.let { "%.6f".format(java.util.Locale.ROOT, it[0]) }.orEmpty(), decimal)
        val lonField = field(R.string.remote_exif_lon_hint, latLong?.let { "%.6f".format(java.util.Locale.ROOT, it[1]) }.orEmpty(), decimal)
        val removeGps = CheckBox(activity).apply { setText(R.string.remote_exif_remove_gps) }
        layout.addView(removeGps)

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.remote_exif_edit)
            .setView(layout)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val newDate = dateField.text.toString().trim().takeIf { it.isNotEmpty() }?.let {
                    ExifFormat.toExifDate(it) ?: return@setOnClickListener toast(activity, R.string.remote_exif_invalid_date)
                }
                val latText = latField.text.toString().trim()
                val lonText = lonField.text.toString().trim()
                var gps: Pair<Double, Double>? = null
                if (!removeGps.isChecked && (latText.isNotEmpty() || lonText.isNotEmpty())) {
                    val lat = ExifFormat.toDegrees(latText, 90.0)
                    val lon = ExifFormat.toDegrees(lonText, 180.0)
                    if (lat == null || lon == null) return@setOnClickListener toast(activity, R.string.remote_exif_invalid_gps)
                    gps = lat to lon
                }
                dialog.dismiss()
                save(activity, path, newDate, gps, removeGps.isChecked, onDone)
            }
        }
        dialog.show()
    }

    private fun toast(activity: Activity, message: Int) =
        Toast.makeText(activity, activity.getString(message), Toast.LENGTH_SHORT).show()

    private fun save(activity: Activity, path: String, date: String?, gps: Pair<Double, Double>?, removeGps: Boolean, onDone: () -> Unit) {
        Toast.makeText(activity, activity.getString(R.string.remote_saving), Toast.LENGTH_SHORT).show()
        Thread {
            val message = try {
                RemoteFileOps(activity).editExif(path) { exif ->
                    if (date != null) {
                        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date)
                        exif.setAttribute(ExifInterface.TAG_DATETIME, date)
                    }
                    if (removeGps) {
                        listOf(
                            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
                            ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
                            ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
                        ).forEach { exif.setAttribute(it, null) }
                    } else if (gps != null) {
                        exif.setLatLong(gps.first, gps.second)
                    }
                }
                activity.getString(R.string.remote_exif_saved)
            } catch (e: DavConflictException) {
                activity.getString(R.string.remote_err_conflict)
            } catch (e: Exception) {
                RemoteLog.e("exif save $path", e)
                activity.getString(R.string.remote_exif_failed, e.message)
            }
            activity.runOnUiThread {
                Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
                onDone()
            }
        }.start()
    }
}
