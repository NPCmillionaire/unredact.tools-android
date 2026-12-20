package tools.unredact.app.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Printer tracking dots (Machine Identification Code): extraction + decoding.
 * Port of unredact_tools/printerdots.py and the printer-dot parts of vision.py.
 *
 * Decodes the Xerox DocuColor pattern documented by the EFF (2005): a 15 x 8 grid of
 * yellow dots, repeated across the page. Top row = column parity, column 1 = row parity,
 * all odd parity. Rows 2-8 are bits 64, 32, 16, 8, 4, 2, 1. Columns 2 minute, 5 hour,
 * 6 day, 7 month, 8 year, 10 separator, 11-14 serial (two decimal digits per column,
 * read 14-13-12-11), 15 unknown.
 *
 * Other manufacturers use different (mostly undecoded) layouts; for those we can still
 * detect the pattern, just not interpret it.
 */
object PrinterDots {
    const val ROWS = 8
    const val COLS = 15
    private val WEIGHTS = intArrayOf(64, 32, 16, 8, 4, 2, 1)

    /** A grid of repeating yellow dots, before any decoding. */
    data class Detected(val dots: Int, val spacingPx: Double, val regularity: Double)

    /** A DocuColor matrix decoded by majority vote over the copies found on the page. */
    data class Decoded(
        val serial: String,
        val printed: String?,
        val agree: Int,
        val matrices: Int,
        val parity: String,
        val column15: Int,
        val spacingPx: Double,
    )

    data class Docucolor(
        val valid: Boolean,
        val parity: String,
        val serial: String,
        val serialRaw: String,
        val printed: String?,
        val separatorOk: Boolean,
        val column15: Int,
    )

    // ===================================================================== codec

    /** Build an 8x15 matrix (row 0 = parity row, col 0 = parity column). */
    fun encode(minute: Int, hour: Int, day: Int, month: Int, year: Int, serial: String,
               col15: Int = 0, sep: Int = 127): Array<BooleanArray> {
        val m = Array(ROWS) { BooleanArray(COLS) }
        val s = serial.padStart(8, '0')
        val values = mapOf(
            2 to minute, 5 to hour, 6 to day, 7 to month, 8 to year % 100, 10 to sep, 15 to col15,
            14 to s.substring(0, 2).toInt(), 13 to s.substring(2, 4).toInt(),
            12 to s.substring(4, 6).toInt(), 11 to s.substring(6, 8).toInt(),
        )
        for ((col, value) in values) {
            for ((i, weight) in WEIGHTS.withIndex()) m[i + 1][col - 1] = value and weight != 0
        }
        for (r in 1 until ROWS) m[r][0] = (1 until COLS).count { m[r][it] } % 2 == 0
        for (c in 0 until COLS) m[0][c] = (1 until ROWS).count { m[it][c] } % 2 == 0
        return m
    }

    fun checkParity(m: Array<BooleanArray>): Pair<List<Int>, List<Int>> {
        val badRows = (1 until ROWS).filter { r -> m[r].count { it } % 2 == 0 }
        val badCols = (0 until COLS).filter { c -> (0 until ROWS).count { m[it][c] } % 2 == 0 }
        return badRows to badCols
    }

    /** Fix a single flipped dot (or a single error in the parity row). */
    fun correct(source: Array<BooleanArray>): Pair<Array<BooleanArray>, String> {
        val (badRows, badCols) = checkParity(source)
        if (badRows.isEmpty() && badCols.isEmpty()) return source to "parity OK"
        val m = Array(ROWS) { source[it].copyOf() }
        if (badCols.size == 1 && badRows.isEmpty()) {
            m[0][badCols[0]] = !m[0][badCols[0]]
            return m to "corrected 1 dot in the parity row"
        }
        if (badCols.size == 1 && badRows.size == 1) {
            m[badRows[0]][badCols[0]] = !m[badRows[0]][badCols[0]]
            return m to "corrected 1 dot (row ${badRows[0] + 1}, column ${badCols[0] + 1})"
        }
        return m to "uncorrectable: ${badRows.size} bad rows, ${badCols.size} bad columns"
    }

    /** Column value, 1-based like the EFF guide. */
    fun columnValue(m: Array<BooleanArray>, col: Int): Int =
        WEIGHTS.indices.sumOf { i -> if (m[i + 1][col - 1]) WEIGHTS[i] else 0 }

    fun decodeDocucolor(source: Array<BooleanArray>): Docucolor {
        val (m, note) = correct(source)
        val v = IntArray(COLS + 1)
        for (c in 1..COLS) v[c] = columnValue(m, c)
        val serial = listOf(14, 13, 12, 11).joinToString("") { v[it].toString().padStart(2, '0') }
        val year = if (v[8] < 100) 2000 + v[8] else null
        val ok = (note.startsWith("parity OK") || note.startsWith("corrected")) &&
            v[2] in 0..59 && v[5] < 24 && v[6] in 1..31 && v[7] in 1..12 &&
            listOf(11, 12, 13, 14).all { v[it] < 100 }
        val printed = year?.let { "%04d-%02d-%02d %02d:%02d".format(it, v[7], v[6], v[5], v[2]) }
        return Docucolor(ok, note, serial.trimStart('0').ifEmpty { "0" }, serial, printed,
            v[10] == 127, v[15])
    }

    // ================================================================ extraction

    private class Comp(val x: Double, val y: Double, val area: Int)

    /** Faint yellow specks on (near-)white paper: high R and G, noticeably lower B. */
    fun yellowMask(pixels: IntArray, w: Int, h: Int): BooleanArray {
        val mask = BooleanArray(w * h)
        for (i in mask.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            mask[i] = r > 170 && g > 170 && (r + g) / 2 - b > 22 && abs(r - g) < 40
        }
        return mask
    }

    private class IntStack {
        private var a = IntArray(1024)
        var size = 0; private set
        val isEmpty get() = size == 0
        fun push(v: Int) { if (size == a.size) a = a.copyOf(a.size * 2); a[size++] = v }
        fun pop(): Int = a[--size]
    }

    /** 8-connected components of the mask (the mask is consumed). */
    private fun components(mask: BooleanArray, w: Int, h: Int): List<Comp> {
        val out = ArrayList<Comp>()
        val stack = IntStack()
        for (start in mask.indices) {
            if (!mask[start]) continue
            mask[start] = false
            stack.push(start)
            var area = 0
            var sx = 0L
            var sy = 0L
            while (!stack.isEmpty) {
                val i = stack.pop()
                val x = i % w
                val y = i / w
                area++; sx += x; sy += y
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val j = ny * w + nx
                    if (mask[j]) { mask[j] = false; stack.push(j) }
                }
            }
            out += Comp(sx.toDouble() / area, sy.toDouble() / area, area)
        }
        return out
    }

    private fun sample(items: List<Comp>, k: Int): List<Comp> {
        val idx = items.indices.toMutableList()
        val rnd = Random(0)
        for (i in 0 until k) {
            val j = i + rnd.nextInt(idx.size - i)
            val t = idx[i]; idx[i] = idx[j]; idx[j] = t
        }
        return idx.take(k).map { items[it] }
    }

    private fun nearestNeighbour(points: List<Comp>): DoubleArray {
        val out = DoubleArray(points.size)
        for (i in points.indices) {
            var best = Double.MAX_VALUE
            for (j in points.indices) {
                if (i == j) continue
                val dx = points[i].x - points[j].x
                val dy = points[i].y - points[j].y
                val d = dx * dx + dy * dy
                if (d < best) best = d
            }
            out[i] = sqrt(best)
        }
        return out
    }

    private fun median(values: DoubleArray): Double {
        if (values.isEmpty()) return 0.0
        val s = values.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** Is this a page of faint, regularly spaced yellow dots? */
    fun detect(pixels: IntArray, w: Int, h: Int): Detected? {
        if (w.toLong() * h < 400_000) return null // tracking dots need scan resolution
        val comps = components(yellowMask(pixels, w, h), w, h)
        val small = comps.filter { it.area in 1..40 }
        val big = comps.count { it.area > 40 }
        if (small.size < 40 || big > small.size) return null // yellow artwork, not dots
        val pts = if (small.size > 4000) sample(small, 4000) else small
        val nn = nearestNeighbour(pts)
        if (nn.isEmpty()) return null
        val med = median(nn)
        if (med <= 0.0) return null
        val tol = max(1.5, med * 0.15)
        val regular = nn.count { abs(it - med) <= tol }.toDouble() / nn.size
        if (regular < 0.5) return null
        return Detected(small.size, med, regular)
    }

    // ================================================================== decoding

    private fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) xor (cy.toLong() and 0xFFFFFFFFL)

    private fun clusters(pts: List<Comp>, link: Double): List<List<Comp>> {
        val parent = IntArray(pts.size) { it }
        fun find(i0: Int): Int {
            var i = i0
            while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i] }
            return i
        }
        val cells = HashMap<Long, MutableList<Int>>()
        pts.forEachIndexed { i, p ->
            val key = cellKey(kotlin.math.floor(p.x / link).toInt(), kotlin.math.floor(p.y / link).toInt())
            cells.getOrPut(key) { mutableListOf() } += i
        }
        for ((key, idx) in cells) {
            val cx = (key shr 32).toInt()
            val cy = key.toInt()
            for (dx in -1..1) for (dy in -1..1) {
                val other = cells[cellKey(cx + dx, cy + dy)] ?: continue
                for (j in other) for (i in idx) {
                    if (i >= j) continue
                    val ddx = pts[i].x - pts[j].x
                    val ddy = pts[i].y - pts[j].y
                    if (ddx * ddx + ddy * ddy <= link * link) parent[find(i)] = find(j)
                }
            }
        }
        val groups = LinkedHashMap<Int, MutableList<Comp>>()
        for (i in pts.indices) groups.getOrPut(find(i)) { mutableListOf() } += pts[i]
        return groups.values.toList()
    }

    /** Dot centroids -> (row, col) lattice cells, tolerating slight scan skew/rotation. */
    private fun snap(cluster: List<Comp>, spacing: Double): Set<Pair<Int, Int>> {
        val mx = cluster.sumOf { it.x } / cluster.size
        val my = cluster.sumOf { it.y } / cluster.size
        val cx = DoubleArray(cluster.size) { cluster[it].x - mx }
        val cy = DoubleArray(cluster.size) { cluster[it].y - my }
        var angle = 0.0
        if (cluster.size >= 3) {
            val angles = ArrayList<Double>()
            for (i in cluster.indices) for (j in i + 1 until cluster.size) {
                val dx = cx[i] - cx[j]
                val dy = cy[i] - cy[j]
                val d = hypot(dx, dy)
                if (d > spacing * 0.75 && d < spacing * 1.25) angles += atan2(dy, dx)
            }
            if (angles.isNotEmpty()) {
                val half = PI / 2
                val wrapped = angles.map { a -> ((a % half) + half) % half }.sorted()
                var med = wrapped[wrapped.size / 2]
                if (med > PI / 4) med -= half
                angle = med
            }
        }
        val ca = cos(-angle)
        val sa = sin(-angle)
        val rx = DoubleArray(cluster.size) { cx[it] * ca - cy[it] * sa }
        val ry = DoubleArray(cluster.size) { cx[it] * sa + cy[it] * ca }
        val minx = rx.min()
        val miny = ry.min()
        return (0 until cluster.size)
            .map { ((ry[it] - miny) / spacing).roundToInt() to ((rx[it] - minx) / spacing).roundToInt() }
            .toSet()
    }

    private fun hFlip(g: Array<BooleanArray>) = Array(g.size) { g[it].reversedArray() }
    private fun vFlip(g: Array<BooleanArray>) = Array(g.size) { g[g.size - 1 - it] }
    private fun transpose(g: Array<BooleanArray>): Array<BooleanArray> {
        val h = g.size
        val w = g[0].size
        return Array(w) { c -> BooleanArray(h) { r -> g[r][c] } }
    }

    /** Every 8x15 placement of a cell set, across the 4 rotations/mirrors a scan can introduce. */
    private fun candidates(cells: Set<Pair<Int, Int>>): Sequence<Array<BooleanArray>> = sequence {
        if (cells.isEmpty()) return@sequence
        val rmax = cells.maxOf { it.first }
        val cmax = cells.maxOf { it.second }
        val grid = Array(rmax + 1) { BooleanArray(cmax + 1) }
        for ((r, c) in cells) grid[r][c] = true
        val variants = arrayListOf(
            grid,
            vFlip(hFlip(grid)),
            vFlip(transpose(grid)),
            hFlip(transpose(grid)),
        )
        val snapshot = variants.toList()
        for (v in snapshot) variants += hFlip(v)
        val snapshot2 = variants.toList()
        for (v in snapshot2) variants += vFlip(v)
        for (g in variants) {
            val h = g.size
            val w = g[0].size
            if (h > ROWS || w > COLS) continue
            // the parity row/column may be empty, so try every placement that fits
            for (oy in 0..(ROWS - h)) for (ox in 0..(COLS - w)) {
                val m = Array(ROWS) { BooleanArray(COLS) }
                for (r in 0 until h) for (c in 0 until w) m[oy + r][ox + c] = g[r][c]
                yield(m)
            }
        }
    }

    /** Find DocuColor matrices on a page and decode them by majority vote. */
    fun decode(pixels: IntArray, w: Int, h: Int): Decoded? {
        val comps = components(yellowMask(pixels, w, h), w, h)
        val pts = comps.filter { it.area in 1..40 }
        if (pts.size < 10) return null
        val samplePts = if (pts.size <= 3000) pts else sample(pts, 3000)
        val spacing = median(nearestNeighbour(samplePts))
        if (spacing <= 0.0) return null
        val results = ArrayList<Docucolor>()
        var matrices = 0
        for (cl in clusters(pts, spacing * 3.6)) { // unused columns leave gaps up to 3 cells
            if (cl.size !in 8..(ROWS * COLS)) continue
            matrices++
            var best: Docucolor? = null
            for (m in candidates(snap(cl, spacing))) {
                val dec = decodeDocucolor(m)
                if (dec.valid && dec.parity.startsWith("parity OK") && dec.separatorOk) { best = dec; break }
                if (dec.valid && best == null) best = dec
            }
            if (best != null) results += best
        }
        if (results.isEmpty()) return null
        val votes = LinkedHashMap<Pair<String, String?>, Int>()
        for (r in results) votes[r.serial to r.printed] = (votes[r.serial to r.printed] ?: 0) + 1
        val (key, n) = votes.maxBy { it.value }
        val winner = results.first { it.serial == key.first && it.printed == key.second }
        return Decoded(winner.serial, winner.printed, n, matrices, winner.parity, winner.column15, spacing)
    }

    // ================================================================== removal

    /** Whiten every small yellow component (plus one pixel of margin). Returns the dot count. */
    fun remove(pixels: IntArray, w: Int, h: Int): Int {
        val mask = yellowMask(pixels, w, h)
        val stack = IntStack()
        val members = ArrayList<Int>()
        var dots = 0
        for (start in mask.indices) {
            if (!mask[start]) continue
            mask[start] = false
            stack.push(start)
            members.clear()
            while (!stack.isEmpty) {
                val i = stack.pop()
                members += i
                val x = i % w
                val y = i / w
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val j = ny * w + nx
                    if (mask[j]) { mask[j] = false; stack.push(j) }
                }
            }
            if (members.size in 1..40) {
                dots++
                for (i in members) {
                    val x = i % w
                    val y = i / w
                    for (dy in -1..1) for (dx in -1..1) {
                        val nx = x + dx
                        val ny = y + dy
                        if (nx in 0 until w && ny in 0 until h) pixels[ny * w + nx] = -0x1
                    }
                }
            }
        }
        return dots
    }

    // ================================================================== findings

    fun addFindings(report: Report, detected: Detected?, decoded: Decoded?) {
        if (decoded != null) {
            report.add(Severity.CRITICAL, Category.TRACKING, "Printer tracking dots DECODED (Xerox DocuColor)",
                "Printer serial number ${decoded.serial}, printed ${decoded.printed} " +
                    "(printer clock, often UTC). ${decoded.agree}/${decoded.matrices} copies of the " +
                    "pattern agree; ${decoded.parity}.", "pixels")
            report.fact(Fact.DEVICE, "printer serial ${decoded.serial} (from tracking dots)")
            decoded.printed?.let { report.fact(Fact.WHEN, "printed $it (from tracking dots)") }
            report.fact(Fact.TRACKING, "printer tracking dots (printer serial + print time)")
        } else if (detected != null) {
            report.add(Severity.HIGH, Category.TRACKING, "Printer tracking dots (Machine Identification Code)",
                "${detected.dots} faint yellow dots on a %.0fpx grid (regularity %.2f). ".format(
                    detected.spacingPx, detected.regularity) +
                    "Not a layout we can decode (only Xerox DocuColor is public), but the pattern " +
                    "still identifies the printer and can be matched against other prints.", "pixels")
            report.fact(Fact.TRACKING, "printer tracking dots (printer serial + print time)")
        }
    }
}
