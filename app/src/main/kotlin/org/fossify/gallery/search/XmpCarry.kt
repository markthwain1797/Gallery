package org.fossify.gallery.search

import java.nio.ByteBuffer
import java.util.zip.CRC32

/**
 * Keeps the XMP of an image when the editor saves a new, re-encoded file: the packet is read from the original before
 * it is overwritten and written into the result. The complete packet is carried over. Only when a JPEG segment cannot
 * hold it (limit 64 KB) the reduced packet ([slim]: text fields and the indexing tool's elements) is written instead.
 */
object XmpCarry {
    private val GIDX_NAMESPACE = "https://kober.casa/ns/gidx/"
    private val TEXT_ELEMENTS = listOf(
        "dc:title", "dc:description", "dc:subject", "photoshop:Headline", "photoshop:Country", "photoshop:State",
        "photoshop:City", "photoshop:Location", "Iptc4xmpCore:Location", "lr:hierarchicalSubject",
    )
    private val KNOWN_NAMESPACES = mapOf(
        "dc" to "http://purl.org/dc/elements/1.1/",
        "photoshop" to "http://ns.adobe.com/photoshop/1.0/",
        "Iptc4xmpCore" to "http://iptc.org/std/Iptc4xmpCore/1.0/xmlns/",
        "lr" to "http://ns.adobe.com/lightroom/1.0/",
    )
    private val XMLNS = Regex("xmlns:(\\w+)\\s*=\\s*[\"']([^\"']*)[\"']")
    private val XMP_HEADER = "http://ns.adobe.com/xap/1.0/\u0000".toByteArray(Charsets.ISO_8859_1)
    private val XMP_EXTENSION_HEADER = "http://ns.adobe.com/xmp/extension/\u0000".toByteArray(Charsets.ISO_8859_1)
    private val PNG_SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
    private const val MAX_JPEG_SEGMENT_PAYLOAD = 65_533

    /** What is carried over: the XMP packet and, for a JPEG, the segments of its extended XMP. */
    class Data(val packet: String, val extension: List<ByteArray> = emptyList())

    fun capture(source: ByteSource): Data? {
        val packet = find(source) ?: return null
        val head = source.read(0, 2)
        val isJpeg = head.size == 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte()
        return Data(packet, if (isJpeg) JpegText.extensionSegments(source) else emptyList())
    }

    /** The first XMP packet of an image, found by the file structure; null if there is none. */
    fun find(source: ByteSource): String? {
        val head = source.read(0, 12)
        val packets = when {
            head.size >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() -> JpegText.packets(source)
            head.size >= 8 && head.copyOf(8).contentEquals(PNG_SIGNATURE) -> PngText.packets(source)
            head.size >= 12 && String(head, 0, 4, Charsets.ISO_8859_1) == "RIFF" -> WebpText.packets(source)
            else -> listOfNotNull(sniff(source))
        }
        return packets.firstOrNull()
    }

    private fun sniff(source: ByteSource): String? {
        val length = source.length
        XmpSniffer.find(source.read(0, XmpSniffer.CHUNK))?.let { return it }
        if (length <= XmpSniffer.CHUNK) return null
        val tailStart = maxOf(XmpSniffer.CHUNK.toLong(), length - XmpSniffer.CHUNK)
        return XmpSniffer.find(source.read(tailStart, (length - tailStart).toInt()))
    }

    /** A minimal packet with the text fields and the indexing tool's own elements, or null if the original has none. */
    fun slim(packet: String): String? {
        val namespaces = XMLNS.findAll(packet).associate { it.groupValues[1] to it.groupValues[2] }
        val gidx = namespaces.filterValues { it.startsWith(GIDX_NAMESPACE) }.keys
        val names = TEXT_ELEMENTS.map { Regex.escape(it) } + gidx.map { Regex.escape(it) + ":\\w+" }
        val element = Regex("<(" + names.joinToString("|") + ")\\b[^>]*?(?:/>|>.*?</\\1>)", RegexOption.DOT_MATCHES_ALL)
        val found = element.findAll(packet).map { it.value }.toList()
        if (found.isEmpty()) return null
        val prefixes = found.flatMap { Regex("</?(\\w+):").findAll(it).map { m -> m.groupValues[1] }.toList() }.toSortedSet() - "rdf" - "xml"
        val declarations = prefixes.mapNotNull { p -> (namespaces[p] ?: KNOWN_NAMESPACES[p])?.let { " xmlns:$p=\"$it\"" } }.joinToString("")
        return buildString {
            append("<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n")
            append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">\n")
            append(" <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n")
            append("  <rdf:Description rdf:about=\"\"").append(declarations).append(">\n")
            found.forEach { append(it).append('\n') }
            append("  </rdf:Description>\n </rdf:RDF>\n</x:xmpmeta>\n<?xpacket end=\"w\"?>")
        }
    }

    /** The image with the whole packet, or with the reduced one if the whole does not fit; null if nothing can be written. */
    fun insertBest(image: ByteArray, data: Data): ByteArray? =
        insert(image, data.packet, data.extension) ?: slim(data.packet)?.let { insert(image, it) }

    /** The image with the packet written into it; null if the format is not supported or the packet does not fit. */
    fun insert(image: ByteArray, packet: String, extension: List<ByteArray> = emptyList()): ByteArray? = when {
        image.size >= 2 && image[0] == 0xFF.toByte() && image[1] == 0xD8.toByte() -> insertJpeg(image, packet, extension)
        image.size >= 8 && image.copyOf(8).contentEquals(PNG_SIGNATURE) -> insertPng(image, packet)
        else -> null
    }

    /** JPEG wants the packet in its "xpacket" wrapper; a packet found without one (HEIC) gets it. */
    private fun wrapped(packet: String): String =
        if (packet.contains("<?xpacket begin")) packet
        else "<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n" + packet.trim() + "\n<?xpacket end=\"w\"?>"

    fun insertJpeg(jpeg: ByteArray, packet: String, extension: List<ByteArray> = emptyList()): ByteArray? {
        val payload = XMP_HEADER + wrapped(packet).toByteArray(Charsets.UTF_8)
        if (payload.size > MAX_JPEG_SEGMENT_PAYLOAD) return null
        val kept = ArrayList<ByteArray>()
        var pos = 2
        while (pos + 4 <= jpeg.size && jpeg[pos] == 0xFF.toByte()) {
            val marker = jpeg[pos + 1].toInt() and 0xFF
            if (marker !in 0xE0..0xEF) break
            val length = ((jpeg[pos + 2].toInt() and 0xFF) shl 8) or (jpeg[pos + 3].toInt() and 0xFF)
            val end = pos + 2 + length
            if (length < 2 || end > jpeg.size) return null
            val isXmp = marker == 0xE1 && (startsWith(jpeg, pos + 4, XMP_HEADER) || startsWith(jpeg, pos + 4, XMP_EXTENSION_HEADER))
            if (!isXmp) kept += jpeg.copyOfRange(pos, end)
            pos = end
        }
        val segment = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), ((payload.size + 2) shr 8).toByte(), (payload.size + 2).toByte()) + payload
        val out = java.io.ByteArrayOutputStream(jpeg.size + segment.size)
        out.write(jpeg, 0, 2)
        kept.forEach { out.write(it) }
        out.write(segment)
        extension.forEach { out.write(it) }
        out.write(jpeg, pos, jpeg.size - pos)
        return out.toByteArray()
    }

    fun insertPng(png: ByteArray, packet: String): ByteArray? {
        val body = "XML:com.adobe.xmp".toByteArray(Charsets.UTF_8) + byteArrayOf(0, 0, 0, 0, 0) + packet.toByteArray(Charsets.UTF_8)
        val chunk = chunk("iTXt", body)
        val out = java.io.ByteArrayOutputStream(png.size + chunk.size)
        out.write(png, 0, 8)
        var pos = 8
        var inserted = false
        while (pos + 12 <= png.size) {
            val length = ByteBuffer.wrap(png, pos, 4).int
            val type = String(png, pos + 4, 4, Charsets.ISO_8859_1)
            val end = pos + 12 + length
            if (length < 0 || end > png.size) return null
            if (type == "IDAT" && !inserted) {
                out.write(chunk)
                inserted = true
            }
            val isXmp = type == "iTXt" && length >= 17 && String(png, pos + 8, 17, Charsets.UTF_8) == "XML:com.adobe.xmp"
            if (!isXmp) out.write(png, pos, end - pos)
            pos = end
        }
        return if (inserted) out.toByteArray() else null
    }

    private fun chunk(type: String, data: ByteArray): ByteArray {
        val body = type.toByteArray(Charsets.ISO_8859_1) + data
        val crc = CRC32().apply { update(body) }.value
        return ByteBuffer.allocate(8 + data.size + 4).putInt(data.size).put(body).putInt(crc.toInt()).array()
    }

    private fun startsWith(bytes: ByteArray, offset: Int, prefix: ByteArray): Boolean =
        offset + prefix.size <= bytes.size && prefix.indices.all { bytes[offset + it] == prefix[it] }
}
