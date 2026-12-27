package org.fossify.gallery.search

/**
 * Turns the stored description into the text the search looks through: the line labels ("Keywords:", "Location:",
 * "OCR:", "Faces:") and face GUIDs are dropped so that they cannot match, then the text is folded for matching.
 */
object SearchText {
    private val LABEL = Regex("^\\s*(keywords|location|ocr|faces)\\s*:\\s*", RegexOption.IGNORE_CASE)
    private val GUID = Regex("\\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\\b")
    private val SPACES = Regex("[ \\t]+")

    fun build(raw: String): String {
        val cleaned = raw.lineSequence()
            .map { GUID.replace(LABEL.replace(it, ""), " ") }
            .joinToString("\n")
            .replace(SPACES, " ")
            .trim()
        if (cleaned.isEmpty()) return ""
        val plain = MediaSearch.fold(cleaned)
        val german = MediaSearch.foldDe(cleaned)
        return if (plain == german) plain else plain + "\n" + german
    }
}
