package tools.unredact.app.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Find mosaic-pixelated regions - the reversible kind (see Depix).
 * Port of the pixelation part of unredact_tools/vision.py.
 *
 * A mosaic is piecewise-constant on a regular grid. For each tile we (1) find a block
 * size + phase where nearly all edges sit on lattice lines, then (2) cut the tile into
 * those cells and require that the cells carrying content are internally flat and take
 * many different tones (averaged detail). Text fails (2) because strokes cross cells;
 * solid black redaction boxes and UI tables fail it because they only have 2-3 tones.
 */
object Pixelation {
    data class Region(val x: Int, val y: Int, val w: Int, val h: Int, val blocks: Int)

    /** Candidate block sizes, largest first. */
    private val BLOCK_SIZES = IntArray(43) { 48 - it } // 48 down to 6

    fun detect(gray: FloatArray, w: Int, h: Int, tiles: IntArray = intArrayOf(96, 192, 288)): List<Region> {
        val dx = BooleanArray(w * h)
        val dy = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w - 1) dx[y * w + x] = abs(gray[y * w + x + 1] - gray[y * w + x]) > 10
        for (y in 0 until h - 1) for (x in 0 until w) dy[y * w + x] = abs(gray[(y + 1) * w + x] - gray[y * w + x]) > 10

        val hits = ArrayList<Hit>()
        for (tile in tiles) {
            if (tile > min(h, w)) continue
            pixelHits(gray, dx, dy, w, h, tile, hits)
        }
        if (hits.isEmpty()) return emptyList()
        val mask = BooleanArray(w * h)
        for (hit in hits) {
            for (y in hit.y until min(h, hit.y + hit.tile)) for (x in hit.x until min(w, hit.x + hit.tile)) mask[y * w + x] = true
        }
        return components(mask, w, h).map { c ->
            val blocks = hits.filter { it.x in c.x until c.x + c.w && it.y in c.y until c.y + c.h }.map { it.block }
            Region(c.x, c.y, c.w, c.h, median(blocks))
        }
    }

    private class Hit(val x: Int, val y: Int, val tile: Int, val block: Int)
    private class BBox(val x: Int, val y: Int, val w: Int, val h: Int)

    private fun components(mask: BooleanArray, w: Int, h: Int): List<BBox> {
        val out = ArrayList<BBox>()
        val stack = ArrayList<Int>()
        for (start in mask.indices) {
            if (!mask[start]) continue
            mask[start] = false
            stack.clear()
            stack.add(start)
            var x0 = Int.MAX_VALUE
            var y0 = Int.MAX_VALUE
            var x1 = -1
            var y1 = -1
            while (stack.isNotEmpty()) {
                val i = stack.removeAt(stack.size - 1)
                val x = i % w
                val y = i / w
                if (x < x0) x0 = x
                if (y < y0) y0 = y
                if (x > x1) x1 = x
                if (y > y1) y1 = y
                for (dy in -1..1) for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until w || ny !in 0 until h) continue
                    val j = ny * w + nx
                    if (mask[j]) { mask[j] = false; stack.add(j) }
                }
            }
            out += BBox(x0, y0, x1 - x0 + 1, y1 - y0 + 1)
        }
        return out
    }

    private fun pixelHits(g: FloatArray, dx: BooleanArray, dy: BooleanArray, w: Int, h: Int,
                          tile: Int, hits: MutableList<Hit>) {
        val step = tile / 2
        var y = 0
        while (y < max(1, h - tile + 1)) {
            var x = 0
            while (x < max(1, w - tile + 1)) {
                val colStrength = DoubleArray(tile - 1)
                val rowStrength = DoubleArray(tile - 1)
                var txSum = 0
                var tySum = 0
                for (yy in y until y + tile) for (xx in x until x + tile - 1) {
                    if (dx[yy * w + xx]) { txSum++; colStrength[xx - x] += 1.0 }
                }
                for (yy in y until y + tile - 1) for (xx in x until x + tile) {
                    if (dy[yy * w + xx]) { tySum++; rowStrength[yy - y] += 1.0 }
                }
                val txMean = txSum.toDouble() / (tile * (tile - 1))
                val tyMean = tySum.toDouble() / ((tile - 1) * tile)
                if (txMean <= 0.12 && tyMean <= 0.12) {
                    val lx = lattice(colStrength)
                    val ly = lattice(rowStrength)
                    if (lx != null && ly != null && abs(lx.first - ly.first) <= 1) {
                        val b = lx.first
                        val px = (lx.second + 1) % b
                        val py = (ly.second + 1) % b
                        if (mosaicCells(g, w, x, y, tile, b, px, py)) hits += Hit(x, y, tile, b)
                    }
                }
                x += step
            }
            y += step
        }
    }

    /** (block size, phase) for the largest b such that >=90% of edge energy sits on one phase mod b. */
    private fun lattice(strength: DoubleArray): Pair<Int, Int>? {
        val total = strength.sum()
        if (total < 20) return null
        val pos = strength.indices.filter { strength[it] > 0 }
        val weights = pos.map { strength[it] }
        val hist = Array(BLOCK_SIZES.size) { DoubleArray(50) }
        for ((bi, b) in BLOCK_SIZES.withIndex()) {
            for ((k, p) in pos.withIndex()) hist[bi][p % b] += weights[k]
        }
        for ((bi, b) in BLOCK_SIZES.withIndex()) {
            var bestPhase = 0
            var bestVal = -1.0
            for (p in 0 until b) {
                val v = hist[bi][p] + hist[bi][(p + 1) % b] + hist[bi][(p - 1 + b) % b]
                if (v > bestVal) { bestVal = v; bestPhase = p }
            }
            if (bestVal / total < 0.9) continue
            val lines = HashSet<Int>()
            for (p in pos) {
                val d = min(((p - bestPhase) % b + b) % b, ((bestPhase - p) % b + b) % b)
                if (d <= 1) lines.add(Math.round((p - bestPhase).toDouble() / b).toInt())
            }
            if (lines.size >= 3) return b to bestPhase
        }
        return null
    }

    private fun mosaicCells(g: FloatArray, w: Int, x0: Int, y0: Int, t: Int, b: Int, px: Int, py: Int): Boolean {
        val ny = (t - py) / b
        val nx = (t - px) / b
        if (ny < 3 || nx < 3) return false
        val m = Array(ny) { DoubleArray(nx) }
        val sd = Array(ny) { DoubleArray(nx) }
        for (i in 0 until ny) for (j in 0 until nx) {
            var sum = 0.0
            var sum2 = 0.0
            var n = 0
            for (yy in 1 until b - 1) for (xx in 1 until b - 1) {
                val v = g[(y0 + py + i * b + yy) * w + (x0 + px + j * b + xx)].toDouble()
                sum += v; sum2 += v * v; n++
            }
            if (n == 0) return false
            val mean = sum / n
            m[i][j] = mean
            sd[i][j] = sqrt(max(0.0, sum2 / n - mean * mean))
        }
        val content = Array(ny) { BooleanArray(nx) }
        for (i in 0 until ny) for (j in 0 until nx - 1) if (abs(m[i][j + 1] - m[i][j]) > 10) content[i][j] = true
        for (i in 0 until ny - 1) for (j in 0 until nx) if (abs(m[i + 1][j] - m[i][j]) > 10) content[i][j] = true
        val cells = ArrayList<Pair<Int, Int>>()
        for (i in 0 until ny) for (j in 0 until nx) if (content[i][j]) cells += i to j
        if (cells.size < 8) return false
        val flat = cells.count { sd[it.first][it.second] < 6 }.toDouble() / cells.size
        val tones = cells.map { (m[it.first][it.second] / 24).toInt() }.toSet().size
        val steps = ArrayList<Double>()
        for (i in 0 until ny) for (j in 0 until nx - 1) abs(m[i][j + 1] - m[i][j]).let { if (it > 10) steps += it }
        for (i in 0 until ny - 1) for (j in 0 until nx) abs(m[i + 1][j] - m[i][j]).let { if (it > 10) steps += it }
        steps.sort()
        val p90 = percentile(steps, 90.0)
        // strong block-to-block contrast: rules out JPEG 8x8 blocking on smooth gradients/sky
        return flat > 0.85 && tones >= 4 && p90 > 35
    }

    private fun percentile(sorted: List<Double>, q: Double): Double {
        if (sorted.isEmpty()) return 0.0
        val idx = (sorted.size - 1) * q / 100.0
        val lo = idx.toInt()
        val hi = min(lo + 1, sorted.size - 1)
        return sorted[lo] + (sorted[hi] - sorted[lo]) * (idx - lo)
    }

    private fun median(values: List<Int>): Int {
        if (values.isEmpty()) return 0
        val s = values.sorted()
        return s[s.size / 2]
    }

    fun addFindings(report: Report, regions: List<Region>) {
        for (r in regions) {
            report.pixelated += Box(r.x, r.y, r.w, r.h, "pixelated region", "~${r.blocks}px blocks")
            report.add(Severity.HIGH, Category.REDACTION, "Pixelated region - may be reversible",
                "~${r.blocks}px blocks at x=${r.x} y=${r.y} (${r.w}x${r.h}). Mosaics over text can be " +
                    "un-pixelated (Depix). Use a solid box instead.", "pixels")
            report.fact(Fact.HIDDEN, "pixelated (possibly reversible) region")
        }
    }
}
