package org.fossify.gallery.search

/** Pulls the human-readable text (title, description, keywords, place names) out of an XMP packet. */
object XmpText {
    private val ELEMENTS = listOf(
        "dc:title", "dc:description", "dc:subject", "photoshop:Headline", "photoshop:Country",
        "photoshop:State", "photoshop:City", "photoshop:Location", "Iptc4xmpCore:Location", "lr:hierarchicalSubject",
    )
    private val ELEMENT = Regex("<(" + ELEMENTS.joinToString("|") { Regex.escape(it) } + ")\\b[^>]*>(.*?)</\\1>", RegexOption.DOT_MATCHES_ALL)
    private val TAGS = Regex("<[^>]+>")
    private val ENTITY = Regex("&(#x?[0-9a-fA-F]+|amp|lt|gt|quot|apos);")

    fun extract(xmp: String): String {
        val parts = LinkedHashSet<String>()
        for (m in ELEMENT.findAll(xmp)) {
            val inner = m.groupValues[2]
            val items = Regex("<rdf:li\\b[^>]*>(.*?)</rdf:li>", RegexOption.DOT_MATCHES_ALL).findAll(inner).map { it.groupValues[1] }.toList()
            (if (items.isEmpty()) listOf(inner) else items).forEach { raw ->
                val text = decode(TAGS.replace(raw, " ")).lines().map { it.replace(Regex("[ \\t\\u000C]+"), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
                if (text.isNotEmpty()) parts.add(text)
            }
        }
        return parts.joinToString("\n")
    }

    private fun decode(s: String): String = ENTITY.replace(s) { m ->
        when (val e = m.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> {
                val code = if (e[1] == 'x' || e[1] == 'X') e.substring(2).toIntOrNull(16) else e.substring(1).toIntOrNull()
                if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
            }
        }
    }
}
