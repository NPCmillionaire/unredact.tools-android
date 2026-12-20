package tools.unredact.app.scrub

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import tools.unredact.app.core.Box
import tools.unredact.app.core.PrinterDots
import tools.unredact.app.core.Report
import tools.unredact.app.core.stripContainer
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.max
import kotlin.math.min

data class ScrubOptions(
    val blurFaces: Boolean = false,
    val redactCodes: Boolean = false,
    /** Solid-black the mosaic regions the scan found (they may be reversible). */
    val redactPixelated: Boolean = false,
    /** Whiten the faint yellow printer tracking dots, when the scan found any. */
    val removeDots: Boolean = true,
    /** Manual black boxes, in display (already-rotated) pixel coordinates. */
    val regions: List<Box> = emptyList(),
)

class Scrubbed(val bytes: ByteArray, val ext: String, val mime: String, val notes: List<String>, val bitmap: Bitmap?)

/**
 * Rebuild the image from visible pixels only (port of image.sanitize_image_bytes):
 * decode -> bake in rotation -> convert to sRGB -> optional pixel redaction -> encode a fresh file.
 * Nothing from the original container (EXIF, XMP, thumbnails, trailers, ICC) can survive this.
 */
object Scrubber {
    /** Above this many pixels we decode at half resolution to stay inside the heap. */
    private const val MAX_PIXELS = 60_000_000L

    fun decode(raw: ByteArray, notes: MutableList<String>? = null): Bitmap {
        val src = ImageDecoder.createSource(ByteBuffer.wrap(raw))
        return ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            val px = info.size.width.toLong() * info.size.height
            if (px > MAX_PIXELS) {
                decoder.setTargetSampleSize(2)
                notes?.add("very large photo: saved at half resolution (${info.size.width / 2}x${info.size.height / 2})")
            }
        }
    }

    fun scrub(raw: ByteArray, before: Report, opts: ScrubOptions): Scrubbed {
        val notes = mutableListOf<String>()
        var bmp = decode(raw, notes)
        if (bmp.config != Bitmap.Config.ARGB_8888) bmp = bmp.copy(Bitmap.Config.ARGB_8888, true)
        // Detections were made on the full-size decode; rescale if we had to downsample.
        val k = if (before.pixelWidth > 0 && before.pixelWidth != bmp.width) bmp.width.toFloat() / before.pixelWidth else 1f
        fun Box.scaled() = if (k == 1f) this else Box((x * k).toInt(), (y * k).toInt(), (w * k).toInt(), (h * k).toInt(), label, detail)

        val black = mutableListOf<Box>()
        if (opts.redactCodes && before.codes.isNotEmpty()) {
            black += before.codes.map { it.scaled() }
            notes += "blacked out ${before.codes.size} QR/barcode(s)"
        }
        if (opts.redactPixelated && before.pixelated.isNotEmpty()) {
            black += before.pixelated.map { it.scaled() }
            notes += "blacked out ${before.pixelated.size} pixelated region(s)"
        }
        if (opts.regions.isNotEmpty()) {
            black += opts.regions
            notes += "blacked out ${opts.regions.size} region(s) you marked"
        }
        if (black.isNotEmpty()) redactBoxes(bmp, black)
        if (opts.blurFaces && before.faces.isNotEmpty()) {
            blurFaces(bmp, before.faces.map { it.scaled() })
            notes += "blurred ${before.faces.size} face(s)"
        }
        if (opts.removeDots && before.printerDots != null) {
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            val n = PrinterDots.remove(px, bmp.width, bmp.height)
            if (n > 0) {
                bmp.setPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                notes += "removed printer tracking dots"
            }
        }

        val (fmt, ext, mime) = when (before.format) {
            "PNG", "GIF" -> Triple(Bitmap.CompressFormat.PNG, "png", "image/png")
            "WEBP" -> Triple(
                if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP,
                "webp", "image/webp")
            else -> Triple(Bitmap.CompressFormat.JPEG, "jpg", "image/jpeg")
        }
        if (before.format == "GIF") notes += "GIF saved as a still PNG (first frame)"
        if (before.format == "HEIF" || before.format == "AVIF") notes += "${before.format} saved as JPEG for compatibility"
        val out = ByteArrayOutputStream()
        val toEncode = if (fmt == Bitmap.CompressFormat.JPEG && bmp.hasAlpha()) flatten(bmp) else bmp
        check(toEncode.compress(fmt, 95, out)) { "encoder failed" }
        val bytes = stripContainer(out.toByteArray())
        return Scrubbed(bytes, ext, mime, notes, toEncode)
    }

    /** Solid fill: there is nothing underneath to recover (unlike blur or mosaic over text). */
    fun redactBoxes(bmp: Bitmap, boxes: List<Box>, pad: Int = 4) {
        val c = Canvas(bmp)
        val p = Paint().apply { color = android.graphics.Color.BLACK; style = Paint.Style.FILL }
        for (b in boxes) {
            c.drawRect(
                max(0, b.x - pad).toFloat(), max(0, b.y - pad).toFloat(),
                min(bmp.width, b.x + b.w + pad).toFloat(), min(bmp.height, b.y + b.h + pad).toFloat(), p)
        }
    }

    /**
     * Collapse each face (plus 20% margin) to 4x4 pixels, scale back up and add noise.
     * 16 averages hold too little to reconstruct or match a face; YuNet no longer finds one (FaceDetectorTest).
     */
    fun blurFaces(bmp: Bitmap, faces: List<Box>, rnd: Random = Random()) {
        val c = Canvas(bmp)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        for (b in faces) {
            val pad = (max(b.w, b.h) * 0.2f).toInt()
            val r = Rect(max(0, b.x - pad), max(0, b.y - pad), min(bmp.width, b.x + b.w + pad), min(bmp.height, b.y + b.h + pad))
            if (r.width() < 2 || r.height() < 2) continue
            val roi = Bitmap.createBitmap(bmp, r.left, r.top, r.width(), r.height())
            // 4x4 cells: coarse enough that neither people nor YuNet see a face (8x8 still scored 0.86; see FaceDetectorTest).
            val tiny = Bitmap.createScaledBitmap(roi, 4, 4, true)
            val up = Bitmap.createScaledBitmap(tiny, r.width(), r.height(), true)
            val px = IntArray(r.width() * r.height())
            up.getPixels(px, 0, r.width(), 0, 0, r.width(), r.height())
            for (i in px.indices) {
                val n = (rnd.nextGaussian() * 10).toInt()
                val p = px[i]
                val cr = ((p shr 16 and 0xFF) + n).coerceIn(0, 255)
                val cg = ((p shr 8 and 0xFF) + n).coerceIn(0, 255)
                val cb = ((p and 0xFF) + n).coerceIn(0, 255)
                px[i] = (p and -0x1000000) or (cr shl 16) or (cg shl 8) or cb
            }
            up.setPixels(px, 0, r.width(), 0, 0, r.width(), r.height())
            c.drawBitmap(up, null, r, paint)
            roi.recycle(); tiny.recycle(); up.recycle()
        }
    }

    private fun flatten(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        Canvas(out).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(src, 0f, 0f, null) }
        return out
    }
}
