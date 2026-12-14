package org.fossify.gallery.remote

/** Synthetic path for remote media: `/webdav~/<accountId>/<dav path>`. */
object RemotePath {
    const val SCHEME = "/webdav~/"

    fun isRemote(path: String) = path.startsWith(SCHEME)

    fun build(accountId: String, davPath: String): String {
        require('/' !in accountId) { "accountId must not contain '/'" }
        val clean = davPath.trim('/')
        return if (clean.isEmpty()) "$SCHEME$accountId" else "$SCHEME$accountId/$clean"
    }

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
