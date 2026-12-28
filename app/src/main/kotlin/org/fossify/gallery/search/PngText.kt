package org.fossify.gallery.search

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Inflater

/** Text of a PNG: tEXt / zTXt / iTXt chunks (Description, Comment, ...), XMP in iTXt, and the eXIf chunk. */
object PngText {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private const val MAX_CHUNK = 2_000_000
    private const val TAIL = 256 * 1024
    private val WANTED = setOf("description", "comment", "title", "subject", "keywords", "caption", "abstract", "imagedescription")
    private val TEXT_TYPES = setOf("tEXt", "zTXt", "iTXt", "eXIf")

    fun read(source: ByteSource): List<String> = walk(source).first

    /** The XMP packets themselves (usually one), for tools that want to carry them over. */
    fun packets(source: ByteSource): List<String> = walk(source).second

    private fun walk(source: ByteSource): Pair<List<String>, List<String>> {
        val src = HeadCachedSource(source)
        if (!src.read(0, 8).contentEquals(SIGNATURE)) return emptyList<String>() to emptyList()
        val out = ArrayList<String>()
        val packets = ArrayList<String>()
        var pos = 8L
        var firstData = -1L
        for (i in 0 until 200) {
            val header = src.read(pos, 8)
            if (header.size < 8) break
            val len = ByteBuffer.wrap(header, 0, 4).int.toLong() and 0xFFFFFFFFL
            val type = String(header, 4, 4, Charsets.ISO_8859_1)
            if (type == "IDAT") { firstData = pos; break }
            if (type == "IEND") break
            if (type in TEXT_TYPES && len <= MAX_CHUNK) out += parseChunk(type, src.read(pos + 8, len.toInt()), packets)
            pos += 12 + len
        }
        if (firstData >= 0) out += scanTail(src, firstData, packets)
        return out.map { it.trim() }.filter { it.isNotEmpty() } to packets
    }

    /** Chunks after the image data: find them by their type and check the CRC, since the chunk borders are unknown. */
    private fun scanTail(src: ByteSource, firstData: Long, packets: MutableList<String>): List<String> {
        val length = src.length
        if (length <= 0) return emptyList()
        val start = maxOf(firstData, length - TAIL)
        val tail = src.read(start, (length - start).toInt())
        val out = ArrayList<String>()
        for (i in 4 until tail.size - 8) {
            val type = String(tail, i, 4, Charsets.ISO_8859_1)
            if (type !in TEXT_TYPES) continue
            val len = ByteBuffer.wrap(tail, i - 4, 4).int.toLong() and 0xFFFFFFFFL
            if (len > MAX_CHUNK || i + 4 + len + 4 > tail.size) continue
            val crc = CRC32().apply { update(tail, i, 4 + len.toInt()) }.value
            val stored = ByteBuffer.wrap(tail, i + 4 + len.toInt(), 4).int.toLong() and 0xFFFFFFFFL
            if (crc == stored) out += parseChunk(type, tail.copyOfRange(i + 4, i + 4 + len.toInt()), packets)
        }
        return out
    }

    private fun parseChunk(type: String, data: ByteArray, packets: MutableList<String>): List<String> = try {
        when (type) {
            "eXIf" -> TiffText.read(data)
            "tEXt" -> {
                val k = data.indexOf(0)
                keyword(String(data, 0, maxOf(k, 0), Charsets.ISO_8859_1), String(data, k + 1, data.size - k - 1, Charsets.ISO_8859_1))
            }
            "zTXt" -> {
                val k = data.indexOf(0)
                if (k < 0 || k + 2 > data.size) emptyList()
                else keyword(String(data, 0, k, Charsets.ISO_8859_1), String(inflate(data.copyOfRange(k + 2, data.size)), Charsets.ISO_8859_1))
            }
            "iTXt" -> itxt(data, packets)
            else -> emptyList()
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun itxt(data: ByteArray, packets: MutableList<String>): List<String> {
        val k = data.indexOf(0)
        if (k < 0 || k + 3 > data.size) return emptyList()
        val name = String(data, 0, k, Charsets.UTF_8)
        val compressed = data[k + 1].toInt() == 1
        val lang = data.indexOf(0, k + 3)
        if (lang < 0) return emptyList()
        val translated = data.indexOf(0, lang + 1)
        if (translated < 0) return emptyList()
        val body = data.copyOfRange(translated + 1, data.size)
        val text = String(if (compressed) inflate(body) else body, Charsets.UTF_8)
        if (name == "XML:com.adobe.xmp") {
            packets += text
            return XmpText.extract(text).split('\n')
        }
        return keyword(name, text)
    }

    private fun keyword(name: String, text: String): List<String> =
        if (name.lowercase().replace(" ", "") in WANTED) listOf(text) else emptyList()

    private fun inflate(input: ByteArray): ByteArray {
        val inflater = Inflater()
        inflater.setInput(input)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!inflater.finished() && out.size() < MAX_CHUNK) {
            val n = inflater.inflate(buf)
            if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            out.write(buf, 0, n)
        }
        inflater.end()
        return out.toByteArray()
    }

    private fun ByteArray.indexOf(value: Int, from: Int = 0): Int {
        for (i in from until size) if (this[i].toInt() == value) return i
        return -1
    }
}
