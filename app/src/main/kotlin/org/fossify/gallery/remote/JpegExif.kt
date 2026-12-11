package org.fossify.gallery.remote

import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream

/**
 * EXIF from the start of an image on the server. For JPEGs the segment structure is read first, so the EXIF block
 * is fetched completely even when it is preceded by other segments or is larger than the usual first chunk, and
 * files that simply carry no EXIF are recognised without further requests.
 */
object JpegExif {
    private const val HEAD = 64 * 1024
    private const val MAX_READ = 512 * 1024

    class Scan(val isJpeg: Boolean, val hasExif: Boolean, val exifEnd: Int, val reachedImageData: Boolean)

    fun scan(b: ByteArray): Scan {
        if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return Scan(false, false, 0, false)
        var p = 2
        while (p + 4 <= b.size) {
            if (b[p] != 0xFF.toByte()) return Scan(true, false, 0, true) // not a segment: give up, treat as no EXIF
            val marker = b[p + 1].toInt() and 0xFF
            when {
                marker == 0xFF -> { p++; continue } // fill byte
                marker == 0xD9 || marker == 0xDA -> return Scan(true, false, 0, true) // end / start of image data
                marker == 0x01 || marker in 0xD0..0xD7 -> { p += 2; continue } // no length field
            }
            val length = ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
            val end = p + 2 + length
            if (marker == 0xE1 && p + 10 <= b.size && String(b, p + 4, 4, Charsets.ISO_8859_1) == "Exif") {
                return Scan(true, true, end, false)
            }
            p = end
        }
        return Scan(true, false, 0, false) // ran out of bytes before the image data started
    }

    fun read(client: WebDavClient, davPath: String): ExifInterface? {
        var bytes = client.readRange(davPath, 0, HEAD)
        var scan = scan(bytes)
        when {
            scan.hasExif && scan.exifEnd > bytes.size -> bytes = client.readRange(davPath, 0, minOf(scan.exifEnd, MAX_READ))
            scan.isJpeg && !scan.hasExif && !scan.reachedImageData && bytes.size >= HEAD -> {
                // the first chunk was used up by other segments (ICC profile, XMP, ...): look further
                bytes = client.readRange(davPath, 0, MAX_READ)
                scan = scan(bytes)
            }
            scan.isJpeg && !scan.hasExif -> return null // no EXIF at all in this file
        }
        return ExifInterface(ByteArrayInputStream(bytes))
    }

    /** One line saying why no date could be read; for the diagnostics screen. */
    fun explain(client: WebDavClient, davPath: String): String = try {
        val name = davPath.substringAfterLast('/')
        if (RemoteIndexer.isHeic(name)) {
            val exif = HeicExif.read(client, davPath)
            when {
                exif == null -> "HEIC: no readable Exif block (missing, or larger than 64 KB)"
                exif.dateTimeOriginal == null && exif.dateTimeDigitized == null && exif.dateTime == null ->
                    "HEIC: Exif present but without a date"
                else -> "HEIC: date present, was not read (please report)"
            }
        } else {
            val head = client.readRange(davPath, 0, HEAD)
            val scan = scan(head)
            when {
                !scan.isJpeg -> "not a JPEG (starts with " + head.take(4).joinToString(" ") { "%02X".format(it) } + ")"
                !scan.hasExif && scan.reachedImageData -> "JPEG without any Exif block (metadata was stripped)"
                !scan.hasExif -> "JPEG: no Exif in the first ${head.size / 1024} KB"
                else -> {
                    val exif = read(client, davPath)
                    if (exif?.dateTimeOriginal == null && exif?.dateTimeDigitized == null && exif?.dateTime == null) {
                        "JPEG: Exif present but without a date"
                    } else {
                        "JPEG: date present, was not read (please report)"
                    }
                }
            }
        }
    } catch (e: Exception) {
        "could not check: ${e.javaClass.simpleName}"
    }
}
