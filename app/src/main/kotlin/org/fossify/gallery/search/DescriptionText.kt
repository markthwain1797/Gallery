package org.fossify.gallery.search

import androidx.exifinterface.media.ExifInterface

/** The free text a photo carries: EXIF description, user comment and the text fields of XMP. */
object DescriptionText {
    const val MAX_LENGTH = 4000

    fun fromExif(exif: ExifInterface): String {
        val parts = LinkedHashSet<String>()
        listOf(ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_USER_COMMENT).forEach { tag ->
            clean(exif.getAttribute(tag))?.let(parts::add)
        }
        exif.getAttribute(ExifInterface.TAG_XMP)?.let { xmp ->
            XmpText.extract(xmp).split('\n').mapNotNull(::clean).forEach(parts::add)
        }
        return parts.joinToString("\n").take(MAX_LENGTH)
    }

    fun clean(raw: String?): String? = raw?.replace("\u0000", "")?.trim()?.takeIf { it.isNotEmpty() }
}
