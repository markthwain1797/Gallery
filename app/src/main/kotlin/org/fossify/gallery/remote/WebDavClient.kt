package org.fossify.gallery.remote

import okhttp3.Dispatcher
import android.net.Uri
import android.util.Xml
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit

data class DavEntry(
    val path: String,          // dav path, leading slash, no trailing slash
    val isDir: Boolean,
    val size: Long,
    val modified: Long,        // epoch millis, 0 if unknown
    val created: Long,         // DAV:creationdate in epoch millis, 0 if the server does not report it
    val etag: String?,         // raw value, quotes kept (needed verbatim for If-Match)
    val contentType: String?,
) {
    val name get() = path.substringAfterLast('/')
}

class DavException(val code: Int, message: String) : IOException("HTTP $code: $message")

/** Thrown when the server file changed since we downloaded it (If-Match / etag check failed). */
class DavConflictException(path: String) : IOException("Remote file changed: $path")

/**
 * Minimal blocking WebDAV client (RFC 4918) - plain PROPFIND/GET/PUT/MOVE/DELETE/MKCOL, no server-specific
 * extensions, so it behaves the same against FileBrowser Quantum, Nextcloud, nginx, rclone serve, etc.
 * All calls are blocking: use from a background thread.
 */
class WebDavClient(account: RemoteAccount, private val http: OkHttpClient = defaultHttp) {
    private val base: HttpUrl = account.baseUrl.trimEnd('/').plus("/").toHttpUrl()
    private val basePath = Uri.decode(base.encodedPath).trimEnd('/')
    val authHeader: String = Credentials.basic(account.username, account.password, Charsets.UTF_8)
    val okHttp: OkHttpClient get() = http

    fun url(davPath: String): HttpUrl {
        val b = base.newBuilder()
        davPath.split('/').filter { it.isNotEmpty() }.forEach { b.addPathSegment(it) }
        return b.build()
    }

    private fun request(url: HttpUrl) = Request.Builder().url(url).header("Authorization", authHeader)

    // ---------- read ----------

    /** Lists the direct children of a collection (the collection itself is not included). */
    fun list(davPath: String): List<DavEntry> = propfind(davPath, depth = 1).filter { !it.samePath(davPath) }

    /** Properties of a single resource, or null if it does not exist. */
    fun stat(davPath: String): DavEntry? = try {
        propfind(davPath, depth = 0).firstOrNull()
    } catch (e: DavException) {
        if (e.code == 404) null else throw e
    }

    private fun propfind(davPath: String, depth: Int): List<DavEntry> {
        val req = request(url(davPath))
            .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml".toMediaType()))
            .header("Depth", depth.toString())
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code != 207) throw DavException(resp.code, resp.message)
            return parseMultistatus(resp.body.byteStream())
        }
    }

    /** Caller must close the response. [range] is inclusive; servers that ignore Range answer 200 with the full body. */
    fun get(davPath: String, range: LongRange? = null): Response {
        val b = request(url(davPath)).get()
        if (range != null) b.header("Range", "bytes=${range.first}-${range.last}")
        val resp = http.newCall(b.build()).execute()
        if (!resp.isSuccessful) {
            resp.close()
            throw DavException(resp.code, resp.message)
        }
        return resp
    }

    /**
     * Reads at most [length] bytes starting at [start]. Safe against servers that ignore Range: from offset 0 the
     * first bytes are still right (and the rest is not read), from any other offset it fails instead of returning
     * the wrong data.
     */
    fun readRange(davPath: String, start: Long, length: Int): ByteArray =
        get(davPath, start until start + length).use { resp ->
            if (start > 0 && resp.code != 206) throw IOException("Server does not support range requests")
            val input = resp.body.byteStream()
            val buf = ByteArray(length)
            var n = 0
            while (n < length) {
                val r = input.read(buf, n, length - n)
                if (r < 0) break
                n += r
            }
            if (n == length) buf else buf.copyOf(n)
        }

    /** Downloads to [dest] (via a temp file) and returns the etag the server reported for it. */
    fun download(davPath: String, dest: File): String? {
        val tmp = File(dest.parentFile, "${dest.name}.${UUID.randomUUID()}.part")
        dest.parentFile?.mkdirs()
        get(davPath).use { resp ->
            try {
                resp.body.byteStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (!tmp.renameTo(dest)) throw IOException("Cannot move $tmp to $dest")
            } finally {
                tmp.delete() // no-op after a successful rename
            }
            return resp.header("ETag")
        }
    }

    // ---------- write ----------

    /**
     * Safely replaces a remote file: verifies the etag we edited from, uploads to a hidden temp name next to
     * it, then MOVEs over the original. A cut connection can therefore never leave a half-written original.
     * @return the new etag (may be null if the server does not report one)
     */
    fun replace(davPath: String, file: File, contentType: String, expectedEtag: String?): String? {
        if (expectedEtag != null && stat(davPath)?.etag != expectedEtag) throw DavConflictException(davPath)
        val tmpPath = davPath.substringBeforeLast('/') + "/.upload-${UUID.randomUUID()}.tmp"
        put(tmpPath, file, contentType)
        try {
            move(tmpPath, davPath, overwrite = true)
        } catch (e: Exception) {
            runCatching { delete(tmpPath) }
            throw e
        }
        return stat(davPath)?.etag
    }

    /** @param mtimeMillis sent as X-OC-Mtime (understood by Nextcloud/ownCloud/FileBrowser Quantum, ignored elsewhere) */
    fun put(davPath: String, file: File, contentType: String, mtimeMillis: Long? = null) {
        val builder = request(url(davPath)).put(file.asRequestBody(contentType.toMediaType()))
        if (mtimeMillis != null && mtimeMillis > 0) builder.header("X-OC-Mtime", (mtimeMillis / 1000).toString())
        val req = builder.build()
        http.newCall(req).execute().use { if (it.code !in 200..204) throw DavException(it.code, it.message) }
    }

    fun move(fromDav: String, toDav: String, overwrite: Boolean = false) {
        mkcols(toDav.substringBeforeLast('/'))
        val req = request(url(fromDav))
            .method("MOVE", null)
            .header("Destination", url(toDav).toString())
            .header("Overwrite", if (overwrite) "T" else "F")
            .build()
        http.newCall(req).execute().use {
            when (it.code) {
                201, 204 -> Unit
                412 -> throw DavConflictException(toDav) // destination exists and Overwrite: F
                else -> throw DavException(it.code, it.message)
            }
        }
    }

    fun delete(davPath: String) {
        http.newCall(request(url(davPath)).delete().build()).execute().use {
            if (it.code !in 200..204 && it.code != 404) throw DavException(it.code, it.message)
        }
    }

    /** Creates a collection and all missing parents (MKCOL on an existing collection answers 405 - fine). */
    fun mkcols(davPath: String) {
        var cur = ""
        for (seg in davPath.split('/').filter { it.isNotEmpty() }) {
            cur += "/$seg"
            val req = request(url(cur)).method("MKCOL", null).build()
            http.newCall(req).execute().use {
                if (it.code !in listOf(200, 201, 405)) throw DavException(it.code, it.message)
            }
        }
    }

    // ---------- parsing ----------

    private fun DavEntry.samePath(other: String) = path.trim('/') == other.trim('/')

    private class Props {
        var ok = false
        var dir = false
        var size = 0L
        var modified = 0L
        var created = 0L
        var etag: String? = null
        var type: String? = null
    }

    internal fun parseMultistatus(stream: InputStream): List<DavEntry> {
        val p = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(stream, null)
        }
        val out = ArrayList<DavEntry>()
        var href: String? = null
        var merged: Props? = null
        var ps: Props? = null
        var event = p.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                when (p.name) {
                    "response" -> { href = null; merged = Props() }
                    "href" -> if (ps == null) href = p.nextText()
                    "propstat" -> ps = Props()
                    "status" -> ps?.ok = p.nextText().contains(" 200")
                    "getlastmodified" -> ps?.modified = parseDate(p.nextText())
                    "creationdate" -> ps?.created = parseCreation(p.nextText())
                    "getcontentlength" -> ps?.size = p.nextText().trim().toLongOrNull() ?: 0L
                    "getetag" -> ps?.etag = p.nextText().trim().removePrefix("W/")
                    "getcontenttype" -> ps?.type = p.nextText().trim()
                    "collection" -> ps?.dir = true
                }
            } else if (event == XmlPullParser.END_TAG) {
                when (p.name) {
                    // A response can carry several propstat blocks (200 for known props, 404 for the rest):
                    // only the successful ones count.
                    "propstat" -> {
                        val cur = ps
                        val m = merged
                        if (cur != null && m != null && cur.ok) {
                            m.dir = m.dir || cur.dir
                            if (cur.size != 0L) m.size = cur.size
                            if (cur.modified != 0L) m.modified = cur.modified
                            if (cur.created != 0L) {
                                m.created = cur.created
                                sawCreationDate = true
                            }
                            cur.etag?.let { m.etag = it }
                            cur.type?.let { m.type = it }
                        }
                        ps = null
                    }
                    "response" -> {
                        val h = href
                        val m = merged
                        if (h != null && m != null) {
                            out += DavEntry(toDavPath(h), m.dir, m.size, m.modified, m.created, m.etag, m.type)
                        }
                        href = null
                        merged = null
                    }
                }
            }
            event = p.next()
        }
        return out
    }

    private fun toDavPath(href: String): String {
        val encodedPath = href.toHttpUrlOrNull()?.encodedPath ?: href.substringBefore('?')
        var path = Uri.decode(encodedPath) // Uri.decode keeps '+' literal, unlike URLDecoder
        if (basePath.isNotEmpty() && path.startsWith(basePath)) path = path.removePrefix(basePath)
        return "/" + path.trim('/')
    }

    /** True once any listing contained DAV:creationdate, i.e. this server can tell creation from modification time. */
    @Volatile
    var sawCreationDate = false
        private set

    /** DAV:creationdate is ISO 8601 per RFC 4918; a few servers send an HTTP date instead. */
    private fun parseCreation(s: String): Long = try {
        OffsetDateTime.parse(s.trim()).toInstant().toEpochMilli()
    } catch (e: Exception) {
        parseDate(s)
    }

    private fun parseDate(s: String): Long = try {
        OffsetDateTime.parse(s.trim(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    } catch (e: Exception) {
        0L
    }

    companion object {
        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8"?>
<d:propfind xmlns:d="DAV:"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/><d:getetag/><d:getcontenttype/><d:creationdate/></d:prop></d:propfind>"""

        val defaultHttp: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .dispatcher(Dispatcher().apply { maxRequests = 48; maxRequestsPerHost = 16 }) // default is 5 per host
                .build()
        }
    }
}
