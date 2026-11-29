package org.fossify.gallery.remote

/**
 * Remote media is addressed with a synthetic path so the rest of the app (which keys everything on
 * a String `path`) keeps working: `/webdav~/<accountId>/<dav path>`.
 * Example: `/webdav~/home/Photos/2024/IMG_0001.jpg`
 *
 * It deliberately looks like an ordinary absolute path: the app derives parents with `java.io.File(path).parent`
 * (folder grouping), which would mangle a `scheme://` prefix. The folder never exists on disk.
 */
object RemotePath {
    const val SCHEME = "/webdav~/"

    fun isRemote(path: String) = path.startsWith(SCHEME)

    fun build(accountId: String, davPath: String): String {
        require('/' !in accountId) { "accountId must not contain '/'" }
        val clean = davPath.trim('/')
        return if (clean.isEmpty()) "$SCHEME$accountId" else "$SCHEME$accountId/$clean"
    }

    /** @return accountId to dav path (always with a leading slash, "/" for the root) */
    fun parse(path: String): Pair<String, String> {
        require(isRemote(path)) { "Not a remote path: $path" }
        val rest = path.removePrefix(SCHEME)
        val slash = rest.indexOf('/')
        return if (slash < 0) rest to "/" else rest.substring(0, slash) to rest.substring(slash)
    }

    fun accountId(path: String) = parse(path).first

    fun davPath(path: String) = parse(path).second

    fun parent(path: String): String {
        val (acc, dav) = parse(path)
        val parentDav = dav.trimEnd('/').substringBeforeLast('/', "")
        return build(acc, parentDav)
    }

    fun name(path: String) = path.trimEnd('/').substringAfterLast('/')

    fun isHidden(name: String) = name.startsWith('.')
}
