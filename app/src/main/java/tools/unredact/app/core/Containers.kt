package tools.unredact.app.core

/**
 * Container walkers: pull the metadata blocks out of JPEG / PNG / WebP / HEIF / GIF
 * without decoding pixels. Everything is bounds-checked; malformed files yield partial results.
 */
class Blocks {
    var format = "unknown"
    var width = 0
    var height = 0
    val exif = mutableListOf<Pair<ByteArray, String>>()      // TIFF payload + source label
    val xmp = mutableListOf<Pair<String, String>>()
    var iptc: ByteArray? = null
    var icc: ByteArray? = null
    val comments = mutableListOf<Pair<String, String>>()
    val textChunks = mutableListOf<Pair<String, String>>()   // key -> value (PNG tEXt/iTXt etc.)
    var pngTime: String? = null
    var hasMpf = false
    var c2pa: String? = null                                  // source label if a C2PA/JUMBF manifest is present
    var trailer: ByteArray = ByteArray(0)
    val otherApp = mutableListOf<String>()
}

private fun ByteArray.ascii(from: Int, len: Int): String =
    if (from < 0 || from + len > size) "" else String(this, from, len, Charsets.ISO_8859_1)

private fun ByteArray.be16(i: Int) = (this[i].u() shl 8) or this[i + 1].u()
private fun ByteArray.be32(i: Int): Long = (this[i].u().toLong() shl 24) or (this[i + 1].u().toLong() shl 16) or (this[i + 2].u().toLong() shl 8) or this[i + 3].u().toLong()
private fun ByteArray.le32(i: Int): Long = this[i].u().toLong() or (this[i + 1].u().toLong() shl 8) or (this[i + 2].u().toLong() shl 16) or (this[i + 3].u().toLong() shl 24)
private fun ByteArray.le24(i: Int): Int = this[i].u() or (this[i + 1].u() shl 8) or (this[i + 2].u() shl 16)
private fun ByteArray.startsWith(prefix: String, at: Int = 0) = ascii(at, prefix.length) == prefix

fun sniff(raw: ByteArray): String = when {
    raw.size >= 3 && raw[0] == 0xFF.toByte() && raw[1] == 0xD8.toByte() -> "JPEG"
    raw.size >= 8 && raw.startsWith("\u0089PNG\r\n\u001a\n") -> "PNG"
    raw.size >= 12 && raw.startsWith("RIFF") && raw.startsWith("WEBP", 8) -> "WEBP"
    raw.size >= 12 && raw.startsWith("ftyp", 4) -> raw.ascii(8, 4).let { b ->
        if (b in setOf("avif", "avis")) "AVIF" else "HEIF"
    }
    raw.size >= 6 && (raw.startsWith("GIF87a") || raw.startsWith("GIF89a")) -> "GIF"
    else -> "unknown"
}

fun extractBlocks(raw: ByteArray): Blocks {
    val b = Blocks()
    b.format = sniff(raw)
    when (b.format) {
        "JPEG" -> safe { jpeg(raw, b) }
        "PNG" -> safe { png(raw, b) }
        "WEBP" -> safe { webp(raw, b) }
        "HEIF", "AVIF" -> safe { heif(raw, b) }
        "GIF" -> safe { gif(raw, b) }
    }
    if (b.xmp.isEmpty() && b.format != "unknown") findXmp(raw)?.let { b.xmp += it to "XMP" }
    return b
}

// ------------------------------------------------------------------------------------ JPEG
private val SOF = setOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)

/** (width, height) from a JPEG's SOF marker, or null. */
fun jpegSize(raw: ByteArray): Pair<Int, Int>? {
    var i = 2
    while (i + 9 < raw.size) {
        if (raw[i] != 0xFF.toByte()) return null
        val m = raw[i + 1].u()
        if (m == 0xFF) { i++; continue }
        if (m == 0xD8 || m in 0xD0..0xD7 || m == 0x01) { i += 2; continue }
        if (m == 0xD9 || m == 0xDA) return null
        val len = raw.be16(i + 2)
        if (m in SOF) return raw.be16(i + 7) to raw.be16(i + 5)
        i += 2 + len
    }
    return null
}

/** Port of image._jpeg_end: walk markers to the real end (EOI) of the primary image. */
fun jpegEnd(raw: ByteArray): Int? {
    var i = 2
    val n = raw.size
    while (i < n - 1) {
        if (raw[i] != 0xFF.toByte()) return null
        val m = raw[i + 1].u()
        if (m == 0xFF) { i += 1; continue }
        if (m == 0xD9) return i + 2
        if (m in 0xD0..0xD7 || m == 0x01) { i += 2; continue }
        if (i + 4 > n) return null
        val seg = raw.be16(i + 2)
        i += 2 + seg
        if (m == 0xDA) {
            while (true) {
                var j = i
                while (j < n && raw[j] != 0xFF.toByte()) j++
                if (j >= n - 1) return null
                val nb = raw[j + 1].u()
                if (nb == 0 || nb in 0xD0..0xD7 || nb == 0xFF) { i = if (nb == 0xFF) j + 1 else j + 2; continue }
                i = j
                break
            }
        }
    }
    return null
}

private fun jpeg(raw: ByteArray, b: Blocks) {
    jpegSize(raw)?.let { (w, h) -> b.width = w; b.height = h }
    var i = 2
    var extXmp = StringBuilder()
    while (i + 4 <= raw.size) {
        if (raw[i] != 0xFF.toByte()) break
        val m = raw[i + 1].u()
        if (m == 0xFF) { i++; continue }
        if (m == 0xD8 || m in 0xD0..0xD7 || m == 0x01) { i += 2; continue }
        if (m == 0xDA || m == 0xD9) break
        val len = raw.be16(i + 2)
        val s = i + 4
        val e = minOf(raw.size, i + 2 + len)
        if (len < 2) break
        when {
            m == 0xE1 && raw.startsWith("Exif\u0000\u0000", s) -> b.exif += raw.copyOfRange(s + 6, e) to "EXIF"
            m == 0xE1 && raw.startsWith("http://ns.adobe.com/xap/1.0/\u0000", s) ->
                b.xmp += String(raw, s + 29, e - s - 29, Charsets.UTF_8) to "XMP"
            m == 0xE1 && raw.startsWith("http://ns.adobe.com/xmp/extension/\u0000", s) ->
                extXmp.append(String(raw, minOf(e, s + 35 + 40), maxOf(0, e - s - 75), Charsets.UTF_8))
            m == 0xED && raw.startsWith("Photoshop 3.0\u0000", s) -> b.iptc = photoshopIptc(raw.copyOfRange(s + 14, e))
            m == 0xE2 && raw.startsWith("ICC_PROFILE\u0000", s) ->
                b.icc = (b.icc ?: ByteArray(0)) + raw.copyOfRange(s + 14, e)
            m == 0xE2 && raw.startsWith("MPF\u0000", s) -> b.hasMpf = true
            m == 0xEB && (raw.startsWith("JP", s)) -> b.c2pa = "JPEG APP11 (JUMBF)"
            m == 0xFE -> b.comments += String(raw, s, e - s, Charsets.UTF_8).trimEnd('\u0000') to "JPEG comment"
            m in 0xE3..0xEF && m != 0xEE -> b.otherApp += "APP${m - 0xE0}"
        }
        i += 2 + len
    }
    if (extXmp.isNotEmpty()) b.xmp += extXmp.toString() to "Extended XMP"
    val end = jpegEnd(raw)
    if (end != null && end < raw.size) b.trailer = raw.copyOfRange(end, raw.size)
}

/** Photoshop image-resource blocks; resource 0x0404 holds IPTC-IIM. */
private fun photoshopIptc(d: ByteArray): ByteArray? {
    var i = 0
    while (i + 12 <= d.size && d.startsWith("8BIM", i)) {
        val id = d.be16(i + 4)
        val nameLen = d[i + 6].u()
        var p = i + 7 + nameLen
        if ((nameLen + 1) % 2 == 1) p++
        if (p + 4 > d.size) return null
        val size = d.be32(p).toInt()
        p += 4
        if (size < 0 || p + size > d.size) return null
        if (id == 0x0404) return d.copyOfRange(p, p + size)
        i = p + size + (size and 1)
    }
    return null
}

// ------------------------------------------------------------------------------------- PNG
private fun png(raw: ByteArray, b: Blocks) {
    var i = 8
    while (i + 12 <= raw.size) {
        val len = raw.be32(i).toInt()
        val type = raw.ascii(i + 4, 4)
        val s = i + 8
        if (len < 0 || s + len > raw.size) break
        val data = raw.copyOfRange(s, s + len)
        when (type) {
            "IHDR" -> if (len >= 8) { b.width = data.be32(0).toInt(); b.height = data.be32(4).toInt() }
            "eXIf" -> b.exif += data to "PNG eXIf"
            "iCCP" -> safe {
                val z = data.indexOf(0)
                b.icc = inflate(data.copyOfRange(z + 2, data.size))
            }
            "tEXt" -> {
                val z = data.indexOf(0).takeIf { it >= 0 } ?: data.size
                textChunk(b, String(data, 0, z, Charsets.ISO_8859_1),
                    if (z < data.size) String(data, z + 1, data.size - z - 1, Charsets.ISO_8859_1) else "")
            }
            "zTXt" -> safe {
                val z = data.indexOf(0)
                textChunk(b, String(data, 0, z, Charsets.ISO_8859_1),
                    String(inflate(data.copyOfRange(z + 2, data.size)), Charsets.ISO_8859_1))
            }
            "iTXt" -> safe {
                val z = data.indexOf(0)
                val key = String(data, 0, z, Charsets.ISO_8859_1)
                val compressed = data[z + 1].toInt() == 1
                var p = z + 3
                val langEnd = (p until data.size).first { data[it].toInt() == 0 }
                p = langEnd + 1
                val tkEnd = (p until data.size).first { data[it].toInt() == 0 }
                p = tkEnd + 1
                val body = data.copyOfRange(p, data.size)
                val text = String(if (compressed) inflate(body) else body, Charsets.UTF_8)
                if (key == "XML:com.adobe.xmp") b.xmp += text to "PNG XMP" else textChunk(b, key, text)
            }
            "tIME" -> if (len >= 7) b.pngTime = "%04d-%02d-%02d %02d:%02d:%02d".format(
                data.be16(0), data[2].u(), data[3].u(), data[4].u(), data[5].u(), data[6].u())
            "caBX" -> b.c2pa = "PNG caBX"
            "IEND" -> {
                val end = s + len + 4
                if (end < raw.size) b.trailer = raw.copyOfRange(end, raw.size)
                return
            }
        }
        i = s + len + 4
    }
}

private fun textChunk(b: Blocks, key: String, value: String) {
    b.textChunks += key to value
}

private fun inflate(d: ByteArray): ByteArray {
    val inf = java.util.zip.Inflater()
    inf.setInput(d)
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var guard = 0
    while (!inf.finished() && guard++ < 10_000) {
        val n = inf.inflate(buf)
        if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
        out.write(buf, 0, n)
        if (out.size() > 16 * 1024 * 1024) break
    }
    inf.end()
    return out.toByteArray()
}

// ------------------------------------------------------------------------------------ WebP
private fun webp(raw: ByteArray, b: Blocks) {
    var i = 12
    val riffEnd = minOf(raw.size, (raw.le32(4) + 8).toInt().coerceAtLeast(12))
    while (i + 8 <= riffEnd) {
        val type = raw.ascii(i, 4)
        val len = raw.le32(i + 4).toInt()
        val s = i + 8
        if (len < 0 || s + len > raw.size) break
        when (type) {
            "VP8X" -> if (len >= 10) { b.width = raw.le24(s + 4) + 1; b.height = raw.le24(s + 7) + 1 }
            "VP8 " -> if (b.width == 0 && len >= 10) { // 3-byte frame tag, 9d 01 2a, then 14-bit LE dims
                b.width = ((raw[s + 7].u() shl 8) or raw[s + 6].u()) and 0x3FFF
                b.height = ((raw[s + 9].u() shl 8) or raw[s + 8].u()) and 0x3FFF
            }
            "VP8L" -> if (b.width == 0 && len >= 5) {
                val bits = raw.le32(s + 1)
                b.width = (bits and 0x3FFF).toInt() + 1; b.height = ((bits shr 14) and 0x3FFF).toInt() + 1
            }
            "EXIF" -> b.exif += raw.copyOfRange(s, s + len) to "WebP EXIF"
            "XMP " -> b.xmp += String(raw, s, len, Charsets.UTF_8) to "WebP XMP"
            "ICCP" -> b.icc = raw.copyOfRange(s, s + len)
            "C2PA" -> b.c2pa = "WebP C2PA"
        }
        i = s + len + (len and 1)
    }
    if (riffEnd < raw.size) b.trailer = raw.copyOfRange(riffEnd, raw.size)
}

// ------------------------------------------------------------------------------- HEIF/AVIF
private class IsoBox(val type: String, val start: Int, val body: Int, val end: Int)

private fun boxes(d: ByteArray, from: Int, to: Int): List<IsoBox> {
    val out = mutableListOf<IsoBox>()
    var i = from
    while (i + 8 <= to) {
        var size = d.be32(i)
        val type = d.ascii(i + 4, 4)
        var body = i + 8
        if (size == 1L && i + 16 <= to) { size = (d.be32(i + 8) shl 32) or d.be32(i + 12); body = i + 16 }
        if (size == 0L) size = (to - i).toLong()
        if (size < 8 || i + size > to) break
        out += IsoBox(type, i, body, (i + size).toInt())
        i = (i + size).toInt()
    }
    return out
}

private fun heif(raw: ByteArray, b: Blocks) {
    val meta = boxes(raw, 0, raw.size).firstOrNull { it.type == "meta" } ?: return
    val inner = boxes(raw, meta.body + 4, meta.end)
    val items = HashMap<Int, String>()          // item id -> type ('Exif', 'mime')
    val mimeType = HashMap<Int, String>()
    inner.firstOrNull { it.type == "iinf" }?.let { iinf ->
        val v = raw[iinf.body].u()
        val p = iinf.body + 4 + if (v == 0) 2 else 4
        for (inf in boxes(raw, p, iinf.end).filter { it.type == "infe" }) {
            val iv = raw[inf.body].u()
            if (iv < 2) continue
            var q = inf.body + 4
            val id = if (iv == 2) raw.be16(q).also { q += 2 } else raw.be32(q).toInt().also { q += 4 }
            q += 2 // protection index
            val type = raw.ascii(q, 4); q += 4
            items[id] = type
            if (type == "mime") {
                val z = (q until inf.end).firstOrNull { raw[it].toInt() == 0 } ?: inf.end
                val zz = (z + 1 until inf.end).firstOrNull { raw[it].toInt() == 0 } ?: inf.end
                mimeType[id] = raw.ascii(z + 1, zz - z - 1)
            }
        }
    }
    inner.firstOrNull { it.type == "iprp" }?.let { iprp ->
        boxes(raw, iprp.body, iprp.end).firstOrNull { it.type == "ipco" }?.let { ipco ->
            boxes(raw, ipco.body, ipco.end).filter { it.type == "ispe" }.maxByOrNull { raw.be32(it.body + 4) * raw.be32(it.body + 8) }?.let {
                b.width = raw.be32(it.body + 4).toInt(); b.height = raw.be32(it.body + 8).toInt()
            }
        }
    }
    val iloc = inner.firstOrNull { it.type == "iloc" } ?: return
    val v = raw[iloc.body].u()
    var p = iloc.body + 4
    val offSize = raw[p].u() shr 4; val lenSize = raw[p].u() and 0xF
    val baseSize = raw[p + 1].u() shr 4; val idxSize = if (v == 1 || v == 2) raw[p + 1].u() and 0xF else 0
    p += 2
    fun rd(n: Int): Long { var x = 0L; repeat(n) { x = (x shl 8) or raw[p].u().toLong(); p++ }; return x }
    val count = if (v < 2) rd(2).toInt() else rd(4).toInt()
    repeat(count) {
        val id = if (v < 2) rd(2).toInt() else rd(4).toInt()
        if (v == 1 || v == 2) rd(2) // construction method
        rd(2) // data reference index
        val base = rd(baseSize)
        val extents = rd(2).toInt()
        val parts = java.io.ByteArrayOutputStream()
        repeat(extents) {
            if (idxSize > 0) rd(idxSize)
            val off = (base + rd(offSize)).toInt()
            val len = rd(lenSize).toInt()
            if (off >= 0 && len > 0 && off + len <= raw.size) parts.write(raw, off, len)
        }
        val data = parts.toByteArray()
        when {
            items[id] == "Exif" && data.size > 4 -> {
                val skip = 4 + data.be32(0).toInt()
                if (skip < data.size) b.exif += data.copyOfRange(skip, data.size) to "HEIF Exif"
            }
            items[id] == "mime" && mimeType[id]?.contains("xmp") == true -> b.xmp += String(data, Charsets.UTF_8) to "HEIF XMP"
            items[id] == "mime" && mimeType[id]?.contains("c2pa") == true -> b.c2pa = "HEIF C2PA"
        }
    }
}

// ------------------------------------------------------------------------------------- GIF
private fun gif(raw: ByteArray, b: Blocks) {
    b.width = raw[6].u() or (raw[7].u() shl 8)
    b.height = raw[8].u() or (raw[9].u() shl 8)
    // Comment extensions: 0x21 0xFE followed by sub-blocks.
    var i = raw.indexOfSeq(byteArrayOf(0x21, 0xFE.toByte()), 13)
    while (i >= 0) {
        var p = i + 2
        val sb = StringBuilder()
        while (p < raw.size && raw[p].toInt() != 0) {
            val n = raw[p].u()
            if (p + 1 + n > raw.size) break
            sb.append(String(raw, p + 1, n, Charsets.ISO_8859_1)); p += 1 + n
        }
        if (sb.isNotBlank()) b.comments += sb.toString() to "GIF comment"
        i = raw.indexOfSeq(byteArrayOf(0x21, 0xFE.toByte()), p)
    }
}

internal fun ByteArray.indexOfSeq(seq: ByteArray, from: Int = 0): Int {
    outer@ for (i in maxOf(0, from)..size - seq.size) {
        for (j in seq.indices) if (this[i + j] != seq[j]) continue@outer
        return i
    }
    return -1
}

/** ICC profile description ('desc' v2 or 'mluc' v4), or null. */
fun iccDescription(icc: ByteArray): String? = safe {
    val n = icc.be32(128).toInt()
    for (k in 0 until minOf(n, 100)) {
        val e = 132 + k * 12
        if (icc.ascii(e, 4) != "desc") continue
        val off = icc.be32(e + 4).toInt()
        return@safe when (icc.ascii(off, 4)) {
            "desc" -> { val len = icc.be32(off + 8).toInt(); String(icc, off + 12, maxOf(0, len - 1), Charsets.ISO_8859_1) }
            "mluc" -> {
                val recLen = icc.be32(off + 12 + 4 + 4).toInt()
                val strOff = icc.be32(off + 16 + 8).toInt()
                String(icc, off + strOff, recLen, Charsets.UTF_16BE)
            }
            else -> null
        }?.trim()
    }
    null
}

/** IPTC-IIM datasets: (record, dataset) -> values. */
fun parseIptc(d: ByteArray): Map<Pair<Int, Int>, List<String>> {
    val out = LinkedHashMap<Pair<Int, Int>, MutableList<String>>()
    var i = 0
    while (i + 5 <= d.size && d[i].toInt() == 0x1C) {
        val rec = d[i + 1].u(); val ds = d[i + 2].u(); val len = d.be16(i + 3)
        if (len and 0x8000 != 0 || i + 5 + len > d.size) break
        out.getOrPut(rec to ds) { mutableListOf() } += String(d, i + 5, len, Charsets.UTF_8).trim()
        i += 5 + len
    }
    return out
}
