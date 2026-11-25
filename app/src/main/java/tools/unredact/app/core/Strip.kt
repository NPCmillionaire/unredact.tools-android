package tools.unredact.app.core

import java.io.ByteArrayOutputStream

/**
 * Belt and braces for encoder output: keep only the segments needed to decode a JPEG
 * (APP0/JFIF, DQT, SOF, DHT, DRI, SOS + scan data) and drop every other APPn, COM and any
 * bytes after EOI. Android's encoder adds an sRGB ICC profile; this removes it too.
 */
fun stripJpeg(raw: ByteArray): ByteArray {
    if (sniff(raw) != "JPEG") return raw
    val end = jpegEnd(raw) ?: return raw
    val out = ByteArrayOutputStream(raw.size)
    out.write(raw, 0, 2)
    var i = 2
    while (i + 4 <= end) {
        if (raw[i] != 0xFF.toByte()) return raw
        val m = raw[i + 1].u()
        if (m == 0xFF) { i++; continue }
        if (m == 0xDA) { out.write(raw, i, end - i); return out.toByteArray() }
        val len = (raw[i + 2].u() shl 8) or raw[i + 3].u()
        val keep = when {
            m == 0xE0 -> String(raw, i + 4, minOf(5, len - 2), Charsets.ISO_8859_1) == "JFIF\u0000"
            m in 0xE1..0xEF || m == 0xFE -> false
            else -> true
        }
        if (keep) out.write(raw, i, 2 + len)
        i += 2 + len
    }
    return raw
}

/** WebP: drop ICCP/EXIF/XMP/C2PA chunks and clear the matching VP8X flags. */
fun stripWebp(raw: ByteArray): ByteArray {
    if (sniff(raw) != "WEBP") return raw
    val out = ByteArrayOutputStream(raw.size)
    out.write(raw, 0, 12)
    var i = 12
    while (i + 8 <= raw.size) {
        val type = String(raw, i, 4, Charsets.ISO_8859_1)
        val len = raw[i + 4].u() or (raw[i + 5].u() shl 8) or (raw[i + 6].u() shl 16) or (raw[i + 7].u() shl 24)
        val total = 8 + len + (len and 1)
        if (len < 0 || i + total > raw.size) return raw
        when (type) {
            "ICCP", "EXIF", "XMP ", "C2PA" -> {}
            "VP8X" -> {
                val chunk = raw.copyOfRange(i, i + total)
                chunk[8] = (chunk[8].u() and 0x20.inv() and 0x08.inv() and 0x04.inv()).toByte()
                out.write(chunk)
            }
            else -> out.write(raw, i, total)
        }
        i += total
    }
    val b = out.toByteArray()
    val riff = b.size - 8
    b[4] = riff.toByte(); b[5] = (riff shr 8).toByte(); b[6] = (riff shr 16).toByte(); b[7] = (riff shr 24).toByte()
    return b
}

/** PNG: keep only chunks needed to render; drop text, EXIF, ICC, time, C2PA and anything after IEND. */
fun stripPng(raw: ByteArray): ByteArray {
    if (sniff(raw) != "PNG") return raw
    val keep = setOf("IHDR", "PLTE", "tRNS", "IDAT", "IEND", "gAMA", "sRGB", "pHYs", "acTL", "fcTL", "fdAT")
    val out = ByteArrayOutputStream(raw.size)
    out.write(raw, 0, 8)
    var i = 8
    while (i + 12 <= raw.size) {
        val len = (raw[i].u() shl 24) or (raw[i + 1].u() shl 16) or (raw[i + 2].u() shl 8) or raw[i + 3].u()
        val type = String(raw, i + 4, 4, Charsets.ISO_8859_1)
        if (len < 0 || i + 12 + len > raw.size) return raw
        if (type in keep) out.write(raw, i, 12 + len)
        if (type == "IEND") break
        i += 12 + len
    }
    return out.toByteArray()
}

fun stripContainer(raw: ByteArray): ByteArray = when (sniff(raw)) {
    "JPEG" -> stripJpeg(raw)
    "WEBP" -> stripWebp(raw)
    "PNG" -> stripPng(raw)
    else -> raw
}
