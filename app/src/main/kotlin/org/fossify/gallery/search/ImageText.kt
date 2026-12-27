package org.fossify.gallery.search

/** Free text of JPEG, PNG and WebP images, read from the file structure (HEIC and AVIF: see [XmpSniffer]). */
object ImageText {
    fun read(source: ByteSource, extension: String): String {
        val parts = when (extension.lowercase()) {
            "jpg", "jpeg" -> JpegText.read(source)
            "png" -> PngText.read(source)
            "webp" -> WebpText.read(source)
            else -> emptyList()
        }
        return DescriptionText.join(parts)
    }
}
