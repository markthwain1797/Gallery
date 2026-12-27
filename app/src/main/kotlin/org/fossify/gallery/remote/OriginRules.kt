package org.fossify.gallery.remote

import java.util.Locale

enum class OriginKind { LOCAL, REMOTE, BOTH }

/** Decides where a file lives: a file with the same name on the other side (device / server) means "both". */
object OriginRules {
    fun index(names: List<String>): Set<String> = names.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }

    fun kindOf(isRemote: Boolean, name: String, local: Set<String>, remote: Set<String>): OriginKind {
        val hasTwin = name.lowercase(Locale.ROOT) in (if (isRemote) local else remote)
        return when {
            hasTwin -> OriginKind.BOTH
            isRemote -> OriginKind.REMOTE
            else -> OriginKind.LOCAL
        }
    }
}
