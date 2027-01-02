package org.fossify.gallery.search

import androidx.exifinterface.media.ExifInterface

/** The free text a photo carries: EXIF description, user comment and the text fields of XMP. */
object DescriptionText {
    const val MAX_LENGTH = 100_000

    fun fromExif(exif: ExifInterface): String {
        val parts = LinkedHashSet<String>()
        listOf(ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_USER_COMMENT).forEach { tag ->
            clean(exif.getAttribute(tag))?.let(parts::add)
        }
        // getAttribute() would decode the XMP packet as ASCII and garble umlauts; it is UTF-8
        exif.getAttributeBytes(ExifInterface.TAG_XMP)?.let { String(it, Charsets.UTF_8) }?.let { xmp ->
            XmpText.extract(xmp).split('\n').mapNotNull(::clean).forEach(parts::add)
        }
        return join(parts)
    }

    /** One entry per line, without duplicates and empty lines, limited to [MAX_LENGTH] characters. */
    fun join(parts: Collection<String>): String =
        parts.flatMap { it.split('\n') }.mapNotNull(::clean).distinct().joinToString("\n").take(MAX_LENGTH)

    fun clean(raw: String?): String? = raw?.replace("\u0000", "")?.trim()?.takeIf { it.isNotEmpty() }
}
