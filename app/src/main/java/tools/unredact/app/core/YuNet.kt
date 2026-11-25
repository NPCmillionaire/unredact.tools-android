package tools.unredact.app.core

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Post-processing for face_detection_yunet_2023mar.onnx (fixed 1x3x640x640 BGR input, 0..255),
 * matching OpenCV's FaceDetectorYN: per stride s, score = sqrt(cls * obj),
 * centre = (grid + bbox[0..1]) * s, size = exp(bbox[2..3]) * s, then NMS.
 */
object YuNet {
    const val INPUT = 640
    val STRIDES = intArrayOf(8, 16, 32)

    data class Det(val x: Float, val y: Float, val w: Float, val h: Float, val score: Float)

    val OUTPUTS = listOf("cls", "obj", "bbox").flatMap { k -> STRIDES.map { "${k}_$it" } }

    /** The model, run by [TinyOnnx]. Thread-safe: weights are read-only and each run allocates its own buffers. */
    class Model(onnx: ByteArray) {
        private val net = TinyOnnx(onnx)

        /** Raw output tensors for a 3x640x640 BGR (0..255) planar input. */
        fun forward(chw: FloatArray): Map<String, FloatArray> {
            require(chw.size == 3 * INPUT * INPUT)
            return net.run(TinyOnnx.Tensor(intArrayOf(1, 3, INPUT, INPUT), chw), OUTPUTS).mapValues { it.value.data }
        }

        fun detect(chw: FloatArray, scoreThreshold: Float = 0.85f): List<Det> {
            val o = forward(chw)
            return decode(
                STRIDES.associateWith { o.getValue("cls_$it") }, STRIDES.associateWith { o.getValue("obj_$it") },
                STRIDES.associateWith { o.getValue("bbox_$it") }, scoreThreshold,
            )
        }
    }

    /** [cls], [obj], [bbox] are keyed by stride; bbox has 4 floats per anchor. */
    fun decode(
        cls: Map<Int, FloatArray>, obj: Map<Int, FloatArray>, bbox: Map<Int, FloatArray>,
        scoreThreshold: Float = 0.85f, nmsThreshold: Float = 0.3f,
    ): List<Det> {
        val dets = mutableListOf<Det>()
        for (s in STRIDES) {
            val c = cls[s] ?: continue
            val o = obj[s] ?: continue
            val b = bbox[s] ?: continue
            val cols = INPUT / s
            for (i in c.indices) {
                val score = sqrt(c[i].coerceIn(0f, 1f) * o[i].coerceIn(0f, 1f))
                if (score < scoreThreshold) continue
                val r = i / cols
                val col = i % cols
                val cx = (col + b[i * 4]) * s
                val cy = (r + b[i * 4 + 1]) * s
                val w = exp(b[i * 4 + 2]) * s
                val h = exp(b[i * 4 + 3]) * s
                dets += Det(cx - w / 2, cy - h / 2, w, h, score)
            }
        }
        return nms(dets, nmsThreshold)
    }

    fun iou(a: Det, b: Det): Float {
        val x0 = max(a.x, b.x); val y0 = max(a.y, b.y)
        val x1 = min(a.x + a.w, b.x + b.w); val y1 = min(a.y + a.h, b.y + b.h)
        val inter = max(0f, x1 - x0) * max(0f, y1 - y0)
        val union = a.w * a.h + b.w * b.h - inter
        return if (union <= 0f) 0f else inter / union
    }

    fun nms(dets: List<Det>, threshold: Float): List<Det> {
        val kept = mutableListOf<Det>()
        for (d in dets.sortedByDescending { it.score }) if (kept.none { iou(it, d) > threshold }) kept += d
        return kept
    }

    /**
     * Tiles to run for an image of [w]x[h] so small faces in large photos are not lost to the fixed
     * 640 input: one full-frame pass, plus 640px tiles (75% stride) over the image scaled to <=1600px.
     * Each tile is (srcX, srcY, srcSize) in original pixels; it is scaled to 640x640 (letterboxed at edges).
     */
    fun tiles(w: Int, h: Int): List<Triple<Int, Int, Int>> {
        val out = mutableListOf(Triple(0, 0, max(w, h)))
        val longSide = max(w, h)
        if (longSide <= INPUT * 3 / 2) return out
        val scale = min(1f, 1600f / longSide)
        val tile = (INPUT / scale).toInt()          // tile size in source pixels
        val step = tile * 3 / 4
        var y = 0
        while (true) {
            var x = 0
            while (true) {
                out += Triple(x, y, tile)
                if (x + tile >= w) break
                x += step
            }
            if (y + tile >= h) break
            y += step
        }
        return out
    }
}

/** IATA Bar Coded Boarding Pass (Resolution 792), mandatory fields. Port of vision.parse_bcbp. */
data class BoardingPass(
    val name: String, val bookingRef: String, val from: String, val to: String,
    val airline: String, val flight: String, val seat: String,
)

fun parseBcbp(text: String): BoardingPass? {
    if (text.length < 58 || text[0] != 'M' || !text[1].isDigit()) return null
    return try {
        BoardingPass(
            name = text.substring(2, 22).trim().replace("/", ", "),
            bookingRef = text.substring(23, 30).trim(),
            from = text.substring(30, 33), to = text.substring(33, 36),
            airline = text.substring(36, 39).trim(), flight = text.substring(39, 44).trim().trimStart('0'),
            seat = text.substring(48, 52).trim().trimStart('0'),
        )
    } catch (_: Exception) { null }
}

private val CONTACT_RX = Regex("""[\w.+-]+@[\w-]+\.|\+?\d[\d .-]{8,}""")

/** Turn decoded barcodes into findings (port of the codes branch of image.scan_visual). */
fun addCodeFindings(report: Report, codes: List<Box>) {
    for (b in codes) {
        report.codes += b
        val loc = "at x=${b.x} y=${b.y} (${b.w}x${b.h})"
        val bp = parseBcbp(b.detail)
        if (bp != null) {
            report.add(Severity.CRITICAL, Category.IDENTITY, "Boarding pass barcode (${b.label})",
                "${bp.name} - booking ${bp.bookingRef} - ${bp.airline}${bp.flight} ${bp.from}->${bp.to}, seat ${bp.seat}. " +
                    "The booking reference + surname is enough to log into the airline reservation. $loc", "pixels")
            report.fact(Fact.WHO, "boarding pass: ${bp.name}, booking ref ${bp.bookingRef}")
            report.fact(Fact.WHERE, "flight ${bp.airline}${bp.flight} ${bp.from}->${bp.to}")
            continue
        }
        val sev = if (CONTACT_RX.containsMatchIn(b.detail)) Severity.HIGH else Severity.MEDIUM
        report.add(sev, Category.HIDDEN, "${b.label} decodes to", "${b.detail.take(200)}  $loc", "pixels")
        report.fact(Fact.HIDDEN, "${b.label}: ${b.detail.take(70)}")
    }
}

fun addFaceFindings(report: Report, faces: List<Box>) {
    if (faces.isEmpty()) return
    report.faces += faces
    report.add(Severity.MEDIUM, Category.IDENTITY, "${faces.size} face(s) visible",
        "Bystanders and children are identifiable by face recognition. Turn on \"Blur faces\" before sharing.", "pixels")
    report.fact(Fact.WHO, "${faces.size} visible face(s)")
}
