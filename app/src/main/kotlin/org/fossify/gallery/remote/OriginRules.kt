package org.fossify.gallery.remote

import java.util.Locale

enum class OriginKind { LOCAL, REMOTE, BOTH }

/** Decides where a file lives. Same name (and size, unless [nameOnly]) on the other side means "both". */
object OriginRules {
    /** name (lower case) -> sizes of the files with that name */
    fun index(files: List<Pair<String, Long>>): Map<String, Set<Long>> {
        val out = HashMap<String, MutableSet<Long>>()
        for ((name, size) in files) out.getOrPut(name.lowercase(Locale.ROOT)) { HashSet() }.add(size)
        return out
    }

    fun kindOf(
        isRemote: Boolean,
        name: String,
        size: Long,
        local: Map<String, Set<Long>>,
        remote: Map<String, Set<Long>>,
        nameOnly: Boolean,
    ): OriginKind {
        val otherSide = (if (isRemote) local else remote)[name.lowercase(Locale.ROOT)]
        val hasTwin = otherSide != null && (nameOnly || size <= 0 || otherSide.any { it <= 0 || it == size })
        return when {
            hasTwin -> OriginKind.BOTH
            isRemote -> OriginKind.REMOTE
            else -> OriginKind.LOCAL
        }
    }
}
