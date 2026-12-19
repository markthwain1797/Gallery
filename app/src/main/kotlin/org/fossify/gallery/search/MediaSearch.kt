package org.fossify.gallery.search

import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Search over file name, folder, description text and date taken.
 * Words are combined with AND; a word matches if it occurs in the text or names a date the photo was taken on.
 */
object MediaSearch {
    class DateFacet(val year: Int?, val month: Int?, val day: Int?) {
        fun matches(taken: Long, zone: TimeZone): Boolean {
            if (taken <= 0) return false
            val c = Calendar.getInstance(zone).apply { timeInMillis = taken }
            return (year == null || c.get(Calendar.YEAR) == year) &&
                (month == null || c.get(Calendar.MONTH) + 1 == month) &&
                (day == null || c.get(Calendar.DAY_OF_MONTH) == day)
        }
    }

    class Token(val text: String, val date: DateFacet?)

    class Query(val tokens: List<Token>)

    private val TOKEN = Regex("\"([^\"]+)\"|(\\S+)")
    private val MARKS = Regex("\\p{M}+")
    private val YEAR = Regex("(19|20)\\d{2}")
    private val YM = Regex("(\\d{4})[-/.](\\d{1,2})")
    private val YMD = Regex("(\\d{4})[-/.](\\d{1,2})[-/.](\\d{1,2})")
    private val DMY = Regex("(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4})")
    private val DM = Regex("(\\d{1,2})\\.(\\d{1,2})\\.?")
    private val MY = Regex("(\\d{1,2})[./](\\d{4})")

    private val MONTHS: Map<String, Int> = buildMap {
        listOf(
            listOf("jan", "january", "januar"), listOf("feb", "february", "februar"),
            listOf("mar", "march", "marz", "maerz"), listOf("apr", "april"), listOf("may", "mai"),
            listOf("jun", "june", "juni"), listOf("jul", "july", "juli"), listOf("aug", "august"),
            listOf("sep", "sept", "september"), listOf("oct", "okt", "october", "oktober"),
            listOf("nov", "november"), listOf("dec", "dez", "december", "dezember"),
        ).forEachIndexed { i, names -> names.forEach { put(it, i + 1) } }
    }

    /** Lower case, without accents: "Zürich" and "zurich" are the same word. */
    fun fold(s: String): String {
        val lower = s.lowercase(Locale.ROOT)
        if (lower.all { it.code < 128 }) return lower
        return MARKS.replace(Normalizer.normalize(lower, Normalizer.Form.NFD), "").replace("ß", "ss")
    }

    fun parse(text: String): Query = Query(
        TOKEN.findAll(text).map { m ->
            val quoted = m.groups[1]?.value
            if (quoted != null) Token(fold(quoted.trim()), null) else Token(fold(m.groupValues[2]), parseDate(m.groupValues[2]))
        }.filter { it.text.isNotEmpty() }.toList()
    )

    fun parseDate(raw: String): DateFacet? {
        val s = raw.trim()
        fun facet(year: String?, month: String?, day: String?): DateFacet? {
            val y = year?.toInt()
            val mo = month?.toInt()
            val d = day?.toInt()
            val ok = (y == null || y in 1900..2100) && (mo == null || mo in 1..12) && (d == null || d in 1..31)
            return if (ok) DateFacet(y, mo, d) else null
        }
        YEAR.matchEntire(s)?.let { return facet(s, null, null) }
        YMD.matchEntire(s)?.let { return facet(it.groupValues[1], it.groupValues[2], it.groupValues[3]) }
        YM.matchEntire(s)?.let { return facet(it.groupValues[1], it.groupValues[2], null) }
        DMY.matchEntire(s)?.let { return facet(it.groupValues[3], it.groupValues[2], it.groupValues[1]) }
        DM.matchEntire(s)?.let { return facet(null, it.groupValues[2], it.groupValues[1]) }
        MY.matchEntire(s)?.let { return facet(it.groupValues[2], it.groupValues[1], null) }
        MONTHS[fold(s)]?.let { return DateFacet(null, it, null) }
        return null
    }

    fun matches(
        query: Query,
        name: String,
        place: String,
        description: String,
        taken: Long,
        zone: TimeZone = TimeZone.getDefault(),
    ): Boolean {
        if (query.tokens.isEmpty()) return true
        val haystack = fold("$name\n$place\n$description")
        return query.tokens.all { haystack.contains(it.text) || it.date?.matches(taken, zone) == true }
    }

    /** Files whose name starts with the first word come first. */
    fun nameStarts(query: Query, name: String): Boolean =
        query.tokens.firstOrNull()?.let { fold(name).startsWith(it.text) } == true
}
