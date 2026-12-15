package org.fossify.gallery.remote

/** Parsing and formatting of the values typed into the EXIF dialog. Pure functions, covered by unit tests. */
object ExifFormat {
    private val INPUT = Regex("""^\s*(\d{4})[-:](\d{2})[-:](\d{2})[ T](\d{2}):(\d{2}):(\d{2})\s*$""")

    /** "2024-05-08 14:03:09" (or with colons in the date part) -> "2024:05:08 14:03:09", null if invalid. */
    fun toExifDate(input: String): String? {
        val (y, mo, d, h, mi, s) = INPUT.matchEntire(input)?.destructured ?: return null
        val ok = y.toInt() in 1900..2100 && mo.toInt() in 1..12 && d.toInt() in 1..31 &&
            h.toInt() in 0..23 && mi.toInt() in 0..59 && s.toInt() in 0..59
        return if (ok) "$y:$mo:$d $h:$mi:$s" else null
    }

    /** "2024:05:08 14:03:09" -> "2024-05-08 14:03:09"; other input is returned unchanged. */
    fun toDisplayDate(exif: String?): String {
        if (exif == null) return ""
        val m = INPUT.matchEntire(exif) ?: return exif
        val (y, mo, d, h, mi, s) = m.destructured
        return "$y-$mo-$d $h:$mi:$s"
    }

    /** Decimal degrees, comma or dot; null if it is not a number or outside +-[limit]. */
    fun toDegrees(input: String, limit: Double): Double? =
        input.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in -limit..limit }
}
