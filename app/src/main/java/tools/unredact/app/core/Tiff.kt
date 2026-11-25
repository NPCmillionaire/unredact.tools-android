package tools.unredact.app.core

import java.nio.charset.Charset

/** Minimal, bounds-checked TIFF/EXIF reader. Never throws on garbage; just stops reading. */
class TiffValue(val type: Int, val count: Int, val bytes: ByteArray, private val le: Boolean) {
    private fun u16(i: Int) = if (le) (bytes[i].u() or (bytes[i + 1].u() shl 8)) else ((bytes[i].u() shl 8) or bytes[i + 1].u())
    private fun u32(i: Int): Long = if (le)
        (bytes[i].u().toLong() or (bytes[i + 1].u().toLong() shl 8) or (bytes[i + 2].u().toLong() shl 16) or (bytes[i + 3].u().toLong() shl 24))
    else ((bytes[i].u().toLong() shl 24) or (bytes[i + 1].u().toLong() shl 16) or (bytes[i + 2].u().toLong() shl 8) or bytes[i + 3].u().toLong())

    /** Numeric values as doubles (rationals divided out). */
    fun numbers(): List<Double> = try {
        when (type) {
            1, 7 -> bytes.map { it.u().toDouble() }
            6 -> bytes.map { it.toDouble() }
            3 -> List(count) { u16(it * 2).toDouble() }
            8 -> List(count) { u16(it * 2).toShort().toDouble() }
            4 -> List(count) { u32(it * 4).toDouble() }
            9 -> List(count) { u32(it * 4).toInt().toDouble() }
            5 -> List(count) { val n = u32(it * 8); val d = u32(it * 8 + 4); if (d == 0L) 0.0 else n.toDouble() / d }
            10 -> List(count) { val n = u32(it * 8).toInt(); val d = u32(it * 8 + 4).toInt(); if (d == 0) 0.0 else n.toDouble() / d }
            11 -> List(count) { Float.fromBits(u32(it * 4).toInt()).toDouble() }
            12 -> List(count) {
                val a = u32(it * 8); val b = u32(it * 8 + 4)
                Double.fromBits(if (le) (b shl 32) or a else (a shl 32) or b)
            }
            else -> emptyList()
        }
    } catch (_: IndexOutOfBoundsException) { emptyList() }

    fun number(): Double? = numbers().firstOrNull()

    /** Best-effort text decoding, mirroring image._decode in the Python tool. */
    fun text(): String {
        if (type != 2 && type != 7 && type != 1) {
            val n = numbers()
            return n.joinToString(", ") { if (it == Math.floor(it) && it < 1e15) it.toLong().toString() else it.toString() }
        }
        var b = bytes
        val head = b.copyOfRange(0, minOf(8, b.size)).toString(Charsets.ISO_8859_1)
        var cs: Charset = Charsets.UTF_8
        if (head == "ASCII\u0000\u0000\u0000") b = b.copyOfRange(8, b.size)
        else if (head == "UNICODE\u0000") { b = b.copyOfRange(8, b.size); cs = if (le) Charsets.UTF_16LE else Charsets.UTF_16BE }
        else if (b.size > 2 && b[1].toInt() == 0 && type != 2) cs = Charsets.UTF_16LE // XP* tags
        if (b.all { it.toInt() == 0 }) return ""
        val s = String(b, cs).trimEnd('\u0000').trim()
        val printable = s.count { it.isLetterOrDigit() || it.isWhitespace() || it in ".,:;-_/\\()[]@#&+'\"!?%*=<>|~^\$" }
        return if (s.isNotEmpty() && printable < s.length * 0.8) "<${bytes.size} bytes binary>" else s
    }
}

class Tiff private constructor(private val d: ByteArray, private val base: Int, val le: Boolean) {
    val ifd0 = HashMap<Int, TiffValue>()
    val exif = HashMap<Int, TiffValue>()
    val gps = HashMap<Int, TiffValue>()
    val ifd1 = HashMap<Int, TiffValue>()

    private fun u16(o: Int): Int {
        val i = base + o
        if (o < 0 || i + 2 > d.size) throw IndexOutOfBoundsException()
        return if (le) d[i].u() or (d[i + 1].u() shl 8) else (d[i].u() shl 8) or d[i + 1].u()
    }

    private fun u32(o: Int): Long {
        val i = base + o
        if (o < 0 || i + 4 > d.size) throw IndexOutOfBoundsException()
        return if (le) d[i].u().toLong() or (d[i + 1].u().toLong() shl 8) or (d[i + 2].u().toLong() shl 16) or (d[i + 3].u().toLong() shl 24)
        else (d[i].u().toLong() shl 24) or (d[i + 1].u().toLong() shl 16) or (d[i + 2].u().toLong() shl 8) or d[i + 3].u().toLong()
    }

    /** Reads one IFD into [into]; returns the offset of the next IFD (0 = none). */
    private fun readIfd(offset: Int, into: MutableMap<Int, TiffValue>): Int {
        val n = u16(offset)
        if (n > 1000) return 0
        for (k in 0 until n) {
            val e = offset + 2 + k * 12
            val tag = u16(e)
            val type = u16(e + 2)
            val count = u32(e + 4)
            val size = TYPE_SIZE.getOrElse(type) { 0 }
            if (size == 0 || count > 50_000_000L) continue
            val total = (size * count).toInt()
            if (total < 0) continue
            val dataOff = if (total <= 4) e + 8 else u32(e + 8).toInt()
            val start = base + dataOff
            if (dataOff < 0 || start + total > d.size || start < 0) continue
            into[tag] = TiffValue(type, count.toInt(), d.copyOfRange(start, start + total), le)
        }
        return u32(offset + 2 + n * 12).toInt()
    }

    private fun parse() {
        if (u16(2) != 42) throw IllegalArgumentException("not TIFF")
        val next = safe { readIfd(u32(4).toInt(), ifd0) } ?: 0
        ifd0[TAG_EXIF_IFD]?.number()?.toInt()?.let { safe { readIfd(it, exif) } }
        ifd0[TAG_GPS_IFD]?.number()?.toInt()?.let { safe { readIfd(it, gps) } }
        if (next > 0) safe { readIfd(next, ifd1) }
    }

    /** Embedded EXIF thumbnail (JPEG) if the IFD1 pointers are valid. */
    fun thumbnail(): ByteArray? {
        val off = ifd1[0x0201]?.number()?.toInt() ?: return null
        val len = ifd1[0x0202]?.number()?.toInt() ?: return null
        val s = base + off
        if (off <= 0 || len <= 0 || s + len > d.size) return null
        val t = d.copyOfRange(s, s + len)
        return if (t.size > 2 && t[0] == 0xFF.toByte() && t[1] == 0xD8.toByte()) t else null
    }

    val entryCount: Int get() = ifd0.size + exif.size + gps.size

    companion object {
        const val TAG_EXIF_IFD = 0x8769
        const val TAG_GPS_IFD = 0x8825
        private val TYPE_SIZE = mapOf(1 to 1, 2 to 1, 3 to 2, 4 to 4, 5 to 8, 6 to 1, 7 to 1, 8 to 2, 9 to 4, 10 to 8, 11 to 4, 12 to 8)

        /** [data] starts at the TIFF header ("II*\0" / "MM\0*"); an "Exif\0\0" prefix is skipped. */
        fun parse(data: ByteArray, offset: Int = 0): Tiff? {
            var start = offset
            if (data.size >= start + 6 && data.copyOfRange(start, start + 6).contentEquals(EXIF_HDR)) start += 6
            if (data.size < start + 8) return null
            val le = when {
                data[start] == 'I'.code.toByte() && data[start + 1] == 'I'.code.toByte() -> true
                data[start] == 'M'.code.toByte() && data[start + 1] == 'M'.code.toByte() -> false
                else -> return null
            }
            return try { Tiff(data, start, le).also { it.parse() } } catch (_: Exception) { null }
        }

        val EXIF_HDR = byteArrayOf(0x45, 0x78, 0x69, 0x66, 0, 0)
    }
}

internal fun Byte.u(): Int = toInt() and 0xFF

internal inline fun <T> safe(block: () -> T): T? = try { block() } catch (_: Exception) { null }
